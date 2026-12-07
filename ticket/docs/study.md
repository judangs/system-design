# Ticket 예매 시스템 스터디

> 두 사용자가 같은 좌석을 고르고 결제 응답까지 유실됐다. 어떤 데이터와 규칙이 좌석을 한 번만 팔리게 하는가?

공연 목록에서 좌석 한 석을 예매해 보고, 같은 요청이 동시에 오거나 늦게 도착했을 때 어떤 결과가 남는지 코드와 테스트로 확인한다. 현재 구현에서 `performanceId`는 회차에 해당하며, 좌석의 식별자는 `(performance_id, seat_id)`다.

## 150분 진행안

| 경과 시간 | 배정 | 주제 | 남길 결과 |
| --- | ---: | --- | --- |
| 0~15분 | 15분 | 예매 한 바퀴와 시스템 구성 | 대기 번호, 홀드 ID, 예매 ID가 각각 어디서 생기는지 표시한 요청 흐름 |
| 15~40분 | 25분 | 좌석 경합과 DB 트랜잭션 | 같은 좌석을 노리는 두 요청의 실행 순서와 좌석별 유일성 규칙 |
| 40~65분 | 25분 | 만료 경계와 결제 멱등성 | 4분 59초·5분 정각·5분 1초의 응답과 재전송 결과 |
| 65~75분 | 10분 | 휴식 | — |
| 75~95분 | 20분 | Redis 대기열과 좌석 캐시 | 대기열 번호 발급 순서, 캐시 무효화 경합, Redis 중단 시 허용되는 동작 |
| 95~115분 | 20분 | Kafka Outbox와 알림 복구 | 릴레이와 소비자가 중단되는 지점별로 남는 데이터와 재처리 결과 |
| 115~140분 | 25분 | Nginx, 트래픽 계산, Minikube 확장 | 폴링 부하와 연결 예산 계산, 다음 부하 실험의 합격 기준 |
| 140~150분 | 10분 | 결과 정리 | 검증한 규칙, 관찰한 증거, 다음 실험 한 건 |

### PDF의 범위와 페이지 배분

PDF는 **표지·진행표 2쪽, 본문 25쪽, 부록 3쪽**으로 잡는다. 같은 회차의 좌석 `A1`과 사용자 `u1`·`u2`를 여러 장에서 다시 사용한다. 예매 성공, 경합, 만료 실습은 각각 새 회차로 시작하고 각 실습 내에서만 홀드 ID와 예매 ID를 이어서 추적한다.

| 페이지 | 진행 시간 | 본문에서 함께 읽을 범위 | 참여자가 남길 근거 |
| --- | --- | --- | --- |
| 1~2쪽 · 시작 | 0~15분 구간의 도입 | 핵심 질문, 150분 진행표, 어떤 실습이 실제 서버나 가상 서버를 쓰는지 표시 | 브라우저를 조작할 사람과 응답을 기록할 사람을 정한다. |
| 3~5쪽 · 예매 흐름 | 0~15분 | 아키텍처 그림, OpenAPI의 대기열·홀드·확정·콜백, `frontend/src/api/client.ts`에서 ID와 헤더가 전달되는 지점 | 실제 예매 한 건의 요청 순서와 홀드 ID·예매 ID를 적는다. |
| 6~9쪽 · 좌석 경합 | 15~40분 | `BookingService.hold`, `SeatRepository.lockSeat`, 좌석별 예매 `UNIQUE`, 두 트랜잭션의 실행 순서 | 어떤 지점에서 두 번째 요청이 대기하거나 `409`가 되는지 그리고, 확정 행 수를 확인할 방법을 적는다. |
| 10~14쪽 · 결제와 만료 | 40~65분 | `confirm`의 멱등 키 등록과 응답 재현, `processMockPayment`의 홀드·소유자·만료 확인, 고정 시계 결제 테스트 | 4분 59초·5분 정각·5분 1초의 기대 응답을 채우고, 늦은 콜백 실습에서 `REFUND_REQUIRED`와 `CONFIRMED`를 비교한다. |
| 휴식 | 65~75분 | — | — |
| 15~18쪽 · Redis | 75~95분 | `waiting-room.lua`의 번호 발급, `WaitingRoom.position`과 `AdmissionTokens.requireValid`, `SeatMapCache`와 `SeatTraffic`의 캐시 만료·무효화 | 같은 사용자의 번호 재사용과 `MISS → HIT → 홀드 후 MISS`를 확인한다. Redis 중단 시 기존 입장권과 신규 진입의 차이를 설명한다. |
| 19~22쪽 · Kafka와 알림 | 95~115분 | 예매·좌석·outbox의 한 트랜잭션, `publishNext`의 발행 확인, `onMessage`의 저장·오프셋 커밋 순서 | 릴레이와 소비자가 각각 종료됐을 때 남는 행을 예측하고, SQL 조회 결과나 테스트 단언과 대조한다. |
| 23~26쪽 · 장애·트래픽·확장 | 115~140분 | Nginx의 조회 우회·POST 재시도 정책, `capacity.md`의 폴링 계산, HPA와 Hikari 연결 예산 | 요청 분산 헤더를 확인하고 폴링 간격 변경의 영향과 다음 부하 실험의 합격 기준을 적는다. |
| 27쪽 · 정리 | 140~150분 | 장별 증거를 종합하는 기록지 | 그룹별로 지켜야 할 규칙 한 가지와 다음 실험 한 건을 발표한다. |
| 28~30쪽 · 부록 | 사전 준비·후속 실험 | 28쪽은 로컬·가상 환경 실행, 29쪽은 실제 DB·Redis·Kafka 검증과 장애 복구 절차, 30쪽은 조건부 `UPDATE` 비교·Minikube·측정 참고 자료 | 본문에서 나온 질문을 스터디 후 재현할 명령과 원문 위치를 찾는다. |

