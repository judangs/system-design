import { useCallback, useEffect, useRef, useState, type ReactNode } from "react";
import { api, type Performance } from "./api/client";
import { WaitingRoom } from "./WaitingRoom";
import { SeatWorkspace } from "./SeatWorkspace";
import { clearBookingSession, performanceTime, readBookingSession, saveBookingSession, visitorId, type Admission, type BookingSession } from "./session";

export type { Admission } from "./session";
type Step = 1 | 2 | 3 | 4;
const stepLabels = ["공연 선택", "대기열", "좌석 선택", "예매 결과"] as const;

function Steps({ step }: { step: Step }) {
  return (
    <ol className="steps" aria-label="예매 진행 단계">
      {stepLabels.map((label, index) => (
        <li key={label} aria-current={step === index + 1 ? "step" : undefined} data-complete={step > index + 1}>
          <span>{String(index + 1).padStart(2, "0")}</span>{label}
        </li>
      ))}
    </ol>
  );
}

export function App({ scenarioTools }: { scenarioTools?: ReactNode }) {
  const [user] = useState(visitorId);
  const [selected, setSelected] = useState<Performance | null>(null);
  const [session, setSession] = useState<BookingSession | null>(null);
  const [confirmed, setConfirmed] = useState(false);
  const [demo, setDemo] = useState<Performance | null>(null);
  const [catalogRevision, setCatalogRevision] = useState(0);
  const [resetting, setResetting] = useState(false);
  const [roundMessage, setRoundMessage] = useState<{ text: string; error?: boolean }>();
  const main = useRef<HTMLElement | null>(null);
  const previousStep = useRef<number | null>(null);
  const step = confirmed ? 4 : session ? 3 : selected ? 2 : 1;
  const localDevBooking = import.meta.env.DEV && !scenarioTools &&
    (window.location.hostname === "127.0.0.1" || window.location.hostname === "localhost");
  const showDemoReset = demo ? !selected || Boolean(selected.localDemo) : localDevBooking;

  useEffect(() => {
    if (previousStep.current !== null && previousStep.current !== step) {
      const heading = main.current?.querySelector("h1");
      if (heading) {
        heading.tabIndex = -1;
        heading.focus();
      }
    }
    previousStep.current = step;
  }, [step]);

  function selectPerformance(performance: Performance) {
    const restored = readBookingSession(user, performance.id);
    setSession(restored);
    setConfirmed(restored?.payment?.booking?.status === "CONFIRMED");
    setSelected(performance);
    setRoundMessage(undefined);
  }

  const enterSeats = useCallback((admission: Admission) => {
    if (!selected) return;
    const state = { admission, hold: null, payment: null };
    saveBookingSession(user, selected.id, state);
    setSession(state);
  }, [selected, user]);

  function returnToList() {
    if (confirmed && selected) clearBookingSession(user, selected.id);
    setConfirmed(false);
    setSession(null);
    setSelected(null);
  }

  const reloadDemo = useCallback((text: string) => {
    if (demo) clearBookingSession(user, demo.id);
    setSelected(null);
    setSession(null);
    setConfirmed(false);
    setCatalogRevision((previous) => previous + 1);
    setRoundMessage({ text });
  }, [demo, user]);

  const onRoundGone = useCallback(() => {
    reloadDemo("테스트 회차가 바뀌었어요. 공연을 다시 선택해 주세요.");
  }, [reloadDemo]);

  async function resetDemo() {
    if (resetting) return;
    setResetting(true);
    setRoundMessage(undefined);
    try {
      const { data, response } = await api.resetLocalDemo(user);
      if (response.status === 404) {
        const status = await api.localDemoStatus();
        const text = status.data?.enabled === false
          ? "실행 중인 서버에서 로컬 시험 모드가 꺼져 있어요. 시작 설정에서 활성화해 주세요."
          : status.response.status === 404
            ? "이전 버전의 예매 서버가 실행 중이에요. 초기화 API가 포함된 버전을 한 번 반영해 주세요."
            : "초기화 API에 연결하지 못했어요. 예매 서버 연결을 확인해 주세요.";
        setRoundMessage({ text, error: true });
        return;
      }
      if (!data) throw Error();
      reloadDemo("테스트가 초기화됐어요. 같은 사용자로 다시 입장할 수 있어요.");
      setDemo(data);
    } catch {
      setRoundMessage({ text: "테스트를 초기화하지 못했어요. 다시 시도해 주세요.", error: true });
    } finally {
      setResetting(false);
    }
  }

  return (
    <>
      <a className="skip-link" href="#main">본문 바로가기</a>
      <header className="topbar">
        <div className="shell topbar-inner">
          <button className="brand" onClick={returnToList} aria-label="객석 공연 목록">
            <span className="brand-mark" aria-hidden="true"><i /><i /><i /></span>
            객석
          </button>
          <span className="topbar-label">공연 예매</span>
          <div className="topbar-back topbar-actions">
            {import.meta.env.DEV && !scenarioTools && !selected && <a className="text-button" href="/scenarios">시나리오 검증</a>}
            {selected && <button className="text-button" onClick={returnToList}>공연 목록</button>}
            {showDemoReset && (
              <button className="text-button" type="button" disabled={resetting} onClick={() => { void resetDemo(); }}>
                {resetting ? "초기화 중" : "테스트 초기화"}
              </button>
            )}
          </div>
        </div>
      </header>
      {scenarioTools && <aside className="shell">{scenarioTools}</aside>}
      <main className="shell main-content" id="main" ref={main} tabIndex={-1}>
        <Steps step={step} />
        {roundMessage && <p className="notice" role={roundMessage.error ? "alert" : "status"}>{roundMessage.text}</p>}
        {!selected && <PerformanceList key={catalogRevision} user={user} onSelect={selectPerformance} onDemo={setDemo} />}
        {selected && !session && (
          <WaitingRoom performance={selected} user={user} onAdmitted={enterSeats} onBack={returnToList} onRoundGone={onRoundGone} />
        )}
        {selected && session && (
          <SeatWorkspace key={selected.id} performance={selected} user={user} session={session}
            onConfirmed={() => setConfirmed(true)} onBack={returnToList} onRoundGone={onRoundGone} />
        )}
      </main>
    </>
  );
}

