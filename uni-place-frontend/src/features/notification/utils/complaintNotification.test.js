import { expect, it } from 'vitest';
import { localizeNotificationMessage } from './localizeNotificationMessage';
import { resolveNotificationPath } from './resolveNotificationPath';

it.each(['COMP_URGENT', 'COMP_NEW'])(
  'opens the admin complaint for %s without a URL',
  (code) => {
    expect(
      resolveNotificationPath({ code, targetId: 17, message: 'compId=99' })
    ).toBe('/admin/support/complain/17');
    expect(resolveNotificationPath({ code, message: 'compId=42' })).toBe(
      '/admin/support/complain/42'
    );
    expect(resolveNotificationPath({ code })).toBe('/admin/support/complain');
  }
);

it.each([
  '/admin/support/complain/42',
  '/admin/complain?compId=42',
  '/admin/support/complain?id=42',
])('keeps the complaint ID from the existing URL %s', (urlPath) => {
  expect(
    resolveNotificationPath({ code: 'COMP_URGENT', urlPath, targetId: 17 })
  ).toBe('/admin/support/complain/42');
});

it('keeps complaint replies on the resident route', () => {
  const reply = { code: 'COMP_REPLIED', targetId: 17 };
  expect(resolveNotificationPath(reply)).toBe('/support/complain/17');
  expect(
    resolveNotificationPath({ ...reply, urlPath: '/support/complain/42' })
  ).toBe('/support/complain/42');
});

it('clearly labels urgent complaints even when the message is absent', () => {
  expect(localizeNotificationMessage({ code: 'COMP_URGENT' })).toContain(
    '긴급'
  );
  expect(localizeNotificationMessage({ code: 'COMP_NEW' })).not.toContain(
    '긴급'
  );
});
