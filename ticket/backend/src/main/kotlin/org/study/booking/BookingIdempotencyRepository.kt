package org.study.booking

import jakarta.persistence.Column
import jakarta.persistence.Embeddable
import jakarta.persistence.EmbeddedId
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException
import org.study.payment.PaymentBooking
import org.study.payment.PaymentStatus
import java.io.Serializable
import java.time.Instant
import java.util.UUID

@Embeddable
data class IdempotencyKey(
    @Column(name = "user_id") val userId: String,
    @Column(name = "key_value", length = 128) val key: String,
) : Serializable

@Entity
@Table(name = "booking_idempotency_keys")
class BookingIdempotencyEntity(
    @EmbeddedId val scope: IdempotencyKey,
    @Column(name = "performance_id") val performanceId: String,
    @Column(name = "seat_id") val seatId: String,
    @Column(name = "hold_id") val holdId: UUID,
) {
    @Column(name = "response_http_status")
    private var responseHttpStatus: Int? = null

    @Column(name = "response_booking_id")
    private var responseBookingId: UUID? = null

    @Enumerated(EnumType.STRING)
    @Column(name = "response_status")
    private var responseStatus: PaymentStatus? = null

    @Column(name = "response_confirmed_at")
    private var responseConfirmedAt: Instant? = null

    fun record(response: Confirmation) {
        responseHttpStatus = response.status.value()
        responseBookingId = response.booking.id
        responseStatus = response.booking.status
        responseConfirmedAt = response.booking.confirmedAt
    }

    fun replay(performanceId: String, seatId: String, holdId: UUID): Confirmation {
        if (this.performanceId != performanceId || this.seatId != seatId || this.holdId != holdId) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "Idempotency-Key is already bound to a different hold")
        }
        return Confirmation(
            HttpStatus.valueOf(requireNotNull(responseHttpStatus)),
            PaymentBooking(requireNotNull(responseBookingId), performanceId, seatId, requireNotNull(responseStatus), responseConfirmedAt),
        )
    }
}

interface BookingIdempotencyRepository : JpaRepository<BookingIdempotencyEntity, IdempotencyKey> {
    @Modifying
    @Query(
        """
        INSERT INTO booking_idempotency_keys (user_id, key_value, performance_id, seat_id, hold_id)
        VALUES (:userId, :keyValue, :performanceId, :seatId, :holdId)
        ON CONFLICT (user_id, key_value) DO NOTHING
        """,
        nativeQuery = true,
    )
    fun claim(
        @Param("userId") userId: String,
        @Param("keyValue") key: String,
        @Param("performanceId") performanceId: String,
        @Param("seatId") seatId: String,
        @Param("holdId") holdId: UUID,
    ): Int
}
