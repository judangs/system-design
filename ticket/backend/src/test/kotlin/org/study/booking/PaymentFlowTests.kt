package org.study.booking

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID
import org.mockito.Mockito
import org.springframework.http.MediaType
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.study.events.BookingOutbox
import org.study.payment.MockPaymentController
import org.study.payment.PaymentAttemptEntity
import org.study.payment.PaymentAttemptRepository
import org.study.payment.PaymentStatus
import org.study.screening.PerformanceRepository
import org.study.screening.SeatEntity
import org.study.screening.SeatKey
import org.study.screening.SeatRepository
import org.study.screening.SeatStatus
import org.study.queue.AdmissionTokens
import tools.jackson.databind.JsonNode
import tools.jackson.databind.cfg.DateTimeFeature
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.KotlinModule

class PaymentFlowTests : BehaviorSpec() {
    private val openedAt = Instant.parse("2027-01-01T00:00:00Z")
    private val mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build())
        .disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS).build()
    private val holds = "/api/performances/p1/seats/A1/holds"
    private lateinit var clock: MutableClock
    private lateinit var seat: SeatEntity
    private lateinit var admissions: AdmissionTokens
    private lateinit var outbox: BookingOutbox
    private lateinit var mvc: MockMvc

    init {
        beforeEach { resetFixture() }

        given("공연 좌석을 5분 동안 홀드할 수 있다") {
            `when`("홀드 후 4분 59초에 예매를 요청한다") {
                then("결제 대기 상태가 되고 좌석은 계속 홀드된다") {
                    val hold = hold()
                    atSecond(299)

                    val pending = begin(hold["id"].asString()).json(202)

                    pending["status"].asString().shouldBe("PENDING")
                    pending["performanceId"].asString().shouldBe("p1")
                    pending["seatId"].asString().shouldBe("A1")
                    (pending.has("confirmedAt") && pending["confirmedAt"].isNull).shouldBe(true)
                    UUID.fromString(pending["id"].asString())
                    seat.status.shouldBe(SeatStatus.HELD)
                    seat.expiresAt.shouldBe(openedAt.plusSeconds(300))
                    Mockito.verifyNoInteractions(outbox)
                }
            }

            for ((second, secondLabel) in listOf(300L to "5분 정각", 301L to "5분 1초")) {
                `when`("홀드 후 ${secondLabel}에 예매를 요청한다") {
                    then("409를 반환하고 좌석 상태는 AVAILABLE이다") {
                        val hold = hold()
                        atSecond(second)

                        begin(hold["id"].asString()).expect(409)
                        seat.statusAt(clock.instant()).shouldBe(SeatStatus.AVAILABLE)
                    }
                }
            }

            `when`("다른 사용자의 홀드로 예매를 요청한다") {
                then("403을 반환하고 홀드는 유지된다") {
                    val hold = hold()
                    atSecond(299)
                    begin(hold["id"].asString(), user = "bob").expect(403)
                    seat.status.shouldBe(SeatStatus.HELD)
                }
            }

            `when`("멱등 키가 없거나 비어 있거나 128자를 넘는 예매를 요청한다") {
                then("400을 반환하고 홀드는 유지된다") {
                    val holdId = hold()["id"].asString()
                    for (key in listOf(null, "", "   ", "x".repeat(129))) {
                        begin(holdId, key = key).expect(400)
                    }
                    seat.status.shouldBe(SeatStatus.HELD)
                }
            }

            `when`("홀드 소유자가 유효 기간에 같은 좌석을 다시 홀드한다") {
                then("기존 홀드를 반환하고 만료 시각은 연장되지 않는다") {
                    val initial = hold()
                    atSecond(299)
                    holdRequest("bob").expect(409)
                    holdRequest("alice").json(200).shouldBe(initial)
                    seat.expiresAt.shouldBe(openedAt.plusSeconds(300))

                    atSecond(300)
                    hold()["id"].shouldNotBe(initial["id"])
                }
            }
        }

        given("홀드된 좌석의 예매를 모의 결제로 처리한다") {
            `when`("유효한 홀드에 성공 콜백을 반복해서 보낸다") {
                then("좌석은 한 번만 판매되고 콜백 응답은 동일하다") {
                    val holdId = hold()["id"].asString()
                    val bookingId = begin(holdId).acceptedId()
                    atSecond(299)

                    val confirmed = callback(bookingId, "SUCCESS").json(200)
                    confirmed["status"].asString().shouldBe("CONFIRMED")
                    Instant.parse(confirmed["confirmedAt"].asString()).shouldBe(openedAt.plusSeconds(299))
                    seat.status.shouldBe(SeatStatus.SOLD)
                    atSecond(301)
                    callback(bookingId, "SUCCESS").json(200).shouldBe(confirmed)
                    callback(bookingId, "FAILURE").expect(409)
                    holdRequest("bob").expect(409)
                    Mockito.verify(outbox).append(UUID.fromString(bookingId), "p1", "alice", openedAt.plusSeconds(299))
                }
            }

            for ((second, secondLabel) in listOf(300L to "5분 정각", 301L to "5분 1초")) {
                `when`("홀드 후 ${secondLabel}에 성공 콜백을 보낸다") {
                    then("좌석을 판매하지 않고 환불 대상으로 기록한다") {
                        val bookingId = begin(hold()["id"].asString()).acceptedId()
                        atSecond(second)

                        val refunded = callback(bookingId, "SUCCESS").json(200)
                        refunded["status"].asString().shouldBe("REFUND_REQUIRED")
                        seat.statusAt(clock.instant()).shouldBe(SeatStatus.AVAILABLE)
                        callback(bookingId, "SUCCESS").json(200).shouldBe(refunded)
                        callback(bookingId, "FAILURE").expect(409)
                        Mockito.verifyNoInteractions(outbox)
                    }
                }
            }

            `when`("다른 사용자가 좌석을 다시 홀드한 뒤 이전 결제의 성공 콜백을 보낸다") {
                then("이전 결제는 환불 대상으로 기록하고 새 홀드를 유지한다") {
                    val oldBookingId = begin(hold()["id"].asString()).acceptedId()
                    atSecond(300)
                    val replacement = holdRequest("bob").json(201)
                    atSecond(301)

                    callback(oldBookingId, "SUCCESS").json(200)["status"].asString().shouldBe("REFUND_REQUIRED")
                    seat.status.shouldBe(SeatStatus.HELD)
                    seat.holdId.toString().shouldBe(replacement["id"].asString())
                    seat.heldBy.shouldBe("bob")
                }
            }

            `when`("실패 콜백을 반복한 뒤 유효한 홀드로 새 결제를 시도한다") {
                then("기존 실패 결과를 유지하고 새 결제를 시작할 수 있다") {
                    val holdId = hold()["id"].asString()
                    val bookingId = begin(holdId).acceptedId()
                    atSecond(100)

                    val failed = callback(bookingId, "FAILURE").json(200)
                    failed["status"].asString().shouldBe("FAILED")
                    seat.status.shouldBe(SeatStatus.HELD)
                    seat.holdId.toString().shouldBe(holdId)
                    seat.expiresAt.shouldBe(openedAt.plusSeconds(300))
                    callback(bookingId, "FAILURE").json(200).shouldBe(failed)
                    callback(bookingId, "SUCCESS").expect(409)
                    val newPending = begin(holdId, key = "retry").json(202)
                    newPending["id"].asString().shouldNotBe(bookingId)
                    newPending["status"].asString().shouldBe("PENDING")
                    Mockito.verifyNoInteractions(outbox)
                }
            }

            `when`("모의 결제 토큰을 빠뜨리거나 잘못된 값으로 콜백을 보낸다") {
                then("403을 반환하고 예매 상태는 유지된다") {
                    val bookingId = begin(hold()["id"].asString()).acceptedId()
                    for (token in listOf(null, "wrong-token")) {
                        callback(bookingId, "SUCCESS", token = token).expect(403)
                    }
                    seat.status.shouldBe(SeatStatus.HELD)
                }
            }

            `when`("문자열 대신 숫자로 된 결제 결과를 보낸다") {
                then("400을 반환하고 좌석은 계속 홀드된다") {
                    val bookingId = begin(hold()["id"].asString()).acceptedId()

                    for (body in listOf("""{"outcome":0}""", """{"outcome":"0"}""")) {
                        mvc.perform(post("/api/mock-payments/$bookingId/callback")
                            .header("X-Mock-Payment-Token", "local-mock-payment-token")
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                            .andReturn().response.expect(400)
                    }

                    seat.status.shouldBe(SeatStatus.HELD)
                }
            }
        }

        given("멱등 키로 결제 대기 예매를 만들 수 있다") {
            `when`("결제 확정 후 같은 키와 새 키로 예매를 재요청한다") {
                then("같은 키에는 최초 결제 대기 응답을 반환하고 새 키에는 확정 예매를 반환한다") {
                    val holdId = hold()["id"].asString()
                    val pending = begin(holdId, key = "original").json(202)
                    atSecond(299)
                    val settled = callback(pending["id"].asString(), "SUCCESS").json(200)
                    atSecond(301)

                    begin(holdId, key = "original").json(202).shouldBe(pending)
                    begin(holdId, key = "another").json(200).shouldBe(settled)
                }
            }
        }
    }

    private fun resetFixture() {
        clock = MutableClock(openedAt)
        seat = SeatEntity(SeatKey("p1", "A1"), "A", 1, SeatStatus.AVAILABLE, null, null, null)
        admissions = AdmissionTokens("payment-test-secret", clock, mapper)
        outbox = Mockito.mock(BookingOutbox::class.java)
        mvc = fixture()
    }

    private fun fixture(): MockMvc {
        val performances = Mockito.mock(PerformanceRepository::class.java)
        val seats = Mockito.mock(SeatRepository::class.java) { invocation ->
            when (invocation.method.name) {
                "lockSeat" -> seat
                else -> Mockito.RETURNS_DEFAULTS.answer(invocation)
            }
        }
        val confirmedBookings = mutableListOf<BookingEntity>()
        val bookings = Mockito.mock(BookingRepository::class.java) { invocation ->
            when (invocation.method.name) {
                "save" -> (invocation.getArgument<BookingEntity>(0)).also {
                    confirmedBookings += it
                }
                "findByPerformanceIdAndSeatIdAndHoldIdAndUserId" -> confirmedBookings.find {
                    listOf(it.performanceId, it.seatId, it.holdId, it.userId) == invocation.arguments.toList()
                }
                else -> Mockito.RETURNS_DEFAULTS.answer(invocation)
            }
        }
        val attemptsById = mutableMapOf<UUID, PaymentAttemptEntity>()
        val paymentAttempts = Mockito.mock(PaymentAttemptRepository::class.java) { invocation ->
            when (invocation.method.name) {
                "save" -> (invocation.getArgument<PaymentAttemptEntity>(0)).also { attempt ->
                    val id = attempt.id ?: UUID.randomUUID().also {
                        PaymentAttemptEntity::class.java.getDeclaredField("id").apply { isAccessible = true }.set(attempt, it)
                    }
                    attemptsById[id] = attempt
                }
                "findById" -> Optional.ofNullable(attemptsById[invocation.getArgument<UUID>(0)])
                "findFirstByHoldIdAndStatus" -> attemptsById.values.find {
                    it.holdId == invocation.arguments[0] && it.status == invocation.arguments[1]
                }
                "findSeatKeyById" -> attemptsById[invocation.getArgument<UUID>(0)]?.let {
                    SeatKey(it.performanceId, it.seatId)
                }
                else -> Mockito.RETURNS_DEFAULTS.answer(invocation)
            }
        }
        val claims = mutableMapOf<IdempotencyKey, BookingIdempotencyEntity>()
        val idempotencyKeys = Mockito.mock(BookingIdempotencyRepository::class.java) { invocation ->
            when (invocation.method.name) {
                "claim" -> {
                    val scope = IdempotencyKey(invocation.getArgument(0), invocation.getArgument(1))
                    if (claims.containsKey(scope)) {
                        0
                    } else {
                        claims[scope] = BookingIdempotencyEntity(
                            scope, invocation.getArgument(2), invocation.getArgument(3), invocation.getArgument(4),
                        )
                        1
                    }
                }
                "findById" -> Optional.ofNullable(claims[invocation.getArgument<IdempotencyKey>(0)])
                else -> Mockito.RETURNS_DEFAULTS.answer(invocation)
            }
        }
        val service = BookingService(performances, seats, bookings, paymentAttempts, idempotencyKeys, clock, outbox)
        return MockMvcBuilders.standaloneSetup(
            BookingController(service, admissionTokens = admissions), MockPaymentController(service, "local-mock-payment-token"),
        )
            .setMessageConverters(JacksonJsonHttpMessageConverter(mapper))
            .build()
    }

    private fun atSecond(seconds: Long) {
        clock.now = openedAt.plusSeconds(seconds)
    }

    private fun hold(): JsonNode = holdRequest("alice").json(201)

    private fun holdRequest(user: String): MockHttpServletResponse =
        mvc.perform(post(holds).header("X-User-Id", user)
            .header("X-Admission-Token", admissions.issue("p1", user, clock.instant().plusSeconds(120))))
            .andReturn().response

    private fun begin(holdId: String, user: String = "alice", key: String? = "payment-1"): MockHttpServletResponse {
        val request = post("$holds/$holdId/confirm").header("X-User-Id", user)
        if (key != null) request.header("Idempotency-Key", key)
        return mvc.perform(request).andReturn().response
    }

    private fun callback(
        bookingId: String,
        outcome: String,
        token: String? = "local-mock-payment-token",
    ): MockHttpServletResponse {
        val request = post("/api/mock-payments/$bookingId/callback")
            .contentType(MediaType.APPLICATION_JSON).content("""{"outcome":"$outcome"}""")
        if (token != null) request.header("X-Mock-Payment-Token", token)
        return mvc.perform(request).andReturn().response
    }

    private fun MockHttpServletResponse.expect(expectedStatus: Int) {
        withClue(contentAsString) { status.shouldBe(expectedStatus) }
    }

    private fun MockHttpServletResponse.json(expectedStatus: Int): JsonNode {
        expect(expectedStatus)
        return mapper.readTree(contentAsString)
    }

    private fun MockHttpServletResponse.acceptedId(): String {
        // The tests for confirmation itself assert 202. These tests isolate callback behavior.
        withClue("콜백을 준비하지 못했다. HTTP $status $contentAsString") { (status in 200..299).shouldBe(true) }
        return mapper.readTree(contentAsString)["id"].asString()
    }

    private class MutableClock(var now: Instant) : Clock() {
        override fun instant(): Instant = now
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = fixed(now, zone)
    }
}
