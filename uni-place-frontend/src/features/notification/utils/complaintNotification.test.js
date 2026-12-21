import { expect, test } from 'vitest';
import { localizeNotificationMessage } from './localizeNotificationMessage';
import { resolveNotificationPath } from './resolveNotificationPath';

const adminList = '/admin/support/complain';
const oldMessage = '민원이 접수되었습니다. compId=42, userId=fixture-user';

test.each([
  ['COMP_NEW', '민원이 접수되었습니다.'],
  ['COMP_URGENT', '긴급 민원이 접수되었습니다. 즉시 확인해 주세요.'],
  ['COMP_REPLIED', '접수하신 민원에 답변이 등록되었습니다.'],
])(
  '%s never renders the original text or private identifiers',
  (code, expected) => {
    expect(localizeNotificationMessage({ code })).toBe(expected);
    expect(localizeNotificationMessage({ code, message: oldMessage })).toBe(
      expected
    );
  }
);

test.each(['COMP_NEW', 'COMP_URGENT'])(
  '%s prefers the structured target, with a fallback for old messages',
  (code) => {
    const item = { code, message: oldMessage };
    expect(resolveNotificationPath({ ...item, targetId: 17 })).toBe(
      adminList + '/17'
    );
    expect(resolveNotificationPath(item)).toBe(adminList + '/42');
    expect(resolveNotificationPath({ code })).toBe(adminList);
  }
);

test.each([
  '/admin/support/complain/42',
  '/admin/complain?compId=42',
  '/admin/support/complain?id=42',
])('keeps the existing complaint ID in %s', (urlPath) => {
  expect(
    resolveNotificationPath({ code: 'COMP_URGENT', urlPath, targetId: 17 })
  ).toBe(adminList + '/42');
});

test('resident replies retain their own route and honor existing links', () => {
  const item = { code: 'COMP_REPLIED', targetId: 17 };
  expect(resolveNotificationPath(item)).toBe('/support/complain/17');
  expect(
    resolveNotificationPath({ ...item, urlPath: '/support/complain/42' })
  ).toBe('/support/complain/42');
});
