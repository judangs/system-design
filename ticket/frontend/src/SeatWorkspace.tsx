import { useCallback, useEffect, useLayoutEffect, useRef, useState } from "react";
import { api, retryAfter, type Booking, type Hold, type Performance, type Seat } from "./api/client";
import { currentTime, tick } from "./clock";
import { SeatMap } from "./SeatMap";
import { performanceTime, randomId, readBookingSession, saveBookingSession, type BookingSession, type PaymentAttempt } from "./session";

type Props = {
  performance: Performance;
  user: string;
  session: BookingSession;
  onConfirmed: () => void;
  onBack: () => void;
  onRoundGone: () => void;
};
const holdConflict = "방금 다른 분이 선택했어요";

function timeLeft(expiresAt: string, now: number): number {
  return Math.max(0, Math.ceil((Date.parse(expiresAt) - now) / 1000));
}

function duration(seconds: number): string {
  return `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, "0")}`;
}

export function SeatWorkspace({ performance, user, session, onConfirmed, onBack, onRoundGone }: Props) {
  const { admission } = session;
  const [seats, setSeats] = useState<Seat[] | null>(null);
  const [mapNotice, setMapNotice] = useState("");
  const [actionNotice, setActionNotice] = useState("");
  const [conflict, setConflict] = useState(false);
  const [hold, setHold] = useState(session.hold);
  const [payment, setPayment] = useState(session.payment);
  const [holdBusy, setHoldBusy] = useState(false);
  const [payBusy, setPayBusy] = useState(false);
  const [accessEnded, setAccessEnded] = useState(false);
  const [now, setNow] = useState(currentTime);
  const loadedRequest = useRef<AbortController | null>(null);
  const refreshAfter = useRef(0);
  const holdInFlight = useRef(false);
  const payInFlight = useRef(false);
  const paymentButton = useRef<HTMLButtonElement | null>(null);
  const conflictNotice = useRef<HTMLParagraphElement | null>(null);
  const mounted = useRef(true);

  const admitted = admission !== null && !accessEnded && timeLeft(admission.expiresAt, now) > 0;
  const holdSeconds = hold ? timeLeft(hold.expiresAt, now) : 0;
  const booking = payment?.booking ?? null;
  const confirmed = booking?.status === "CONFIRMED";
  const pending = booking?.status === "PENDING";
  const paymentAttempted = payment !== null;

  const remember = useCallback((nextHold: Hold | null, nextPayment: PaymentAttempt | null) => {
    setHold(nextHold);
    setPayment(nextPayment);
    saveBookingSession(user, performance.id, { admission, hold: nextHold, payment: nextPayment });
  }, [admission, performance.id, user]);

  const refresh = useCallback(async (force = false) => {
    if (!admission || accessEnded || timeLeft(admission.expiresAt, currentTime()) <= 0) return;
    if (!force && (loadedRequest.current || currentTime() < refreshAfter.current)) return;
    loadedRequest.current?.abort();
    const control = new AbortController();
    loadedRequest.current = control;
    try {
      const { data, response } = await api.seats(performance.id, user, admission.token, control.signal);
      if (loadedRequest.current !== control) return;
      if (data) {
        setSeats(data.seats);
        setMapNotice("");
      } else if (response.status === 410) {
        onRoundGone();
      } else if (response.status === 403) {
        setAccessEnded(true);
      } else if (response.status === 429) {
        const delay = retryAfter(response, 2.5);
        refreshAfter.current = currentTime() + delay * 1000;
        setMapNotice(`좌석을 ${delay}초 후 다시 확인해요.`);
      } else {
        setMapNotice("좌석 상태를 불러오지 못했어요.");
      }
    } catch {
      if (loadedRequest.current === control) setMapNotice("좌석 상태를 불러오지 못했어요.");
    } finally {
      if (loadedRequest.current === control) loadedRequest.current = null;
    }
  }, [accessEnded, admission, onRoundGone, performance.id, user]);

  useLayoutEffect(() => {
    mounted.current = true;
    const stopClock = tick(() => setNow(currentTime()), 500);
    return () => { mounted.current = false; stopClock(); };
  }, []);

  useEffect(() => {
    if (confirmed || !admitted) return;
    void refresh();
    const stopRefresh = tick(() => { void refresh(); }, 2500);
    return () => {
      stopRefresh();
      loadedRequest.current?.abort();
      loadedRequest.current = null;
    };
  }, [admitted, confirmed, refresh]);

  useEffect(() => {
    if (hold && holdSeconds === 0 && !paymentAttempted && !payInFlight.current && !confirmed) {
      remember(null, null);
      setActionNotice("홀드 시간이 끝났어요. 좌석을 다시 선택해 주세요.");
      void refresh(true);
    }
  }, [hold, holdSeconds, paymentAttempted, confirmed, payBusy, refresh, remember]);

  useEffect(() => {
    if (hold) paymentButton.current?.focus();
  }, [hold]);

  useEffect(() => {
    if (conflict) conflictNotice.current?.focus();
  }, [conflict]);

  async function selectSeat(seat: Seat) {
    if (holdInFlight.current || payInFlight.current || hold || !admission || !admitted || seat.status !== "AVAILABLE") return;
    if (timeLeft(admission.expiresAt, currentTime()) <= 0) return;
    holdInFlight.current = true;
    setHoldBusy(true);
    setActionNotice("");
    setConflict(false);
    try {
      const { data, response } = await api.hold(performance.id, seat.id, user, admission.token);
      if (!mounted.current) {
        const saved = readBookingSession(user, performance.id);
        if (data && !saved?.hold) {
          saveBookingSession(user, performance.id, { admission: saved?.admission ?? admission, hold: data, payment: null });
        }
        return;
      }
      if (data) {
        remember(data, null);
        setNow(currentTime());
        void refresh(true);
      } else if (response.status === 409) {
        setConflict(true);
        setSeats((current) => current?.map((item) =>
          item.id === seat.id && item.status === "AVAILABLE" ? { ...item, status: "HELD" } : item) ?? null);
        void refresh(true);
      } else if (response.status === 410) {
        onRoundGone();
      } else if (response.status === 403) {
        setAccessEnded(true);
      } else {
        setActionNotice("좌석을 선택하지 못했어요. 다시 눌러 주세요.");
      }
    } catch {
      if (mounted.current) setActionNotice("연결을 확인한 뒤 좌석을 다시 선택해 주세요.");
    } finally {
      holdInFlight.current = false;
      if (mounted.current) setHoldBusy(false);
    }
  }

  function paymentFailed(currentHold: Hold) {
    if (!mounted.current) return;
    const stillHeld = timeLeft(currentHold.expiresAt, currentTime()) > 0;
    remember(stillHeld ? currentHold : null, null);
    setActionNotice(stillHeld ? "결제에 실패했어요. 홀드가 끝나기 전에 다시 결제할 수 있어요." : "결제에 실패했고 홀드 시간이 끝났어요.");
    if (!stillHeld) void refresh(true);
  }

  function setResult(result: Booking, currentHold: Hold, key: string) {
    if (!mounted.current) return;
    if (result.status === "REFUND_REQUIRED") {
      remember(null, null);
      setActionNotice("예매를 확정하지 못했어요. 환불이 필요한 결제예요.");
      void refresh(true);
    } else if (result.status === "FAILED") {
      paymentFailed(currentHold);
    } else {
      remember(currentHold, { key, booking: result });
      if (result.status === "CONFIRMED") onConfirmed();
    }
  }

  async function pay() {
    if (!hold || payInFlight.current || confirmed) return;
    if (!payment && timeLeft(hold.expiresAt, currentTime()) === 0) return;
    payInFlight.current = true;
    setPayBusy(true);
    setActionNotice("");
    const attempt = payment ?? { key: randomId(), booking: null };
    if (!payment) remember(hold, attempt);

    try {
      const result = await api.confirm(hold, user, attempt.key);
      if (!mounted.current) return;
      if (!result.data) {
        if (result.response.status === 410) {
          onRoundGone();
        } else if (result.response.status === 409) {
          setActionNotice("유효한 홀드를 찾을 수 없어요. 좌석을 다시 선택해 주세요.");
          remember(null, null);
          void refresh(true);
        } else {
          setActionNotice("예매 요청을 확인하지 못했어요. 같은 결제를 다시 시도할 수 있어요.");
        }
      } else if (result.data.status === "PENDING") {
        setResult(result.data, hold, attempt.key);
        const settled = await api.settle(result.data.id);
        if (settled.data) setResult(settled.data, hold, attempt.key);
        else if (settled.response.status === 409) paymentFailed(hold);
        else if (mounted.current) setActionNotice("결제 결과를 확인하지 못했어요. 같은 결제를 다시 시도할 수 있어요.");
      } else {
        setResult(result.data, hold, attempt.key);
      }
    } catch {
      if (mounted.current) setActionNotice("연결을 확인한 뒤 같은 결제를 다시 시도해 주세요.");
    } finally {
      payInFlight.current = false;
      if (mounted.current) setPayBusy(false);
    }
  }

  if (confirmed) {
    return (
      <section className="screen result-screen">
        <div className="page-intro"><h1 tabIndex={-1}>예매 확정</h1><p>{performance.title}</p></div>
        <dl className="receipt">
          <div><dt>좌석</dt><dd>{booking.seatId}</dd></div>
          <div><dt>공연 일시</dt><dd><time dateTime={performance.startsAt}>{performanceTime(performance.startsAt)}</time></dd></div>
          <div><dt>확정 시각</dt><dd>{booking.confirmedAt && <time dateTime={booking.confirmedAt}>{performanceTime(booking.confirmedAt)}</time>}</dd></div>
          <div><dt>예매 번호</dt><dd className="receipt-id">{booking.id}</dd></div>
        </dl>
        <button className="primary-button" onClick={onBack}>공연 목록으로</button>
      </section>
    );
  }

  return (
    <section className="screen">
      <div className="page-intro compact-intro">
        <h1>{performance.title}</h1>
        <p><time dateTime={performance.startsAt}>{performanceTime(performance.startsAt)}</time></p>
      </div>
      <div className="booking-layout">
        <section className="map-section" aria-labelledby="map-title">
          <div className="map-title-row">
            <h2 id="map-title">좌석 선택</h2>
            {admitted && <span>열람 {duration(timeLeft(admission.expiresAt, now))}</span>}
          </div>
          {mapNotice && <div className="map-notice" role="status">{mapNotice} {admitted && seats === null && (
            <button className="text-button" onClick={() => { void refresh(true); }}>다시 불러오기</button>
          )}</div>}
          {conflict && <p className="notice" role="alert" tabIndex={-1} ref={conflictNotice}>{holdConflict}</p>}
          {!admitted && <p className="notice" role="status">좌석 열람 시간이 끝났어요. {holdSeconds > 0
            ? "홀드한 좌석은 남은 시간 안에 결제할 수 있어요."
            : paymentAttempted && "이미 시도한 결제의 결과는 확인할 수 있어요."}</p>}
          {seats === null
            ? admitted && !mapNotice && <p className="empty-state" role="status">좌석 상태를 불러오는 중이에요.</p>
            : seats.length === 0
              ? <p className="empty-state">이 공연의 좌석이 등록되지 않았어요.</p>
              : <SeatMap seats={seats} selected={holdSeconds > 0 ? hold?.seatId ?? null : null} processing={holdBusy}
                  readOnly={!admitted || hold !== null} onSelect={(seat) => { void selectSeat(seat); }} />}
        </section>
        <aside className="selection-panel" aria-label="선택한 좌석과 결제">
          <h2>내 좌석</h2>
          {hold ? (
            <>
              <p className="chosen-seat">{hold.seatId}</p>
              <div className="hold-clock"><span>홀드 남은 시간</span><time dateTime={hold.expiresAt}>{duration(holdSeconds)}</time></div>
              {pending && <p className="payment-pending" role="status">결제 승인 대기</p>}
              <button ref={paymentButton} className="primary-button full-width" onClick={() => { void pay(); }}
                disabled={payBusy || (!paymentAttempted && holdSeconds === 0)}>모의 결제</button>
            </>
          ) : (
            <p className="panel-help">{holdBusy ? "좌석을 홀드하고 있어요." : admitted ? "좌석 하나를 선택해 주세요." : "새 좌석을 선택할 수 없어요."}</p>
          )}
          {actionNotice && <p className="notice" role="alert">{actionNotice}</p>}
          {!admitted && !hold && <button className="secondary-button" onClick={onBack}>공연 목록으로</button>}
        </aside>
      </div>
    </section>
  );
}
