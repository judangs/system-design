package org.study.events

import io.kotest.assertions.withClue
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.time.Duration
import java.util.UUID
import org.springframework.http.HttpMethod.POST
import org.study.infra.ComposeStack
import org.study.support.IntegrationEnvironment
import org.study.support.RequiredEnvironment
import org.study.support.requireTestEnvironment

@EnabledIf(RequiredEnvironment::class)
@IntegrationEnvironment("TICKET_TEST_EVENTS")
class BookingEventsIntegrationTests : BehaviorSpec() {
    private fun runningEventStack() {
        ComposeStack.assumeRunning()
        val result = runCatching { eventsCompose("ps", "--status", "running", "--services") }.getOrNull()
        requireTestEnvironment(result != null && result.exit == 0, "실행 환경 확인 실패 (${result?.output ?: "Docker에 연결할 수 없다"})")
        requireTestEnvironment(listOf("kafka", "events-relay", "events-notifier").all { it in result!!.output.lines() },
            "Compose를 events 프로필로 실행해야 한다")
        val broker = runCatching {
            eventsCompose("exec", "-T", "kafka", "$KAFKA_BIN/kafka-topics.sh", "--bootstrap-server",
                BOOTSTRAP, "--list", timeout = 10)
        }.getOrNull()
        requireTestEnvironment(broker?.exit == 0, "Kafka 브로커가 준비되지 않았다")
        await("the healthy broker to have the $TOPIC topic", seconds = 25) {
            runCatching {
                eventsCompose("exec", "-T", "kafka", "$KAFKA_BIN/kafka-topics.sh", "--bootstrap-server",
                    BOOTSTRAP, "--describe", "--topic", TOPIC, timeout = 5).exit == 0
            }.getOrDefault(false)
        }
    }

    init {
        given("Kafka와 예매 알림 워커가 실행 중이다") {
            `when`("결제를 한 건 확정한다") {
                then("예매 확정 이벤트와 사용자 알림이 각각 한 건 생성된다") {
                    runningEventStack()
                    ComposeStack.seatFixture { performance ->
                        val booking = confirm(performance)
                        successfulCallback(booking)
                        val event = awaitNotification(booking)
                        eventCount(booking).shouldBe(1)
                        notificationCount(booking).shouldBe(1)
                        notificationEventId(booking).shouldBe(event.id)
                        event.payload["performanceId"].asString().shouldBe(performance)
                    }
                }
            }

            `when`("Kafka를 정지한 동안 결제를 확정한 뒤 Kafka를 복구한다") {
                then("예매는 즉시 확정되고 대기 중인 이벤트는 복구 뒤 발행된다") {
                    runningEventStack()
                    ComposeStack.seatFixture { performance ->
                        val booking = try {
                            eventsCompose("stop", "-t", "2", "kafka").checked()
                            val confirmed = confirm(performance)
                            ComposeStack.sql("SELECT count(*) FROM bookings WHERE id = '$confirmed';").shouldBe("1")
                            val pending = event(confirmed)
                            withClue("콜백은 예매 확정과 같은 트랜잭션에 outbox 행을 저장해야 한다") { pending.shouldNotBeNull() }
                            withClue("Kafka가 정지한 동안에는 outbox 행이 발행 완료 상태일 수 없다") { pending!!.published.shouldBe(false) }
                            notificationCount(confirmed).shouldBe(0)
                            confirmed
                        } finally {
                            restore("kafka")
                        }
                        val published = awaitNotification(booking)
                        notificationEventId(booking).shouldBe(published.id)
                        eventCount(booking).shouldBe(1)
                    }
                }
            }

            `when`("알림 소비자가 정지한 동안 새 예매를 확정한 뒤 소비자를 재시작한다") {
                then("마지막 커밋 오프셋부터 이어서 처리해 두 예매의 알림을 모두 받는다") {
                    runningEventStack()
                    ComposeStack.seatFixture { performance ->
                        addSecondSeat(performance)
                        val earlier = confirm(performance)
                        awaitNotification(earlier)
                        await("notifier to commit its latest completed offset") {
                            groupProgress()?.let { it.current > 0 && it.current == it.end } == true
                        }
                        val committedBefore = requireNotNull(groupProgress()).current
                        val later = try {
                            eventsCompose("stop", "-t", "2", "events-notifier").checked()
                            val confirmed = confirm(performance, "A2")
                            await("relay to publish during notifier outage") { event(confirmed)?.published == true }
                            notificationCount(confirmed).shouldBe(0)
                            withClue("알림 소비자가 정지한 동안에는 커밋 오프셋이 유지되어야 한다") { groupProgress()?.current.shouldBe(committedBefore) }
                            confirmed
                        } finally {
                            restore("events-notifier")
                        }
                        awaitNotification(later)
                        await("notifier to advance past the stopped-consumer offset") { (groupProgress()?.current ?: -1) > committedBefore }
                        notificationCount(earlier).shouldBe(1)
                        notificationCount(later).shouldBe(1)
                    }
                }
            }

            `when`("이미 처리한 예매 이벤트를 다시 발행한다") {
                then("사용자 알림은 한 건만 남는다") {
                    runningEventStack()
                    ComposeStack.seatFixture { performance ->
                        addSecondSeat(performance)
                        val original = confirm(performance)
                        val published = awaitNotification(original)
                        eventsCompose(
                            "exec", "-T", "kafka", "$KAFKA_BIN/kafka-console-producer.sh", "--bootstrap-server", BOOTSTRAP,
                            "--topic", TOPIC, "--property", "parse.key=true", "--property", "key.separator=|",
                            "--sync", "--producer-property", "acks=all",
                            input = "$performance|${published.payload}\n",
                        ).checked()

                        // The same performance key keeps the sentinel behind the duplicate on one partition.
                        val sentinel = confirm(performance, "A2")
                        awaitNotification(sentinel)
                        notificationCount(original).shouldBe(1)
                        notificationEventId(original).shouldBe(published.id)
                    }
                }
            }
        }
    }

