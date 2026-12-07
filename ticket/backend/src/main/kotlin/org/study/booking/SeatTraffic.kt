package org.study.booking

import io.micrometer.core.instrument.MeterRegistry
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import org.study.payment.PaymentBooking
import org.study.payment.PaymentOutcome
import org.study.screening.RedisSeatStore
import org.study.screening.SeatReservation
import java.util.UUID

private val RESERVATION_RECHECK_DELAYS_MS = listOf(10L, 40L, 100L, 150L)

@Service
class SeatTraffic(
    private val bookings: BookingService,
    private val redis: RedisSeatStore,
    meterRegistry: MeterRegistry,
) {
    private val holdDbCount = meterRegistry.counter("ticket.hold.db")

    fun hold(performanceId: String, seatId: String, userId: String): Hold {
        val token = UUID.randomUUID().toString()
        val reservation = reserve(performanceId, seatId, userId, token)
        if (reservation == SeatReservation.OTHER_OWNER) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "Seat is already held or sold")
        }
        // A timed-out command might still have set our token; only compare-and-change it.
        val mayOwnToken = reservation != SeatReservation.SAME_OWNER
        val hold = try {
            holdDbCount.increment()
            bookings.hold(performanceId, seatId, userId)
        } catch (error: RuntimeException) {
            if (mayOwnToken) redis.release(performanceId, seatId, token)
            throw error
        }
        // BookingService returned after its transaction committed.
        if (hold.created) redis.invalidate(performanceId)
        if (mayOwnToken) redis.promote(performanceId, seatId, token, hold.expiresAt.toEpochMilli())
        return hold
    }

    fun processMockPayment(bookingId: UUID, outcome: PaymentOutcome): PaymentBooking {
        val result = bookings.processMockPayment(bookingId, outcome)
        if (result.seatChanged) redis.invalidate(result.performanceId)
        return result
    }

    private fun reserve(performanceId: String, seatId: String, userId: String, token: String): SeatReservation {
        var result = redis.reserve(performanceId, seatId, userId, token)
        // A competing provisional token does not prove the current PostgreSQL owner.
        for (delay in RESERVATION_RECHECK_DELAYS_MS) {
            if (result != SeatReservation.OTHER_PENDING) return result
            try {
                Thread.sleep(delay)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return SeatReservation.UNCERTAIN
            }
            result = redis.reserve(performanceId, seatId, userId, token)
        }
        return result
    }
}
