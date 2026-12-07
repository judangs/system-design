package org.study.demo

import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.LockModeType
import jakarta.persistence.Table
import org.springframework.beans.factory.annotation.Value
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import org.study.requireUserId
import org.study.screening.Performance
import org.study.screening.PerformanceRepository
import org.study.screening.SeatRepository

@Entity
@Table(name = "local_demo_round")
class LocalDemoRound(@Id val id: Int, var generation: Long)

interface LocalDemoRoundRepository : JpaRepository<LocalDemoRound, Int> {
    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("SELECT r FROM LocalDemoRound r WHERE r.id = 1")
    fun lockCurrentForActivity(): LocalDemoRound

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM LocalDemoRound r WHERE r.id = 1")
    fun lockCurrentForReset(): LocalDemoRound
}

internal const val LOCAL_DEMO_PREFIX = "local-demo-"
internal const val SEED_PERFORMANCE_ID = "p1"

data class LocalDemoStatus(val enabled: Boolean)

@Service
class LocalDemoRounds(
    private val rounds: LocalDemoRoundRepository,
    private val performances: PerformanceRepository,
    private val seats: SeatRepository,
    @Value("\${ticket.local-demo.enabled:false}") private val enabled: Boolean,
) {
    fun status(): LocalDemoStatus = LocalDemoStatus(enabled)

    @Transactional
    fun currentPerformance(): Performance? =
        if (enabled) ensurePerformance(rounds.lockCurrentForActivity().generation) else null

    @Transactional
    fun reset(): Performance {
        if (!enabled) throw ResponseStatusException(HttpStatus.NOT_FOUND)
        val round = rounds.lockCurrentForReset()
        round.generation++
        return ensurePerformance(round.generation)
    }

    fun requireOpen(performanceId: String, forWrite: Boolean = false) {
        if (!isOpen(performanceId, forWrite)) {
            throw ResponseStatusException(HttpStatus.GONE, "This local booking round has been reset")
        }
    }

    fun isOpen(performanceId: String, forWrite: Boolean): Boolean {
        if (!performanceId.startsWith(LOCAL_DEMO_PREFIX)) return true
        if (!enabled) return false
        val round = if (forWrite) rounds.lockCurrentForActivity() else rounds.findById(1).orElseThrow()
        return performanceId == "$LOCAL_DEMO_PREFIX${round.generation}"
    }

    private fun ensurePerformance(generation: Long): Performance {
        val id = "$LOCAL_DEMO_PREFIX$generation"
        val existing = performances.findById(id).orElse(null)
        if (existing != null) return existing.toPerformance().copy(localDemo = true)
        if (performances.insertDemoPerformance(id, SEED_PERFORMANCE_ID) == 1) {
            check(seats.insertDemoSeats(id, SEED_PERFORMANCE_ID) > 0) { "The seed performance needs seats" }
        }
        return performances.findById(id).orElseThrow().toPerformance().copy(localDemo = true)
    }
}

@RestController
class LocalDemoController(private val rounds: LocalDemoRounds) {
    @GetMapping("/api/local-demo")
    fun status(): ResponseEntity<LocalDemoStatus> =
        ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(rounds.status())

    @PostMapping("/api/local-demo/reset")
    fun reset(@RequestHeader("X-User-Id") userId: String): Performance {
        requireUserId(userId)
        return rounds.reset()
    }
}
