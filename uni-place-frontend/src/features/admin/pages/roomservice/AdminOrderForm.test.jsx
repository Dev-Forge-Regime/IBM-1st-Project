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
const delivered = (status, retryable) => result({
  status: 'ready',
  metadata: { file_name: fileName, event_status: { status, retryable } },
});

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
  expect(table.getByRole('textbox', { name: '무료 비품 발주 수량' })).toHaveValue('12');
  expect(screen.getByLabelText('예상 발주금액')).toHaveTextContent('발주금액0원');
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

test('edits quantities, excludes unwanted items and estimates tax on each approved line', async () => {
  const towels = { ...item, prod_nm: '수건', unit_price: 199 };
  const soap = { ...item, prod_nm: '비누', order_qty: 1, unit_price: 9 };
  api.post.mockResolvedValueOnce(suggestions([towels, item, soap]))
    .mockResolvedValueOnce(result({ metadata: { file_name: fileName } }));
  downloadDocument.mockResolvedValueOnce(undefined);
  render(<AdminOrderForm adminId="admin-a" />);
  await selectBuilding();
  fireEvent.click(screen.getByRole('button', { name: '발주 품목 검토' }));
  const quantity = await screen.findByRole('textbox', { name: '수건 발주 수량' });
  const confirm = screen.getByRole('button', { name: '확인하고 발주서 생성 및 다운로드' });
  for (const invalid of ['', '0', '1.5', '1e2', '1000000000000000']) {
    fireEvent.change(quantity, { target: { value: invalid } });
    expect(quantity).toHaveAttribute('aria-invalid', 'true');
    expect(confirm).toBeDisabled();
  }
  fireEvent.change(quantity, { target: { value: '999999999999999' } });
  expect(screen.getByText(/엑셀의 15자리 한도/)).toBeInTheDocument();
  expect(confirm).toBeDisabled();

  fireEvent.change(quantity, { target: { value: '2' } });
  const includes = (name) => screen.getByRole('checkbox', { name: `${name} 발주 포함` });
  ['무료 비품', '수건', '비누'].forEach((name) => fireEvent.click(includes(name)));
  expect(screen.getByText('발주할 품목을 한 개 이상 선택해 주세요.')).toBeInTheDocument();
  expect(confirm).toBeDisabled();
  fireEvent.click(includes('수건'));
  fireEvent.click(includes('비누'));
  expect(quantity).toHaveValue('2');
  expect(screen.getByRole('textbox', { name: '무료 비품 발주 수량' })).toBeDisabled();
  const totals = within(screen.getByLabelText('예상 발주금액'));
  expect(totals.getByText('407원')).toBeInTheDocument();
  expect(totals.getByText('39원')).toBeInTheDocument();
  expect(totals.getByText('446원')).toBeInTheDocument();
  fireEvent.click(confirm);

  await waitFor(() => expect(downloadDocument).toHaveBeenCalledOnce());
  expect(api.post.mock.calls[1][1].approvedItems).toEqual([
    { prod_nm: '수건', order_qty: 2, unit_price: 199 },
    { prod_nm: '비누', order_qty: 1, unit_price: 9 },
  ]);
});

