package org.study.booking

import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import org.study.demo.LocalDemoRounds
import org.study.payment.PaymentBooking
import org.study.queue.AdmissionTokens
import org.study.requireUserId
import java.util.UUID

@RestController
class BookingController(
    private val bookingService: BookingService,
    private val seatTraffic: SeatTraffic? = null,
    private val admissionTokens: AdmissionTokens,
    private val localDemo: LocalDemoRounds? = null,
) {
    @PostMapping("/api/performances/{performanceId}/seats/{seatId}/holds")
    fun hold(
        @PathVariable("performanceId") performanceId: String,
        @PathVariable("seatId") seatId: String,
        @RequestHeader("X-User-Id") userId: String,
        @RequestHeader("X-Admission-Token", required = false) admissionToken: String?,
    ): ResponseEntity<Hold> {
        localDemo?.requireOpen(performanceId)
        val user = requireUserId(userId)
        admissionTokens.requireValid(admissionToken, performanceId, user)
        val hold = seatTraffic?.hold(performanceId, seatId, user) ?: bookingService.hold(performanceId, seatId, user)
        return if (hold.created) ResponseEntity.status(HttpStatus.CREATED).body(hold) else ResponseEntity.ok(hold)
    }

    @PostMapping("/api/performances/{performanceId}/seats/{seatId}/holds/{holdId}/confirm")
    fun confirm(
        @PathVariable("performanceId") performanceId: String,
        @PathVariable("seatId") seatId: String,
        @PathVariable("holdId") holdId: UUID,
        @RequestHeader("X-User-Id") userId: String,
        @RequestHeader("Idempotency-Key") idempotencyKey: String,
    ): ResponseEntity<PaymentBooking> {
        val key = idempotencyKey.trim()
        if (key.isEmpty() || key.length > 128) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Idempotency-Key must be between 1 and 128 characters")
        }
        val response = bookingService.confirm(performanceId, seatId, holdId, requireUserId(userId), key)
        return ResponseEntity.status(response.status).body(response.booking)
    }
}
