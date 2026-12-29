import { test, expect } from '@playwright/test';

const origin = 'http://127.0.0.1:14174';
test.use({ launchOptions: { executablePath: process.env.CHROMIUM_PATH } });
test.setTimeout(90000);

async function login(page, account) {
  await page.goto(origin + '/login');
  await page.getByPlaceholder('이메일을 입력해주세요.').fill(account + '@example.invalid');
  await page.getByPlaceholder('비밀번호를 입력해주세요.').fill('BookingTest2026!');
  const [response] = await Promise.all([
    page.waitForResponse(r => r.url().endsWith('/auth/login') && r.request().method() === 'POST'),
    page.locator('form button[type="submit"]').click(),
  ]);
  expect(response.status()).toBe(200);
  await page.waitForURL(origin + '/');
  return (await response.json()).data.accessToken;
}

const confirm = page => page.getByRole('button', { name: /예약 확정/ });
async function submit(page) {
  const [response] = await Promise.all([
    page.waitForResponse(r => r.url().endsWith('/space-reservations') && r.request().method() === 'POST'),
    confirm(page).click(),
  ]);
  return response;
}

test('two tenants contest a recommended slot, then the other tenant books it after cancellation', async ({ browser }) => {
  const pages = await Promise.all([browser.newPage(), browser.newPage()]);
  try {
    const tokens = await Promise.all(pages.map((page, i) => login(page, ['booking-a', 'booking-b'][i])));
    const date = new Intl.DateTimeFormat('en-CA', {
      timeZone: 'Asia/Seoul', year: 'numeric', month: '2-digit', day: '2-digit',
    }).format(new Date(Date.now() + 7 * 86400000));
    const request = { buildingId: 1, spaceId: 1, srStartAt: date + 'T10:00', srEndAt: date + 'T12:00' };
    const requestId = 'booking-recommendation-e2e';
    const recommendation = await pages[0].request.post(origin + '/api/ai/common-space/recommend', {
      headers: { Authorization: 'Bearer ' + tokens[0], 'X-Request-ID': requestId }, data: request,
    });
    expect(recommendation.status()).toBe(200);
    expect(recommendation.headers()['x-request-id']).toBe(requestId);
    const [slot] = (await recommendation.json()).data.metadata.recommendations;
    expect(slot).toMatchObject({ space_id: 1, building_id: 1, start_at: request.srStartAt, end_at: request.srEndAt });
    const query = new URLSearchParams({
      buildingId: slot.building_id, spaceId: slot.space_id, startAt: slot.start_at, endAt: slot.end_at,
    });
    const bookingUrl = origin + '/reservations/space/create?' + query;
    async function openRecommendation(page, navigate) {
      // A cold timetable lookup can still be running after the page has loaded.
      const timetable = page.waitForResponse(response => {
        const url = new URL(response.url());
        return response.request().method() === 'GET' && url.pathname === '/api/space-reservations/spaces'
          && url.searchParams.get('buildingId') === String(slot.building_id) && url.searchParams.get('date') === date;
      }, { timeout: 30000 });
      const [response] = await Promise.all([timetable, navigate()]);
      expect(response.status()).toBe(200);
      await response.finished();
      await expect(page.getByText(/AI 추천 시간 자동 선택/)).toBeVisible();
      await expect(confirm(page)).toBeEnabled();
    }
    await Promise.all(pages.map(page => openRecommendation(page, () => page.goto(bookingUrl))));
    const responses = await Promise.all(pages.map(submit));
    expect(responses.map(r => r.status()).sort()).toEqual([200, 409]);
    const winnerIndex = responses.findIndex(r => r.ok());
    const previous = (await responses[winnerIndex].json()).data;
    expect(previous.reservationId).toEqual(expect.any(Number));
    expect(previous.srStartAt.slice(0, 16)).toBe(slot.start_at);
    expect(previous.spaceId).toBe(slot.space_id);
    const winner = pages[winnerIndex];
    const loser = pages[1 - winnerIndex];
    expect((await responses[1 - winnerIndex].json()).errorCode).toBe('SPACE_RSV_409');
    await expect(loser.getByText(/이미 예약된 시간대/)).toBeVisible();
    await expect(loser.getByRole('button', { name: /12:00.*14:00/ })).toBeVisible();
    await expect(loser.getByRole('button', { name: /10:00.*12:00/ })).toHaveCount(0);
    await expect(confirm(loser)).toBeDisabled();
    const nextSlot = loser.getByRole('group', { name: '예약 가능 시간' }).getByRole('button').first();
    await expect(nextSlot).toBeFocused();
    await expect(nextSlot).toHaveAttribute('aria-pressed', 'false');
    await loser.keyboard.press('Space');
    await expect(confirm(loser)).toBeEnabled();
    await expect(loser.getByText(/이미 예약된 시간대/)).toHaveCount(0);

    await winner.goto(origin + '/reservations/space/list');
    winner.on('dialog', dialog => dialog.accept());
    const cancelUrl = origin + '/api/space-reservations/cancel/' + previous.reservationId;
    let deliverResponse;
    const delayedResponse = new Promise(resolve => { deliverResponse = resolve; });
    await winner.route(cancelUrl, async route => {
      const response = await route.fetch();
      await delayedResponse;
      await route.fulfill({ response });
    }, { times: 1 });

    const cancellation = winner.waitForResponse(r => r.url() === cancelUrl && r.request().method() === 'PUT');
    try {
      const cancel = winner.getByRole('button', { name: '예약 취소' });
      await cancel.focus();
      await winner.keyboard.press('Enter');
      await expect(winner.getByRole('button', { name: '취소 중…' })).toBeDisabled();
      const retry = await winner.request.put(cancelUrl, {
        headers: { Authorization: 'Bearer ' + tokens[winnerIndex] },
      });
      expect(retry.status()).toBe(200);
      expect((await retry.json()).data.srSt).toBe('cancelled');
    } finally {
      deliverResponse();
    }
    expect((await cancellation).status()).toBe(200);
    await expect(winner.getByText('취소됨', { exact: true })).toBeVisible();
    await expect(winner.getByRole('group', { name: /취소됨/ })).toBeFocused();
    await openRecommendation(loser, () => loser.reload());
    const rebooking = await submit(loser);
    expect(rebooking.status()).toBe(200);
    const current = (await rebooking.json()).data;
    expect(current.reservationId).toEqual(expect.any(Number));
    expect(current.reservationId).not.toBe(previous.reservationId);
    expect(current.srStartAt).toBe(previous.srStartAt);
    expect(current.spaceId).toBe(previous.spaceId);
  } finally {
    await Promise.all(pages.map(page => page.context().close()));
  }
});

function shiftDate(isoDate, days) {
  const day = new Date(isoDate + 'T00:00:00Z');
  day.setUTCDate(day.getUTCDate() + days);
  return day.toISOString().slice(0, 10);
}

test('availability, booking and AI follow both inclusive contract boundaries', async ({ page }) => {
  const token = await login(page, 'booking-dates');
  const headers = { Authorization: 'Bearer ' + token };
  const contracts = await page.request.get(origin + '/api/contracts/me', { headers });
  expect(contracts.ok()).toBeTruthy();
  const [contract] = (await contracts.json()).data;
  const { buildingId, contractStart, contractEnd } = contract;
  const cases = [
    [shiftDate(contractStart, -1), false], [contractStart, true],
    [contractEnd, true], [shiftDate(contractEnd, 1), false],
  ];
  for (const [date, eligible] of cases) {
    await test.step(date, async () => {
      const evening = date === contractEnd;
      const data = { buildingId, spaceId: 1,
        srStartAt: date + (evening ? 'T18:00' : 'T10:00'),
        srEndAt: date + (evening ? 'T20:00' : 'T12:00') };
      const ai = await page.request.post(origin + '/api/ai/common-space/recommend', { headers, data });
      expect(ai.status()).toBe(200);
      const { recommendations } = (await ai.json()).data.metadata;
      const query = new URLSearchParams({ buildingId, spaceId: 1, startAt: data.srStartAt, endAt: data.srEndAt });
      const [availability] = await Promise.all([
        page.waitForResponse(r => r.url().includes('/space-reservations/spaces?') &&
          new URL(r.url()).searchParams.get('date') === date),
        page.goto(origin + '/reservations/space/create?' + query),
      ]);
      if (eligible) {
        expect(availability.status()).toBe(200);
        expect(recommendations).toContainEqual(expect.objectContaining({ space_id: 1, start_at: data.srStartAt }));
        await expect(page.getByText(/AI 추천 시간 자동 선택/)).toBeVisible();
        expect((await submit(page)).status()).toBe(200);
      } else {
        expect(availability.status()).toBe(403);
        expect((await availability.json()).errorCode).toBe('SPACE_RSV_403_3');
        expect(recommendations).toEqual([]);
        await expect(page.getByText(/선택한 이용일에 해당 건물의 활성 계약/)).toBeVisible();
        await expect(confirm(page)).toBeDisabled();
        const rejected = await page.request.post(origin + '/api/space-reservations',
          { headers, data: { ...data, srNoPeople: 1 } });
        expect(rejected.status()).toBe(403);
        expect((await rejected.json()).errorCode).toBe('SPACE_RSV_403_3');
      }
    });
  }
});

test('starts a new booking and a rebooking on the first covered day of a future contract', async ({ page }) => {
  const token = await login(page, 'booking-dates');
  const contracts = await page.request.get(origin + '/api/contracts/me', {
    headers: { Authorization: 'Bearer ' + token },
  });
  expect(contracts.status()).toBe(200);
  const [{ contractStart, contractEnd }] = (await contracts.json()).data;
  expect(contractStart > seoulDayAfter(0)).toBe(true);

  const requestedDates = new Set();
  let submissions = 0;
  page.on('request', request => {
    const url = new URL(request.url());
    if (url.pathname === '/api/space-reservations/spaces') requestedDates.add(url.searchParams.get('date'));
    if (request.method() === 'POST' && url.pathname === '/api/space-reservations') submissions++;
  });
  const date = page.getByLabel('날짜', { exact: true });
  const space = page.getByLabel('공용공간 선택');
  const times = page.getByRole('group', { name: '예약 가능 시간' });
  async function expectFirstDay() {
    await expect(date).toHaveValue(contractStart);
    await expect(times.locator('button[title^="' + contractStart + 'T14:00"]')).toBeVisible();
    await expect(times.getByRole('button', { pressed: true })).toHaveCount(0);
    await expect(confirm(page)).toBeDisabled();
    expect([...requestedDates]).toEqual([contractStart]);
  }

  await page.goto(origin + '/reservations/space/create');
  await page.getByRole('group', { name: '건물 선택' }).getByRole('button').click();
  await space.selectOption('1');
  await expectFirstDay();
  expect(submissions).toBe(0);

  await date.fill(contractEnd);
  await times.locator('button[title^="' + contractEnd + 'T14:00"]').click();
  const response = await submit(page);
  expect(response.status()).toBe(200);
  const original = (await response.json()).data;
  expect(original.srStartAt).toContain(contractEnd + 'T14:00');
  requestedDates.clear();
  const card = page.getByRole('group', { name: new RegExp('예약 #' + original.reservationId + '(?![0-9])') });
  await card.getByRole('button', { name: '다시 예약', exact: true }).click();
  await expect(space).toHaveValue('1');
  await expectFirstDay();
  expect(submissions).toBe(1);
});

test('enforces booking ownership and administrator permissions', async ({ request }) => {
  const api = origin + '/api';
  const bearer = accessToken => ({ Authorization: 'Bearer ' + accessToken });
  const signIn = async account => {
    const response = await request.post(api + '/auth/login', {
      data: { userEmail: account + '@example.invalid', userPwd: 'BookingTest2026!' },
    });
    expect(response.status()).toBe(200);
    return bearer((await response.json()).data.accessToken);
  };
  const [owner, other, admin] = await Promise.all([
    signIn('booking-chat-other'), signIn('booking-chat'), signIn('booking-admin'),
  ]);

  const date = seoulDayAfter(9);
  const data = { buildingId: 1, spaceId: 1, srStartAt: date + 'T14:00',
    srEndAt: date + 'T16:00', srNoPeople: 1 };
  const booking = await request.post(api + '/space-reservations', { headers: owner, data });
  expect(booking.status()).toBe(200);
  const { reservationId } = (await booking.json()).data;
  const mine = api + '/space-reservations/me';
  const cancel = api + '/space-reservations/cancel/' + reservationId;
  const adminList = api + '/admin/space-reservations';
  const adminBooking = adminList + '/' + reservationId;
  const recommend = api + '/ai/common-space/recommend';
  const availability = api + '/space-reservations/spaces/1?buildingId=1&date=' + date;

  expect((await request.get(mine)).status()).toBe(401);
  expect((await request.post(recommend, { data })).status()).toBe(401);
  const guestToken = await request.post(api + '/auth/guest-token');
  expect(guestToken.status()).toBe(200);
  const guest = { headers: bearer((await guestToken.json()).data.accessToken) };
  expect((await request.get(mine, guest)).status()).toBe(403);
  expect((await request.get(availability, guest)).status()).toBe(403);
  expect((await request.put(cancel, guest)).status()).toBe(403);
  expect((await request.post(recommend, { ...guest, data })).status()).toBe(403);

  const ownerBookings = await request.get(mine, { headers: owner });
  expect(ownerBookings.status()).toBe(200);
  expect((await ownerBookings.json()).data.content).toContainEqual(expect.objectContaining({ reservationId }));
  const otherBookings = await request.get(mine, { headers: other });
  expect(otherBookings.status()).toBe(200);
  expect((await otherBookings.json()).data.content).not.toContainEqual(expect.objectContaining({ reservationId }));
  const denied = await request.put(cancel, { headers: other });
  expect(denied.status()).toBe(403);
  expect((await denied.json()).errorCode).toBe('SPACE_RSV_403');
  expect((await request.get(adminList, { headers: owner })).status()).toBe(403);
  expect((await request.get(adminBooking, { headers: owner })).status()).toBe(403);
  for (const action of ['confirm', 'end', 'cancel']) {
    expect((await request.put(adminBooking + '/' + action, { headers: owner })).status()).toBe(403);
  }

  const detail = await request.get(adminBooking, { headers: admin });
  expect(detail.status()).toBe(200);
  expect((await detail.json()).data.srSt).toBe('requested');
  const confirmed = await request.put(adminBooking + '/confirm', { headers: admin });
  expect(confirmed.status()).toBe(200);
  expect((await confirmed.json()).data.srSt).toBe('confirmed');
  const cancelled = await request.put(cancel, { headers: owner });
  expect(cancelled.status()).toBe(200);
  expect((await cancelled.json()).data.srSt).toBe('cancelled');
});

test('elapsed slots disappear from the booking screen and AI and cannot be created', async ({ page }) => {
  const token = await login(page, 'booking-a');
  const headers = { Authorization: 'Bearer ' + token };
  const today = new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Seoul' }).format(new Date());
  const date = shiftDate(today, -1);
  const data = { buildingId: 1, spaceId: 1, srStartAt: date + 'T10:00', srEndAt: date + 'T12:00' };
  const query = new URLSearchParams({ buildingId: 1, spaceId: 1, startAt: data.srStartAt, endAt: data.srEndAt });
  const [schedule] = await Promise.all([
    page.waitForResponse(r => r.url().includes('/space-reservations/spaces?') &&
      new URL(r.url()).searchParams.get('date') === date),
    page.goto(origin + '/reservations/space/create?' + query),
  ]);
  expect(schedule.status()).toBe(200);
  const spaces = (await schedule.json()).data.content;
  expect(spaces.find(s => s.spaceId === 1).availableSlots).toEqual([]);
  await expect(page.getByText('예약 가능 슬롯 없음')).toBeVisible();
  await expect(confirm(page)).toBeDisabled();
  const ai = await page.request.post(origin + '/api/ai/common-space/recommend', { headers, data });
  expect(ai.status()).toBe(200);
  expect((await ai.json()).data.metadata.recommendations).toEqual([]);
  const booking = await page.request.post(origin + '/api/space-reservations',
    { headers, data: { ...data, srNoPeople: 1 } });
  expect(booking.status()).toBe(409);
  expect((await booking.json()).errorCode).toBe('SPACE_RSV_409_STARTED');
});


async function openBookingForm(page) {
  const token = await login(page, 'booking-dates');
  const contracts = await page.request.get(origin + '/api/contracts/me', {
    headers: { Authorization: 'Bearer ' + token },
  });
  expect(contracts.ok()).toBeTruthy();
  const [contract] = (await contracts.json()).data;
  const date = shiftDate(contract.contractStart, 1);
  const query = new URLSearchParams({ buildingId: 1, spaceId: 1, startAt: date + 'T00:00' });
  await page.goto(origin + '/reservations/space/create?' + query);
  return { date, token };
}

