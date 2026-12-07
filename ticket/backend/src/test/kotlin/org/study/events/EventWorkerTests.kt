package org.study.events

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.mockito.Mockito
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.kafka.support.Acknowledgment
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.KotlinModule

class EventWorkerTests : BehaviorSpec() {
    private val confirmedAt = Instant.parse("2027-01-01T00:00:00Z")
    private val ackedAt = confirmedAt.plusSeconds(10)
    private val event = BookingConfirmedEvent(
        UUID.fromString("0e0383a0-e995-4abb-a030-20b65df26c0a"),
        UUID.fromString("64439af2-0137-4ab7-9b2d-acb683da7c91"),
        "concert-1", "테스트-사용자", confirmedAt,
    )
    private val mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()

    init {
        given("예매 확정 이벤트가 outbox 발행을 기다린다") {
            `when`("아웃박스에 저장된 예매 확정 이벤트를 발행한다") {
                then("공연 ID를 Kafka 레코드 키로 사용하고 브로커 확인을 기다린다") {
                    val sent = ArrayBlockingQueue<List<Any>>(1)
                    val acknowledged = CompletableFuture<Void>()
                    @Suppress("UNCHECKED_CAST")
                    val kafka = Mockito.mock(KafkaTemplate::class.java) { invocation ->
                        if (invocation.method.name == "send") {
                            sent.add(invocation.arguments.toList())
                            acknowledged
                        } else Mockito.RETURNS_DEFAULTS.answer(invocation)
                    } as KafkaTemplate<Any, Any>
                    val publisher = KafkaBookingEventPublisher(kafka, mapper)
                    val worker = Executors.newSingleThreadExecutor()
                    try {
                        val result = worker.submit { publisher.publish(event) }
                        val request = requireNotNull(sent.poll(2, TimeUnit.SECONDS)) { "Kafka send was not called" }
                        request[0].shouldBe("booking-events")
                        request[1].shouldBe(event.performanceId)
                        mapper.readValue(request[2] as String, BookingConfirmedEvent::class.java).shouldBe(event)
                        shouldThrow<TimeoutException> { result.get(100, TimeUnit.MILLISECONDS) }
                        acknowledged.complete(null)
                        result.get(2, TimeUnit.SECONDS)
                    } finally {
                        worker.shutdownNow()
                    }
                }
            }

            `when`("브로커 전송에 실패한 뒤 다시 발행한다") {
                then("실패 시에는 완료로 표시하지 않고 같은 이벤트를 재시도한다") {
                    val row = BookingOutboxEntity(event.eventId, event.bookingId, event.performanceId, event.userId, event.confirmedAt)
                    val outbox = Mockito.mock(BookingOutboxRepository::class.java) { invocation ->
                        if (invocation.method.name == "claimPending") {
                            if (row.publishedAt == null) listOf(row) else emptyList()
                        } else Mockito.RETURNS_DEFAULTS.answer(invocation)
                    }
                    val sent = mutableListOf<BookingConfirmedEvent>()
                    val publisher = BookingEventPublisher { outgoing ->
                        sent += outgoing
                        if (sent.size == 1) throw IllegalStateException("first broker send failed")
                    }
                    val worker = OutboxRelayWorker(outbox, publisher, Clock.fixed(ackedAt, ZoneOffset.UTC))

                    val failed = runCatching { worker.publishNext() }
                    failed.getOrDefault(false).shouldBe(false)
                    sent.shouldBe(listOf(event))
                    row.publishedAt.shouldBe(null)
                    worker.publishNext().shouldBe(true)
                    row.publishedAt.shouldBe(ackedAt)
                    sent.shouldBe(listOf(event, event))
                    worker.publishNext().shouldBe(false)
                    sent.size.shouldBe(2)
                }
            }
        }

        given("예매 이벤트를 읽는 알림 소비자가 있다") {
            `when`("같은 예매 이벤트를 두 번 소비한다") {
                then("새 이벤트와 중복 이벤트 모두 DB 처리 뒤에 오프셋을 확인한다") {
                    val actions = mutableListOf<String>()
                    val written = mutableSetOf<UUID>()
                    val repository = Mockito.mock(NotificationRepository::class.java) { invocation ->
                        if (invocation.method.name != "recordIfBookingExists") {
                            return@mock Mockito.RETURNS_DEFAULTS.answer(invocation)
                        }
                        invocation.arguments.toList().shouldBe(listOf(event.eventId, event.bookingId, event.performanceId, event.userId))
                        actions += "store"
                        if (written.add(invocation.getArgument<UUID>(0))) 1 else 0
                    }
                    val notifier = BookingEventNotifier(NotificationWriter(repository), mapper)
                    val ack = Acknowledgment { actions += "ack" }

                    notifier.onMessage(record(), ack)
                    notifier.onMessage(record(), ack)
                    actions.shouldBe(listOf("store", "ack", "store", "ack"))
                    written.shouldBe(setOf(event.eventId))
                }
            }

            `when`("알림 DB 기록이 실패한다") {
                then("소비자는 오프셋을 확인하지 않는다") {
                    val repository = Mockito.mock(NotificationRepository::class.java) { invocation ->
                        if (invocation.method.name == "recordIfBookingExists") {
                            throw DataAccessResourceFailureException("notification write failed")
                        }
                        Mockito.RETURNS_DEFAULTS.answer(invocation)
                    }
                    val notifier = BookingEventNotifier(NotificationWriter(repository), mapper)
                    var acknowledgments = 0

                    shouldThrow<DataAccessResourceFailureException> {
                        notifier.onMessage(record(), Acknowledgment { acknowledgments++ })
                    }
                    acknowledgments.shouldBe(0)
                }
            }
        }
    }

    private fun record() = ConsumerRecord("booking-events", 0, 1L, event.performanceId, mapper.writeValueAsString(event))
}
