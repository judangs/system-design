package org.study.screening

import org.springframework.core.io.ClassPathResource
import org.springframework.dao.DataAccessException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import org.springframework.stereotype.Component
import java.util.Base64
import java.util.UUID

data class SeatCacheEntry(val generation: String, val payload: String)
enum class SeatReservation { CLAIMED, SAME_OWNER, OTHER_OWNER, OTHER_PENDING, UNCERTAIN }

@Component
class RedisSeatStore(private val redis: StringRedisTemplate) {
    private val readCache = script("seat-map-read", List::class.java)
    private val fillCache = script("seat-map-fill", Long::class.javaObjectType)
    private val invalidateCache = script("seat-map-invalidate", Long::class.javaObjectType)
    private val reserveSeat = script("seat-reserve", Long::class.javaObjectType)
    private val promoteSeat = script("seat-promote", Long::class.javaObjectType)
    private val releaseSeat = script("seat-release", Long::class.javaObjectType)
    private val encoder = Base64.getUrlEncoder().withoutPadding()

    fun read(performanceId: String): SeatCacheEntry? = redisOrNull {
        val result = redis.execute(readCache, mapKeys(performanceId), UUID.randomUUID().toString())
        val generation = result?.getOrNull(0) as? String ?: return@redisOrNull null
        val payload = result.getOrNull(1) as? String ?: return@redisOrNull null
        SeatCacheEntry(generation, payload)
    }

    fun fill(performanceId: String, generation: String, payload: String, deadlineMillis: Long) {
        redisOrNull { redis.execute(fillCache, mapKeys(performanceId), generation, payload, deadlineMillis.toString()) }
    }

    fun invalidate(performanceId: String) {
        redisOrNull { redis.execute(invalidateCache, mapKeys(performanceId), UUID.randomUUID().toString()) }
    }

    fun reserve(performanceId: String, seatId: String, userId: String, token: String): SeatReservation =
        when (redisOrNull { redis.execute(reserveSeat, holdKey(performanceId, seatId), userId, token) }) {
            1L -> SeatReservation.CLAIMED
            0L -> SeatReservation.SAME_OWNER
            -1L -> SeatReservation.OTHER_OWNER
            -2L -> SeatReservation.OTHER_PENDING
            else -> SeatReservation.UNCERTAIN
        }

    fun promote(performanceId: String, seatId: String, token: String, deadlineMillis: Long) {
        redisOrNull { redis.execute(promoteSeat, holdKey(performanceId, seatId), token, deadlineMillis.toString()) }
    }

    fun release(performanceId: String, seatId: String, token: String) {
        redisOrNull { redis.execute(releaseSeat, holdKey(performanceId, seatId), token) }
    }

    private fun mapKeys(performanceId: String): List<String> {
        val prefix = "ticket:seat-map:{${encode(performanceId)}}"
        return listOf("$prefix:generation", "$prefix:entries")
    }

    private fun holdKey(performanceId: String, seatId: String): List<String> =
        listOf("ticket:seat-reservation:${encode(performanceId)}:${encode(seatId)}")

    private fun encode(value: String): String = encoder.encodeToString(value.toByteArray())

    private fun <T : Any> script(name: String, type: Class<T>): DefaultRedisScript<T> =
        DefaultRedisScript<T>().apply {
            setLocation(ClassPathResource("redis/$name.lua"))
            setResultType(type)
        }

    private inline fun <T : Any> redisOrNull(operation: () -> T?): T? =
        try {
            operation()
        } catch (_: DataAccessException) {
            // Redis only accelerates reads and conflicts; PostgreSQL is always authoritative.
            null
        }
}
