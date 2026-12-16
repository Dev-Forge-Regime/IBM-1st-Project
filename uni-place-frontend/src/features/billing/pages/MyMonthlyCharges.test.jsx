import React from 'react';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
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
  api.post.mockResolvedValue({ data: { success: true, data: { redirectPcUrl: '#monthly-checkout' } } });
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
  fireEvent.click(dialog.getByText('토스페이'));
  fireEvent.click(dialog.getByText('선택한 수단으로 결제'));
  expect(api.post).toHaveBeenCalledWith('/payments/prepare/monthly-batch', {
    serviceGoodsId: 2, chargeIds: [3, 5, 7], provider: 'TOSS', expectedTotalPrice: 31100,
  });
  await waitFor(() => expect(window.location.hash).toBe('#monthly-checkout'));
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

test('keeps a known zero distinct from missing amounts and rejects invalid or duplicate IDs', async () => {
  contractApi.myContracts.mockResolvedValue([contract(1), contract(2)]);
  billingApi.listByContract.mockResolvedValueOnce([charge(1, '01', 0), charge(1, '02', 5300)])
    .mockResolvedValueOnce([charge(null, '01', 9000), charge(2, '02', 11000)]);
  showPage();
  await select();
  expect(total()).toHaveTextContent('총 0원');
  expect(screen.getByRole('alert')).toHaveTextContent('결제가 필요하지 않습니다');
  await select();
  expect(screen.getByRole('alert')).toHaveTextContent('청구 번호');
  fireEvent.click(screen.getByLabelText('가온 101호 월세 선택'));
  await select(1, 102);
  expect(screen.getByRole('alert')).toHaveTextContent('청구 번호');
  expect(screen.getByText('결제하기')).toBeDisabled();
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
  await act(async () => finish({ data: { data: { redirectMobileUrl: '#stale' } } }));
  expect(window.location.hash).toBe('');
});

test('the legacy two-argument call still omits the expected price', async () => {
  await billingApi.prepareMonthlyBatch([5], ' kakao ');
  expect(api.post).toHaveBeenCalledWith('/payments/prepare/monthly-batch', {
    serviceGoodsId: 2, chargeIds: [5], provider: 'KAKAO',
  });
});
