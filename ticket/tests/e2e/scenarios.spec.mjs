import { expect, test } from "playwright/test";

async function startScenario(page, scenario) {
  await page.goto("/scenarios");
  await page.getByLabel("검증할 시나리오").selectOption(scenario);
  await page.getByRole("button", { name: "새 검증 시작" }).click();
  await page.waitForURL(/\brun=[a-f0-9-]+/);
}

function enterQueue(page) {
  return page.getByRole("button", { name: "대기열 입장" }).click();
}

function seat(page, id, status) {
  return page.getByRole("button", { name: `${id} ${status}`, exact: true });
}

function pay(page) {
  return page.getByRole("button", { name: "모의 결제", exact: true });
}

test("입장권이 만료된 뒤에도 유효한 홀드로 결제할 수 있다", async ({ page }) => {
  await test.step("Given 검증용 공연에 입장해 A1을 홀드했다", async () => {
    await startScenario(page, "admission-expiry");
    await enterQueue(page);
    await seat(page, "A1", "선택 가능").click();
  });
  await test.step("When 좌석 열람 시간이 끝난다", async () => {
    await expect(page.getByText(/좌석 열람 시간이 끝났어요/)).toBeVisible();
  });
  await test.step("Then 새 좌석은 선택할 수 없고 A1 결제는 확정된다", async () => {
    await expect(seat(page, "A2", "선택 가능")).toBeDisabled();
    await pay(page).click();
    await expect(page.getByRole("heading", { name: "예매 확정" })).toBeVisible();
  });
});

test("결제 전에 새로고침하면 기존 홀드가 복원된다", async ({ page }) => {
  const expiry = await test.step("Given A1을 홀드하고 만료 시각을 확인한다", async () => {
    await startScenario(page, "hold-resume");
    await enterQueue(page);
    await seat(page, "A1", "선택 가능").click();
    const clock = page.getByRole("complementary", { name: "선택한 좌석과 결제" }).locator("time");
    return clock.getAttribute("datetime");
  });
  await test.step("When 같은 탭을 새로고침하고 예매를 이어간다", async () => {
    await page.reload();
    await page.getByRole("button", { name: "예매 이어가기" }).click();
  });
  await test.step("Then 홀드한 좌석과 만료 시각이 같다", async () => {
    expect(expiry).toBeTruthy();
    await expect(seat(page, "A1", "내가 홀드한 좌석")).toBeDisabled();
    await expect(page.getByRole("complementary", { name: "선택한 좌석과 결제" }).locator("time")).toHaveAttribute("datetime", expiry);
  });
});

test("한 번 입장하면 같은 사용자의 대기 번호 재사용을 자동으로 확인한다", async ({ page }) => {
  await test.step("Given 같은 사용자로 대기 번호를 검증한다", async () => {
    await startScenario(page, "same-user-queue");
  });
  await test.step("When 사용자가 대기열에 입장한다", async () => {
    await enterQueue(page);
  });
  await test.step("Then 첫 요청과 자동 재요청의 대기 번호가 같다", async () => {
    await expect(page.getByText("같은 사용자의 대기 번호: 첫 요청 1번, 재요청 1번. 같은 번호입니다.", { exact: true })).toBeVisible();
    expect(page.context().pages()).toHaveLength(1);
  });
});

test("예매가 확정되면 다른 사용자의 좌석 조회에 판매 완료가 표시된다", async ({ page }) => {
  await test.step("Given 첫 번째 사용자가 A1 예매를 확정했다", async () => {
    await startScenario(page, "sold-seat");
    await enterQueue(page);
    await seat(page, "A1", "선택 가능").click();
    await pay(page).click();
    await expect(page.getByRole("heading", { name: "예매 확정" })).toBeVisible();
  });
  await test.step("Then 자동으로 다른 사용자의 좌석 조회 결과에서 판매 상태를 보여 준다", async () => {
    await expect(page.getByText("다른 사용자의 좌석 조회: A1 판매 완료", { exact: true })).toBeVisible();
    expect(page.context().pages()).toHaveLength(1);
  });
});

test("공연 목록 조회가 실패해도 다시 불러올 수 있다", async ({ page }) => {
  await test.step("Given 첫 공연 목록 조회가 실패했다", async () => {
    await startScenario(page, "list-retry");
    await expect(page.getByRole("alert")).toContainText("공연 목록을 불러오지 못했어요.");
  });
  await test.step("When 다시 불러오기를 누른다", async () => {
    await page.getByRole("button", { name: "다시 불러오기" }).click();
  });
  await test.step("Then 오류가 사라지고 공연 목록이 나온다", async () => {
    await expect(page.getByRole("alert")).toHaveCount(0);
    await expect(page.getByRole("heading", { name: "검증용 공연" })).toBeVisible();
  });
});

