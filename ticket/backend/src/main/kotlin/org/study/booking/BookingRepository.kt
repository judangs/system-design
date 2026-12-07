package org.study.booking

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.study.payment.PaymentBooking
import org.study.payment.PaymentStatus
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "bookings")
class BookingEntity(
    @Column(name = "performance_id") val performanceId: String,
    @Column(name = "seat_id") val seatId: String,
    @Column(name = "hold_id") val holdId: UUID,
    @Column(name = "user_id") val userId: String,
    @Column(name = "confirmed_at") val confirmedAt: Instant,
    @Id val id: UUID,
) {
    fun toBooking() = PaymentBooking(id, performanceId, seatId, PaymentStatus.CONFIRMED, confirmedAt)
}

interface BookingRepository : JpaRepository<BookingEntity, UUID> {
    fun findByPerformanceIdAndSeatIdAndHoldIdAndUserId(
        performanceId: String, seatId: String, holdId: UUID, userId: String,
    ): BookingEntity?
}
