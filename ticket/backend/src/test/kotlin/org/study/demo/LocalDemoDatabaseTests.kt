package org.study.demo

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.web.server.ResponseStatusException
import org.study.booking.BookingRepository
import org.study.booking.BookingService
import org.study.payment.PaymentOutcome
import org.study.payment.PaymentStatus
import org.study.screening.ScreeningQueryService
import org.study.screening.SeatStatus
import org.study.support.IntegrationEnvironment
import org.study.support.RequiredEnvironment
import java.util.UUID
import javax.sql.DataSource

@ApplyExtension(SpringExtension::class)
@SpringBootTest(properties = [
    "ticket.local-demo.enabled=true",
    "ticket.queue.signing-secret=local-demo-test-secret",
    "management.server.port=-1",
])
@EnabledIf(RequiredEnvironment::class)
@IntegrationEnvironment("TICKET_TEST_POSTGRES")
class LocalDemoDatabaseTests : BehaviorSpec() {
    @Autowired private lateinit var controller: LocalDemoController
    @Autowired private lateinit var service: BookingService
    @Autowired private lateinit var screening: ScreeningQueryService
    @Autowired private lateinit var bookings: BookingRepository
    @Autowired private lateinit var dataSource: DataSource

    init {
        afterSpec { JdbcTemplate(dataSource).execute("DROP SCHEMA IF EXISTS $testSchema CASCADE") }

        given("시험 회차에서 한 좌석은 판매됐고 다른 좌석은 결제를 기다린다") {
            `when`("테스트 초기화 후 같은 사용자가 다시 예매한다") {
                then("새 좌석을 구매할 수 있고 이전 예매와 늦은 콜백은 새 회차에 영향을 주지 않는다") {
                    val user = "local-tester"
                    val first = screening.listPerformances().single()
                    first.localDemo.shouldBe(true)
                    val bought = service.hold(first.id, "A1", user)
                    val firstBooking = service.confirm(first.id, "A1", bought.id, user, "first").booking
                    service.processMockPayment(firstBooking.id, PaymentOutcome.SUCCESS).status.shouldBe(PaymentStatus.CONFIRMED)
                    val held = service.hold(first.id, "A2", user)
                    val pending = service.confirm(first.id, "A2", held.id, user, "pending").booking

                    val next = controller.reset(user)
                    next.id.shouldNotBe(first.id)
                    screening.listPerformances().single().id.shouldBe(next.id)
                    screening.seatMap(next.id).seats.size.shouldBe(100)
                    screening.seatMap(next.id).seats.all { it.status == SeatStatus.AVAILABLE }.shouldBe(true)
                    screening.seatMap("p1").seats.all { it.status == SeatStatus.AVAILABLE }.shouldBe(true)
                    shouldThrow<ResponseStatusException> { service.hold(first.id, "A3", user) }.statusCode.shouldBe(HttpStatus.GONE)
                    service.processMockPayment(pending.id, PaymentOutcome.SUCCESS).status.shouldBe(PaymentStatus.REFUND_REQUIRED)
                    bookings.existsById(firstBooking.id).shouldBe(true)
                    bookings.existsById(pending.id).shouldBe(false)

                    val again = service.hold(next.id, "A1", user)
                    val fresh = service.confirm(next.id, "A1", again.id, user, "next").booking
                    service.processMockPayment(fresh.id, PaymentOutcome.SUCCESS).status.shouldBe(PaymentStatus.CONFIRMED)
                }
            }
        }
    }

    companion object {
        private val testSchema = "ticket_demo_test_${UUID.randomUUID().toString().replace("-", "")}"

        @JvmStatic
        @DynamicPropertySource
        fun isolateTestSchema(properties: DynamicPropertyRegistry) {
            properties.add("spring.flyway.default-schema") { testSchema }
            properties.add("spring.datasource.hikari.connection-init-sql") { "SET search_path TO $testSchema" }
        }
    }
}
