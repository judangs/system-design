# 5장. 좌석 예매 동시성

## 검증 기준

| 경합 시나리오 | 요청 수 | 합격 기준 |
| --- | ---: | --- |
| 사용자별로 같은 좌석 홀드 | 500 | `201` 1건, `409` 499건, `5xx`와 전송 오류 0건 |
| 같은 사용자·홀드·키로 결제 요청 후 성공 콜백 재전송 | 단계별 20 | 결제 요청 `202` 20건과 동일한 `PENDING` ID, 콜백 `200` 20건과 동일한 확정 ID, PostgreSQL의 해당 좌석 예매 행 1개 |

테스트는 HTTP 요청을 실제 Spring Boot 인스턴스 두 개에 나눠 보내고, 두 인스턴스는 같은 PostgreSQL을 사용한다. 요청 전송은 함께 시작하고 애플리케이션 응답을 재시도하지 않는다. 각 실행은 별도 공연과 좌석을 만들어 사용한다. 이 프로젝트의 서버 런타임은 Spring Boot 내장 Tomcat이다.

## RED와 비교 결과

잠금 제거판은 임시 소스에만 `@Lock(PESSIMISTIC_WRITE)`가 빠진 상태로 빌드된다. 잠금 제거로 `201`이 여러 건 나오는지, 또는 중복 확정에서 일부 요청이 실패하는지 확인한다. 실행 환경이 로컬 TCP 바인딩을 거부했고 Docker 소켓도 없어서 **동시성 단언 실패(RED)는 미확인**이다. Gradle Wrapper도 캐시 잠금 파일에 접근할 수 없어 JAR 빌드를 마치지 못했다.

일반 잠금 제거판의 홀드가 우연히 직렬 실행되면, `unlocked --coordinate-unlocked` 진단판을 사용한다. 한 JVM에서 같은 테스트 좌석의 잠금 없는 읽기 두 개를 갱신 전에 맞춘다. 진단 결과는 일반 잠금 제거판과 구분해 기록하며, 진단판은 홀드 성능 비교에서 제외한다.

| 홀드 방식 | 요청 수(목표) | p50 (ms) | p95 (ms) | 성공 (201) | 충돌 (409) | 5xx / 전송 오류 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `PESSIMISTIC_WRITE` (`FOR UPDATE` 계열) | 500 | 미측정 | 미측정 | 미측정 | 미측정 | 미측정 |
| 조건부 `UPDATE` | 500 | 미측정 | 미측정 | 미측정 | 미측정 | 미측정 |

두 방식에 같은 테스트, 서버 수와 설정, 요청 수를 사용한다. p50·p95는 두 서버 중 하나에 요청을 보내고 전체 응답을 받는 데 걸린 시간의 백분위수다. 각 회차는 500건으로 고정하고, 실행 순서를 번갈아 반복해 전송 오류 없이 경합 테스트를 통과한 회차끼리 비교한다. 측정 전에는 기존 `PESSIMISTIC_WRITE`를 유지한다. 현재 Hibernate PostgreSQL 방언에서 이 잠금은 `SELECT … FOR NO KEY UPDATE`로 실행된다. 확정 경로의 잠금은 두 비교 방식에서 같다.

조건부 `UPDATE`는 `AVAILABLE` 또는 만료된 `HELD`만 갱신한다. 갱신이 0건이면 좌석을 조회해 유효한 자기 홀드는 원래 만료 시각과 함께 반환하고, 없는 좌석과 점유 충돌은 각각 `404`와 `409`로 구분한다. PostgreSQL의 Read Committed에서는 먼저 진행 중인 갱신이 끝나면 최신 행에 대해 `UPDATE` 조건을 다시 평가한다. [PostgreSQL 트랜잭션 격리 문서](https://www.postgresql.org/docs/current/transaction-iso.html)

조건부 후보는 `UPDATE` 전에 시간을 읽는다. DB 잠금 대기가 길면 응답 시 남은 홀드 시간이 짧아지거나 대기 중 만료된 홀드를 이번 요청에서 잡지 못할 수 있다. 기존 방식은 잠금을 획득한 뒤 시간과 상태를 판정한다. 후보 채택 전에는 만료 경계의 동작도 비교한다.

PostgreSQL의 `bookings`에는 `(performance_id, seat_id)` 유일성 제약이 있다. [V3 마이그레이션](../backend/src/main/resources/db/migration/V3__name_booking_seat_unique_constraint.sql)은 V1에서 이미 생성한 제약을 `uq_bookings_performance_seat`로 이름 붙인다. 기존 데이터와 제약을 유지한다.

## 실행 방법

Java 17과 Docker가 실행되는 환경의 `ticket/` 디렉터리에서 아래 명령을 사용한다. 테스트 프로세스가 동시에 500개 연결을 열 수 있도록 파일 디스크립터 여유를 확보한다.

```sh
docker compose up -d --wait postgres
variants="$(mktemp -d)"

# 먼저 잠금 제거판의 단언 실패를 확인한다. 인프라 오류는 RED로 세지 않는다.
python3 scripts/concurrency/build_variants.py unlocked --output-dir "$variants"
python3 scripts/concurrency/run_workers.py "$variants/unlocked.jar"

# 필요한 경우 홀드에서 오래된 상태를 읽는 두 트랜잭션을 의도적으로 겹친다.
python3 scripts/concurrency/build_variants.py unlocked --coordinate-unlocked --output-dir "$variants"
python3 scripts/concurrency/run_workers.py "$variants/unlocked-coordinated.jar" --holds-only

# 잠금이 있는 판과 조건부 UPDATE 판을 각각 검사한다.
python3 scripts/concurrency/build_variants.py locked --output-dir "$variants"
python3 scripts/concurrency/run_workers.py "$variants/locked.jar"
python3 scripts/concurrency/build_variants.py conditional --output-dir "$variants"
python3 scripts/concurrency/run_workers.py "$variants/conditional.jar"

# 같은 500건 홀드 부하로 비교한다.
python3 scripts/concurrency/run_workers.py "$variants/locked.jar" --holds-only
python3 scripts/concurrency/run_workers.py "$variants/conditional.jar" --holds-only
```

실행기는 포트 18080과 18081을 사용하고 종료 시 자신이 띄운 두 프로세스를 정리한다. 필요하면 `--ports`로 바꿀 수 있다. 테스트는 Compose PostgreSQL을 기본으로 사용하며, 별도로 실행한 서버 인스턴스를 검사하려면 `TICKET_CONCURRENCY_URLS`에 두 주소를 지정해 `python3 scripts/concurrency/booking_concurrency.py`를 실행한다.

Spring의 PostgreSQL 동시성 검증은 `TICKET_TEST_POSTGRES=1 ./backend/gradlew -p backend test --tests org.study.TicketApplicationTests`로 실행한다. 위 스크립트는 두 JVM의 부하 및 잠금 구현을 비교할 때 사용한다. 이미 실행 중인 앱을 직접 비교하는 경우 동일한 `TICKET_QUEUE_SIGNING_SECRET`을 스크립트 환경에도 설정한다.
