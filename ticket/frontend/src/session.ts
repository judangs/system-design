import type { Booking, Hold } from "./api/client";
import { currentTime } from "./clock";

const memory = new Map<string, string>();
const storage = {
  get(key: string) {
    if (memory.has(key)) return memory.get(key)!;
    try { return sessionStorage.getItem(key); } catch { return null; }
  },
  set(key: string, value: string) {
    memory.set(key, value);
    try { sessionStorage.setItem(key, value); } catch { /* Session memory still works. */ }
  },
  remove(key: string) {
    memory.delete(key);
    try { sessionStorage.removeItem(key); } catch { /* Session memory still works. */ }
  },
};

export function randomId(): string {
  return Array.from(crypto.getRandomValues(new Uint8Array(16)), (byte) => byte.toString(16).padStart(2, "0")).join("");
}

export function visitorId(): string {
  const supplied = new URLSearchParams(window.location.search).get("user")?.trim();
  if (supplied && /^[!-~]{1,128}$/.test(supplied)) return supplied;
  const key = "ticket:visitor";
  const user = storage.get(key) ?? `visitor-${randomId()}`;
  storage.set(key, user);
  return user;
}

export type Admission = { token: string; expiresAt: string };
export type PaymentAttempt = { key: string; booking: Booking | null };
export type BookingSession = {
  admission: Admission | null;
  hold: Hold | null;
  payment: PaymentAttempt | null;
};

const sessionKey = (user: string, performanceId: string) =>
  `ticket:booking:${JSON.stringify([user, performanceId])}`;

export function readBookingSession(user: string, performanceId: string): BookingSession | null {
  const saved = storage.get(sessionKey(user, performanceId));
  if (!saved) return null;
  try {
    const state: Partial<BookingSession> = JSON.parse(saved) ?? {};
    const now = currentTime();
    const admission = state.admission?.token && Date.parse(state.admission.expiresAt) > now ? state.admission : null;
    const hold = state.hold?.performanceId === performanceId && state.hold.id &&
      state.hold.seatId && Number.isFinite(Date.parse(state.hold.expiresAt)) ? state.hold : null;
    const payment = hold && state.payment?.key ? state.payment : null;
    if (hold && (payment || Date.parse(hold.expiresAt) > now)) return { admission, hold, payment };
    return admission ? { admission, hold: null, payment: null } : null;
  } catch {
    return null;
  }
}

export function saveBookingSession(user: string, performanceId: string, state: BookingSession) {
  const key = sessionKey(user, performanceId);
  if (state.admission || state.hold) storage.set(key, JSON.stringify(state));
  else storage.remove(key);
}

export function clearBookingSession(user: string, performanceId: string) {
  storage.remove(sessionKey(user, performanceId));
}

const date = new Intl.DateTimeFormat("ko-KR", {
  dateStyle: "long",
  timeStyle: "short",
  timeZone: "Asia/Seoul",
});
export const performanceTime = (timestamp: string) => date.format(new Date(timestamp));
export const count = new Intl.NumberFormat("ko-KR");
