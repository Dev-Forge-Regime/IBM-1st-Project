import { api } from '../../../app/http/axiosInstance';

export const paymentApi = {
  /** 내 결제 내역 목록 */
  getMyPayments: ({ targetType, year, month, page = 1, size = 10, signal } = {}) =>
    api.get('/payments/my', {
      signal,
      params: {
        ...(targetType ? { targetType } : {}),
        ...(year ? { year } : {}),
        ...(month ? { month } : {}),
        page,
        size,
      },
    }),

  /** 결제 상세 */
  getMyPaymentDetail: (paymentId, signal) => api.get(`/payments/my/${paymentId}`, { signal }),

  createPaymentSummary: (paymentId, signal) => api.post('/ai/payment/summary', { paymentId }, { signal }),

  createMonthlyStatement: ({ month, targetType }, signal) =>
    api.post('/payments/my/monthly-statement', { month, ...(targetType ? { targetType } : {}) }, { signal }),
};
