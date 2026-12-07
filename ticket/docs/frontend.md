# 12장. 예매 화면

Vite에서 React 화면을 실행하고 `/api`와 `/concerts` 요청을 Compose의 Nginx로 전달한다. 브라우저에서 `?user=u1`을 바꾸면 대기열과 예매를 다른 사용자로 진행할 수 있다. 화면은 공연 정보와 좌석 상태를 서버에서 읽는다. 좌우 구역은 서버가 제공하는 좌석 번호로 구성한 배치도다.

좌석맵은 2.5초마다 상태를 확인하고, 홀드 요청이 `409`를 받으면 즉시 새로 읽는다. 홀드 남은 시간은 서버가 보낸 `expiresAt`으로 계산한다. 같은 탭에서 결제 응답을 받지 못한 뒤 새로고침했다면 공연 목록의 **예매 이어가기**에서 원래 홀드와 `Idempotency-Key`로 다시 요청할 수 있다.

## 실행

Mac에서는 `ticket/start-local.command`를 Finder에서 열어 Docker Compose의 `events` 프로필과 Vite를 한 번에 시작할 수 있다. 터미널에 `Local:` 주소가 나오면 예매 화면을 연다.

실행 파일에서 PostgreSQL을 처음 띄우면 Mac의 `127.0.0.1:15432`를 사용한다. 셸 또는 Compose `.env`에 `TICKET_DB_PORT`가 설정돼 있거나 같은 Compose 프로젝트의 PostgreSQL이 이미 실행 중이면 해당 포트를 사용한다. Compose 내부 DB 주소는 `postgres:5432`다.

터미널이 시작할 때 Oh My Zsh의 업데이트 질문이 보이면 `n`을 눌러 셸 프롬프트가 나올 때까지 기다린다. 업데이트 질문이 Finder가 입력한 실행 경로의 첫 글자를 읽으면 경로에서 `/`가 빠진다. 이 경우 열린 터미널에서 아래 명령으로 실행한다.

```sh
bash /Users/judangs/project/system-design/ticket/start-local.command
```

`ticket/` 디렉터리에서 실행한다. 이미 서명 키가 있는 경우 기존 키를 유지한다.

```sh
: "${TICKET_QUEUE_SIGNING_SECRET:=$(openssl rand -hex 32)}"
export TICKET_QUEUE_SIGNING_SECRET
docker compose up -d --build --wait redis postgres app1 app2 app3 nginx
npm --prefix frontend ci
npm --prefix frontend run dev
```

`http://127.0.0.1:5173/?user=u1`을 연다. Vite의 기본 프록시 대상은 `http://127.0.0.1:8080`이다. Compose에 `TICKET_MOCK_PAYMENT_CALLBACK_TOKEN`을 설정했다면 같은 값을 Vite 프로세스에도 전달한다. 프록시는 로컬 모의 결제용으로 콜백 요청에 토큰을 추가하며 루프백 주소에서 서비스한다.

### 실제 로컬 예매 초기화

`start-local.command`로 실행하면 실제 예매 화면 상단에 **테스트 초기화** 버튼이 표시된다. 입장 시간이 끝났거나 구매를 마친 뒤 버튼을 누르면 같은 사용자로 새 대기열에 입장해 빈 좌석 100석에서 다시 시험할 수 있다. 이 기능은 버튼을 눌렀을 때만 새 시험 회차를 만든다.

시험 회차는 세 앱이 공유하며 이전 회차의 결제·예매 기록은 보관된다. 일반 공연의 좌석은 그대로 유지된다. `ticket/` 디렉터리의 로컬 Compose는 초기화를 기본 활성화한다. 일반 공연 카탈로그가 필요한 로컬 검증은 `TICKET_LOCAL_DEMO_ENABLED=false`로 실행할 수 있다.

Spring의 `GET /api/local-demo`는 로컬 시험 모드가 켜져 있는지 알려 준다. **테스트 초기화** 버튼은 `X-User-Id`와 함께 `POST /api/local-demo/reset`을 호출한다. 서버가 새 회차와 좌석을 같은 PostgreSQL 트랜잭션에서 만든다. 초기화 API가 있는 서버에서는 버튼을 누를 때마다 서버를 재시작할 필요가 없다.

