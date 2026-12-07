package org.study.infra

import io.kotest.assertions.withClue
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.util.Base64
import java.util.UUID
import org.springframework.http.HttpMethod
import org.study.support.IntegrationEnvironment
import org.study.support.RequiredEnvironment

@EnabledIf(RequiredEnvironment::class)
@IntegrationEnvironment("TICKET_TEST_COMPOSE")
class RedisCacheTests : BehaviorSpec() {
    init {
        given("좌석맵 조회에 Redis 캐시를 쓴다") {
            `when`("좌석을 조회하고 홀드한 뒤 모의 결제를 완료한다") {
                then("상태가 즉시 바뀌고 각 변경 뒤 캐시는 MISS에 이어 HIT를 반환한다") {
                    ComposeStack.assumeRunning()
                    ComposeStack.seatFixture { id ->
                        assertSeat(seats(id), "MISS", "AVAILABLE")
                        assertSeat(seats(id, "/api/performances"), "HIT", "AVAILABLE")
                        val user = newUser()
                        val hold = hold(id, user)
                        hold.status.shouldBe(201)
                        assertSeat(seats(id), "MISS", "HELD")
                        assertSeat(seats(id), "HIT", "HELD")
                        val pending = ComposeStack.request("${holdsPath(id)}/${hold.json()["id"].asString()}/confirm", HttpMethod.POST,
                            mapOf("X-User-Id" to user, "Idempotency-Key" to UUID.randomUUID().toString()))
                        pending.status.shouldBe(202)
                        settle(pending.json()["id"].asString()).status.shouldBe(200)
                        assertSeat(seats(id), "MISS", "SOLD")
                        assertSeat(seats(id), "HIT", "SOLD")
                    }
                }
            }

            `when`("좌석 캐시가 유효한 동안 홀드가 만료된다") {
                then("캐시의 5초 TTL 전에도 빈 좌석으로 조회된다") {
                    ComposeStack.assumeRunning()
                    ComposeStack.seatFixture { id ->
                        val start = System.nanoTime()
                        seedHold(id, newUser(), "3 seconds")
                        assertSeat(seats(id), "MISS", "HELD")
                        assertSeat(seats(id), "HIT", "HELD")
                        val elapsed = (System.nanoTime() - start) / 1_000_000
                        Thread.sleep((3_400L - elapsed).coerceAtLeast(0))
                        assertSeat(seats(id), "MISS", "AVAILABLE")
                        withClue("캐시 TTL이 지나기 전에 만료를 확인해야 한다") { (System.nanoTime() - start < 5_000_000_000L).shouldBe(true) }
                    }
                }
            }
        }

        given("Redis에서 홀드 요청을 거르고 PostgreSQL에 좌석을 저장한다") {
            `when`("임시 Redis 예약이 실패하거나 다른 요청과 경합한다") {
                then("PostgreSQL에 저장된 홀드 소유자는 바뀌지 않는다") {
                    ComposeStack.assumeRunning()
                    ComposeStack.seatFixture { id ->
                        repeat(2) { hold(id, newUser(), "A2").status.shouldBe(404) }
                        val owner = newUser()
                        val holdId = seedHold(id, owner, "5 minutes")
                        val encoder = Base64.getUrlEncoder().withoutPadding()
                        val key = "ticket:seat-reservation:" + listOf(id, "A1").joinToString(":") { encoder.encodeToString(it.toByteArray()) }
                        try {
                            ComposeStack.redis("EVAL", "redis.call('HSET', KEYS[1], 'owner', ARGV[1], 'token', 'provisional'); " +
                                "return redis.call('PEXPIRE', KEYS[1], 10000)", "1", key, newUser())
                            val rehold = hold(id, owner)
                            rehold.status.shouldBe(200)
                            rehold.json()["id"].asString().shouldBe(holdId)
                        } finally {
                            ComposeStack.redis("DEL", key)
                        }
                    }
                }
            }

            `when`("다른 예약 토큰으로 표시를 지우거나 오래된 상태로 캐시를 채우려 한다") {
                then("Lua 스크립트가 변경을 거절한다") {
                    ComposeStack.assumeRunning()
                    val prefix = "spring-test:${UUID.randomUUID()}"
                    val reservation = listOf("$prefix:hold")
                    val cache = listOf("$prefix:epoch", "$prefix:value")
                    try {
                        lua("seat-reserve", reservation, "alice", "current").shouldBe("1")
                        ComposeStack.redis("PEXPIRE", reservation.single(), "15000").shouldBe("1")
                        lua("seat-reserve", reservation, "bob", "other").shouldBe("-2")
                        lua("seat-release", reservation, "other").shouldBe("0")
                        val deadline = (System.currentTimeMillis() + 30_000).toString()
                        lua("seat-promote", reservation, "other", deadline).shouldBe("0")
                        lua("seat-promote", reservation, "current", deadline).shouldBe("1")
                        lua("seat-reserve", reservation, "bob", "other").shouldBe("-1")
                        lua("seat-release", reservation, "current").shouldBe("0")
                        val before = lua("seat-map-read", cache, "before").lineSequence().first()
                        lua("seat-map-invalidate", cache, "after")
                        val after = lua("seat-map-read", cache, "unused").lineSequence().first()
                        lua("seat-map-fill", cache, before, "stale", deadline).shouldBe("0")
                        lua("seat-map-fill", cache, after, "fresh", deadline).shouldBe("1")
                        lua("seat-map-read", cache, "unused").shouldBe("$after\nfresh")
                    } finally {
                        ComposeStack.redis("DEL", *(reservation + cache).toTypedArray())
                    }
                }
            }

            `when`("한 좌석에 홀드 요청 200건이 동시에 들어온다") {
                then("한 요청만 성공하고 DB까지 들어간 요청은 최대 20건이다") {
                    ComposeStack.assumeRunning()
                    ComposeStack.seatFixture { id ->
                        val baseline = holdCount()
                        val headers = List(200) { ComposeStack.admitted(id, newUser()) }
                        val statuses = ComposeStack.burst(holdsPath(id), HttpMethod.POST, headers)
                            .groupingBy { it.status }.eachCount()
                        statuses.shouldBe(mapOf(201 to 1, 409 to 199))
                        val databaseAttempts = holdCount() - baseline
                        withClue("DB까지 도달한 홀드 요청은 ${databaseAttempts}건이다") { (databaseAttempts in 1..20).shouldBe(true) }
                    }
                }
            }

            `when`("입장권을 발급한 뒤 Redis를 중지한다") {
                then("PostgreSQL을 사용해 좌석을 홀드하고 조회할 수 있다") {
                    ComposeStack.assumeRunning()
                    ComposeStack.seatFixture { id ->
                        val admitted = ComposeStack.admitted(id, newUser())
                        try {
                            ComposeStack.compose("stop", "-t", "1", "redis").checked()
                            ComposeStack.request(holdsPath(id), HttpMethod.POST, admitted).status.shouldBe(201)
                            assertSeat(ComposeStack.request("/concerts/$id/seats", headers = admitted), "MISS", "HELD")
                        } finally {
                            ComposeStack.compose("start", "--wait", "--wait-timeout", "30", "redis", timeout = 35).checked()
                        }
                    }
                }
            }
        }
    }

