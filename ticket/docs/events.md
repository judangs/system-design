# 10장. 예매 확정 알림

모의 결제 성공으로 예매가 처음 `CONFIRMED`가 되면 Spring Boot가 예매, 좌석의 `SOLD` 상태, `booking_outbox` 행을 같은 PostgreSQL 트랜잭션에서 커밋한다. 결제 대기, 결제 실패, 환불 필요에는 이벤트를 만들지 않는다. 같은 성공 콜백을 다시 받으면 이전 예매 결과를 반환하며 outbox에는 예매당 한 행만 저장한다.

Compose의 `events` 프로필은 KRaft 브로커 한 대와 Spring Boot 워커 `events-relay`, `events-notifier`를 시작한다. API의 예매 확정은 PostgreSQL 커밋으로 끝나므로 Kafka가 멈추는 동안에도 출고 대기 행이 쌓이고, 브로커가 돌아오면 릴레이가 발행을 재개한다. 토픽은 `booking-events`이고 레코드 키는 공연 ID다. 값은 `eventId`, `bookingId`, `performanceId`, `userId`, `confirmedAt`을 담은 JSON이다.

릴레이는 대기 행을 잠그고 브로커에서 발행을 확인한 뒤 `published_at`을 저장한다. 발행 직후 릴레이가 중단되면 같은 이벤트가 다시 전송될 수 있다. `notifier` 그룹은 `notifications`에 이벤트 ID당 한 행만 저장하고, DB 트랜잭션이 끝나면 Kafka 오프셋을 커밋한다. 저장에 실패하거나 메시지 형식이 잘못되면 오프셋을 유지한 채 재시도한다. 형식 오류로 처리가 멈추면 `docker compose --profile events logs events-notifier`에서 실패 원인을 확인할 수 있다. 알림함 기록은 이번 장의 결과이며 조회 화면과 API는 다음 범위다.

## 실행과 검증

이미 실행 중인 클러스터에 프로필을 켤 때는 기존 입장권 서명 비밀값이 설정된 셸에서 실행한다. 아래 명령은 값이 비어 있을 때만 새로 생성한다.

```sh
: "${TICKET_QUEUE_SIGNING_SECRET:=$(openssl rand -hex 32)}"
export TICKET_QUEUE_SIGNING_SECRET
docker compose --profile events up -d --build --wait
TICKET_TEST_EVENTS=1 ./backend/gradlew -p backend test --tests 'org.study.events.*'
```

`TICKET_TEST_COMPOSE=1 TICKET_TEST_EVENTS=1 ./backend/gradlew -p backend story_report`는 Nginx와 Kafka 연동 검증을 같은 Kotest 실행에 포함한다. Kafka 연동 테스트는 확정 알림 한 건, Kafka 중지 중 확정과 복구 후 발행, 소비자 재시작 후 오프셋 재개, 같은 이벤트의 재전송을 검증한다. `TICKET_TEST_POSTGRES=1`을 켜면 outbox 삽입 실패 시 예매와 좌석 판매가 함께 롤백되는지도 확인한다. [전체 테스트 안내](../README.md#계약-검증)

구현 전에는 Kafka 프로필, outbox 마이그레이션, 알림함 마이그레이션 검사 3건이 실패했다. 같은 실행에서 실연동 4건은 Docker 소켓이 없어 중단됐다. [RED 실행 로그](../verification/chapter-10-red.txt)와 [SHA-256](../verification/chapter-10-red.sha256)을 남겼다.
