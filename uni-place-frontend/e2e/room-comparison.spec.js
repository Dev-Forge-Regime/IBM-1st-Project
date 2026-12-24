import { test, expect } from '@playwright/test';

test.use({ launchOptions: { executablePath: process.env.CHROMIUM_PATH } });

for (const width of [390, 1280]) {
  test(`compares up to three rooms at ${width}px without losing zero fees`, async ({ page }) => {
    await page.setViewportSize({ width, height: 840 });
    const content = [1, 2, 3, 4].map(roomId => ({
      roomId, buildingNm: '가람', roomNo: 100 + roomId, rentType: 'monthly_rent',
      roomSt: 'available', floor: 1, roomSize: 24, parkingCapacity: 0,
      rentalCosts: { currency: 'KRW', rent: 500000, managementFee: roomId === 1 ? 0 : null },
    }));
    await page.route('http://127.0.0.1:14174/api/**', route => route.fulfill({
      json: { success: true, data: { content: [], totalPages: 1 } },
    }));
    await page.route('http://127.0.0.1:14174/api/rooms?*', route => route.fulfill({
      json: { success: true, data: { content, totalPages: 1, totalElements: 4 } },
    }));
    await page.goto('http://127.0.0.1:14174/rooms');
    const choose = no => page.getByRole('button', { name: `가람 ${no}호 비교` });
    for (const no of [101, 102, 103]) await choose(no).click({ timeout: 8000 });
    await expect(choose(104)).toBeDisabled();
    await page.getByRole('button', { name: '비교표 보기' }).click();
    const dialog = page.getByRole('dialog', { name: '방 비교' });
    await expect(dialog.getByRole('row', { name: /관리비/ }).getByRole('cell')).toHaveText(['0원', '미정', '미정']);
    await expect(dialog.getByRole('link').first()).toHaveAttribute('href', '/rooms/1');
    await dialog.getByRole('button', { name: '가람 101호 제외' }).click();
    await page.keyboard.press('Escape');
    await expect(choose(104)).toBeEnabled();
    await page.getByText('전체 해제', { exact: true }).click();
    await expect(page.getByText('비교표 보기')).toHaveCount(0);
  });
}