test('shows capacity and prevents oversized bookings and AI recommendations', async ({ page }) => {
  const { date, token } = await openBookingForm(page);
  const size = page.getByRole('spinbutton', { name: /이용 인원.*최대/ });
  const capacity = Number(await size.getAttribute('max'));
  expect(capacity).toBeGreaterThan(0);
  await page.getByRole('button', { name: '08:00~10:00', exact: true }).click();
  await size.fill(String(capacity + 1));
  await expect(page.getByText(`최대 ${capacity}명까지 예약할 수 있습니다.`)).toBeVisible();
  await expect(page.getByRole('button', { name: 'AI 시간 추천' })).toBeDisabled();
  await expect(confirm(page)).toBeDisabled();

  const headers = { Authorization: 'Bearer ' + token };
  const group = { buildingId: 1, spaceId: 1, srNoPeople: capacity + 1 };
  const blocked = await page.request.post(origin + '/api/space-reservations', {
    headers, data: { ...group, srStartAt: date + 'T08:00', srEndAt: date + 'T10:00' },
  });
  expect(blocked.status()).toBe(400);
  expect((await blocked.json()).errorCode).toBe('SPACE_400_2');
  const none = await page.request.post(origin + '/api/ai/common-space/recommend', { headers, data: { ...group, date } });
  expect(none.ok()).toBeTruthy();
  expect((await none.json()).data.metadata.recommendations).toEqual([]);

  await size.fill(String(capacity));
  await expect(confirm(page)).toBeEnabled();
  const [suggestion] = await Promise.all([
    page.waitForResponse(r => r.url().endsWith('/ai/common-space/recommend')),
    page.getByRole('button', { name: 'AI 시간 추천' }).click(),
  ]);
  expect(suggestion.status()).toBe(200);
  const { recommendations } = (await suggestion.json()).data.metadata;
  expect(recommendations).toContainEqual(expect.objectContaining({
    building_id: 1, space_id: 1, start_at: date + 'T08:00', end_at: date + 'T10:00',
  }));
  await page.getByRole('button', { name: /추천 시간 선택 · 08:00~10:00/ }).click();
  const booked = await submit(page);
  expect(booked.status()).toBe(200);
  expect((await booked.json()).data.srNoPeople).toBe(capacity);
});

test('recovers the exact booking after losing the success response and reloading', async ({ page }) => {
  const { date, token } = await openBookingForm(page);
  const path = origin + '/api/space-reservations';
  let first;
  await page.route(path, async route => {
    const response = await route.fetch();
    first = { request: route.request().postDataJSON(), status: response.status(), body: await response.json() };
    await route.abort();
  }, { times: 1 });

  await page.getByRole('button', { name: '18:00~20:00', exact: true }).click();
  await confirm(page).click();
  await expect(page.getByText('예약 결과를 확인하지 못했습니다. 같은 내용으로 다시 신청할 수 있습니다.'))
    .toBeVisible();
  expect(first.status).toBe(200);
  expect(first.request.idempotencyKey).toMatch(/^[0-9a-f]{32}$/);
  expect(first.request.srStartAt).toContain(date + 'T18:00');
  const lookupPath = path + '/requests/' + first.request.idempotencyKey;
  expect((await page.request.get(lookupPath)).status()).toBe(401);
  const anotherTenant = await page.request.post(origin + '/api/auth/login', {
    data: { userEmail: 'booking-a@example.invalid', userPwd: 'BookingTest2026!' },
  });
  expect(anotherTenant.status()).toBe(200);
  const otherToken = (await anotherTenant.json()).data.accessToken;
  const denied = await page.request.get(lookupPath, { headers: { Authorization: 'Bearer ' + otherToken } });
  expect(denied.status()).toBe(404);
  expect(denied.headers()['cache-control']).toContain('no-store');
  expect((await denied.json()).errorCode).toBe('SPACE_RSV_404');

  await page.reload();
  const [recovered] = await Promise.all([
    page.waitForResponse(response => response.url() === lookupPath && response.request().method() === 'GET'),
    page.getByRole('button', { name: '예약 결과 확인' }).click(),
  ]);
  expect(recovered.status()).toBe(200);
  expect(recovered.headers()['cache-control']).toContain('no-store');
  expect((await recovered.json()).data.reservationId).toBe(first.body.data.reservationId);
  await expect(page).toHaveURL(/\/me\?tab=space&sub=list$/);

  const retry = await page.request.post(path, {
    headers: { Authorization: 'Bearer ' + token }, data: first.request,
  });
  expect(retry.status()).toBe(200);
  expect((await retry.json()).data.reservationId).toBe(first.body.data.reservationId);

  const changed = await page.request.post(path, {
    headers: { Authorization: 'Bearer ' + token },
    data: { ...first.request, srNoPeople: 2 },
  });
  expect(changed.status()).toBe(409);
  expect((await changed.json()).errorCode).toBe('SPACE_RSV_409_REQUEST_KEY');
});

const chatQuestion = '우리 건물 공용공간 예약 추천해줘';
const spaceDialog = page => page.getByRole('dialog').filter({
  has: page.getByRole('heading', { name: '🛋️ 공용시설 예약', exact: true }),
});

test('opens the same space from its detail page and dated booking links without submitting', async ({ page }) => {
  await login(page, 'booking-deep');
  let submissions = 0;
  page.on('request', request => {
    if (request.method() === 'POST' && request.url() === origin + '/api/space-reservations') submissions++;
  });
  const building = page.getByRole('group', { name: '건물 선택' }).getByRole('button');
  const space = page.getByLabel('공용공간 선택');
  const date = page.getByLabel('날짜', { exact: true });
  const people = page.getByRole('spinbutton', { name: /이용 인원/ });
  const times = page.getByRole('group', { name: '예약 가능 시간' });

  await page.goto(origin + '/spaces/6000');
  await page.getByRole('button', { name: /공용공간 예약하기/ }).click();
  await page.waitForURL(url => url.pathname === '/me' && url.searchParams.get('tab') === 'space');
  await expect(building).toHaveAttribute('aria-pressed', 'true');
  await expect(space).toHaveValue('6000');
  await expect(times.getByRole('button', { pressed: true })).toHaveCount(0);
  await expect(confirm(page)).toBeDisabled();

  const day = seoulDayAfter(11);
  const query = new URLSearchParams({
    buildingId: 2, spaceId: 6000, srNoPeople: 7, date: day,
    startAt: day + 'T05:00Z', endAt: day + 'T07:00Z',
  });
  for (const path of ['/reservations/space/create?', '/me?tab=space&sub=create&']) {
    await page.goto(origin + path + query);
    await expect(space).toHaveValue('6000');
    await expect(date).toHaveValue(day);
    await expect(people).toHaveValue('7');
    await expect(times.getByRole('button', { name: '14:00~16:00', exact: true })).toHaveAttribute('aria-pressed', 'true');
    await expect(confirm(page)).toBeEnabled();
  }

  await page.getByRole('button', { name: '초기화', exact: true }).click();
  await expect(building).toHaveAttribute('aria-pressed', 'false');
  await page.reload();
  await expect(building).toHaveAttribute('aria-pressed', 'false');
  await expect(space).toHaveValue('');
  await expect(date).toHaveValue(seoulDayAfter(0));
  await expect(people).toHaveValue('1');
  await expect(confirm(page)).toBeDisabled();
  expect(submissions).toBe(0);
});

test('reopens an earlier chat link against its own live timetable even after another reply', async ({ page }) => {
  await login(page, 'booking-deep');
  const day = seoulDayAfter(11);
  const params = new URLSearchParams({
    buildingId: 2, spaceId: 6000, srNoPeople: 7, date: day,
    startAt: day + 'T05:00Z', endAt: day + 'T07:00Z',
  });
  const replies = [
    { answer: '연습실 이용 안내', metadata: { action_buttons: [
      { label: '연습실 시간표', url: '/reservations/space/create?' + params },
    ] } },
    { answer: '다음 공간 안내 building_id: 2 space_id: 6001', metadata: { action_buttons: [
      { label: '전체 시간표', url: '/reservations/space/create' },
    ] } },
  ];
  await page.route('**/api/ai/chat/agent-chatbot', route =>
    route.fulfill({ json: { success: true, data: replies.shift() } }));
  let submissions = 0;
  page.on('request', request => {
    if (request.method() === 'POST' && request.url() === origin + '/api/space-reservations') submissions++;
  });
  await page.getByRole('button', { name: 'AI 챗봇 열기' }).click();
  for (const label of ['연습실 시간표', '전체 시간표']) {
    await page.getByLabel('메시지 입력').fill(label + ' 알려줘');
    await page.getByRole('button', { name: '전송', exact: true }).click();
    await expect(page.getByRole('button', { name: label, exact: true })).toBeVisible();
  }

  const dialog = spaceDialog(page);
  await page.getByRole('button', { name: '연습실 시간표', exact: true }).click();
  await expect(dialog.getByLabel('공용공간 선택')).toHaveValue('6000');
  await expect(dialog.getByLabel('날짜', { exact: true })).toHaveValue(day);
  await expect(dialog.getByRole('spinbutton', { name: /이용 인원/ })).toHaveValue('7');
  await expect(dialog.getByRole('button', { name: '14:00~16:00', exact: true })).toHaveAttribute('aria-pressed', 'true');
  await expect(confirm(dialog)).toBeEnabled();
  expect(submissions).toBe(0);
});

test('opens a real chat recommendation and guides the tenant to a fresh slot if it becomes unavailable', async ({ browser }) => {
  const [tenant, other] = await Promise.all([browser.newPage(), browser.newPage()]);
  try {
    const [, otherToken] = await Promise.all([login(tenant, 'booking-chat'), login(other, 'booking-chat-other')]);
    await tenant.getByRole('button', { name: 'AI 챗봇 열기' }).click();
    const [response] = await Promise.all([
      tenant.waitForResponse(r => r.url().endsWith('/ai/common-space/recommend')),
      tenant.getByRole('button', { name: chatQuestion }).click(),
    ]);
    expect(response.status()).toBe(200);
    const { recommendations } = (await response.json()).data.metadata;
    expect(recommendations.length).toBeGreaterThanOrEqual(2);
    for (const item of recommendations) {
      const label = `${item.space_name} · ${item.start_at.slice(0, 16).replace('T', ' ')}~${item.end_at.slice(11, 16)} 선택`;
      await expect(tenant.getByRole('button', { name: label, exact: true })).toBeVisible();
    }
    const item = recommendations[1];
    const option = tenant.getByRole('button', {
      name: `${item.space_name} · ${item.start_at.slice(0, 16).replace('T', ' ')}~${item.end_at.slice(11, 16)} 선택`,
      exact: true,
    });
    const dialog = spaceDialog(tenant);
    await option.click();
    await expect(dialog.getByLabel('날짜')).toHaveValue(item.start_at.slice(0, 10));
    await expect(dialog.getByText(/AI 추천 시간 자동 선택/)).toBeVisible();
    await expect(confirm(dialog)).toBeEnabled();
    await dialog.getByRole('button', { name: '닫기' }).click();

    const occupied = await other.request.post(origin + '/api/space-reservations', {
      headers: { Authorization: 'Bearer ' + otherToken },
      data: {
        buildingId: item.building_id, spaceId: item.space_id, srStartAt: item.start_at,
        srEndAt: item.end_at, srNoPeople: 1,
      },
    });
    expect(occupied.status()).toBe(200);
    await option.click();
    await expect(dialog.getByText(/추천 시간이 더 이상 예약 가능하지 않습니다/)).toBeVisible();
    await expect(confirm(dialog)).toBeDisabled();
    await expect(dialog.getByRole('button', { name: '08:00~10:00', exact: true })).toHaveCount(0);
    await dialog.getByRole('button', { name: '10:00~12:00', exact: true }).click();

    const booked = await submit(tenant);
    expect(booked.status()).toBe(200);
    expect((await booked.json()).data).toMatchObject({
      buildingId: item.building_id, spaceId: item.space_id, srSt: 'requested',
    });
    const list = tenant.getByRole('dialog').filter({
      has: tenant.getByRole('heading', { name: '📋 공용시설 예약 조회', exact: true }),
    });
    await expect(list.getByText(item.space_name, { exact: true })).toBeVisible();
  } finally {
    await Promise.all([tenant.context().close(), other.context().close()]);
  }
});

const bookingCriteria = page => page.getByRole('form', { name: '공용공간 추천 조건' });

function seoulDayAfter(days) {
  const today = new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Seoul' }).format(new Date());
  return shiftDate(today, days);
}

test('filters chat recommendations by date, party size and evening availability', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  const token = await login(page, 'booking-chat');
  const date = seoulDayAfter(4);
  await page.getByRole('button', { name: 'AI 챗봇 열기' }).click();
  const criteria = bookingCriteria(page);
  await criteria.getByLabel('이용일').fill(date);
  await criteria.getByLabel('이용 인원').fill('16');
  await criteria.getByLabel('희망 시간대').selectOption('evening');
  const [response] = await Promise.all([
    page.waitForResponse(r => r.url().endsWith('/ai/common-space/recommend')),
    criteria.getByRole('button', { name: chatQuestion }).click(),
  ]);
  expect(response.request().postDataJSON()).toMatchObject({ date, srNoPeople: 16, usagePattern: 'evening' });
  expect(response.status()).toBe(200);
  const { recommendations } = (await response.json()).data.metadata;
  expect(recommendations.length).toBeGreaterThan(0);
  const schedules = await page.request.get(origin + '/api/space-reservations/spaces', {
    headers: { Authorization: 'Bearer ' + token }, params: { date, buildingId: 1, size: 50 },
  });
  expect(schedules.status()).toBe(200);
  const { content: spaces } = (await schedules.json()).data;
  expect(spaces.some(space => space.spaceCapacity != null && space.spaceCapacity < 16)).toBeTruthy();
  for (const slot of recommendations) {
    const space = spaces.find(space => space.spaceId === slot.space_id);
    expect(space).toBeDefined();
    expect(space.spaceCapacity === null || space.spaceCapacity >= 16).toBeTruthy();
    expect(slot.start_at).toBe(date + 'T18:00');
    expect(space.availableSlots.some(time => time.startAt.slice(0, 16) === slot.start_at &&
      time.endAt.slice(0, 16) === slot.end_at)).toBe(true);
  }

  await criteria.getByLabel('이용일').fill(seoulDayAfter(5));
  await criteria.getByLabel('이용 인원').fill('3');
  await criteria.getByLabel('희망 시간대').selectOption('morning');
  const item = recommendations[0];
  const label = `${item.space_name} · ${item.start_at.slice(0, 16).replace('T', ' ')}~${item.end_at.slice(11, 16)} 선택`;
  await page.getByRole('button', { name: label, exact: true }).click();
  const dialog = spaceDialog(page);
  await expect(dialog.getByLabel('날짜')).toHaveValue(date);
  await expect(dialog.getByRole('spinbutton', { name: /이용 인원/ })).toHaveValue('16');
  const booked = await submit(page);
  expect(booked.status()).toBe(200);
  const booking = (await booked.json()).data;
  expect(booking).toMatchObject({ spaceId: item.space_id, srNoPeople: 16, srSt: 'requested' });
  expect(booking.srStartAt.slice(0, 16)).toBe(item.start_at.slice(0, 16));
});

test('opens a UTC recommendation crossing midnight on the Seoul timetable', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  const token = await login(page, 'booking-chat');
  const date = seoulDayAfter(16);
  const response = await page.request.post(origin + '/api/ai/common-space/recommend', {
    headers: { Authorization: 'Bearer ' + token },
    data: { buildingId: 1, spaceId: 1, date, srNoPeople: 1 },
  });
  expect(response.status()).toBe(200);
  const [option] = (await response.json()).data.metadata.recommendations;
  expect(option).toMatchObject({ start_at: date + 'T08:00', end_at: date + 'T10:00' });
  const startAt = new Date(option.start_at + '+09:00').toISOString();
  const endAt = new Date(option.end_at + '+09:00').toISOString();
  expect(startAt.slice(0, 10)).not.toBe(date);
  const query = new URLSearchParams({ buildingId: 1, spaceId: 1, startAt, endAt });
  await page.goto(origin + '/reservations/space/create?' + query);
  await expect(page.getByLabel('날짜')).toHaveValue(date);
  await expect(page.getByRole('button', { name: '08:00~10:00', exact: true })).toHaveAttribute('aria-pressed', 'true');
  await expect(page.getByText(/AI 추천 시간 자동 선택/)).toContainText('08:00 ~ 10:00');
  await expect(confirm(page)).toBeEnabled();

  query.set('startAt', date + 'T08:00Z');
  query.set('endAt', date + 'T10:00Z');
  await page.goto(origin + '/reservations/space/create?' + query);
  await expect(page.getByText(/추천 시간이 더 이상 예약 가능하지 않습니다/)).toBeVisible();
  await expect(confirm(page)).toBeDisabled();
});

