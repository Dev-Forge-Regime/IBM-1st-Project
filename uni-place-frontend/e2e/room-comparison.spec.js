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
    await expect(dialog.getByRole('row', { name: /^월 고정비 / }).getByRole('cell'))
      .toHaveText(['500,000원', '미정', '미정']);
    await expect(dialog.getByRole('link').first()).toHaveAttribute('href', '/rooms/1');
    const differences = dialog.getByRole('checkbox', { name: '차이점만 보기' });
    await differences.check();
    await expect(dialog.getByRole('rowheader')).toHaveText(['월 고정비', '관리비']);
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

for (const width of [390, 1280]) {
  test(`recalculates monthly differences on removal and only ranks available rooms at ${width}px`, async ({ page }) => {
    await page.setViewportSize({ width, height: 840 });
    const rooms = await mockRooms(page);
    Object.assign(rooms[0].rentalCosts, { managementFee: 50000, refundableDeposit: 0 });
    Object.assign(rooms[1].rentalCosts, { rent: 530000, managementFee: 0, refundableDeposit: 10000000 });
    Object.assign(rooms[2].rentalCosts, { rent: 490000, managementFee: 40000 });
    await page.goto(`${origin}/rooms`);
    for (const no of [101, 102, 103]) await choose(page, no).click();
    const open = page.getByRole('button', { name: '비교표 보기' });
    await open.click();
    const dialog = page.getByRole('dialog', { name: '방 비교' });
    const costs = dialog.getByRole('row', { name: /^월 고정비 / });
    await expect(costs.getByText('공동 최저')).toHaveCount(2);
    await expect(costs.getByText('+20,000원')).toBeVisible();
    await dialog.getByRole('checkbox').check();
    await dialog.getByRole('button', { name: '가람 102호 제외' }).click();
    await expect(costs.getByText('최저', { exact: true })).toBeVisible();
    await expect(costs.getByText('+20,000원')).toBeVisible();
    await page.keyboard.press('Escape');
    rooms[2].roomSt = 'contracted';
    await open.click();
    await expect(dialog.getByText('계약 중')).toBeVisible();
    await expect(costs.getByRole('cell')).toHaveText(['550,000원', '530,000원']);
    await expect(dialog.getByText(/차액은/)).toHaveCount(0);
    expect(await page.evaluate(() => document.body.scrollWidth <= innerWidth)).toBe(true);
  });
}

for (const width of [390, 1280]) {
  test(`compares the full monthly limit separately from the search filters at ${width}px`, async ({ page }) => {
    await page.setViewportSize({ width, height: 840 });
    const rooms = await mockRooms(page);
    Object.assign(rooms[0].rentalCosts, { managementFee: 50000, refundableDeposit: 10000000 });
    Object.assign(rooms[1].rentalCosts, { rent: 530000, managementFee: 0 });
    rooms[2].rentalCosts.managementFee = -3000;
    await page.goto(`${origin}/rooms?maxRentPrice=530000`);
    for (const no of [101, 102, 103]) await choose(page, no).click();
    const open = page.getByRole('button', { name: '비교표 보기' });
    await open.click();
    const dialog = page.getByRole('dialog', { name: '방 비교' });
    await expect(dialog.getByText('월세 조건 충족')).toHaveCount(3);
    const limit = dialog.getByRole('textbox', { name: /월 고정비 한도/ });
    const row = dialog.getByRole('row', { name: /^월 한도 대비 / });
    const requests = [];
    page.on('request', request => {
      if (request.url().startsWith(`${origin}/api/rooms`)) requests.push(request.url());
    });
    await limit.fill('540,000');
    await expect(row.getByRole('cell')).toHaveText(['10,000원 초과', '10,000원 여유', '비용 확인 필요']);
    await dialog.getByRole('checkbox').check();
    await limit.fill('530000');
    await expect(row.getByRole('cell')).toHaveText(['20,000원 초과', '한도와 일치', '비용 확인 필요']);
    await limit.fill('1_0');
    await expect(limit).toHaveAttribute('aria-invalid', 'true');
    await expect(row).toHaveCount(0);
    await expect(dialog.getByRole('alert')).toContainText('월 고정비 한도');
    await limit.fill('0');
    await expect(row.getByRole('cell')).toHaveText(['550,000원 초과', '530,000원 초과', '비용 확인 필요']);
    await dialog.getByRole('button', { name: '가람 101호 제외' }).click();
    await expect(row.getByRole('cell')).toHaveText(['530,000원 초과', '비용 확인 필요']);
    await dialog.getByRole('button', { name: '한도 지우기' }).click();
    await expect(row).toHaveCount(0);
    await limit.fill('543210');
    await expect(page).toHaveURL(`${origin}/rooms?maxRentPrice=530000`);
    expect(requests).toEqual([]);
    expect(await dialog.evaluate(el => el.scrollWidth <= el.clientWidth)).toBe(true);
    await page.keyboard.press('Escape');
    await open.click();
    await expect(limit).toHaveValue('');
    await expect(row).toHaveCount(0);
  });
}

