import React from 'react';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { beforeEach, expect, test, vi } from 'vitest';
import { paymentApi } from '../api/paymentApi';
import MyPaymentHistory from './MyPaymentHistory';

vi.mock('../api/paymentApi', () => ({
  paymentApi: { getMyPayments: vi.fn(), getMyPaymentDetail: vi.fn() },
}));

beforeEach(() => vi.resetAllMocks());

test('keeps a missing requested amount distinct from a captured zero', async () => {
  const payment = {
    paymentId: 1, targetType: 'order', paymentSt: 'paid', totalPrice: 55,
    paymentAmounts: { currency: 'KRW', unit: 'major', requested: null, captured: '0' },
  };
  paymentApi.getMyPayments.mockResolvedValue({ data: { content: [payment], totalElements: 1 } });
  paymentApi.getMyPaymentDetail.mockResolvedValue({ data: payment });

  render(<MyPaymentHistory inlineMode />);
  fireEvent.click(await screen.findByText('결제완료'));
  const detail = within(await screen.findByRole('table'));
  expect(detail.getByRole('row', { name: '결제 요청 금액 -' })).toBeInTheDocument();
  expect(detail.getByRole('row', { name: '실결제금액 0원' })).toBeInTheDocument();
});

test('keeps the current month and the latest selected payment when older requests arrive late', async () => {
  const first = { paymentId: 21, targetType: 'monthly_charge', paymentSt: 'paid', capturedPrice: 0 };
  const second = { paymentId: 22, targetType: 'order', paymentSt: 'ready', capturedPrice: 0 };
  const stale = { paymentId: 23, targetType: 'contract', paymentSt: 'paid', capturedPrice: 0 };
  let finishPreviousMonth;
  let finishFirstDetail;
  paymentApi.getMyPayments.mockReturnValueOnce(new Promise((resolve) => { finishPreviousMonth = resolve; }))
    .mockResolvedValueOnce({ data: { content: [first, second], totalElements: 2 } });
  paymentApi.getMyPaymentDetail.mockReturnValueOnce(new Promise((resolve) => { finishFirstDetail = resolve; }))
    .mockResolvedValueOnce({ data: second });

  render(<MyPaymentHistory inlineMode />);
  await waitFor(() => expect(paymentApi.getMyPayments).toHaveBeenCalledOnce());
  const month = screen.getByLabelText('조회 월');
  fireEvent.change(month, { target: { value: month.value === '1' ? '2' : '1' } });
  await screen.findByRole('button', { name: /월세.*결제완료/ });
  await act(async () => finishPreviousMonth({ data: { content: [stale], totalElements: 1 } }));
  expect(paymentApi.getMyPayments.mock.calls[0][0].signal.aborted).toBe(true);
  expect(screen.queryByRole('button', { name: /계약/ })).toBeNull();

  fireEvent.click(screen.getByRole('button', { name: /월세.*결제완료/ }));
  fireEvent.click(screen.getByRole('button', { name: /룸서비스.*결제대기/ }));
  expect(await screen.findByRole('row', { name: '결제 ID 22' })).toBeInTheDocument();
  await act(async () => finishFirstDetail({ data: first }));
  expect(paymentApi.getMyPaymentDetail.mock.calls[0][1].aborted).toBe(true);
  expect(screen.queryByRole('row', { name: '결제 ID 21' })).toBeNull();
  expect(screen.getByRole('row', { name: '결제 ID 22' })).toBeInTheDocument();
});