test('offers a real morning slot for a 09:00 request and stops recommending it once booked', async ({ page }) => {
  const token = await login(page, 'booking-chat');
  const headers = { Authorization: 'Bearer ' + token };
  const date = seoulDayAfter(8);
  const criteria = {
    buildingId: 1, spaceId: 1, srNoPeople: 2, usagePattern: 'morning',
    srStartAt: date + 'T09:00+09:00', srEndAt: date + 'T10:00+09:00',
  };
  const recommend = async () => {
    const response = await page.request.post(origin + '/api/ai/common-space/recommend', { headers, data: criteria });
    expect(response.status()).toBe(200);
    return (await response.json()).data.metadata.recommendations;
  };
  const available = async () => {
    const response = await page.request.get(origin + '/api/space-reservations/spaces/1', {
      headers, params: { date, buildingId: 1 },
    });
    expect(response.status()).toBe(200);
    return (await response.json()).data.availableSlots.map(({ startAt, endAt }) =>
      [startAt.slice(0, 16), endAt.slice(0, 16)]);
  };

  const recommendations = await recommend();
  expect(recommendations).toHaveLength(1);
  const [slot] = recommendations;
  expect(slot).toMatchObject({
    space_id: 1, building_id: 1, start_at: date + 'T10:00', end_at: date + 'T12:00',
  });
  const time = [slot.start_at, slot.end_at];
  expect(await available()).toContainEqual(time);
  const query = new URLSearchParams({ buildingId: 1, spaceId: 1, startAt: slot.start_at, endAt: slot.end_at });
  await page.goto(origin + '/reservations/space/create?' + query);
  await expect(page.getByText(/AI 추천 시간 자동 선택/)).toBeVisible();
  await page.getByRole('spinbutton', { name: /이용 인원/ }).fill('2');
  const booked = await submit(page);
  expect(booked.status()).toBe(200);
  expect((await booked.json()).data.srNoPeople).toBe(2);

  expect(await available()).not.toContainEqual(time);
  expect(await recommend()).toEqual([]);
});

test('finds a bookable room beyond the first fifty spaces and opens its exact schedule', async ({ page }) => {
  const token = await login(page, 'booking-deep');
  const headers = { Authorization: 'Bearer ' + token };
  const contracts = await page.request.get(origin + '/api/contracts/me', { headers });
  expect(contracts.ok()).toBeTruthy();
  const [contract] = (await contracts.json()).data;
  const date = shiftDate(contract.contractStart, 4);
  const firstPage = await page.request.get(origin + '/api/space-reservations/spaces', {
    headers, params: { date, buildingId: 2, size: 50 },
  });
  expect(firstPage.ok()).toBeTruthy();
  const { content } = (await firstPage.json()).data;
  expect(content).toHaveLength(50);
  expect(content.some(space => space.spaceId === 6000)).toBe(false);
  const otherBuilding = await page.request.get(origin + '/api/space-reservations/spaces/6000', {
    headers, params: { date, buildingId: 1 },
  });
  expect(otherBuilding.status()).toBe(403);
  const wrongSpace = await page.request.get(origin + '/api/space-reservations/spaces/1', {
    headers, params: { date, buildingId: 2 },
  });
  expect(wrongSpace.status()).toBe(404);

  await page.getByRole('button', { name: 'AI 챗봇 열기' }).click();
  const criteria = bookingCriteria(page);
  await criteria.getByLabel('이용일').fill(date);
  await criteria.getByLabel('이용 인원').fill('40');
  const [response] = await Promise.all([
    page.waitForResponse(r => r.url().endsWith('/ai/common-space/recommend')),
    criteria.getByRole('button', { name: chatQuestion }).click(),
  ]);
  expect(response.ok()).toBeTruthy();
  const { recommendations } = (await response.json()).data.metadata;
  expect(recommendations).toEqual([
    { space_id: 6000, building_id: 2, space_name: '대형 건물 테스트 공간 6000',
      start_at: date + 'T08:00', end_at: date + 'T10:00' },
  ]);

  const [schedule] = await Promise.all([
    page.waitForResponse(r => new URL(r.url()).pathname.endsWith('/space-reservations/spaces/6000')),
    page.getByRole('button', { name: /대형 건물 테스트 공간 6000.*08:00~10:00 선택/ }).click(),
  ]);
  expect(schedule.ok()).toBeTruthy();
  await expect(spaceDialog(page).getByText(/AI 추천 시간 자동 선택/)).toBeVisible();
  const booked = await submit(page);
  expect(booked.ok()).toBeTruthy();
  expect((await booked.json()).data).toMatchObject({ buildingId: 2, spaceId: 6000, srNoPeople: 40 });
});

test('books a later space in a contracted building beyond the first directory page', async ({ page }) => {
  const token = await login(page, 'booking-deep');
  const contracts = await page.request.get(origin + '/api/contracts/me', {
    headers: { Authorization: 'Bearer ' + token },
  });
  expect(contracts.ok()).toBeTruthy();
  const [contract] = (await contracts.json()).data;
  const directory = await page.request.get(origin + '/api/buildings?page=1&size=50&sort=buildingId&direct=DESC');
  expect(directory.ok()).toBeTruthy();
  const { content } = (await directory.json()).data;
  expect(content).toHaveLength(50);
  expect(content.map(building => building.buildingId)).not.toContain(contract.buildingId);

  await page.goto(origin + '/reservations/space/create');
  await page.getByRole('button', { name: contract.buildingNm }).click();
  const date = page.getByLabel('날짜', { exact: true });
  await date.fill(shiftDate(contract.contractStart, 5));

  const pager = page.getByRole('group', { name: '공용공간 목록 페이지' });
  const next = pager.getByRole('button', { name: '다음 공간 목록' });
  const previous = pager.getByRole('button', { name: '이전 공간 목록' });
  const pickSpace = page.getByLabel('공용공간 선택');
  const laterSpace = pickSpace.getByRole('option', { name: /대형 건물 테스트 공간 6000/ });
  const firstSlot = page.getByRole('button', { name: '08:00~10:00', exact: true });
  await expect(pager).toContainText('1 / 2 페이지');
  await expect(previous).toBeDisabled();
  await expect(laterSpace).toHaveCount(0);
  await firstSlot.click();
  await expect(confirm(page)).toBeEnabled();

  const [secondPage] = await Promise.all([
    page.waitForResponse(r => {
      const url = new URL(r.url());
      return url.pathname.endsWith('/space-reservations/spaces') && url.searchParams.get('page') === '2';
    }),
    next.click(),
  ]);
  expect(secondPage.ok()).toBeTruthy();
  await expect(laterSpace).toHaveCount(1);
  await expect(pager).toContainText('2 / 2 페이지');
  await expect(next).toBeDisabled();
  await expect(confirm(page)).toBeDisabled();

  await previous.click();
  await expect(next).toBeEnabled();
  await expect(laterSpace).toHaveCount(0);
  await next.click();
  await pickSpace.selectOption('6000');
  await firstSlot.click();
  await expect(confirm(page)).toBeEnabled();

  const bookingDate = shiftDate(contract.contractStart, 6);
  await date.fill(bookingDate);
  await expect(pager).toContainText('1 / 2 페이지');
  await expect(previous).toBeDisabled();
  await expect(confirm(page)).toBeDisabled();
  await next.click();
  await pickSpace.selectOption('6000');
  await firstSlot.click();

  const booked = await submit(page);
  expect(booked.ok()).toBeTruthy();
  const result = (await booked.json()).data;
  expect(result).toMatchObject({ buildingId: contract.buildingId, spaceId: 6000, srSt: 'requested' });
  expect(result.srStartAt.slice(0, 16)).toBe(bookingDate + 'T08:00');
});

test('searches the entire building by space name without submitting an existing selection', async ({ page }) => {
  const token = await login(page, 'booking-deep');
  const contracts = await page.request.get(origin + '/api/contracts/me', {
    headers: { Authorization: 'Bearer ' + token },
  });
  expect(contracts.ok()).toBeTruthy();
  const [contract] = (await contracts.json()).data;
  const bookingDate = shiftDate(contract.contractStart, 8);

  await page.goto(origin + '/reservations/space/create');
  await page.getByRole('button', { name: contract.buildingNm }).click();
  await page.getByLabel('날짜', { exact: true }).fill(bookingDate);
  const pager = page.getByRole('group', { name: '공용공간 목록 페이지' });
  const pickSpace = page.getByLabel('공용공간 선택');
  const laterSpace = pickSpace.getByRole('option', { name: /대형 건물 테스트 공간 6000/ });
  const firstSlot = page.getByRole('button', { name: '08:00~10:00', exact: true });
  const search = page.getByRole('searchbox', { name: '공용공간 이름 검색' });
  const searchButton = page.getByRole('button', { name: '검색', exact: true });

  await expect(pager).toContainText('1 / 2 페이지');
  await expect(laterSpace).toHaveCount(0);
  await firstSlot.click();
  await expect(confirm(page)).toBeEnabled();

  const submitted = [];
  page.on('request', request => {
    if (request.method() === 'POST' && request.url().endsWith('/space-reservations')) {
      submitted.push(request);
    }
  });
  await search.fill('  테스트 공간 6000  ');
  const [matches] = await Promise.all([
    page.waitForResponse(response => {
      const url = new URL(response.url());
      return url.pathname.endsWith('/space-reservations/spaces') &&
        url.searchParams.get('spaceName') === '테스트 공간 6000' &&
        url.searchParams.get('page') === '1' &&
        url.searchParams.get('date') === bookingDate;
    }),
    search.press('Enter'),
  ]);
  expect(matches.ok()).toBeTruthy();
  expect((await matches.json()).data).toMatchObject({
    totalElements: 1,
    content: [{ spaceId: 6000, buildingId: contract.buildingId }],
  });
  await expect(pickSpace).toHaveValue('6000');
  await expect(page.getByText('공용공간 1개', { exact: true })).toBeVisible();
  await expect(confirm(page)).toBeDisabled();
  expect(submitted).toHaveLength(0);

  await search.fill('%_');
  await searchButton.click();
  await expect(page.getByText('검색 결과가 없습니다.', { exact: true })).toBeVisible();
  await expect(laterSpace).toHaveCount(0);
  await page.getByRole('button', { name: '검색 초기화' }).click();
  await expect(search).toHaveValue('');
  await expect(pager).toContainText('1 / 2 페이지');
  await expect(laterSpace).toHaveCount(0);

  await search.fill('테스트 공간 6000');
  await searchButton.click();
  await expect(pickSpace).toHaveValue('6000');
  await firstSlot.click();

  const booked = await submit(page);
  expect(booked.ok()).toBeTruthy();
  const result = (await booked.json()).data;
  expect(result).toMatchObject({ buildingId: contract.buildingId, spaceId: 6000, srSt: 'requested' });
  expect(result.srStartAt.slice(0, 16)).toBe(bookingDate + 'T08:00');
});

test.describe('narrow mobile booking', () => {
  test.use({ viewport: { width: 320, height: 800 }, isMobile: true, hasTouch: true, timezoneId: 'UTC' });

  test('advances the default date at Seoul midnight and submits with the keyboard', async ({ page }) => {
    await login(page, 'booking-chat-other');
    const beforeMidnight = shiftDate(new Date().toISOString().slice(0, 10), 16);
    const bookingDate = shiftDate(beforeMidnight, 1);
    const midnight = Date.parse(bookingDate + 'T00:00:00+09:00');
    const date = page.getByLabel('날짜', { exact: true });
    const timetable = day => page.waitForResponse(response => {
      const url = new URL(response.url());
      return response.request().method() === 'GET' && url.pathname === '/api/space-reservations/spaces'
        && url.searchParams.get('buildingId') === '1' && url.searchParams.get('date') === day;
    }, { timeout: 30000 });
    let submissions = 0;
    page.on('request', request => {
      if (request.method() === 'POST' && request.url() === origin + '/api/space-reservations') submissions++;
    });
    await page.clock.install({ time: new Date(midnight - 60_000) });
    await page.clock.pauseAt(new Date(midnight - 1_000));
    await page.goto(origin + '/reservations/space/create');
    await expect(date).toHaveValue(beforeMidnight);
    await expect(date).toHaveAttribute('min', beforeMidnight);

    const building = page.getByRole('group', { name: '건물 선택' }).getByRole('button');
    await building.focus();
    await expect(building).toBeFocused();
    await expect(building).toHaveCSS('outline-style', 'solid');
    const [previous] = await Promise.all([timetable(beforeMidnight), page.keyboard.press('Enter')]);
    expect(previous.status()).toBe(200);
    await expect(building).toHaveAttribute('aria-pressed', 'true');

    const select = page.getByLabel('공용공간 선택');
    await expect(select).toBeEnabled();
    await select.selectOption('1');
    const spaceId = Number(await select.inputValue());
    expect(spaceId).toBe(1);
    await expect(page.getByText('예약 가능 슬롯 없음', { exact: true })).toBeVisible();
    await expect(confirm(page)).toBeDisabled();

    const [availability] = await Promise.all([timetable(bookingDate), page.clock.runFor(1000)]);
    expect(availability.status()).toBe(200);
    await expect(date).toHaveValue(bookingDate);
    await expect(date).toHaveAttribute('min', bookingDate);
    await expect(building).toHaveAttribute('aria-pressed', 'true');
    await expect(select).toHaveValue(String(spaceId));
    const times = page.getByRole('group', { name: '예약 가능 시간' });
    const slot = times.getByRole('button', { name: '08:00~10:00', exact: true });
    await expect(slot).toHaveAttribute('aria-pressed', 'false');
    await expect(confirm(page)).toBeDisabled();
    await select.focus();
    await page.keyboard.press('Tab');
    await expect(page.getByRole('button', { name: 'AI 시간 추천' })).toBeFocused();
    await page.keyboard.press('Tab');
    await expect(slot).toBeFocused();
    await page.keyboard.press('Space');
    await expect(slot).toHaveAttribute('aria-pressed', 'true');
    expect(await page.locator('form').evaluate(form => form.scrollWidth <= form.clientWidth)).toBe(true);

    const button = confirm(page);
    expect(submissions).toBe(0);
    await button.focus();
    const [booked] = await Promise.all([
      page.waitForResponse(response => response.url().endsWith('/space-reservations') && response.request().method() === 'POST'),
      page.keyboard.press('Enter'),
    ]);
    expect(booked.status()).toBe(200);
    expect(submissions).toBe(1);
    expect((await booked.json()).data).toMatchObject({ spaceId, srStartAt: `${bookingDate}T08:00:00` });
  });

  test('removes a selected slot as it starts in Seoul without reloading the timetable', async ({ page }) => {
    await login(page, 'booking-chat-other');
    const bookingDate = shiftDate(new Date().toISOString().slice(0, 10), 19);
    const boundary = Date.parse(`${bookingDate}T08:00:00+09:00`);
    await page.clock.install({ time: new Date(boundary - 10_000) });
    await page.clock.pauseAt(new Date(boundary - 1_000));
    await page.goto(origin + '/reservations/space/create');
    await expect(page.getByLabel('날짜', { exact: true })).toHaveValue(bookingDate);
    await page.getByRole('group', { name: '건물 선택' }).getByRole('button').click();

    const first = page.getByRole('button', { name: '08:00~10:00', exact: true });
    const next = page.getByRole('button', { name: '10:00~12:00', exact: true });
    await first.click();
    await expect(confirm(page)).toBeEnabled();

    await page.clock.runFor(1000);
    await expect(first).toHaveCount(0);
    await expect(page.getByRole('status').filter({ hasText: '선택한 시간이 시작되었습니다.' })).toBeVisible();
    await expect(confirm(page)).toBeDisabled();
    await next.click();
    await expect(confirm(page)).toBeEnabled();
  });

  test('closes confirmation when a selected visit starts and books the next time', async ({ page }) => {
    const visitDate = seoulDayAfter(35);
    const boundary = Date.parse(visitDate + 'T09:00:00+09:00');
    await page.clock.install({ time: new Date(boundary - 10_000) });
    await page.clock.pauseAt(new Date(boundary - 1_000));
    let timetableRequests = 0;
    page.on('request', request => {
      if (new URL(request.url()).pathname === '/api/tour-reservations/slots') timetableRequests++;
    });
    await page.goto(origin + '/reservations/tour/create?buildingId=8000&roomId=9001&date=' + visitDate);
    const first = page.getByRole('button', { name: '09:00~10:00', exact: true });
    const next = page.getByRole('button', { name: '10:00~11:00', exact: true });
    const apply = page.getByRole('button', { name: /예약 신청/ });
    const accept = page.getByRole('button', { name: '예', exact: true });
    await first.click();
    await page.getByPlaceholder('방문자 이름').fill('방문 시간 경계');
    await page.getByPlaceholder('010-0000-0000').fill('01099908203');
    await page.getByPlaceholder('조회·취소 시 사용').fill('5203');
    await apply.click();
    await expect(accept).toBeVisible();

    await page.clock.runFor(1000);
    await expect(accept).toHaveCount(0);
    await expect(first).toHaveCount(0);
    await expect(apply).toBeDisabled();
    await expect(page.getByRole('alert')).toContainText('선택한 방문 시간이 시작되었습니다.');
    expect(timetableRequests).toBe(1);

    await next.click();
    await apply.click();
    const [booked] = await Promise.all([
      page.waitForResponse(response => response.url().endsWith('/tour-reservations') && response.request().method() === 'POST'),
      accept.click(),
    ]);
    expect(booked.status()).toBe(200);
    expect((await booked.json()).data).toMatchObject({ roomId: 9001, tourStartAt: visitDate + 'T10:00:00' });
  });

  test('browses to a later page of visit rooms and books a room there', async ({ page }) => {
    const visitDate = seoulDayAfter(36);
    await page.goto(origin + '/reservations/tour/create?buildingId=8000&date=' + visitDate);
    const rooms = page.getByRole('combobox', { name: '방 선택' });
    await expect(rooms).toHaveValue('9001');
    await expect(rooms.locator('option[value="9201"]')).toHaveCount(0);
    const morning = page.getByRole('button', { name: '09:00~10:00', exact: true });
    await morning.click();
    await page.getByPlaceholder('방문자 이름').fill('방 목록 방문자');
    await page.getByPlaceholder('010-0000-0000').fill('01099908204');
    await page.getByPlaceholder('조회·취소 시 사용').fill('5204');
    const apply = page.getByRole('button', { name: /예약 신청/ });
    await expect(apply).toBeEnabled();

    const pages = page.getByRole('navigation', { name: '방 목록 페이지' });
    const next = pages.getByRole('button', { name: '다음 방 목록' });
    await expect(pages.getByRole('button', { name: '이전 방 목록' })).toBeDisabled();
    await next.focus();
    await page.keyboard.press('Enter');
    await expect(rooms).toHaveValue('9201');
    await expect(rooms.locator('option[value="9001"]')).toHaveCount(0);
    await expect(next).toBeDisabled();
    await expect(page.getByLabel('날짜')).toHaveValue(visitDate);
    await expect(morning).toHaveAttribute('aria-pressed', 'false');
    await expect(apply).toBeDisabled();

    await morning.click();
    await apply.click();
    const [booked] = await Promise.all([
      page.waitForResponse(response => response.url().endsWith('/tour-reservations') && response.request().method() === 'POST'),
      page.getByRole('button', { name: '예', exact: true }).click(),
    ]);
    expect(booked.status()).toBe(200);
    expect((await booked.json()).data).toMatchObject({ roomId: 9201, tourStartAt: visitDate + 'T09:00:00' });
  });

  test('books and cancels a visit in the 51st building by keyboard @ai-offline', async ({ page }) => {
    await page.goto(origin + '/reservations/tour/create');
    const pages = page.getByRole('navigation', { name: '건물 목록 페이지' });
    const next = pages.getByRole('button', { name: '다음 건물 목록' });
    const targetBuilding = page.getByRole('button', { name: /Directory fixture 8000/ });
    await expect(targetBuilding).toHaveCount(0);
    await expect(pages.getByRole('button', { name: '이전 건물 목록' })).toBeDisabled();
    await page.getByRole('button', { name: /Directory fixture 8050/ }).click();
    const rooms = page.getByRole('combobox', { name: '방 선택' });
    await expect(rooms).toHaveValue('9250');
    const visitDate = seoulDayAfter(38);
    await page.getByLabel('날짜').fill(visitDate);
    const time = page.getByRole('button', { name: '09:00~10:00', exact: true });
    await time.click();
    const phone = '01099908205';
    const pin = '5205';
    await page.getByPlaceholder('방문자 이름').fill('건물 목록 방문자');
    await page.getByPlaceholder('010-0000-0000').fill(phone);
    await page.getByPlaceholder('조회·취소 시 사용').fill(pin);
    const apply = page.getByRole('button', { name: /예약 신청/ });
    await expect(apply).toBeEnabled();

    await next.focus();
    await page.keyboard.press('Enter');
    await expect(targetBuilding).toBeVisible();
    await expect(next).toBeFocused();
    await expect(rooms).toBeDisabled();
    await expect(time).toHaveCount(0);
    await expect(page.getByLabel('날짜')).toHaveValue(visitDate);
    await expect(page.getByPlaceholder('방문자 이름')).toHaveValue('건물 목록 방문자');
    await page.keyboard.press('Tab');
    await expect(targetBuilding).toBeFocused();
    await page.keyboard.press('Enter');
    await expect(rooms).toHaveValue('9001');
    await expect(time).toHaveAttribute('aria-pressed', 'false');
    await expect(apply).toBeDisabled();

    await time.focus();
    await page.keyboard.press('Enter');
    await apply.focus();
    await page.keyboard.press('Enter');
    const [reservation] = await Promise.all([
      page.waitForResponse(response => response.url().endsWith('/tour-reservations') && response.request().method() === 'POST'),
      page.getByRole('button', { name: '예', exact: true }).click(),
    ]);
    expect(reservation.status()).toBe(200);
    const saved = (await reservation.json()).data;
    expect(saved).toMatchObject({ buildingId: 8000, roomId: 9001, tourStartAt: visitDate + 'T09:00:00' });

    await page.getByPlaceholder('연락처 (예: 010-0000-0000)').fill(phone);
    await page.getByPlaceholder('비밀번호 4자리').fill(pin);
    await page.getByRole('button', { name: /조회/ }).click();
    await expect(page.getByText(`예약 #${saved.tourId}`, { exact: true })).toBeVisible();
    page.on('dialog', dialog => dialog.accept());
    await page.getByRole('button', { name: '예약 취소', exact: true }).click();
    await expect(page.getByText('취소됨', { exact: true })).toBeVisible();
  });
});