test('never budgets a short stay, unavailable room or failed lookup as a zero-cost monthly room', async ({ page }) => {
  const rooms = await mockRooms(page);
  Object.assign(rooms[0].rentalCosts, { rent: 0, managementFee: 0 });
  rooms[1].rentType = 'stay';
  rooms[2].roomSt = 'contracted';
  await page.goto(`${origin}/rooms`);
  for (const no of [101, 102, 103]) await choose(page, no).click();
  await page.route(`${origin}/api/rooms/3`, route => route.fulfill({ status: 503 }));
  await page.getByRole('button', { name: '비교표 보기' }).click();
  const dialog = page.getByRole('dialog', { name: '방 비교' });
  await dialog.getByRole('textbox', { name: /월 고정비 한도/ }).fill('0');
  const cells = dialog.getByRole('row', { name: /^월 한도 대비 / }).getByRole('cell');
  await expect(cells).toHaveText(['한도와 일치', '단기 제외', '—']);
  await page.unroute(`${origin}/api/rooms/3`);
  await dialog.getByRole('button', { name: '다시 시도' }).click();
  await expect(cells).toHaveText(['한도와 일치', '단기 제외', '입주 확인 필요']);
});

for (const width of [320, 390, 1280]) {
  test(`respects minimum stays when estimating fixed costs at ${width}px`, async ({ page }) => {
    await page.setViewportSize({ width, height: 840 });
    const rooms = await mockRooms(page);
    rooms[0].rentMin = 12;
    rooms[1].rentMin = 6;
    rooms[2].rentMin = 3;
    Object.assign(rooms[1].rentalCosts, { managementFee: 30000, refundableDeposit: 10000000 });
    Object.assign(rooms[2].rentalCosts, { managementFee: 50000 });
    await page.goto(`${origin}/rooms?maxRentPrice=530000`);
    for (const no of [101, 102, 103]) await choose(page, no).click();
    const open = page.getByRole('button', { name: '비교표 보기' });
    await open.click();
    const dialog = page.getByRole('dialog', { name: '방 비교' });
    const monthly = dialog.getByRole('row', { name: /^월 고정비 / });
    await expect(monthly.getByRole('cell').first()).toContainText('최저');
    const duration = dialog.getByRole('textbox', { name: /예상 거주 기간/ });
    const costs = dialog.getByRole('row', { name: /^\d+개월 고정비 / });
    const gaps = dialog.getByRole('row', { name: /^\d+개월 차액 / });
    const requests = [];
    page.on('request', request => {
      if (request.url().startsWith(`${origin}/api/rooms`)) requests.push(request.url());
    });
    await duration.fill('6');
    await expect(costs.getByRole('cell')).toHaveText(['최소 12개월', '3,180,000원', '3,300,000원']);
    await expect(gaps.getByRole('cell')).toHaveText(['—', '최저', '+120,000원']);
    await expect(monthly.getByRole('cell')).toHaveText(['500,000원', '530,000원최저', '550,000원+20,000원']);
    await dialog.getByRole('textbox', { name: /월 고정비 한도/ }).fill('540000');
    await expect(dialog.getByRole('row', { name: /^월 한도 대비 / }).getByRole('cell'))
      .toHaveText(['—', '10,000원 여유', '10,000원 초과']);
    await dialog.getByRole('checkbox').check();
    expect(await dialog.evaluate(el => el.scrollWidth <= el.clientWidth)).toBe(true);
    await duration.fill('12');
    await expect(costs.getByRole('cell').first()).toHaveText('6,000,000원');
    await expect(gaps.getByRole('cell')).toHaveText(['최저', '+360,000원', '+600,000원']);
    await expect(monthly.getByRole('cell').first()).toContainText('최저');
    await duration.fill('0');
    await expect(duration).toHaveAttribute('aria-invalid', 'true');
    await expect(dialog.getByRole('alert')).toContainText('거주 기간');
    await expect(costs).toHaveCount(0);
    await dialog.getByRole('button', { name: '기간 지우기' }).click();
    await expect(duration).toHaveValue('');
    await duration.fill('6');
    await dialog.getByRole('button', { name: '가람 102호 제외' }).click();
    await expect(costs.getByRole('cell')).toHaveText(['최소 12개월', '3,300,000원']);
    await expect(gaps).toHaveCount(0);
    await expect(monthly.getByText('최저')).toHaveCount(0);
    expect(requests).toEqual([]);
    await expect(page).toHaveURL(`${origin}/rooms?maxRentPrice=530000`);
    await page.keyboard.press('Escape');
    await open.click();
    await expect(duration).toHaveValue('');
    await expect(costs).toHaveCount(0);
  });
}

