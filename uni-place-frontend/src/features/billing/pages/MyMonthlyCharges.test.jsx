import React from 'react';
import { fireEvent, render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { beforeEach, expect, test, vi } from 'vitest';
import { contractApi } from '../../contract/api/contractApi';
import { billingApi } from '../api/billingApi';
import MyMonthlyCharges from './MyMonthlyCharges';

vi.mock('../../contract/api/contractApi', () => ({
  contractApi: { myContracts: vi.fn() },
}));
vi.mock('../api/billingApi', () => ({
  billingApi: { listByContract: vi.fn(), prepareMonthlyBatch: vi.fn() },
}));

const overdue = {
  chargeId: 12, chargeType: 'rent', billingDt: '2025-02',
  chargeSt: 'overdue', paymentId: null, price: 410000,
};

beforeEach(() => {
  vi.clearAllMocks();
  contractApi.myContracts.mockResolvedValue([{
    contractId: 2, buildingNm: '합성동', roomNo: 101, contractStatus: 'ended',
    contractStart: '2025-01-01', contractEnd: '2025-04-30', rentPrice: 500000,
  }]);
  billingApi.prepareMonthlyBatch.mockResolvedValue({ redirectPcUrl: '#checkout' });
});

async function loadCharges(charges) {
  billingApi.listByContract.mockResolvedValue(charges);
  render(<MemoryRouter><MyMonthlyCharges /></MemoryRouter>);
  return within(await screen.findByRole('row', { name: /합성동/ }));
}

async function confirmPayment(total, ids) {
  fireEvent.click(screen.getByRole('button', { name: '결제하기' }));
  const dialog = within(screen.getByRole('dialog'));
  expect(dialog.getAllByText(total).length).toBeGreaterThan(0);
  fireEvent.click(dialog.getByRole('button', { name: '선택한 수단으로 결제' }));
  await screen.findByRole('button', { name: '선택한 수단으로 결제' });
  expect(billingApi.prepareMonthlyBatch).toHaveBeenCalledExactlyOnceWith(ids, 'KAKAO');
}

test('an overdue-only contract remains payable from the overdue filter at its billed price', async () => {
  const row = await loadCharges([overdue]);
  fireEvent.click(screen.getByLabelText('연체 내역'));
  expect(row.getByText('연체(1)')).toBeVisible();
  expect(row.getByText('2025-02')).toBeVisible();
  expect(row.getByText('410,000원')).toBeVisible();
  fireEvent.click(row.getByRole('checkbox'));
  fireEvent.click(row.getByRole('button', { name: '납부 개월 수 늘리기' }));
  await confirmPayment('410,000원', [12]);
});

test('a mixed batch selects the oldest open bills and totals their actual prices', async () => {
  const row = await loadCharges([
    { ...overdue, chargeId: 13, billingDt: '2025-03', chargeSt: 'unpaid', price: '500000' },
    { ...overdue, chargeId: 11, billingDt: '2025-01', chargeSt: 'paid' },
    overdue,
    { ...overdue, chargeId: 14, billingDt: '2025-04', chargeSt: 'pending' },
  ]);
  expect(row.getByText('최대 2')).toBeVisible();
  fireEvent.click(row.getByRole('checkbox'));
  const increment = row.getByRole('button', { name: '납부 개월 수 늘리기' });
  fireEvent.click(increment);
  fireEvent.click(increment);
  expect(increment).toBeDisabled();
  await confirmPayment('910,000원', [12, 13]);
});

test('linked, invalid and non-rent charges cannot start a payment', async () => {
  const row = await loadCharges([
    { ...overdue, paymentId: 987 },
    { ...overdue, chargeId: 13, price: null },
    { ...overdue, chargeId: null },
    { ...overdue, chargeId: 14, chargeType: 'utility' },
    { ...overdue, chargeId: 15, price: 0 },
  ]);
  expect(row.getByText('최대 0')).toBeVisible();
  expect(row.getByRole('checkbox')).toBeDisabled();
  expect(row.getByRole('button', { name: '납부 개월 수 늘리기' })).toBeDisabled();
  expect(screen.getByRole('button', { name: '결제하기' })).toBeDisabled();
  expect(billingApi.prepareMonthlyBatch).not.toHaveBeenCalled();
});

test('refreshing a preselected contract discards a charge paid in another session', async () => {
  billingApi.listByContract
    .mockResolvedValueOnce([overdue])
    .mockResolvedValueOnce([{ ...overdue, chargeSt: 'paid', paymentId: 99 }]);
  render(<MemoryRouter><MyMonthlyCharges focusContractId="2" /></MemoryRouter>);
  expect(await screen.findByRole('checkbox', { name: '합성동 101호 월세 선택' })).toBeChecked();
  fireEvent.click(screen.getByRole('button', { name: '납부 개월 수 늘리기' }));
  fireEvent.click(screen.getByRole('button', { name: '결제하기' }));
  fireEvent.click(screen.getByRole('button', { name: '결제 상태 새로고침' }));
  expect(await screen.findByRole('button', { name: '결제하기' })).toBeDisabled();
  expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  expect(billingApi.prepareMonthlyBatch).not.toHaveBeenCalled();
});

test('a failed charge lookup displays an error instead of a payment status', async () => {
  billingApi.listByContract.mockRejectedValueOnce(new Error('unavailable'));
  render(<MemoryRouter><MyMonthlyCharges /></MemoryRouter>);
  expect(await screen.findByText('청구 조회 실패')).toBeVisible();
  expect(screen.getByRole('button', { name: '결제하기' })).toBeDisabled();
});
