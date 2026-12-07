package org.study

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.context.WebApplicationContext
import org.study.booking.BookingRepository
import org.study.booking.BookingService
import org.study.payment.PaymentOutcome
import org.study.payment.PaymentStatus
import org.study.screening.ScreeningQueryService
import org.study.screening.SeatStatus
import org.study.queue.AdmissionTokens
import org.study.support.IntegrationEnvironment
import org.study.support.RequiredEnvironment
import tools.jackson.databind.json.JsonMapper

@ApplyExtension(SpringExtension::class)
@SpringBootTest(properties = [
    "ticket.mock-payment.callback-token=local-mock-payment-token",
    "management.server.port=-1",
    "spring.data.redis.url=redis://127.0.0.1:1",
    "ticket.queue.signing-secret=database-integration-test-secret",
])
@Import(TicketApplicationTests.TestClockConfiguration::class)
@EnabledIf(RequiredEnvironment::class)
@IntegrationEnvironment("TICKET_TEST_POSTGRES")
class TicketApplicationTests : BehaviorSpec() {
    @Autowired
    private lateinit var context: WebApplicationContext

    @Autowired
    private lateinit var service: BookingService

    @Autowired
    private lateinit var screening: ScreeningQueryService

    @Autowired
    private lateinit var bookings: BookingRepository

    @Autowired
    private lateinit var admissions: AdmissionTokens

    @Autowired
    private lateinit var clock: TestClock

    @Autowired
    private lateinit var dataSource: DataSource

    private fun resetClock() {
        clock.now = Instant.parse("2027-01-01T00:00:00Z")
    }

