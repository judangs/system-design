package org.study.queue

import io.kotest.assertions.withClue
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.context.WebApplicationContext
import org.study.screening.PerformanceEntity
import org.study.screening.PerformanceRepository
import org.study.support.IntegrationEnvironment
import org.study.support.RequiredEnvironment
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

@EnabledIf(RequiredEnvironment::class)
@IntegrationEnvironment("TICKET_QUEUE_REDIS_IT")
@ApplyExtension(SpringExtension::class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = [
    "management.server.port=-1",
    "server.tomcat.accept-count=1024",
    "ticket.queue.signing-secret=redis-spring-test-queue-secret",
    "ticket.queue.interval-ms=1000",
    "ticket.queue.batch-size=200",
    "ticket.queue.poll-seconds=5",
])
@Import(QueueRedisIntegrationTests.ClockConfiguration::class)
class QueueRedisIntegrationTests : BehaviorSpec() {
    @LocalServerPort
    private var port: Int = 0

    @Autowired
    private lateinit var context: WebApplicationContext

    @Autowired
    private lateinit var performances: PerformanceRepository

    @Autowired
    private lateinit var redis: StringRedisTemplate

    @Autowired
    private lateinit var clock: TestClock

    @Autowired
    private lateinit var dataSource: DataSource

    private val mapper = JsonMapper.builder().build()
    private val http by lazy {
        HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(10)).build()
    }

    init {
        afterSpec { dropTestSchema() }

        given("Redis에 공연별 대기열을 저장한다") {
            `when`("1,000명이 동시에 대기열에 진입하고 첫 입장 회차가 된다") {
                then("1부터 1,000까지 번호가 한 번씩 발급되고 첫 200명만 입장할 수 있다") {
                    withPerformance { performance, mvc ->
                        val actors = (1..1000).map { "queue-actor-$it" }
                        val results = competingJoins(performance, actors)
                        results.sorted().shouldBe((1L..1000L).toList())

                        val ticket200 = actors[results.indexOf(200L)]
                        val ticket201 = actors[results.indexOf(201L)]
                        val beforeTick = poll(mvc, performance, ticket201)
                        beforeTick["servingNumber"].asLong().shouldBe(0L)
                        (beforeTick["admissionToken"].isNull).shouldBe(true)
                        clock.now = clock.instant().plusSeconds(1)

                        val admitted = poll(mvc, performance, ticket200)
                        admitted["servingNumber"].asLong().shouldBe(200L)
                        (admitted["admissionToken"].isString).shouldBe(true)
                        Instant.parse(admitted["admissionExpiresAt"].asString()).shouldBe(clock.instant().plusSeconds(120))
                        val stillWaiting = poll(mvc, performance, ticket201)
                        stillWaiting["servingNumber"].asLong().shouldBe(200L)
                        (stillWaiting["admissionToken"].isNull).shouldBe(true)
                    }
                }
            }

            `when`("같은 사용자의 두 탭이 동시에 대기열에 진입한다") {
                then("두 탭은 같은 번호를 받고 다음 사용자가 다음 번호를 받는다") {
                    withPerformance { performance, mvc ->
                        competingJoins(performance, listOf("same-user", "same-user")).shouldBe(listOf(1L, 1L))
                        join(mvc, performance, "different-user").shouldBe(2L)
                    }
                }
            }

            `when`("대기열이 빈 회차들을 지난 뒤 새 사용자가 진입한다") {
                then("빈 회차의 입장 가능 인원은 이월되지 않는다") {
                    withPerformance { performance, mvc ->
                        join(mvc, performance, "early").shouldBe(1L)
                        clock.now = clock.instant().plusSeconds(100)
                        join(mvc, performance, "late").shouldBe(2L)
                        val stillWaiting = poll(mvc, performance, "late")
                        stillWaiting["servingNumber"].asLong().shouldBe(1L)
                        (stillWaiting["admissionToken"].isNull).shouldBe(true)
                        clock.now = clock.instant().plusSeconds(1)
                        (poll(mvc, performance, "late")["admissionToken"].isString).shouldBe(true)
                    }
                }
            }
        }
    }

    private fun competingJoins(performance: String, actors: List<String>): List<Long> {
        val url = URI.create("http://127.0.0.1:$port/concerts/$performance/queue")
        val attempts = actors.map { actor ->
            val request = HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(40))
                .header("X-User-Id", actor).POST(HttpRequest.BodyPublishers.noBody()).build()
            http.sendAsync(request, HttpResponse.BodyHandlers.ofString())
        }
        CompletableFuture.allOf(*attempts.toTypedArray()).get(45, TimeUnit.SECONDS)
        return attempts.map {
            val response = it.join()
            withClue(response.body()) { response.statusCode().shouldBe(200) }
            mapper.readTree(response.body())["ticketNumber"].asLong()
        }
    }

    private fun withPerformance(test: (String, MockMvc) -> Unit) {
        clock.now = Instant.parse("2027-01-01T00:00:00Z")
        val id = "queue-it-${UUID.randomUUID()}"
        performances.save(PerformanceEntity(id, "Queue integration fixture", clock.instant()))
        try {
            test(id, MockMvcBuilders.webAppContextSetup(context).build())
        } finally {
            val encodedId = Base64.getUrlEncoder().withoutPadding().encodeToString(id.toByteArray(Charsets.UTF_8))
            val prefix = "ticket:admission:{$encodedId}"
            try {
                redis.delete(listOf("$prefix:state", "$prefix:members", "$prefix:expires", "$prefix:issued"))
            } finally {
                performances.deleteById(id)
            }
        }
    }

    private fun join(mvc: MockMvc, performance: String, actor: String): Long =
        mapper.readTree(mvc.perform(post("/concerts/$performance/queue").header("X-User-Id", actor))
            .andExpect(status().isOk).andReturn().response.contentAsString)["ticketNumber"].asLong()

    private fun poll(mvc: MockMvc, performance: String, actor: String): JsonNode =
        mapper.readTree(mvc.perform(get("/concerts/$performance/queue/me").header("X-User-Id", actor))
            .andExpect(status().isOk).andReturn().response.contentAsString)

    private fun dropTestSchema() {
        if (::dataSource.isInitialized) {
            dataSource.connection.use { connection ->
                connection.createStatement().use { it.execute("DROP SCHEMA IF EXISTS $schema CASCADE") }
            }
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    class ClockConfiguration {
        @Bean
        @Primary
        fun queueTestClock(): TestClock = TestClock()
    }

    class TestClock : Clock() {
        @Volatile
        var now: Instant = Instant.parse("2027-01-01T00:00:00Z")

        override fun instant(): Instant = now
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = fixed(now, zone)
    }

    companion object {
        private val schema = "ticket_queue_it_${UUID.randomUUID().toString().replace("-", "")}"

        @JvmStatic
        @DynamicPropertySource
        fun isolateDatabase(properties: DynamicPropertyRegistry) {
            properties.add("spring.flyway.default-schema") { schema }
            properties.add("spring.datasource.hikari.connection-init-sql") { "SET search_path TO $schema" }
        }
    }
}