    private fun lua(name: String, keys: List<String>, vararg args: String): String {
        val script = Files.readString(ComposeStack.root.resolve("backend/src/main/resources/redis/$name.lua"))
        return ComposeStack.redis("EVAL", script, keys.size.toString(), *(keys + args).toTypedArray())
    }

    private fun holdCount(): Long = ComposeStack.apps.sumOf { app ->
        val response = ComposeStack.compose("exec", "-T", app, "wget", "-q", "-O", "-",
            "http://127.0.0.1:9091/actuator/metrics/ticket.hold.db").checked()
        ComposeStack.mapper.readTree(response)["measurements"].single { it["statistic"].asString() == "COUNT" }["value"].asLong()
    }

    private fun seedHold(id: String, user: String, interval: String): String {
        val holdId = UUID.randomUUID().toString()
        ComposeStack.sql("""
            UPDATE seats SET status = 'HELD', hold_id = '$holdId', held_by = '$user',
                hold_expires_at = now() + interval '$interval'
            WHERE performance_id = '$id' AND id = 'A1';
        """.trimIndent())
        return holdId
    }

    private fun assertSeat(reply: ComposeStack.Reply, cached: String, status: String) {
        withClue(reply.body) { reply.status.shouldBe(200) }
        reply.headers.getFirst("X-Cache").shouldBe(cached)
        (reply.json()["seats"].single { it["id"].asString() == "A1" }["status"].asString()).shouldBe(status)
    }

    private fun seats(id: String, prefix: String = "/concerts") =
        ComposeStack.request("$prefix/$id/seats", headers = ComposeStack.admitted(id, newUser()))

    private fun hold(id: String, user: String, seat: String = "A1") =
        ComposeStack.request(holdsPath(id, seat), HttpMethod.POST, ComposeStack.admitted(id, user))

    private fun holdsPath(id: String, seat: String = "A1") = "/api/performances/$id/seats/$seat/holds"
    private fun newUser() = "cache-${UUID.randomUUID()}"
}
