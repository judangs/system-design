package org.study.payment

import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonInclude
import java.time.Instant
import java.util.UUID

enum class PaymentStatus { PENDING, CONFIRMED, FAILED, REFUND_REQUIRED }
enum class PaymentOutcome { SUCCESS, FAILURE }
data class PaymentBooking(
    val id: UUID,
    val performanceId: String,
    val seatId: String,
    val status: PaymentStatus,
    @get:JsonInclude(JsonInclude.Include.ALWAYS) val confirmedAt: Instant?,
    @get:JsonIgnore val seatChanged: Boolean = false,
)
