package org.study.screening

import jakarta.persistence.Column
import jakarta.persistence.Embeddable
import jakarta.persistence.EmbeddedId
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.LockModeType
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.io.Serializable
import java.time.Instant
import java.util.UUID

@Embeddable
data class SeatKey(
    @Column(name = "performance_id") val performanceId: String,
    @Column(name = "id") val seatId: String,
) : Serializable

@Entity
@Table(name = "seats")
class SeatEntity(
    @EmbeddedId val seatKey: SeatKey,
    @Column(name = "row_label") val rowLabel: String,
    @Column(name = "seat_number") val seatNumber: Int,
    @Enumerated(EnumType.STRING) var status: SeatStatus,
    @Column(name = "hold_id") var holdId: UUID?,
    @Column(name = "held_by") var heldBy: String?,
    @Column(name = "hold_expires_at") var expiresAt: Instant?,
) {
    fun statusAt(now: Instant): SeatStatus =
        if (status == SeatStatus.HELD && !now.isBefore(requireNotNull(expiresAt))) SeatStatus.AVAILABLE else status

    fun placeHold(id: UUID, userId: String, expiresAt: Instant) {
        status = SeatStatus.HELD
        holdId = id
        heldBy = userId
        this.expiresAt = expiresAt
    }

    fun markSold() {
        status = SeatStatus.SOLD
        holdId = null
        heldBy = null
        expiresAt = null
    }
}

interface SeatRepository : JpaRepository<SeatEntity, SeatKey> {
    @Modifying
    @Query(value = """
        INSERT INTO seats (performance_id, id, row_label, seat_number)
        SELECT :performanceId, id, row_label, seat_number FROM seats WHERE performance_id = :seedId
    """, nativeQuery = true)
    fun insertDemoSeats(@Param("performanceId") performanceId: String, @Param("seedId") seedId: String): Int

    @Query("SELECT s FROM SeatEntity s WHERE s.seatKey.performanceId = :performanceId ORDER BY s.rowLabel, s.seatNumber")
    fun listSeats(@Param("performanceId") performanceId: String): List<SeatEntity>

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM SeatEntity s WHERE s.seatKey.performanceId = :performanceId AND s.seatKey.seatId = :seatId")
    fun lockSeat(@Param("performanceId") performanceId: String, @Param("seatId") seatId: String): SeatEntity?
}