for (const width of [320, 390, 1280]) {
  test(`a period search is explicit and preserves room filters at ${width}px`, async ({ page }) => {
    await page.setViewportSize({ width, height: 840 });
    const rooms = await mockRooms(page);
    rooms[0].rentMin = 12;
    rooms[1].rentMin = 6;
    const search = [];
    page.on('request', req => {
      const url = new URL(req.url());
      if (url.pathname === '/api/rooms') search.push(Object.fromEntries(url.searchParams));
    });
    await page.goto(`${origin}/rooms?buildingId=7&maxRentPrice=530000&minRoomSize=23&sort=deposit&page=3`);
    for (const no of [101, 102]) await choose(page, no).click();
    const open = page.getByRole('button', { name: '비교표 보기' });
    const dialog = page.getByRole('dialog', { name: '방 비교' });
    await open.click();
    await dialog.getByRole('textbox', { name: '월 고정비 한도' }).fill('543210');
    const duration = dialog.getByRole('textbox', { name: '예상 거주 기간' });
    await duration.fill('6');
    await expect(dialog.getByText('최소 12개월', { exact: true })).toBeVisible();
    const initial = search.length;
    await dialog.getByRole('button', { name: '6개월 월세방 찾기' }).click();
    await expect(dialog).toHaveCount(0);
    await expect.poll(() => search.length).toBe(initial + 1);
    expect(search.at(-1)).toMatchObject({ roomSt: 'available', rentType: 'monthly_rent',
      minRentMin: '1', maxRentMin: '6', page: '1', buildingId: '7', maxRentPrice: '530000',
      minRoomSize: '23', sort: 'deposit' });
    expect(JSON.stringify(search)).not.toContain('543210');
    await expect(page).toHaveURL(/maxRentMin=6/);
    await expect(page).not.toHaveURL(/543210|page=/);
    await page.reload();
    const quick = page.getByRole('region', { name: '자주 쓰는 검색 조건' });
    await expect(quick.getByRole('button', { name: /거주 기간 6개월/ })).toBeVisible();
    // A reload can restore the previous vertical scroll position below the tabs.
    await page.evaluate(() => window.scrollTo({ top: 0, behavior: 'instant' }));
    for (const name of ['방 목록', '공용공간', '건물 목록']) {
      await expect(page.getByRole('button', { name, exact: true })).toBeInViewport({ ratio: 1 });
    }
    await expect(choose(page, 101)).toHaveAttribute('aria-pressed', 'true');
    await page.getByText('102호 · 1층', { exact: true }).click();
    await open.click();
    await expect(duration).toHaveValue('6');
    await expect(dialog.getByRole('textbox', { name: '월 고정비 한도' })).toHaveValue('');
    await duration.fill('12');
    await dialog.getByRole('button', { name: '12개월 월세방 찾기' }).click();
    await expect(page).toHaveURL(/maxRentMin=12/);
    await expect(page).toHaveURL(/buildingId=7/);
    await expect(page).toHaveURL(/maxRentPrice=530000/);
    await quick.getByRole('button', { name: /거주 기간 12개월/ }).click();
    await quick.getByRole('button', { name: '기간 초기화' }).click();
    await expect(page).not.toHaveURL(/RentMin/);
    await expect(page).toHaveURL(/maxRentPrice=530000/);
    await expect.poll(() => Object.keys(search.at(-1)).filter(key => key.endsWith('RentMin'))).toEqual([]);
    expect(await page.evaluate(() => document.body.scrollWidth <= innerWidth)).toBe(true);
  });
}

