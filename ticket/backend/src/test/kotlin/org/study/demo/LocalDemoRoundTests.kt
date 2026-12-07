package org.study.demo

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import org.mockito.Mockito
import org.springframework.http.HttpStatus
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.server.ResponseStatusException
import org.study.screening.PerformanceEntity
import org.study.screening.PerformanceRepository
import org.study.screening.SeatRepository
import java.time.Instant
import java.util.Optional

class LocalDemoRoundTests : BehaviorSpec() {
    init {
        given("로컬 예매 기능이 활성화되어 있고 첫 회차가 공개된다") {
            `when`("사용자가 시험을 초기화한다") {
                then("이전 회차가 닫히고 같은 사용자가 다음 회차를 사용할 수 있다") {
                    val current = LocalDemoRound(1, 1)
                    val rounds = Mockito.mock(LocalDemoRoundRepository::class.java)
                    Mockito.`when`(rounds.lockCurrentForActivity()).thenReturn(current)
                    Mockito.`when`(rounds.lockCurrentForReset()).thenReturn(current)
                    Mockito.`when`(rounds.findById(1)).thenReturn(Optional.of(current))

                    val first = PerformanceEntity("local-demo-1", "공연", Instant.EPOCH)
                    val next = PerformanceEntity("local-demo-2", "공연", Instant.EPOCH)
                    val performances = Mockito.mock(PerformanceRepository::class.java)
                    Mockito.`when`(performances.findById(first.id)).thenReturn(Optional.of(first))
                    Mockito.`when`(performances.findById(next.id)).thenReturn(Optional.empty(), Optional.of(next))
                    Mockito.`when`(performances.insertDemoPerformance(next.id, "p1")).thenReturn(1)
                    val seats = Mockito.mock(SeatRepository::class.java)
                    Mockito.`when`(seats.insertDemoSeats(next.id, "p1")).thenReturn(100)
                    val demo = LocalDemoRounds(rounds, performances, seats, enabled = true)

                    demo.currentPerformance()?.id.shouldBe(first.id)
                    val mvc = MockMvcBuilders.standaloneSetup(LocalDemoController(demo)).build()
                    mvc.perform(get("/api/local-demo"))
                        .andExpect(status().isOk)
                        .andExpect(jsonPath("$.enabled").value(true))
                    mvc.perform(post("/api/local-demo/reset").header("X-User-Id", "local-tester"))
                        .andExpect(status().isOk)
                        .andExpect(jsonPath("$.id").value(next.id))
                        .andExpect(jsonPath("$.localDemo").value(true))
                    Mockito.verify(seats).insertDemoSeats(next.id, "p1")
                    shouldThrow<ResponseStatusException> { demo.requireOpen(first.id) }.statusCode.shouldBe(HttpStatus.GONE)
                    demo.isOpen(next.id, forWrite = true).shouldBe(true)
                    demo.isOpen("p1", forWrite = false).shouldBe(true)
                }
            }
        }

        given("로컬 예매 기능을 끈 서버가 실행 중이다") {
            `when`("설정을 조회하고 초기화를 요청한다") {
                then("비활성화 상태를 알리고 어떤 회차도 만들지 않는다") {
                    val rounds = Mockito.mock(LocalDemoRoundRepository::class.java)
                    val performances = Mockito.mock(PerformanceRepository::class.java)
                    val seats = Mockito.mock(SeatRepository::class.java)
                    val controller = LocalDemoController(LocalDemoRounds(rounds, performances, seats, enabled = false))

                    val mvc = MockMvcBuilders.standaloneSetup(controller).build()
                    mvc.perform(get("/api/local-demo"))
                        .andExpect(status().isOk)
                        .andExpect(jsonPath("$.enabled").value(false))
                    mvc.perform(post("/api/local-demo/reset"))
                        .andExpect(status().isBadRequest)
                    mvc.perform(post("/api/local-demo/reset").header("X-User-Id", "local-tester"))
                        .andExpect(status().isNotFound)
                    Mockito.verifyNoInteractions(rounds, performances, seats)
                }
            }
        }
    }
}
