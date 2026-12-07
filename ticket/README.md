# Ticket 예매 프로젝트

Kotlin/Spring Boot로 공연 목록 조회, 좌석맵 조회, 좌석 한 개의 5분 홀드, 모의 결제를 통한 예매 확정을 제공한다. Spring Data JPA로 PostgreSQL의 공연과 좌석을 조회하고 홀드와 예매를 저장한다. 첫 실행 시 Flyway가 테이블을 만들고 공연 `p1` 한 개와 A~J열 각 10석, 총 100석을 넣는다.

[12장 예매 화면](docs/frontend.md)은 [OpenAPI 계약](docs/openapi.yaml)에서 타입을 생성하고 Vite 프록시를 통해 예매 API에 연결한다.

[스터디 안내](docs/study.md)에는 예매 흐름을 따라 읽는 순서, 정합성 토론 질문, 함께 재현할 시나리오가 있다.

## 디렉터리 구조

```text
ticket/
├── backend/             Kotlin, Spring Boot, Gradle, Dockerfile
│   └── src/
│       ├── main/kotlin/org/study/
│       │   ├── screening/ 상영 회차에 해당하는 공연과 좌석맵 조회
│       │   ├── booking/   좌석 홀드, 예매 확정, 멱등성
│       │   ├── payment/   모의 결제 시도와 콜백 API
│       │   ├── queue/     회차별 대기열과 입장권
│       │   ├── events/    Outbox 발행과 알림 저장
│       │   └── demo/      로컬 시험 회차 생성과 초기화
│       ├── main/resources/ Flyway 마이그레이션과 Redis Lua
│       └── test/kotlin/    Spring·Kotest 테스트
├── frontend/            React, Vite, 생성된 API 타입
├── tests/e2e/           Playwright 브라우저 테스트
├── docs/                OpenAPI 계약과 구성·운영 문서
├── deploy/k8s/          Minikube 배포 매니페스트
├── infra/nginx/         요청 분산과 속도 제한 설정
├── scripts/             계약 확인, 트래픽 계산, 동시성 실행 도구
├── verification/        이전 단계의 검증 기록
├── docker-compose.yml   로컬 서비스 구성
├── start-local.command 로컬 실행 진입점
└── AGENTS.md            폴더 담당 규칙
```

현재 `performanceId`는 회차별 좌석과 대기열을 식별한다. 영화·상영관을 모델링할 때는 이 식별자를 상영 회차와 연결할 수 있다. 좌석 판매와 예매 확정, outbox 삽입은 [예매 서비스](backend/src/main/kotlin/org/study/booking/BookingService.kt)의 같은 트랜잭션에서 처리한다.

## 실행

이 문서의 명령은 `ticket/`에서 실행한다. Docker Compose 프로젝트 이름은 `system-design`으로 지정돼 있어 기존 로컬 데이터 볼륨을 찾는다.

```sh
bash ./start-local.command
```

Nginx와 애플리케이션 세 대를 함께 실행하는 방법은 [7장 인프라 실행과 검증](docs/infra.md)에 정리했다.

Redis 좌석 캐시와 홀드 경합을 확인하는 방법은 [8장 캐시 실행과 검증](docs/cache.md)에 정리했다.

[9장 대기열](docs/queue.md)에서 좌석 조회와 홀드에 필요한 입장권을 발급한다. Compose와 로컬 실행 모두 `TICKET_QUEUE_SIGNING_SECRET`을 설정해야 한다.

[10장 예매 알림](docs/events.md)에서 `events` 프로필로 Kafka와 알림 워커를 실행하고, 예매 확정부터 알림 저장까지 검증한다.

[11장 Minikube 배포](docs/k8s.md)에서 Mac Docker 드라이버로 예매 API와 저장소를 배포하고 HPA 및 Spring 스모크 테스트를 확인한다.

앱을 직접 실행하려면 `ticket/`에서 Docker Compose와 Java 17을 사용한다. PostgreSQL은 기본적으로 로컬 포트 5432를 사용한다. 포트를 바꾸려면 `TICKET_DB_PORT`를 설정한다. 로컬 JVM에서 대기열을 사용하려면 접근 가능한 Redis 주소를 `SPRING_DATA_REDIS_URL`에 지정한다. Compose 전체를 실행하면 내부 Redis를 바로 사용한다.

```sh
export TICKET_QUEUE_SIGNING_SECRET="$(openssl rand -hex 32)"
docker compose up -d --wait postgres
./backend/gradlew -p backend bootRun
```

| 메서드 | 경로 | 동작 |
| --- | --- | --- |
| GET | `/api/performances` | 공연 목록 조회 |
| POST | `/concerts/{performanceId}/queue` | 내 번호표 발급 또는 재조회 |
| GET | `/concerts/{performanceId}/queue/me` | 순번과 입장권 확인 |
| GET | `/concerts/{performanceId}/seats` 또는 `/api/performances/{performanceId}/seats` | 좌석맵 조회 (`X-Cache: HIT` 또는 `MISS`) |
| POST | `/api/performances/{performanceId}/seats/{seatId}/holds` | 5분 홀드 생성 (`201`) 또는 유효한 자기 홀드 반환 (`200`) |
| POST | `/api/performances/{performanceId}/seats/{seatId}/holds/{holdId}/confirm` | 결제 대기 예매 (`202`) 또는 이미 확정한 예매 (`200`) |
| POST | `/api/mock-payments/{bookingId}/callback` | 모의 결제 결과 반영 (`200`) |