    init {
        beforeEach { resetClock() }
        afterSpec { dropTestSchema() }

        given("공연과 좌석이 PostgreSQL에 등록되어 있다") {
            `when`("공연을 조회하고 좌석을 홀드한 뒤 모의 결제를 완료한다") {
                then("예매가 확정되고 좌석은 판매 상태가 된다") {
                    val mvc: MockMvc = MockMvcBuilders.webAppContextSetup(context).build()
                    val seats = "/api/performances/p1/seats"
                    val holds = "$seats/A1/holds"

                    mvc.perform(get("/api/performances"))
                        .andExpect(status().isOk)
                        .andExpect(jsonPath("$.length()").value(1))
                        .andExpect(jsonPath("$[0].id").value("p1"))
                    mvc.perform(get(seats).admitted("alice"))
                        .andExpect(jsonPath("$.seats.length()").value(100))
                        .andExpect(jsonPath("$.seats[0].status").value("AVAILABLE"))
                    mvc.perform(post(holds)).andExpect(status().isBadRequest)

                    val response = mvc.perform(post(holds).admitted("alice"))
                        .andExpect(status().isCreated)
                        .andExpect(jsonPath("$.expiresAt").isString)
                        .andReturn().response.contentAsString
                    val holdId = JsonMapper.builder().build().readTree(response).get("id").asString()

                    mvc.perform(get(seats).admitted("alice"))
                        .andExpect(jsonPath("$.seats[0].status").value("HELD"))
                    val pending = confirm(mvc, "A1", holdId, "alice", "integration-a1")
                        .andExpect(status().isAccepted)
                        .andExpect(jsonPath("$.status").value("PENDING"))
                        .andExpect(jsonPath("$.seatId").value("A1"))
                        .andReturn().response.contentAsString
                    val bookingId = JsonMapper.builder().build().readTree(pending).get("id").asString()
                    mvc.perform(get(seats).admitted("alice")).andExpect(jsonPath("$.seats[0].status").value("HELD"))
                    callback(mvc, bookingId).andExpect(status().isOk).andExpect(jsonPath("$.status").value("CONFIRMED"))
                    mvc.perform(get(seats).admitted("alice"))
                        .andExpect(jsonPath("$.seats[0].status").value("SOLD"))
                    mvc.perform(post(holds).admitted("alice")).andExpect(status().isConflict)
                }
            }

            `when`("홀드 후 5분이 지나 다른 사용자가 좌석을 홀드한다") {
                then("이전 홀드 ID로는 예매할 수 없다") {
                    val mvc = MockMvcBuilders.webAppContextSetup(context).build()
                    val hold = service.hold("p1", "B1", "alice")
                    hold.expiresAt.shouldBe(clock.now.plusSeconds(300))

                    clock.now = hold.expiresAt.minusNanos(1)
                    seatStatus("B1").shouldBe(SeatStatus.HELD)
                    mvc.perform(post("/api/performances/p1/seats/B1/holds").admitted("bob"))
                        .andExpect(status().isConflict)

                    clock.now = hold.expiresAt
                    seatStatus("B1").shouldBe(SeatStatus.AVAILABLE)
                    confirm(mvc, "B1", hold.id.toString(), "alice", "expired-b1").andExpect(status().isConflict)
                    val replacement = service.hold("p1", "B1", "alice")
                    replacement.id.shouldNotBe(hold.id)
                    confirm(mvc, "B1", hold.id.toString(), "alice", "replaced-b1").andExpect(status().isConflict)
                }
            }

            `when`("다른 사용자가 예매를 시도하고 소유자가 요청을 반복한다") {
                then("소유자만 예매할 수 있고 재요청에는 저장된 예매를 반환한다") {
                    val mvc = MockMvcBuilders.webAppContextSetup(context).build()
                    val hold = service.hold("p1", "C1", "alice")
                    val holdId = hold.id.toString()
                    confirm(mvc, "C1", holdId, "bob", "bob-c1").andExpect(status().isForbidden)
                    clock.now = hold.expiresAt.minusSeconds(1)
                    val pending = confirm(mvc, "C1", holdId, "alice", "alice-c1")
                        .andExpect(status().isAccepted).andReturn().response.contentAsString
                    val bookingId = JsonMapper.builder().build().readTree(pending).get("id").asString()
                    val confirmed = callback(mvc, bookingId).andExpect(status().isOk).andReturn().response.contentAsString

                    clock.now = hold.expiresAt
                    confirm(mvc, "C1", holdId, "alice", "alice-c1")
                        .andExpect(status().isAccepted).andReturn().response.contentAsString.shouldBe(pending)
                    confirm(mvc, "C1", holdId, "alice", "new-alice-c1")
                        .andExpect(status().isOk).andReturn().response.contentAsString.shouldBe(confirmed)
                    callback(mvc, bookingId).andExpect(status().isOk).andReturn().response.contentAsString.shouldBe(confirmed)
                    bookings.findByPerformanceIdAndSeatIdAndHoldIdAndUserId(
                        "p1", "C1", hold.id, "alice",
                    )?.id.shouldBe(UUID.fromString(bookingId))
                    seatStatus("C1").shouldBe(SeatStatus.SOLD)
                    mvc.perform(post("/api/performances/p1/seats/C1/holds").admitted("bob"))
                        .andExpect(status().isConflict)
                }
            }
        }

        given("Redis 없이 PostgreSQL로 좌석과 예매를 처리한다") {
            `when`("서로 다른 사용자 500명이 한 좌석을 동시에 홀드한다") {
                then("201은 한 건이고 나머지 499건은 모두 409다") {
                    val mvc = MockMvcBuilders.webAppContextSetup(context).build()
                    val pool = Executors.newFixedThreadPool(64)
                    val start = CountDownLatch(1)
                    try {
                        val requests = (1..500).map { user ->
                            pool.submit<Int> {
                                start.await()
                                val request = post("/api/performances/p1/seats/D1/holds").admitted("user-$user")
                                mvc.perform(request).andReturn().response.status
                            }
                        }
                        start.countDown()
                        requests.map { it.get(30, TimeUnit.SECONDS) }.sorted().shouldBe(listOf(201) + List(499) { 409 })
                    } finally {
                        pool.shutdownNow()
                    }
                }
            }

            `when`("같은 사용자가 결제 요청과 콜백을 각각 20건 동시에 보낸다") {
                then("좌석은 판매되고 예매는 한 건만 저장된다") {
                    val mvc = MockMvcBuilders.webAppContextSetup(context).build()
                    val seat = "G1"
                    val user = "concurrent-buyer"
                    val holdId = service.hold("p1", seat, user).id
                    val mapper = JsonMapper.builder().build()
                    val pool = Executors.newFixedThreadPool(20)
                    try {
                        val startConfirm = CountDownLatch(1)
                        val pending = List(20) {
                            pool.submit<String> {
                                startConfirm.await()
                                confirm(mvc, seat, holdId.toString(), user, "concurrent-confirm")
                                    .andExpect(status().isAccepted).andReturn().response.contentAsString
                            }
                        }
                        startConfirm.countDown()
                        val responses = pending.map { it.get(20, TimeUnit.SECONDS) }.toSet()
                        responses.size.shouldBe(1)
                        val bookingId = mapper.readTree(responses.single())["id"].asString()

                        val startCallback = CountDownLatch(1)
                        val settled = List(20) {
                            pool.submit<String> {
                                startCallback.await()
                                callback(mvc, bookingId).andExpect(status().isOk).andReturn().response.contentAsString
                            }
                        }
                        startCallback.countDown()
                        val confirmations = settled.map { it.get(20, TimeUnit.SECONDS) }.toSet()
                        confirmations.size.shouldBe(1)
                        mapper.readTree(confirmations.single())["id"].asString().shouldBe(bookingId)
                        seatStatus(seat).shouldBe(SeatStatus.SOLD)
                        bookings.findByPerformanceIdAndSeatIdAndHoldIdAndUserId("p1", seat, holdId, user)?.id.shouldBe(UUID.fromString(bookingId))
                    } finally {
                        pool.shutdownNow()
                    }
                }
            }

            `when`("서로 다른 좌석에 같은 결제 키를 동시에 사용한다") {
                then("한 요청만 결제 대기 상태가 된다") {
                    val mvc = MockMvcBuilders.webAppContextSetup(context).build()
                    val user = "parallel-user"
                    val heldSeats = listOf("E1", "E2").associateWith { service.hold("p1", it, user) }
                    val pool = Executors.newFixedThreadPool(2)
                    val start = CountDownLatch(1)
                    try {
                        val requests = heldSeats.map { (seat, hold) ->
                            pool.submit<Int> {
                                start.await()
                                confirm(mvc, seat, hold.id.toString(), user, "shared-payment-key").andReturn().response.status
                            }
                        }
                        start.countDown()
                        requests.map { it.get(10, TimeUnit.SECONDS) }.sorted().shouldBe(listOf(202, 409))
                    } finally {
                        pool.shutdownNow()
                    }
                }
            }
        }

        given("PostgreSQL에서 예매 상태를 트랜잭션으로 변경한다") {
            `when`("유효하지 않은 홀드로 예매를 시도한 뒤 같은 키로 다시 요청한다") {
                then("실패한 예매의 결제 키 등록이 롤백돼 유효한 요청에 재사용할 수 있다") {
                    val mvc = MockMvcBuilders.webAppContextSetup(context).build()
                    val user = "retry-user"
                    val key = "rolled-back-claim"
                    val foreignHold = service.hold("p1", "F1", "other-user")
                    val ownHold = service.hold("p1", "F2", user)

                    confirm(mvc, "F1", foreignHold.id.toString(), user, key).andExpect(status().isForbidden)
                    confirm(mvc, "F2", ownHold.id.toString(), user, key)
                        .andExpect(status().isAccepted).andExpect(jsonPath("$.status").value("PENDING"))
                }
            }

            `when`("결제 성공 콜백에서 outbox 저장이 실패한다") {
                then("예매 확정과 좌석 판매가 함께 롤백되고 콜백을 다시 처리할 수 있다") {
                    val mvc = MockMvcBuilders.webAppContextSetup(context).build()
                    val seat = "H1"
                    val user = "outbox-rollback-buyer"
                    val hold = service.hold("p1", seat, user)
                    val pending = confirm(mvc, seat, hold.id.toString(), user, "outbox-rollback")
                        .andExpect(status().isAccepted).andReturn().response.contentAsString
                    val bookingId = UUID.fromString(JsonMapper.builder().build().readTree(pending)["id"].asString())
                    val jdbc = JdbcTemplate(dataSource)

                    jdbc.execute("ALTER TABLE booking_outbox ADD CONSTRAINT reject_test_event CHECK (booking_id <> '$bookingId')")
                    try {
                        shouldThrow<DataIntegrityViolationException> {
                            service.processMockPayment(bookingId, PaymentOutcome.SUCCESS)
                        }
                        bookings.existsById(bookingId).shouldBe(false)
                        seatStatus(seat).shouldBe(SeatStatus.HELD)
                        jdbc.queryForObject(
                            "SELECT status FROM payment_attempts WHERE id = ?", String::class.java, bookingId,
                        ).shouldBe("PENDING")
                    } finally {
                        jdbc.execute("ALTER TABLE booking_outbox DROP CONSTRAINT reject_test_event")
                    }

                    service.processMockPayment(bookingId, PaymentOutcome.SUCCESS).status.shouldBe(PaymentStatus.CONFIRMED)
                    seatStatus(seat).shouldBe(SeatStatus.SOLD)
                    jdbc.queryForObject(
                        "SELECT count(*) FROM booking_outbox WHERE booking_id = ?", Int::class.javaObjectType, bookingId,
                    ).shouldBe(1)
                }
            }
        }
    }

