package org.study.infra

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.io.IOException
import org.study.support.requireTestEnvironment
import tools.jackson.databind.JsonNode

class CapacityTests : BehaviorSpec() {
    init {
        given("공연 오픈 때의 예상 요청을 계산하는 스크립트가 있다") {
            `when`("기본 가정으로 처리량을 계산한다") {
                then("순번 확인 주기와 입장 처리 시간을 별도로 반영한다") {
                    checkRows("", mapOf(
                        "entry" to "1000000 1000000 60 16666.66666666666666666666667",
                        "poll" to "988000 988000 5 197600",
                        "seat_read" to "1000000 2000000 5000 400",
                        "hold" to "1000000 2000000 5000 400",
                        "payment" to "400000.00 400000.00 5000 80.00",
                        "db" to "1000000 9200000.00 5000 1840.00",
                    ))
                }
            }

            `when`("사람 수와 요청 가정을 바꿔 처리량을 계산한다") {
                then("예상 요청량과 DB 작업량이 바뀐다") {
                    checkRows("seats=20, arrivals=240, arrival_seconds=12, poll_seconds=4, admissions_per_second=10, " +
                        "seat_reads_per_person=3, holds_per_person=1, payment_rate=Decimal('0.25'), payments_per_payer=2", mapOf(
                        "entry" to "240 240 12 20",
                        "poll" to "120 120 4 30",
                        "seat_read" to "240 720 24 30",
                        "hold" to "240 240 24 10",
                        "payment" to "60.00 120.00 24 5.00",
                        "db" to "240 2280.00 24 95.00",
                    ))
                }
            }

            `when`("모든 사용자가 즉시 입장하는 경우를 계산한다") {
                then("대기열 폴링 부하는 0이다") {
                    val poll = calculate("arrivals=60, arrival_seconds=5, admissions_per_second=15")["poll"]
                    poll.toList().map { it.asString() }.shouldBe(listOf("0", "0", "5", "0"))
                }
            }
        }
    }

    private fun checkRows(arguments: String, expected: Map<String, String>) {
        val result = calculate(arguments)
        result.properties().map { it.key }.toSet().shouldBe(expected.keys)
        expected.forEach { (key, data) -> withClue(key) { result[key].joinToString(" ") { it.asString() }.shouldBe(data) } }
    }

    private fun calculate(arguments: String): JsonNode {
        val command = """
            import json
            from decimal import Decimal
            from scripts.capacity import Assumptions, calculate
            rows = calculate(Assumptions($arguments))
            print(json.dumps({key: list(map(str, (row.people, row.requests, row.seconds, row.rps)))
                              for key, row in rows.items()}))
        """.trimIndent()
        val result = try {
            ComposeStack.command("python3", "-c", command, environment = mapOf("PYTHONDONTWRITEBYTECODE" to "1"))
        } catch (error: IOException) {
            requireTestEnvironment(false, "Python 계산 스크립트를 실행할 수 없다 ($error)")
            throw error
        }
        return ComposeStack.mapper.readTree(result.checked())
    }
}
