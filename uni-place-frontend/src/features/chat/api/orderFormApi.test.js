import { beforeEach, expect, it, vi } from 'vitest';
import { api } from '../../../app/http/axiosInstance';
import { orderFormRegenerationMessage, requestOrderForm } from './orderFormApi';

vi.mock('../../../app/http/axiosInstance', () => ({ api: { get: vi.fn(), post: vi.fn() } }));

const path = '/ai/payment/order-form';
const payload = { requestId: 'a'.repeat(32), approved: true };
const metadata = { file_name: 'purchase_order_saved.xlsx', download_url: `${path}/download/purchase_order_saved.xlsx` };

beforeEach(() => vi.resetAllMocks());

it.each([undefined, 408, 504])('recovers a lost generation response (status %s)', async (status) => {
  const error = status ? { response: { status } } : new Error('Network Error');
  api.post.mockRejectedValueOnce(error);
  api.get.mockResolvedValueOnce({ data: { data: { status: 'ready', answer: '발주서 생성 완료', metadata } } });

  await expect(requestOrderForm(payload)).resolves.toMatchObject({ metadata });
  expect(api.get).toHaveBeenCalledWith(`${path}/requests/${payload.requestId}`, {});
  expect(api.post.mock.calls).toEqual([[path, payload, {}]]);
});

it('shows a pending generation without sending a second POST', async () => {
  api.get.mockResolvedValueOnce({ data: { data: { status: 'processing' } } });

  await expect(requestOrderForm(payload, { recoverFirst: true })).rejects.toThrow('발주서를 생성 중입니다');
  expect(api.post).not.toHaveBeenCalled();
});

it.each(['missing', 'retryable', 'older API'])('retries the same payload when status is %s', async (status) => {
  if (status === 'older API') {
    api.get.mockRejectedValueOnce({ response: { status: 404 } });
  } else {
    api.get.mockResolvedValueOnce({ data: { data: { status } } });
  }
  api.post.mockResolvedValueOnce({ data: { data: { metadata } } });

  await expect(requestOrderForm(payload, { recoverFirst: true })).resolves.toEqual({ metadata });
  expect(api.post.mock.calls).toEqual([[path, payload, {}]]);
});

it.each([
  ['unavailable', '보관 중인 발주서 파일을 찾을 수 없습니다. 새로 생성해 주세요.'],
  ['expired', '문서 보관 기간이 끝났습니다. 새로 생성해 주세요.'],
])('requires a fresh request after the saved workbook is %s', async (status, message) => {
  api.get.mockResolvedValueOnce({ data: { data: { status } } });
  const result = await requestOrderForm(payload, { recoverFirst: true }).catch(orderFormRegenerationMessage);
  expect(result).toBe(message);
  expect(api.post).not.toHaveBeenCalled();
});

it('surfaces a denied status check without submitting the form', async () => {
  const error = { response: { status: 403 } };
  api.get.mockRejectedValueOnce(error);
  await expect(requestOrderForm(payload, { recoverFirst: true })).rejects.toBe(error);
  expect(api.post).not.toHaveBeenCalled();
});

it('does not start recovery after canceling generation', async () => {
  const controller = new AbortController();
  const error = new Error('Canceled');
  api.post.mockImplementationOnce(async () => {
    controller.abort();
    throw error;
  });

  await expect(requestOrderForm(payload, { signal: controller.signal })).rejects.toBe(error);
  expect(api.post).toHaveBeenCalledWith(path, payload, { signal: controller.signal });
  expect(api.get).not.toHaveBeenCalled();
});
