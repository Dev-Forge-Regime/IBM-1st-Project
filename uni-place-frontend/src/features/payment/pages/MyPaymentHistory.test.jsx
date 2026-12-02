import React from 'react';
import { fireEvent, render, screen, within } from '@testing-library/react';
import { expect, test, vi } from 'vitest';
import { paymentApi } from '../api/paymentApi';
import MyPaymentHistory from './MyPaymentHistory';

vi.mock('../api/paymentApi', () => ({
  paymentApi: { getMyPayments: vi.fn(), getMyPaymentDetail: vi.fn() },
}));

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
