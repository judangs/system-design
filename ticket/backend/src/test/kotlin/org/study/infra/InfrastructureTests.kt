package org.study.infra

import io.kotest.assertions.withClue
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import org.springframework.http.HttpMethod
import org.study.support.IntegrationEnvironment
import org.study.support.RequiredEnvironment
import org.study.support.requireTestEnvironment

class ComposeConfigurationTests : BehaviorSpec() {
    init {
        given("Compose와 Nginx 설정이 저장소에 있다") {
            `when`("Compose 설정을 읽는다") {
                then("앱 세 대는 같은 이미지를 쓰고 서비스 진입점은 Nginx로 연결된다") {
                    val config = try {
                        ComposeStack.config()
                    } catch (error: IOException) {
                        requireTestEnvironment(false, "Docker Compose CLI를 실행할 수 없다 ($error)")
                        return@then
                    }
                    val services = config.path("services")
                    ((ComposeStack.apps + setOf("postgres", "nginx", "redis")).all { services.has(it) }).shouldBe(true)
                    val env = ComposeStack.apps.map { services.path(it).path("environment") }
                    ComposeStack.apps.map { services.path(it).path("image").asString() }.toSet().size.shouldBe(1)
                    env.map { it.path("APP_ID").asString() }.toSet().shouldBe(ComposeStack.apps)
                    env.map { it.path("SPRING_DATA_REDIS_HOST").asString() }.toSet().shouldBe(setOf("redis"))
                    env.map { it.path("TICKET_QUEUE_SIGNING_SECRET").asString() }.filter { it.isNotBlank() }.toSet().size.shouldBe(1)
                    ((ComposeStack.apps + "redis").all { services.path(it).path("ports").size() == 0 }).shouldBe(true)
                    (services.path("nginx").path("ports").any { it.path("published").asString() == "8080" }).shouldBe(true)
                    (services.properties().any { (_, service) -> service.path("ports").any { it.path("published").asString() == "9091" } }).shouldBe(false)
                }
            }

            `when`("Nginx 설정을 읽는다") {
                then("사용자별로 요청을 제한하고 쓰기 요청은 자동 재시도하지 않는다") {
                    val config = Files.readString(ComposeStack.root.resolve("infra/nginx/default.conf"))
                    Regex("\\bserver\\s+(app[123]):\\d+").findAll(config).map { it.groupValues[1] }.toSet().shouldBe(ComposeStack.apps)
                    listOf("\$http_x_user_id", "rate=5r/s", "burst=10", "limit_req_status 429", "Retry-After", "RATE_LIMITED",
                        "proxy_next_upstream off;", "proxy_next_upstream error timeout").forEach { withClue(it) { (it in config).shouldBe(true) } }
                    ("non_idempotent" in config).shouldBe(false)
                }
            }
        }
    }
}

@EnabledIf(RequiredEnvironment::class)
@IntegrationEnvironment("TICKET_TEST_COMPOSE")
class InfrastructureTests : BehaviorSpec() {
    private val performances = "/api/performances"