test('restores the approved request for the same administrator and building after a reload', async () => {
  api.post.mockResolvedValueOnce(suggestions([item])).mockRejectedValueOnce(new Error('Connection interrupted'));
  api.get.mockResolvedValueOnce(result({ status: 'processing' }));
  const original = render(<AdminOrderForm adminId="admin-a" />);
  await selectBuilding();
  fireEvent.click(screen.getByRole('button', { name: '발주 품목 검토' }));
  fireEvent.change(await screen.findByRole('textbox', { name: '무료 비품 발주 수량' }), { target: { value: '7' } });
  fireEvent.click(await screen.findByRole('button', { name: '확인하고 발주서 생성 및 다운로드' }));
  await waitFor(() => expect(screen.getByRole('button', { name: '발주서 생성 다시 시도' })).toBeEnabled());
  const payload = api.post.mock.calls[1][1];
  expect(payload.approvedItems[0].order_qty).toBe(7);
  original.unmount();

  const another = render(<AdminOrderForm adminId="admin-b" />);
  await selectBuilding();
  expect(screen.queryByRole('button', { name: '발주서 생성 다시 시도' })).not.toBeInTheDocument();
  another.unmount();

  api.get.mockResolvedValueOnce(result({ status: 'unavailable' }))
    .mockResolvedValueOnce(result({ status: 'ready', metadata: { file_name: fileName } }));
  downloadDocument.mockResolvedValueOnce(undefined);
  render(<AdminOrderForm adminId="admin-a" />);
  await selectBuilding(1);
  expect(screen.queryByRole('button', { name: '발주서 생성 다시 시도' })).not.toBeInTheDocument();
  await selectBuilding();
  fireEvent.click(screen.getByRole('button', { name: '발주서 생성 다시 시도' }));
  await waitFor(() => expect(screen.getByRole('status')).toHaveTextContent('같은 요청으로 다시 시도해 주세요.'));
  expect(screen.getByRole('button', { name: '발주서 생성 다시 시도' })).toBeEnabled();
  fireEvent.click(screen.getByRole('button', { name: '발주서 생성 다시 시도' }));
  await waitFor(() => expect(screen.getByRole('status')).toHaveTextContent('다운로드를 시작했습니다.'));
  const statusPath = `${formPath}/requests/${payload.requestId}`;
  expect(api.get.mock.calls.map(([path]) => path)).toEqual([statusPath, statusPath, statusPath]);
  expect(downloadDocument).toHaveBeenCalledWith(`${formPath}/download/${fileName}`, expect.any(AbortSignal));
  expect(api.post).toHaveBeenCalledTimes(2);
});

test('recovers notification delivery without recreating or replacing the saved workbook', async () => {
  api.post.mockResolvedValueOnce(suggestions([item])).mockResolvedValueOnce(delivered('unconfirmed', true));
  downloadDocument.mockResolvedValue(undefined);
  const first = render(<AdminOrderForm adminId="admin-a" />);
  await selectBuilding();
  fireEvent.click(screen.getByRole('button', { name: '발주 품목 검토' }));
  fireEvent.click(await screen.findByRole('button', { name: '확인하고 발주서 생성 및 다운로드' }));
  expect(await screen.findByText('알림 전송 상태 · 전송 확인 필요')).toBeInTheDocument();
  const { requestId } = api.post.mock.calls[1][1];
  first.unmount();

  api.get.mockResolvedValueOnce(delivered('pending', true));
  api.post.mockRejectedValueOnce({ response: { status: 503 } })
    .mockResolvedValueOnce(delivered('sent', false));
  render(<AdminOrderForm adminId="admin-a" />);
  await selectBuilding();
  expect(screen.getByText('알림 전송 상태 · 전송 확인 필요')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: '알림 상태 새로고침' }));
  expect(await screen.findByText('알림 전송 상태 · 전송 대기')).toBeInTheDocument();
  const statusPath = `${formPath}/requests/${requestId}`;
  expect(api.get).toHaveBeenCalledExactlyOnceWith(statusPath, { signal: expect.any(AbortSignal) });
  expect(api.post).toHaveBeenCalledTimes(2);

  fireEvent.click(screen.getByRole('button', { name: '알림 전송 다시 시도' }));
  await waitFor(() => expect(screen.getByRole('status')).toHaveTextContent('발주 알림 상태를 확인할 수 없습니다.'));
  expect(screen.getByText('알림 전송 상태 · 전송 대기')).toBeInTheDocument();
  expect(screen.getByRole('button', { name: '기존 발주서 다운로드' })).toBeEnabled();
  fireEvent.click(screen.getByRole('button', { name: '알림 전송 다시 시도' }));
  expect(await screen.findByText('알림 전송 상태 · 전송 완료')).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: '알림 전송 다시 시도' })).not.toBeInTheDocument();
  for (const call of api.post.mock.calls.slice(2)) {
    expect(call).toEqual([`${statusPath}/notification/retry`, undefined, { signal: expect.any(AbortSignal) }]);
  }
  expect(downloadDocument).toHaveBeenCalledOnce();
  fireEvent.click(screen.getByRole('button', { name: '기존 발주서 다운로드' }));
  await waitFor(() => expect(downloadDocument).toHaveBeenCalledTimes(2));
  expect(downloadDocument.mock.calls.map(([path]) => path)).toEqual(Array(2).fill(`${formPath}/download/${fileName}`));
});

