import { useState } from "react";
import { executePayments, paymentCases, preparePayments, type PaymentCase } from "./concurrent-payment";

type Props = { base: string };
type Prepared = Awaited<ReturnType<typeof preparePayments>>;
type Result = Awaited<ReturnType<typeof executePayments>>;

const expectations: Record<PaymentCase, string> = {
  parallel: "사용자 5명의 결제가 각각 한 건씩 확정되고, 좌석·사용자·예매 번호가 서로 맞아야 합니다.",
  "same-seat": "사용자 5명 중 홀드는 201 한 건과 409 네 건, 확정 예매와 판매 좌석은 각각 한 건이어야 합니다.",
  replay: "각 단계의 20건이 같은 예매 번호를 반환하고 확정 예매는 한 건이어야 합니다.",
  replacement: "이전 사용자의 결제는 환불 필요, 새 사용자의 결제만 확정이어야 합니다.",
};

function responses(replies: readonly { code: number | string }[]) {
  if (!replies.length) return "—";
  const counts = new Map<number | string, number>();
  for (const { code } of replies) counts.set(code, (counts.get(code) ?? 0) + 1);
  return [...counts].map(([code, count]) => count === 1 ? `${code}` : `${code} × ${count}`).join(", ");
}

export function ConcurrentPayments({ base }: Props) {
  const [mode, setMode] = useState<PaymentCase>("parallel");
  const [prepared, setPrepared] = useState<Prepared>();
  const [result, setResult] = useState<Result>();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [started, setStarted] = useState(false);
  const actors = result?.actors ?? prepared?.actors;

  async function run(action: () => Promise<void>) {
    setBusy(true);
    setError("");
    try { await action(); }
    catch (cause) { setError(cause instanceof Error ? cause.message : "동시 결제 요청을 완료하지 못했습니다."); }
    finally { setBusy(false); }
  }

  return (
    <section className="scenario-payments" aria-labelledby="concurrent-payments-title">
      <h2 id="concurrent-payments-title">동시 결제 실행</h2>
      <div className="scenario-controls">
        <div>
          <label htmlFor="payment-mode">경합 유형</label>
          <select id="payment-mode" value={mode} onChange={(event) => setMode(event.target.value as PaymentCase)} disabled={started}>
            {Object.entries(paymentCases).map(([id, title]) => <option key={id} value={id}>{title}</option>)}
          </select>
        </div>
        <button className="primary-button" type="button" disabled={started} onClick={() => {
          setStarted(true);
          void run(async () => {
            const holds = await preparePayments(mode);
            setPrepared(holds);
            setResult(await executePayments(holds, base));
          });
        }}>동시 결제 요청</button>
      </div>
      <p className="scenario-expectation">{expectations[mode]}</p>
      {error && <p className="notice" role="alert">{error} 새 검증을 시작해 다시 시도하세요.</p>}
      {busy && <p role="status">{prepared ? "동시 요청 결과를 확인하고 있습니다." : "사용자와 홀드를 준비하고 있습니다."}</p>}
      {result && (
        <div className="scenario-result" role="status">
          <strong>{result.passed ? "정합성 검증 통과" : "정합성 검증 실패"}</strong>
          <span>확정 {result.snapshot.payments.filter(({ status }) => status === "CONFIRMED").length}건</span>
          <span>환불 필요 {result.snapshot.payments.filter(({ status }) => status === "REFUND_REQUIRED").length}건</span>
          <span>판매 좌석 {result.snapshot.seats.filter(({ status }) => status === "SOLD").length}석</span>
        </div>
      )}
      {actors && (
        <div className="scenario-table-wrap" role="region" aria-label="사용자별 결제 결과" tabIndex={0}>
          <table className="scenario-table">
            <caption>사용자별 결제 결과</caption>
            <thead><tr><th>사용자</th><th>좌석</th><th>좌석 상태</th><th>홀드 HTTP</th><th>결제 HTTP</th><th>콜백 HTTP</th><th>결제 기록</th><th>예매 번호</th></tr></thead>
            <tbody>
              {actors.map((actor) => {
                const booking = actor.callbacks.find((reply) => reply.booking)?.booking ?? actor.confirms.find((reply) => reply.booking)?.booking;
                const record = result?.snapshot.payments.find(({ id }) => id === booking?.id) ?? booking;
                const seatState = result?.snapshot.seats.find(({ id }) => id === actor.seat)?.status;
                return (
                  <tr key={actor.user}>
                    <th scope="row">{actor.user}</th><td>{actor.seat}</td><td>{seatState ?? "—"}</td><td>{actor.holdCode ?? "—"}</td>
                    <td>{responses(actor.confirms)}</td><td>{responses(actor.callbacks)}</td><td>{record?.status ?? "—"}</td>
                    <td className="scenario-booking-id">{record?.id ?? "—"}</td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      )}
    </section>
  );
}
