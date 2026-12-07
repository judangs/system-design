package org.study.k8s

import io.kotest.assertions.withClue
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.net.http.HttpClient
import java.time.Duration
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import org.springframework.http.HttpMethod
import org.springframework.http.HttpMethod.GET
import org.springframework.http.HttpMethod.POST
import org.springframework.http.MediaType
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.test.web.servlet.client.RestTestClient
import org.study.infra.ComposeStack
import org.study.support.IntegrationEnvironment
import org.study.support.RequiredEnvironment
import org.study.support.requireTestEnvironment
import tools.jackson.databind.JsonNode

@EnabledIf(RequiredEnvironment::class)
@IntegrationEnvironment("TICKET_TEST_K8S")
class MinikubeSmokeTests : BehaviorSpec() {
    private val namespace = System.getenv("TICKET_K8S_NAMESPACE") ?: "default"
    private val kube = listOf("kubectl", "--context", System.getenv("TICKET_K8S_CONTEXT") ?: "minikube",
        "--namespace", namespace)

    init {
        given("Minikube에서 예매 앱을 Service로 노출했다") {
            `when`("Service 주소로 대기열에 입장하고 좌석을 조회한 뒤 홀드와 모의 결제를 요청한다") {
                then("예매가 확정되고 좌석이 판매된다") {
                    val connection = runCatching { kubectl("get", "--raw=/readyz", "--request-timeout=5s", timeout = 8) }.getOrNull()
                    requireTestEnvironment(connection?.exit == 0, "Minikube 클러스터에 연결할 수 없다. ${connection?.output.orEmpty().trim()}")

                    withEndpoint { baseUrl ->
                        val client = RestTestClient.bindToServer(JdkClientHttpRequestFactory(HttpClient.newBuilder()
                            .connectTimeout(Duration.ofSeconds(3)).build()).apply {
                            setReadTimeout(Duration.ofSeconds(10))
                        }).baseUrl(baseUrl).build()
                        request(client, GET, "/health", 200)
                        val seeded = request(client, GET, "/api/performances", 200)
                        withClue("시드 공연 p1을 찾을 수 없다") { (seeded.any { it["id"].asString() == "p1" }).shouldBe(true) }
                        withSeat { performance ->
                            val actor = "k8s-smoke-${UUID.randomUUID()}"
                            val actorHeaders = mapOf("X-User-Id" to actor)
                            val queue = "/concerts/$performance/queue"
                            val join = request(client, POST, queue, 200, actorHeaders)
                            join["ticketNumber"].asLong().shouldBe(1L)
                            val admission = awaitAdmission(client, "$queue/me", actorHeaders)
                            val admitted = actorHeaders + ("X-Admission-Token" to admission)

                            val seats = "/api/performances/$performance/seats"
                            seatStatus(request(client, GET, seats, 200, admitted)).shouldBe("AVAILABLE")
                            val holds = "$seats/A1/holds"
                            val holdId = request(client, POST, holds, 201, admitted)["id"].asString()
                            seatStatus(request(client, GET, seats, 200, admitted)).shouldBe("HELD")
                            val pending = request(client, POST, "$holds/$holdId/confirm", 202,
                                actorHeaders + ("Idempotency-Key" to UUID.randomUUID().toString()))
                            pending["status"].asString().shouldBe("PENDING")
                            (pending["confirmedAt"].isNull).shouldBe(true)
                            val booking = UUID.fromString(pending["id"].asString())
                            val confirmed = request(client, POST, "/api/mock-payments/$booking/callback", 200,
                                mapOf("X-Mock-Payment-Token" to paymentToken()), """{"outcome":"SUCCESS"}""")
                            confirmed["status"].asString().shouldBe("CONFIRMED")
                            confirmed["id"].asString().shouldBe(booking.toString())
                            seatStatus(request(client, GET, seats, 200, admitted)).shouldBe("SOLD")
                            sql("SELECT count(*) FROM bookings WHERE id = '$booking' AND performance_id = '$performance';").shouldBe("1")
                        }
                    }
                }
            }
        }
    }

    private fun awaitAdmission(client: RestTestClient, path: String, headers: Map<String, String>): String {
        val deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos()
        while (System.nanoTime() < deadline) {
            val reply = request(client, GET, path, 200, headers)
            val token = reply["admissionToken"]
            if (token.isString && token.asString().isNotBlank()) return token.asString()
            Thread.sleep(reply["retryAfterSeconds"].asLong().coerceIn(1, 5) * 1_000)
        }
        throw AssertionError("No admission token received within 15 seconds")
    }

    private fun seatStatus(map: JsonNode): String = map["seats"].single { it["id"].asString() == "A1" }["status"].asString()

