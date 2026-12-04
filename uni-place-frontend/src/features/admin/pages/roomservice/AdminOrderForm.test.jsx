import React from 'react';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { beforeEach, expect, test, vi } from 'vitest';
import { api } from '../../../../app/http/axiosInstance';
import { downloadDocument } from '../../../chat/api/downloadDocument';
import { propertyApi } from '../../../property/api/propertyApi';
import AdminOrderForm from './AdminOrderForm';

vi.mock('../../../../app/http/axiosInstance', () => ({ api: { get: vi.fn(), post: vi.fn() } }));
vi.mock('../../../chat/api/downloadDocument', async (importOriginal) => ({
  ...await importOriginal(), downloadDocument: vi.fn(),
}));
vi.mock('../../../property/api/propertyApi', () => ({ propertyApi: { getBuildings: vi.fn() } }));

const suggestionPath = '/ai/payment/order-suggestion';
const formPath = '/ai/payment/order-form';
const fileName = 'purchase_order_saved.xlsx';
const item = { prod_nm: '무료 비품', prod_stock: 0, order_qty: 12, unit_price: 0, paid_amount: 250000 };
const result = (data) => ({ data: { data } });
const suggestions = (items) => result({ metadata: { suggestions: items } });

beforeEach(() => {
  vi.resetAllMocks();
  sessionStorage.clear();
  propertyApi.getBuildings.mockImplementation(async ({ page }) => ({
    content: [{ buildingId: page, buildingNm: `테스트 건물 ${page}` }], totalPages: 2,
  }));
});

async function selectBuilding(buildingId = 2) {
  await screen.findByRole('option', { name: `테스트 건물 ${buildingId}` });
  fireEvent.change(screen.getByRole('combobox', { name: '발주 건물' }), { target: { value: String(buildingId) } });
}

test('reviews a later-page building and generates only the explicitly approved items', async () => {
  api.post.mockResolvedValueOnce(suggestions([item])).mockResolvedValueOnce(result({ metadata: { file_name: fileName } }));
  downloadDocument.mockRejectedValueOnce(new Error('Download interrupted')).mockResolvedValueOnce(undefined);
  render(<AdminOrderForm adminId="admin-a" />);
  await selectBuilding();
  fireEvent.click(screen.getByRole('button', { name: '발주 품목 검토' }));

  const table = within(await screen.findByRole('table', { name: '추천 발주 품목' }));
  expect(table.getByRole('row', { name: '무료 비품 0 12 0원' })).toBeInTheDocument();
  expect(api.post.mock.calls.map(([path]) => path)).toEqual([suggestionPath]);
  expect(downloadDocument).not.toHaveBeenCalled();
  fireEvent.click(screen.getByRole('button', { name: '확인하고 발주서 생성 및 다운로드' }));

  await waitFor(() => expect(screen.getByRole('status')).toHaveTextContent('발주서를 다운로드할 수 없습니다.'));
  expect(api.post.mock.calls[1]).toEqual([formPath, {
    intent: 'PAYMENT_ORDER_FORM_CREATE', requestId: expect.stringMatching(/^[0-9a-f]{32}$/),
    buildingId: 2, approved: true, approvedItems: [{ prod_nm: '무료 비품', order_qty: 12, unit_price: 0 }],
  }, { signal: expect.any(AbortSignal) }]);
  fireEvent.click(screen.getByRole('button', { name: '기존 발주서 다운로드' }));
  await waitFor(() => expect(screen.getByRole('status')).toHaveTextContent('다운로드를 시작했습니다.'));
  expect(downloadDocument.mock.calls.map(([path]) => path)).toEqual(Array(2).fill(`${formPath}/download/${fileName}`));
  expect(api.post).toHaveBeenCalledTimes(2);
});

test('restores the approved request for the same administrator and building after a reload', async () => {
  api.post.mockResolvedValueOnce(suggestions([item])).mockRejectedValueOnce(new Error('Connection interrupted'));
  api.get.mockResolvedValueOnce(result({ status: 'processing' }));
  const original = render(<AdminOrderForm adminId="admin-a" />);
  await selectBuilding();
  fireEvent.click(screen.getByRole('button', { name: '발주 품목 검토' }));
  fireEvent.click(await screen.findByRole('button', { name: '확인하고 발주서 생성 및 다운로드' }));
  await waitFor(() => expect(screen.getByRole('button', { name: '발주서 생성 다시 시도' })).toBeEnabled());
  const payload = api.post.mock.calls[1][1];
  original.unmount();

  const another = render(<AdminOrderForm adminId="admin-b" />);
  await selectBuilding();
  expect(screen.queryByRole('button', { name: '발주서 생성 다시 시도' })).not.toBeInTheDocument();
  another.unmount();

  api.get.mockResolvedValueOnce(result({ status: 'ready', metadata: { file_name: fileName } }));
  downloadDocument.mockResolvedValueOnce(undefined);
  render(<AdminOrderForm adminId="admin-a" />);
  await selectBuilding(1);
  expect(screen.queryByRole('button', { name: '발주서 생성 다시 시도' })).not.toBeInTheDocument();
  await selectBuilding();
  fireEvent.click(screen.getByRole('button', { name: '발주서 생성 다시 시도' }));
  await waitFor(() => expect(screen.getByRole('status')).toHaveTextContent('다운로드를 시작했습니다.'));
  const statusPath = `${formPath}/requests/${payload.requestId}`;
  expect(api.get.mock.calls.map(([path]) => path)).toEqual([statusPath, statusPath]);
  expect(downloadDocument).toHaveBeenCalledWith(`${formPath}/download/${fileName}`, expect.any(AbortSignal));
  expect(api.post).toHaveBeenCalledTimes(2);
});

test('asks for a new review after expiration and reports an empty recommendation', async () => {
  sessionStorage.setItem('roomservice-order-forms:admin-a', JSON.stringify({ 2: { fileName } }));
  downloadDocument.mockRejectedValueOnce({ response: { status: 410 } });
  api.post.mockResolvedValueOnce(suggestions([]));
  render(<AdminOrderForm adminId="admin-a" />);
  await selectBuilding();
  fireEvent.click(screen.getByRole('button', { name: '기존 발주서 다운로드' }));
  await waitFor(() => expect(screen.getByRole('status')).toHaveTextContent('문서 보관 기간이 끝났습니다.'));
  expect(screen.queryByRole('button', { name: '기존 발주서 다운로드' })).not.toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: '발주 품목 검토' }));
  await waitFor(() => expect(screen.getByRole('status')).toHaveTextContent('발주를 추천할 품목이 없습니다.'));
  expect(screen.queryByRole('button', { name: '확인하고 발주서 생성 및 다운로드' })).not.toBeInTheDocument();
  expect(api.post.mock.calls.map(([path]) => path)).toEqual([suggestionPath]);
});
