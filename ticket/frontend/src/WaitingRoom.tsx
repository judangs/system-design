import { useEffect, useState } from "react";
import { api, retryAfter, type Performance, type QueuePosition } from "./api/client";
import type { Admission } from "./App";
import { currentTime, schedule } from "./clock";
import { count, performanceTime } from "./session";

type Props = {
  performance: Performance;
  user: string;
  onAdmitted: (admission: Admission) => void;
  onBack: () => void;
  onRoundGone: () => void;
};

export function WaitingRoom({ performance, user, onAdmitted, onBack, onRoundGone }: Props) {
  const [ticket, setTicket] = useState<number | null>(null);
  const [position, setPosition] = useState<QueuePosition | null>(null);
  const [message, setMessage] = useState("");
  const [stopped, setStopped] = useState(false);
  const [expired, setExpired] = useState(false);
  const [revision, setRevision] = useState(0);

  useEffect(() => {
    const control = new AbortController();
    let stopRetry: (() => void) | undefined;
    const retryIn = (operation: () => Promise<void>, seconds: number) => {
      if (!control.signal.aborted) stopRetry = schedule(() => { void operation(); }, seconds * 1000);
    };
    const fail = (description: string) => {
      if (control.signal.aborted) return;
      setMessage(description);
      setStopped(true);
    };

    async function checkPosition() {
      try {
        const { data, response } = await api.queue(performance.id, user, control.signal);
        if (control.signal.aborted) return;
        if (data) {
          setPosition(data);
          setMessage("");
          if (data.admissionToken && data.admissionExpiresAt && Date.parse(data.admissionExpiresAt) > currentTime()) {
            onAdmitted({ token: data.admissionToken, expiresAt: data.admissionExpiresAt });
          } else if (data.admissionExpiresAt && Date.parse(data.admissionExpiresAt) <= currentTime()) {
            setMessage("입장 시간이 끝났어요.");
            setStopped(true);
            setExpired(true);
          } else {
            retryIn(checkPosition, retryAfter(response, data.retryAfterSeconds));
          }
        } else if (response.status === 410) {
          onRoundGone();
        } else if (response.status === 429 || response.status >= 500) {
          const delay = retryAfter(response, 5);
          setMessage(`순번을 확인할 수 없어 ${delay}초 후 다시 확인해요.`);
          retryIn(checkPosition, delay);
        } else {
          fail("대기 정보를 찾을 수 없어요. 대기열을 다시 확인해 주세요.");
        }
      } catch {
        if (!control.signal.aborted) {
          setMessage("연결을 확인하는 중이에요. 5초 후 순번을 다시 확인해요.");
          retryIn(checkPosition, 5);
        }
      }
    }

    async function join() {
      try {
        const { data, response } = await api.join(performance.id, user, control.signal);
        if (control.signal.aborted) return;
        if (data) {
          setTicket(data.ticketNumber);
          setMessage("");
          await checkPosition();
        } else if (response.status === 410) {
          onRoundGone();
        } else if (response.status === 429 || response.status >= 500) {
          const delay = retryAfter(response, 5);
          setMessage(`지금은 대기열에 들어갈 수 없어 ${delay}초 후 다시 시도해요.`);
          retryIn(join, delay);
        } else {
          fail("공연의 대기열을 열 수 없어요. 공연 목록에서 다시 확인해 주세요.");
        }
      } catch {
        fail("연결할 수 없어요. 연결을 확인한 뒤 다시 시도해 주세요.");
      }
    }

    void join();
    return () => {
      control.abort();
      stopRetry?.();
    };
  }, [performance.id, user, onAdmitted, onRoundGone, revision]);

  return (
    <section className="screen">
      <div className="page-intro">
        <h1>{performance.title}</h1>
        <p><time dateTime={performance.startsAt}>{performanceTime(performance.startsAt)}</time></p>
      </div>
      <section className="queue-console" aria-label="대기열">
        <div className="queue-primary">
          <h2>{ticket === null ? "대기열 연결" : "내 대기 번호"}</h2>
          <p role="status" className="queue-number">{ticket === null ? "–" : count.format(ticket)}</p>
        </div>
        <div className="queue-secondary">
          <dl>
            <div><dt>내 앞 대기 인원</dt><dd>{position ? `${count.format(position.peopleAhead)}명` : "확인 중"}</dd></div>
            <div><dt>현재 입장 번호</dt><dd>{position ? count.format(position.servingNumber) : "확인 중"}</dd></div>
          </dl>
          <p className="queue-message" role="status">{message || "입장할 차례가 되면 좌석 화면으로 이동해요."}</p>
          {stopped && (expired
            ? <button className="secondary-button" onClick={onBack}>공연 목록으로</button>
            : <button className="secondary-button" onClick={() => {
                setMessage(""); setStopped(false); setRevision(revision + 1);
              }}>다시 확인</button>)}
        </div>
      </section>
    </section>
  );
}