대기열·좌석·홀드·확정 요청에는 로그인 대신 `X-User-Id`를 넣는다. 좌석 조회와 홀드에는 `X-Admission-Token`도 필요하다. 홀드 응답의 `id`를 확정 경로의 `{holdId}`로 사용한다. 확정 요청에는 `Idempotency-Key`를 넣는다. 같은 키와 경로의 재요청은 처음 수락한 상태 코드와 응답 본문을 재현한다. 이미 확정된 예매에 같은 사용자가 새 키로 요청하면 기존 확정 예매가 반환된다.

모의 결제사 역할을 하려면 결제 대기 응답의 `id`를 `BOOKING_ID`로 설정한 뒤 아래 요청을 보낸다. `outcome`을 `FAILURE`로 바꿔 실패를 재현할 수 있다. `TICKET_MOCK_PAYMENT_CALLBACK_TOKEN`을 설정한 환경에서는 같은 토큰을 사용한다.

```sh
curl -X POST "http://localhost:8080/api/mock-payments/$BOOKING_ID/callback" \
  -H "X-Mock-Payment-Token: ${TICKET_MOCK_PAYMENT_CALLBACK_TOKEN:-local-mock-payment-token}" \
  -H 'Content-Type: application/json' -d '{"outcome":"SUCCESS"}'
```

`AVAILABLE` 좌석은 바로 홀드할 수 있다. `HELD` 좌석의 만료는 서버 시각으로 판정하며 `expiresAt` 정각부터 다시 홀드할 수 있다. 유효한 자기 홀드를 재요청해도 만료 시각은 같다. 성공 콜백은 유효한 원래 홀드에 대해서만 좌석을 `SOLD`로 바꾼다. 늦은 성공은 `REFUND_REQUIRED`로 저장된다.

## 계약 검증

동일 좌석 홀드·예매 확정의 다중 서버 경합, 잠금 제거판, 두 홀드 방식의 비교는 [5장 동시성 검증](docs/concurrency.md)에 정리했다.

테스트 소스는 `backend/src/test/kotlin`에 모여 있다. `ticket/`에서 `./backend/gradlew -p backend test`로 Kotest 시나리오를 실행한다. `BehaviorSpec`의 `given`에는 전제 조건, `when`에는 요청이나 동작, `then`에는 기대 결과를 한글로 적는다. Spring 연동 시나리오는 Kotest Spring 확장과 Spring Test를 함께 사용한다. [결제 경계 테스트](backend/src/test/kotlin/org/study/booking/PaymentFlowTests.kt)에서 예매 요청 시점별 예시를 볼 수 있다.

PostgreSQL 실연동은 `TICKET_TEST_POSTGRES=1`, 실행 중인 Compose 클러스터 검증은 `TICKET_TEST_COMPOSE=1`, 실제 Redis 대기열 검증은 `TICKET_QUEUE_REDIS_IT=1`, Kafka 알림 연동 검증은 `TICKET_TEST_EVENTS=1`, Minikube 스모크 검증은 `TICKET_TEST_K8S=1`로 켠다. PostgreSQL 테스트는 임시 스키마에서 실행한다. HTTP 서버와 Redis를 실행한 뒤 `python3 scripts/contract_smoke.py`로 대기열부터 실제 예매까지 검증할 수 있다.

통과표를 한 번에 생성하려면 `./backend/gradlew -p backend story_report`를 실행한다. 기본 시나리오와 환경 변수로 활성화한 실연동 시나리오의 결과가 `backend/build/reports/tests/test/index.html`에 표시된다. Nginx 재시작 검증은 `TICKET_TEST_COMPOSE=1`을 켰을 때 포함된다.

6장의 결제 경계 테스트는 `./backend/gradlew -p backend test --tests org.study.booking.PaymentFlowTests`로 실행한다. 이 테스트는 고정한 서버 시계와 저장소 대역을 사용한다. 구현 전에는 13개 중 10개가 실패했다. 리뷰에서 발견한 숫자 콜백 회귀 테스트를 포함해 최종 14개가 통과했다. [RED 실행 로그](verification/chapter-6-red.txt)와 [실행 당시 SHA-256](verification/chapter-6-red.sha256)을 남겼다.

2장 당시 [RED 기록](verification/chapter-2-red.txt)의 SHA-256은 `136b7ee09cf45d2d5ebe93e2c4611c1fcce0aa1ff5c1b5f5a7816f995f22bf32`다. 당시 스모크 테스트의 SHA-256은 `15898cacbdea43cbe70c130c6207c9435d9ff17d943393446622432e6f5732d7`이고, 당시 OpenAPI 계약의 SHA-256은 `9a2eff82d8bf3a88c0bc8c823693d6ab54613fbac94bd3750e86273f3382a801`이다. 이 작업 디렉터리에 Git 저장소가 없어 SHA-256으로 기록했다.
