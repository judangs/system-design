package org.study.booking

import com.fasterxml.jackson.annotation.JsonIgnore
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException
import org.study.demo.LocalDemoRounds
import org.study.events.BookingOutbox
import org.study.payment.PaymentAttemptEntity
import org.study.payment.PaymentAttemptRepository
import org.study.payment.PaymentBooking
import org.study.payment.PaymentOutcome
import org.study.payment.PaymentStatus
import org.study.screening.PerformanceRepository
import org.study.screening.SeatEntity
import org.study.screening.SeatRepository
import org.study.screening.SeatStatus
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

data class Hold(
    val id: UUID,
    val performanceId: String,
    val seatId: String,
    val expiresAt: Instant,
    @get:JsonIgnore val created: Boolean = true,
)
data class Confirmation(val status: HttpStatus, val booking: PaymentBooking)

@Service
class BookingService(
    private val performances: PerformanceRepository,
    private val seats: SeatRepository,
    private val bookings: BookingRepository,
    private val paymentAttempts: PaymentAttemptRepository,
    private val idempotencyKeys: BookingIdempotencyRepository,
    private val clock: Clock,
    private val outbox: BookingOutbox,
    private val localDemo: LocalDemoRounds? = null,
) {
    @Transactional
    fun hold(performanceId: String, seatId: String, userId: String): Hold {
        localDemo?.requireOpen(performanceId, forWrite = true)
        val seat = lockSeat(performanceId, seatId)
        val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
        val status = seat.statusAt(now)
        if (status == SeatStatus.HELD && seat.heldBy == userId) {
            return Hold(requireNotNull(seat.holdId), performanceId, seatId, requireNotNull(seat.expiresAt), created = false)
        }
        if (status != SeatStatus.AVAILABLE) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "Seat is already held or sold")
        }

        val hold = Hold(UUID.randomUUID(), performanceId, seatId, now.plus(Duration.ofMinutes(5)))
        seat.placeHold(hold.id, userId, hold.expiresAt)
        return hold
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    fun confirm(performanceId: String, seatId: String, holdId: UUID, userId: String, idempotencyKey: String): Confirmation {
        localDemo?.requireOpen(performanceId, forWrite = true)
        val claimed = idempotencyKeys.claim(userId, idempotencyKey, performanceId, seatId, holdId) == 1
        val entry = idempotencyKeys.findById(IdempotencyKey(userId, idempotencyKey)).orElseThrow()
        if (!claimed) return entry.replay(performanceId, seatId, holdId)

        val seat = lockSeat(performanceId, seatId)
        val response = beginPayment(seat, holdId, userId)
        entry.record(response)
        return response
    }

    private fun beginPayment(seat: SeatEntity, holdId: UUID, userId: String): Confirmation {
        val (performanceId, seatId) = seat.seatKey
        if (seat.status == SeatStatus.SOLD) {
            bookings.findByPerformanceIdAndSeatIdAndHoldIdAndUserId(performanceId, seatId, holdId, userId)
                ?.let { return Confirmation(HttpStatus.OK, it.toBooking()) }
        }

        val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
        if (seat.statusAt(now) != SeatStatus.HELD || seat.holdId != holdId) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "No active hold matches this request")
        }
        if (seat.heldBy != userId) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "Hold belongs to another user")
        }

        val pending = paymentAttempts.findFirstByHoldIdAndStatus(holdId, PaymentStatus.PENDING)
            ?: paymentAttempts.save(PaymentAttemptEntity(performanceId, seatId, holdId, userId))
        return Confirmation(HttpStatus.ACCEPTED, pending.toBooking())
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    fun processMockPayment(bookingId: UUID, outcome: PaymentOutcome): PaymentBooking {
        // Resolve only the immutable key here so JPA reads the attempt fresh after locking the seat.
        val (performanceId, seatId) = paymentAttempts.findSeatKeyById(bookingId)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Payment attempt not found")
        val openRound = localDemo?.isOpen(performanceId, forWrite = true) ?: true
        val seat = lockSeat(performanceId, seatId)
        val attempt = paymentAttempts.findById(bookingId).orElseThrow {
            ResponseStatusException(HttpStatus.NOT_FOUND, "Payment attempt not found")
        }
        if (attempt.status != PaymentStatus.PENDING) {
            val recordedOutcome = if (attempt.status == PaymentStatus.FAILED) PaymentOutcome.FAILURE else PaymentOutcome.SUCCESS
            if (outcome != recordedOutcome) {
                throw ResponseStatusException(HttpStatus.CONFLICT, "Payment attempt already has a different outcome")
            }
            return attempt.toBooking()
        }

        val now = clock.instant()
        when {
            outcome == PaymentOutcome.FAILURE -> attempt.settle(PaymentStatus.FAILED)
            !openRound || seat.statusAt(now) != SeatStatus.HELD || seat.holdId != attempt.holdId || seat.heldBy != attempt.userId ->
                attempt.settle(PaymentStatus.REFUND_REQUIRED)
            else -> {
                val confirmedAt = now.truncatedTo(ChronoUnit.MICROS)
                bookings.save(BookingEntity(performanceId, seatId, attempt.holdId, attempt.userId, confirmedAt, bookingId))
                seat.markSold()
                attempt.settle(PaymentStatus.CONFIRMED, confirmedAt)
                outbox.append(bookingId, performanceId, attempt.userId, confirmedAt)
            }
        }
        return attempt.toBooking().copy(seatChanged = attempt.status == PaymentStatus.CONFIRMED)
    }

    private fun lockSeat(performanceId: String, seatId: String): SeatEntity {
        seats.lockSeat(performanceId, seatId)?.let { return it }
        if (!performances.existsById(performanceId)) {
            throw ResponseStatusException(HttpStatus.NOT_FOUND, "Performance not found")
        }
        throw ResponseStatusException(HttpStatus.NOT_FOUND, "Seat not found")
    }
}
