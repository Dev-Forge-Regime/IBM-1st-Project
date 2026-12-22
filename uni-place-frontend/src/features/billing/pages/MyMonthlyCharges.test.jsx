import React from 'react';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { Link, MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { api } from '../../../app/http/axiosInstance';
import { contractApi } from '../../contract/api/contractApi';
import { billingApi } from '../api/billingApi';
import MyMonthlyCharges from './MyMonthlyCharges';

vi.mock('../../../app/http/axiosInstance', () => ({ api: { post: vi.fn() } }));
vi.mock('../../contract/api/contractApi', () => ({ contractApi: { myContracts: vi.fn() } }));

function contract(id, status = 'active') {
  return {
    contractId: id, contractStatus: status, buildingNm: '가온', roomNo: 100 + id,
    rentPrice: 99000, contractStart: '2024-01-01', contractEnd: '2024-12-31',
  };
}

function charge(id, month, price, chargeSt = 'unpaid', chargeType = 'rent') {
  return { chargeId: id, billingDt: '2024-' + month, price, chargeSt, chargeType };
}

function showPage(focusContractId) {
  return render(<MemoryRouter><MyMonthlyCharges focusContractId={focusContractId} /></MemoryRouter>);
}

function showNotice(query) {
  const path = '/me?tab=myroom&sub=rent-payment&';
  return render(
    <MemoryRouter initialEntries={[path + query]}>
      <Link to={path + 'contractId=1&chargeId=999'}>다른 알림</Link>
      <MyMonthlyCharges />
    </MemoryRouter>
  );
}

async function select(count = 1, room = 101) {
  const checkbox = await screen.findByLabelText(`가온 ${room}호 월세 선택`);
  if (!checkbox.checked) fireEvent.click(checkbox);
  for (let i = 0; i < count; i++) fireEvent.click(screen.getByLabelText(`가온 ${room}호 납부 횟수 늘리기`));
}

function total() {
  return screen.getByText('결제 금액').parentElement;
}

function openCheckout() {
  fireEvent.click(screen.getByText('결제하기'));
  return within(screen.getByRole('dialog'));
}

beforeEach(() => {
  vi.resetAllMocks();
  contractApi.myContracts.mockResolvedValue([contract(1)]);
  vi.spyOn(billingApi, 'listByContract').mockResolvedValue([charge(1, '01', 31000)]);
  api.post.mockResolvedValue({ data: { success: true, data: { redirectPcUrl: window.location.origin + '/#monthly-checkout' } } });
});

afterEach(() => {
  vi.useRealTimers();
  vi.restoreAllMocks();
  window.history.replaceState(null, '', '/');
});

test.each([
  ['2024-01-31T14:59:59Z', 1],
  ['2024-01-31T15:00:00Z', 2],
])('uses contract calendar dates and the Seoul billing month at %s', async (instant, due) => {
  vi.useFakeTimers({ toFake: ['Date'] });
  vi.setSystemTime(new Date(instant));
  billingApi.listByContract.mockResolvedValue([charge(1, '01', 31000), charge(2, '02', 30000)]);
  showPage();
  expect(await screen.findByText(`12개월 / 예정 ${due} / 납입 0`)).toBeVisible();
  expect(screen.getByText(`미납(${due})`)).toBeVisible();
});

test.each([
  ['2024-02-28T14:59:59Z', 0, '다음 납부 예정', '납부 예정'],
  ['2024-02-28T15:00:00Z', 1, '미납(1)', '미납'],
])('counts actual payment dates and separates upcoming rent at Seoul midnight %s', async (instant, due, status, detail) => {
  vi.useFakeTimers({ toFake: ['Date'] });
  vi.setSystemTime(new Date(instant));
  contractApi.myContracts.mockResolvedValue([{
    ...contract(1), contractStart: '2024-02-15', contractEnd: '2024-04-14',
  }]);
  billingApi.listByContract.mockResolvedValue([
    { ...charge(1, '02', 30000), dueDate: '2024-02-29' },
    { ...charge(2, '03', 30000), dueDate: '2024-03-31' },
  ]);
  showNotice('contractId=1&chargeId=1');
  expect(await screen.findByText(`2개월 / 예정 ${due} / 납입 0`)).toBeVisible();
  expect(screen.getByText(status)).toBeVisible();
  expect(screen.getByText('알림 청구').closest('li')).toHaveTextContent(detail);
  expect(screen.getByLabelText('가온 101호 월세 선택')).not.toBeChecked();
  fireEvent.click(screen.getByLabelText('미납내역'));
  expect(Boolean(screen.queryByText(status))).toBe(due === 1);
});

test('a paid future month does not hide an unpaid month that is due', async () => {
  vi.useFakeTimers({ toFake: ['Date'] });
  vi.setSystemTime(new Date('2024-02-01T01:00:00Z'));
  billingApi.listByContract.mockResolvedValue([
    { ...charge(1, '01', 31000), dueDate: '2024-01-31' },
    { ...charge(2, '02', 30000, 'paid'), dueDate: '2024-02-29' },
  ]);
  showPage();
  expect(await screen.findByText('미납(1)')).toBeVisible();
});

test('sends the exact oldest unpaid rents and displayed total across contracts', async () => {
  contractApi.myContracts.mockResolvedValue([contract(1), contract(2, 'ended'), contract(3, 'cancelled')]);
  billingApi.listByContract.mockImplementation(async (id) => id === 1 ? [
    charge(6, '06', 800), charge(5, '05', '15000.00'), charge(4, '04', 4400, 'paid'),
    charge(3, '03', 3600), charge(2, '02', 2500, 'overdue'), charge(1, '01', 3000, 'unpaid', 'parking'),
  ] : [charge(7, '02', 12500)]);
  const view = showPage('1');
  expect(await screen.findByLabelText('가온 101호 월세 선택')).toBeChecked();
  expect(billingApi.listByContract).toHaveBeenCalledTimes(2);
  expect(screen.queryByText('99,000원')).toBeNull();
  await select(2);
  await select(1, 102);
  expect(total()).toHaveTextContent('31,100원');
  fireEvent.click(screen.getByLabelText('가온 101호 납부 횟수 줄이기'));
  expect(total()).toHaveTextContent('16,100원');
  fireEvent.click(screen.getByLabelText('가온 101호 납부 횟수 늘리기'));
  const dialog = openCheckout();
  expect(within(view.container).queryByRole('dialog')).toBeNull();
  expect(dialog.getByText('결제 예정 금액')).toHaveTextContent('31,100원');
  expect(dialog.getByText('계약 2건 · 월세 3건')).toBeInTheDocument();
  const review = within(dialog.getByRole('list', { name: '결제할 월세' }));
  expect(review.getAllByRole('listitem')).toHaveLength(3);
  expect(review.getByText('가온 101호 · 2024-03').closest('li')).toHaveTextContent('3,600원');
  expect(review.getByText('가온 101호 · 2024-05').closest('li')).toHaveTextContent('15,000원');
  expect(review.getByText('가온 102호 · 2024-02').closest('li')).toHaveTextContent('12,500원');
  fireEvent.click(dialog.getByText('토스페이'));
  fireEvent.click(dialog.getByText('선택한 수단으로 결제'));
  expect(api.post).toHaveBeenCalledWith('/payments/prepare/monthly-batch', {
    serviceGoodsId: 2, chargeIds: [3, 5, 7], provider: 'TOSS', expectedTotalPrice: 31100,
  });
  await waitFor(() => expect(window.location.hash).toBe('#monthly-checkout'));
});

test('opens the overdue month, keeps it out of checkout and confirms each upcoming rent', async () => {
  billingApi.listByContract.mockResolvedValue([
    { ...charge(3, '03', 36000), dueDate: '2024-03-31' },
    { ...charge(2, '02', 32500, 'overdue'), contractId: 1, dueDate: '2024-02-29' },
    { ...charge(1, '01', 30000, 'paid'), dueDate: null },
    charge(4, '04', 42000),
  ]);
  showNotice('contractId=1&chargeId=2');
  const list = within(await screen.findByRole('list', { name: '가온 101호 월별 청구 내역' }));
  const [paid, overdue, next, later] = list.getAllByRole('listitem');
  expect(paid).toHaveTextContent('납부 완료');
  expect(paid).toHaveTextContent('납부기한 미확인');
  expect(overdue).toHaveFocus();
  expect(overdue).toHaveAttribute('aria-current', 'true');
  expect(overdue).toHaveTextContent('알림 청구');
  expect(overdue).toHaveTextContent('연체');
  expect(overdue).toHaveTextContent('납부기한 2024-02-29');
  expect(overdue).toHaveTextContent('32,500원');
  expect(next).toHaveTextContent('미납');
  expect(next).toHaveTextContent('납부기한 2024-03-31');
  expect(later).toHaveTextContent('납부기한 미확인');
  expect(screen.getByText(/연체 월세는 이번 결제에 포함되지 않습니다/)).toBeVisible();
  expect(screen.getByLabelText('가온 101호 월세 선택')).not.toBeChecked();
  expect(total()).toHaveTextContent('총 0원');
  await select();
  expect(next).toHaveTextContent('결제 선택');
  expect(overdue).not.toHaveTextContent('결제 선택');
  expect(later).not.toHaveTextContent('결제 선택');
  const dialog = openCheckout();
  expect(dialog.getByText(/연체 월세는 이번 결제에 포함되지 않습니다/)).toBeVisible();
  expect(dialog.getByRole('listitem')).toHaveTextContent('2024-03');
  expect(dialog.getByRole('listitem')).toHaveTextContent('36,000원');
  expect(dialog.getByText('결제 예정 금액')).toHaveTextContent('36,000원');
  expect(api.post).not.toHaveBeenCalled();
  fireEvent.click(dialog.getByText('선택한 수단으로 결제'));
  await waitFor(() => expect(window.location.hash).toBe('#monthly-checkout'));
  expect(api.post).toHaveBeenCalledWith('/payments/prepare/monthly-batch', {
    serviceGoodsId: 2, provider: 'KAKAO', chargeIds: [3], expectedTotalPrice: 36000,
  });
});

test('a paid notification and an overdue-only contract cannot start a payment', async () => {
  billingApi.listByContract.mockResolvedValue([charge(1, '01', 1200, 'paid'), charge(2, '02', 2000, 'overdue')]);
  showNotice('contractId=1&chargeId=1');
  const notified = (await screen.findByText('알림 청구')).closest('li');
  expect(notified).toHaveTextContent('납부 완료');
  expect(screen.getByLabelText('가온 101호 월세 선택')).toBeDisabled();
  expect(screen.getByLabelText('가온 101호 납부 횟수 늘리기')).toBeDisabled();
  fireEvent.click(screen.getByText('결제하기'));
  expect(screen.queryByRole('dialog')).toBeNull();
  expect(api.post).not.toHaveBeenCalled();
});

test('legacy charge-only links highlight a unique month and a new link clears the old selection', async () => {
  billingApi.listByContract.mockResolvedValue([charge(1, '01', 24000), charge(2, '02', 27500)]);
  showNotice('chargeId=2');
  const notified = (await screen.findByText('알림 청구')).closest('li');
  expect(notified).toHaveTextContent('2024-02');
  expect(notified).toBeVisible();
  expect(screen.getByLabelText('가온 101호 월세 선택')).not.toBeChecked();
  await select();
  expect(total()).toHaveTextContent('24,000원');
  fireEvent.click(screen.getByText('다른 알림'));
  expect(await screen.findByRole('alert')).toHaveTextContent('월세 청구를 찾을 수 없습니다');
  expect(screen.queryByText('알림 청구')).toBeNull();
  expect(screen.getByLabelText('가온 101호 월세 선택')).not.toBeChecked();
  expect(total()).toHaveTextContent('총 0원');
  expect(api.post).not.toHaveBeenCalled();
});

test.each([
  'contractId=1&chargeId=2', 'contractId=99&chargeId=1', 'contractId=1&chargeId=999',
  'contractId=1&chargeId=', 'contractId=1&chargeId=1.0', 'contractId=1e0&chargeId=1',
  'contractId=1&chargeId=1&chargeId=2', 'contractId=1&contractId=2&chargeId=1',
  'contractId=1&chargeId=3', 'contractId=1&chargeId=4',
])('an invalid or unrelated link never selects a different charge (%s)', async (query) => {
  contractApi.myContracts.mockResolvedValue([contract(1), contract(2)]);
  billingApi.listByContract.mockImplementation(async (id) => id === 1 ? [
    charge(1, '01', 21000), charge(3, '02', 13000, 'unpaid', 'parking'),
    { ...charge(4, '02', 40000), contractId: 9 },
  ] : [charge(2, '01', 10000)]);
  showNotice(query);
  expect(await screen.findByRole('alert')).toHaveTextContent('월세 청구를 찾을 수 없습니다');
  expect(billingApi.listByContract.mock.calls).toEqual([[1], [2]]);
  expect(screen.queryByText('알림 청구')).toBeNull();
  expect(screen.getByLabelText('가온 101호 월세 선택')).not.toBeChecked();
  expect(screen.getByLabelText('가온 102호 월세 선택')).not.toBeChecked();
  expect(total()).toHaveTextContent('총 0원');
  expect(api.post).not.toHaveBeenCalled();
});

test('a temporary failure loading a linked charge offers retry without treating it as missing', async () => {
  billingApi.listByContract.mockRejectedValueOnce(new Error('offline'));
  showNotice('contractId=1&chargeId=1');
  expect(await screen.findByRole('alert')).toHaveTextContent('불러오지 못했습니다');
  expect(screen.queryByText(/월세 청구를 찾을 수 없습니다/)).toBeNull();
  fireEvent.click(screen.getByText('다시 조회'));
  expect(await screen.findByText('알림 청구')).toBeVisible();
  expect(screen.getByLabelText('가온 101호 월세 선택')).not.toBeChecked();
});

test('a missing billing month prevents a payment without a verifiable month', async () => {
  billingApi.listByContract.mockResolvedValue([{ ...charge(1, '01', 25000), billingDt: null }]);
  showPage();
  await select();
  expect(screen.getByRole('alert')).toHaveTextContent('청구월을 확인할 수 없습니다');
  expect(screen.getByText('결제하기')).toBeDisabled();
  expect(api.post).not.toHaveBeenCalled();
});

test('hides filtered selections from both the total and the payment request', async () => {
  contractApi.myContracts.mockResolvedValue([contract(1), contract(2, 'ended')]);
  billingApi.listByContract.mockResolvedValueOnce([charge(1, '01', 5000)])
    .mockResolvedValueOnce([charge(2, '01', 2000, 'overdue'), charge(3, '02', 7600)]);
  showPage();
  await select();
  await select(1, 102);
  expect(total()).toHaveTextContent('12,600원');
  fireEvent.click(screen.getByLabelText('계약 진행/예정'));
  expect(total()).toHaveTextContent('5,000원');
  fireEvent.click(screen.getByLabelText('계약 진행/예정'));
  fireEvent.click(screen.getByLabelText('연체 내역'));
  expect(total()).toHaveTextContent('7,600원');
  const dialog = openCheckout();
  fireEvent.click(dialog.getByText('네이버페이'));
  fireEvent.click(dialog.getByText('선택한 수단으로 결제'));
  await waitFor(() => expect(window.location.hash).toBe('#monthly-checkout'));
  expect(api.post).toHaveBeenCalledWith('/payments/prepare/monthly-batch', {
    provider: 'NAVER', chargeIds: [3], expectedTotalPrice: 7600, serviceGoodsId: 2,
  });
});

test.each([null, '', ' ', 'not money', -1, 0.2, Number.MAX_SAFE_INTEGER + 1])(
  'an unknown price of %s cannot be treated as zero or omitted from the selection', async (price) => {
    billingApi.listByContract.mockResolvedValue([charge(1, '01', 31000), charge(2, '02', price)]);
    showPage();
    await select();
    expect(total()).toHaveTextContent('31,000원');
    await select();
    expect(total()).toHaveTextContent('금액 미확인');
    expect(screen.getByRole('alert')).toHaveTextContent('다시 조회');
    expect(screen.getByText('결제하기')).toBeDisabled();
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(api.post).not.toHaveBeenCalled();
  }
);

test('keeps the exact total when one rent is too large to pay even on its own', async () => {
  billingApi.listByContract.mockResolvedValue([
    charge(1, '01', '2147483648'), charge(2, '02', 1000),
  ]);
  showPage();
  await select();
  expect(total()).toHaveTextContent('2,147,483,648원');
  expect(screen.getByRole('alert')).toHaveTextContent('가온 101호 2024-01');
  expect(screen.getByRole('alert')).toHaveTextContent('관리자에게 문의');
  await select();
  expect(total()).toHaveTextContent('2,147,484,648원');
  expect(screen.getByRole('alert')).toHaveTextContent('관리자에게 문의');
  expect(screen.getByRole('alert')).not.toHaveTextContent('나누어 결제');
  expect(screen.getByText('결제하기')).toBeDisabled();
  fireEvent.click(screen.getByText('결제하기'));
  expect(screen.queryByRole('dialog')).toBeNull();
  expect(api.post).not.toHaveBeenCalled();
});

test('blocks one won over the provider limit across contracts and accepts the exact limit after reducing the plan', async () => {
  contractApi.myContracts.mockResolvedValue([contract(1), contract(2)]);
  billingApi.listByContract.mockResolvedValueOnce([charge(1, '01', 2147483000)])
    .mockResolvedValueOnce([charge(2, '01', 647), charge(3, '02', 1)]);
  showPage();
  await select();
  await select(2, 102);
  expect(total()).toHaveTextContent('2,147,483,648원');
  expect(screen.getByRole('alert')).toHaveTextContent('2,147,483,647원');
  expect(screen.getByRole('alert')).toHaveTextContent('나누어 결제');
  expect(screen.getByText('결제하기')).toBeDisabled();
  fireEvent.click(screen.getByText('결제하기'));
  expect(screen.queryByRole('dialog')).toBeNull();
  expect(api.post).not.toHaveBeenCalled();

  fireEvent.click(screen.getByLabelText('가온 102호 납부 횟수 줄이기'));
  expect(total()).toHaveTextContent('2,147,483,647원');
  expect(screen.queryByRole('alert')).toBeNull();
  expect(screen.getByText('결제하기')).toBeEnabled();
  const dialog = openCheckout();
  expect(dialog.getByText('결제 예정 금액')).toHaveTextContent('2,147,483,647원');
  fireEvent.click(dialog.getByText('토스페이'));
  fireEvent.click(dialog.getByText('선택한 수단으로 결제'));
  expect(api.post).toHaveBeenCalledTimes(1);
  expect(api.post).toHaveBeenCalledWith('/payments/prepare/monthly-batch', {
    serviceGoodsId: 2, chargeIds: [1, 2], provider: 'TOSS', expectedTotalPrice: 2147483647,
  });
  await waitFor(() => expect(window.location.hash).toBe('#monthly-checkout'));
});

test('zero rent stays in history without a payment or overdue notice', async () => {
  billingApi.listByContract.mockResolvedValue([
    charge(4, '01', '0.00', 'overdue'), { ...charge(5, '02', 0), dueDate: '2024-02-29' },
  ]);
  showPage('1');
  const checkbox = await screen.findByLabelText('가온 101호 월세 선택');
  expect(checkbox).toBeDisabled();
  expect(checkbox).not.toBeChecked();
  expect(screen.getByText('최대 0회')).toBeVisible();
  expect(screen.queryByText(/연체 월세는/)).toBeNull();
  fireEvent.click(screen.getByText('월별 청구 내역 (2건)'));
  expect(screen.getAllByText('결제 불필요')).toHaveLength(3);
  expect(screen.getAllByText('청구 0원')).toHaveLength(2);
  fireEvent.click(screen.getByLabelText('미납내역'));
  expect(screen.queryByText('가온 101호')).toBeNull();
  expect(api.post).not.toHaveBeenCalled();
});

test('an unpaid rent linked to a payment cannot be charged again or marked free', async () => {
  billingApi.listByContract.mockResolvedValue([
    { ...charge(1, '01', 0, 'overdue'), paymentId: 7 },
    { ...charge(2, '02', 74000), paymentId: 8 },
  ]);
  showPage('1');
  expect(await screen.findByLabelText('가온 101호 월세 선택')).toBeDisabled();
  expect(screen.getAllByText('결제 확인 필요')).toHaveLength(3);
  expect(screen.queryByText('결제 불필요')).toBeNull();
  expect(api.post).not.toHaveBeenCalled();
});

test('skips zero rent when selecting, reviewing and submitting the next charge', async () => {
  billingApi.listByContract.mockResolvedValue([charge(4, '01', 0), charge(5, '02', 5300)]);
  showPage();
  await select();
  expect(screen.getByText('최대 1회')).toBeVisible();
  expect(total()).toHaveTextContent('5,300원');
  const dialog = openCheckout();
  expect(dialog.getByRole('list', { name: '결제할 월세' })).toHaveTextContent('2024-02');
  expect(dialog.queryByText(/2024-01/)).toBeNull();
  fireEvent.click(dialog.getByText('토스페이'));
  fireEvent.click(dialog.getByText('선택한 수단으로 결제'));
  expect(api.post).toHaveBeenCalledWith('/payments/prepare/monthly-batch', {
    serviceGoodsId: 2, chargeIds: [5], provider: 'TOSS', expectedTotalPrice: 5300,
  });
  await waitFor(() => expect(window.location.hash).toBe('#monthly-checkout'));
});

test('rejects invalid IDs and duplicate IDs even across a skipped zero charge', async () => {
  contractApi.myContracts.mockResolvedValue([contract(1), contract(2)]);
  billingApi.listByContract.mockResolvedValueOnce([charge(1, '01', 0), charge(1, '02', 5300)])
    .mockResolvedValueOnce([charge(null, '01', 9000), charge(2, '02', 11000)]);
  showPage();
  await select();
  expect(screen.getByRole('alert')).toHaveTextContent('청구 번호');
  fireEvent.click(screen.getByLabelText('가온 101호 월세 선택'));
  await select(1, 102);
  expect(screen.getByRole('alert')).toHaveTextContent('청구 번호');
  expect(screen.getByText('결제하기')).toBeDisabled();
  expect(api.post).not.toHaveBeenCalled();
});

test('recognizes historical rent names and blocks a second collection under a different name', async () => {
  billingApi.listByContract.mockResolvedValue([
    charge(10, '01', 71000, 'paid', ' MONTHLY_RENT '),
    charge(11, '01', 71000, 'unpaid', 'Charge'),
  ]);
  showPage();
  await select();
  expect(screen.getAllByText('중복 청구')).toHaveLength(2);
  expect(screen.getByRole('alert')).toHaveTextContent('2024-01 월세가 중복 청구');
  expect(screen.getByText('결제하기')).toBeDisabled();
  expect(api.post).not.toHaveBeenCalled();
});

test('flags duplicate rent months within one contract even when a previous charge was paid', async () => {
  contractApi.myContracts.mockResolvedValue([contract(1), contract(2)]);
  billingApi.listByContract.mockResolvedValueOnce([charge(1, '01', 9000, 'paid'), charge(2, '01', 9000)])
    .mockResolvedValueOnce([charge(3, '01', 8000)]);
  showPage();
  await select();
  expect(screen.getAllByText('중복 청구')).toHaveLength(2);
  expect(screen.getByRole('alert')).toHaveTextContent('101호 2024-01 월세가 중복 청구');
  expect(screen.getByText('결제하기')).toBeDisabled();
  fireEvent.click(screen.getByLabelText('가온 101호 월세 선택'));
  await select(1, 102);
  expect(total()).toHaveTextContent('8,000원');
  expect(screen.getByText('결제하기')).toBeEnabled();
  expect(api.post).not.toHaveBeenCalled();
});

test('a failed lookup can be retried and a non-rent charge cannot be paid as rent', async () => {
  billingApi.listByContract.mockRejectedValueOnce(new Error('offline'))
    .mockResolvedValueOnce([charge(1, '01', 3500, 'unpaid', 'parking')]);
  showPage();
  expect(await screen.findByRole('alert')).toHaveTextContent('불러오지 못했습니다');
  fireEvent.click(screen.getByText('다시 조회'));
  await screen.findByText('청구 없음');
  expect(screen.getByLabelText('가온 101호 월세 선택')).toBeDisabled();
  expect(screen.getByLabelText('가온 101호 납부 횟수 늘리기')).toBeDisabled();
  fireEvent.click(screen.getByText('결제하기'));
  expect(screen.getByRole('alert')).toHaveTextContent('미납 월세가 없습니다');
  expect(api.post).not.toHaveBeenCalled();
});

test('a changed selection closes checkout, refreshes and requires a new confirmation', async () => {
  billingApi.listByContract.mockResolvedValueOnce([charge(1, '01', 31000)])
    .mockResolvedValueOnce([charge(1, '01', 31000, 'paid'), charge(2, '02', 34000)]);
  api.post.mockRejectedValueOnce({ response: { status: 409, data: { errorCode: 'PAYMENT_SELECTION_CHANGED' } } });
  showPage('1');
  await select();
  fireEvent.click(openCheckout().getByText('선택한 수단으로 결제'));
  await screen.findByText('34,000원');
  expect(screen.queryByRole('dialog')).toBeNull();
  expect(screen.getByRole('alert')).toHaveTextContent('다시 선택');
  expect(screen.getByLabelText('가온 101호 월세 선택')).not.toBeChecked();
  expect(total()).toHaveTextContent('총 0원');
  expect(api.post).toHaveBeenCalledOnce();
  fireEvent.click(screen.getByText('결제하기'));
  expect(screen.queryByRole('dialog')).toBeNull();
  await select();
  fireEvent.click(openCheckout().getByText('선택한 수단으로 결제'));
  await waitFor(() => expect(window.location.hash).toBe('#monthly-checkout'));
  expect(api.post).toHaveBeenLastCalledWith('/payments/prepare/monthly-batch', {
    provider: 'KAKAO', chargeIds: [2], expectedTotalPrice: 34000, serviceGoodsId: 2,
  });
});

test('blocks concurrent confirmation, dismissal and refresh, and keeps other errors in the dialog', async () => {
  let reject;
  api.post.mockReturnValueOnce(new Promise((_, fail) => { reject = fail; }));
  showPage();
  await select();
  const dialog = openCheckout();
  const confirm = dialog.getByText('선택한 수단으로 결제');
  fireEvent.click(confirm);
  fireEvent.click(confirm);
  expect(confirm).toBeDisabled();
  expect(dialog.getByText('결제 상태 새로고침')).toBeDisabled();
  fireEvent.keyDown(document, { key: 'Escape' });
  fireEvent.click(dialog.getByLabelText('닫기'));
  expect(screen.getByRole('dialog')).toBeInTheDocument();
  expect(api.post).toHaveBeenCalledOnce();
  await act(async () => reject({ response: { status: 409, data: { errorCode: 'PAYMENT_409', message: '승인 확인 중' } } }));
  expect(dialog.getByRole('alert')).toHaveTextContent('승인 확인 중');
  expect(billingApi.listByContract).toHaveBeenCalledOnce();
  fireEvent.click(dialog.getByText('결제 상태 새로고침'));
  expect(await screen.findByLabelText('가온 101호 월세 선택')).not.toBeChecked();
  expect(screen.queryByRole('dialog')).toBeNull();
  expect(api.post).toHaveBeenCalledOnce();
});

test('a late preparation response cannot redirect after leaving the page', async () => {
  let finish;
  api.post.mockReturnValueOnce(new Promise((resolve) => { finish = resolve; }));
  const view = showPage();
  await select();
  fireEvent.click(openCheckout().getByText('선택한 수단으로 결제'));
  view.unmount();
  await act(async () => finish({ data: { data: { redirectMobileUrl: window.location.origin + '/#stale' } } }));
  expect(window.location.hash).toBe('');
});

test('the legacy two-argument call still omits the expected price', async () => {
  await billingApi.prepareMonthlyBatch([5], ' kakao ');
  expect(api.post).toHaveBeenCalledWith('/payments/prepare/monthly-batch', {
    serviceGoodsId: 2, chargeIds: [5], provider: 'KAKAO',
  });
});

const gatewayError = { success: false, errorCode: 'PAYMENT_502', message: 'PG[KAKAO/TEST] 비공개 응답' };
test.each([
  { source: 'http', error: { response: { status: 502, data: gatewayError } } },
  { source: 'envelope', data: gatewayError },
  { source: 'network', error: { code: 'ERR_NETWORK', message: '비공개 응답' } },
  { source: 'timeout', error: { code: 'ECONNABORTED', message: '비공개 응답' } },
  { source: 'request timeout', error: { response: { status: 408, data: { message: '비공개 응답' } } } },
  { source: 'invalid response', error: { response: { status: 502, data: '<html>비공개 응답</html>' } } },
  { source: 'missing redirect', data: { success: true, data: { paymentId: 41 } } },
])('an uncertain payment ($source) masks details until the charges are refreshed', async ({ source, error, data }) => {
  if (error) api.post.mockRejectedValueOnce(error);
  else api.post.mockResolvedValueOnce({ data });
  showPage();
  await select();
  const dialog = openCheckout();
  fireEvent.click(dialog.getByText('선택한 수단으로 결제'));
  const alert = await dialog.findByRole('alert');
  expect(alert).toHaveTextContent('결제사 처리 결과를 확인하지 못했습니다. 결제 내역을 먼저 확인해 주세요.');
  expect(alert).not.toHaveTextContent(/PG\[|비공개|다시 시도/);
  expect(dialog.queryByText('선택한 수단으로 결제')).toBeNull();
  fireEvent.click(source === 'http' ? dialog.getByText('결제 상태 새로고침') : dialog.getByLabelText('닫기'));
  expect(await screen.findByLabelText('가온 101호 월세 선택')).not.toBeChecked();
  expect(billingApi.listByContract).toHaveBeenCalledTimes(2);
  expect(api.post).toHaveBeenCalledOnce();
  expect(window.location.hash).toBe('');
});

test.each(['   ', 'not a URL', '#', '#placeholder', 42])('an unusable PC redirect (%j) falls back to mobile', async (redirectPcUrl) => {
  api.post.mockResolvedValueOnce({
    data: { success: true, data: { redirectPcUrl, redirectMobileUrl: ' ' + window.location.origin + '/#mobile ' } },
  });
  showPage();
  await select();
  fireEvent.click(openCheckout().getByText('선택한 수단으로 결제'));
  await waitFor(() => expect(window.location.hash).toBe('#mobile'));
  expect(api.post).toHaveBeenCalledOnce();
});

test('an explicit refusal keeps the payment options available', async () => {
  api.post.mockRejectedValueOnce({
    response: { status: 400, data: { errorCode: 'PAYMENT_400_3', message: '결제 대상 정보가 올바르지 않습니다.' } },
  });
  showPage();
  await select();
  const dialog = openCheckout();
  fireEvent.click(dialog.getByText('선택한 수단으로 결제'));
  expect(await dialog.findByRole('alert')).toHaveTextContent('결제 대상 정보가 올바르지 않습니다.');
  expect(dialog.getByText('선택한 수단으로 결제')).toBeEnabled();
  expect(api.post).toHaveBeenCalledOnce();
});

test.each([
  ['prepareKakaoByCharge', 1],
  ['prepareKakaoBatch', [1, 2]],
])('the legacy %s path does not retain the raw gateway response', async (method, selection) => {
  api.post.mockRejectedValueOnce({ response: { status: 502, data: { message: 'PG[KAKAO/TEST] 비공개 응답' } } });
  await expect(billingApi[method](selection)).rejects.toMatchObject({
    status: 502, errorCode: 'PAYMENT_502', message: expect.stringContaining('결제 내역'),
  });
  expect(api.post).toHaveBeenCalledOnce();
});
