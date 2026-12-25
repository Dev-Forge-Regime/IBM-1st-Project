import { test, expect } from '@playwright/test';

test.use({ launchOptions: { executablePath: process.env.CHROMIUM_PATH } });

const origin = 'http://127.0.0.1:14174';
const choose = (page, no) => page.getByRole('button', { name: `가람 ${no}호 비교` });

async function mockRooms(page) {
  const content = [1, 2, 3, 4].map(roomId => ({
    roomId, buildingNm: '가람', roomNo: 100 + roomId, rentType: 'monthly_rent',
    roomSt: 'available', roomType: 'one_room', floor: 1, roomSize: 24, parkingCapacity: 0, files: [],
    rentalCosts: { currency: 'KRW', unit: 'major', rent: 500000, managementFee: roomId === 1 ? 0 : null },
  }));
  await page.route(`${origin}/api/**`, route => {
    const path = new URL(route.request().url()).pathname;
    const room = content.find(item => path === `/api/rooms/${item.roomId}`);
    const data = room ?? (path.endsWith('/summary')
      ? { avgRating: 0, reviewCount: 0 }
      : { content: path === '/api/rooms' ? content : [], totalPages: 1, totalElements: 4 });
    return route.fulfill({ json: { success: true, data } });
  });
  return content;
}

for (const width of [390, 1280]) {
  test(`compares up to three rooms at ${width}px without losing zero fees`, async ({ page }) => {
    await page.setViewportSize({ width, height: 840 });
    await mockRooms(page);
    await page.goto(`${origin}/rooms`);
    for (const no of [101, 102, 103]) await choose(page, no).click({ timeout: 8000 });
    await expect(choose(page, 104)).toBeDisabled();
    await page.getByRole('button', { name: '비교표 보기' }).click();
    const dialog = page.getByRole('dialog', { name: '방 비교' });
    await expect(dialog.getByRole('row', { name: /관리비/ }).getByRole('cell')).toHaveText(['0원', '미정', '미정']);
    await expect(dialog.getByRole('link').first()).toHaveAttribute('href', '/rooms/1');
    const differences = dialog.getByRole('checkbox', { name: '차이점만 보기' });
    await differences.check();
    await expect(dialog.getByRole('rowheader')).toHaveText(['관리비']);
    await dialog.getByRole('button', { name: '가람 101호 제외' }).click();
    await expect(dialog.getByText('확인한 방의 비교 항목이 모두 같습니다.')).toBeVisible();
    await differences.uncheck();
    await expect(dialog.getByRole('rowheader', { name: '면적' })).toBeVisible();
    await page.keyboard.press('Escape');
    await expect(choose(page, 104)).toBeEnabled();
    await page.getByText('전체 해제', { exact: true }).click();
    await expect(page.getByText('비교표 보기')).toHaveCount(0);
  });
}

test('restores selections and the active search after a detail visit and refresh', async ({ page }) => {
  const rooms = await mockRooms(page);
  await page.goto(`${origin}/rooms?maxRentPrice=600000`);
  await choose(page, 101).click();
  await page.getByText('102호 · 1층', { exact: true }).click();
  await expect(page).toHaveURL(`${origin}/rooms/2`);
  await choose(page, 102).click();
  await page.getByRole('navigation', { name: '현재 위치' }).getByRole('button', { name: '방 찾기' }).click();
  await expect(page).toHaveURL(`${origin}/rooms?maxRentPrice=600000`);
  await page.reload();
  await expect(choose(page, 102)).toHaveAttribute('aria-pressed', 'true');
  rooms[1].rentalCosts.rent = 510000;
  rooms[1].roomSt = 'contracted';
  rooms[1].roomType = 'two_room';
  await page.getByRole('button', { name: '비교표 보기' }).click();
  const dialog = page.getByRole('dialog', { name: '방 비교' });
  await expect(dialog.getByRole('row', { name: /^월세 / }).getByRole('cell')).toHaveText(['500,000원', '510,000원']);
  await expect(dialog.getByText('계약 중')).toBeVisible();
  await expect(dialog.getByText('투룸')).toBeVisible();
  await dialog.getByRole('button', { name: '닫기' }).click();
  await page.getByRole('button', { name: '전체 해제' }).click();
  await page.reload();
  await expect(choose(page, 101)).toHaveAttribute('aria-pressed', 'false');
});

