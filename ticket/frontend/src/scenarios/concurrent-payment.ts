import { api, type Booking, type Hold, type Seat } from "../api/client";
import { currentTime } from "../clock";
import { moveScenarioTime } from "./scenario-client";

export const paymentCases = {
  parallel: "다른 좌석을 여러 사용자가 동시에 결제",
  "same-seat": "여러 사용자가 같은 좌석에 경합",
  replay: "같은 결제 요청과 콜백 20회 재전송",
  replacement: "만료된 홀드와 새 홀드의 콜백 경합",
} as const;

export type PaymentCase = keyof typeof paymentCases;
type HttpCode = number | "전송 오류";
type PaymentReply = { code: HttpCode; booking?: Booking };
type Actor = {
  user: string;
  seat: string;
  holdCode?: HttpCode;
  hold?: Hold;
  confirms: PaymentReply[];
  callbacks: PaymentReply[];
};
type Snapshot = { seats: Pick<Seat, "id" | "status">[]; payments: (Booking & { user: string })[] };
type Prepared = { mode: PaymentCase; performanceId: string; actors: Actor[]; key: string };

async function admit(performanceId: string, user: string) {
  const signal = new AbortController().signal;
  const joined = await api.join(performanceId, user, signal);
  if (!joined.data) throw Error(`${user} 대기열 입장에 실패했습니다.`);
  const queued = await api.queue(performanceId, user, signal);
  if (!queued.data?.admissionToken) throw Error(`${user} 입장권을 받지 못했습니다.`);
  return queued.data.admissionToken;
}

async function holdSeat(performanceId: string, actor: Actor, token: string): Promise<Actor> {
  try {
    const result = await api.hold(performanceId, actor.seat, actor.user, token);
    return { ...actor, holdCode: result.response.status, hold: result.data };
  } catch {
    return { ...actor, holdCode: "전송 오류" };
  }
}

async function confirm(hold: Hold, user: string, key: string): Promise<PaymentReply> {
  try {
    const result = await api.confirm(hold, user, key);
    return { code: result.response.status, booking: result.data };
  } catch {
    return { code: "전송 오류" };
  }
}

async function settle(bookingId: string): Promise<PaymentReply> {
  try {
    const result = await api.settle(bookingId);
    return { code: result.response.status, booking: result.data };
  } catch {
    return { code: "전송 오류" };
  }
}

export async function preparePayments(mode: PaymentCase, users = 5): Promise<Prepared> {
  const count = mode === "replay" ? 1 : mode === "replacement" ? 2 : users;
  if (!Number.isInteger(count) || count < 1 || count > 10) throw Error("검증할 사용자는 최대 10명입니다.");
  const listing = await api.performances("scenario-observer", new AbortController().signal);
  const performance = listing.data?.[0];
  if (!performance) throw Error("검증용 공연을 불러오지 못했습니다.");

  const key = crypto.randomUUID();
  const actors: Actor[] = Array.from({ length: count }, (_, index) => ({
    user: `buyer-${index + 1}`, seat: mode === "parallel" ? `A${index + 1}` : "A1", confirms: [], callbacks: [],
  }));
  const ready = mode === "replacement" ? actors.slice(0, 1) : actors;
  const tokens = await Promise.all(ready.map((actor) => admit(performance.id, actor.user)));
  const held = await Promise.all(ready.map((actor, index) => holdSeat(performance.id, actor, tokens[index])));
  if (mode === "replacement") {
    const [first] = held;
    if (!first.hold) throw Error("첫 사용자의 홀드를 준비하지 못했습니다.");
    const attempted = await confirm(first.hold, first.user, key);
    if (attempted.booking?.status !== "PENDING") throw Error("첫 사용자의 결제를 대기 상태로 만들지 못했습니다.");
    return { mode, performanceId: performance.id, key, actors: [{ ...first, confirms: [attempted] }, actors[1]] };
  }
  return { mode, performanceId: performance.id, key, actors: held };
}

export async function executePayments(prepared: Prepared, base: string) {
  const { mode, key, performanceId } = prepared;
  let actors = prepared.actors;
  if (mode === "replacement") {
    const firstHold = actors[0].hold;
    if (!firstHold) throw Error("이전 홀드 정보를 찾지 못했습니다.");
    await moveScenarioTime(base, Math.max(currentTime(), Date.parse(firstHold.expiresAt)));
    const second = actors[1];
    const token = await admit(performanceId, second.user);
    actors = [actors[0], await holdSeat(performanceId, second, token)];
  }

  const repetitions = mode === "replay" ? 20 : 1;
  const pending = await Promise.all(actors.map(async (actor) => {
    const hold = actor.hold;
    if (!hold || actor.confirms.length) return actor;
    const confirms = await Promise.all(Array.from({ length: repetitions }, () => confirm(hold, actor.user, key)));
    return { ...actor, confirms };
  }));
  const paid = await Promise.all(pending.map(async (actor) => {
    const ids = actor.confirms.flatMap(({ booking }) => booking ? [booking.id] : []);
    return { ...actor, callbacks: await Promise.all(ids.map(settle)) };
  }));
  const response = await fetch(`${base}/__state`, { cache: "no-store" });
  if (!response.ok) throw Error("검증용 좌석과 결제 기록을 조회하지 못했습니다.");
  const snapshot: Snapshot = await response.json();
  return { actors: paid, snapshot, passed: checkPayments(mode, paid, snapshot) };
}

function checkPayments(mode: PaymentCase, actors: Actor[], snapshot: Snapshot) {
  const confirmed = snapshot.payments.filter(({ status }) => status === "CONFIRMED");
  const refunded = snapshot.payments.filter(({ status }) => status === "REFUND_REQUIRED");
  const expected = mode === "parallel" ? actors.length : 1;
  const sold = snapshot.seats.filter(({ status }) => status === "SOLD");
  if (confirmed.length !== expected || sold.length !== expected || snapshot.payments.length !== expected + (mode === "replacement" ? 1 : 0)) return false;
  if (new Set(confirmed.map(({ seatId }) => seatId)).size !== expected || sold.some(({ id }) => !confirmed.some(({ seatId }) => seatId === id))) return false;

  if (mode === "replacement") {
    const [previous, next] = actors;
    const outcomes = [[previous, refunded[0]], [next, confirmed[0]]] as const;
    return refunded.length === 1 && refunded[0].seatId === confirmed[0].seatId &&
      outcomes.every(([buyer, booking]) => {
        const [confirmation] = buyer.confirms;
        const [callback] = buyer.callbacks;
        return buyer.user === booking.user && booking.seatId === buyer.seat && buyer.holdCode === 201 &&
          buyer.confirms.length === 1 && confirmation.code === 202 && confirmation.booking?.id === booking.id &&
          buyer.callbacks.length === 1 && callback.code === 200 && callback.booking?.id === booking.id && callback.booking.status === booking.status;
      });
  }
  const accepted = actors.filter(({ holdCode }) => holdCode === 201);
  if (accepted.length !== expected || actors.some(({ holdCode }) => holdCode !== 201 && holdCode !== 409)) return false;
  return accepted.every((actor) => {
    const booking = confirmed.find(({ user, seatId }) => user === actor.user && seatId === actor.seat);
    const count = mode === "replay" ? 20 : 1;
    return booking && actor.confirms.length === count && actor.callbacks.length === count &&
      actor.confirms.every((reply) => reply.code === 202 && reply.booking?.id === booking.id && reply.booking.status === "PENDING") &&
      actor.callbacks.every((reply) => reply.code === 200 && reply.booking?.id === booking.id && reply.booking.status === "CONFIRMED");
  });
}
