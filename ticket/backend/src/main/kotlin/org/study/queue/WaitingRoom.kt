package org.study.queue

import com.fasterxml.jackson.annotation.JsonFormat
import com.fasterxml.jackson.annotation.JsonInclude
import org.springframework.beans.factory.annotation.Value
import org.springframework.dao.DataAccessException
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import org.study.demo.LocalDemoRounds
import org.study.screening.PerformanceRepository
import java.time.Clock
import java.time.Instant

data class QueueTicket(val ticketNumber: Long)
data class QueueStatus(
    val ticketNumber: Long,
    val servingNumber: Long,
    val peopleAhead: Long,
    val retryAfterSeconds: Long,
    @get:JsonInclude(JsonInclude.Include.ALWAYS) val admissionToken: String?,
    @get:JsonInclude(JsonInclude.Include.ALWAYS)
    @get:JsonFormat(shape = JsonFormat.Shape.STRING) val admissionExpiresAt: Instant?,
)

@Service
class WaitingRoom(
    private val performanceRegistry: PerformanceRepository,
    private val queue: QueueStore,
    private val admissionTokens: AdmissionTokens,
    private val clock: Clock,
    @Value("\${ticket.queue.interval-ms}") private val intervalMs: Long,
    @Value("\${ticket.queue.batch-size}") private val batchSize: Long,
    @Value("\${ticket.queue.poll-seconds}") private val pollSeconds: Long,
    private val localDemo: LocalDemoRounds? = null,
) {
    private val initializeQueue = Any()

    init {
        require(intervalMs > 0 && batchSize > 0 && pollSeconds > 0) { "Queue timing and batch size must be positive" }
    }

    fun join(performanceId: String, userId: String): QueueTicket {
        localDemo?.requireOpen(performanceId)
        val existing = redisOperation {
            queue.join(performanceId, userId, clock.millis(), intervalMs, batchSize, initialize = false)
        }
        if (existing != 0L) return QueueTicket(existing)
        return synchronized(initializeQueue) {
            val warmed = redisOperation {
                queue.join(performanceId, userId, clock.millis(), intervalMs, batchSize, initialize = false)
            }
            if (warmed != 0L) return@synchronized QueueTicket(warmed)
            if (!performanceRegistry.existsById(performanceId)) {
                throw ResponseStatusException(HttpStatus.NOT_FOUND, "Performance not found")
            }
            QueueTicket(redisOperation {
                queue.join(performanceId, userId, clock.millis(), intervalMs, batchSize, initialize = true)
            })
        }
    }

    fun position(performanceId: String, userId: String): QueueStatus {
        localDemo?.requireOpen(performanceId)
        val current = redisOperation { queue.poll(performanceId, userId, clock.millis(), intervalMs, batchSize) }
        if (current.ticketNumber == 0L) {
            throw ResponseStatusException(HttpStatus.NOT_FOUND, "User has not joined the waiting room")
        }
        val expiry = current.expiresAtMillis.takeIf { it != 0L }?.let(Instant::ofEpochMilli)
        val token = expiry?.takeIf { it.isAfter(clock.instant()) }
            ?.let { admissionTokens.issue(performanceId, userId, it) }
        return QueueStatus(
            current.ticketNumber,
            current.servingNumber,
            maxOf(0L, current.ticketNumber - current.servingNumber - 1),
            pollSeconds,
            token,
            expiry,
        )
    }

    private inline fun <T> redisOperation(operation: () -> T): T =
        try {
            operation()
        } catch (error: DataAccessException) {
            throw ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "The waiting room is temporarily unavailable", error)
        }
}
