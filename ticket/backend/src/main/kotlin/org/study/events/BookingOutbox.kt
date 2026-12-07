package org.study.events

import com.fasterxml.jackson.annotation.JsonFormat
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

data class BookingConfirmedEvent(
    val eventId: UUID,
    val bookingId: UUID,
    val performanceId: String,
    val userId: String,
    @get:JsonFormat(shape = JsonFormat.Shape.STRING) val confirmedAt: Instant,
)

fun interface BookingOutbox {
    fun append(bookingId: UUID, performanceId: String, userId: String, confirmedAt: Instant)
}

@Entity
@Table(name = "booking_outbox")
class BookingOutboxEntity(
    @Id @Column(name = "event_id") val eventId: UUID,
    @Column(name = "booking_id") val bookingId: UUID,
    @Column(name = "performance_id") val performanceId: String,
    @Column(name = "user_id") val userId: String,
    @Column(name = "confirmed_at") val confirmedAt: Instant,
) {
    @Column(name = "published_at")
    var publishedAt: Instant? = null

    fun toEvent() = BookingConfirmedEvent(eventId, bookingId, performanceId, userId, confirmedAt)
}

interface BookingOutboxRepository : JpaRepository<BookingOutboxEntity, UUID> {
    // Flush the new booking before the outbox row's foreign key is checked.
    @Modifying(flushAutomatically = true)
    @Query(
        """
        INSERT INTO booking_outbox (event_id, booking_id, performance_id, user_id, confirmed_at)
        VALUES (:eventId, :bookingId, :performanceId, :userId, :confirmedAt)
        """,
        nativeQuery = true,
    )
    fun insert(
        @Param("eventId") eventId: UUID,
        @Param("bookingId") bookingId: UUID,
        @Param("performanceId") performanceId: String,
        @Param("userId") userId: String,
        @Param("confirmedAt") confirmedAt: Instant,
    ): Int

    @Query(
        """
        SELECT event_id, booking_id, performance_id, user_id, confirmed_at, published_at
        FROM booking_outbox
        WHERE published_at IS NULL
        ORDER BY confirmed_at, event_id
        LIMIT 1
        FOR UPDATE SKIP LOCKED
        """,
        nativeQuery = true,
    )
    fun claimPending(): List<BookingOutboxEntity>
}

@Service
class JpaBookingOutbox(private val rows: BookingOutboxRepository) : BookingOutbox {
    @Transactional(propagation = Propagation.MANDATORY)
    override fun append(bookingId: UUID, performanceId: String, userId: String, confirmedAt: Instant) {
        rows.insert(UUID.randomUUID(), bookingId, performanceId, userId, confirmedAt)
    }
}