초기화 API가 포함되기 전 버전이 이미 실행 중이면 서버를 한 번 갱신해야 한다. Vite가 실행 중이면 `bash ./start-local.command --backend-only`로 백엔드만 갱신한 뒤 실제 예매 화면을 새로고침한다. **시나리오 검증** 화면의 가상 데이터는 실제 로컬 예매 초기화와 별개다.

## API 타입

```sh
npm --prefix frontend run gen:api
npm --prefix frontend run check:api
npm --prefix frontend run build
```

`gen:api`는 [OpenAPI 계약](openapi.yaml)을 읽어 `frontend/src/api/schema.d.ts`를 다시 만든다. 계약을 수정할 때 생성 파일도 같이 갱신한다. `check:api`는 생성 파일이 없거나 현재 계약의 출력이 다르면 실패한다.

## 브라우저 검증

### 개발 모드에서 시나리오 재현

`ticket/` 디렉터리에서 Vite를 실행한 뒤 `http://127.0.0.1:5173/scenarios`를 연다. 예매 화면 상단의 **시나리오 검증**으로도 들어갈 수 있다. Docker와 Spring 서버 없이 실행할 수 있다.

```sh
npm --prefix frontend ci
npm --prefix frontend run dev
```

**검증할 시나리오**를 고르고 **새 검증 시작**을 누르면 재현 방법과 기대 결과를 확인할 수 있다. 실제 예매 화면과 같은 UI를 사용하며 시나리오별 가상 응답은 Vite 개발 서버가 제공한다.

| 시나리오 | 화면에서 확인할 결과 |
| --- | --- |
| 입장권 만료 후 기존 홀드 결제 | 좌석을 홀드하면 입장권 만료 시점이 바로 재현된다. 새 좌석 선택은 막히고 이미 홀드한 좌석은 결제할 수 있다. |
| 새로고침 후 홀드 복원 | 같은 탭에서 **예매 이어가기**를 누르면 홀드 좌석과 만료 시각이 복원된다. |
| 같은 사용자의 대기 번호 재사용 | 대기열에 입장하면 같은 사용자로 요청을 한 번 더 보내 두 대기 번호를 함께 표시한다. |
| 다른 사용자의 판매 좌석 | 예매가 확정되면 다른 사용자로 좌석을 조회해 판매 완료 상태를 표시한다. |
| 공연 목록 오류 후 복구 | 첫 목록 조회가 실패하고 **다시 불러오기**를 누르면 공연이 표시된다. |
| 대기열 429 이후 자동 재조회 | 3초의 재조회 시점을 내부에서 진행하고 순번을 다시 확인한다. `429 → 200`과 `Retry-After` 값이 표시된다. |
| 홀드 만료 뒤 도착한 결제 결과 | 결제 콜백을 홀드 만료 시각에 처리해 환불 필요를 안내한다. 다른 사용자의 조회에는 같은 좌석이 선택 가능으로 표시된다. |
| 동시 결제와 좌석 정합성 | 경합 유형을 선택해 여러 사용자의 결제와 콜백을 요청하고 결과를 비교한다. |

시각이 필요한 시나리오는 사용자 동작에 맞춰 내부 시계를 진행한다. 새로고침하면 같은 검증의 가상 데이터가 유지되고 **새 검증 시작**을 누르면 별도 세션이 생성된다.

#### 동시 결제와 데이터 정합성

**동시 결제와 좌석 정합성**을 고르고 새 검증을 시작한다. 유형을 선택한 뒤 **동시 결제 요청**을 누른다. 참여 사용자, 홀드, 결제와 콜백이 유형에 맞춰 준비되고 실행된다. 사용자별 HTTP 상태와 예매 번호를 볼 수 있고, 화면은 가상 서버의 결제 기록과 판매 좌석을 대조한다.

| 경합 유형 | 검증 기준 |
| --- | --- |
| 다른 좌석을 동시에 결제 | 사용자 5명이 각자 다른 좌석을 같은 멱등 키 문자열로 결제한다. 키 범위는 사용자별이므로 모두 각각 한 건씩 확정되어야 한다. |
| 같은 좌석에 경합 | 사용자 5명 중 홀드 `201`은 한 건이고 나머지는 `409`다. 홀드에 성공한 사용자만 결제할 수 있고 확정 예매와 판매 좌석은 각 한 건이다. |
| 같은 결제와 콜백 재전송 | 같은 요청을 단계별 20건 보내도 모든 응답의 예매 번호가 같고 확정 예매는 한 건이다. |
| 만료 홀드와 새 홀드의 콜백 경합 | 첫 사용자의 결제를 대기 상태로 둔 뒤 만료 정각에 다음 사용자의 홀드를 만든다. 두 콜백을 함께 보내면 이전 결제는 환불 필요, 새 결제만 확정이다. |

