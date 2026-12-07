package org.study.queue

import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import org.springframework.web.server.ResponseStatusException
import tools.jackson.core.JacksonException
import tools.jackson.databind.json.JsonMapper
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

data class AdmissionClaims(val performanceId: String, val userId: String, val expiresAt: Long)

@Component
class AdmissionTokens(
    @Value("\${ticket.queue.signing-secret}") secret: String,
    private val clock: Clock,
    private val mapper: JsonMapper,
) {
    private val key = SecretKeySpec(secret.also {
        require(it.isNotBlank()) { "Set TICKET_QUEUE_SIGNING_SECRET to a shared, private value" }
    }.toByteArray(Charsets.UTF_8), "HmacSHA256")
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()

    fun issue(performanceId: String, userId: String, expiresAt: Instant): String {
        val claims = AdmissionClaims(performanceId, userId, expiresAt.toEpochMilli())
        val payload = encoder.encodeToString(mapper.writeValueAsBytes(claims))
        return "$payload.${encoder.encodeToString(sign(payload))}"
    }

    fun requireValid(token: String?, performanceId: String, userId: String) {
        if (!isValid(token, performanceId, userId)) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "A valid admission token is required")
        }
    }

    fun isValid(token: String?, performanceId: String, userId: String): Boolean {
        if (token.isNullOrEmpty()) return false
        val separator = token.indexOf('.')
        if (separator <= 0 || separator == token.lastIndex || separator != token.lastIndexOf('.')) return false
        val payload = token.substring(0, separator)
        val signature = token.substring(separator + 1)
        return try {
            val supplied = decoder.decode(signature)
            if (encoder.encodeToString(supplied) != signature || !MessageDigest.isEqual(sign(payload), supplied)) return false
            val data = decoder.decode(payload)
            if (encoder.encodeToString(data) != payload) return false
            val claims = mapper.readValue(data, AdmissionClaims::class.java) ?: return false
            claims.performanceId == performanceId && claims.userId == userId && claims.expiresAt > clock.millis()
        } catch (_: IllegalArgumentException) {
            false
        } catch (_: JacksonException) {
            false
        }
    }

    private fun sign(payload: String): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(key)
        doFinal(payload.toByteArray(Charsets.US_ASCII))
    }
}
