import React from 'react';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { fetchWithAuthRetry } from '../../../../app/http/apiBase';
import AdminContractHub from '../contract/AdminContractHub';
import AdminMonthlyChargeList from './AdminMonthlyChargeList';
import { classifyCharges } from '../../../billing/monthlyChargeStatus';

vi.mock('../contract/AdminContractList', () => ({ default: () => null }));
vi.mock('../../../../app/http/apiBase', () => ({ fetchWithAuthRetry: vi.fn() }));

const lease = {
  contractId: 14, rentType: 'monthly_rent', currentRoomRentType: 'monthly_rent',
  contractStatus: 'active', paymentDay: 31, rentPrice: 70000,
  contractStart: '2024-01-15', contractEnd: '2024-12-15',
  tenantUserId: 'tenant', tenantNm: '입주자', buildingNm: '누리', roomNo: 205,
};
const charge = (id, month, day, props = {}) => ({
  chargeId: id, contractId: 14, billingDt: '2024-' + month, dueDate: '2024-' + month + '-' + day,
  chargeType: 'rent', price: 71000, chargeSt: 'unpaid', ...props,
});
const json = (data, status = 200, errorCode) => new Response(JSON.stringify({
  success: status < 400, data, errorCode,
}), { status, headers: { 'Content-Type': 'application/json' } });

function mount({ contracts = [lease], charges = [], payments = [], post, report = false } = {}) {
  fetchWithAuthRetry.mockImplementation(async (path, init) => {
    if (path.startsWith('/admin/contracts?')) return json({ content: contracts, totalPages: 1 });
    if (path === '/admin/monthly-charges') {
      if (init.method === 'POST') return post(JSON.parse(init.body));
      return json(charges);
    }
    if (path === '/admin/payments') return json(payments);
    throw new Error('Unexpected endpoint ' + path);
  });
  render(<MemoryRouter initialEntries={['/admin/contracts?view=monthly']}>
    {report ? <AdminMonthlyChargeList /> : <AdminContractHub />}
  </MemoryRouter>);
}

beforeEach(() => {
  vi.resetAllMocks();
  vi.useFakeTimers({ toFake: ['Date'] });
  vi.setSystemTime(new Date('2024-02-28T14:59:59Z'));
});
afterEach(() => vi.useRealTimers());

const posts = () => fetchWithAuthRetry.mock.calls.filter(([, init]) => init.method === 'POST');
const change = (field, value) => fireEvent.change(field, { target: { value } });
const registration = '월세 청구 등록';
async function openForm() {
  fireEvent.click(await screen.findByRole('button', { name: registration }));
  return within(screen.getByRole('dialog'));
}

test('classifies each actual charge at Seoul midnight without treating missing values as unpaid rent', () => {
  const rows = [
    charge(1, '02', '29'), charge(2, '03', '31', { chargeSt: 'paid' }),
    charge(3, '01', '31', { chargeSt: 'overdue' }), charge(4, '04', '30', { price: null }),
    charge(5, '05', '31', { price: 0 }), charge(6, '06', '31'), charge(7, '07', '31', { dueDate: null }),
    charge(8, '08', '31', { chargeSt: 'paid' }), charge(9, '08', '31'),
    charge(10, '02', '29', { contractId: 17, chargeSt: 'paid' }),
  ];
  expect(classifyCharges(rows).map((c) => c.statusKey)).toEqual([
    'upcoming', 'prepaid', 'overdue', 'amountUnknown', 'exempt', 'deadlineUnknown', 'deadlineUnknown',
    'duplicate', 'duplicate', 'prepaid',
  ]);
  vi.setSystemTime(new Date('2024-02-28T15:00:00Z'));
  expect(classifyCharges(rows.slice(0, 1).concat(rows.slice(-1))).map((c) => c.statusKey)).toEqual(['unpaid', 'paid']);
});