test('shows an unconfirmed legacy notification without offering an unsafe retry', async () => {
  const requestId = 'a'.repeat(32);
  sessionStorage.setItem('roomservice-order-forms:admin-a', JSON.stringify({ 2: { fileName, requestId } }));
  api.get.mockResolvedValueOnce(delivered('unconfirmed'));
  render(<AdminOrderForm adminId="admin-a" />);
  await selectBuilding();
  expect(screen.getByText('알림 전송 상태 · 상태 정보 없음')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: '알림 상태 새로고침' }));
  expect(await screen.findByText('알림 전송 상태 · 전송 확인 필요')).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: '알림 전송 다시 시도' })).not.toBeInTheDocument();
  expect(api.post).not.toHaveBeenCalled();
});

test('keeps the selected workbook when a notification link is invalid or unavailable to the account', async () => {
  const storageKey = 'roomservice-order-forms:admin-a';
  const saved = JSON.stringify({ 2: { fileName } });
  sessionStorage.setItem(storageKey, saved);
  const view = render(<AdminOrderForm adminId="admin-a" />);
  await selectBuilding();
  view.rerender(<AdminOrderForm adminId="admin-a" linkedRequestId="invalid-request-id" />);
  expect(api.get).not.toHaveBeenCalled();

  const requestId = 'c'.repeat(32);
  api.get.mockResolvedValueOnce(result({ status: 'missing' }));
  view.rerender(<AdminOrderForm adminId="admin-a" linkedRequestId={requestId} />);
  await waitFor(() => expect(api.get).toHaveBeenCalledExactlyOnceWith(
    `${formPath}/requests/${requestId}`, { signal: expect.any(AbortSignal) },
  ));
  expect(screen.queryByRole('button', { name: '알림의 발주서 다운로드' })).not.toBeInTheDocument();
  expect(screen.getByRole('button', { name: '기존 발주서 다운로드' })).toBeEnabled();
  expect(sessionStorage.getItem(storageKey)).toBe(saved);
  expect(api.post).not.toHaveBeenCalled();
});

test.each([404, 503])('keeps an existing download link across a storage error %s', async (status) => {
  sessionStorage.setItem('roomservice-order-forms:admin-a', JSON.stringify({ 2: { fileName } }));
  downloadDocument.mockRejectedValueOnce({ response: { status } }).mockResolvedValueOnce(undefined);
  render(<AdminOrderForm adminId="admin-a" />);
  await selectBuilding();
  fireEvent.click(screen.getByRole('button', { name: '기존 발주서 다운로드' }));
  await waitFor(() => expect(screen.getByRole('status')).toHaveTextContent('보관 중인 발주서를 불러올 수 없습니다.'));
  fireEvent.click(screen.getByRole('button', { name: '기존 발주서 다운로드' }));
  await waitFor(() => expect(screen.getByRole('status')).toHaveTextContent('다운로드를 시작했습니다.'));
  expect(downloadDocument.mock.calls.map(([path]) => path)).toEqual(Array(2).fill(`${formPath}/download/${fileName}`));
  expect(api.post).not.toHaveBeenCalled();
});

test('offers a fresh review after the server rejects an approval', async () => {
  api.post.mockResolvedValueOnce(suggestions([item])).mockRejectedValueOnce({
    response: { status: 400, data: { errorCode: 'AI_ORDER_REQUEST_INVALID' } },
  });
  render(<AdminOrderForm adminId="admin-a" />);
  await selectBuilding();
  fireEvent.click(screen.getByRole('button', { name: '발주 품목 검토' }));
  fireEvent.click(await screen.findByRole('button', { name: '확인하고 발주서 생성 및 다운로드' }));

  await waitFor(() => expect(screen.getByRole('status')).toHaveTextContent('품목을 다시 검토할 수 있습니다.'));
  expect(screen.getByRole('button', { name: '발주 품목 검토' })).toBeEnabled();
  expect(screen.queryByRole('button', { name: '발주서 생성 다시 시도' })).not.toBeInTheDocument();
  expect(api.get).not.toHaveBeenCalled();
  expect(downloadDocument).not.toHaveBeenCalled();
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
