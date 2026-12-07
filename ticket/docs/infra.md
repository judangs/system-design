# 7장. Nginx와 예매 서버 세 대

Nginx가 호스트의 `127.0.0.1:8080`에서 API 요청을 받고, 같은 이미지로 실행되는 `app1`, `app2`, `app3`에 순서대로 분배한다. 세 앱은 하나의 PostgreSQL을 사용한다. 앱이 처리한 응답의 `X-App-Id`에 처리한 인스턴스 이름이 표시된다. PostgreSQL 포트는 로컬 개발용으로 루프백에만 열려 있다.

| 상황 | 동작 |
| --- | --- |
| 같은 사용자의 요청이 한도를 넘음 | `X-User-Id`별 초당 5건, `burst=10`까지 허용한다. 초과 요청에는 `429`, `Retry-After: 1`, `application/problem+json`의 `code: RATE_LIMITED`를 반환한다. 헤더 없이 보낸 공개 조회와 모의 결제사 콜백은 사용자별 한도에 포함되지 않는다. |
| 앱 하나에서 조회에 실패함 | `GET`·`HEAD`는 연결 오류나 설정된 upstream 오류에서 남은 앱으로 넘어간다. |
| 홀드·결제 요청 중 연결이 끊김 | Nginx는 `POST`를 다시 전송하지 않는다. 확정 요청의 결과를 받지 못했으면 호출자가 같은 `Idempotency-Key`로 동일 요청을 다시 보낸다. 어느 앱에 도달해도 PostgreSQL에 저장된 최초 수락 응답을 재현한다. |

Nginx의 [요청 제한](https://nginx.org/en/docs/http/ngx_http_limit_req_module.html)과 [upstream 재시도](https://nginx.org/en/docs/http/ngx_http_proxy_module.html#proxy_next_upstream)를 사용한다.

## 실행과 검증

`ticket/` 디렉터리에서 실행한다.

```sh
export TICKET_QUEUE_SIGNING_SECRET="$(openssl rand -hex 32)"
docker compose up -d --build --wait
docker compose exec nginx nginx -t
curl -i -H 'X-User-Id: example-user' http://127.0.0.1:8080/api/performances
```

서버 시작 전 `TICKET_QUEUE_SIGNING_SECRET`을 설정한다. 구성 테스트는 Docker 데몬 없이 Compose CLI로 실행할 수 있다. Spring 통합 테스트는 실제 클러스터에서 30회 균등 분배, Nginx 재시작 후 세 앱 라우팅 복구, 동일 사용자 30건 버스트 제한, `app2` 정지 후 10초 이내의 조회, 동일 결제 키 재시도를 확인한다. 테스트 동안 클러스터에 다른 트래픽을 보내지 않는다. [9장 실행 방법](queue.md)

```sh
./backend/gradlew -p backend test --tests org.study.infra.ComposeConfigurationTests
TICKET_TEST_COMPOSE=1 ./backend/gradlew -p backend test --tests org.study.infra.InfrastructureTests
TICKET_TEST_COMPOSE=1 ./backend/gradlew -p backend story_report
```

구현 전에는 구성 테스트 4개가 실패했다. [RED 로그](../verification/chapter-7-red.txt)와 [SHA-256](../verification/chapter-7-red.sha256)을 보존했다. 구현 후 구성 테스트 4개는 모두 통과했다. Docker 소켓을 사용할 수 없어 실제 HTTP와 장애 전환은 이 환경에서 검증하지 못했다. `app2` 정지 테스트는 조회가 살아남은 앱으로 향하는지를 확인한다. POST 재전송 금지는 설정에서 확인했으며, DNS에 남은 장애 인스턴스를 골랐을 때의 실제 전송 횟수는 별도 계측이 필요하다.