test('an unavailable room never falls back to stale costs and a failed lookup can be retried', async ({ page }) => {
  await mockRooms(page);
  await page.goto(`${origin}/rooms`);
  for (const no of [101, 102, 103]) await choose(page, no).click();
  await page.route(`${origin}/api/rooms/1`, route => route.fulfill({ status: 404 }));
  await page.route(`${origin}/api/rooms/2`, route => route.fulfill({ status: 503 }));
  await page.getByRole('button', { name: '비교표 보기' }).click();
  const dialog = page.getByRole('dialog', { name: '방 비교' });
  await expect(dialog.getByText(/조회 불가/)).toBeVisible();
  await expect(dialog.getByText(/불러오기 실패/)).toBeVisible();
  await expect(dialog.getByRole('checkbox')).toBeDisabled();
  await expect(dialog.getByText('500,000원')).toHaveCount(1);
  await page.unroute(`${origin}/api/rooms/2`);
  await dialog.getByRole('button', { name: '다시 시도' }).click();
  await expect(dialog.getByRole('link', { name: '가람 102호' })).toBeVisible();
  await dialog.getByRole('button', { name: '1번째 방 제외' }).click();
  await expect(dialog.getByRole('alert')).toHaveCount(0);
  await expect(dialog.getByRole('checkbox')).toBeEnabled();
});

test('management fee limits keep zero, flag missing fees and survive a refresh on mobile', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 840 });
  const rooms = await mockRooms(page);
  await page.goto(`${origin}/rooms?floor=1&page=2`);
  for (const no of [101, 102]) await choose(page, no).click();
  await page.getByRole('button', { name: '예산 설정' }).click();
  await page.getByLabel('관리비 최소').fill('1');
  await page.getByLabel('관리비 최대').fill('0');
  await page.getByRole('button', { name: '예산 적용' }).click();
  await expect(page.getByRole('alert')).toHaveText('관리비 최솟값이 최댓값보다 큽니다.');
  await page.getByLabel('관리비 최소').fill('');
  await page.getByLabel('월세 최대').fill('500,000');
  const request = page.waitForRequest(r => r.url().includes('/api/rooms?') && r.url().includes('maxManageFee=0'));
  await page.getByRole('button', { name: '예산 적용' }).click();
  const params = new URL((await request).url()).searchParams;
  expect(params.get('page')).toBe('1');
  expect(params.get('floor')).toBe('1');
  expect(params.get('maxRentPrice')).toBe('500000');
  expect(params.has('minManageFee')).toBe(false);
  await expect(page).toHaveURL(/maxManageFee=0/);
  await page.reload();
  await expect(page.getByRole('button', { name: '관리비 조건 해제' })).toContainText('0원 이하');
  await expect(page.getByRole('button', { name: 'AI 예산 추천' })).toHaveCount(0);
  rooms[1].rentalCosts.rent = 510000;
  await page.getByRole('button', { name: '비교표 보기' }).click();
  const dialog = page.getByRole('dialog', { name: '방 비교' });
  await expect(dialog.getByText('예산 범위 내')).toBeVisible();
  await expect(dialog.getByText('월세 초과 · 관리비 확인 필요')).toBeVisible();
  await page.keyboard.press('Escape');
  await page.getByRole('button', { name: '관리비 조건 해제' }).click();
  await expect(page).not.toHaveURL(/maxManageFee/);
  await expect(page).toHaveURL(/maxRentPrice=500000/);
  await expect(page).toHaveURL(/floor=1/);
  expect(await page.evaluate(() => document.body.scrollWidth <= innerWidth)).toBe(true);
});

test('signed-in recommendations use only budget fields and recheck live availability before comparison', async ({ page }) => {
  const rooms = await mockRooms(page);
  rooms[1].roomSt = 'contracted';
  rooms[2].rentalCosts.rent = 600001;
  await page.addInitScript(() => localStorage.setItem('access_token', 'fixture'));
  await page.route(`${origin}/api/users/me`, route => route.fulfill({
    json: { success: true, data: { userId: 'tenant', userRole: 'tenant' } },
  }));
  const requests = [];
  await page.route(`${origin}/api/ai/chat/agent-chatbot`, route => {
    requests.push(route.request().postDataJSON());
    if (requests.length === 1) return route.fulfill({ status: 503 });
    const recommendations = [1, 2, 3].map(room_id => ({ room_id }));
    return route.fulfill({ json: { success: true, data: { metadata: { recommendations } } } });
  });
  await page.goto(`${origin}/rooms?maxRentPrice=600000&floor=1&minManageFee=0`);
  await page.getByRole('button', { name: 'AI 예산 추천' }).click();
  await expect(page.getByText('추천을 불러오지 못했습니다. 다시 시도해 주세요.')).toBeVisible();
  expect(requests).toEqual([{ intent: 'ROOM_AVAILABILITY_SEARCH', slots: { maxRentPrice: 600000, minManageFee: 0 } }]);
  await page.getByRole('button', { name: '다시 추천받기' }).click();
  const list = page.getByRole('list', { name: '예산에 맞는 추천 방' });
  await expect(list.getByRole('link')).toHaveText(['가람 101호']);
  await expect(list.getByText('관리비 0원')).toBeVisible();
  await list.getByRole('button', { name: '가람 101호 비교' }).click();
  await page.getByRole('button', { name: '월세 조건 해제' }).click();
  await expect(list).toHaveCount(0);
  await expect(choose(page, 101)).toHaveAttribute('aria-pressed', 'true');
  expect(requests).toHaveLength(2);
});