test('the dashboard counts distinct unpaid months from the same list and reloads at Seoul midnight', async () => {
  const leases = [14, 15, 16, 17, 18, 19].map((contractId) => ({ ...lease, contractId }));
  const charges = [
    charge(1, '01', '31', { chargeType: ' MONTHLY_RENT ', chargeSt: 'overdue' }),
    charge(2, '02', '29', { chargeType: 'Charge' }),
    charge(3, '01', '31', { contractId: 16 }), charge(4, '02', '29', { contractId: 16, price: 0 }),
    charge(5, '01', '31', { contractId: 17 }), charge(6, '02', '29', { contractId: 17, paymentId: 4 }),
    charge(7, '01', '31', { contractId: 18 }), charge(8, '01', '31', { contractId: 18, chargeType: 'charge' }),
    charge(9, '01', '31', { contractId: 19 }), charge(10, '02', '29', { contractId: 19, chargeType: 'parking' }),
  ];
  mount({ contracts: leases, charges });
  const card = (await screen.findByText('미납·연체 2개월 이상')).parentElement;
  expect(card).toHaveTextContent('0건');
  expect(screen.getByText('#15').closest('tr')).toHaveTextContent('청구 없음');
  expect(screen.getByText('#18').closest('tr')).toHaveTextContent('중복 청구 2건');
  const calls = () => fetchWithAuthRetry.mock.calls.filter(([path]) => path === '/admin/monthly-charges');
  expect(calls()).toHaveLength(1);
  vi.setSystemTime(new Date('2024-02-28T15:00:00Z'));
  fireEvent.click(screen.getByRole('button', { name: '새로고침' }));
  expect((await screen.findByText('미납·연체 2개월 이상')).parentElement).toHaveTextContent('1건');
  expect(screen.getByText('#14').closest('tr')).toHaveTextContent('미납 1건');
  expect(calls()).toHaveLength(2);
});

test('keeps current unpaid, overdue, prepaid and upcoming amounts visible together in rent management', async () => {
  vi.setSystemTime(new Date('2024-03-31T00:00:00Z'));
  mount({
    contracts: [lease, { ...lease, contractId: 16 }],
    charges: [
      charge(1, '01', '31', { chargeSt: 'overdue' }), charge(2, '02', '29'),
      charge(3, '03', '31', { chargeSt: 'paid' }), charge(4, '04', '30', { chargeSt: 'paid' }),
      charge(5, '05', '31'), charge(6, '01', '31', { contractId: 16, chargeType: 'parking' }),
    ],
  });
  const row = within((await screen.findByText('#14')).closest('tr'));
  for (const status of ['미납', '납부 예정', '연체', '납부 완료', '선납']) {
    expect(row.getByText(status + ' 1건')).toBeInTheDocument();
  }
  expect(row.getByText('청구 5건')).toBeInTheDocument();
  expect(row.getByText('2024-02 · 71,000원')).toBeInTheDocument();
  expect(screen.getByText('#16').closest('tr')).toHaveTextContent('청구 없음');
  const filter = screen.getByLabelText('청구 상태');
  change(filter, 'empty');
  expect(screen.queryByText('#14')).toBeNull();
  change(filter, 'unpaid');
  expect(screen.getByText('#14')).toBeInTheDocument();
  expect(screen.queryByText('#16')).toBeNull();
});

test('settlement filters use the displayed status and only actual payments have a payment time', async () => {
  mount({
    report: true,
    charges: [
      charge(1, '02', '29'), charge(2, '03', '31', { chargeSt: 'paid', paymentId: 19 }),
      charge(3, '04', '30', { price: null }), charge(4, '05', '31', { price: 0 }),
      charge(5, '06', '30'), charge(6, '06', '30', { chargeSt: 'paid' }),
    ],
    payments: [{ paymentId: 19, paidAt: '2024-02-26T15:30:00Z' }],
  });
  const upcoming = (await screen.findByText('2024-02-29')).closest('tr');
  expect(upcoming).toHaveTextContent('납부 예정');
  expect(upcoming.lastChild).toHaveTextContent('–');
  expect(screen.getByText('2024-02-27 00:30').closest('tr')).toHaveTextContent('선납');
  expect(screen.getByText('2024-05-31').closest('tr')).toHaveTextContent('0원결제 불필요');
  expect(screen.getByText('2024-04-30').closest('tr')).not.toHaveTextContent('0원');
  const filter = screen.getByLabelText('상태');
  change(filter, 'unpaid');
  expect(screen.queryByRole('table')).toBeNull();
  change(filter, 'duplicate');
  expect(screen.getAllByText('2024-06-30')).toHaveLength(2);
  change(filter, 'upcoming');
  expect(screen.getAllByRole('row')).toHaveLength(2);
  expect(screen.getByText('2024-02-29')).toBeInTheDocument();
  expect(fetchWithAuthRetry.mock.calls.some(([path]) => path.includes('/users'))).toBe(false);
});

test('shows historical charges but limits registration to active or approved leases with confirmed terms', async () => {
  const fixtures = [
    { contractStatus: 'ended' }, { contractStatus: 'requested' }, { rentType: 'stay' },
    { rentPrice: null }, { paymentDay: null }, { paymentDay: 32 }, { contractStatus: 'approved' },
  ];
  mount({
    contracts: fixtures.map((props, i) => ({ ...lease, contractId: 14 + i, ...props })),
    charges: fixtures.map((_, i) => charge(i + 1, '02', '29', { contractId: 14 + i })),
  });
  await screen.findByText('#14');
  expect(screen.getAllByText('청구 1건')).toHaveLength(fixtures.length);
  expect(screen.getByRole('button', { name: registration }).closest('tr')).toHaveTextContent('#20');
});

