package org.study.queue

import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import org.study.requireUserId

@RestController
@RequestMapping("/concerts/{performanceId}/queue")
class QueueController(private val waitingRoom: WaitingRoom) {
    @PostMapping
    fun join(
        @PathVariable("performanceId") performanceId: String,
        @RequestHeader("X-User-Id") userId: String,
    ): QueueTicket = waitingRoom.join(performanceId, queueUserId(userId))

    @GetMapping("/me")
    fun position(
        @PathVariable("performanceId") performanceId: String,
        @RequestHeader("X-User-Id") userId: String,
    ): ResponseEntity<QueueStatus> {
        val status = waitingRoom.position(performanceId, queueUserId(userId))
        return ResponseEntity.ok()
            .header(HttpHeaders.RETRY_AFTER, status.retryAfterSeconds.toString())
            .header(HttpHeaders.CACHE_CONTROL, "no-store")
            .body(status)
    }

    private fun queueUserId(value: String): String {
        val user = requireUserId(value)
        if (user.length > 128) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "X-User-Id must be at most 128 characters for the queue")
        }
        return user
    }
}