test('exports current private calendar events for individual and grouped space bookings', async ({ page, request }) => {
  const token = await login(page, 'booking-deep');
  const date = seoulDayAfter(14);
  const createPending = async day => {
    const booking = await page.request.post(origin + '/api/space-reservations', {
      headers: { Authorization: 'Bearer ' + token },
      data: { buildingId: 2, spaceId: 6071, srNoPeople: 2,
        srStartAt: day + 'T08:00', srEndAt: day + 'T10:00' },
    });
    expect(booking.status()).toBe(200);
    const { reservationId, srSt } = (await booking.json()).data;
    expect(srSt).toBe('requested');
    return reservationId;
  };
  const reservationId = await createPending(date);
  const otherId = await createPending(shiftDate(date, 1));

  await page.setViewportSize({ width: 320, height: 800 });
  await page.goto(origin + '/reservations/space/list');
  const cardFor = id => page.getByRole('group', { name: new RegExp('예약 #' + id + '(?![0-9])') });
  const card = cardFor(reservationId);
  const otherCard = cardFor(otherId);
  const save = card.getByRole('button', { name: '캘린더에 저장', exact: true });
  const downloads = [];
  page.on('download', file => downloads.push(file));
  const downloadEvent = async (status, sequence) => {
    await expect(save).toBeVisible();
    expect(await card.evaluate(node => node.scrollWidth <= node.clientWidth)).toBe(true);
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
    const [file] = await Promise.all([page.waitForEvent('download'), save.click()]);
    const filename = file.suggestedFilename();
    expect(filename).toMatch(/\.ics$/i);
    const chunks = [];
    for await (const chunk of await file.createReadStream()) chunks.push(chunk);
    const lines = Buffer.concat(chunks).toString('utf8').replace(/\r\n[ \t]/g, '').split('\r\n');
    expect(lines.filter(line => line === 'BEGIN:VEVENT')).toHaveLength(1);
    expect(lines).toEqual(expect.arrayContaining([
      'DTSTART:' + shiftDate(date, -1).replaceAll('-', '') + 'T230000Z',
      'DTEND:' + date.replaceAll('-', '') + 'T010000Z',
      'STATUS:' + status,
      'SEQUENCE:' + sequence,
      'END:VEVENT',
    ]));
    const uid = lines.filter(line => line.startsWith('UID:'));
    expect(uid).toHaveLength(1);
    const number = new RegExp('(^|[^0-9])' + reservationId + '(?![0-9])');
    expect(uid[0]).toMatch(number);
    expect(lines.filter(line => !line.startsWith('UID:')).join('\n')).not.toMatch(number);
    expect(filename).not.toMatch(number);
    expect([...lines, filename].join('\n')).not.toMatch(/booking-deep|example\.invalid|01000000006|ATTENDEE|ORGANIZER/i);
    return uid[0];
  };

  await expect(card.getByText('대기', { exact: true })).toBeVisible();
  const uid = await downloadEvent('TENTATIVE', 0);
  expect(downloads).toHaveLength(1);
  const admin = await request.post(origin + '/api/auth/login', {
    data: { userEmail: 'booking-admin@example.invalid', userPwd: 'BookingTest2026!' },
  });
  expect(admin.status()).toBe(200);
  const adminHeaders = { Authorization: 'Bearer ' + (await admin.json()).data.accessToken };
  const adminPath = origin + '/api/admin/space-reservations/';
  const confirmed = await request.put(adminPath + reservationId + '/confirm', { headers: adminHeaders });
  expect(confirmed.status()).toBe(200);
  expect((await confirmed.json()).data.srSt).toBe('confirmed');
  await expect(card.getByText('대기', { exact: true })).toBeVisible();
  expect(await downloadEvent('CONFIRMED', 1)).toBe(uid);
  await expect(card.getByText('확정', { exact: true })).toBeVisible();
  expect(downloads).toHaveLength(2);

  const visibleCount = await page.getByRole('button', { name: '캘린더에 저장', exact: true }).count();
  expect(visibleCount).toBeGreaterThanOrEqual(2);
  const batch = page.getByRole('button', { name: '이 페이지 예약 ' + visibleCount + '건 저장' });
  const [all] = await Promise.all([page.waitForEvent('download'), batch.click()]);
  expect(all.suggestedFilename()).toBe('uniplace-spaces.ics');
  const chunks = [];
  for await (const chunk of await all.createReadStream()) chunks.push(chunk);
  const contents = Buffer.concat(chunks).toString('utf8');
  expect(contents.match(/BEGIN:VCALENDAR/g)).toHaveLength(1);
  expect(contents.match(/BEGIN:VEVENT/g)).toHaveLength(visibleCount);
  expect(contents.match(/CLASS:PRIVATE/g)).toHaveLength(visibleCount);
  const ids = contents.split('\r\n').filter(line => line.startsWith('UID:'));
  expect(new Set(ids).size).toBe(visibleCount);
  expect(ids).toEqual(expect.arrayContaining([uid, 'UID:uniplace-space-' + otherId]));
  expect(contents).not.toMatch(/booking-deep|example\.invalid|01000000006|ATTENDEE|ORGANIZER/i);
  expect(downloads).toHaveLength(3);

  const otherSave = otherCard.getByRole('button', { name: '캘린더에 저장', exact: true });
  await expect(otherSave).toBeVisible();
  const cancelled = await request.put(adminPath + otherId + '/cancel', { headers: adminHeaders });
  expect(cancelled.status()).toBe(200);
  expect((await cancelled.json()).data.srSt).toBe('cancelled');
  await expect(otherCard.getByText('대기', { exact: true })).toBeVisible();
  await otherSave.click();
  await expect(otherCard.getByText('취소됨', { exact: true })).toBeVisible();
  await expect(otherSave).toHaveCount(0);
  expect(downloads).toHaveLength(3);

  page.on('dialog', dialog => dialog.accept());
  await card.getByRole('button', { name: '예약 취소', exact: true }).click();
  await expect(card.getByText('취소됨', { exact: true })).toBeVisible();
  await expect(save).toHaveCount(0);
  expect(downloads).toHaveLength(3);
});

test('rebooks a cancelled space beyond the first page only after a new slot and explicit submission', async ({ page }) => {
  const token = await login(page, 'booking-deep');
  const headers = { Authorization: 'Bearer ' + token };
  const api = origin + '/api/space-reservations';
  const previousDay = seoulDayAfter(17);
  const nextDay = shiftDate(previousDay, 1);
  const details = { buildingId: 2, spaceId: 6000, srNoPeople: 7 };
  const previousKey = 'e'.repeat(32);
  const created = await page.request.post(api, {
    headers,
    data: { ...details, idempotencyKey: previousKey,
      srStartAt: previousDay + 'T08:00', srEndAt: previousDay + 'T10:00' },
  });
  expect(created.status()).toBe(200);
  const original = (await created.json()).data;
  const cancelled = await page.request.put(api + '/cancel/' + original.reservationId, { headers });
  expect(cancelled.status()).toBe(200);
  expect((await cancelled.json()).data.srSt).toBe('cancelled');

  const submissions = [];
  page.on('request', request => {
    if (request.method() === 'POST' && request.url() === api) submissions.push(request.postDataJSON());
  });
  await page.goto(origin + '/me?tab=space&sub=list');
  const card = id => page.getByRole('group', { name: new RegExp('예약 #' + id + '(?![0-9])') });
  const oldCard = card(original.reservationId);
  const rebook = oldCard.getByRole('button', { name: '다시 예약', exact: true });
  const building = page.getByRole('group', { name: '건물 선택' }).getByRole('button', { name: original.buildingNm });
  const date = page.getByLabel('날짜', { exact: true });
  const people = page.getByRole('spinbutton', { name: /이용 인원/ });
  const space = page.getByLabel('공용공간 선택');
  const slot = page.getByRole('button', { name: '14:00~16:00', exact: true })
    .and(page.locator('button[title^="' + nextDay + 'T14:00"]'));
  await expect(oldCard.getByText('취소됨', { exact: true })).toBeVisible();
  await rebook.click();
  await expect(building).toHaveAttribute('aria-pressed', 'true');
  await expect(space).toHaveValue('6000');
  await expect(people).toHaveValue('7');
  await expect(date).toHaveValue(seoulDayAfter(0));
  await expect(confirm(page)).toBeDisabled();
  await expect(page.getByText(/AI 추천 시간 자동 선택/)).toHaveCount(0);
  await page.getByRole('button', { name: '다음 공간 목록' }).click();
  await space.selectOption('6001');
  await date.fill(nextDay);
  await slot.click();
  await expect(space).toHaveValue('6001');
  await expect(confirm(page)).toBeEnabled();
  await page.getByRole('button', { name: '초기화', exact: true }).click();
  await expect(building).toHaveAttribute('aria-pressed', 'false');
  await expect(space).toHaveValue('');
  await expect(people).toHaveValue('1');
  await expect(date).toHaveValue(seoulDayAfter(0));
  await expect(confirm(page)).toBeDisabled();

  await page.reload();
  await expect(building).toHaveAttribute('aria-pressed', 'false');
  await expect(space).toHaveValue('');
  await expect(people).toHaveValue('1');
  await expect(confirm(page)).toBeDisabled();
  expect(submissions).toHaveLength(0);

  await page.getByRole('button', { name: '내 예약 조회', exact: true }).click();
  await rebook.click();
  await expect(space).toHaveValue('6000');
  await date.fill(nextDay);
  await expect(slot).toHaveAttribute('aria-pressed', 'false');
  await expect(confirm(page)).toBeDisabled();
  await slot.click();
  await expect(confirm(page)).toBeEnabled();
  expect(submissions).toHaveLength(0);
  const response = await submit(page);
  expect(response.status()).toBe(200);
  const current = (await response.json()).data;
  expect(current).toMatchObject({ ...details, srSt: 'requested' });
  expect(current.reservationId).not.toBe(original.reservationId);
  expect(current.srStartAt.slice(0, 16)).toBe(nextDay + 'T14:00');
  expect(current.srEndAt.slice(0, 16)).toBe(nextDay + 'T16:00');
  await expect(card(current.reservationId).getByText('대기', { exact: true })).toBeVisible();
  await expect(oldCard.getByText('취소됨', { exact: true })).toBeVisible();
  expect(submissions).toHaveLength(1);
  expect(submissions[0].idempotencyKey).toMatch(/^[0-9a-f]{32}$/);
  expect(submissions[0].idempotencyKey).not.toBe(previousKey);
  const previous = await page.request.get(api + '/requests/' + previousKey, { headers });
  expect(previous.status()).toBe(200);
  expect((await previous.json()).data).toMatchObject({
    ...details, reservationId: original.reservationId, srSt: 'cancelled', srStartAt: original.srStartAt, srEndAt: original.srEndAt,
  });
});

