package org.study.payment

import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import org.study.booking.BookingService
import org.study.booking.SeatTraffic
import java.security.MessageDigest
import java.util.UUID

data class MockPaymentCallbackRequest(val outcome: String)

@RestController
class MockPaymentController(
    private val bookingService: BookingService,
    @Value("\${ticket.mock-payment.callback-token}") callbackToken: String,
    private val seatTraffic: SeatTraffic? = null,
) {
    private val expectedToken = callbackToken.toByteArray()

    @PostMapping("/api/mock-payments/{bookingId}/callback", consumes = [MediaType.APPLICATION_JSON_VALUE])
    fun callback(
        @PathVariable("bookingId") bookingId: UUID,
        @RequestHeader("X-Mock-Payment-Token", required = false) token: String?,
        @RequestBody request: MockPaymentCallbackRequest,
    ): PaymentBooking {
        if (token.isNullOrBlank() || !MessageDigest.isEqual(expectedToken, token.toByteArray())) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "Mock payment callback token is missing or invalid")
        }
        val outcome = PaymentOutcome.entries.firstOrNull { it.name == request.outcome }
            ?: throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Outcome must be SUCCESS or FAILURE")
        return seatTraffic?.processMockPayment(bookingId, outcome)
            ?: bookingService.processMockPayment(bookingId, outcome)
    }
}