본문의 코드 해설은 **질문 → 소스 발췌 → 실행 순서 또는 상태표 → Given·When·Then → 확인할 증거** 순서로 맞춘다. 각 발췌에 저장소 상대 경로와 함수 이름, PDF 작성 시점의 줄 번호를 붙인다. 줄 번호보다 상태를 읽는 시점, 트랜잭션이 커밋되는 위치, 실패 시 남는 값이 먼저 보이도록 주석을 단다. 예를 들어 좌석 경합장은 `hold`와 `lockSeat`의 핵심 줄, A·B 실행 순서, 테스트의 `201`·`409` 단언을 한 흐름으로 배치한다.

조건부 `UPDATE`의 전체 코드와 500건 벤치마크 명령, Kafka 전체 설정, Minikube 설치와 HPA 실측, OpenAPI 타입 생성 절차는 부록과 프로젝트 원문에서 다룬다. 본문에는 채택 중인 행 잠금과 후보 방식의 차이, Kafka가 멈춘 경우의 데이터 상태, Pod 수에 따른 DB 연결 예산처럼 코드 읽기와 토론에 필요한 부분을 싣는다. 기존 p50·p95는 **미측정**, 용량 계산은 **가정**, 실습에서 얻은 값은 **관찰 결과**로 표시한다. [동시성 비교](concurrency.md) · [트래픽 가정](capacity.md) · [Minikube 운영](k8s.md) · [OpenAPI 타입 생성](frontend.md#api-타입)

### 진행자 운영 순서

1. **첫 15분에는 실제 예매 한 건을 따라간다.** 진행자가 화면을 공유해 네트워크 요청과 상태를 보여 주고 참여자는 어떤 ID가 다음 요청에 쓰이는지 표시한다. 로컬 Compose가 준비되지 않았으면 `/scenarios`에서 브라우저 동작을 보여 주고, 예매 API의 전체 흐름은 계약과 코드로 따라간다.
2. **각 주제는 먼저 예상하고 나서 확인한다.** 25분 구간은 예상 5분·코드 읽기 8분·실습 9분·정리 3분, 20분 구간은 예상 3분·코드 읽기 7분·실습 7분·정리 3분을 기준으로 한다. 그룹에서 조작자와 기록자를 정하고 휴식 뒤 역할을 바꾼다.
3. **시간 경계는 가상 시나리오로, 영속성은 실제 환경의 증거로 확인한다.** 결제 만료는 `/scenarios`와 고정 시계 테스트를 사용한다. 좌석별 확정 행이나 중복 알림은 준비된 로컬 환경의 SQL로 확인한다. 실제 환경을 기동할 수 없으면 테스트의 단언을 읽고 기록지에는 `코드 확인`으로 표시한다. 장애 중지와 대량 요청은 사전 준비된 분리 스택에서만 진행한다.
4. **마지막 10분에는 다음 실험을 결정한다.** `실패 상황 → 지켜야 할 규칙 → 관찰한 증거와 환경 → 다음 실험` 순서로 정리한다. 예를 들어 결제 응답 유실을 다룬 그룹은 같은 예매 ID가 반환되는지와 PostgreSQL 확정 행이 하나인지 함께 확인할 실험을 고른다.

### 시작 전 준비

사전 읽기는 [사용자 스토리 US-03~06](stories.md)와 [OpenAPI 계약](openapi.yaml)이면 충분하다. 진행자는 로컬 앱이 뜨는지 확인하고 `/?user=u1`, `/?user=u2`에 각각 접속한다. 실습은 한 사람이 브라우저를 조작하고 다른 사람이 Network의 HTTP 상태·헤더·ID를 기록하면 두 요청을 비교하기 쉽다. 같은 로컬 스택을 쓰면 **테스트 초기화**가 모든 참여자에게 새 회차를 적용하므로 실습 시작 전에 한 번만 누른다. [로컬 실행과 시나리오 안내](frontend.md)

| 준비된 환경 | 사용할 실습 | 남길 수 있는 증거 |
| --- | --- | --- |
| Docker Compose와 Vite | 저장소 루트에서 `bash ticket/start-local.command`를 실행하고 터미널에 나온 주소를 연다. | 실제 예매 응답과 `X-App-Id`, `X-Cache`, DB 행을 확인한다. |
| Vite만 실행 가능 | `ticket/`에서 `npm --prefix frontend ci`와 `npm --prefix frontend run dev`를 실행하고 `/scenarios`를 연다. | 가상 응답으로 UI와 시간 경계 시나리오를 재현한다. |
| 서버 없이 코드만 볼 수 있음 | 아래 순서도와 실습 표를 보고 코드를 읽거나 기본 Kotest를 실행한다. | 코드에서 확인한 분기와 테스트의 기대값을 기록한다. |

화면 재현, 기본 Kotest, PostgreSQL·Redis·Kafka 실연동은 확인 범위가 다르다. 실습 결과에 어느 환경에서 무엇을 관찰했는지 함께 적는다.

## 0~15분 · 예매 한 건을 따라가기

브라우저의 Network 탭에서 **Preserve log**를 켜고 대기열 입장부터 모의 결제까지 실행한다. 실제 앱에 들어오는 요청과 알림의 흐름을 먼저 한 장으로 그린다.

```mermaid
flowchart LR
    Browser[브라우저] --> Vite[Vite 프록시]
    Vite --> Nginx[Nginx]
    Nginx --> App[Spring Boot 앱 3대]
    App --> Redis[Redis 대기열·캐시]
    App --> PG[PostgreSQL 좌석·예매·Outbox]
    PG --> Relay[릴레이]
    Relay --> Kafka[Kafka booking-events]
    Kafka --> Notifier[알림 소비자]
    Notifier --> PG
```

| 단계 | 요청과 저장 위치 | 확인할 결과 |
| --- | --- | --- |
| 대기열 입장과 순번 확인 | `POST /concerts/{id}/queue` → `GET /concerts/{id}/queue/me`. Redis Lua가 회차·사용자별 번호를 발급한다. | 같은 사용자는 같은 번호를 받는다. 차례가 된 뒤 첫 조회에서 2분 입장권을 받는다. |
| 좌석 조회 | `GET /concerts/{id}/seats`. 유효한 입장권을 확인한 뒤 Redis 캐시나 PostgreSQL에서 읽는다. | `X-Cache`로 `MISS`와 `HIT`를 확인한다. 다음 조회가 캐시 TTL 안에 들어와야 `HIT`를 관찰할 수 있다. |
| 좌석 홀드 | `POST /api/performances/{id}/seats/{seatId}/holds`. Redis가 경합을 줄이고 PostgreSQL이 좌석 잠금과 상태로 판정한다. | 새 홀드는 `201`, 유효한 자기 홀드는 같은 ID와 만료 시각으로 `200`, 다른 사용자의 유효 홀드나 판매 좌석은 `409`다. |
| 결제 요청 | 홀드의 `/confirm`에 `Idempotency-Key`를 보낸다. PostgreSQL에 결제 시도와 키의 최초 수락 응답을 기록한다. | 처음 수락하면 `202 PENDING`이다. 좌석은 홀드가 유효한 동안 `HELD`다. |
| 결제 결과·알림 | `POST /api/mock-payments/{bookingId}/callback`. 유효한 성공은 좌석 `SOLD`, 확정 예매, outbox 이벤트를 한 트랜잭션에서 저장한다. | 성공 콜백 뒤 `CONFIRMED`를, 이후 Kafka를 거쳐 저장되는 `notifications` 행을 확인한다. |

홀드 응답의 `id`와 `expiresAt`, 확정 요청의 `Idempotency-Key`, `202` 응답의 `id`를 한 줄씩 적는다. 홀드 ID는 `/confirm`의 경로에, 결제 시도 ID는 `/callback`의 경로에 쓰인다. 유효한 성공 콜백 후에는 결제 시도와 확정 예매가 같은 ID로 연결된다. 앞뒤 요청의 `X-App-Id`가 달라도 예매가 이어지는 이유를 다음 구간에서 찾는다. [프런트 API 호출 코드](../frontend/src/api/client.ts)

## 15~40분 · 좌석 경합과 DB 트랜잭션

### 두 요청의 순서를 그리기

1. `u1`, `u2`가 같은 회차에 입장하고 같은 빈 좌석을 선택한다. `201`, `409`와 충돌 안내를 기록한다. 한쪽 좌석맵이 먼저 갱신돼 실제 요청이 한 건만 나갔다면 Network 기록에도 그 차이를 남긴다.
2. HTTP 응답에 앞서 PostgreSQL에서 어떤 일이 일어났는지 그린다. 트랜잭션 A가 좌석 행을 잠그고 `HELD`로 저장한 뒤 커밋한다. 같은 행을 잠그려던 B는 대기했다가 커밋된 상태를 읽고 다른 사용자 홀드를 거절한다.
3. 잠금 없이 A와 B가 모두 `AVAILABLE`을 읽는 순서를 그려 본다. 두 요청이 성공을 반환한 뒤 어느 홀드 ID가 DB에 남을지 토론한다. `bookings`의 `UNIQUE (performance_id, seat_id)` 제약이 적용되는 시점도 표시한다.

읽는 순서는 [예매 서비스의 `hold`](../backend/src/main/kotlin/org/study/booking/BookingService.kt) → [좌석 저장소의 `lockSeat`](../backend/src/main/kotlin/org/study/screening/SeatRepository.kt) → [예매 테이블 제약](../backend/src/main/resources/db/migration/V3__name_booking_seat_unique_constraint.sql)이다. `UNIQUE`는 확정 행에 적용되므로 홀드 요청에서 `201`이 한 건이라는 계약도 별도로 테스트한다.

### 행 잠금과 조건부 UPDATE 비교

| 비교할 점 | 현재 `PESSIMISTIC_WRITE` | 조건부 `UPDATE` 후보 |
| --- | --- | --- |
| 홀드 성공 경로 | 좌석 행을 잠그고 상태를 판정한 뒤 갱신한다. | 좌석이 `AVAILABLE`이거나 만료된 `HELD`일 때만 갱신한다. |
| 갱신이 일어나지 않는 경우 | 읽은 행으로 자기 홀드와 다른 사용자 점유를 구분한다. | 갱신이 0건이면 조회해서 자기 홀드 `200`, 없는 좌석 `404`, 점유 충돌 `409`를 구분한다. |
| 서버 시각을 읽는 위치 | 잠금을 얻은 뒤 읽는다. | `UPDATE` 전에 읽는다. 잠금 대기가 길어지면 대기 중 만료된 좌석을 이번 요청이 잡지 못하거나 응답 시 남은 시간이 줄 수 있다. |

두 방식은 같은 500건, 같은 앱 수와 DB로 비교한다. `201` 1건·`409` 499건·5xx 및 전송 오류 0건을 먼저 확인하고, 반복 회차의 p50·p95와 DB 경로 진입 수를 비교한다. `409`가 빠르게 늘어 전체 p95가 낮아지는 경우에는 성공 응답 지연도 따로 본다. 현재 잠금 제거판의 경합 RED는 미확인이고 두 방식의 p50·p95는 미측정이다. [부하 비교 방법과 기록](concurrency.md)

**토론.** 잠금을 제거한 실행에서 500건이 모두 예상대로 응답했다면 어떤 추가 증거가 있어야 안전하다고 결론 내릴 수 있을까? 두 트랜잭션이 같은 과거 상태를 읽게 하려면 테스트의 어느 지점에서 만나게 해야 할까?

## 40~65분 · 만료 경계와 결제 멱등성

입장권 2분은 좌석 조회와 새 홀드를 허용하는 시간이다. 좌석 홀드 5분은 해당 홀드로 결제를 확정할 수 있는 시간이다. 프런트는 서버가 준 만료 시각으로 남은 시간을 표시하고, 수락 여부는 서버 시계로 판정한다. 유효한 자기 홀드를 다시 요청해도 만료 시각은 그대로다. [제품 정책](PRD.md) · [결제 경계 테스트](../backend/src/test/kotlin/org/study/booking/PaymentFlowTests.kt)

| 홀드 후 시각 | 기존 홀드의 첫 확정 요청 | 이미 `PENDING`인 기존 시도에 첫 성공 콜백 |
| --- | --- | --- |
| 4분 59초 | 본인 홀드라면 `202 PENDING` | 동일 홀드가 유효하면 `CONFIRMED` |
| 5분 정각 | `409`. 새 홀드 요청을 받을 수 있다. | `REFUND_REQUIRED`. 이전 시도로 좌석을 판매하지 않는다. |
| 5분 1초 | `409` | `REFUND_REQUIRED` |

표의 각 칸은 독립 실행이다. 이미 수락한 결제 요청을 같은 키로 재전송하거나 이미 처리한 성공 콜백을 반복하면 최초 처리 결과를 돌려준다. 유효한 남의 홀드를 그대로 지정한 확정 요청은 `403`이고, 모의 결제 실패는 `FAILED`로 기록되며 기존 홀드는 원래 시각까지 유지된다. [서비스 분기](../backend/src/main/kotlin/org/study/booking/BookingService.kt)

### 응답 유실과 만료 경합 실습

| Given · 전제 | When · 동작 | Then · 확인할 결과 |
| --- | --- | --- |
| 결제 요청은 저장됐고 응답 도중 연결이 끊겼다. | 같은 키와 같은 홀드로 확정 요청을 다시 보낸다. | `202`와 같은 결제 시도 ID가 돌아온다. 이미 성공 콜백까지 처리됐다면 같은 키 재전송의 `PENDING`은 최초 응답이다. |
| 한 사용자가 한 홀드에 키를 이미 사용했다. | 같은 사용자가 키를 다른 좌석이나 홀드에 쓴다. | `409`가 반환된다. 사용자 두 명이 각자 같은 키 문자열을 사용하는 경우에는 사용자마다 별도 범위가 적용된다. |
| 결제 시도가 `PENDING`이다. | 같은 키의 확정 요청과 같은 결과의 성공 콜백을 단계별로 20번씩 보낸다. | 단계별로 같은 예매 ID가 반환된다. 확정 예매, 판매 좌석, outbox 행은 각각 한 건이다. |
| A의 결제가 `PENDING`이고 A의 홀드가 5분 정각에 도달했다. | B가 같은 좌석을 새로 홀드하고 결제를 요청한 뒤 A와 B의 성공 콜백을 보낸다. | A는 `REFUND_REQUIRED`, B는 `CONFIRMED`다. A의 성공 결과로 B의 홀드나 판매 상태가 바뀌지 않는다. |

`/scenarios`의 **동시 결제와 좌석 정합성**에서 마지막 두 사례를 기다리지 않고 재현한다. 각 사용자 응답과 예매 ID를 적은 뒤 가상 기록과 실제 Spring 테스트가 단언하는 DB 상태를 대조한다. 결제 메서드는 기존 키를 찾아 응답을 재현하고, 콜백은 좌석을 잠근 뒤 현재 홀드 ID·소유자·만료를 확인한다. [프런트 시나리오](frontend.md#동시-결제와-데이터-정합성) · [멱등 키 저장소](../backend/src/main/kotlin/org/study/booking/BookingIdempotencyRepository.kt)

**토론.** 같은 키가 최신 상태를 반환하도록 바꾸면 응답 유실 재시도 계약은 어떻게 달라질까? 이미 확정한 사용자가 같은 홀드에 새 키를 쓰면 기존 확정 예매가 반환된다. 최초 수락 결과와 최신 상태를 분리해서 보여 주려면 API에 어떤 동작이 필요할까?

## 75~95분 · Redis 대기열과 좌석 캐시

### 번호표와 입장권

같은 사용자로 탭 두 개를 열고 같은 회차에 진입한 뒤 다른 사용자로 한 번 더 진입한다. 같은 사용자가 받은 두 번호와 다른 사용자가 받은 다음 번호를 적는다. Lua에서 기존 번호 조회와 `INCR`·저장을 묶고, 대기열 요청 시 서버 시각으로 지난 회차를 계산해 `serving`을 갱신한다. 차례에 도달한 사용자는 첫 순번 확인에서 120초 동안 유효한 입장권을 받고, 그 뒤 재조회해도 만료 시각은 같다. [대기열 Lua](../backend/src/main/resources/redis/waiting-room.lua) · [입장권과 Spring 테스트](queue.md)

검증 사례로 대기 중인 번호, 만료 정각의 입장권, 다른 사용자나 회차에 재사용한 입장권을 비교한다. `1,000명 동시 번호 발급` 테스트에서는 번호 집합이 연속이고 중복이 없는지 확인한다. 같은 사용자의 중복 진입은 별도로 묶어, 발급 건수와 사용자 수가 일치하는지 판정한다. [Redis 번호 발급 테스트](../backend/src/test/kotlin/org/study/queue/QueueRedisIntegrationTests.kt)

### 캐시 채우기와 Lua의 경계

1. 좌석맵을 같은 회차에서 연달아 조회해 `MISS → HIT`를 살펴본다. 다른 참여자가 캐시를 이미 채웠다면 새 테스트 회차에서 처음 조회한다.
2. 홀드 성공 직후에 다시 조회해 새 상태와 `MISS`를 확인한다. Redis 조회·채우기와 DB 홀드의 커밋 순서를 함께 표시한다.
3. 조회 A가 이전 세대를 읽고, 홀드 B가 캐시를 무효화하고, 그 뒤 A가 이전 결과를 Redis에 쓰는 순서를 그린다. 현재 구현은 세대 토큰이 일치할 때만 캐시를 채우고, 최대 5초 TTL 안에 홀드가 만료되면 그 만료 시각까지로 캐시 수명을 줄인다.

Redis의 임시 홀드 표시는 DB 커밋 전에는 잠정적이다. 다른 소유자의 커밋 완료 표시는 `409`를 빠르게 반환할 수 있고, DB에서 실패하면 요청 토큰이 일치하는 자신의 표시만 지운다. 200건 경합 실연동의 기대값은 홀드 성공 1건과 `ticket.hold.db` 증가량 20건 이하다. 이 지표는 홀드 트랜잭션 진입 횟수로, 좌석 조회까지 포함한 SQL 수를 계산할 때는 별도 계측이 필요하다. [캐시 동작과 실연동](cache.md) · [Redis 캐시 테스트](../backend/src/test/kotlin/org/study/infra/RedisCacheTests.kt)

**토론.** Redis가 중단됐을 때 대기열은 `503`이지만 이미 유효한 입장권을 가진 사람은 좌석 조회와 홀드를 계속할 수 있다. 서비스 전체를 같은 방식으로 제한할 경우 누구에게 어떤 영향이 갈까? 캐시에는 빈 자리로 보였지만 홀드가 `409`가 된 상황을 사용자에게 어떻게 설명할까?

## 95~115분 · Kafka Outbox와 알림 복구

`processMockPayment`에서 예매 행 저장, 좌석 `SOLD`, 결제 상태 `CONFIRMED`, outbox 추가의 트랜잭션 경계를 표시한다. 그다음 `publishNext`와 `onMessage`를 따라가며 DB 커밋, Kafka 발행 확인, 소비자 오프셋 커밋을 각각 표시한다. 알림 결과는 `notifications` 테이블에서 확인한다. [예매 서비스](../backend/src/main/kotlin/org/study/booking/BookingService.kt) · [릴레이](../backend/src/main/kotlin/org/study/events/BookingEventRelay.kt) · [소비자](../backend/src/main/kotlin/org/study/events/BookingEventNotifier.kt)

| 중단 지점 | 저장돼 있을 수 있는 상태 | 복구 후 확인할 결과 |
| --- | --- | --- |
| 확정 트랜잭션에서 outbox 삽입 실패 | 예매·좌석 판매·outbox 변경이 모두 롤백된다. | 같은 콜백을 다시 보낼 수 있다. 재실행 후 해당 좌석의 확정 행은 한 건이다. |
| Kafka 중단 중 확정 | DB에 확정 예매가 있고 outbox의 `published_at`은 비어 있다. | 브로커 복구 뒤 발행 시각이 기록되고 알림 한 건이 저장된다. |
| 릴레이가 Kafka 발행 확인 뒤 DB 커밋 전에 종료 | 메시지는 브로커에 도착했지만 outbox 행은 발행 대기다. | 릴레이가 같은 `eventId`를 다시 발행할 수 있다. |
| 소비자가 알림 저장 뒤 오프셋 커밋 전에 종료 | 알림 한 행은 저장됐고 Kafka가 아직 다음 위치를 기록하지 않았다. | 메시지를 다시 읽어도 `event_id` 유일성으로 알림 행은 한 건이다. |

### 실제 확정 행을 조회하기

Compose로 예매를 완료했다면 `ticket/`에서 `docker compose exec postgres psql -U ticket -d ticket`으로 접속한다. 아래 UUID 예시를 브라우저의 확정 응답 `id`로 바꿔 조회한다. 브로커 중지를 재현할 때는 별도 로컬 스택에서 [Kafka 연동 테스트](../backend/src/test/kotlin/org/study/events/BookingEventsIntegrationTests.kt)의 복구 절차를 사용한다.

```sql
\set booking_id '00000000-0000-0000-0000-000000000000'

SELECT b.id, b.performance_id, b.seat_id, s.status AS seat_status,
       o.event_id, o.published_at, n.created_at AS notified_at
FROM bookings b
JOIN seats s ON s.performance_id = b.performance_id AND s.id = b.seat_id
LEFT JOIN booking_outbox o ON o.booking_id = b.id
LEFT JOIN notifications n ON n.event_id = o.event_id
WHERE b.id = :'booking_id'::uuid;
```

알림이 지연됐을 때 `event_id`가 있는지, `published_at`이 있는지, `notified_at`이 있는지를 순서대로 확인한다. [이벤트 저장 구조](../backend/src/main/resources/db/migration/V5__add_booking_events.sql)

**토론.** 소비자가 오프셋을 먼저 커밋한다면 어느 지점에서 알림이 영구 누락될 수 있을까? 릴레이가 `FOR UPDATE SKIP LOCKED`로 행을 가져온 뒤 Kafka의 응답을 기다리는 동안 DB 커넥션을 점유한다. 브로커가 느릴 때 납기와 DB 비용을 함께 보려면 무엇을 측정할까?

## 115~140분 · Nginx, 트래픽 계산, Minikube

### 10분 · 앱 장애와 재시도

Nginx의 읽기와 쓰기 경로를 찾아 같은 장애에서 서로 어떻게 동작하는지 본다. `GET`·`HEAD`는 연결 오류나 설정된 upstream 오류에서 다른 앱으로 넘어갈 수 있다. `POST` 응답을 받지 못한 경우 클라이언트가 동일한 `Idempotency-Key`로 확정 요청을 재전송한다. 사용자별 한도는 초당 5건과 burst 10이며 초과 시 `429`, `Retry-After`, `RATE_LIMITED`를 반환한다. [Nginx 설정](../infra/nginx/default.conf) · [분배·장애 검증](infra.md)

| 실습 | 관찰할 항목 | 후속 질문 |
| --- | --- | --- |
| 세 앱에 조회를 분배한다. | `X-App-Id`와 앱별 요청 수 | 30건을 비교할 때 사용자별 속도 제한이 분배 실험을 가리지 않으려면 요청을 어떻게 보낼까? |
| 결제 첫 응답이 유실되고 다른 앱으로 재시도한다. | `Idempotency-Key` 유지, 같은 예매 ID, 좌석별 확정 행 한 건 | 프런트에서 버튼 연타를 막아도 다중 탭이나 응답 유실에는 어떤 서버 규칙이 필요한가? |
| 대기열 폴링에서 `429`를 받는다. | `Retry-After` 이후 `200`을 받은 시각 | 클라이언트가 같은 시각에 한꺼번에 다시 보내는 현상을 어떻게 측정할까? |

### 15분 · 계산과 측정 설계

두 그룹이 같은 가정으로 계산한 뒤 차이를 설명한다. 100만 명이 60초에 접속하고 초당 200명이 입장한다면 60초 시점 대기 인원은 `1,000,000 − 60 × 200 = 988,000명`이다. 그 구간에서 5초 폴링은 `197,600 req/s`, 10초 폴링은 `98,800 req/s`다. 좌석 조회와 홀드는 1인 2회 가정에서 각각 `400 req/s`다. 폴링 평균이 절반으로 줄어도 특정 초에 몰리는 요청과 입장권을 확인하기까지의 지연은 별도로 살펴본다. [트래픽 가정과 공식](capacity.md)

| 토론할 변경 | 계산하거나 확인할 것 |
| --- | --- |
| 입장 속도를 초당 200명에서 400명으로 높인다. | 같은 가정에서 60초 시점 대기 인원은 `976,000명`이다. 5초 폴링은 `195,200 req/s`, 좌석 조회와 홀드는 각각 `800 req/s`다. 대기열 쪽 감소와 예매 쪽 증가를 비교한다. |
| 현재 구현의 부하를 계산한다. | 기존 결제·SQL 표에 두 단계 결제, outbox와 알림 저장, 캐시 적중률, 홀드 충돌률, 재시도를 넣으면 어떤 API와 SQL 행이 달라지는지 적는다. |
| HPA로 앱을 늘린다. | CPU 목표 70%, 최대 3 Pod, Pod당 최대 연결 10개다. 정상 최대 30개, 롤링 배포 추가 Pod 한 개를 포함하면 40개다. DB 한도 100과 예약분 3개를 기준으로 각각 67개와 57개가 남는다. |
| p95가 높아졌는데 앱 CPU는 낮다. | 앱 확장 전에 좌석 행 잠금 대기, Hikari 풀 대기, Redis 적중률, API별 응답 상태를 비교한다. CPU 기반 HPA가 대응할 수 있는 병목과 별도 조치가 필요한 병목을 토론한다. |

다음 부하 실험의 합격 기준을 한 그룹당 하나 작성한다. `요청 유형과 비율`, `목표 RPS와 유지 시간`, `API별 p95`, `5xx·전송 오류 수`, `좌석별 확정 행 수`를 포함한다. `409`는 경합 결과로 따로 센다. 용량 계산은 가정이며 서버 1대의 처리량과 NFR-01의 목표 수치는 실측 후 채운다. [Minikube와 DB 연결 예산](k8s.md) · [성능 목표 초안](PRD.md#nfr-01-오픈-트래픽-처리-목표-초안)

## 140~150분 · 결과 정리

각 그룹이 2분 이내로 `실패 상황 → 지켜야 할 규칙 → 관찰한 증거 → 다음 실험`을 말한다. 응답 코드와 데이터 증거를 함께 붙인다. 예를 들어 같은 키 재시도 중 앱이 바뀌었다면 두 응답의 예매 ID와 PostgreSQL의 확정 행 수를 함께 기록한다.

| 실패 상황 | 지켜야 할 규칙 | 관찰 결과와 환경 | 다음 실험 |
| --- | --- | --- | --- |
| 예시 · Kafka 발행 확인 직후 릴레이 종료 | 예매 한 건과 사용자 알림 한 건을 유지한다. | 코드에서 발행 확인과 DB 커밋의 순서를 확인했다. | 같은 이벤트를 두 번 발행하고 `notifications`의 행 수를 비교한다. |
| 스터디 기록 |  |  |  |

## 스터디에서 읽거나 실행할 테스트

| 확인할 규칙 | 테스트 | 확인 범위 |
| --- | --- | --- |
| 서버 시각으로 만료를 판정하고 동일 키를 재현한다. | [PaymentFlowTests](../backend/src/test/kotlin/org/study/booking/PaymentFlowTests.kt) | 고정 시계와 대역 저장소로 HTTP 응답과 경계 분기를 확인한다. |
| 사용자와 회차가 일치하는 유효한 입장권만 허용한다. | [QueueHttpTests](../backend/src/test/kotlin/org/study/queue/QueueHttpTests.kt) | MockMvc로 서버의 입장권과 요청 경계를 확인한다. |
| 실제 좌석 경합에서 홀드와 예매는 한 건이고 outbox 실패는 롤백된다. | [TicketApplicationTests](../backend/src/test/kotlin/org/study/TicketApplicationTests.kt) · [이중 JVM 경합 스크립트](concurrency.md#실행-방법) | PostgreSQL 통합 테스트와 다중 서버 HTTP 부하로 확인한다. |
| Redis 캐시가 무효화되고 장애에도 기존 입장권이 동작한다. | [RedisCacheTests](../backend/src/test/kotlin/org/study/infra/RedisCacheTests.kt) | Compose에서 `X-Cache`, DB 경로 진입 수, Redis 중단 시 응답을 확인한다. |
| 중복 이벤트도 알림 한 건으로 수렴한다. | [EventWorkerTests](../backend/src/test/kotlin/org/study/events/EventWorkerTests.kt) · [BookingEventsIntegrationTests](../backend/src/test/kotlin/org/study/events/BookingEventsIntegrationTests.kt) | 워커 처리 순서는 기본 테스트에서, 브로커·소비자 재시작과 실데이터는 이벤트 통합 테스트에서 확인한다. |

`ticket/`에서 기본 시나리오를 실행한다. 전체 보고서는 `./backend/gradlew -p backend story_report`로 생성한다. 실제 PostgreSQL, Redis, Kafka 연동의 환경 변수와 준비 조건은 [계약 검증 안내](../README.md#계약-검증)에 있다.

```bash
./backend/gradlew -p backend test \
  --tests org.study.booking.PaymentFlowTests \
  --tests org.study.queue.QueueHttpTests \
  --tests org.study.events.EventWorkerTests
```