이 화면은 Vite 개발 모드의 가상 상태로 브라우저 동작과 기대 결과를 재현한다. 실제 PostgreSQL의 잠금·유일성 제약과 다중 서버 경합은 Spring 테스트 및 실연동 스크립트에서 확인할 수 있다. [실제 서버 동시성 검증](concurrency.md)

서버 테스트에서는 같은 사용자가 같은 멱등 키를 서로 다른 좌석에 동시에 쓰면 `202`와 `409`가 한 건씩인지, outbox 저장 실패 시에도 예매와 좌석 판매가 함께 롤백되는지 추가로 확인할 수 있다. [PostgreSQL 예매 시나리오](../backend/src/test/kotlin/org/study/TicketApplicationTests.kt)

검증 화면을 Playwright로 테스트하려면 아래 명령을 사용한다. 테스트가 별도의 Vite 서버를 시작한다.

```sh
npm --prefix tests/e2e ci
npm --prefix tests/e2e exec -- playwright install chromium
npm --prefix tests/e2e run test:scenarios
```

### 실제 예매 화면 확인

예매 화면이 열리면 판매 가능한 좌석으로 다음 시나리오를 확인할 수 있다.

| 시나리오 | 브라우저에서 할 일 | 기대 결과 |
| --- | --- | --- |
| 예매 확정 | `?user=u1`로 공연의 **대기열 입장**을 누르고 좌석을 선택한 뒤 **모의 결제**를 누른다. | 홀드 남은 시간이 표시되고 결제 뒤 **예매 확정** 화면에 좌석과 예매 번호가 나온다. |
| 다른 사용자의 홀드 | `?user=u1`과 `?user=u2`를 각각 열어 같은 공연의 좌석맵에 입장한다. 한쪽이 좌석을 고른 뒤 다른 화면을 본다. | 다른 화면에서도 선택한 좌석이 홀드 상태로 바뀐다. 두 사용자의 요청이 서버에서 겹쳐 `409`가 오면 그 사용자에게 **방금 다른 분이 선택했어요**가 표시된다. |
| 홀드 만료 | 좌석을 선택하고 결제하지 않은 채 홀드 시간이 끝날 때까지 기다린다. 입장권도 만료됐다면 새 테스트 사용자로 같은 공연에 입장한다. | 이전 홀드로 결제할 수 없고 판매되지 않은 좌석은 다시 선택할 수 있다. |

### Playwright 실행

```sh
npm --prefix tests/e2e ci
npm --prefix tests/e2e exec -- playwright install chromium
npm --prefix frontend run build
npm --prefix tests/e2e test
```

Playwright 보고서는 한글로 된 시나리오 이름과 `Given`·`When`·`Then` 단계를 표시한다. 기본 실행은 빌드된 화면에 계약 응답을 제공한다. 실제 Compose와 Vite를 위 절차대로 시작한 뒤에는 같은 시나리오를 Nginx 경유로 실행할 수 있다. 실연동 테스트는 PostgreSQL에 테스트 공연과 좌석을 만들고 실행 후 지운다.

```sh
TICKET_E2E_BASE_URL=http://127.0.0.1:5173 npm --prefix tests/e2e test
```

결제 실패는 Playwright가 첫 콜백을 `FAILURE`로 보내 재현한다. 실패 안내와 기존 홀드 유지를 확인한 뒤 다시 결제해, 같은 홀드와 새 멱등 키로 예매가 확정되는지 검증한다. 응답 유실 후 재전송에서는 이전 멱등 키를 그대로 사용한다. 두 시나리오는 각각 `--grep '결제 실패'`, `--grep '결제 응답이 유실'`로 실행할 수 있다.

구현 전 Playwright에서 빌드 진입점이 없어 실패한 결과를 남겼다. 브라우저 시나리오 실행은 Chromium 시작 단계에서 중단됐다. [RED 로그](../verification/chapter-12-red.txt) · [브라우저 실행 로그](../verification/chapter-12-browser-blocked.txt) · [SHA-256](../verification/chapter-12-red.sha256)