for (const width of [320, 1280]) {
  test(`estimates the selected stay on cards and rechecks current costs on detail at ${width}px`, async ({ page }) => {
    await page.setViewportSize({ width, height: 840 });
    const rooms = await mockRooms(page);
    for (const room of rooms) room.rentMin = 6;
    Object.assign(rooms[0].rentalCosts, { managementFee: 30000, refundableDeposit: 10000000 });
    Object.assign(rooms[2].rentalCosts, { rent: 0, managementFee: 0 });
    await page.goto(`${origin}/rooms?maxRentMin=6`);
    const amounts = page.getByText(/^6개월 (예상 고정비|거주) /);
    await expect(amounts).toHaveText([
      '6개월 예상 고정비 3,180,000원', '6개월 거주 비용 확인 필요',
      '6개월 예상 고정비 0원', '6개월 거주 비용 확인 필요',
    ]);
    expect(await page.evaluate(() => document.body.scrollWidth <= innerWidth)).toBe(true);

    rooms[0].rentalCosts.managementFee = 50000;
    await page.getByText('101호 · 1층', { exact: true }).click();
    await expect(page).toHaveURL(`${origin}/rooms/1`);
    await expect(amounts).toHaveText('6개월 예상 고정비 3,300,000원');
    await expect(page.getByText('보증금 10,000,000원', { exact: true })).toBeVisible();
    rooms[0].rentMin = 12;
    await page.reload();
    await expect(amounts).toHaveText('6개월 거주 최소 12개월');
    await page.getByRole('navigation', { name: '현재 위치' }).getByText('방 찾기').click();
    await page.getByRole('button', { name: /거주 기간 6개월/ }).click();
    await page.getByRole('button', { name: '기간 초기화' }).click();
    await expect(page).not.toHaveURL(/RentMin/);
    await expect(page.getByText('101호 · 1층', { exact: true })).toBeVisible();
    await expect(amounts).toHaveCount(0);
  });
}

test('monthly quick filter rejects invalid periods and clears when switching to a short stay', async ({ page }) => {
  await mockRooms(page);
  await page.goto(`${origin}/rooms?maxRentMin=1e2&maxRentPrice=0`);
  await expect(page.getByRole('alert')).toContainText('거주 기간');
  await page.getByRole('button', { name: '상세 필터 초기화' }).click();
  const quick = page.getByRole('region', { name: '자주 쓰는 검색 조건' });
  await quick.getByRole('button', { name: '거주 기간' }).click();
  for (const value of ['0', '1.5', '2147483648']) {
    await quick.getByLabel('거주 기간 (개월)').fill(value);
    await quick.getByRole('button', { name: '기간 적용' }).click();
    await expect(quick.getByRole('alert')).toContainText('거주 기간');
    await expect(page).not.toHaveURL(/maxRentMin/);
  }
  await quick.getByLabel('거주 기간 (개월)').fill('3');
  await quick.getByRole('button', { name: '기간 적용' }).click();
  await expect(page).toHaveURL(/maxRentMin=3/);
  await page.getByRole('combobox', { name: '임대 유형' }).selectOption('stay');
  await expect(page).not.toHaveURL(/RentMin/);
  await expect(page).toHaveURL(/rentType=stay/);
  await expect(page).toHaveURL(/maxRentPrice=0/);
});

