package org.study.payment

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.study.screening.SeatKey
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "payment_attempts")
class PaymentAttemptEntity(
    @Column(name = "performance_id") val performanceId: String,
    @Column(name = "seat_id") val seatId: String,
    @Column(name = "hold_id") val holdId: UUID,
    @Column(name = "user_id") val userId: String,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    var id: UUID? = null
        protected set

    @Enumerated(EnumType.STRING)
    var status: PaymentStatus = PaymentStatus.PENDING
        protected set

    @Column(name = "confirmed_at")
    var confirmedAt: Instant? = null
        protected set

    fun settle(status: PaymentStatus, confirmedAt: Instant? = null) {
        this.status = status
        this.confirmedAt = confirmedAt
    }

    fun toBooking() = PaymentBooking(requireNotNull(id), performanceId, seatId, status, confirmedAt)
}

interface PaymentAttemptRepository : JpaRepository<PaymentAttemptEntity, UUID> {
    fun findFirstByHoldIdAndStatus(holdId: UUID, status: PaymentStatus): PaymentAttemptEntity?

    @Query("SELECT new org.study.screening.SeatKey(p.performanceId, p.seatId) FROM PaymentAttemptEntity p WHERE p.id = :id")
    fun findSeatKeyById(@Param("id") id: UUID): SeatKey?
}