function PerformanceList({ user, onSelect, onDemo }: {
  user: string;
  onSelect: (item: Performance) => void;
  onDemo: (item: Performance | null) => void;
}) {
  const [performances, setPerformances] = useState<Performance[] | null>(null);
  const [failed, setFailed] = useState(false);
  const [revision, setRevision] = useState(0);

  useEffect(() => {
    const control = new AbortController();
    void api.performances(user, control.signal).then(({ data }) => {
      if (control.signal.aborted) return;
      if (data) {
        setPerformances(data);
        onDemo(data.find((item) => item.localDemo) ?? null);
      }
      else setFailed(true);
    }).catch(() => {
      if (!control.signal.aborted) setFailed(true);
    });
    return () => control.abort();
  }, [user, revision, onDemo]);

  return (
    <section className="screen">
      <div className="page-intro">
        <h1>공연 예매</h1>
        <p>예매할 공연을 선택해 주세요.</p>
      </div>
      <div className="listing">
        <h2 className="listing-label">공연 목록</h2>
        {failed && (
          <div className="notice" role="alert">
            <p>공연 목록을 불러오지 못했어요.</p>
            <button className="text-button" onClick={() => { setFailed(false); setRevision(revision + 1); }}>다시 불러오기</button>
          </div>
        )}
        {!failed && performances === null && <p className="empty-state" role="status">공연 목록을 불러오는 중이에요.</p>}
        {performances?.length === 0 && <p className="empty-state">예매할 수 있는 공연이 없어요.</p>}
        {performances?.map((item) => {
          const restored = readBookingSession(user, item.id);
          return (
            <article className="performance-row" key={item.id}>
              <div>
                <h3>{item.title}</h3>
                <time dateTime={item.startsAt}>{performanceTime(item.startsAt)}</time>
              </div>
              <button className="primary-button" onClick={() => onSelect(item)}>
                {restored?.hold ? "예매 이어가기" : restored?.admission ? "좌석 다시 보기" : "대기열 입장"}
              </button>
            </article>
          );
        })}
      </div>
    </section>
  );
}
