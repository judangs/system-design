package org.study.events

import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Profile
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.util.concurrent.TimeUnit

fun interface BookingEventPublisher {
    // Return only after the broker acknowledges the record.
    fun publish(event: BookingConfirmedEvent)
}

@Component
@Profile("events-relay")
class KafkaBookingEventPublisher(
    private val kafka: KafkaTemplate<Any, Any>,
    private val mapper: JsonMapper,
) : BookingEventPublisher {
    override fun publish(event: BookingConfirmedEvent) {
        val future = kafka.send(BOOKING_EVENTS_TOPIC, event.performanceId, mapper.writeValueAsString(event))
        try {
            future.get(6, TimeUnit.SECONDS)
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw error
        }
    }
}

@Service
@Profile("events-relay")
class OutboxRelayWorker(
    private val outbox: BookingOutboxRepository,
    private val publisher: BookingEventPublisher,
    private val clock: Clock,
) {
    @Transactional(rollbackFor = [Exception::class])
    fun publishNext(): Boolean {
        val entry = outbox.claimPending().firstOrNull() ?: return false
        publisher.publish(entry.toEvent())
        entry.publishedAt = clock.instant()
        return true
    }
}

@Component
@Profile("events-relay")
class OutboxRelay(private val worker: OutboxRelayWorker) {
    private val logger = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${ticket.events.relay-delay-ms:500}")
    fun tick() {
        try {
            repeat(50) {
                if (!worker.publishNext()) return
            }
        } catch (error: Exception) {
            logger.warn("Booking event relay will retry unpublished rows", error)
        }
    }
}
