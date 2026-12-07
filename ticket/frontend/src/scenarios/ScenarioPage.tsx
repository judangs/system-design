import { useEffect, useState } from "react";
import { App } from "../App";
import { setScenarioRetryDriver, setScenarioTime } from "../clock";
import { isScenarioId, isScenarioTimestamp, readScenarioRun, scenarioBase, scenarioPage, scenarios } from "./catalog";
import { ConcurrentPayments } from "./ConcurrentPayments";
import { ScenarioEvidence } from "./ScenarioEvidence";
import { moveScenarioTime } from "./scenario-client";
import "./scenario.css";

export function ScenarioPage() {
  const active = readScenarioRun(window.location.search);
  const requested = new URLSearchParams(window.location.search).get("case");
  const scenario = active?.scenario;
  const dashboard = scenario === "concurrent-payment";
  const Heading = active && !dashboard ? "h2" : "h1";
  const base = active ? scenarioBase(active) : null;
  const [ready, setReady] = useState(false);
  const [failure, setFailure] = useState("");

  useEffect(() => {
    if (!base) return;
    const controller = new AbortController();
    async function initialize(url: string) {
      try {
        const response = await fetch(`${url}/__clock`, { cache: "no-store", signal: controller.signal });
        if (!response.ok) throw Error();
        const { now } = await response.json();
        if (controller.signal.aborted) return;
        if (!isScenarioTimestamp(now)) throw Error();
        setScenarioTime(now);
        if (scenario === "queue-rate-limit") {
          setScenarioRetryDriver((due) => {
            void moveScenarioTime(url, due, controller.signal).catch(() => {
              if (!controller.signal.aborted) setFailure("순번 재조회 검증을 진행하지 못했습니다. 새 검증을 시작해 주세요.");
            });
          });
        }
        setReady(true);
      } catch {
        if (!controller.signal.aborted) setFailure("검증을 시작하지 못했습니다. 새 검증을 시작해 주세요.");
      }
    }
    void initialize(base);
    return () => {
      controller.abort();
      setScenarioRetryDriver();
    };
  }, [base, scenario]);

  function start(form: HTMLFormElement) {
    const selected = new FormData(form).get("case");
    if (typeof selected === "string" && isScenarioId(selected)) {
      const params = new URLSearchParams({ case: selected, run: crypto.randomUUID(), user: "scenario-u1" });
      window.location.assign(`${scenarioPage}?${params}`);
    }
  }

  const tools = (
    <section className="scenario-tools" aria-labelledby="scenario-title">
      <div className="scenario-heading">
        <div>
          <Heading id="scenario-title">예매 시나리오 검증</Heading>
          <p>개발 모드에서 가상 공연과 좌석으로 검증합니다.</p>
        </div>
        <a className="text-button" href="/">실제 예매 화면</a>
      </div>
      <form className="scenario-controls" onSubmit={(event) => { event.preventDefault(); start(event.currentTarget); }}>
        <div>
          <label htmlFor="scenario-case">검증할 시나리오</label>
          <select id="scenario-case" name="case" defaultValue={isScenarioId(requested) ? requested : "admission-expiry"}>
            {Object.entries(scenarios).map(([id, item]) => <option key={id} value={id}>{item.title}</option>)}
          </select>
        </div>
        <button className="primary-button" type="submit">새 검증 시작</button>
      </form>
      {scenario && (
        <div className="scenario-instructions">
          <h3>{scenarios[scenario].title}</h3>
          <dl>
            <div><dt>검증 방법</dt><dd>{scenarios[scenario].steps}</dd></div>
            <div><dt>기대 결과</dt><dd>{scenarios[scenario].expected}</dd></div>
          </dl>
          <ScenarioEvidence scenario={scenario} />
        </div>
      )}
      {failure && <p className="notice" role="alert">{failure}</p>}
    </section>
  );

  if (active && ready && !dashboard) return <App scenarioTools={tools} />;
  return <main className="shell main-content">
    {tools}
    {dashboard && base && ready && <ConcurrentPayments base={base} />}
  </main>;
}
