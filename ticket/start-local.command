#!/bin/bash
set -euo pipefail

cd -- "$(dirname -- "$0")"

if [[ $# -gt 1 || ( $# -eq 1 && "$1" != "--backend-only" ) ]]; then
  printf '%s\n' '사용법: bash ./start-local.command [--backend-only]' >&2
  exit 2
fi

if ! docker_status=$(docker info --format '{{.ServerVersion}}' 2>&1); then
  if [[ "$docker_status" == *"permission denied"* ]]; then
    printf '%s\n' "$docker_status" >&2
    exit 1
  fi
  open -a Docker
  for ((attempt = 0; attempt < 30; attempt++)); do
    if docker info --format '{{.ServerVersion}}' >/dev/null 2>&1; then
      break
    fi
    sleep 2
  done
  if ! docker info --format '{{.ServerVersion}}' >/dev/null 2>&1; then
    printf '%s\n' 'Docker Desktop이 준비되지 않았습니다. Docker Desktop에서 시작 상태를 확인해 주세요.' >&2
    exit 1
  fi
fi

if ! command -v npm >/dev/null 2>&1; then
  printf '%s\n' '이 터미널에서 npm을 찾을 수 없습니다. Node.js가 설정된 터미널에서 이 파일을 실행해 주세요.' >&2
  exit 1
fi

# Keep local overrides from the shell or Compose's .env.
compose_environment=$(docker compose config --environment)
db_port=${TICKET_DB_PORT:-$(printf '%s\n' "$compose_environment" | sed -n 's/^TICKET_DB_PORT=//p')}
if [[ -z "$db_port" ]]; then
  current_db_address=$(docker compose port postgres 5432 2>/dev/null || true)
  db_port=${current_db_address##*:}
fi
export TICKET_DB_PORT="${db_port:-15432}"

queue_secret=${TICKET_QUEUE_SIGNING_SECRET:-$(printf '%s\n' "$compose_environment" | sed -n 's/^TICKET_QUEUE_SIGNING_SECRET=//p')}
if [[ -z "$queue_secret" ]]; then
  queue_secret=$(docker compose exec -T app1 printenv TICKET_QUEUE_SIGNING_SECRET 2>/dev/null || true)
fi
export TICKET_QUEUE_SIGNING_SECRET="${queue_secret:-$(openssl rand -hex 32)}"
callback_token=${TICKET_MOCK_PAYMENT_CALLBACK_TOKEN:-$(printf '%s\n' "$compose_environment" | sed -n 's/^TICKET_MOCK_PAYMENT_CALLBACK_TOKEN=//p')}
if [[ -n "$callback_token" ]]; then
  export TICKET_MOCK_PAYMENT_CALLBACK_TOKEN="$callback_token"
fi
export TICKET_LOCAL_DEMO_ENABLED="${TICKET_LOCAL_DEMO_ENABLED:-true}"

docker compose --profile events up -d --build --wait

if [[ "$TICKET_LOCAL_DEMO_ENABLED" == "true" ]]; then
  demo_marker='"localDemo"[[:space:]]*:[[:space:]]*true'
  enabled_marker='"enabled"[[:space:]]*:[[:space:]]*true'
  if ! demo_status=$(curl --fail --silent --show-error --max-time 10 http://127.0.0.1:8080/api/local-demo) ||
    ! [[ $demo_status =~ $enabled_marker ]] ||
    ! performances=$(curl --fail --silent --show-error --max-time 10 http://127.0.0.1:8080/api/performances) ||
    ! [[ $performances =~ $demo_marker ]]; then
    printf '%s\n' '예매 API에서 로컬 시험 회차를 확인하지 못했습니다. docker compose logs app1 app2 app3로 확인해 주세요.' >&2
    exit 1
  fi
  printf '%s\n' '로컬 시험 회차를 확인했습니다. 예매 화면에서 테스트 초기화 버튼을 사용할 수 있습니다.'
fi

if [[ ${1:-} == "--backend-only" ]]; then
  printf '%s\n' '실행 중인 Vite의 예매 화면을 새로고침해 주세요. http://127.0.0.1:5173/?user=u1'
  exit 0
fi

if [[ ! -x frontend/node_modules/.bin/vite ]]; then
  npm --prefix frontend ci
fi

printf '\n%s\n' 'Vite가 시작되면 http://127.0.0.1:5173/?user=u1 에서 예매를 테스트할 수 있습니다.'
exec npm --prefix frontend run dev -- --strictPort --open '/?user=u1'
