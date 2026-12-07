let scenarioTime: number | undefined;
let advanceForRetry: ((time: number) => void) | undefined;
const listeners = new Set<() => void>();
const pending = new Map<() => void, number>();

export function currentTime() {
  return scenarioTime ?? Date.now();
}

export function setScenarioTime(time: number) {
  if (!Number.isFinite(time) || (scenarioTime !== undefined && time <= scenarioTime)) return;
  scenarioTime = time;
  for (const listener of listeners) listener();
  for (const [callback, due] of [...pending]) {
    if (due <= time && pending.delete(callback)) callback();
  }
}

function onScenarioTimeChange(listener: () => void) {
  listeners.add(listener);
  return () => { listeners.delete(listener); };
}

export function setScenarioRetryDriver(driver?: (time: number) => void) {
  advanceForRetry = driver;
}

export function schedule(callback: () => void, milliseconds: number) {
  if (scenarioTime === undefined) {
    const timer = window.setTimeout(callback, milliseconds);
    return () => window.clearTimeout(timer);
  }
  const task = () => callback();
  const due = scenarioTime + milliseconds;
  pending.set(task, due);
  const driver = advanceForRetry;
  const auto = driver ? window.setTimeout(() => {
    if (pending.has(task)) driver(due);
  }, 0) : undefined;
  return () => {
    if (auto !== undefined) window.clearTimeout(auto);
    pending.delete(task);
  };
}

export function tick(callback: () => void, milliseconds: number) {
  if (scenarioTime !== undefined) return onScenarioTimeChange(callback);
  const timer = window.setInterval(callback, milliseconds);
  return () => window.clearInterval(timer);
}
