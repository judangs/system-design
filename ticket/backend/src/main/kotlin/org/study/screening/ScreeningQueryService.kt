package org.study.screening

import com.fasterxml.jackson.annotation.JsonInclude
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import org.study.demo.LocalDemoRounds
import org.study.demo.SEED_PERFORMANCE_ID
import java.time.Clock
import java.time.Instant

data class Performance(
    val id: String,
    val title: String,
    val startsAt: Instant,
    @get:JsonInclude(JsonInclude.Include.NON_NULL) val localDemo: Boolean? = null,
)
enum class SeatStatus { AVAILABLE, HELD, SOLD }
data class SeatView(val id: String, val row: String, val number: Int, val status: SeatStatus)
data class SeatMap(val performanceId: String, val seats: List<SeatView>)
data class SeatSnapshot(val seatMap: SeatMap, val sampledAt: Instant, val nextExpiry: Instant?)

@Service
class ScreeningQueryService(
    private val performances: PerformanceRepository,
    private val seats: SeatRepository,
    private val clock: Clock,
    private val localDemo: LocalDemoRounds? = null,
) {
    fun listPerformances(): List<Performance> {
        val demo = localDemo?.currentPerformance()
        return performances.listPublicCatalog().map { if (demo != null && it.id == SEED_PERFORMANCE_ID) demo else it.toPerformance() }
    }

    fun seatMap(performanceId: String): SeatMap = seatSnapshot(performanceId).seatMap

    fun seatSnapshot(performanceId: String): SeatSnapshot {
        val sampledAt = clock.instant()
        if (!performances.existsById(performanceId)) {
            throw ResponseStatusException(HttpStatus.NOT_FOUND, "Performance not found")
        }
        val seatRows = seats.listSeats(performanceId)
        val now = clock.instant()
        val views = seatRows.map { seat ->
            SeatView(seat.seatKey.seatId, seat.rowLabel, seat.seatNumber, seat.statusAt(now))
        }
        val nextExpiry = seatRows.asSequence().filter { it.status == SeatStatus.HELD }
            .mapNotNull { it.expiresAt }.filter { it.isAfter(now) }.minOrNull()
        return SeatSnapshot(SeatMap(performanceId, views), sampledAt, nextExpiry)
    }
}