    private fun request(client: RestTestClient, method: HttpMethod, path: String, code: Int,
                        headers: Map<String, String> = emptyMap(), body: String? = null): JsonNode {
        val request = client.method(method).uri(path).headers { target ->
            headers.forEach { (name, value) -> target.set(name, value) }
        }
        if (body != null) request.contentType(MediaType.APPLICATION_JSON).body(body)
        val response = request.exchange().expectBody().returnResult()
        val payload = response.responseBody?.decodeToString().orEmpty()
        withClue("$method $path 응답 본문 ($payload)") { response.status.value().shouldBe(code) }
        return ComposeStack.mapper.readTree(payload)
    }

    private fun paymentToken(): String {
        System.getenv("TICKET_K8S_PAYMENT_TOKEN")?.let { return it }
        val token = kubectl("get", "secret", "ticket-secrets", "-o",
            """go-template={{index .data "mock-payment-token"}}""").checked()
        return Base64.getDecoder().decode(token).decodeToString()
    }

    private fun withSeat(action: (String) -> Unit) {
        val performance = "k8s-it-${UUID.randomUUID()}"
        sql("""
            BEGIN;
            INSERT INTO performances (id, title, starts_at) VALUES ('$performance', 'Kubernetes test fixture', now());
            INSERT INTO seats (performance_id, id, row_label, seat_number) VALUES ('$performance', 'A1', 'A', 1);
            COMMIT;
        """.trimIndent())
        val smoke = runCatching { action(performance) }
        val cleanup = runCatching {
            try {
                sql("""
                    BEGIN;
                    DELETE FROM booking_idempotency_keys WHERE performance_id = '$performance';
                    DELETE FROM payment_attempts WHERE performance_id = '$performance';
                    DELETE FROM bookings WHERE performance_id = '$performance';
                    DELETE FROM seats WHERE performance_id = '$performance';
                    DELETE FROM performances WHERE id = '$performance';
                    COMMIT;
                """.trimIndent())
            } finally {
                val encoder = Base64.getUrlEncoder().withoutPadding()
                val id = encoder.encodeToString(performance.toByteArray(Charsets.UTF_8))
                val seat = encoder.encodeToString("A1".toByteArray(Charsets.UTF_8))
                val keys = listOf("state", "members", "expires", "issued").map { "ticket:admission:{$id}:$it" } +
                    listOf("ticket:seat-map:{$id}:generation", "ticket:seat-map:{$id}:entries", "ticket:seat-reservation:$id:$seat")
                kubectl("exec", "statefulset/redis", "--", "redis-cli", "-e", "DEL", *keys.toTypedArray()).checked()
            }
        }
        smoke.onFailure { error -> cleanup.exceptionOrNull()?.let(error::addSuppressed) }.getOrThrow()
        cleanup.getOrThrow()
    }

    private fun sql(statement: String): String =
        kubectl("exec", "-i", "statefulset/postgres", "--", "sh", "-ec", """
            exec psql -X -qAt -v ON_ERROR_STOP=1 -U "${'$'}POSTGRES_USER" -d "${'$'}POSTGRES_DB"
        """.trimIndent(), input = statement).checked()

    private fun kubectl(vararg args: String, input: String = "", timeout: Long = 30) =
        ComposeStack.command(*kube.toTypedArray(), *args, input = input, timeout = timeout)

    private fun withEndpoint(action: (String) -> Unit) {
        System.getenv("TICKET_K8S_BASE_URL")?.let { return action(it.trimEnd('/')) }
        val proxy = ProcessBuilder(kube + listOf("proxy", "--address", "127.0.0.1", "--port", "0"))
            .directory(ComposeStack.root.toFile()).redirectErrorStream(true).start()
        val ready = CompletableFuture<Int>()
        val output = CompletableFuture.runAsync {
            proxy.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    PROXY_PORT.find(line)?.let { ready.complete(it.groupValues[1].toInt()) }
                    if (line.startsWith("error:")) ready.completeExceptionally(IllegalStateException(line))
                }
            }
            ready.completeExceptionally(IllegalStateException("kubectl proxy exited before becoming ready"))
        }
        try {
            val port = ready.get(15, TimeUnit.SECONDS)
            action("http://127.0.0.1:$port/api/v1/namespaces/$namespace/services/ticket:http/proxy")
        } finally {
            proxy.destroy()
            if (!proxy.waitFor(2, TimeUnit.SECONDS)) proxy.destroyForcibly()
            runCatching { output.get(3, TimeUnit.SECONDS) }
        }
    }

    companion object {
        private val PROXY_PORT = Regex("Starting to serve on 127\\.0\\.0\\.1:(\\d+)")
    }
}