test('validates exact amounts, duplicate months and the actual due day before showing a summary', async () => {
  mount({ charges: [charge(1, '01', '31', { chargeSt: 'paid' })] });
  const form = await openForm();
  const month = form.getByLabelText('청구월');
  const amount = form.getByLabelText('청구 금액(원)');
  const review = form.getByRole('button', { name: '등록 내용 확인' });
  change(month, '2024-01');
  expect(form.getByRole('alert')).toHaveTextContent('이미 등록');
  expect(review).toBeDisabled();
  change(month, '2024-12');
  expect(form.getByRole('alert')).toHaveTextContent('계약 기간');
  change(month, '2024-02');
  expect(form.getByText(/납부기한 2024-02-29/)).toBeInTheDocument();
  for (const invalid of ['', ' ', '-1', '3.5', '1e3', '1000000000000']) {
    change(amount, invalid);
    expect(review).toBeDisabled();
  }
  change(amount, '999999999999');
  fireEvent.click(review);
  expect(form.getByText('999,999,999,999원')).toBeInTheDocument();
  expect(posts()).toHaveLength(0);
});

test('confirms the original terms, posts only the reviewed rent and reloads after one submission', async () => {
  const charges = [];
  let finish;
  mount({
    contracts: [{ ...lease, currentRoomRentType: 'stay' }], charges,
    post: () => new Promise((resolve) => { finish = resolve; }),
  });
  expect(await screen.findByRole('link', { name: '원계약 확인' })).toHaveAttribute('href', '/admin/contracts?contractId=14');
  const form = await openForm();
  change(form.getByLabelText('청구 금액(원)'), '79000');
  fireEvent.click(form.getByRole('button', { name: '등록 내용 확인' }));
  expect(form.getByText('계약 #14 · 누리 205호')).toBeInTheDocument();
  expect(form.getByText('2024-02')).toBeInTheDocument();
  expect(form.getByText('2024-02-29')).toBeInTheDocument();
  expect(form.getByText('79,000원')).toBeInTheDocument();
  expect(form.getByRole('link', { name: '원계약 확인' })).toBeInTheDocument();
  expect(posts()).toHaveLength(0);
  const confirm = form.getByRole('button', { name: '등록 확정' });
  fireEvent.click(confirm);
  fireEvent.submit(confirm.form);
  fireEvent.click(form.getByLabelText('닫기'));
  expect(confirm).toBeDisabled();
  expect(posts()).toHaveLength(1);
  const [path, request, options] = posts()[0];
  expect(path).toBe('/admin/monthly-charges');
  expect(options).toEqual({ auth: true });
  expect(JSON.parse(request.body)).toEqual({ contractId: 14, billingDt: '2024-02', price: 79000, chargeType: 'rent' });
  charges.push(charge(4, '02', '29', { price: 79000 }));
  await act(async () => finish(json(charges[0])));
  expect(await screen.findByRole('status')).toHaveTextContent('등록했습니다');
  expect(await screen.findByText('2024-02 · 79,000원')).toBeInTheDocument();
});

test('a zero contract cannot be charged a positive price and an explicit zero needs no payment', async () => {
  mount({ contracts: [{ ...lease, rentPrice: 0 }], post: () => json({ chargeId: 101 }) });
  const form = await openForm();
  const amount = form.getByLabelText('청구 금액(원)');
  change(amount, '1000');
  expect(form.getByRole('button', { name: '등록 내용 확인' })).toBeDisabled();
  change(amount, '0');
  fireEvent.click(form.getByRole('button', { name: '등록 내용 확인' }));
  expect(form.getByText(/결제가 필요하지 않습니다/)).toBeInTheDocument();
  fireEvent.click(form.getByRole('button', { name: '등록 확정' }));
  await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  expect(JSON.parse(posts()[0][1].body).price).toBe(0);
});

test('a concurrently registered month reloads the existing charge without retrying the POST', async () => {
  const charges = [];
  mount({ charges, post: () => {
    charges.push(charge(27, '02', '29'));
    return json(null, 409, 'BILLING_CHARGE_EXISTS');
  } });
  const form = await openForm();
  fireEvent.click(form.getByRole('button', { name: '등록 내용 확인' }));
  fireEvent.click(form.getByRole('button', { name: '등록 확정' }));
  expect(await screen.findByRole('alert')).toHaveTextContent('이미 등록되었습니다');
  expect(await screen.findByText('2024-02 · 71,000원')).toBeInTheDocument();
  expect(posts()).toHaveLength(1);
});
