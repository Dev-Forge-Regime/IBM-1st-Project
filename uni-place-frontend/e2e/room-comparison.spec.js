import { test, expect } from '@playwright/test';

test.use({ launchOptions: { executablePath: process.env.CHROMIUM_PATH } });

const origin = 'http://127.0.0.1:14174';
const choose = (page, no) => page.getByRole('button', { name: `가람 ${no}호 비교` });

async function mockRooms(page) {
  const content = [1, 2, 3, 4].map(roomId => ({
    roomId, buildingNm: '가람', roomNo: 100 + roomId, rentType: 'monthly_rent',
    roomSt: 'available', roomType: 'one_room', floor: 1, roomSize: 24, parkingCapacity: 0, files: [],
    rentalCosts: { currency: 'KRW', rent: 500000, managementFee: roomId === 1 ? 0 : null },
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
