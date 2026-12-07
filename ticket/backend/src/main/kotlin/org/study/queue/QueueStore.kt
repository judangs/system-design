package org.study.queue

import org.springframework.core.io.ClassPathResource
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import org.springframework.stereotype.Repository
import java.util.Base64

data class QueuePosition(val ticketNumber: Long, val servingNumber: Long, val expiresAtMillis: Long)

interface QueueStore {
    fun join(performanceId: String, userId: String, nowMillis: Long, intervalMs: Long, batchSize: Long, initialize: Boolean): Long
    fun poll(performanceId: String, userId: String, nowMillis: Long, intervalMs: Long, batchSize: Long): QueuePosition
}

@Repository
class RedisQueueStore(private val redis: StringRedisTemplate) : QueueStore {
    private val script = DefaultRedisScript<List<*>>().apply {
        setLocation(ClassPathResource("redis/waiting-room.lua"))
        setResultType(List::class.java)
    }
    private val encoder = Base64.getUrlEncoder().withoutPadding()

    override fun join(
        performanceId: String, userId: String, nowMillis: Long, intervalMs: Long, batchSize: Long, initialize: Boolean,
    ): Long =
        execute(if (initialize) "init" else "join", performanceId, userId, nowMillis, intervalMs, batchSize).ticketNumber

    override fun poll(
        performanceId: String, userId: String, nowMillis: Long, intervalMs: Long, batchSize: Long,
    ): QueuePosition = execute("poll", performanceId, userId, nowMillis, intervalMs, batchSize)

    private fun execute(
        operation: String, performanceId: String, userId: String, nowMillis: Long, intervalMs: Long, batchSize: Long,
    ): QueuePosition {
        val prefix = "ticket:admission:{${encoder.encodeToString(performanceId.toByteArray(Charsets.UTF_8))}}"
        val keys = listOf("$prefix:state", "$prefix:members", "$prefix:expires", "$prefix:issued")
        val result = redis.execute(script, keys, operation, userId, nowMillis.toString(), intervalMs.toString(), batchSize.toString())
        if (result == null || result.size != 3 || result.any { it !is Number }) {
            throw DataAccessResourceFailureException("Invalid waiting room reply from Redis")
        }
        return QueuePosition((result[0] as Number).toLong(), (result[1] as Number).toLong(), (result[2] as Number).toLong())
    }
}
