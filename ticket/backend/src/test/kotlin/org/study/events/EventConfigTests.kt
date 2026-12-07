package org.study.events

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import org.study.infra.ComposeStack

class EventConfigTests : BehaviorSpec() {
    init {
        given("예매 알림 서비스와 마이그레이션이 저장소에 있다") {
            `when`("Compose의 Kafka와 알림 워커 정의를 확인한다") {
                then("브로커와 알림 워커는 events 프로필에서만 시작한다") {
                    val config = ComposeStack.command(
                        "docker", "compose", "--profile", "events", "config", "--format", "json",
                        environment = mapOf("TICKET_QUEUE_SIGNING_SECRET" to "events-config-test-secret"),
                    ).checked()
                    val services = ComposeStack.mapper.readTree(config)["services"]
                    for (name in listOf("kafka", "events-relay", "events-notifier")) {
                        withClue("Compose에 $name 서비스가 없다") { services.has(name).shouldBe(true) }
                        withClue("$name 서비스에 events 프로필이 필요하다") { (services[name]["profiles"].any { it.asString() == "events" }).shouldBe(true) }
                    }
                }
            }

            `when`("outbox 마이그레이션을 확인한다") {
                then("확정 이벤트와 브로커 확인 시각을 저장하고 같은 이벤트의 중복을 막는다") {
                    val ddl = tableDdl("booking_outbox")
                    for (column in listOf("event_id", "booking_id", "performance_id", "user_id", "confirmed_at", "published_at")) {
                        withClue("booking_outbox에 $column 열이 없다") { (Regex("\\b$column\\b").containsMatchIn(ddl)).shouldBe(true) }
                    }
                    assertDedupeKey("booking_outbox", ddl)
                }
            }

            `when`("알림함 마이그레이션을 확인한다") {
                then("이벤트 ID를 키로 사용해 같은 알림의 중복을 막는다") {
                    val ddl = tableDdl("notifications")
                    for (column in listOf("event_id", "booking_id", "performance_id", "user_id", "confirmed_at")) {
                        withClue("notifications에 $column 열이 없다") { (Regex("\\b$column\\b").containsMatchIn(ddl)).shouldBe(true) }
                    }
                    assertDedupeKey("notifications", ddl)
                }
            }
        }
    }

    private fun tableDdl(name: String): String {
        val migrations = ComposeStack.root.resolve("backend/src/main/resources/db/migration")
        val sql = Files.list(migrations).use { paths ->
            paths.filter { it.toString().endsWith(".sql") }.sorted().map(Files::readString).toList().joinToString("\n")
        }
        return requireNotNull(Regex("create\\s+table\\s+(?:if\\s+not\\s+exists\\s+)?$name\\s*\\((.*?)\\)\\s*;",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(sql)) {
            "Flyway migrations are missing CREATE TABLE $name"
        }.groupValues[1].lowercase()
    }

    private fun assertDedupeKey(table: String, ddl: String) {
        withClue("${table}에 이벤트 ID 유일성 제약이 필요하다") { (Regex("\\bevent_id\\b[^,]*\\b(?:primary\\s+key|unique)\\b|(?:primary\\s+key|unique)\\s*\\(\\s*event_id\\s*\\)")
            .containsMatchIn(ddl)).shouldBe(true) }
    }
}