test('filters the full reservation history by status before paginating', async ({ page, request }) => {
  const token = await login(page, 'booking-filter');
  const filterApi = origin + '/api/space-reservations/me';
  const headers = { Authorization: 'Bearer ' + token };
  const firstPage = await request.get(filterApi, { headers });
  expect((await firstPage.json()).data).toMatchObject({ page: 1, totalElements: 14, totalPages: 2 });
  const filtered = await request.get(filterApi, { headers, params: { status: 'confirmed', size: 1, page: 2 } });
  const result = (await filtered.json()).data;
  expect(result).toMatchObject({ page: 2, totalElements: 2, totalPages: 2 });
  expect(result.content).toEqual([expect.objectContaining({ srSt: 'confirmed', userId: 'booking-filter' })]);
  expect((await request.get(filterApi, { headers, params: { status: 'invalid' } })).status()).toBe(400);
  expect((await request.get(filterApi, { params: { status: 'confirmed' } })).status()).toBe(401);

  await page.goto(origin + '/reservations/space/list');
  const next = page.getByRole('button', { name: '다음', exact: true });
  await next.click();
  await expect(page.getByText('2페이지', { exact: true })).toBeVisible();
  const confirmed = page.getByRole('button', { name: '확정', exact: true });
  const [response] = await Promise.all([
    page.waitForResponse(reply => reply.url().includes('/space-reservations/me?') &&
      new URL(reply.url()).searchParams.get('status') === 'confirmed'),
    confirmed.click(),
  ]);
  expect(new URL(response.url()).searchParams.get('page')).toBe('1');
  await expect(confirmed).toHaveAttribute('aria-pressed', 'true');
  await expect(page.getByText('1페이지', { exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: '예약 취소' })).toHaveCount(2);
  await expect(next).toBeDisabled();
});

test('opens the exact tour link outside the building and room lists', async ({ page, request }) => {
  const buildings = await request.get(origin + '/api/buildings', { params: { size: 50 } });
  expect((await buildings.json()).data.content.some(building => building.buildingId === 8000)).toBe(false);
  const rooms = await request.get(origin + '/api/tour-reservations/rooms', { params: { buildingId: 8000, size: 200 } });
  const roomPage = (await rooms.json()).data;
  expect(roomPage.totalElements).toBe(201);
  expect(roomPage.content.some(room => room.roomId === 9201)).toBe(false);

  const date = seoulDayAfter(7);
  const nextDate = seoulDayAfter(8);
  const link = origin + '/reservations/tour/create?buildingId=8000&roomId=';
  const timing = '&startAt=' + date + 'T09:00&endAt=' + date + 'T10:00';
  await page.addInitScript(({ firstDay, secondDay }) => {
    const messages = [
      { roomId: 9201, date: firstDay, start: '09:00', end: '10:00', label: '첫 번째 투어 예약' },
      { roomId: 9001, date: secondDay, start: '10:00', end: '11:00', label: '두 번째 투어 예약' },
    ].map((tour, index) => ({
      role: 'assistant',
      ts: Date.now() - 2000 + index * 1000,
      content: tour.label + ' 안내',
      buttons: [{ url: '/reservations/tour/create', label: tour.label }],
      metadata: {
        recommend_type: 'tour_reserve', building_id: 8000, room_id: tour.roomId, date: tour.date,
        start_at: `${tour.date}T${tour.start}`, end_at: `${tour.date}T${tour.end}`,
      },
    }));
    messages.push({
      role: 'assistant',
      ts: Date.now(),
      content: secondDay + ' 09:00~10:00 안내',
      buttons: [{ url: '/reservations/tour/create?buildingId=8050&roomId=9250&date=' + secondDay
        + '&startAt=' + secondDay + 'T09:00', label: '시간을 다시 고르는 투어' }],
      metadata: { recommend_type: 'tour_reserve', building_id: 8000, room_id: 9201, tour_prefill_verified: true },
    });
    localStorage.setItem('uniplace_chat_history', JSON.stringify({ guest: { role: 'guest', messages } }));
  }, { firstDay: date, secondDay: nextDate });
  await page.goto(link + '9201' + timing);
  const select = page.getByRole('combobox', { name: '방 선택' });
  await expect(select).toHaveValue('9201');
  await expect(page.getByLabel('날짜')).toHaveValue(date);
  await expect(page.getByRole('button', { name: '09:00~10:00', exact: true })).toHaveAttribute('aria-pressed', 'true');

  await page.goto(link + '9202' + timing);
  await expect(page.getByRole('alert').filter({ hasText: '추천 방은 현재 예약할 수 없습니다.' })).toBeVisible();
  await expect(select).toHaveValue('');
  await select.selectOption('9001');
  await expect(page.getByRole('button', { name: '09:00~10:00', exact: true })).toHaveAttribute('aria-pressed', 'false');

  await page.getByRole('button', { name: 'AI 챗봇 열기' }).click();
  await page.getByRole('button', { name: '첫 번째 투어 예약' }).click();
  await expect(select).toHaveValue('9201');
  await expect(page.getByLabel('날짜')).toHaveValue(date);
  await expect(page.getByRole('button', { name: '09:00~10:00', exact: true })).toHaveAttribute('aria-pressed', 'true');

  await page.getByRole('button', { name: '두 번째 투어 예약' }).click();
  await expect(select).toHaveValue('9001');
  await expect(page.getByLabel('날짜')).toHaveValue(nextDate);
  await expect(page.getByRole('button', { name: '10:00~11:00', exact: true })).toHaveAttribute('aria-pressed', 'true');

  await page.getByRole('button', { name: '시간을 다시 고르는 투어' }).click();
  await expect(select).toHaveValue('9201');
  expect(Object.fromEntries(new URL(page.url()).searchParams)).toEqual({ buildingId: '8000', roomId: '9201' });
});

test('does not copy a tour recommendation into a generic button or another room link', async ({ page }) => {
  const date = seoulDayAfter(9);
  const path = '/reservations/tour/create';
  await page.addInitScript(({ date, path }) => {
    const recommendation = {
      recommend_type: 'tour_reserve', building_id: 8000, room_id: 9201, date,
      start_at: date + 'T09:00', end_at: date + 'T10:00',
    };
    const messages = [
      {
        role: 'assistant', ts: Date.now() - 2000, content: '추천한 방의 방문 시간입니다.',
        buttons: [{ url: path, label: '추천 방문 시간 확인' }],
        metadata: { ...recommendation, tour_prefill_verified: true },
      },
      {
        role: 'assistant', ts: Date.now() - 1000, content: '직접 방문 일정을 선택해 주세요.',
        buttons: [{ url: path, label: '새 방문 예약' }],
      },
      {
        role: 'assistant', ts: Date.now(), content: '다른 방의 시간을 확인해 주세요.',
        buttons: [{ url: path + '?roomId=9001&date=' + date, label: '다른 방 시간표' }],
        metadata: recommendation,
      },
    ];
    localStorage.setItem('uniplace_chat_history', JSON.stringify({ guest: { role: 'guest', messages } }));
  }, { date, path });
  let submissions = 0;
  page.on('request', request => {
    if (request.method() === 'POST' && request.url() === origin + '/api/tour-reservations') submissions++;
  });
  await page.goto(origin + path);
  await page.getByRole('button', { name: 'AI 챗봇 열기' }).click();
  const room = page.getByRole('combobox', { name: '방 선택' });
  const day = page.getByLabel('날짜', { exact: true });
  const morning = page.getByRole('button', { name: '09:00~10:00', exact: true });
  await page.getByRole('button', { name: '추천 방문 시간 확인' }).click();
  await expect(room).toHaveValue('9201');
  await expect(morning).toHaveAttribute('aria-pressed', 'true');

  await page.getByRole('button', { name: '새 방문 예약' }).click();
  await expect(page).toHaveURL(origin + path);
  await expect(page.getByRole('button', { name: '다음 건물 목록' })).toBeVisible();
  await expect(room).toBeDisabled();
  await expect(room).toHaveValue('');
  await expect(day).toHaveValue(seoulDayAfter(0));
  await expect(morning).toHaveCount(0);

  await page.getByRole('button', { name: '다른 방 시간표' }).click();
  await expect(room).toHaveValue('9001');
  await expect(day).toHaveValue(date);
  await expect(morning).toHaveAttribute('aria-pressed', 'false');
  expect(Object.fromEntries(new URL(page.url()).searchParams)).toEqual({ roomId: '9001', date });
  expect(submissions).toBe(0);
});

test('serializes concurrent tour booking and cancellation and releases the time for another guest', async ({ request }) => {
  const tourUrl = origin + '/api/tour-reservations';
  const rooms = await request.get(tourUrl + '/rooms', { params: { buildingId: 1 } });
  expect(rooms.ok()).toBeTruthy();
  const [{ roomId, buildingId }] = (await rooms.json()).data.content;
  const today = new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Seoul' }).format(new Date());
  const date = shiftDate(today, 23);
  const params = { buildingId, roomId, date };
  const lookup = async () => (await (await request.get(tourUrl + '/slots', { params })).json()).data.availableSlots;
  const tool = async args => {
    const response = await request.post(origin + '/api/v1/ai/tools/execute', {
      headers: { 'X-Internal-Token': process.env.AI_INTERNAL_TOKEN }, data: { tool: 'get_tour_available_slots', args },
    });
    expect(response.status()).toBe(200);
    return response.json();
  };
  const past = await request.get(tourUrl + '/slots', { params: { ...params, date: shiftDate(today, -1) } });
  expect((await past.json()).data.availableSlots).toEqual([]);

  const publicSchedule = await lookup();
  const [{ startAt, endAt }] = publicSchedule;
  const recommended = await tool({ room_id: roomId, date });
  expect(recommended.success).toBe(true);
  expect(recommended.data.filter(slot => slot.available).map(slot => slot.start_time.slice(0, 16)))
    .toEqual(publicSchedule.map(slot => slot.startAt.slice(0, 16)));
  expect((await tool({ date })).success).toBe(false);
  const guests = ['010-9990-0001', '010-9990-0002'].map(tourTel => ({
    buildingId, roomId, tourStartAt: startAt, tourEndAt: endAt, tourNm: '테스트 방문', tourTel, tourPwd: '9031',
  }));
  const invalid = await request.post(tourUrl, {
    data: { ...guests[0], tourEndAt: shiftDate(date, 1) + 'T' + endAt.slice(11) },
  });
  expect(invalid.status()).toBe(400);
  expect((await invalid.json()).errorCode).toBe('TOUR_RSV_400_1');

  const responses = await Promise.all(guests.map(data => request.post(tourUrl, { data })));
  expect(responses.map(response => response.status()).sort()).toEqual([200, 409]);
  const winner = responses.findIndex(response => response.ok());
  const { tourId } = (await responses[winner].json()).data;
  expect((await responses[1 - winner].json()).errorCode).toBe('TOUR_RSV_409_1');
  expect((await lookup()).some(slot => slot.startAt === startAt)).toBe(false);
  expect((await tool({ room_id: roomId, date })).data.find(slot => slot.start_time.slice(0, 16) === startAt.slice(0, 16)).available)
    .toBe(false);

  const { tourTel, tourPwd } = guests[winner];
  const cancelled = await Promise.all(Array.from({ length: 2 }, () =>
    request.put(tourUrl + '/cancel/' + tourId, { data: { tourTel, tourPwd } })));
  for (const response of cancelled) {
    expect(response.status()).toBe(200);
    expect((await response.json()).data.tourSt).toBe('cancelled');
  }
  expect((await lookup()).some(slot => slot.startAt === startAt)).toBe(true);

  const login = await request.post(origin + '/api/auth/login', {
    data: { userEmail: 'booking-admin@example.invalid', userPwd: 'BookingTest2026!' },
  });
  expect(login.status()).toBe(200);
  const headers = { Authorization: 'Bearer ' + (await login.json()).data.accessToken };
  const changeStatus = (id, status) => request.put(origin + '/api/admin/tour-reservations/status/' + id, {
    params: { status }, headers,
  });
  expect((await changeStatus(tourId, 'confirmed')).status()).toBe(200);
  expect((await lookup()).some(slot => slot.startAt === startAt)).toBe(false);
  expect((await changeStatus(tourId, 'cancelled')).status()).toBe(200);

  const replacement = await request.post(tourUrl, { data: guests[1 - winner] });
  expect(replacement.status()).toBe(200);
  const replacementId = (await replacement.json()).data.tourId;
  expect(replacementId).not.toBe(tourId);
  const reactivation = await changeStatus(tourId, 'confirmed');
  expect(reactivation.status()).toBe(409);
  expect((await reactivation.json()).errorCode).toBe('TOUR_RSV_409_1');
  expect((await changeStatus(replacementId, 'confirmed')).status()).toBe(200);
});

test('serializes overlapping tours for the same contact across different rooms', async ({ request }) => {
  const tourUrl = origin + '/api/tour-reservations';
  const date = seoulDayAfter(28);
  const visitors = ['010-9990-8017', '01099908017'].map((tourTel, index) => ({
    buildingId: 8000, roomId: 9001 + index, tourNm: '방문 시간 중복 검증', tourTel, tourPwd: '3150',
    tourStartAt: `${date}T09:00`, tourEndAt: `${date}T10:00`, idempotencyKey: String(index + 4).repeat(32),
  }));
  const submit = data => request.post(tourUrl, { data });
  const started = await Promise.all(visitors.map(submit));
  expect(started.map(response => response.status()).sort()).toEqual([200, 409]);
  const winner = started.findIndex(response => response.ok());
  const { tourId } = (await started[winner].json()).data;
  expect((await started[1 - winner].json()).errorCode).toBe('TOUR_RSV_409_2');
  const { tourTel, tourPwd } = visitors[winner];
  expect((await request.put(`${tourUrl}/cancel/${tourId}`, { data: { tourTel, tourPwd } })).status()).toBe(200);
  expect((await submit(visitors[1 - winner])).status()).toBe(200);

  const login = await request.post(origin + '/api/auth/login', {
    data: { userEmail: 'booking-admin@example.invalid', userPwd: 'BookingTest2026!' },
  });
  expect(login.status()).toBe(200);
  const reactivation = await request.put(`${origin}/api/admin/tour-reservations/status/${tourId}`, {
    params: { status: 'confirmed' }, headers: { Authorization: 'Bearer ' + (await login.json()).data.accessToken },
  });
  expect(reactivation.status()).toBe(409);
  expect((await reactivation.json()).errorCode).toBe('TOUR_RSV_409_2');

  const legacyDate = seoulDayAfter(29);
  const legacyOverlap = await submit({
    ...visitors[0], tourTel: '010 9990 8017', idempotencyKey: '6'.repeat(32),
    tourStartAt: `${legacyDate}T09:00`, tourEndAt: `${legacyDate}T10:00`,
  });
  expect(legacyOverlap.status()).toBe(409);
  expect((await legacyOverlap.json()).errorCode).toBe('TOUR_RSV_409_2');
  const adjacent = await submit({
    ...visitors[0], idempotencyKey: '6'.repeat(32), tourStartAt: `${date}T10:00`, tourEndAt: `${date}T11:00`,
  });
  expect(adjacent.status()).toBe(200);
});

test('recovers a tour after losing the create response and serializes a concurrent retry', async ({ page, request }) => {
  const tourUrl = origin + '/api/tour-reservations';
  const date = seoulDayAfter(24);
  const start = `${date}T09:00`;
  const end = `${date}T10:00`;
  const submitted = [];
  const attempts = [];
  await page.route(tourUrl, async route => {
    if (route.request().method() !== 'POST') return route.continue();
    submitted.push(route.request().postDataJSON());
    const reply = await route.fetch();
    attempts.push({ status: reply.status(), tourId: (await reply.json()).data?.tourId });
    if (attempts.length === 1) await route.abort();
    else await route.fulfill({ response: reply });
  });
  await page.goto(`${origin}/reservations/tour/create?buildingId=8000&roomId=9201&startAt=${start}&endAt=${end}`);
  await expect(page.getByRole('button', { name: '09:00~10:00', exact: true })).toHaveAttribute('aria-pressed', 'true');
  await page.getByPlaceholder('방문자 이름').fill('재시도 방문자');
  await page.getByPlaceholder('010-0000-0000').fill('01099908014');
  await page.getByPlaceholder('조회·취소 시 사용').fill('8174');
  async function submitTour() {
    await page.getByRole('button', { name: /예약 신청/ }).click();
    await page.getByRole('button', { name: '예', exact: true }).click();
  }
  await submitTour();
  await expect(page.getByRole('alert').filter({ hasText: '예약 결과를 확인하지 못했습니다.' })).toBeVisible();
  expect(attempts[0]).toMatchObject({ status: 200, tourId: expect.any(Number) });
  await submitTour();
  await expect(page).toHaveURL(`${origin}/reservations/tour/list`);
  expect(attempts).toEqual([attempts[0], attempts[0]]);
  expect(submitted[1]).toEqual(submitted[0]);
  expect(submitted[0].idempotencyKey).toMatch(/^[0-9a-f]{32}$/);

  const rejected = await request.post(tourUrl, { data: { ...submitted[0], tourPwd: '7085' } });
  expect(rejected.status()).toBe(409);
  const conflict = await rejected.json();
  expect(conflict.errorCode).toBe('TOUR_RSV_409_REQUEST_KEY');
  expect(conflict.data ?? null).toBeNull();

  const { tourTel, tourPwd } = submitted[0];
  expect((await request.put(`${tourUrl}/cancel/${attempts[0].tourId}`, { data: { tourTel, tourPwd } })).status()).toBe(200);
  const replay = await request.post(tourUrl, { data: { ...submitted[0], tourTel: '010-9990-8014' } });
  expect(replay.status()).toBe(200);
  expect((await replay.json()).data).toMatchObject({ tourId: attempts[0].tourId, tourSt: 'cancelled', tourTel });

  const concurrent = {
    ...submitted[0], idempotencyKey: '2'.repeat(32),
    tourStartAt: `${seoulDayAfter(25)}T09:00`, tourEndAt: `${seoulDayAfter(25)}T10:00`,
  };
  const results = await Promise.all([concurrent, concurrent].map(data => request.post(tourUrl, { data })));
  expect(results.map(result => result.status())).toEqual([200, 200]);
  const [first, second] = await Promise.all(results.map(result => result.json()));
  expect(first.data.tourId).toBe(second.data.tourId);
  expect(first.data.tourId).not.toBe(attempts[0].tourId);
});