test('period applies to recommendations only on opt-in and is checked against current room details', async ({ page }) => {
  const rooms = await mockRooms(page);
  rooms.forEach((room, index) => { room.rentMin = [7, null, 6, 3][index]; });
  rooms[2].rentalCosts.managementFee = 30000;
  await page.addInitScript(() => localStorage.setItem('access_token', 'fixture'));
  await page.route(`${origin}/api/users/me`, route => route.fulfill({
    json: { success: true, data: { userId: 'tenant', userRole: 'tenant' } },
  }));
  const requests = [];
  await page.route(`${origin}/api/ai/chat/agent-chatbot`, route => {
    requests.push(route.request().postDataJSON().slots);
    const recommendations = [1, 2, 3, 4].map(room_id => ({ room_id }));
    return route.fulfill({ json: { success: true, data: { metadata: { recommendations } } } });
  });
  await page.goto(`${origin}/rooms?maxRentPrice=530000&maxRentMin=6`);
  await page.getByRole('button', { name: 'AI 예산 추천' }).click();
  const list = page.getByRole('list', { name: '예산에 맞는 추천 방' });
  await expect(list.getByRole('link')).toHaveCount(3);
  await expect(list.getByText(/개월 예상 고정비/)).toHaveCount(0);
  await list.getByRole('link', { name: '가람 103호' }).click();
  await expect(page.getByText('월 고정비 530,000원')).toBeVisible();
  await expect(page.getByText(/개월 예상 고정비/)).toHaveCount(0);
  await page.getByRole('navigation', { name: '현재 위치' }).getByText('방 찾기').click();
  await expect(page).toHaveURL(/maxRentMin=6/);
  await page.getByRole('checkbox', { name: /검색 조건도 적용.*거주 6개월/ }).check();
  await page.getByRole('button', { name: 'AI 맞춤 추천' }).click();
  await expect(list.getByRole('link')).toHaveText(['가람 103호', '가람 104호']);
  await expect(list.getByText(/^최소 계약 /)).toHaveText(['최소 계약 6개월', '최소 계약 3개월']);
  await expect(list.getByText(/^6개월 (예상 고정비|거주) /)).toHaveText([
    '6개월 예상 고정비 3,180,000원', '6개월 거주 비용 확인 필요',
  ]);
  expect(requests).toEqual([{ maxRentPrice: 530000 },
    { maxRentPrice: 530000, rentType: 'monthly_rent', minRentMin: 1, maxRentMin: 6 }]);
  await page.getByRole('button', { name: '입주 가능', exact: true }).click();
  await expect(page).not.toHaveURL(/RentMin/);
  await expect(list).toHaveCount(0);
});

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
  rooms[1].rentalCosts.managementFee = 35000;
  rooms[1].roomSt = 'contracted';
  rooms[1].roomType = 'two_room';
  await page.getByRole('button', { name: '비교표 보기' }).click();
  const dialog = page.getByRole('dialog', { name: '방 비교' });
  await expect(dialog.getByRole('row', { name: /^임대료 / }).getByRole('cell')).toHaveText(['500,000원', '510,000원']);
  await expect(dialog.getByRole('row', { name: /^월 고정비 / }).getByRole('cell'))
    .toHaveText(['500,000원', '545,000원']);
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
  await page.getByLabel('임대료 최대').fill('500,000');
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
  await expect(dialog.getByText('월세·관리비 조건 충족')).toBeVisible();
  await expect(dialog.getByText('월세 초과 · 관리비 확인 필요')).toBeVisible();
  await page.keyboard.press('Escape');
  await page.getByRole('button', { name: '관리비 조건 해제' }).click();
  await expect(page).not.toHaveURL(/maxManageFee/);
  await expect(page).toHaveURL(/maxRentPrice=500000/);
  await expect(page).toHaveURL(/floor=1/);
  expect(await page.evaluate(() => document.body.scrollWidth <= innerWidth)).toBe(true);
});

test('short-stay filters and comparisons label the price without changing the budget', async ({ page }) => {
  const rooms = await mockRooms(page);
  for (const room of rooms) room.rentType = 'stay';
  await page.goto(`${origin}/rooms?rentType=stay&maxRentPrice=500000`);
  await expect(page.getByRole('button', { name: '단기 이용료 조건 해제' })).toContainText('500,000원 이하');
  await expect(page.locator('option[value="rentPrice"]')).toHaveText('단기 이용료 낮은순');
  await page.getByRole('button', { name: '예산 수정' }).click();
  await expect(page.getByLabel('단기 이용료 최대')).toHaveValue('500000');
  await page.getByLabel('단기 이용료 최소').fill('500001');
  await page.getByRole('button', { name: '예산 적용' }).click();
  await expect(page.getByRole('alert')).toHaveText('단기 이용료 최솟값이 최댓값보다 큽니다.');
  await page.getByLabel('단기 이용료 최소').fill('0');
  await page.getByRole('button', { name: '예산 적용' }).click();
  await expect(page).toHaveURL(/minRentPrice=0/);
  await expect(page).toHaveURL(/rentType=stay/);
  await choose(page, 101).click();
  rooms[0].rentalCosts.rent = 510000;
  await page.getByRole('button', { name: '비교표 보기' }).click();
  await expect(page.getByRole('dialog').getByText('단기 이용료 초과')).toBeVisible();
  await page.goto(`${origin}/rooms?rentType=monthly_rent&maxRentPrice=500000`);
  await expect(page.getByRole('button', { name: '월세 조건 해제' })).toContainText('500,000원 이하');
  await expect(page.locator('option[value="rentPrice"]')).toHaveText('월세 낮은순');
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
  await expect(list.getByText('월 고정비 500,000원')).toBeVisible();
  await list.getByRole('button', { name: '가람 101호 비교' }).click();
  await page.getByRole('button', { name: '임대료 조건 해제' }).click();
  await expect(list).toHaveCount(0);
  await expect(choose(page, 101)).toHaveAttribute('aria-pressed', 'true');
  expect(requests).toHaveLength(2);
});

