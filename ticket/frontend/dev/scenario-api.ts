import type { components } from "../src/api/schema";
import { isScenarioTimestamp, type ScenarioId } from "../src/scenarios/catalog";

type Schema = components["schemas"];
type Admission = { token: string; expiresAt: number };
type Hold = { user: string; expiresAt: number; response: Schema["Hold"] };
type Payment = { hold: Hold; result: Schema["Booking"] };

const iso = (time: number) => new Date(time).toISOString();

function problem(status: number, detail: string, headers?: HeadersInit) {
  const responseHeaders = new Headers(headers);
  responseHeaders.set("Content-Type", "application/problem+json");
  const code = status === 429 ? { code: "RATE_LIMITED" } : {};
  return Response.json({ status, detail, ...code }, { status, headers: responseHeaders });
}

export function createScenario(scenario: ScenarioId, run: string, initialTime = Date.now()) {
  const performance: Schema["Performance"] = {
    id: `scenario-${run}`,
    title: "검증용 공연",
    startsAt: "2027-06-05T10:00:00Z",
  };
  const seats = Array.from({ length: 10 }, (_, number) => `A${number + 1}`);
  const tickets = new Map<string, number>();
  const admissions = new Map<string, Admission>();
  const holds = new Map<string, Hold>();
  const sold = new Set<string>();
  const payments = new Map<string, Payment>();
  const requests = new Map<string, { holdId: string; response: Schema["Booking"]; status: number }>();
  let listFailed = false;
  let retryAt: number | null = null;
  let time = initialTime;
  const now = () => time;

  const validHold = (hold: Hold | undefined): hold is Hold => Boolean(hold && hold.expiresAt > now());
  const root = `/concerts/${performance.id}`;
  const seatStatus = (id: string): Schema["SeatStatus"] =>
    sold.has(id) ? "SOLD" : validHold(holds.get(id)) ? "HELD" : "AVAILABLE";

  const handle = async (request: Request) => {
    const { pathname } = new URL(request.url);
    const user = request.headers.get("X-User-Id") ?? "";
    const method = request.method;

    if (pathname === "/__clock") {
      if (method === "GET") return Response.json({ now: time });
      if (method === "POST") {
        const body = await request.json().catch(() => null);
        if (!isScenarioTimestamp(body?.now) || body.now < time) {
          return problem(400, "현재 검증 시각 이후를 선택하거나 새 검증을 시작하세요.");
        }
        time = body.now;
        return Response.json({ now: time });
      }
    }

    if (pathname === "/__state" && method === "GET") {
      return Response.json({
        seats: seats.map((id) => ({ id, status: seatStatus(id) })),
        payments: [...payments.values()].map(({ hold, result }) => ({ ...result, user: hold.user })),
      });
    }

    if (pathname === "/api/performances" && method === "GET") {
      if (scenario === "list-retry" && !listFailed) {
        listFailed = true;
        return problem(503, "공연 목록을 불러올 수 없습니다.");
      }
      return Response.json([performance]);
    }

    if (pathname === `${root}/queue` && method === "POST" && user) {
      if (!tickets.has(user)) tickets.set(user, tickets.size + 1);
      return Response.json({ ticketNumber: tickets.get(user) });
    }

    if (pathname === `${root}/queue/me` && method === "GET") {
      const ticketNumber = tickets.get(user);
      if (!ticketNumber) return problem(404, "대기 번호를 찾을 수 없습니다.");
      if (scenario === "queue-rate-limit") {
        retryAt ??= now() + 3000;
        if (now() < retryAt) {
          const retryAfter = Math.ceil((retryAt - now()) / 1000);
          return problem(429, "순번 조회가 일시적으로 제한되었습니다.", { "Retry-After": String(retryAfter) });
        }
      }
      const waiting = scenario === "same-user-queue";
      if (!waiting && !admissions.has(user)) {
        admissions.set(user, { token: crypto.randomUUID(), expiresAt: now() + 120_000 });
      }
      const admission = admissions.get(user);
      const position: Schema["QueuePosition"] = {
        ticketNumber,
        servingNumber: waiting ? 0 : tickets.size,
        peopleAhead: waiting ? ticketNumber - 1 : 0,
        retryAfterSeconds: 3,
        admissionToken: admission && now() < admission.expiresAt ? admission.token : null,
        admissionExpiresAt: admission ? iso(admission.expiresAt) : null,
      };
      return Response.json(position, { headers: { "Retry-After": "3" } });
    }

    const seatAction = /^\/api\/performances\/([^/]+)\/seats\/(A(?:[1-9]|10))\/holds(?:\/([^/]+)\/confirm)?$/.exec(pathname);
    const mapRequest = pathname === `${root}/seats` && method === "GET";
    const holdRequest = seatAction?.[1] === performance.id && !seatAction[3] && method === "POST";
    const admission = admissions.get(user);
    if (mapRequest || holdRequest) {
      if (!admission || admission.expiresAt <= now() || request.headers.get("X-Admission-Token") !== admission.token) {
        return problem(403, "유효한 입장권이 필요합니다.");
      }
    }

    if (mapRequest) {
      const map: Schema["SeatMap"] = {
        performanceId: performance.id,
        seats: seats.map((id, index) => ({
          id, row: "A", number: index + 1,
          status: seatStatus(id),
        })),
      };
      return Response.json(map);
    }

    if (holdRequest) {
      const seatId = seatAction[2];
      const current = holds.get(seatId);
      if (sold.has(seatId)) return problem(409, "이미 판매된 좌석입니다.");
      if (validHold(current)) {
        return current.user === user ? Response.json(current.response) : problem(409, "이미 홀드된 좌석입니다.");
      }
      const expiresAt = now() + 300_000;
      const response: Schema["Hold"] = { id: crypto.randomUUID(), performanceId: performance.id, seatId, expiresAt: iso(expiresAt) };
      holds.set(seatId, { user, expiresAt, response });
      if (scenario === "admission-expiry" && admission) time = admission.expiresAt;
      return Response.json(response, { status: 201 });
    }

    if (seatAction?.[1] === performance.id && seatAction[3] && method === "POST") {
      const [, , seatId, holdId] = seatAction;
      const key = request.headers.get("Idempotency-Key");
      if (!key || !user) return problem(400, "사용자와 멱등 키가 필요합니다.");
      const scope = JSON.stringify([user, key]);
      const replay = requests.get(scope);
      if (replay) {
        return replay.holdId === holdId ? Response.json(replay.response, { status: replay.status }) : problem(409, "이미 사용한 멱등 키입니다.");
      }
      const hold = holds.get(seatId);
      if (!hold || hold.response.id !== holdId) return problem(409, "홀드가 유효하지 않습니다.");
      if (hold.user !== user) return problem(403, "다른 사용자의 홀드입니다.");
      const existing = [...payments.values()].find(({ hold: previous, result }) =>
        previous === hold && (result.status === "PENDING" || result.status === "CONFIRMED"));
      if (!validHold(hold) && existing?.result.status !== "CONFIRMED") return problem(409, "홀드가 만료되었습니다.");
      const result: Schema["Booking"] = existing?.result ?? {
        id: crypto.randomUUID(), performanceId: performance.id, seatId, status: "PENDING", confirmedAt: null,
      };
      payments.set(result.id, existing ?? { hold, result });
      const status = result.status === "CONFIRMED" ? 200 : 202;
      requests.set(scope, { holdId, response: result, status });
      return Response.json(result, { status });
    }

    const callback = /^\/api\/mock-payments\/([^/]+)\/callback$/.exec(pathname);
    if (callback && method === "POST") {
      const payment = payments.get(callback[1]);
      if (!payment) return problem(404, "결제 시도를 찾을 수 없습니다.");
      const body = await request.json().catch(() => null);
      const outcome = body?.outcome;
      if (outcome !== "SUCCESS" && outcome !== "FAILURE") return problem(400, "결제 결과가 필요합니다.");
      if (scenario === "late-payment" && payment.result.status === "PENDING" && outcome === "SUCCESS") {
        time = Math.max(time, payment.hold.expiresAt);
      }
      if (payment.result.status !== "PENDING") {
        const recorded = payment.result.status === "FAILED" ? "FAILURE" : "SUCCESS";
        return recorded === outcome ? Response.json(payment.result) : problem(409, "다른 결제 결과가 이미 기록되었습니다.");
      }
      const seatId = payment.result.seatId;
      if (outcome === "FAILURE") {
        payment.result = { ...payment.result, status: "FAILED" };
      } else if (!validHold(payment.hold) || holds.get(seatId) !== payment.hold) {
        payment.result = { ...payment.result, status: "REFUND_REQUIRED" };
      } else {
        sold.add(seatId);
        payment.result = { ...payment.result, status: "CONFIRMED", confirmedAt: iso(now()) };
      }
      return Response.json(payment.result);
    }

    return problem(404, "검증용 요청을 찾을 수 없습니다.");
  };
  return Object.assign(handle, { now });
}