test('finds the exact previous tour after reload and asks for its credentials again', async ({ page, request }) => {
  const tourUrl = origin + '/api/tour-reservations';
  const date = seoulDayAfter(26);
  let submitted;
  let committed;
  await page.route(tourUrl, async route => {
    if (route.request().method() !== 'POST') return route.continue();
    submitted = route.request().postDataJSON();
    const response = await route.fetch();
    committed = (await response.json()).data;
    await route.abort();
  });
  await page.goto(`${origin}/reservations/tour/create?buildingId=8000&roomId=9201&startAt=${date}T09:00&endAt=${date}T10:00`);
  await expect(page.getByRole('button', { name: '09:00~10:00', exact: true })).toHaveAttribute('aria-pressed', 'true');
  await page.getByPlaceholder('방문자 이름').fill('복구 테스트 방문자');
  await page.getByPlaceholder('010-0000-0000').fill('01099908015');
  await page.getByPlaceholder('조회·취소 시 사용').fill('5178');
  await page.getByRole('button', { name: /예약 신청/ }).click();
  await page.getByRole('button', { name: '예', exact: true }).click();
  await expect(page.getByRole('alert').filter({ hasText: '예약 결과를 확인하지 못했습니다.' })).toBeVisible();
  expect(committed?.tourId).toEqual(expect.any(Number));
  const { idempotencyKey, ...visit } = submitted;
  const pendingKey = () => page.evaluate(() => sessionStorage.getItem('uniplace.pending-tour-request'));
  expect(await pendingKey()).toBe(idempotencyKey);
  expect(await pendingKey()).toMatch(/^[0-9a-f]{32}$/);

  const otherDate = seoulDayAfter(27);
  const anotherVisit = await request.post(tourUrl, {
    data: { ...visit, tourStartAt: `${otherDate}T09:00`, tourEndAt: `${otherDate}T10:00` },
  });
  expect(anotherVisit.status()).toBe(200);
  const otherTourId = (await anotherVisit.json()).data.tourId;

  await page.reload();
  await page.getByRole('button', { name: '이전 신청 확인' }).click();
  await expect(page).toHaveURL(`${origin}/reservations/tour/list`);
  const phone = page.getByPlaceholder('연락처 (예: 010-0000-0000)');
  const password = page.getByPlaceholder('비밀번호 4자리');
  await expect(phone).toHaveValue('');
  await expect(password).toHaveValue('');
  await phone.fill('010 9990 8015');
  await password.fill('8073');
  await page.getByRole('button', { name: '이전 신청 확인' }).click();
  await expect(page.getByRole('alert')).toHaveText('방문 예약을 찾을 수 없습니다.');
  expect(await pendingKey()).toBe(idempotencyKey);

  await password.fill(visit.tourPwd);
  const recoveryResponse = page.waitForResponse(response => response.url() === `${tourUrl}/recover` && response.ok());
  await page.getByRole('button', { name: '이전 신청 확인' }).click();
  expect((await recoveryResponse).headers()['cache-control']).toBe('no-store');
  await expect(page.getByText('이전 신청 결과')).toBeVisible();
  await expect(page.getByText(`예약 #${committed.tourId}`, { exact: true })).toBeVisible();
  await expect(page.getByText(`예약 #${otherTourId}`, { exact: true })).toHaveCount(0);
  expect(await pendingKey()).toBeNull();

  const otherContact = await request.post(tourUrl + '/recover', {
    data: { idempotencyKey, tourTel: '010 9990 8016', tourPwd: visit.tourPwd },
  });
  expect(otherContact.status()).toBe(404);
  page.on('dialog', dialog => dialog.accept());
  await page.getByRole('button', { name: '예약 취소', exact: true }).click();
  await expect(page.getByText('취소됨', { exact: true })).toBeVisible();
  await expect(page.getByText(`예약 #${otherTourId}`, { exact: true })).toHaveCount(0);
});

test('shares the tour credential attempt limit across lookup, recovery and cancellation', async ({ request }) => {
  const tourUrl = origin + '/api/tour-reservations';
  const credentials = { tourTel: '010-7000-0001', tourPwd: '1234' };
  const lookup = data => request.post(tourUrl + '/lookup', { data });
  const valid = await lookup(credentials);
  expect(valid.status()).toBe(200);
  const [{ tourId }] = (await valid.json()).data.content;
  const cancel = data => request.put(tourUrl + '/cancel/' + tourId, { data });
  const recover = data => request.post(tourUrl + '/recover', { data: { ...data, idempotencyKey: 'c'.repeat(32) } });

  const rejected = await Promise.all(Array.from({ length: 9 }, (_, i) => {
    const data = { tourTel: i % 2 ? credentials.tourTel : '０１０７００００００１', tourPwd: '9025' };
    if (i === 0) return recover(data);
    return i % 2 ? cancel(data) : lookup(data);
  }));
  expect(rejected.map(response => response.status())).toEqual([404, ...Array(8).fill(400)]);

  const blocked = await Promise.all([lookup(credentials), cancel(credentials), recover(credentials)]);
  for (const response of blocked) {
    expect(response.status()).toBe(429);
    expect(response.headers()['retry-after']).toBe('900');
    expect((await response.json()).errorCode).toBe('TOUR_RSV_429');
  }
  const anotherGuest = await lookup({ tourTel: '010-7000-0002', tourPwd: '2345' });
  expect(anotherGuest.status()).toBe(200);
});

test('filters the verified visitor’s full tour history and refreshes the selected status after cancellation', async ({ page, request }) => {
  const url = origin + '/api/tour-reservations/lookup';
  const unauthenticated = await request.post(url, {
    params: { status: 'requested' }, data: { tourTel: '010-9990-8011', tourPwd: '9033' },
  });
  expect(unauthenticated.status()).toBe(400);

  await page.goto(origin + '/reservations/tour/list');
  const phone = page.getByPlaceholder('연락처 (예: 010-0000-0000)');
  await phone.fill('01099908011');
  await page.getByPlaceholder('비밀번호 4자리').fill('7152');
  await page.getByRole('button', { name: /조회/ }).click();
  await expect(page.getByText('총 13건', { exact: true })).toBeVisible();
  await expect(page.getByText('예약 #96001', { exact: true })).toHaveCount(0);
  await expect(page.getByRole('button', { name: '다음', exact: true })).toBeEnabled();

  await page.getByRole('button', { name: '대기', exact: true }).click();
  await expect(page.getByText('총 1건', { exact: true })).toBeVisible();
  await expect(page.getByText('예약 #96001', { exact: true })).toBeVisible();
  await expect(page.getByText('예약 #96002', { exact: true })).toHaveCount(0);
  await expect(page.getByRole('button', { name: '다음', exact: true })).toBeDisabled();

  page.on('dialog', dialog => dialog.accept());
  await page.getByRole('button', { name: '예약 취소', exact: true }).click();
  await expect(page.getByText('조회된 예약이 없습니다.')).toBeVisible();
  await expect(page.getByRole('button', { name: '대기', exact: true })).toHaveAttribute('aria-pressed', 'true');
  await page.getByRole('button', { name: '취소', exact: true }).click();
  await expect(page.getByText('예약 #96001', { exact: true })).toBeVisible();
  await phone.fill('010-9990-8012');
  await expect(page.getByText('예약 #96001', { exact: true })).toHaveCount(0);
});

test('recommendations follow the authenticated buyer, net purchases and current stock @room-service', async ({ page, browser }) => {
  const other = await browser.newPage();
  try {
    const [buyerToken, otherToken] = await Promise.all([login(page, 'booking-cart'), login(other, 'booking-a')]);
    const headers = { Authorization: 'Bearer ' + buyerToken };
    const path = origin + '/api/ai/chat/agent-chatbot';
    const data = { prompt: '룸서비스 상품 추천해줘', userId: 'booking-a' };
    const ask = async (tab, token) => {
      const response = await tab.request.post(path, { headers: { Authorization: 'Bearer ' + token }, data });
      expect(response.status()).toBe(200);
      const result = (await response.json()).data;
      expect(result.buttons).toContainEqual(expect.objectContaining({ url: '/me?tab=roomservice' }));
      return result.answer;
    };
    // A user ID in the body must not override the authenticated buyer.
    const buyer = await ask(page, buyerToken);
    expect(buyer).toContain('Room checkout fixture · 3,500원 (내 구매 수량 2개)');
    expect(buyer).not.toContain('9개');
    expect(await ask(other, otherToken)).toContain('Room checkout fixture · 3,500원 (내 구매 수량 9개)');

    const create = await page.request.post(origin + '/api/orders', {
      headers, data: {
        buildingId: 1, items: [{ prodId: 976890, orderQuantity: 10 }],
        expectedTotalPrice: 35000, idempotencyKey: 'fixture-stock-reservation',
      },
    });
    expect(create.status()).toBe(200);
    const { orderId } = (await create.json()).data;
    const soldOut = await ask(other, otherToken);
    expect(soldOut).not.toContain('Room checkout fixture');
    expect(soldOut).not.toContain('다시 시도');
    const cancel = await page.request.patch(origin + '/api/orders/' + orderId + '/cancel', { headers });
    expect(cancel.status()).toBe(200);
    expect(await ask(page, buyerToken)).toBe(buyer);

    await page.getByRole('button', { name: 'AI 챗봇 열기' }).click();
    await page.getByRole('button', { name: data.prompt, exact: true }).click();
    await expect(page.getByText(/Room checkout fixture.*내 구매 수량 2개/)).toBeVisible();
    await page.getByRole('button', { name: /룸서비스 바로가기/ }).click();
    await expect(page).toHaveURL(origin + '/me?tab=roomservice');
    await expect(page.getByRole('dialog', { name: /챗봇/ })).not.toBeVisible();
    await expect(page.getByRole('heading', { name: '룸서비스', exact: true })).toBeVisible();
    await expect(page.getByRole('button', { name: 'Uniplace A' })).toBeVisible();
    await expect(page.getByRole('button', { name: '장바구니 담기', exact: true })).toBeVisible();
  } finally {
    await other.close();
  }
});

test('home cards link to an anonymous thread without exposing the owner @contracts', async ({ page, browser }) => {
  const duplicates = [];
  page.on('console', message => {
    if (message.text().includes('same key')) duplicates.push(message.text());
  });
  await page.goto(origin + '/');
  const title = 'Private community fixture';
  const card = page.getByRole('link', { name: /Private community fixture/ });
  await expect(card).toHaveAttribute('href', '/community/976811');
  await expect(card).toContainText('익명(글쓴이)');
  await expect(page.getByRole('link', { name: /Service launch guide/ })).toHaveAttribute('href', '/support/notice/1');
  expect(duplicates).toEqual([]);
  const detail = page.waitForResponse(r => new URL(r.url()).pathname === '/api/boards/976811');
  await card.focus();
  await page.keyboard.press('Enter');
  const guest = (await (await detail).json()).data;
  expect(guest.mine).toBe(false);
  expect(guest).not.toHaveProperty('realUserId');
  expect(guest).not.toHaveProperty('realUserNickname');
  await expect(page.getByRole('heading', { name: title })).toBeVisible();
  await expect(page.locator('article strong').filter({ hasText: 'Anonymous post' })).toBeVisible();
  await expect(page.getByText('익명1', { exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: '수정', exact: true })).toHaveCount(0);
  const reader = await browser.newPage();
  try {
    await Promise.all([login(page, 'booking-a'), login(reader, 'booking-b')]);
    for (const tab of [page, reader]) {
      await tab.goto(origin + '/community/976811');
      await expect(tab.getByText('Anonymous answer', { exact: true })).toBeVisible();
      await expect(tab.getByRole('button', { name: '수정', exact: true })).toHaveCount(1);
    }
    const editPost = tab => tab.locator('article').getByRole('button', { name: '수정', exact: true });
    await expect(editPost(page)).toHaveCount(1);
    await expect(editPost(reader)).toHaveCount(0);
  } finally {
    await reader.close();
  }
});

test('an urgent complaint and a retried answer each notify the correct recipient once @contracts', async ({ page, browser }) => {
  const admin = await browser.newPage();
  try {
    const [tenantToken, adminToken] = await Promise.all([login(page, 'booking-a'), login(admin, 'booking-admin')]);
    const tenant = { Authorization: 'Bearer ' + tenantToken };
    const title = '주방 안전 신고';
    const response = await page.request.post(origin + '/api/complains', {
      headers: tenant,
      data: { code: 'COMP_SAFETY', compTitle: title, compCtnt: '복도에서 가스 냄새가 납니다.' },
    });
    expect(response.ok()).toBeTruthy();
    const { compId } = (await response.json()).data;
    const path = '/admin/support/complain/' + compId;
    const notices = async () => {
      const unread = await admin.request.get(origin + '/api/notifications/unread', {
        headers: { Authorization: 'Bearer ' + adminToken }, params: { size: 100 },
      });
      expect(unread.ok()).toBeTruthy();
      return (await unread.json()).data.notifications.content.filter(item => item.urlPath === path);
    };
    await expect.poll(notices, { timeout: 15000 }).toHaveLength(1);
    const [notice] = await notices();
    expect(notice.code).toBe('COMP_URGENT');
    expect(notice.targetId).toBe(compId);
    expect(notice.senderId).toBeFalsy();
    expect(notice.message).not.toMatch(/booking-a|userId|compId|가스|주방/);

    const own = await page.request.get(origin + '/api/complains/' + compId, { headers: tenant });
    expect(own.ok()).toBeTruthy();
    const detail = (await own.json()).data;
    expect(detail.importance).toBeFalsy();
    expect(detail.aiReason).toBeFalsy();

    await admin.getByRole('button', { name: '알림', exact: true }).click();
    await admin.getByRole('button', { name: /알림 전체 보기/ }).click();
    await admin.getByText('긴급 민원이 접수되었습니다. 즉시 확인해 주세요.', { exact: true }).first().click();
    await expect(admin).toHaveURL(origin + path);
    await expect(admin.getByText('알림 전체보기', { exact: true })).not.toBeVisible();
    await expect(admin.getByText(title, { exact: true })).toBeVisible();
    await expect(admin.getByText(/중요도: 긴급/)).toBeVisible();

    const answer = '담당자가 현장에 도착했습니다.';
    const endpoint = origin + '/api/complains/' + compId;
    await admin.getByRole('combobox', { name: '처리상태' }).selectOption('in_progress');
    const draft = admin.getByRole('textbox', { name: '답변 내용' });
    await draft.fill(answer);
    // The first response is lost after Spring commits the answer and its notification.
    await admin.route(endpoint + '/reply', async route => {
      const saved = await route.fetch();
      expect(saved.status()).toBe(200);
      expect((await saved.json()).data.compSt).toBe('in_progress');
      await route.abort('failed');
    }, { times: 1 });
    const send = admin.getByRole('button', { name: '답변 등록', exact: true });
    await send.click();
    await expect(admin.getByText(/저장 결과를 확인하지 못했습니다/)).toBeVisible();
    await expect(draft).toHaveValue(answer);
    const closed = await admin.request.patch(endpoint + '/status', {
      headers: { Authorization: 'Bearer ' + adminToken },
      data: { compSt: 'resolved', expectedCompSt: 'in_progress' },
    });
    expect(closed.ok()).toBeTruthy();
    await send.click();
    await expect(admin.getByRole('button', { name: '답변 수정', exact: true })).toBeDisabled();
    await expect(admin.getByRole('combobox', { name: '처리상태' })).toHaveValue('resolved');

    const inbox = await page.request.get(origin + '/api/notifications/unread', { headers: tenant });
    expect(inbox.ok()).toBeTruthy();
    const replyPath = '/support/complain/' + compId;
    const replies = (await inbox.json()).data.notifications.content.filter(item => item.urlPath === replyPath);
    expect(replies).toHaveLength(1);
    expect(replies[0]).toMatchObject({ code: 'COMP_REPLIED', targetId: compId });
    expect(replies[0].message).not.toContain(answer);
    await page.getByRole('button', { name: '알림', exact: true }).click();
    await page.getByRole('button', { name: /알림 전체 보기/ }).click();
    await page.getByText('접수하신 민원에 답변이 등록되었습니다.', { exact: true }).first().click();
    await expect(page).toHaveURL(origin + replyPath);
    await expect(page.getByText(answer, { exact: true })).toBeVisible();
    await expect(page.getByText('처리완료', { exact: true })).toBeVisible();
    await expect(page.getByRole('textbox', { name: '답변 내용' })).toHaveCount(0);
  } finally {
    await admin.close();
  }
});