    private fun confirm(performance: String, seat: String = "A1"): String {
        val actor = "events-${UUID.randomUUID()}"
        val holds = "/api/performances/$performance/seats/$seat/holds"
        val held = ComposeStack.request(holds, POST, ComposeStack.admitted(performance, actor))
        withClue(held.body) { held.status.shouldBe(201) }
        val holdId = held.json()["id"].asString()
        val pending = ComposeStack.request("$holds/$holdId/confirm", POST, mapOf(
            "X-User-Id" to actor, "Idempotency-Key" to UUID.randomUUID().toString(),
        ))
        withClue(pending.body) { pending.status.shouldBe(202) }
        pending.json()["status"].asString().shouldBe("PENDING")
        val booking = UUID.fromString(pending.json()["id"].asString()).toString()
        successfulCallback(booking)
        return booking
    }

    private fun successfulCallback(booking: String) {
        val token = System.getenv("TICKET_MOCK_PAYMENT_CALLBACK_TOKEN") ?: "local-mock-payment-token"
        val confirmed = ComposeStack.request("/api/mock-payments/$booking/callback", POST,
            mapOf("X-Mock-Payment-Token" to token), """{"outcome":"SUCCESS"}""")
        withClue(confirmed.body) { confirmed.status.shouldBe(200) }
        confirmed.json()["status"].asString().shouldBe("CONFIRMED")
        confirmed.json()["id"].asString().shouldBe(booking)
    }

    private fun addSecondSeat(performance: String) {
        ComposeStack.sql("INSERT INTO seats (performance_id, id, row_label, seat_number) VALUES ('$performance', 'A2', 'A', 2);")
    }

    private fun event(booking: String): OutboxEvent? {
        val result = ComposeStack.sql("""
            SELECT json_build_object(
                'eventId', event_id, 'bookingId', booking_id, 'performanceId', performance_id, 'userId', user_id,
                'confirmedAt', to_char(confirmed_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
                'published', published_at IS NOT NULL
            ) FROM booking_outbox WHERE booking_id = '$booking';
        """.trimIndent())
        if (result.isEmpty()) return null
        val data = ComposeStack.mapper.readTree(result)
        val payload = ComposeStack.mapper.createObjectNode().apply {
            for (field in listOf("eventId", "bookingId", "performanceId", "userId", "confirmedAt")) set(field, data[field])
        }
        return OutboxEvent(data["eventId"].asString(), data["published"].asBoolean(), payload)
    }

    private fun groupProgress(): GroupProgress? {
        val lines = eventsCompose("exec", "-T", "kafka", "$KAFKA_BIN/kafka-consumer-groups.sh",
            "--bootstrap-server", BOOTSTRAP, "--describe", "--group", "notifier", timeout = 15).checked().lines()
        val offsets = lines.map { it.trim().split(Regex("\\s+")) }
            .filter { it.size > 4 && it[0] == "notifier" && it[1] == TOPIC }
            .mapNotNull { fields -> fields[4].toLongOrNull()?.let { GroupProgress(fields[3].toLongOrNull() ?: 0, it) } }
        return offsets.takeIf { it.isNotEmpty() }?.let { positions ->
            GroupProgress(positions.sumOf { it.current }, positions.sumOf { it.end })
        }
    }

    private fun awaitNotification(booking: String): OutboxEvent {
        await("published outbox and one notification for $booking") {
            event(booking)?.published == true && notificationCount(booking) == 1
        }
        return requireNotNull(event(booking))
    }

    private fun eventCount(booking: String) =
        ComposeStack.sql("SELECT count(*) FROM booking_outbox WHERE booking_id = '$booking';").toInt()

    private fun notificationCount(booking: String) =
        ComposeStack.sql("SELECT count(*) FROM notifications WHERE booking_id = '$booking';").toInt()

    private fun notificationEventId(booking: String) =
        ComposeStack.sql("SELECT event_id FROM notifications WHERE booking_id = '$booking';")

    private fun restore(service: String) {
        eventsCompose("start", "--wait", "--wait-timeout", "60", service, timeout = 65).checked()
    }

    private fun eventsCompose(vararg args: String, input: String = "", timeout: Long = 45) =
        ComposeStack.compose("--profile", "events", *args, input = input, timeout = timeout)

    private fun await(description: String, seconds: Long = 60, ready: () -> Boolean) {
        val deadline = System.nanoTime() + Duration.ofSeconds(seconds).toNanos()
        while (System.nanoTime() < deadline) {
            if (ready()) return
            Thread.sleep(250)
        }
        throw AssertionError("Timed out waiting for $description")
    }

    private data class OutboxEvent(val id: String, val published: Boolean, val payload: tools.jackson.databind.JsonNode)
    private data class GroupProgress(val current: Long, val end: Long)

    companion object {
        private const val KAFKA_BIN = "/opt/kafka/bin"
        private const val BOOTSTRAP = "kafka:9092"
        private const val TOPIC = "booking-events"
    }
}
