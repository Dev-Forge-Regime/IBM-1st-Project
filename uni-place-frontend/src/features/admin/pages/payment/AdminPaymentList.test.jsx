import React from 'react';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { expect, test, vi } from 'vitest';
import { adminApi } from '../../api/adminApi';
import AdminPaymentList from './AdminPaymentList';

vi.mock('../../api/adminApi', () => ({
  adminApi: {
    getPayments: vi.fn(),
    users: vi.fn(),
    getRefundOrderItems: vi.fn(),
    adminOrderRefund: vi.fn(),
  },
}));

test('keeps completed items out of the refund selection and caps the remaining quantity', async () => {
  adminApi.getPayments.mockResolvedValue([{
    paymentId: 7, userId: 'tenant', targetType: 'order', targetId: 9, paymentSt: 'paid', totalPrice: 1000,
  }]);
  adminApi.users.mockResolvedValue({ content: [] });
  adminApi.getRefundOrderItems.mockResolvedValue({ data: [
    { orderItemId: 11, prodNm: '커피', orderQuantity: 2, refundableQuantity: 0, orderPrice: 200 },
    { orderItemId: 12, prodNm: '수건', orderQuantity: 4, refundableQuantity: 2, orderPrice: 800 },
  ] });
  adminApi.adminOrderRefund.mockResolvedValue({});
  const confirm = vi.spyOn(window, 'confirm').mockReturnValue(true);

  try {
    render(<MemoryRouter><AdminPaymentList /></MemoryRouter>);
    fireEvent.click(await screen.findByRole('button', { name: '상품별' }));
    const completed = await screen.findByRole('checkbox', { name: '커피 환불 선택' });
    expect(completed).toBeDisabled();
    expect(completed).not.toBeChecked();
    expect(screen.getByRole('button', { name: '수건 환불 수량 늘리기' })).toBeDisabled();

    fireEvent.click(screen.getByRole('button', { name: '수건 환불 수량 줄이기' }));
    fireEvent.change(screen.getByPlaceholderText('환불 사유를 입력해주세요.'), { target: { value: '합성 환불' } });
    fireEvent.click(screen.getByRole('button', { name: '부분 환불' }));

    await waitFor(() => expect(adminApi.adminOrderRefund).toHaveBeenCalledWith(7, {
      refundReason: '합성 환불', restoreStock: false, refundItems: [{ orderItemId: 12, quantity: 1 }],
    }));
  } finally {
    confirm.mockRestore();
  }
});