test('the author and current administrator can open a private question photo after an upload retry @contracts', async ({ page, browser }) => {
  const admin = await browser.newPage();
  const reader = await browser.newPage();
  const png = Buffer.from(
    'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=',
    'base64'
  );
  try {
    const [, , readerToken] = await Promise.all([
      login(page, 'booking-a'), login(admin, 'booking-admin'), login(reader, 'booking-b'),
    ]);
    page.on('dialog', prompt => prompt.accept());
    await page.goto(origin + '/support/qna/write');
    await page.getByRole('combobox').selectOption('QNA_FACILITY');
    await page.getByPlaceholder('제목을 입력하세요.').fill('창문 수리 문의');
    await page.getByPlaceholder('문의 내용을 입력하세요.').fill('창문 손잡이의 수리 방법을 문의합니다.');
    await page.getByLabel('사진 첨부').setInputFiles({ name: 'fixture.png', mimeType: 'image/png', buffer: png });
    const posts = [];
    page.on('request', request => {
      if (request.method() === 'POST' && request.url().endsWith('/api/qna')) posts.push(request.url());
    });
    await page.route('**/api/files', route => route.fulfill({ status: 503, json: { success: false } }), { times: 1 });
    const question = page.waitForResponse(r => r.request().method() === 'POST' && r.url().endsWith('/api/qna'));
    await page.getByRole('button', { name: '등록', exact: true }).click();
    const { qnaId } = (await (await question).json()).data;
    const uploaded = page.waitForResponse(r => r.request().method() === 'POST' && r.url().endsWith('/api/files') && r.ok());
    await page.getByRole('button', { name: '사진 다시 업로드' }).click();
    const [photo] = (await (await uploaded).json()).data.files;
    expect(photo.filePath).toBeFalsy();
    expect(photo.viewUrl).toBe('/files/' + photo.fileId + '/view');
    await page.waitForURL(origin + '/support/qna');
    expect(posts).toHaveLength(1);
    for (const tab of [page, admin]) {
      await tab.goto(origin + '/support/qna/' + qnaId);
      await expect(tab.getByRole('img', { name: 'fixture.png' })).toHaveAttribute('src', /^blob:/);
      const [download] = await Promise.all([
        tab.waitForEvent('download'),
        tab.getByRole('button', { name: '다운로드', exact: true }).click(),
      ]);
      expect(download.suggestedFilename()).toBe('fixture.png');
      const chunks = [];
      for await (const chunk of await download.createReadStream()) chunks.push(chunk);
      expect(Buffer.concat(chunks)).toEqual(png);
    }
    const headers = { Authorization: 'Bearer ' + readerToken };
    for (const path of [photo.viewUrl, photo.downloadUrl]) {
      const url = origin + '/api' + path;
      expect((await reader.request.get(url)).status()).toBe(401);
      expect((await reader.request.get(url, { headers })).status()).toBe(403);
    }
  } finally {
    await Promise.all([admin.close(), reader.close()]);
  }
});

test('review chat uses the room and rating filters and returns only public data', async ({ page }) => {
  const token = await login(page, 'booking-review');
  const headers = { Authorization: 'Bearer ' + token };
  const created = await page.request.post(origin + '/api/reviews', {
    headers, multipart: { roomId: '9202', rating: '4', reviewTitle: 'Courtyard view' },
  });
  expect(created.status()).toBe(200);
  const ask = async minRating => {
    const response = await page.request.post(origin + '/api/ai/chat/agent-chatbot', {
      headers, data: {
        intent: 'REVIEW_INFO', prompt: '이 방의 리뷰를 보여줘',
        slots: { roomId: 9202, minRating, sortBy: 'like_count', items: [{ title: 'Forged title' }] },
      },
    });
    expect(response.status()).toBe(200);
    return (await response.json()).data;
  };
  const result = await ask(4);
  expect(result.metadata.count).toBe(1);
  expect(result.answer).toContain('Directory fixture 8000 202호');
  expect(result.answer).toContain('Courtyard view');
  expect(result.answer).toContain('좋아요: 0');
  expect(result.answer).not.toMatch(/booking-review|Forged title/);
  expect((await ask(5)).metadata.count).toBe(0);
});

test('residents can review their room and only administrators see the account ID @contracts', async ({ page, browser }) => {
  const reader = await browser.newPage();
  const admin = await browser.newPage();
  const title = 'Quiet courtyard fixture';
  const list = origin + '/community?tab=REVIEW';
  try {
    const [token] = await Promise.all([
      login(page, 'booking-a'), login(reader, 'booking-b'), login(admin, 'booking-admin'),
    ]);
    await page.goto(origin + '/reviews/write');
    await page.getByRole('combobox', { name: '리뷰 작성할 방' }).selectOption({ index: 1 });
    await page.getByRole('button', { name: '별점 4점' }).click();
    await page.getByPlaceholder('제목을 입력하세요 (선택)').fill(title);
    const saved = page.waitForResponse(r => r.url().endsWith('/api/reviews') && r.request().method() === 'POST');
    await page.getByRole('button', { name: '리뷰 등록' }).click();
    expect((await saved).status()).toBe(200);
    await page.waitForURL(origin + '/reviews/my');
    const mine = await page.request.get(origin + '/api/reviews/my', {
      headers: { Authorization: 'Bearer ' + token },
    });
    const review = (await mine.json()).data.content.find(row => row.reviewTitle === title);
    expect(review.mine).toBe(true);
    expect(review).not.toHaveProperty('realUserId');
    const url = origin + '/reviews/' + review.reviewId;
    const guest = (await (await page.request.get(origin + '/api/reviews/' + review.reviewId)).json()).data;
    expect(guest.mine).toBe(false);
    expect(guest.userId).toBe('입주자');
    expect(guest).not.toHaveProperty('realUserId');
    await page.goto(origin + '/reviews/write?roomId=' + review.roomId);
    await page.getByRole('link', { name: '내 리뷰 보기' }).click();
    await expect(page).toHaveURL(url);
    await expect(page.getByRole('button', { name: '수정', exact: true })).toBeVisible();
    await page.goto(origin + '/rooms/' + review.roomId);
    await page.getByRole('button', { name: '내 리뷰 보기' }).click();
    const ownDialog = page.getByRole('dialog', { name: '리뷰 상세' });
    await expect(ownDialog.getByRole('button', { name: '수정', exact: true })).toBeVisible();
    await ownDialog.getByRole('button', { name: '리뷰 닫기' }).click();
    await reader.goto(list);
    await reader.getByRole('row').filter({ hasText: title }).getByText(title).click();
    const dialog = reader.getByRole('dialog', { name: '리뷰 상세' });
    await expect(dialog).toBeVisible();
    await expect(dialog.getByRole('button', { name: /수정|삭제/ })).toHaveCount(0);
    const liked = reader.waitForResponse(r => r.url().endsWith('/reviews/' + review.reviewId + '/likes'));
    await dialog.getByRole('button', { name: '좋아요 0' }).click();
    expect((await liked).status()).toBe(200);
    await reader.goto(url);
    await expect(reader.getByRole('button', { name: /좋아요 1/ })).toBeVisible();
    await expect(reader.getByRole('button', { name: /수정|삭제/ })).toHaveCount(0);
    await admin.goto(list);
    const row = admin.getByRole('row').filter({ hasText: title });
    admin.on('dialog', prompt => prompt.accept());
    const deleted = admin.waitForResponse(r => r.request().method() === 'DELETE');
    await row.getByRole('button', { name: '삭제' }).click();
    const result = await deleted;
    expect(new URL(result.url()).pathname).toBe('/api/admin/reviews/' + review.reviewId);
    expect(result.status()).toBe(200);
    await expect(row).toHaveCount(0);
    await page.reload();
    await expect(page.getByRole('button', { name: /리뷰 작성/ })).toBeEnabled();
  } finally {
    await Promise.all([reader.close(), admin.close()]);
  }
});

test('admin sees a concurrent purchase before changing building stock @contracts', async ({ page, browser }) => {
  const buyer = await browser.newPage();
  try {
    const [, token] = await Promise.all([login(page, 'booking-admin'), login(buyer, 'booking-b')]);
    const headers = { Authorization: 'Bearer ' + token };
    await page.goto(origin + '/admin/roomservice/room_products');
    await page.getByPlaceholder('ID / 상품명 / 설명 / 제휴사').fill('Room checkout fixture');
    const product = page.getByRole('row').filter({ hasText: 'Room checkout fixture' });
    await product.getByRole('button', { name: '재고편집' }).click();
    const first = page.getByRole('group', { name: 'Uniplace A', exact: true });
    const other = page.getByRole('group', { name: 'Uniplace B', exact: true });
    await expect(first.getByRole('spinbutton')).toHaveValue('10');
    await first.getByRole('spinbutton').fill('12');
    await expect(other.getByText('미등록')).toBeVisible();
    await other.getByRole('spinbutton').fill('0');

    const purchase = await buyer.request.post(origin + '/api/orders', { headers, data: {
      buildingId: 1, items: [{ prodId: 976890, orderQuantity: 2 }],
      expectedTotalPrice: 7000, idempotencyKey: 'admin-stock-edit-fixture',
    } });
    expect(purchase.status()).toBe(200);
    const { orderId } = (await purchase.json()).data;
    const save = async (row, building) => {
      const reply = page.waitForResponse(r => r.request().method() === 'PUT'
        && r.url().endsWith('/admin/products/976890/building-stocks/' + building));
      await row.getByRole('button', { name: '저장' }).click();
      return reply;
    };
    const conflict = await save(first, 1);
    expect(conflict.request().postDataJSON()).toEqual({ stock: 12, expectedStock: 10 });
    expect(conflict.status()).toBe(409);
    await expect(first.getByRole('alert')).toContainText('재고가 변경되었습니다');
    await expect(first.getByRole('spinbutton')).toHaveValue('8');
    await expect(product).toContainText('합계 8');
    await expect(other.getByRole('spinbutton')).toHaveValue('0');
    const insert = await save(other, 2);
    expect(insert.request().postDataJSON()).toEqual({ stock: 0, expectMissing: true });
    expect(insert.status()).toBe(200);
    await expect(other.getByRole('status')).toContainText('저장 완료');
    const cancel = await buyer.request.patch(origin + '/api/orders/' + orderId + '/cancel', { headers });
    expect(cancel.status()).toBe(200);
    const final = await buyer.request.get(origin + '/api/products/976890/building-stocks/1');
    expect((await final.json()).data.stock).toBe(10);
  } finally {
    await buyer.close();
  }
});

test('adds two products together and keeps edits made during payment preparation @contracts', async ({ page }) => {
  const token = await login(page, 'booking-b');
  const headers = { Authorization: 'Bearer ' + token };
  page.on('dialog', dialog => dialog.accept());
  await page.goto(origin + '/me?tab=roomservice');
  const add = page.getByRole('button', { name: '+', exact: true });
  await add.nth(0).click();
  await add.nth(1).click();
  const batch = page.waitForResponse(r => r.url().endsWith('/cart/items/batch'));
  await page.getByRole('button', { name: '장바구니 담기 (2개)' }).click();
  const response = await batch;
  expect(response.status()).toBe(200);
  expect(response.request().postDataJSON().items).toHaveLength(2);
  const { data: cart } = await response.json();
  expect(cart.items).toHaveLength(2);
  expect(cart.totalQuantity).toBe(2);
  await page.getByRole('button', { name: /장바구니 보기/ }).click();
  await page.getByRole('button', { name: /주문 정보 입력/ }).click();
  await expect(page.locator('input[name=name]')).toHaveValue('booking-b');
  await expect(page.locator('select').filter({ hasText: '계약된 호실 선택' })).not.toHaveValue('');

  // Simulate an edit from another tab after the order commits. Keep the gateway local.
  let orderId;
  await page.route('**/api/payments/prepare', async route => {
    orderId = route.request().postDataJSON().orderId;
    const edit = await page.request.patch(origin + '/api/cart/items/' + cart.items[0].cartItemId, {
      headers, data: { quantity: 3, expectedRevision: cart.cartRevision },
    });
    expect(edit.status()).toBe(200);
    await route.fulfill({ json: { success: true, data: { redirectPcUrl: origin + '/commerce/orders/' + orderId } } });
  });
  const posted = page.waitForRequest(r => r.url().endsWith('/orders') && r.method() === 'POST');
  const cleanup = page.waitForResponse(r => r.url().includes('/cart/clear') && r.request().method() === 'DELETE');
  await page.getByText('결제 옵션 선택창').click();
  await page.getByText('토스페이', { exact: true }).click();
  await page.getByText('이 수단으로 계속').click();
  await page.getByRole('button', { name: '결제하기', exact: true }).click();
  expect((await posted).postDataJSON().expectedCartRevision).toBe(cart.cartRevision);
  expect((await cleanup).status()).toBe(409);
  await expect(page).toHaveURL(origin + '/commerce/orders/' + orderId);
  const current = await page.request.get(origin + '/api/cart', { headers });
  expect((await current.json()).data.totalQuantity).toBe(4);
  const cancel = await page.request.patch(origin + '/api/orders/' + orderId + '/cancel', { headers });
  expect(cancel.status()).toBe(200);
});

test('recovers a lost checkout response and cancels the single unpaid order @contracts', async ({ page, browser }) => {
  const token = await login(page, 'booking-cart');
  const headers = { Authorization: 'Bearer ' + token };
  const cart = await page.request.post(origin + '/api/cart/items', {
    headers, data: { prodId: 976890, quantity: 2, buildingId: 1 },
  });
  expect(cart.ok()).toBeTruthy();

  const attempts = [];
  const preparations = [];
  // Commit the first POST in Spring, but lose its response before it reaches the tab.
  await page.route('**/api/orders', async route => {
    if (route.request().method() !== 'POST') return route.continue();
    const response = await route.fetch();
    expect(response.status()).toBe(200);
    const { data } = await response.json();
    attempts.push({ ...route.request().postDataJSON(), orderId: data.orderId });
    if (attempts.length === 1) return route.abort('failed');
    return route.fulfill({ response });
  });
  // Do not contact a payment provider from the browser test.
  await page.route('**/api/payments/prepare', route => {
    preparations.push(route.request().postDataJSON());
    return route.fulfill({ status: 502, json: { message: 'Bad Gateway' } });
  });
  const checkout = async () => {
    await expect(page.locator('input[name=name]')).toHaveValue('booking-cart');
    await expect(page.getByText('Room checkout fixture')).toBeVisible();
    await expect(page.locator('select').filter({ hasText: '계약된 호실 선택' })).not.toHaveValue('');
    await page.getByText('결제 옵션 선택창').click();
    await page.getByText('토스페이', { exact: true }).click();
    await page.getByText('이 수단으로 계속').click();
    await page.getByRole('button', { name: '결제하기', exact: true }).click();
    await expect(page.getByRole('alert')).toBeVisible();
  };
  await page.goto(origin + '/commerce/checkout');
  await checkout();
  expect(attempts).toHaveLength(1);
  expect(preparations).toHaveLength(0);
  await page.reload();
  await checkout();
  await expect(page.getByRole('alert')).toContainText('결제 내역을 먼저 확인해 주세요');
  await expect(page.getByRole('alert')).not.toContainText('Bad Gateway');
  await expect(page.getByRole('button', { name: /결제하기/ })).toBeDisabled();
  expect(attempts).toHaveLength(2);
  expect(attempts[0].idempotencyKey).toMatch(/^[0-9a-f]{32}$/);
  expect(attempts[0].expectedTotalPrice).toBe(7000);
  expect(attempts[1]).toEqual(attempts[0]);
  const { orderId } = attempts[0];
  expect(preparations).toEqual([expect.objectContaining({ orderId, provider: 'TOSS' })]);

  const orders = await page.request.get(origin + '/api/orders/me', { headers });
  const { data } = await orders.json();
  expect(data).toHaveLength(1);
  expect(data[0].orderId).toBe(orderId);
  expect(data[0].roomServiceOrders).toHaveLength(1);
  const serviceId = data[0].roomServiceOrders[0].orderId;
  const adminPath = '/api/admin/room-services/' + serviceId;
  expect((await page.request.get(origin + adminPath, { headers })).status()).toBe(403);
  const admin = await browser.newPage();
  try {
    await login(admin, 'booking-admin');
    const detail = admin.waitForResponse(r => r.url().endsWith(adminPath));
    await admin.goto(origin + '/admin/roomservice/room_orders?orderId=' + serviceId);
    expect((await detail).status()).toBe(200);
    const row = admin.getByRole('row').filter({ hasText: '#' + serviceId });
    await expect(row.getByRole('button', { name: '주문 취소' })).toBeEnabled();
    await expect(row.getByRole('button', { name: '배송 완료 처리' })).toHaveCount(0);
  } finally {
    await admin.close();
  }
  await page.goto(origin + '/commerce/orders/' + orderId);
  const cancel = page.getByRole('button', { name: '주문 취소', exact: true });
  await cancel.click();
  await expect(page.getByText('주문을 취소할까요?')).toBeVisible();
  const cancelled = page.waitForResponse(r => r.url().endsWith('/orders/' + orderId + '/cancel'));
  await cancel.last().click();
  expect((await cancelled).status()).toBe(200);
  await expect(cancel).toHaveCount(0);
  await expect(page.getByText('취소됨', { exact: true }).first()).toBeVisible();
});

