# 9장. 가상 대기열

Spring Boot가 공연별 대기열을 관리한다. `POST /concerts/{id}/queue`에 `X-User-Id`를 보내면 Redis Lua가 기존 번호를 찾거나 `INCR`로 새 번호를 발급한다. 같은 공연에서 같은 사용자가 다시 진입해도 번호는 같다. Redis의 Lua 스크립트는 관련 읽기와 증가·저장을 한 번에 실행한다. [Redis Lua 실행 문서](https://redis.io/docs/latest/interact/programmability/eval-intro/)

`GET /concerts/{id}/queue/me`는 내 번호, 전광판 번호, 내 앞에 남은 인원, `Retry-After`와 `retryAfterSeconds`를 반환한다. 기본값은 1초마다 200명 입장, 5초마다 순번 확인이다. 앱은 서버 시계로 지난 회차를 계산해 Redis에 반영하며, 대기 인원이 없었던 회차의 자리까지 다음 사용자에게 넘기지 않는다.

전광판이 내 번호에 도달한 뒤 처음 조회하면 120초 동안 유효한 `admissionToken`을 받는다. 같은 공연의 입장권은 재조회해도 만료 시각이 연장되지 않으며, 만료된 뒤에는 같은 번호로 다시 발급하지 않는다. 좌석 조회와 홀드에는 같은 `X-User-Id`와 `X-Admission-Token`을 보낸다. 누락되거나, 만료되거나, 사용자·공연이 달라지거나, 위조된 입장권은 `403`이다. 이미 시작한 홀드의 결제 요청과 콜백에는 입장권이 필요 없다.

Redis 장애 중에는 새 번호나 입장권을 내줄 수 없어 대기열 API가 `503`을 반환한다. 이미 받은 유효한 입장권은 각 앱에서 서명을 확인하므로 좌석 조회와 홀드는 계속 PostgreSQL을 사용할 수 있다. Redis는 AOF와 볼륨으로 정상 재시작 시 번호를 유지한다. 갑작스러운 장애에서는 마지막 동기화 이후의 기록이 유실될 수 있다. [Redis 영속성 문서](https://redis.io/docs/latest/operate/oss_and_stack/management/persistence/)

## 실행과 테스트

세 앱에 동일한 비밀값을 설정한다. 이미 실행 중인 클러스터에서 같은 입장권을 유지하려면 이 값을 그대로 사용한다.

```sh
export TICKET_QUEUE_SIGNING_SECRET="$(openssl rand -hex 32)"
docker compose up -d --build --wait
curl -X POST -H 'X-User-Id: example-user' http://127.0.0.1:8080/concerts/p1/queue
curl -i -H 'X-User-Id: example-user' http://127.0.0.1:8080/concerts/p1/queue/me
```

기본 Spring Test에는 MockMvc 기반 대기열·입장권 검증이 포함된다. 1,000건 발급을 실제 Redis로 검증하려면 PostgreSQL과 테스트에서 접근 가능한 별도 Redis 주소를 준비한다. Compose Redis는 호스트로 포트를 공개하지 않는다.

```sh
./backend/gradlew -p backend test --tests org.study.queue.QueueHttpTests
TICKET_QUEUE_REDIS_IT=1 SPRING_DATA_REDIS_URL="$TEST_REDIS_URL" \
  ./backend/gradlew -p backend test --tests org.study.queue.QueueRedisIntegrationTests
```

구현 전 Spring MockMvc 테스트 5개가 모두 실패했다. [RED 로그](../verification/chapter-9-red.txt)와 [SHA-256](../verification/chapter-9-red.sha256)을 보존했다. Docker를 사용할 수 없는 환경에서 실제 Redis·PostgreSQL 통합 테스트는 실행하지 못했다.
