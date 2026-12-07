package org.study.infra

import org.study.support.requireTestEnvironment
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.test.web.servlet.client.RestTestClient
import org.study.queue.AdmissionTokens
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.KotlinModule
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

internal object ComposeStack {
    val root: Path = generateSequence(Path.of("").toAbsolutePath()) { it.parent }
        .flatMap { sequenceOf(it, it.resolve("ticket")) }
        .first { Files.isRegularFile(it.resolve("docker-compose.yml")) && Files.isRegularFile(it.resolve("backend/build.gradle.kts")) }
    val apps = setOf("app1", "app2", "app3")
    val mapper: JsonMapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
    private val baseUrl = System.getenv("TICKET_TEST_URL")?.trimEnd('/') ?: "http://127.0.0.1:8080"
    private val http by lazy {
        HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(3)).build()
    }
    private val spring by lazy {
        RestTestClient.bindToServer(JdkClientHttpRequestFactory(http).apply {
            setReadTimeout(Duration.ofSeconds(10))
        }).baseUrl(baseUrl).build()
    }
    private val tokens by lazy {
        AdmissionTokens(checkNotNull(System.getenv("TICKET_QUEUE_SIGNING_SECRET")), Clock.systemUTC(), mapper)
    }

    data class Command(val exit: Int, val output: String) {
        fun checked(): String {
            check(exit == 0) { output }
            return output.trim()
        }
    }

    data class Reply(val status: Int, val headers: HttpHeaders, val body: String) {
        fun json(): JsonNode = mapper.readTree(body)
    }

    fun command(vararg args: String, input: String = "", timeout: Long = 45,
                environment: Map<String, String> = emptyMap()): Command {
        val builder = ProcessBuilder(*args).directory(root.toFile()).redirectErrorStream(true)
        builder.environment().putAll(environment)
        val process = builder.start()
        val output = CompletableFuture.supplyAsync { process.inputStream.bufferedReader().use { it.readText() } }
        process.outputStream.bufferedWriter().use { it.write(input) }
        if (!process.waitFor(timeout, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            error("Command timed out: ${args.take(3).joinToString(" ")}")
        }
        return Command(process.exitValue(), output.get(5, TimeUnit.SECONDS))
    }

    fun compose(vararg args: String, input: String = "", timeout: Long = 45): Command =
        command("docker", "compose", *args, input = input, timeout = timeout)

    fun config(): JsonNode = mapper.readTree(command("docker", "compose", "config", "--format", "json",
        environment = mapOf("TICKET_QUEUE_SIGNING_SECRET" to "config-rendering-test-secret")).checked())

    fun assumeRunning() {
        val result = runCatching { compose("ps", "--status", "running", "--services") }.getOrNull()
        requireTestEnvironment(result != null && result.exit == 0, "실행 환경 확인 실패 (${result?.output ?: "Docker에 연결할 수 없다"})")
        requireTestEnvironment((apps + setOf("redis", "nginx", "postgres")).all { it in result!!.output.lines() },
            "Compose의 앱과 의존 서비스를 모두 실행해야 한다")
    }

    fun admitted(performance: String, user: String): Map<String, String> = mapOf(
        "X-User-Id" to user,
        "X-Admission-Token" to tokens.issue(performance, user, Instant.now().plusSeconds(120)),
    )

    fun request(path: String, method: HttpMethod = HttpMethod.GET,
                headers: Map<String, String> = emptyMap(), body: String? = null): Reply {
        val request = spring.method(method).uri(path).headers { target ->
            headers.forEach { (key, value) -> target.set(key, value) }
        }
        if (body != null) request.contentType(MediaType.APPLICATION_JSON).body(body)
        val response = request.exchange().expectBody().returnResult()
        return Reply(response.status.value(), response.responseHeaders, response.responseBody?.decodeToString().orEmpty())
    }

    // RestTestClient is synchronous; enqueue the whole burst on the same nonblocking HTTP transport.
    fun burst(path: String, method: HttpMethod, headers: List<Map<String, String>>): List<Reply> {
        val requests = headers.map { fields ->
            val request = HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(Duration.ofSeconds(30))
                .method(method.name(), HttpRequest.BodyPublishers.noBody())
            fields.forEach { (name, value) -> request.header(name, value) }
            http.sendAsync(request.build(), HttpResponse.BodyHandlers.ofString())
        }
        CompletableFuture.allOf(*requests.toTypedArray()).get(35, TimeUnit.SECONDS)
        return requests.map { future ->
            val result = future.join()
            val fields = HttpHeaders()
            result.headers().map().forEach { (key, values) -> values.forEach { fields.add(key, it) } }
            Reply(result.statusCode(), fields, result.body())
        }
    }

    fun sql(statement: String): String = compose(
        "exec", "-T", "postgres", "psql", "-X", "-qAt", "-v", "ON_ERROR_STOP=1", "-U", "ticket", "-d", "ticket",
        input = statement,
    ).checked()

    fun redis(vararg args: String): String = compose("exec", "-T", "redis", "redis-cli", "-e", "--raw", *args).checked()

    fun <T> seatFixture(action: (String) -> T): T {
        val id = "spring-it-${UUID.randomUUID()}"
        sql("""
            BEGIN;
            INSERT INTO performances (id, title, starts_at) VALUES ('$id', 'Spring test', now());
            INSERT INTO seats (performance_id, id, row_label, seat_number) VALUES ('$id', 'A1', 'A', 1);
            COMMIT;
        """.trimIndent())
        try {
            return action(id)
        } finally {
            sql("""
                BEGIN;
                DELETE FROM booking_idempotency_keys WHERE performance_id = '$id';
                DELETE FROM payment_attempts WHERE performance_id = '$id';
                DELETE FROM bookings WHERE performance_id = '$id';
                DELETE FROM seats WHERE performance_id = '$id';
                DELETE FROM performances WHERE id = '$id';
                COMMIT;
            """.trimIndent())
        }
    }
}