test('mobile search combines quick filters, validates area and keeps them across detail navigation', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 840 });
  await mockRooms(page);
  await page.goto(`${origin}/rooms?maxRentPrice=600000&page=2`);
  const quick = page.getByRole('region', { name: '자주 쓰는 검색 조건' });
  for (const name of ['입주 가능', '반려동물 허용', '주차 가능']) {
    await quick.getByRole('button', { name }).click();
  }
  await quick.getByRole('button', { name: '면적' }).click();
  await quick.getByLabel('최소 면적').fill('25');
  await quick.getByLabel('최대 면적').fill('24');
  await quick.getByRole('button', { name: '면적 적용' }).click();
  await expect(quick.getByRole('alert')).toHaveText('최소 면적이 최대 면적보다 큽니다.');
  await quick.getByLabel('최소 면적').fill('22.75');
  const request = page.waitForRequest(r => r.url().includes('/api/rooms?') && r.url().includes('minRoomSize=22.75'));
  await quick.getByRole('button', { name: '면적 적용' }).click();
  expect(Object.fromEntries(new URL((await request).url()).searchParams)).toMatchObject({
    page: '1', maxRentPrice: '600000', roomSt: 'available', petAllowedYn: 'Y',
    minParkingCapacity: '1', minRoomSize: '22.75', maxRoomSize: '24',
  });
  await page.getByText('101호 · 1층', { exact: true }).click();
  await page.getByRole('navigation', { name: '현재 위치' }).getByRole('button', { name: '방 찾기' }).click();
  await expect(quick.getByRole('button', { name: '주차 가능' })).toHaveAttribute('aria-pressed', 'true');
  await quick.getByRole('button', { name: /면적 22.75~24㎡/ }).click();
  await quick.getByRole('button', { name: '면적 초기화' }).click();
  await expect(page).not.toHaveURL(/RoomSize/);
  await expect(page).toHaveURL(/minParkingCapacity=1/);
  expect(await page.evaluate(() => document.body.scrollWidth <= innerWidth)).toBe(true);
});

