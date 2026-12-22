import { api } from '../../../app/http/axiosInstance';
import { isPaymentGatewayError, toKoreanMessage } from '../../../app/http/errorMapper';

function preparationError(response) {
  const payload = response?.data;
  const uncertain =
    !response ||
    [408, 504].includes(response.status) ||
    (response.status === 502 && !payload?.message && !payload?.error?.message) ||
    isPaymentGatewayError(payload);
  const errorCode = uncertain
    ? 'PAYMENT_502'
    : payload?.errorCode ?? payload?.code;
  const message = errorCode === 'PAYMENT_502'
    ? toKoreanMessage({ errorCode })
    : payload?.message || payload?.error?.message || '결제 준비에 실패했습니다.';
  return Object.assign(new Error(message), { status: response?.status, errorCode });
}

export function paymentRedirectUrl(payment) {
  const urls = [payment?.redirectPcUrl, payment?.redirectMobileUrl, payment?.redirectAppUrl];
  for (const value of urls) {
    if (typeof value !== 'string') continue;
    const url = value.trim();
    if (!url) continue;
    try {
      const target = /^[#/]/.test(url) ? new URL(url, window.location.href) : new URL(url);
      if (['https:', 'http:', 'kakaotalk:', 'kakaopay:', 'naverpay:', 'supertoss:', 'app:'].includes(target.protocol)) {
        return url;
      }
    } catch {
      // Try the next address supplied by the provider.
    }
  }
  throw preparationError();
}

async function prepare(path, body) {
  let response;
  try {
    response = await api.post(path, body);
  } catch (error) {
    throw preparationError(error?.response);
  }
  if (response?.data?.success === false) throw preparationError(response);
  return response?.data?.data ?? response?.data;
}

export const paymentApi = {
  prepare: (body) => prepare('/payments/prepare', body),
  prepareMonthlyBatch: (body) => prepare('/payments/prepare/monthly-batch', body),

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