    init {
        given("Nginx 뒤에 앱 세 대가 실행 중이다") {
            `when`("공연 목록을 30번 조회한다") {
                then("앱 세 대가 각각 10번 처리한다") {
                    ComposeStack.assumeRunning()
                    val hits = List(30) {
                        val response = ComposeStack.request(performances, headers = user())
                        response.status.shouldBe(200)
                        response.headers.getFirst("X-App-Id")
                    }
                    hits.groupingBy { it }.eachCount().shouldBe(ComposeStack.apps.associateWith { 10 })
                }
            }

            `when`("Nginx를 재시작하고 공연 목록을 조회한다") {
                then("앱 세 대 모두에 조회가 다시 전달된다") {
                    ComposeStack.assumeRunning()
                    ComposeStack.compose("restart", "-t", "1", "nginx").checked()
                    val deadline = System.nanoTime() + 15_000_000_000L
                    val hits = mutableSetOf<String>()
                    while (System.nanoTime() < deadline) {
                        val reply = runCatching { ComposeStack.request(performances, headers = user()) }.getOrNull()
                        if (reply?.status == 200) reply.headers.getFirst("X-App-Id")?.let(hits::add)
                        if (hits == ComposeStack.apps) return@then
                        Thread.sleep(100)
                    }
                    hits.shouldBe(ComposeStack.apps)
                }
            }

            `when`("한 사용자가 요청 30건을 동시에 보낸다") {
                then("일부 요청에 429와 Retry-After를 반환한다") {
                    ComposeStack.assumeRunning()
                    val responses = ComposeStack.burst(performances, HttpMethod.GET, List(30) { rateUser })
                    (responses.any { it.status == 200 }).shouldBe(true)
                    val limited = responses.filter { it.status == 429 }
                    limited.isNotEmpty().shouldBe(true)
                    (responses.all { it.status in setOf(200, 429) }).shouldBe(true)
                    limited.forEach {
                        it.json()["code"].asString().shouldBe("RATE_LIMITED")
                        (it.headers.getFirst("Retry-After")!!.toInt() > 0).shouldBe(true)
                        it.headers.contentType.toString().shouldBe("application/problem+json")
                    }
                }
            }

            `when`("app2를 중지하고 공연 목록을 조회한다") {
                then("10초 안에 나머지 두 앱이 조회를 처리한다") {
                    ComposeStack.assumeRunning()
                    try {
                        ComposeStack.compose("stop", "-t", "1", "app2").checked()
                        val deadline = System.nanoTime() + 10_000_000_000L
                        val hits = mutableListOf<String>()
                        while (System.nanoTime() < deadline) {
                            val result = runCatching { ComposeStack.request(performances, headers = user()) }.getOrNull()
                            val app = result?.headers?.getFirst("X-App-Id")
                            if (result?.status == 200 && app in setOf("app1", "app3")) hits += app!! else hits.clear()
                            if (System.nanoTime() < deadline && hits.takeLast(12).size == 12 && hits.takeLast(12).toSet().size == 2) return@then
                            Thread.sleep(25)
                        }
                        error("10초 안에 두 앱에서 조회가 모두 성공하지 않았다 ($hits)")
                    } finally {
                        ComposeStack.compose("start", "--wait", "--wait-timeout", "45", "app2", timeout = 55).checked()
                        val restored = (1..60).any {
                            val reply = runCatching { ComposeStack.request(performances, headers = user()) }.getOrNull()
                            if (reply?.headers?.getFirst("X-App-Id") == "app2" && reply.status == 200) true
                            else { Thread.sleep(100); false }
                        }
                        withClue("app2가 다시 조회 요청을 받지 못했다") { restored.shouldBe(true) }
                    }
                }
            }
        }

        given("동일한 예매 DB를 공유하는 앱 세 대가 실행 중이다") {
            `when`("같은 결제 키로 서로 다른 앱에 요청한다") {
                then("결제 시도와 예매는 각각 한 건만 저장된다") {
                    ComposeStack.assumeRunning()
                    ComposeStack.seatFixture { id ->
                        val userId = "invoice-${UUID.randomUUID()}"
                        val holds = "$performances/$id/seats/A1/holds"
                        val hold = ComposeStack.request(holds, HttpMethod.POST, ComposeStack.admitted(id, userId))
                        hold.status.shouldBe(201)
                        val path = "$holds/${hold.json()["id"].asString()}/confirm"
                        val headers = mapOf("X-User-Id" to userId, "Idempotency-Key" to UUID.randomUUID().toString())
                        val replies = ComposeStack.burst(path, HttpMethod.POST, List(2) { headers })
                        replies.map { it.status }.shouldBe(listOf(202, 202))
                        val replyingApps = replies.map { it.headers.getFirst("X-App-Id") }.toSet()
                        replyingApps.all { it in ComposeStack.apps }.shouldBe(true)
                        replyingApps.size.shouldBe(2)
                        replies.last().json().shouldBe(replies.first().json())
                        val bookingId = replies.first().json()["id"].asString()
                        settle(bookingId).json()["status"].asString().shouldBe("CONFIRMED")
                        ComposeStack.request(path, HttpMethod.POST, headers).json().shouldBe(replies.first().json())
                        ComposeStack.sql("""
                            SELECT (SELECT count(*) FROM payment_attempts WHERE performance_id = '$id'),
                                   (SELECT count(*) FROM bookings WHERE performance_id = '$id');
                        """.trimIndent()).shouldBe("1|1")
                    }
                }
            }
        }
    }

    private val rateUser = user()
    private fun user(): Map<String, String> = mapOf("X-User-Id" to "infra-${UUID.randomUUID()}")
}

internal fun settle(bookingId: String): ComposeStack.Reply = ComposeStack.request(
    "/api/mock-payments/$bookingId/callback",
    HttpMethod.POST,
    mapOf("X-Mock-Payment-Token" to (System.getenv("TICKET_MOCK_PAYMENT_CALLBACK_TOKEN")
        ?.takeIf { it.isNotBlank() } ?: "local-mock-payment-token")),
    """{"outcome":"SUCCESS"}""",
)
