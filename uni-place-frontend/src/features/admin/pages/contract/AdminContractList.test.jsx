import React from 'react';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { Link, MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { fetchWithAuthRetry } from '../../../../app/http/apiBase';
import { downloadDocument } from '../../../chat/api/downloadDocument';
import AdminContractList from './AdminContractList';

vi.mock('../../../../app/http/apiBase', () => ({ fetchWithAuthRetry: vi.fn() }));
vi.mock('../../../chat/api/downloadDocument', () => ({ downloadDocument: vi.fn() }));

const mismatched = {
  contractId: 23, contractStatus: 'requested', contractPdfFileId: 152,
  rentType: 'monthly_rent', currentRoomRentType: 'stay',
};
const matching = { ...mismatched, contractId: 41, rentType: 'stay' };
const legacy = { contractId: 59, contractStatus: 'active', rentType: 'monthly_rent' };
const checkbox = () => screen.getByRole('checkbox', { name: '계약과 방 유형이 다른 항목만' });
const json = (data) => new Response(JSON.stringify({ success: true, data }), {
  headers: { 'Content-Type': 'application/json' },
});
const page = (content, totalPages = 1) => json({ content, totalElements: content.length, totalPages });
const query = (index = -1) => new URL(fetchWithAuthRetry.mock.calls.at(index)[0], 'https://example.invalid').searchParams;

function show(search = '') {
  render(
    <MemoryRouter initialEntries={['/admin/contracts' + search]}>
      <Link to="/admin/contracts?contractId=41">새 알림</Link>
      <AdminContractList />
    </MemoryRouter>
  );
}

beforeEach(() => {
  vi.resetAllMocks();
  vi.stubGlobal('alert', vi.fn());
});
afterEach(() => vi.unstubAllGlobals());

test('compares two known types only and sends the filter to page one of the server results', async () => {
  const reverse = { ...matching, contractId: 16, currentRoomRentType: 'monthly_rent' };
  const newer = { ...matching, contractId: 75, currentRoomRentType: 'unknown' };
  const values = [mismatched, matching, legacy, reverse, newer];
  fetchWithAuthRetry.mockImplementation(async (path) =>
    path.includes('rentTypeMismatchOnly=true') ? page([mismatched, reverse]) : page(values, 2)
  );
  show('?keyword=가온');
  const first = await screen.findByText('#23');
  expect(query().get('keyword')).toBe('가온');
  expect(query().has('rentTypeMismatchOnly')).toBe(false);
  expect(first.closest('tr')).toHaveTextContent('월세현재 방 단기원계약 확인');
  expect(screen.getByText('#16').closest('tr')).toHaveTextContent('단기현재 방 월세원계약 확인');
  expect(screen.getAllByText('원계약 확인')).toHaveLength(2);

  fireEvent.click(screen.getByRole('button', { name: '2' }));
  await screen.findByText('#41');
  expect(query().get('page')).toBe('2');
  fireEvent.click(checkbox());
  await screen.findByText('#23');
  expect(query().get('page')).toBe('1');
  expect(query().get('rentTypeMismatchOnly')).toBe('true');
  expect(query().get('keyword')).toBe('가온');
  expect(screen.queryByText('#41')).toBeNull();
  fireEvent.click(screen.getByRole('button', { name: '초기화' }));
  await screen.findByText('#41');
  expect(query().has('rentTypeMismatchOnly')).toBe(false);
  expect(query().has('keyword')).toBe(false);
  expect(checkbox()).not.toBeChecked();
});

test('discards a previous page even if it completes after the filter request', async () => {
  let finish;
  fetchWithAuthRetry.mockImplementationOnce(() => new Promise((resolve) => { finish = resolve; }))
    .mockResolvedValueOnce(page([mismatched]));
  show();
  const first = fetchWithAuthRetry.mock.calls[0][1];
  fireEvent.click(checkbox());
  await screen.findByText('#23');
  expect(first.signal.aborted).toBe(true);
  await act(async () => finish(page([matching], 2)));
  expect(screen.queryByText('#41')).toBeNull();
  expect(screen.queryByRole('button', { name: '2' })).toBeNull();
  expect(screen.getByText('#23')).toBeInTheDocument();
});

test('a legacy response remains readable without presenting it as a mismatch', async () => {
  fetchWithAuthRetry.mockImplementation(async (path) =>
    path === '/admin/contracts/59' ? json(legacy) : page([legacy])
  );
  show();
  fireEvent.click(await screen.findByRole('button', { name: '관리' }));
  const modal = within(await screen.findByRole('dialog'));
  expect((await modal.findByText('현재 방 유형')).parentElement).toHaveTextContent('미확인');
  expect(modal.queryByText(/원계약을 확인/)).toBeNull();
  fireEvent.click(modal.getByRole('button', { name: '닫기' }));
  fireEvent.click(checkbox());
  expect(await screen.findByRole('alert')).toHaveTextContent('유형 비교 결과를 확인할 수 없습니다');
  expect(screen.queryByText('#59')).toBeNull();
});

test('opens an exact contract link once and switches to another contract without a keyword search', async () => {
  fetchWithAuthRetry.mockImplementation(async (path) => {
    if (path === '/admin/contracts/23') return json(mismatched);
    if (path === '/admin/contracts/41') return json(matching);
    return page([path.includes('contractId=23') ? mismatched : matching]);
  });
  show('?contractId=23&keyword=other');
  const modal = within(await screen.findByRole('dialog'));
  expect(await modal.findByText(/원계약을 확인/)).toBeInTheDocument();
  expect(modal.getByText('계약 유형').parentElement).toHaveTextContent('월세');
  expect(modal.getByText('현재 방 유형').parentElement).toHaveTextContent('단기');
  expect(fetchWithAuthRetry).toHaveBeenCalledTimes(2);
  expect(query(0).get('contractId')).toBe('23');
  expect(query(0).has('keyword')).toBe(false);
  expect(fetchWithAuthRetry.mock.calls[0][2]).toEqual({ auth: true });
  fireEvent.click(modal.getByRole('button', { name: '닫기' }));
  fireEvent.click(screen.getByRole('button', { name: '새로고침' }));
  await screen.findByText('#23');
  expect(screen.queryByRole('dialog')).toBeNull();
  fireEvent.click(screen.getByText('새 알림'));
  const next = within(await screen.findByRole('dialog'));
  expect(await next.findByText('#41')).toBeInTheDocument();
  expect(next.queryByText(/원계약을 확인/)).toBeNull();
  fireEvent.click(next.getByRole('button', { name: '닫기' }));
  fireEvent.click(screen.getByRole('button', { name: '계약 #41 필터 해제' }));
  await waitFor(() => expect(query().has('contractId')).toBe(false));
});

test.each(['23.5', '2e1', '2147483648', '23&contractId=41', ''])(
  'does not open an ambiguous contract link (%s)', async (id) => {
    show('?contractId=' + id);
    expect(screen.getByRole('alert')).toHaveTextContent('계약 번호가 올바르지 않습니다');
    expect(fetchWithAuthRetry).not.toHaveBeenCalled();
  }
);

test('rejects an unrelated page when an older server ignores the exact contract ID', async () => {
  fetchWithAuthRetry.mockResolvedValueOnce(page([matching]));
  show('?contractId=23');
  expect(await screen.findByRole('alert')).toHaveTextContent('요청한 계약 번호와 조회된 계약이 다릅니다');
  expect(screen.queryByText('#41')).toBeNull();
  expect(fetchWithAuthRetry).toHaveBeenCalledTimes(1);
});

test('contract review preserves authorized downloads and sends only the selected status on save', async () => {
  let row = mismatched;
  fetchWithAuthRetry.mockImplementation(async (path, init) => {
    if (init.method === 'PUT') row = { ...row, contractStatus: 'approved' };
    return path === '/admin/contracts/23' ? json(row) : page([row]);
  });
  show();
  fireEvent.click(await screen.findByRole('button', { name: '다운로드' }));
  fireEvent.click(screen.getByRole('button', { name: '관리' }));
  const modal = within(await screen.findByRole('dialog'));
  fireEvent.click(await modal.findByRole('button', { name: '계약서 다운로드' }));
  expect(downloadDocument).toHaveBeenCalledTimes(2);
  expect(downloadDocument).toHaveBeenCalledWith('/files/admin/152/download');
  fireEvent.click(modal.getByRole('button', { name: '승인' }));
  fireEvent.click(modal.getByRole('button', { name: '저장' }));
  await waitFor(() => expect(alert).toHaveBeenCalledWith('저장되었습니다.'));
  const [path, init, options] = fetchWithAuthRetry.mock.calls.find(([, init]) => init.method === 'PUT');
  expect(path).toBe('/admin/contracts/23');
  expect(options.auth).toBe(true);
  expect([...init.body.entries()]).toEqual([['contractStatus', 'approved']]);
  expect(modal.getByText('현재 상태').parentElement).toHaveTextContent('승인');
  expect(modal.getByText(/원계약을 확인/)).toBeInTheDocument();
});
