import { randomUUID } from "node:crypto";
import { execFileSync } from "node:child_process";
import { readFile } from "node:fs/promises";
import { dirname, extname, resolve, sep } from "node:path";
import { fileURLToPath } from "node:url";
import { expect, test } from "playwright/test";

const root = resolve(dirname(fileURLToPath(import.meta.url)), "../..");
const live = Boolean(process.env.TICKET_E2E_BASE_URL);
const dist = resolve(root, process.env.TICKET_E2E_DIST || "frontend/dist");
const indexFile = resolve(dist, "index.html");
const holdRoute = /\/seats\/A1\/holds(?:\?[^#]*)?$/;
const confirmRoute = /\/holds\/[^/]+\/confirm(?:\?[^#]*)?$/;
const callbackRoute = /\/api\/mock-payments\/[^/]+\/callback$/;
const conflict = "방금 다른 분이 선택했어요";

test("프런트엔드 빌드에 앱 진입점과 JavaScript 번들이 포함된다", async () => {
  await test.step("Given 로컬 프런트엔드 빌드를 검사한다", () => {
    test.skip(live, "실서비스 테스트는 실행 중인 프런트엔드를 사용한다");
  });
  const html = await test.step("When 빌드의 진입 페이지를 읽는다", async () => {
    try {
      return await readFile(indexFile, "utf8");
    } catch (error) {
      if (error.code !== "ENOENT") throw error;
    }
  });
  await test.step("Then 앱이 들어갈 요소와 실제 JavaScript 번들이 있다", async () => {
    expect(html, `프런트엔드 빌드에 진입 페이지가 없음 (${indexFile})`).toBeDefined();
    expect(html).toMatch(/id=["']root["']/);
    const asset = html.match(/<script\b[^>]*\bsrc=["']([^"']+\.js)["']/)?.[1];
    expect(asset, "진입 페이지가 JavaScript 번들을 가리켜야 한다").toBeDefined();
    expect((await readFile(resolve(dist, asset.replace(/^\//, "")))).length).toBeGreaterThan(0);
  });
});

test("입장 시간이 끝났거나 예매를 마친 뒤 초기화하면 같은 사용자가 다시 시험할 수 있다", async ({ page }) => {
  test.skip(live, "실제 로컬 시험 회차를 자동으로 바꾸지 않는다");
  let round = 0;
  const performance = () => ({ id: `local-demo-${round}`, title: "초기화 시험 공연", startsAt: "2027-06-05T10:00:00Z", localDemo: true });
  let serve = createMockApi(performance());
  await test.step("Given 현재 사용자의 입장권이 만료된 상태다", async () => {
    await routeFrontend(page.context(), (route, path) => {
      if (path === "/api/local-demo/reset" && route.request().method() === "POST") {
        round++;
        serve = createMockApi(performance());
        return route.fulfill({ status: 200, json: performance() });
      }
      if (round === 0 && path.endsWith("/queue/me")) {
        return route.fulfill({ status: 200, json: {
          ticketNumber: 2, servingNumber: 2, peopleAhead: 0, retryAfterSeconds: 5,
          admissionToken: null, admissionExpiresAt: new Date(Date.now() - 1000).toISOString(),
        } });
      }
      return serve(route, path);
    });
    await page.goto("/?user=u1");
    await page.getByRole("button", { name: "대기열 입장", exact: true }).click();
    await expect(page.getByText("입장 시간이 끝났어요.", { exact: true })).toBeVisible();
  });

  async function resetAndEnter() {
    await page.getByRole("button", { name: "테스트 초기화", exact: true }).click();
    await expect(page.getByText(/테스트가 초기화됐어요/)).toBeVisible();
    await page.getByRole("button", { name: "대기열 입장", exact: true }).click();
    await expect(availableSeat(page)).toBeEnabled();
    expect(new URL(page.url()).searchParams.get("user")).toBe("u1");
  }

  await test.step("When 초기화하고 다시 입장해 같은 좌석을 구매한다", async () => {
    await resetAndEnter();
    await availableSeat(page).click();
    await pay(page).click();
    await expect(page.getByRole("heading", { name: "예매 확정", exact: true })).toBeVisible();
  });
  await test.step("Then 다시 초기화하면 구매한 좌석도 새 회차에서 선택할 수 있다", async () => {
    await resetAndEnter();
    await expect(availableSeat(page)).toHaveAccessibleName("A1 선택 가능");
    expect(round).toBe(2);
  });
});

test("대기열에 입장해 좌석을 홀드하고 모의 결제로 예매를 확정한다", async ({ page }) => {
  await withPerformance(async (performance) => {
    const queuePolls = [];
    await test.step("Given 예매 가능한 공연의 대기열 조회를 기록한다", async () => {
      await routeFrontend(page.context(), createMockApi(performance));
      page.on("request", (request) => {
        if (request.method() === "GET" && new URL(request.url()).pathname === `/concerts/${performance.id}/queue/me`) {
          queuePolls.push(request);
        }
      });
    });
    const [pending, confirmed] = await test.step("When 입장 후 좌석을 선택하고 모의 결제를 요청한다", async () => {
      await openSeatMap(page, performance);
      expect(queuePolls.length).toBeGreaterThanOrEqual(live ? 1 : 2);
      const [held] = await Promise.all([
        page.waitForResponse((response) => holdRoute.test(response.url()) && response.request().method() === "POST"),
        availableSeat(page).click(),
      ]);
      expect(held.status()).toBe(201);
      return Promise.all([
        page.waitForResponse((response) => confirmRoute.test(response.url()) && response.request().method() === "POST"),
        page.waitForResponse((response) => callbackRoute.test(response.url())),
        pay(page).click(),
      ]);
    });
    await test.step("Then 결제 대기를 거쳐 같은 예매가 확정되고 화면에 표시된다", async () => {
      expect(pending.status()).toBe(202);
      expect(confirmed.status()).toBe(200);
      const attempt = await pending.json();
      expect(attempt.status).toBe("PENDING");
      expect(await confirmed.json()).toMatchObject({ id: attempt.id, seatId: "A1", status: "CONFIRMED" });
      await expect(page.getByRole("heading", { name: "예매 확정", exact: true })).toBeVisible();
    });
  });
});

test("두 브라우저가 같은 좌석을 선택하면 한 명만 홀드하고 다른 쪽에는 충돌을 안내한다", async ({ browser }, testInfo) => {
  await withPerformance(async (performance) => {
    const api = createMockApi(performance);
    const contexts = await Promise.all([0, 1].map(() => browser.newContext({ baseURL: testInfo.project.use.baseURL })));
    try {
      await Promise.all(contexts.map((context) => routeFrontend(context, api)));
      const pages = await Promise.all(contexts.map((context) => context.newPage()));
      const actors = pages.map(() => `web-user-${randomUUID()}`);
      const seatReads = pages.map(() => []);
      const conflictTimes = pages.map(() => null);
      for (const [index, page] of pages.entries()) {
        page.on("request", (request) => {
          if (request.method() === "GET" && new URL(request.url()).pathname.endsWith(`/${performance.id}/seats`)) {
            seatReads[index].push(Date.now());
          }
        });
        page.on("response", (response) => {
          if (response.status() === 409 && holdRoute.test(response.url())) conflictTimes[index] = Date.now();
        });
      }
      const initialReads = await test.step("Given 두 사용자가 같은 공연의 좌석맵을 열었다", async () => {
        await Promise.all(pages.map((page, index) => openSeatMap(page, performance, actors[index])));
        const reads = seatReads.map((requests) => requests.length);
        expect(reads.every((count) => count > 0)).toBe(true);
        return reads;
      });

      const users = [];
      let release;
      const bothReady = new Promise((resolve) => { release = resolve; });
      const timer = setTimeout(release, 5_000);
      try {
        for (const context of contexts) {
          await context.route(holdRoute, async (route) => {
            if (route.request().method() === "POST") {
              users.push(route.request().headers()["x-user-id"]);
              if (users.length >= 2) release();
              await bothReady;
            }
            await route.fallback();
          });
        }
        await test.step("When 두 사용자가 같은 좌석을 동시에 선택한다", async () => {
          await Promise.all(pages.map((page) => availableSeat(page).click()));
          await expect.poll(() => users.length).toBe(2);
          expect([...users].sort()).toEqual([...actors].sort());
        });
        await test.step("Then 한 명만 결제할 수 있고 다른 화면에는 안내가 표시되고 좌석맵이 갱신된다", async () => {
          await expect.poll(async () => ({
            winners: (await Promise.all(pages.map(async (page) => await pay(page).isVisible() && await pay(page).isEnabled()))).filter(Boolean).length,
            conflicts: (await Promise.all(pages.map((page) => page.getByText(conflict, { exact: true }).isVisible()))).filter(Boolean).length,
          })).toEqual({ winners: 1, conflicts: 1 });
          const loser = (await Promise.all(pages.map((page) => page.getByText(conflict, { exact: true }).isVisible())))
            .findIndex(Boolean);
          expect(conflictTimes[loser]).not.toBeNull();
          await expect.poll(() => seatReads[loser].slice(initialReads[loser]).some((requestedAt) =>
            requestedAt >= conflictTimes[loser] && requestedAt - conflictTimes[loser] < 1_500,
          ), { timeout: 1_500 }).toBe(true);
        });
      } finally {
        clearTimeout(timer);
        release();
      }
    } finally {
      await Promise.all(contexts.map((context) => context.close()));
    }
  });
});

test("좌석을 연타해도 홀드 요청을 한 번만 보낸다", async ({ page }) => {
  await withPerformance(async (performance) => {
    let attempts = 0;
    await test.step("Given 좌석맵을 열고 홀드 응답을 지연시킨다", async () => {
      await routeFrontend(page.context(), createMockApi(performance));
      await openSeatMap(page, performance);
      await page.route(holdRoute, async (route) => {
        if (route.request().method() === "POST") {
          attempts++;
          await new Promise((resolve) => setTimeout(resolve, 300));
        }
        await route.fallback();
      });
    });
    await test.step("When 같은 좌석을 연달아 두 번 누른다", async () => {
      await availableSeat(page).evaluate((button) => {
        button.click();
        button.click();
      });
    });
    await test.step("Then 홀드 요청이 한 번 전송되고 결제 버튼이 활성화된다", async () => {
      await expect(pay(page)).toBeEnabled();
      expect(attempts).toBe(1);
    });
  });
});

test("결제 응답이 유실되고 새로고침해도 기존 결제 시도와 멱등 키를 재사용한다", async ({ page }) => {
  await withPerformance(async (performance) => {
    let acceptedBookingId;
    const attempts = [];
    await test.step("Given 좌석을 홀드하고 최초 결제 응답을 유실시키도록 준비한다", async () => {
      await routeFrontend(page.context(), createMockApi(performance, {
        onLostConfirm: (booking) => { acceptedBookingId = booking.id; },
      }));
      await openSeatMap(page, performance);
      await availableSeat(page).click();
      if (live) {
        let intercepted = 0;
        await page.route(confirmRoute, async (route) => {
          if (route.request().method() !== "POST" || ++intercepted !== 1) return route.fallback();
          const accepted = await route.fetch();
          expect(accepted.status()).toBe(202);
          acceptedBookingId = (await accepted.json()).id;
          return route.fulfill({ status: 503, json: { status: 503, detail: "Confirmation response temporarily unavailable" } });
        });
      }
      page.on("request", (request) => {
        if (request.method() === "POST" && confirmRoute.test(request.url())) {
          attempts.push({ path: new URL(request.url()).pathname, key: request.headers()["idempotency-key"] });
        }
      });
    });
    const [confirmed] = await test.step("When 결제 응답을 받지 못해 새로고침하고 다시 결제한다", async () => {
      await Promise.all([
        page.waitForResponse((response) => confirmRoute.test(response.url()) && response.status() === 503),
        pay(page).click(),
      ]);
      await expect(pay(page)).toBeEnabled();
      expect(acceptedBookingId).toBeTruthy();
      await page.reload();
      await performanceArticle(page, performance).getByRole("button", { name: "예매 이어가기", exact: true }).click();
      await expect(pay(page)).toBeEnabled();
      expect(attempts).toHaveLength(1);

      return Promise.all([
        page.waitForResponse((response) => callbackRoute.test(response.url())),
        pay(page).click(),
      ]);
    });
    await test.step("Then 최초 결제와 같은 멱등 키를 사용하고 같은 예매가 확정된다", async () => {
      expect(confirmed.status()).toBe(200);
      expect(await confirmed.json()).toMatchObject({ id: acceptedBookingId, seatId: "A1", status: "CONFIRMED" });
      await expect(page.getByRole("heading", { name: "예매 확정", exact: true })).toBeVisible();
      expect(attempts).toHaveLength(2);
      expect(attempts[0].key).toBeTruthy();
      expect(attempts[1]).toEqual(attempts[0]);
    });
  });
});

test("결제 실패를 안내하고 같은 홀드로 새 결제를 확정할 수 있다", async ({ page }) => {
  await withPerformance(async (performance) => {
    const attempts = [];
    await test.step("Given 좌석을 홀드하고 모의 결제사가 첫 결제에 실패를 응답하게 한다", async () => {
      await routeFrontend(page.context(), createMockApi(performance));
      await page.route(callbackRoute, (route) => route.fallback({ postData: '{"outcome":"FAILURE"}' }), { times: 1 });
      page.on("request", (request) => {
        if (request.method() === "POST" && confirmRoute.test(request.url())) {
          attempts.push({ url: request.url(), key: request.headers()["idempotency-key"] });
        }
      });
      await openSeatMap(page, performance);
      await availableSeat(page).click();
    });

    const failedAttempt = await test.step("When 첫 결제를 요청한다", async () => {
      const [failed] = await Promise.all([
        page.waitForResponse((response) => callbackRoute.test(response.url())),
        pay(page).click(),
      ]);
      expect(failed.status()).toBe(200);
      const attempt = await failed.json();
      expect(attempt).toMatchObject({ seatId: "A1", status: "FAILED" });
      return attempt;
    });

    await test.step("Then 실패 안내가 표시되고 같은 홀드로 다시 결제할 수 있다", async () => {
      await expect(page.getByRole("alert")).toHaveText("결제에 실패했어요. 홀드가 끝나기 전에 다시 결제할 수 있어요.");
      await expect(pay(page)).toBeEnabled();
      const [confirmed] = await Promise.all([
        page.waitForResponse((response) => callbackRoute.test(response.url())),
        pay(page).click(),
      ]);
      expect(confirmed.status()).toBe(200);
      const attempt = await confirmed.json();
      expect(attempt).toMatchObject({ seatId: "A1", status: "CONFIRMED" });
      expect(attempt.id).not.toBe(failedAttempt.id);
      await expect(page.getByRole("heading", { name: "예매 확정", exact: true })).toBeVisible();
      expect(attempts).toHaveLength(2);
      expect(attempts[1].url).toBe(attempts[0].url);
      expect(attempts[0].key).toBeTruthy();
      expect(attempts[1].key).toBeTruthy();
      expect(attempts[1].key).not.toBe(attempts[0].key);
    });
  });
});

async function openSeatMap(page, performance, actor = `web-user-${randomUUID()}`) {
  await page.goto(`/?user=${encodeURIComponent(actor)}`);
  const card = performanceArticle(page, performance);
  await expect(card).toBeVisible();
  await card.getByRole("button", { name: "대기열 입장", exact: true }).click();
  await expect(availableSeat(page)).toBeEnabled();
}

function performanceArticle(page, performance) {
  return page.getByRole("article").filter({
    has: page.getByRole("heading", { name: performance.title, exact: true }),
  });
}

function availableSeat(page) {
  return page.getByRole("button", { name: /^A1\b/ });
}

function pay(page) {
  return page.getByRole("button", { name: "모의 결제", exact: true });
}

async function withPerformance(run) {
  const performance = live
    ? { id: `web-it-${randomUUID()}`, title: "브라우저 테스트 공연", startsAt: "2027-06-05T10:00:00Z" }
    : { id: "p1", title: "한여름 밤의 꿈", startsAt: "2027-06-05T10:00:00Z" };
  if (!live) return run(performance);
  const id = performance.id;
  postgres(`
    BEGIN;
    INSERT INTO performances (id, title, starts_at) VALUES ('${id}', '${performance.title}', '${performance.startsAt}');
    INSERT INTO seats (performance_id, id, row_label, seat_number) VALUES ('${id}', 'A1', 'A', 1);
    COMMIT;
  `);
  try {
    return await run(performance);
  } finally {
    try {
      postgres(`
        BEGIN;
        DELETE FROM booking_idempotency_keys WHERE performance_id = '${id}';
        DELETE FROM payment_attempts WHERE performance_id = '${id}';
        DELETE FROM bookings WHERE performance_id = '${id}';
        DELETE FROM seats WHERE performance_id = '${id}';
        DELETE FROM performances WHERE id = '${id}';
        COMMIT;
      `);
    } finally {
      const key = Buffer.from(id).toString("base64url");
      const seat = Buffer.from("A1").toString("base64url");
      const keys = ["state", "members", "expires", "issued"].map((suffix) => `ticket:admission:{${key}}:${suffix}`);
      execFileSync("docker", ["compose", "exec", "-T", "redis", "redis-cli", "-e", "DEL", ...keys,
        `ticket:seat-map:{${key}}:generation`, `ticket:seat-map:{${key}}:entries`, `ticket:seat-reservation:${key}:${seat}`],
        { cwd: root, timeout: 20_000 });
    }
  }
}

function postgres(sql) {
  execFileSync("docker", ["compose", "exec", "-T", "postgres", "psql", "-XqAt", "-v", "ON_ERROR_STOP=1", "-U", "ticket", "-d", "ticket"],
    { cwd: root, input: sql, timeout: 20_000, encoding: "utf8" });
}

async function routeFrontend(context, serveApi) {
  if (live) return;
  await context.route("**/*", async (route) => {
    const url = new URL(route.request().url());
    if (/^\/(?:api\/|concerts\/[^/]+\/(?:queue|seats)\b)/.test(url.pathname)) {
      return serveApi(route, url.pathname);
    }
    if (url.origin !== "http://ticket.test") return route.abort();
    const file = resolve(dist, `.${decodeURIComponent(url.pathname)}`);
    if (file !== dist && !file.startsWith(dist + sep)) return route.fulfill({ status: 404 });
    const asset = extname(file) ? file : indexFile;
    try {
      await route.fulfill({ path: asset });
    } catch (error) {
      if (error.code !== "ENOENT") throw error;
      await route.fulfill({ status: 404, contentType: "text/plain", body: "Frontend build not present" });
    }
  });
}

function createMockApi(performance, { onLostConfirm } = {}) {
  const tickets = new Map();
  const polls = new Map();
  const attemptsByKey = new Map();
  let hold;
  let booking;
  return async (route, path) => {
    const inbound = route.request();
    const actor = inbound.headers()["x-user-id"];
    const admission = inbound.headers()["x-admission-token"];
    const method = inbound.method();
    const reply = (status, json, headers) => route.fulfill({ status, json, headers });
    const reject = (status, detail) => reply(status, { status, detail });

    if (method === "GET" && path === "/api/performances") return reply(200, [performance]);
    if (path === `/concerts/${performance.id}/queue` && method === "POST" && actor) {
      if (!tickets.has(actor)) tickets.set(actor, tickets.size + 1);
      return reply(200, { ticketNumber: tickets.get(actor) });
    }
    if (path === `/concerts/${performance.id}/queue/me` && method === "GET" && tickets.has(actor)) {
      const ticketNumber = tickets.get(actor);
      const count = (polls.get(actor) || 0) + 1;
      polls.set(actor, count);
      const ready = count >= 2;
      return reply(200, {
        ticketNumber, servingNumber: ready ? ticketNumber : 0, peopleAhead: ready ? 0 : ticketNumber - 1,
        retryAfterSeconds: 1, admissionToken: ready ? `admit-${actor}` : null,
        admissionExpiresAt: ready ? new Date(Date.now() + 120_000).toISOString() : null,
      }, { "Retry-After": "1" });
    }
    const validAdmission = Boolean(actor && tickets.has(actor) && admission === `admit-${actor}`);
    if (method === "GET" && path.endsWith("/seats")) {
      if (!validAdmission) return reject(403, "A valid admission token is required");
      const status = booking?.status === "CONFIRMED" ? "SOLD" : hold ? "HELD" : "AVAILABLE";
      return reply(200, { performanceId: performance.id, seats: [{ id: "A1", row: "A", number: 1, status }] });
    }
    if (method === "POST" && holdRoute.test(path)) {
      if (!validAdmission) return reject(403, "A valid admission token is required");
      if (hold) return hold.actor === actor ? reply(200, hold.payload) : reject(409, "Seat is held by another user");
      const payload = { id: randomUUID(), performanceId: performance.id, seatId: "A1", expiresAt: new Date(Date.now() + 300_000).toISOString() };
      hold = { actor, payload };
      return reply(201, payload);
    }
    if (method === "POST" && path.endsWith(`/holds/${hold?.payload.id}/confirm`)) {
      const key = inbound.headers()["idempotency-key"];
      if (actor !== hold.actor || !key) return reject(400, "Missing booking credentials");
      const originalResponse = attemptsByKey.get(key);
      if (originalResponse) return reply(202, originalResponse);
      if (booking?.status === "CONFIRMED") return reply(200, booking);
      if (booking?.status !== "PENDING") {
        booking = { id: randomUUID(), performanceId: performance.id, seatId: "A1", status: "PENDING", confirmedAt: null };
      }
      attemptsByKey.set(key, booking);
      if (onLostConfirm) {
        onLostConfirm(booking);
        return reject(503, "Confirmation response temporarily unavailable");
      }
      return reply(202, booking);
    }
    if (method === "POST" && path === `/api/mock-payments/${booking?.id}/callback`) {
      const outcome = inbound.postDataJSON()?.outcome;
      if (booking.status === "PENDING") {
        if (outcome === "SUCCESS") booking = { ...booking, status: "CONFIRMED", confirmedAt: new Date().toISOString() };
        else if (outcome === "FAILURE") booking = { ...booking, status: "FAILED" };
        else return reject(400, "Unknown payment outcome");
      }
      return reply(200, booking);
    }
    return reject(404, `No mocked endpoint for ${method} ${path}`);
  };
}
