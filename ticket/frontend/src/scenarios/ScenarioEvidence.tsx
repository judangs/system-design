import { useEffect, useState } from "react";
import { api } from "../api/client";
import type { ScenarioId } from "./catalog";
import { scenarioResponses, type ScenarioResponse } from "./scenario-client";

export function ScenarioEvidence({ scenario }: { scenario: ScenarioId }) {
  const [evidence, setEvidence] = useState("");

  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    let requested = false;
    let retryAfter: string | null = null;
    const report = (detail: string) => { if (!signal.aborted) setEvidence(detail); };

    async function compareQueue(message: Extract<ScenarioResponse, { type: "queue-join" }>) {
      const repeat = await api.join(message.performance, message.user, signal);
      if (!repeat.data) throw Error();
      const second = repeat.data.ticketNumber;
      report(`같은 사용자의 대기 번호: 첫 요청 ${message.ticket}번, 재요청 ${second}번. ${message.ticket === second ? "같은 번호입니다." : "번호가 다릅니다."}`);
    }

    async function observeSeat(message: Extract<ScenarioResponse, { type: "payment" }>) {
      const observer = "scenario-observer";
      const entered = await api.join(message.performance, observer, signal);
      if (!entered.data) throw Error();
      const polled = await api.queue(message.performance, observer, signal);
      if (!polled.data?.admissionToken) throw Error();
      const read = await api.seats(message.performance, observer, polled.data.admissionToken, signal);
      const seat = read.data?.seats.find(({ id }) => id === message.seat);
      if (!seat) throw Error();
      const labels = { SOLD: "판매 완료", AVAILABLE: "선택 가능", HELD: "홀드" };
      report(`다른 사용자의 좌석 조회: ${seat.id} ${labels[seat.status]}`);
    }

    function inspect(event: Event) {
      const response = (event as CustomEvent<ScenarioResponse>).detail;
      if (response.type === "queue-poll" && scenario === "queue-rate-limit") {
        if (response.status === 429) {
          retryAfter = response.retryAfter;
          report(`첫 순번 조회 429 · Retry-After ${retryAfter ?? "확인 불가"}초`);
        } else if (response.status === 200 && retryAfter) {
          report(`첫 순번 조회 429 · Retry-After ${retryAfter}초 · 재조회 200`);
        }
      } else if (!requested && response.type === "queue-join" && scenario === "same-user-queue") {
        requested = true;
        void compareQueue(response).catch(() => report("같은 사용자의 대기 번호를 비교하지 못했습니다."));
      } else if (response.type === "payment" && (scenario === "sold-seat" || scenario === "late-payment")) {
        void observeSeat(response).catch(() => report("다른 사용자의 좌석 상태를 확인하지 못했습니다."));
      }
    }

    scenarioResponses.addEventListener("response", inspect);
    return () => {
      controller.abort();
      scenarioResponses.removeEventListener("response", inspect);
    };
  }, [scenario]);

  return evidence ? <p className="scenario-evidence" role="status">{evidence}</p> : null;
}