test("대기열 429 뒤 Retry-After에 맞춰 자동 재조회한다", async ({ page }) => {
  const statuses = [];
  await test.step("Given 첫 순번 조회에 속도 제한이 걸리게 한다", async () => {
    await startScenario(page, "queue-rate-limit");
    page.on("response", (reply) => { if (reply.url().endsWith("/queue/me")) statuses.push(reply.status()); });
  });
  await test.step("When 대기열에 입장해 429를 받는다", async () => {
    await enterQueue(page);
  });
  await test.step("Then 순번을 자동으로 다시 조회한 뒤 좌석맵이 열린다", async () => {
    await expect(seat(page, "A1", "선택 가능")).toBeEnabled();
    expect(statuses).toEqual([429, 200]);
    await expect(page.getByText("첫 순번 조회 429 · Retry-After 3초 · 재조회 200", { exact: true })).toBeVisible();
  });
});

test("홀드 만료 후 결제가 도착하면 환불 필요 안내가 표시된다", async ({ page }) => {
  await test.step("Given 검증용 공연에 입장해 A1을 홀드했다", async () => {
    await startScenario(page, "late-payment");
    await enterQueue(page);
    await seat(page, "A1", "선택 가능").click();
  });
  await test.step("When 모의 결제를 누르고 홀드 만료 뒤에 결과를 받는다", async () => {
    await pay(page).click();
  });
  await test.step("Then 환불 필요를 안내하고 그 좌석을 다시 선택할 수 있다", async () => {
    await expect(page.getByRole("alert")).toContainText("환불이 필요한 결제예요.");
    await expect(page.getByRole("heading", { name: "예매 확정" })).toHaveCount(0);
    await expect(page.getByText("다른 사용자의 좌석 조회: A1 선택 가능", { exact: true })).toBeVisible();
  });
});

const concurrencyCases = [
  { mode: "parallel", title: "서로 다른 좌석을 결제한 사용자 5명 모두 확정된다", confirmed: 5, refunded: 0 },
  { mode: "same-seat", title: "같은 좌석에 경합한 5명 중 한 명만 확정된다", confirmed: 1, refunded: 0 },
  { mode: "replay", title: "결제와 콜백을 20번 재전송해도 예매는 한 건이다", confirmed: 1, refunded: 0 },
  { mode: "replacement", title: "만료 정각에 새 홀드를 만든 사용자만 확정된다", confirmed: 1, refunded: 1 },
];

for (const { mode, title, confirmed, refunded } of concurrencyCases) {
  test(title, async ({ page }) => {
    await test.step("Given 동시 결제의 경합 유형을 선택한다", async () => {
      await startScenario(page, "concurrent-payment");
      await page.getByLabel("경합 유형").selectOption(mode);
    });
    await test.step("When 동시 결제 요청을 한 번 눌러 홀드부터 콜백까지 실행한다", async () => {
      await page.getByRole("button", { name: "동시 결제 요청" }).click();
    });
    await test.step("Then 사용자별 응답과 가상 서버의 확정 기록 및 판매 좌석이 일치한다", async () => {
      await expect(page.getByText("정합성 검증 통과", { exact: true })).toBeVisible();
      await expect(page.getByText(`확정 ${confirmed}건`, { exact: true })).toBeVisible();
      await expect(page.getByText(`환불 필요 ${refunded}건`, { exact: true })).toBeVisible();
      await expect(page.getByText(`판매 좌석 ${confirmed}석`, { exact: true })).toBeVisible();
      await expect(page.getByLabel(/시작 시각|이동할 시각/)).toHaveCount(0);
      if (mode === "same-seat") await expect(page.getByRole("cell", { name: "409", exact: true })).toHaveCount(4);
      if (mode === "replay") {
        await expect(page.getByRole("cell", { name: "202 × 20", exact: true })).toBeVisible();
        await expect(page.getByRole("cell", { name: "200 × 20", exact: true })).toBeVisible();
      }
      if (mode === "replacement") {
        await expect(page.getByRole("row", { name: /buyer-1/ })).toContainText("REFUND_REQUIRED");
        await expect(page.getByRole("row", { name: /buyer-2/ })).toContainText("CONFIRMED");
      }
    });
  });
}
