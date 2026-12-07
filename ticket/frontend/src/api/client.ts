import createClient from "openapi-fetch";
import type { components, paths } from "./schema";
import { currentTime, setScenarioTime } from "../clock";
import { readScenarioRun, scenarioBase, scenarioPage } from "../scenarios/catalog";
import { scenarioResponses, type ScenarioResponse } from "../scenarios/scenario-client";

export type Performance = components["schemas"]["Performance"];
export type QueuePosition = components["schemas"]["QueuePosition"];
export type Seat = components["schemas"]["SeatView"];
export type Hold = components["schemas"]["Hold"];
export type Booking = components["schemas"]["Booking"];

const activeScenario = import.meta.env.DEV && window.location.pathname === scenarioPage
  ? readScenarioRun(window.location.search) : null;
const client = createClient<paths>(activeScenario
  ? { baseUrl: scenarioBase(activeScenario) } : undefined);
if (activeScenario) {
  const { scenario } = activeScenario;
  client.use({
    async onResponse({ response, schemaPath, request, params }) {
      const timestamp = response.headers.get("X-Scenario-Time");
      if (timestamp !== null) setScenarioTime(Number(timestamp));
      let evidence: ScenarioResponse | undefined;
      if (scenario === "same-user-queue" && schemaPath === "/concerts/{performanceId}/queue" && response.ok) {
        const body = await response.clone().json();
        evidence = { type: "queue-join", performance: String(params.path?.performanceId), user: request.headers.get("X-User-Id") ?? "", ticket: body.ticketNumber };
      } else if (scenario === "queue-rate-limit" && schemaPath === "/concerts/{performanceId}/queue/me") {
        evidence = { type: "queue-poll", status: response.status, retryAfter: response.headers.get("Retry-After") };
      } else if ((scenario === "sold-seat" || scenario === "late-payment") && schemaPath === "/api/mock-payments/{bookingId}/callback" && response.ok) {
        const body = await response.clone().json();
        if (body.status === "CONFIRMED" || body.status === "REFUND_REQUIRED") {
          evidence = { type: "payment", performance: body.performanceId, seat: body.seatId, status: body.status };
        }
      }
      if (evidence) scenarioResponses.dispatchEvent(new CustomEvent("response", { detail: evidence }));
    },
  });
}
const visitor = (user: string) => ({ "X-User-Id": user });
const admitted = (user: string, token: string) => ({ ...visitor(user), "X-Admission-Token": token });

export const api = {
  performances: (user: string, signal: AbortSignal) =>
    client.GET("/api/performances", { headers: visitor(user), signal, cache: "no-store" }),
  localDemoStatus: () => client.GET("/api/local-demo", { cache: "no-store" }),
  resetLocalDemo: (user: string) =>
    client.POST("/api/local-demo/reset", { headers: visitor(user) }),
  join: (performanceId: string, user: string, signal: AbortSignal) =>
    client.POST("/concerts/{performanceId}/queue", {
      params: { path: { performanceId } },
      headers: visitor(user),
      signal,
    }),
  queue: (performanceId: string, user: string, signal: AbortSignal) =>
    client.GET("/concerts/{performanceId}/queue/me", {
      params: { path: { performanceId } },
      headers: visitor(user),
      signal,
      cache: "no-store",
    }),
  seats: (performanceId: string, user: string, token: string, signal: AbortSignal) =>
    client.GET("/concerts/{performanceId}/seats", {
      params: { path: { performanceId } },
      headers: admitted(user, token),
      signal,
      cache: "no-store",
    }),
  hold: (performanceId: string, seatId: string, user: string, token: string) =>
    client.POST("/api/performances/{performanceId}/seats/{seatId}/holds", {
      params: { path: { performanceId, seatId } },
      headers: admitted(user, token),
    }),
  confirm: (hold: Hold, user: string, idempotencyKey: string) =>
    client.POST("/api/performances/{performanceId}/seats/{seatId}/holds/{holdId}/confirm", {
      params: {
        path: { performanceId: hold.performanceId, seatId: hold.seatId, holdId: hold.id },
        header: { "Idempotency-Key": idempotencyKey },
      },
      headers: visitor(user),
    }),
  settle: (bookingId: string) =>
    client.POST("/api/mock-payments/{bookingId}/callback", {
      params: { path: { bookingId } },
      body: { outcome: "SUCCESS" },
    }),
};

export function retryAfter(response: Response, fallbackSeconds: number): number {
  const header = response.headers.get("Retry-After");
  if (header !== null) {
    if (/^\d+$/.test(header)) return Math.max(1, Number(header));
    const date = Date.parse(header);
    if (Number.isFinite(date)) return Math.max(1, Math.ceil((date - currentTime()) / 1000));
  }
  return Number.isFinite(fallbackSeconds) && fallbackSeconds > 0 ? fallbackSeconds : 5;
}
