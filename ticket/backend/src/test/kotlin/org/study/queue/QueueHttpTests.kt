package org.study.queue

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Base64
import java.util.UUID
import org.mockito.Mockito
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.study.booking.BookingController
import org.study.booking.BookingService
import org.study.booking.Hold
import org.study.screening.PerformanceRepository
import org.study.screening.ScreeningController
import org.study.screening.ScreeningQueryService
import org.study.screening.SeatMap
import org.study.screening.SeatStatus
import org.study.screening.SeatView
import tools.jackson.databind.JsonNode
import tools.jackson.databind.cfg.DateTimeFeature
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.KotlinModule

class QueueHttpTests : BehaviorSpec() {
    private val mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build())
        .disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS).build()
    private lateinit var clock: MutableClock
    private lateinit var bookings: BookingService
    private lateinit var screening: ScreeningQueryService
    private lateinit var queue: InMemoryQueue
    private lateinit var mvc: MockMvc

    init {
        beforeEach { resetFixture() }

        given("공연 대기열에서 번호와 입장권을 발급한다") {
            `when`("같은 사용자의 두 탭과 다른 사용자가 대기열에 진입한다") {
                then("두 탭에는 같은 번호를, 다른 사용자에게는 다음 번호를 발급한다") {
                    val first = join("alice")
                    first["ticketNumber"].asLong().shouldBe(1L)
                    join("alice").shouldBe(first)
                    join("bob")["ticketNumber"].asLong().shouldBe(2L)
                }
            }

            `when`("대기 중과 입장 차례가 된 뒤에 순번을 조회한다") {
                then("대기 중에는 입장권이 없고 차례가 된 뒤 첫 조회에서는 120초 입장권을 발급한다") {
                    join("alice")
                    join("bob")
                    val waiting = poll("bob")
                    waiting["ticketNumber"].asLong().shouldBe(2L)
                    waiting["servingNumber"].asLong().shouldBe(0L)
                    (waiting["peopleAhead"].asLong() > 0).shouldBe(true)
                    (waiting["admissionToken"].isNull).shouldBe(true)
                    (waiting["admissionExpiresAt"].isNull).shouldBe(true)

                    clock.advanceSeconds(1)
                    val first = poll("alice")
                    first["servingNumber"].asLong().shouldBe(1L)
                    first["peopleAhead"].asLong().shouldBe(0L)
                    (poll("bob")["admissionToken"].isNull).shouldBe(true)
                    val token = first["admissionToken"].asString()
                    val expiresAt = clock.instant().plusSeconds(120)
                    Instant.parse(first["admissionExpiresAt"].asString()).shouldBe(expiresAt)
                    val (payload, signature) = token.split('.')
                    (payload.matches(BASE64_URL) && signature.matches(BASE64_URL)).shouldBe(true)
                    Base64.getUrlDecoder().decode(signature).size.shouldBe(32)
                    val claims = mapper.readTree(Base64.getUrlDecoder().decode(payload))
                    claims["performanceId"].asString().shouldBe("p1")
                    claims["userId"].asString().shouldBe("alice")
                    claims["expiresAt"].asLong().shouldBe(expiresAt.toEpochMilli())

                    clock.advanceSeconds(1)
                    val replay = poll("alice")
                    replay["admissionToken"].asString().shouldBe(token)
                    replay["admissionExpiresAt"].shouldBe(first["admissionExpiresAt"])
                    poll("bob")["admissionToken"].asString().shouldNotBe(token)
                }
            }
        }

        given("좌석 조회와 홀드에는 유효한 입장권이 필요하다") {
            `when`("입장권 없이 좌석 조회와 홀드를 요청한다") {
                then("예매 로직을 호출하기 전에 403을 반환한다") {
                    for (path in seatPaths) {
                        reads(path, "alice").expect(403)
                    }
                    holds("alice").expect(403)
                    Mockito.verifyNoInteractions(bookings, screening)
                }
            }

            `when`("소유자가 사용할 수 있는 입장권으로 다른 사용자와 공연도 요청하고 입장권을 변조한다") {
                then("유효한 소유자의 요청만 허용한다") {
                    val token = issueThroughQueue("alice")
                    for (path in seatPaths) {
                        reads(path, "bob", token).expect(403)
                        reads(path, "alice", token).expect(200)
                    }
                    holds("bob", token).expect(403)
                    holds("alice", token).expect(201)
                    reads("/concerts/p2/seats", "alice", token).expect(403)

                    val (payload, signature) = token.split('.')
                    val claims = mapper.readTree(Base64.getUrlDecoder().decode(payload))
                    val altered = mapper.writeValueAsBytes(mapOf(
                        "performanceId" to "p1", "userId" to "alice", "expiresAt" to claims["expiresAt"].asLong() + 1000,
                    ))
                    val tampered = Base64.getUrlEncoder().withoutPadding().encodeToString(altered) + "." + signature
                    reads(seatPaths.first(), "alice", tampered).expect(403)
                }
            }

            `when`("입장권 만료 1초 전과 만료 정각에 요청한다") {
                then("1초 전까지는 사용할 수 있고 만료 정각부터 거절된다") {
                    val token = issueThroughQueue("alice")
                    clock.advanceSeconds(119)
                    reads(seatPaths.first(), "alice", token).expect(200)
                    clock.advanceSeconds(1)
                    for (path in seatPaths) {
                        reads(path, "alice", token).expect(403)
                    }
                    holds("alice", token).expect(403)
                    val expired = poll("alice")
                    (expired["admissionToken"].isNull).shouldBe(true)
                    Instant.parse(expired["admissionExpiresAt"].asString()).shouldBe(clock.instant())
                }
            }

            `when`("사용자 ID 길이를 128자와 129자로 각각 요청한다") {
                then("128자를 넘으면 번호를 발급하기 전에 거절한다") {
                    mvc.perform(post("/concerts/p1/queue").header("X-User-Id", "a".repeat(129)))
                        .andReturn().response.expect(400)
                    join("a".repeat(128))["ticketNumber"].asLong().shouldBe(1L)
                }
            }

            `when`("입장권 발급 후 대기열 저장소를 중단한다") {
                then("유효한 입장권으로 좌석을 조회하고 홀드할 수 있다") {
                    val token = issueThroughQueue("alice")
                    queue.available = false
                    mvc.perform(post("/concerts/p1/queue").header("X-User-Id", "bob")).andReturn().response.expect(503)
                    mvc.perform(get("/concerts/p1/queue/me").header("X-User-Id", "alice")).andReturn().response.expect(503)
                    reads(seatPaths.first(), "alice", token).expect(200)
                    holds("alice", token).expect(201)
                }
            }
        }
    }

    private val seatPaths = listOf("/concerts/p1/seats", "/api/performances/p1/seats")

    private fun resetFixture() {
        clock = MutableClock(Instant.parse("2027-01-01T00:00:00Z"))
        bookings = Mockito.mock(BookingService::class.java) { invocation ->
            when (invocation.method.name) {
                "hold" -> Hold(UUID.randomUUID(), "p1", "A1", clock.instant().plusSeconds(300))
                else -> Mockito.RETURNS_DEFAULTS.answer(invocation)
            }
        }
        screening = Mockito.mock(ScreeningQueryService::class.java)
        Mockito.`when`(screening.seatMap("p1")).thenReturn(SeatMap("p1", listOf(SeatView("A1", "A", 1, SeatStatus.AVAILABLE))))
        val admissionTokens = AdmissionTokens("spring-test-queue-secret", clock, mapper)
        val performanceRegistry = Mockito.mock(PerformanceRepository::class.java) { invocation ->
            if (invocation.method.name == "existsById") true else Mockito.RETURNS_DEFAULTS.answer(invocation)
        }
        queue = InMemoryQueue()
        val waitingRoom = WaitingRoom(performanceRegistry, queue, admissionTokens, clock, 1000, 1, 5)
        mvc = MockMvcBuilders.standaloneSetup(
            BookingController(bookings, admissionTokens = admissionTokens),
            ScreeningController(screening, admissionTokens),
            QueueController(waitingRoom),
        ).setMessageConverters(JacksonJsonHttpMessageConverter(mapper)).build()
    }

    private fun join(user: String): JsonNode =
        mvc.perform(post("/concerts/p1/queue").header("X-User-Id", user)).andReturn().response.json(200)

    private fun poll(user: String): JsonNode {
        val response = mvc.perform(get("/concerts/p1/queue/me").header("X-User-Id", user)).andReturn().response
        val body = response.json(200)
        response.getHeader("Retry-After").shouldBe("5")
        body["retryAfterSeconds"].asLong().shouldBe(5L)
        return body
    }

    private fun issueThroughQueue(user: String): String {
        join(user)
        clock.advanceSeconds(1)
        return poll(user)["admissionToken"].asString()
    }

    private fun reads(path: String, user: String, token: String? = null): MockHttpServletResponse {
        val request = get(path).header("X-User-Id", user)
        if (token != null) request.header("X-Admission-Token", token)
        return mvc.perform(request).andReturn().response
    }

    private fun holds(user: String, token: String? = null): MockHttpServletResponse {
        val request = post("/api/performances/p1/seats/A1/holds").header("X-User-Id", user)
        if (token != null) request.header("X-Admission-Token", token)
        return mvc.perform(request).andReturn().response
    }

    private fun MockHttpServletResponse.expect(code: Int) {
        withClue(contentAsString) { status.shouldBe(code) }
    }

    private fun MockHttpServletResponse.json(code: Int): JsonNode {
        expect(code)
        return mapper.readTree(contentAsString)
    }

    private class MutableClock(private var now: Instant) : Clock() {
        fun advanceSeconds(seconds: Long) {
            now = now.plusSeconds(seconds)
        }

        override fun instant(): Instant = now
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = fixed(now, zone)
    }

    private class InMemoryQueue : QueueStore {
        private class Performance(val started: Long) {
            val tickets = mutableMapOf<String, Long>()
            val expiries = mutableMapOf<String, Long>()
        }

        private val performances = mutableMapOf<String, Performance>()
        var available = true

        override fun join(
            performanceId: String, userId: String, nowMillis: Long, intervalMs: Long, batchSize: Long,
            initialize: Boolean,
        ): Long {
            if (!available) throw DataAccessResourceFailureException("Queue unavailable for fixture")
            val state = performances[performanceId]
                ?: if (initialize) performances.getOrPut(performanceId) { Performance(nowMillis) } else return 0
            return state.tickets.getOrPut(userId) { state.tickets.size.toLong() + 1 }
        }

        override fun poll(
            performanceId: String, userId: String, nowMillis: Long, intervalMs: Long, batchSize: Long,
        ): QueuePosition {
            if (!available) throw DataAccessResourceFailureException("Queue unavailable for fixture")
            val state = performances[performanceId] ?: return QueuePosition(0, 0, 0)
            val number = state.tickets[userId] ?: return QueuePosition(0, 0, 0)
            val serving = minOf(state.tickets.size.toLong(), (nowMillis - state.started) / intervalMs * batchSize)
            val expiry = if (number <= serving) state.expiries.getOrPut(userId) { nowMillis + 120_000 } else 0
            return QueuePosition(number, serving, expiry)
        }
    }

    companion object {
        private val BASE64_URL = Regex("[A-Za-z0-9_-]+")
    }
}
