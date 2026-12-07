package org.study.screening

import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RestController
import org.study.demo.LocalDemoRounds
import org.study.queue.AdmissionTokens
import org.study.requireUserId

@RestController
class ScreeningController(
    private val screening: ScreeningQueryService,
    private val admissionTokens: AdmissionTokens,
    private val cache: SeatMapCache? = null,
    private val localDemo: LocalDemoRounds? = null,
) {
    @GetMapping("/api/performances")
    fun performances(): List<Performance> = screening.listPerformances()

    @GetMapping("/api/performances/{performanceId}/seats", "/concerts/{performanceId}/seats")
    fun seats(
        @PathVariable("performanceId") performanceId: String,
        @RequestHeader("X-User-Id") userId: String,
        @RequestHeader("X-Admission-Token", required = false) admissionToken: String?,
    ): ResponseEntity<SeatMap> {
        localDemo?.requireOpen(performanceId)
        admissionTokens.requireValid(admissionToken, performanceId, requireUserId(userId))
        val view = cache?.seatMap(performanceId) ?: SeatMapResponse(screening.seatMap(performanceId), false)
        return ResponseEntity.ok().header("X-Cache", if (view.hit) "HIT" else "MISS").body(view.seatMap)
    }
}