    private fun seatStatus(id: String) = screening.seatMap("p1").seats.first { it.id == id }.status

    private fun MockHttpServletRequestBuilder.admitted(user: String): MockHttpServletRequestBuilder =
        header("X-User-Id", user).header("X-Admission-Token", admissions.issue("p1", user, clock.instant().plusSeconds(120)))

    private fun confirm(mvc: MockMvc, seat: String, holdId: String, user: String, key: String): ResultActions =
        mvc.perform(post("/api/performances/p1/seats/$seat/holds/$holdId/confirm")
            .header("X-User-Id", user).header("Idempotency-Key", key))

    private fun callback(mvc: MockMvc, bookingId: String): ResultActions =
        mvc.perform(post("/api/mock-payments/$bookingId/callback")
            .header("X-Mock-Payment-Token", "local-mock-payment-token")
            .contentType(MediaType.APPLICATION_JSON).content("""{"outcome":"SUCCESS"}"""))

    private fun dropTestSchema() {
        if (::dataSource.isInitialized) {
            dataSource.connection.use { connection ->
                connection.createStatement().use { it.execute("DROP SCHEMA IF EXISTS $testSchema CASCADE") }
            }
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    class TestClockConfiguration {
        @Bean
        @Primary
        fun testClock() = TestClock()
    }

    class TestClock : Clock() {
        var now: Instant = Instant.parse("2027-01-01T00:00:00Z")
        override fun instant() = now
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = fixed(now, zone)
    }

    companion object {
        private val testSchema = "ticket_test_${UUID.randomUUID().toString().replace("-", "")}"

        @JvmStatic
        @DynamicPropertySource
        fun isolateTestSchema(properties: DynamicPropertyRegistry) {
            properties.add("spring.flyway.default-schema") { testSchema }
            properties.add("spring.datasource.hikari.connection-init-sql") { "SET search_path TO $testSchema" }
        }
    }
}
