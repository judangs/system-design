package org.study.screening

import org.springframework.stereotype.Service
import tools.jackson.core.JacksonException
import tools.jackson.databind.json.JsonMapper
import java.time.Clock

data class SeatMapResponse(val seatMap: SeatMap, val hit: Boolean)
data class CachedSeatMap(val seatMap: SeatMap, val deadlineMillis: Long)

@Service
class SeatMapCache(
    private val screening: ScreeningQueryService,
    private val redis: RedisSeatStore,
    private val mapper: JsonMapper,
    private val clock: Clock,
) {
    fun seatMap(performanceId: String): SeatMapResponse {
        val entry = redis.read(performanceId)
        val cached = entry?.payload?.takeIf { it.isNotEmpty() }?.let(::decode)
        if (cached != null && cached.deadlineMillis > clock.millis()) {
            return SeatMapResponse(cached.seatMap, true)
        }

        val snapshot = screening.seatSnapshot(performanceId)
        val freshUntil = snapshot.sampledAt.plusSeconds(5)
        val deadline = minOf(freshUntil, snapshot.nextExpiry ?: freshUntil).toEpochMilli()
        if (entry != null && deadline > clock.millis()) {
            val payload = mapper.writeValueAsString(CachedSeatMap(snapshot.seatMap, deadline))
            redis.fill(performanceId, entry.generation, payload, deadline)
        }
        return SeatMapResponse(snapshot.seatMap, false)
    }

    private fun decode(payload: String): CachedSeatMap? =
        try {
            mapper.readValue(payload, CachedSeatMap::class.java)
        } catch (_: JacksonException) {
            null
        }
}