test('checks a pending approval from order history without submitting or cancelling it @contracts', async ({ page }) => {
  await page.setViewportSize({ width: 360, height: 760 });
  await login(page, 'booking-payment');
  const writes = [];
  page.on('request', request => {
    if (request.method() !== 'GET' && /\/api\/(payments|orders)\b/.test(request.url())) {
      writes.push(request.method() + ' ' + new URL(request.url()).pathname);
    }
  });
  await page.goto(origin + '/commerce/orders?payment=pending');
  const card = page.getByRole('button', { name: /주문 #976894/ });
  await expect(card).toContainText('결제 확인 중');
  const lookup = page.waitForResponse(response => response.url().endsWith('/api/orders/me'));
  await page.getByRole('button', { name: /새로고침/ }).click();
  expect((await lookup).status()).toBe(200);
  await expect(card).toContainText('결제 확인 중');
  await card.click();
  await expect(page.getByText('결제 확인 중', { exact: true })).toBeVisible();
  const cancel = page.getByRole('button', { name: '주문 취소' });
  await expect(cancel).toHaveCount(0);
  const refresh = page.getByRole('button', { name: '주문 상태 새로고침' });
  await page.route('**/api/orders/976894', route => route.abort('failed'), { times: 1 });
  await refresh.click();
  await expect(page.getByRole('alert')).toContainText('네트워크');
  await expect(cancel).toHaveCount(0);
  await refresh.click();
  await expect(page.getByText('결제 확인 중', { exact: true })).toBeVisible();
  await expect(page.getByRole('alert')).toHaveCount(0);
  await expect(cancel).toHaveCount(0);
  expect(writes).toEqual([]);
});

test('reviews the original rent type from an exact contract link @contracts', async ({ page }) => {
  await login(page, 'booking-admin');
  await page.goto(origin + '/admin/contracts?contractId=976801');
  const dialog = page.getByRole('dialog', { name: '계약 상세/수정' });
  await expect(dialog).toContainText('원계약을 확인');
  await dialog.getByRole('button', { name: '창 닫기' }).click();
  const previous = page.getByRole('row').filter({ hasText: '#976801' });
  const current = page.getByRole('row').filter({ hasText: '#976802' });
  await expect(previous).toContainText('원계약 확인');
  await expect(current).toHaveCount(0);
  await page.getByRole('button', { name: '계약 #976801 필터 해제' }).click();
  await expect(current).toBeVisible();
  await page.getByLabel('계약과 방 유형이 다른 항목만').check();
  await expect(current).toHaveCount(0);
  await expect(previous).toContainText('현재 방 월세');
  await expect(dialog).toHaveCount(0);
});

test('registers adjusted rent and excludes a zero month from tenant checkout @contracts', async ({ page, browser }) => {
  const token = await login(page, 'booking-admin');
  await page.goto(origin + '/admin/contracts?view=monthly');
  const lease = page.getByRole('row').filter({ hasText: '#976803' });
  await expect(lease).toContainText('청구 없음');
  const path = origin + '/api/admin/monthly-charges';
  for (const [month, date, price] of [['2040-02', '2040-02-29', 0], ['2040-03', '2040-03-31', 71000]]) {
    await lease.getByRole('button', { name: '월세 청구 등록' }).click();
    const dialog = page.getByRole('dialog');
    await dialog.getByLabel('청구월').fill(month);
    await dialog.getByLabel('청구 금액(원)').fill(String(price));
    await dialog.getByRole('button', { name: '등록 내용 확인' }).click();
    await expect(dialog).toContainText(date);
    const [result] = await Promise.all([
      page.waitForResponse(r => r.url() === path && r.request().method() === 'POST'),
      dialog.getByRole('button', { name: '등록 확정' }).click(),
    ]);
    expect(result.status()).toBe(200);
    expect((await result.json()).data).toMatchObject({
      contractId: 976803, chargeType: 'rent', billingDt: month, dueDate: date, price,
    });
    await expect(lease).toContainText(date);
  }
  await expect(lease).toContainText('결제 불필요 1건');
  await expect(lease).toContainText('납부 예정 1건');
  const duplicate = await page.request.post(path, {
    headers: { Authorization: 'Bearer ' + token },
    data: { contractId: 976803, billingDt: '2040-02', price: 70000, chargeType: 'rent' },
  });
  expect(duplicate.status()).toBe(409);
  expect((await duplicate.json()).errorCode).toBe('BILLING_CHARGE_EXISTS');
  await page.goto(origin + '/admin/pay/billings');
  const filter = page.getByRole('combobox', { name: '상태', exact: true });
  await filter.selectOption('exempt');
  const invoice = page.getByRole('row').filter({ hasText: '계약 #976803' });
  await expect(invoice).toContainText('2040-02-29');
  await expect(invoice).toContainText('결제 불필요');
  await filter.selectOption('upcoming');
  await expect(invoice).toContainText('71,000원');

  const tenant = await browser.newPage();
  try {
    await login(tenant, 'booking-bill');
    await tenant.goto(origin + '/me?tab=myroom&sub=rent-payment');
    const rent = tenant.getByRole('article').filter({ hasText: '다음 납부 예정' });
    await rent.getByText('월별 청구 내역 (2건)').click();
    await expect(rent.getByText('결제 불필요')).toBeVisible();
    await expect(rent).toContainText('최대 1회');
    await rent.getByRole('checkbox').check();
    await rent.getByRole('button', { name: /납부 횟수 늘리기/ }).click();
    await tenant.getByRole('button', { name: '결제하기', exact: true }).click();
    const review = tenant.getByRole('dialog').getByRole('list', { name: '결제할 월세' });
    await expect(review).toContainText('2040-03');
    await expect(review).toContainText('71,000원');
    await expect(review).not.toContainText('2040-02');

    let preparations = 0;
    await tenant.route('**/api/payments/prepare/monthly-batch', route => {
      preparations += 1;
      return route.abort('failed');
    });
    const dialog = tenant.getByRole('dialog');
    const confirm = dialog.getByRole('button', { name: '선택한 수단으로 결제' });
    await confirm.click();
    await expect(dialog.getByRole('alert')).toContainText('결제 내역을 먼저 확인해 주세요');
    await expect(confirm).toHaveCount(0);
    await dialog.getByRole('button', { name: '결제 상태 새로고침' }).click();
    await expect(dialog).toHaveCount(0);
    await expect(rent.getByRole('checkbox')).not.toBeChecked();
    expect(preparations).toBe(1);
  } finally {
    await tenant.close();
  }
});

test('keeps the rent checkout clear of the mobile chatbot @contracts', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await login(page, 'booking-review');
  await page.goto(origin + '/me?tab=myroom&sub=rent-payment');
  const lease = page.getByRole('article').filter({ hasText: '다음 납부 예정' });
  await lease.getByRole('checkbox').check();
  await lease.getByRole('button', { name: /납부 횟수 늘리기/ }).click();
  const pay = page.getByRole('button', { name: '결제하기', exact: true });
  const chat = page.getByRole('button', { name: 'AI 챗봇 열기' });
  await expect(pay).toBeEnabled();
  await expect(chat).toBeVisible();
  for (const width of [320, 390, 768]) {
    await page.setViewportSize({ width, height: 740 });
    await pay.evaluate((button) => button.scrollIntoView({ block: 'end', behavior: 'instant' }));
    const [target, floating] = await Promise.all([pay.boundingBox(), chat.boundingBox()]);
    expect(target.x + target.width).toBeLessThanOrEqual(floating.x);
    expect(target.height).toBeGreaterThanOrEqual(44);
  }
  await pay.click();
  await expect(page.getByRole('dialog')).toContainText('70,000원');
});

test('opens older tours from admin links and filters the complete list by status', async ({ page }) => {
  await login(page, 'booking-admin');
  const listUrl = `${origin}/admin/reservations/tours`;
  await page.goto(listUrl);
  const table = page.getByRole('table');
  await expect(table.getByRole('row').nth(1)).toBeVisible();
  await expect(table.getByRole('cell', { name: '#1', exact: true })).toHaveCount(0);

  const detailResponse = page.waitForResponse(response => response.url().endsWith('/api/admin/tour-reservations/1'));
  await page.goto(`${listUrl}?tourId=1`);
  expect((await detailResponse).status()).toBe(200);
  const dialog = page.getByRole('dialog', { name: '투어예약 상태 변경' });
  await expect(dialog.getByText('#1', { exact: true })).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(dialog).toHaveCount(0);
  await expect(page).toHaveURL(listUrl);

  const filter = page.getByRole('combobox', { name: '예약 상태' });
  await filter.selectOption('requested');
  const oldTour = table.getByRole('row').filter({ has: page.getByRole('cell', { name: '#1', exact: true }) });
  await expect(oldTour).toBeVisible();
  await oldTour.getByRole('button', { name: '변경', exact: true }).click();
  await dialog.getByRole('button', { name: '취소됨' }).click();
  await dialog.getByRole('button', { name: '저장' }).click();
  await expect(dialog).toHaveCount(0);
  await expect(oldTour).toHaveCount(0);
  await filter.selectOption('cancelled');
  await expect(oldTour).toBeVisible();

  await page.goto(`${listUrl}?tourId=2147483647`);
  await expect(page.getByRole('alert')).toContainText('방문 예약을 찾을 수 없습니다.');
});

test('keeps elapsed and unavailable visits from being confirmed by an administrator', async ({ page }) => {
  const token = await login(page, 'booking-admin');
  const headers = { Authorization: 'Bearer ' + token };
  const dialog = page.getByRole('dialog', { name: '투어예약 상태 변경' });
  const cases = [
    { id: 96100, status: 'requested', error: 'TOUR_RSV_409_STARTED', http: 409, message: '이미 시작된 방문 시간입니다.' },
    { id: 96101, status: 'cancelled', error: 'TOUR_RSV_400_3', http: 400, message: '현재 예약이 불가능한 방 상태입니다.' },
  ];
  for (const visit of cases) {
    const details = origin + '/api/admin/tour-reservations/' + visit.id;
    const change = origin + '/api/admin/tour-reservations/status/' + visit.id;
    await page.goto(origin + '/admin/reservations/tours?tourId=' + visit.id);
    await dialog.getByRole('button', { name: '확정', exact: true }).click();
    const [rejected] = await Promise.all([
      page.waitForResponse(response => response.url().startsWith(change + '?')),
      dialog.getByRole('button', { name: '저장' }).click(),
    ]);
    expect(rejected.status()).toBe(visit.http);
    expect((await rejected.json()).errorCode).toBe(visit.error);
    await expect(dialog.getByRole('alert')).toContainText(visit.message);
    expect((await (await page.request.get(details, { headers })).json()).data.tourSt).toBe(visit.status);

    await dialog.getByRole('button', { name: '완료', exact: true }).click();
    await dialog.getByRole('button', { name: '저장' }).click();
    await expect(dialog).toHaveCount(0);
    expect((await (await page.request.get(details, { headers })).json()).data.tourSt).toBe('ended');
  }
});

test('keeps the landlord identification number out of public property data and the tenant form @contracts', async ({ page, request }) => {
  const token = await login(page, 'booking-a');
  const tenantHeaders = { Authorization: 'Bearer ' + token };
  const contracts = await page.request.get(origin + '/api/contracts/me', {
    headers: tenantHeaders,
  });
  expect(contracts.ok()).toBeTruthy();
  const [{ roomId, buildingId }] = (await contracts.json()).data;
  const paths = ['/api/rooms/' + roomId, '/api/buildings/' + buildingId];
  for (const path of paths) {
    for (const headers of [{}, tenantHeaders]) {
      const response = await request.get(origin + path, { headers });
      expect(response.ok()).toBeTruthy();
      expect((await response.json()).data).not.toHaveProperty('buildingLessorRrn');
    }
  }

  await page.goto(origin + '/contracts/apply?roomId=' + roomId);
  await expect(page.getByRole('heading', { name: '3. 계약 당사자' })).toBeVisible();
  await expect(page.getByRole('textbox', { name: '임대인 주민등록번호' })).toHaveCount(0);
  await expect(page.locator('input[value="000000-*******"], input[value="000000-1234567"]')).toHaveCount(0);

  const adminLogin = await request.post(origin + '/api/auth/login', {
    data: { userEmail: 'booking-admin@example.invalid', userPwd: 'BookingTest2026!' },
  });
  expect(adminLogin.ok()).toBeTruthy();
  const headers = { Authorization: 'Bearer ' + (await adminLogin.json()).data.accessToken };
  for (const path of paths) {
    const adminPath = path.replace('/api/', '/api/admin/');
    const denied = await request.get(origin + adminPath, {
      headers: tenantHeaders,
    });
    expect(denied.status()).toBe(403);
    const response = await request.get(origin + adminPath, { headers });
    expect(response.ok()).toBeTruthy();
    expect((await response.json()).data.buildingLessorRrn).toBe('000000-1234567');
  }
});

test('offers the manual booking sheet when chat recommendations are offline @ai-offline', async ({ page }) => {
  await login(page, 'booking-chat');
  await page.getByRole('button', { name: 'AI 챗봇 열기' }).click();
  const date = seoulDayAfter(4);
  const criteria = bookingCriteria(page);
  await criteria.getByLabel('이용일').fill(date);
  await criteria.getByLabel('이용 인원').fill('4');
  await criteria.getByRole('button', { name: chatQuestion }).click();
  await expect(page.getByText(/공용공간 추천을 불러오지 못했습니다/)).toBeVisible();
  await page.getByRole('button', { name: '예약 시간표 열기' }).click();
  const dialog = spaceDialog(page);
  await expect(dialog.getByLabel('날짜')).toHaveValue(date);
  await expect(dialog.getByRole('spinbutton', { name: /이용 인원/ })).toHaveValue('4');
});

test('keeps the date and manual selection through an AI outage @ai-offline', async ({ page }) => {
  const { date } = await openBookingForm(page);
  await page.getByRole('button', { name: '10:00~12:00', exact: true }).click();
  const [failure] = await Promise.all([
    page.waitForResponse(r => r.url().endsWith('/ai/common-space/recommend')),
    page.getByRole('button', { name: 'AI 시간 추천' }).click(),
  ]);
  expect(failure.status()).toBe(503);
  expect((await failure.json()).errorCode).toBe('AI_RECOMMEND_503');
  const fallback = page.getByText('AI 추천을 불러오지 못했습니다. 시간표에서 직접 선택해 예약할 수 있습니다.');
  await expect(fallback).toBeVisible();
  await expect(page.getByLabel('날짜', { exact: true })).toHaveValue(date);
  await expect(confirm(page)).toBeEnabled();

  // An unresponsive request times out and leaves the already selected slot usable.
  let finishPendingRequest;
  const pendingRequest = new Promise(resolve => { finishPendingRequest = resolve; });
  await page.route('**/api/ai/common-space/recommend', async route => {
    await pendingRequest;
    await route.abort().catch(() => {});
  });
  try {
    await page.getByRole('button', { name: 'AI 시간 추천' }).click();
    await expect(page.getByRole('button', { name: '추천 확인 중…' })).toBeVisible();
    await expect(confirm(page)).toBeEnabled();
    await expect(fallback).toBeVisible({ timeout: 8000 });
    expect((await submit(page)).status()).toBe(200);
  } finally {
    finishPendingRequest();
  }

  await page.goto(origin + '/reservations/space/list');
  page.on('dialog', dialog => dialog.accept());
  const [cancelled] = await Promise.all([
    page.waitForResponse(r => r.url().includes('/space-reservations/cancel/') && r.request().method() === 'PUT'),
    page.getByRole('button', { name: '예약 취소' }).click(),
  ]);
  expect(cancelled.status()).toBe(200);
  await expect(page.getByText('취소됨', { exact: true })).toBeVisible();
});
