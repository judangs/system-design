import { setScenarioTime } from "../clock";
import { isScenarioTimestamp } from "./catalog";

export const scenarioResponses = /* @__PURE__ */ new EventTarget();

export type ScenarioResponse =
  | { type: "queue-join"; performance: string; user: string; ticket: number }
  | { type: "queue-poll"; status: number; retryAfter: string | null }
  | { type: "payment"; performance: string; seat: string; status: "CONFIRMED" | "REFUND_REQUIRED" };

export async function moveScenarioTime(base: string, time: number, signal?: AbortSignal) {
  const response = await fetch(`${base}/__clock`, {
    method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ now: time }), signal,
  });
  const data = await response.json();
  if (!response.ok || !isScenarioTimestamp(data.now)) throw Error(data.detail || "검증을 진행하지 못했습니다.");
  setScenarioTime(data.now);
}
