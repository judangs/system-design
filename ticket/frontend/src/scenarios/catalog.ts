export const scenarioPage = "/scenarios";
export const scenarioApiRoot = "/__ticket_scenarios";

export const scenarios = {
  "concurrent-payment": {
    title: "동시 결제와 좌석 정합성",
    steps: "경합 유형을 고르고 동시 결제 요청을 누르세요.",
    expected: "사용자별 응답, 좌석 상태, 결제 기록을 함께 비교할 수 있습니다.",
  },
  "admission-expiry": {
    title: "입장권 만료 후 기존 홀드 결제",
    steps: "입장 직후 좌석을 홀드하고 열람 종료 안내가 나오면 결제하세요.",
    expected: "새 좌석 선택은 막히고, 홀드가 남아 있다면 기존 좌석은 결제할 수 있습니다.",
  },
  "hold-resume": {
    title: "새로고침 후 홀드 복원",
    steps: "좌석을 홀드한 뒤 같은 탭을 새로고침하고 공연 목록에서 ‘예매 이어가기’를 누르세요.",
    expected: "홀드한 좌석과 만료 시각이 복원됩니다. 남은 시간은 처음부터 다시 시작하지 않습니다.",
  },
  "same-user-queue": {
    title: "같은 사용자의 대기 번호 재사용",
    steps: "공연의 대기열에 입장하세요. 같은 사용자로 입장 요청을 한 번 더 보냅니다.",
    expected: "두 입장 요청에서 같은 대기 번호가 확인됩니다.",
  },
  "sold-seat": {
    title: "다른 사용자가 예매한 좌석의 선택 제한",
    steps: "좌석을 결제하세요. 확정 뒤 다른 사용자의 좌석 조회 결과가 표시됩니다.",
    expected: "예매한 좌석에는 ‘판매’가 표시되고 선택할 수 없습니다.",
  },
  "list-retry": {
    title: "공연 목록 오류 후 복구",
    steps: "공연 목록을 불러오지 못했다는 안내에서 ‘다시 불러오기’를 누르세요.",
    expected: "첫 조회는 503을 반환합니다. 다시 요청하면 오류가 사라지고 공연 목록이 표시됩니다.",
  },
  "queue-rate-limit": {
    title: "대기열 429 이후 자동 재조회",
    steps: "공연의 대기열에 입장하세요. 속도 제한이 걸린 뒤 순번을 자동으로 다시 조회합니다.",
    expected: "Retry-After 3초를 시나리오에서 진행한 뒤 순번 재조회에 성공하면 좌석맵이 열립니다.",
  },
  "late-payment": {
    title: "홀드 만료 뒤 도착한 결제 결과",
    steps: "좌석을 홀드하고 모의 결제를 누르세요. 성공 콜백은 홀드가 만료된 시각으로 처리됩니다.",
    expected: "환불 필요 안내가 나오고, 다른 사용자에게는 같은 좌석이 선택 가능으로 표시됩니다.",
  },
} as const;

export type ScenarioId = keyof typeof scenarios;

export function isScenarioTimestamp(time: unknown): time is number {
  return typeof time === "number" && Number.isInteger(time) && time >= Date.UTC(2000, 0, 1) && time < Date.UTC(2100, 0, 1);
}

export function isScenarioId(value: string | null): value is ScenarioId {
  return value !== null && Object.hasOwn(scenarios, value);
}

export function isScenarioRun(value: string | null): value is string {
  return value !== null && /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/.test(value);
}

export function readScenarioRun(search: string) {
  const params = new URLSearchParams(search);
  const scenario = params.get("case");
  const run = params.get("run");
  return isScenarioId(scenario) && isScenarioRun(run) ? { scenario, run } : null;
}

export function scenarioBase({ run, scenario }: { run: string; scenario: ScenarioId }) {
  return `${scenarioApiRoot}/${run}/${scenario}`;
}
