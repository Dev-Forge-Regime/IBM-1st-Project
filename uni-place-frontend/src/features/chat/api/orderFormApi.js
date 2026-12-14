import { api } from '../../../app/http/axiosInstance';
import { expiredDocumentMessage } from './downloadDocument';

const formPath = '/ai/payment/order-form';
export const orderFormUnavailableMessage = '보관 중인 발주서를 불러올 수 없습니다. 같은 발주서를 잠시 후 다시 확인해 주세요.';

function unwrap(response) {
  return response?.data?.data ?? response?.data ?? {};
}

function requestPath(requestId) {
  return `${formPath}/requests/${encodeURIComponent(requestId)}`;
}

export async function getOrderFormStatus(requestId, signal) {
  return unwrap(await api.get(requestPath(requestId), { signal }));
}

export async function retryOrderFormNotification(requestId, signal) {
  return unwrap(await api.post(`${requestPath(requestId)}/notification/retry`, undefined, { signal }));
}

async function recoverOrderForm(requestId, signal) {
  if (!requestId) return null;

  let result;
  try {
    result = await getOrderFormStatus(requestId, signal);
  } catch (error) {
    if (signal?.aborted) throw error;
    const status = error?.response?.status;
    // A mixed deployment can still use the original idempotent POST.
    if (!status || status === 404 || status >= 500) return null;
    throw error;
  }

  switch (result.status) {
    case 'ready':
      return result;
    case 'processing':
      throw new Error('발주서를 생성 중입니다. 잠시 후 다시 시도해 주세요.');
    case 'expired':
      throw new OrderFormNeedsRegeneration(expiredDocumentMessage);
    case 'unavailable':
      throw new Error(orderFormUnavailableMessage);
    default:
      return null;
  }
}

class OrderFormNeedsRegeneration extends Error {}

export function orderFormRegenerationMessage(error) {
  if (error instanceof OrderFormNeedsRegeneration) return error.message;
  return error?.response?.status === 410 ? expiredDocumentMessage : null;
}

export async function requestOrderForm(payload, { recoverFirst = false, signal } = {}) {
  if (recoverFirst) {
    const recovered = await recoverOrderForm(payload.requestId, signal);
    if (recovered) return recovered;
  }

  try {
    return unwrap(await api.post(formPath, payload, { signal }));
  } catch (error) {
    if (signal?.aborted) throw error;
    const status = error?.response?.status;
    if (status && status < 500 && status !== 408) throw error;
    const recovered = await recoverOrderForm(payload.requestId, signal);
    if (recovered) return recovered;
    throw error;
  }
}
