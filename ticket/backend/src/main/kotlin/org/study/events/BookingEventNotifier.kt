package org.study.events

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.springframework.context.annotation.Profile
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.kafka.support.Acknowledgment
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "notifications")
class NotificationEntity(
    @Id @Column(name = "event_id") val eventId: UUID,
    @Column(name = "booking_id") val bookingId: UUID,
    @Column(name = "performance_id") val performanceId: String,
    @Column(name = "user_id") val userId: String,
    @Column(name = "confirmed_at") val confirmedAt: Instant,
)

interface NotificationRepository : JpaRepository<NotificationEntity, UUID> {
    @Modifying
    @Query(
        """
        INSERT INTO notifications (event_id, booking_id, performance_id, user_id, confirmed_at)
        SELECT o.event_id, o.booking_id, o.performance_id, o.user_id, o.confirmed_at
        FROM booking_outbox o
        WHERE o.event_id = :eventId AND o.booking_id = :bookingId
            AND o.performance_id = :performanceId AND o.user_id = :userId
        ON CONFLICT (event_id) DO NOTHING
        """,
        nativeQuery = true,
    )
    fun recordIfBookingExists(
        @Param("eventId") eventId: UUID,
        @Param("bookingId") bookingId: UUID,
        @Param("performanceId") performanceId: String,
        @Param("userId") userId: String,
    ): Int
}

@Service
@Profile("events-notifier")
class NotificationWriter(private val notifications: NotificationRepository) {
    @Transactional
    fun record(event: BookingConfirmedEvent) {
        // A duplicate, or an event for a booking removed since delivery, has no new effect.
        notifications.recordIfBookingExists(event.eventId, event.bookingId, event.performanceId, event.userId)
    }
}

@Component
@Profile("events-notifier")
class BookingEventNotifier(
    private val writer: NotificationWriter,
    private val mapper: JsonMapper,
) {
    @KafkaListener(topics = [BOOKING_EVENTS_TOPIC], groupId = "notifier")
    fun onMessage(record: ConsumerRecord<String, String>, acknowledgment: Acknowledgment) {
        val event = requireNotNull(mapper.readValue(record.value(), BookingConfirmedEvent::class.java))
        require(record.key() == event.performanceId) { "Booking event key does not match its performance" }
        writer.record(event)
        acknowledgment.acknowledge()
    }
}
