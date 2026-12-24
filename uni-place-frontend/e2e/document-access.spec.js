import { test, expect } from '@playwright/test';

test.use({ launchOptions: { executablePath: process.env.CHROMIUM_PATH } });

test('only the initiating account can save a completed document', async ({ page }) => {
  await page.route('**/fixture', route => route.fulfill({ contentType: 'text/html', body: '<main></main>' }));
  await page.goto('http://127.0.0.1:14174/fixture');
  const downloads = [];
  page.on('download', item => downloads.push(item.suggestedFilename()));
  await page.route('**/files/43/download', async route => {
    expect(route.request().headers().authorization).toBe('Bearer account-a');
    await route.fulfill({ body: 'fixture', headers: {
      'Content-Disposition': 'attachment; filename="summary.xlsx"',
      'Content-Type': 'application/octet-stream',
    } });
  });
  await page.evaluate(async () => {
    localStorage.setItem('access_token', 'account-a');
    const { downloadDocument } = await import('/src/features/chat/api/downloadDocument.js');
    window.saveDocument = () => downloadDocument('/api/files/43/download');
  });
  const saved = page.waitForEvent('download');
  await page.evaluate(() => window.saveDocument());
  expect((await saved).suggestedFilename()).toBe('summary.xlsx');

  await page.route('**/files/43/download', async route => {
    await page.evaluate(() => localStorage.setItem('access_token', 'account-b'));
    await route.fallback();
  });
  await page.evaluate(async () => {
    HTMLAnchorElement.prototype.click = () => { throw new Error('stale download'); };
    await window.saveDocument();
  });
  expect(downloads).toEqual(['summary.xlsx']);
});

test('a logout in another tab discards the pending contract preview', async ({ context, page }) => {
  const origin = 'http://127.0.0.1:14174/fixture';
  await context.route('**/fixture', route => route.fulfill({ contentType: 'text/html', body: '<main></main>' }));
  const otherTab = await context.newPage();
  await Promise.all([page.goto(origin), otherTab.goto(origin)]);
  await otherTab.evaluate(() => localStorage.setItem('access_token', 'account-a'));
  await page.route('**/files/42/view', async route => {
    expect(route.request().headers().authorization).toBe('Bearer account-a');
    await otherTab.evaluate(() => localStorage.removeItem('access_token'));
    await route.fulfill({ contentType: 'application/pdf', body: 'fixture' });
  });
  const rendered = await page.evaluate(async () => {
    const { contractPreview } = await import('/src/features/chat/api/downloadDocument.js');
    return Boolean(await contractPreview(42));
  });
  expect(rendered).toBe(false);
});
