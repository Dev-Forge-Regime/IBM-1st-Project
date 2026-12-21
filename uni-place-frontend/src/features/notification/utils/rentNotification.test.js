import { expect, test } from 'vitest';
import { localizeNotificationMessage } from './localizeNotificationMessage';
import { resolveNotificationPath } from './resolveNotificationPath';

const rent = '/me?tab=myroom&sub=rent-payment';

test.each(['BILL_OVERDUE', 'BILL_DUE_TODAY', 'BILL_REMINDER'])(
  '%s preserves the contract and charge in new links and the original charge on legacy links',
  (code) => {
    const item = { code, targetId: 986701 };
    const link = rent + '&contractId=974001&chargeId=986701';
    expect(resolveNotificationPath({ ...item, urlPath: link })).toBe(link);
    expect(resolveNotificationPath({ ...item, urlPath: rent })).toBe(rent + '&chargeId=986701');
    expect(resolveNotificationPath(item)).toBe(rent + '&chargeId=986701');
    expect(resolveNotificationPath({ code })).toBe(rent);
  }
);

test('legacy charge IDs are neither rounded to another ID nor parsed as query parameters', () => {
  const item = { code: 'BILL_DUE_TODAY', urlPath: rent };
  expect(resolveNotificationPath({ ...item, targetId: '1.5' })).toBe(rent + '&chargeId=1.5');
  expect(resolveNotificationPath({ ...item, targetId: '2&contractId=1' })).toBe(rent + '&chargeId=2%26contractId%3D1');
});

test('overdue notices preserve the month and explain how to handle overdue rent', () => {
  const code = 'BILL_OVERDUE';
  const message = '2026년 05월 월세가 연체되었습니다. 청구 내역과 납부 기한을 확인해 주세요.';
  expect(localizeNotificationMessage({ code, message })).toBe(message);
  expect(localizeNotificationMessage({ code, message: '2026년 05월 월세가 연체되었습니다. 빠른 납부 부탁드립니다.' }))
    .toBe('2026년 05월 월세가 연체되었습니다. 납부 방법은 관리자에게 문의해 주세요.');
  expect(localizeNotificationMessage({ code })).toContain('관리자에게 문의');
});