test('opted-in matching rechecks filters on detail, fills gaps in rank order and clears outdated results', async ({ page }) => {
  await page.setViewportSize({ width: 320, height: 840 });
  const rooms = await mockRooms(page);
  for (const room of rooms) Object.assign(room, { buildingId: 7, petAllowedYn: 'Y', parkingCapacity: 2 });
  Object.assign(rooms[3].rentalCosts, { rent: 500000, managementFee: 50000 });
  Object.assign(rooms[1].rentalCosts, { rent: 530000, managementFee: 0 });
  rooms[0].parkingCapacity = 0;
  await page.addInitScript(() => localStorage.setItem('access_token', 'fixture'));
  await page.route(`${origin}/api/users/me`, route => route.fulfill({
    json: { success: true, data: { userId: 'tenant', userRole: 'tenant' } },
  }));
  const requests = [];
  await page.route(`${origin}/api/ai/chat/agent-chatbot`, route => {
    requests.push(route.request().postDataJSON());
    const recommendations = [1, 4, 2, 3].map(room_id => ({ room_id }));
    return route.fulfill({ json: { success: true, data: { metadata: { recommendations } } } });
  });
  await page.goto(`${origin}/rooms?buildingId=7&roomType=one_room&minRoomSize=24&maxRentPrice=530000&petAllowedYn=Y&minParkingCapacity=1&sort=deposit`);
  const optIn = page.getByRole('checkbox', { name: /검색 조건도 적용/ });
  await expect(optIn).not.toBeChecked();
  await optIn.check();
  await page.getByRole('button', { name: 'AI 맞춤 추천' }).click();
  const list = page.getByRole('list', { name: '예산에 맞는 추천 방' });
  await expect(list.getByRole('link')).toHaveText(['가람 104호', '가람 102호', '가람 103호']);
  // The cap applies to rent alone, so fees may reverse the monthly cost order.
  const cards = list.getByRole('listitem');
  await expect(cards.nth(0).getByText('월 고정비 550,000원')).toBeVisible();
  await expect(cards.nth(1).getByText('월 고정비 530,000원')).toBeVisible();
  await expect(cards.nth(2).getByText('월 고정비 미정')).toBeVisible();
  expect(await page.evaluate(() => document.body.scrollWidth <= innerWidth)).toBe(true);
  expect(requests).toEqual([{ intent: 'ROOM_AVAILABILITY_SEARCH', slots: {
    buildingId: 7, roomType: 'one_room', minRoomSize: 24, maxRentPrice: 530000, petAllowedYn: 'Y', minParkingCapacity: 1,
  } }]);
  await list.getByRole('button', { name: '가람 104호 비교' }).click();
  await page.getByRole('button', { name: '주차 가능' }).click();
  await expect(list).toHaveCount(0);
  await expect(optIn).not.toBeChecked();
  await expect(choose(page, 104)).toHaveAttribute('aria-pressed', 'true');
  expect(requests).toHaveLength(1);
});

for (const width of [390, 1280]) {
  test(`keeps deposits separate and short stays out of monthly totals at ${width}px`, async ({ page }) => {
    await page.setViewportSize({ width, height: 840 });
    const rooms = await mockRooms(page);
    Object.assign(rooms[0].rentalCosts, { managementFee: 50000, refundableDeposit: 10000000 });
    rooms[1].rentType = 'stay';
    rooms[1].rentalCosts.managementFee = 0;
    Object.assign(rooms[2], { rentPrice: 0, manageFee: 0 });
    await page.goto(`${origin}/rooms`);
    await expect(page.getByText('월 고정비 550,000원')).toBeVisible();
    await expect(page.getByText('단기 이용료 500,000원')).toBeVisible();
    await expect(page.getByText('보증금 10,000,000원')).toBeVisible();
    await expect(page.getByText('월 고정비 미정')).toHaveCount(2);
    await expect(page.getByText('월 고정비 500,000원')).toHaveCount(0);
    for (const no of [101, 102, 103]) await choose(page, no).click();
    await page.getByRole('button', { name: '비교표 보기' }).click();
    const dialog = page.getByRole('dialog', { name: '방 비교' });
    await expect(dialog.getByRole('row', { name: /^월 고정비 / }).getByRole('cell'))
      .toHaveText(['550,000원', '해당 없음', '미정']);
    await page.keyboard.press('Escape');
    await page.getByText('101호 · 1층', { exact: true }).click();
    await expect(page.getByText('월 고정비 550,000원')).toBeVisible();
    await expect(page.getByText('보증금 10,000,000원')).toBeVisible();
    await page.goto(`${origin}/rooms/2`);
    await expect(page.getByText('단기 이용료 500,000원')).toBeVisible();
    await expect(page.getByText(/월 고정비/)).toHaveCount(0);
  });
}

test('building room cards keep unknown rent distinct from known zero rent', async ({ page }) => {
  const rooms = await mockRooms(page);
  await page.route(`${origin}/api/buildings/7`, route => route.fulfill({
    json: { success: true, data: { buildingId: 7, buildingNm: '가람', files: [] } },
  }));
  await page.route(`${origin}/api/buildings/7/rooms**`, route => route.fulfill({
    json: { success: true, data: { totalPages: 1, totalElements: 2, content: [
      { ...rooms[0], rentalCosts: null, rentPrice: 0, manageFee: 0 },
      { ...rooms[1], rentPrice: 0, rentalCosts: { ...rooms[1].rentalCosts, rent: null } },
    ] } },
  }));
  await page.goto(`${origin}/buildings/7`);
  await expect(page.getByText('월 고정비 0원')).toBeVisible();
  await expect(page.getByText('월 고정비 미정')).toBeVisible();
  await expect(page.getByText('월세 미정')).toBeVisible();
});
