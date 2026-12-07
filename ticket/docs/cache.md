# 8장. Redis 좌석 캐시와 홀드 경합

`app1`, `app2`, `app3`는 Compose 내부 네트워크의 Redis를 공유한다. Redis는 호스트에 포트를 열지 않는다. 좌석 상태와 예매는 PostgreSQL에서 확정한다.

| 상황 | 동작 |
| --- | --- |
| 좌석 조회 | `GET /concerts/{id}/seats`와 기존 `GET /api/performances/{id}/seats`는 같은 공연 캐시를 쓴다. 캐시에서 응답하면 `X-Cache: HIT`, PostgreSQL에서 조회하면 `X-Cache: MISS`다. |
| 좌석 상태 변경 | 새 홀드 또는 결제 성공으로 판매가 커밋되면 해당 공연 캐시를 무효화한다. 캐시 TTL은 최대 5초이며, 그 안에 만료될 홀드가 있으면 가장 빠른 만료 시각까지만 유지한다. |
| 같은 좌석의 홀드 경합 | Lua가 임시 표시를 한 번에 확인하고 만든다. 다른 사용자의 홀드가 실제로 커밋됐다는 표시가 있으면 즉시 `409`를 반환한다. 임시 표시만 있으면 짧게 재확인한 뒤 PostgreSQL에서 판정한다. DB에서 실패하면 같은 요청의 표시만 되돌린다. 자기 홀드를 다시 요청해도 만료 시각은 늘어나지 않는다. |
| Redis에 접근할 수 없음 | 조회와 홀드는 PostgreSQL로 진행한다. 좌석 잠금, 만료 규칙, 예매 유일성은 그대로 적용된다. |

홀드 시도 중 PostgreSQL 경로로 넘어간 건수는 앱별 내부 Actuator의 `ticket.hold.db`로 센다. 이 지표는 SQL 문 수가 아니라 홀드 트랜잭션 진입 횟수다. [Spring Boot Actuator 메트릭 문서](https://docs.spring.io/spring-boot/reference/actuator/metrics.html)

캐시를 채울 때 조회 시작 시점의 세대 토큰을 비교한다. 그 사이 새 홀드나 판매로 캐시가 무효화되면 이전 조회 결과는 저장하지 않는다. Redis에 기록이 실패한 경우에는 남은 캐시 TTL까지 이전 조회 결과가 보일 수 있다. 임시 홀드 표시는 2초 후 자동 만료되며, PostgreSQL에서 성공한 요청만 DB의 원래 만료 시각까지 표시를 유지한다. [Redis Lua 원자 실행 문서](https://redis.io/docs/latest/interact/programmability/eval-intro/)

## 실행과 검증

`ticket/` 디렉터리에서 실행한다. [9장 실행 설정](queue.md)에 따라 서명 키를 설정한다. Spring 통합 테스트는 직접 만든 공연과 좌석만 사용하고, Redis를 중단한 테스트가 끝나면 다시 시작한다. 다른 작업에서 사용 중인 클러스터와 분리해 실행한다.

```sh
docker compose up -d --build --wait
./backend/gradlew -p backend test --tests org.study.infra.ComposeConfigurationTests
TICKET_TEST_COMPOSE=1 ./backend/gradlew -p backend test --tests org.study.infra.RedisCacheTests
TICKET_TEST_POSTGRES=1 ./backend/gradlew -p backend test --tests org.study.TicketApplicationTests
```

Compose 통합 테스트는 MISS/HIT, 상태 변경 후 무효화, 200건 중 홀드 성공 1건과 PostgreSQL 경로 20건 이하, Redis를 중단했을 때 이미 발급된 입장권으로 조회와 홀드가 되는지 확인한다. 별도 PostgreSQL Spring 테스트는 Redis에 연결할 수 없는 상태에서 홀드 500건과 예매 요청·콜백 20건의 결과를 확인한다.

[RED 로그](../verification/chapter-8-red.txt)와 [SHA-256](../verification/chapter-8-red.sha256)을 보존했다. 구성 테스트는 구현 전 3개 실패, 구현 후 3개 통과했다. Docker 소켓을 사용할 수 없어 실제 Redis와 PostgreSQL을 사용하는 테스트는 실행하지 못했다.
