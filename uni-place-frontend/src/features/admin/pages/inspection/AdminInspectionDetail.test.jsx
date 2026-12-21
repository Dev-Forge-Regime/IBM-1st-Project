import React from 'react';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { Link, MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { fetchWithAuthRetry } from '../../../../app/http/apiBase';
import AdminInspectionDetail from './AdminInspectionDetail';
import styles from './AdminInspectionDetail.module.css';

vi.mock('../../../../app/http/apiBase', () => ({ fetchWithAuthRetry: vi.fn() }));

const currentPath = '/admin/inspections/7';
const nextPath = '/admin/inspections/8';
const photoPath = (fileId) => `/files/${fileId}/view`;
const fixture = {
  inspectionId: 7,
  inspectionStatus: 'completed',
  spaceId: 11,
  spaceType: 'room',
  beforeFileId: 21,
  afterFileId: 22,
  beforeFileViewUrl: 'https://storage.example.invalid/raw-before.png',
  afterFileViewUrl: 'https://storage.example.invalid/raw-after.png',
  tickets: [],
};
const ticket = { ticketId: 39, ticketStatus: 'open', issueType: 'wall_crack', severity: 'medium' };

const json = (data, status = 200) => new Response(JSON.stringify({ success: status < 400, data }), {
  status,
  headers: { 'Content-Type': 'application/json' },
});
const photo = () => new Response('fixture image bytes', { headers: { 'Content-Type': 'image/png' } });
const createObjectURL = vi.fn();
const revokeObjectURL = vi.fn();

beforeEach(() => {
  vi.resetAllMocks();
  let nextBlob = 0;
  createObjectURL.mockImplementation(() => `blob:inspection-${++nextBlob}`);
  vi.stubGlobal('URL', Object.assign(class extends URL {}, { createObjectURL, revokeObjectURL }));
});

afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

function renderInspection() {
  return render(
    <MemoryRouter initialEntries={[currentPath]}>
      <Routes>
        <Route path="/admin/inspections/:inspectionId" element={
          <>
            <Link to={nextPath}>다음 점검 열기</Link>
            <AdminInspectionDetail />
          </>
        } />
      </Routes>
    </MemoryRouter>
  );
}

test('loads protected file IDs with authentication and reuses each blob in the lightbox', async () => {
  fetchWithAuthRetry.mockResolvedValueOnce(json(fixture))
    .mockResolvedValueOnce(photo()).mockResolvedValueOnce(photo());
  const view = renderInspection();
  const before = await screen.findByAltText('이전 점검');
  const after = await screen.findByAltText('이번 점검');
  const beforeUrl = before.getAttribute('src');
  const afterUrl = after.getAttribute('src');
  expect(beforeUrl).toMatch(/^blob:/);
  expect(afterUrl).toMatch(/^blob:/);
  expect(screen.queryByText('변화 강조')).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: '변화 강조 사진 확대' })).not.toBeInTheDocument();
  for (const fileId of [21, 22]) {
    expect(fetchWithAuthRetry).toHaveBeenCalledWith(
      photoPath(fileId), { cache: 'no-store', signal: expect.any(AbortSignal) }, { auth: true },
    );
  }
  fireEvent.click(screen.getByRole('button', { name: '이번 점검 사진 확대' }));
  const modal = screen.getByRole('dialog', { name: '이번 점검 사진 확대' });
  expect(within(modal).getByRole('img')).toHaveAttribute('src', afterUrl);
  expect(fetchWithAuthRetry).toHaveBeenCalledTimes(3);
  view.unmount();
  expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  expect(revokeObjectURL.mock.calls).toEqual(expect.arrayContaining([[beforeUrl], [afterUrl]]));
});

test('uses the protected comparison file ID and displays the full frame when available', async () => {
  const detail = { ...fixture, diffFileId: 23, diffFileViewUrl: 'https://storage.example.invalid/raw-diff.png' };
  fetchWithAuthRetry.mockResolvedValueOnce(json(detail))
    .mockResolvedValueOnce(photo()).mockResolvedValueOnce(photo()).mockResolvedValueOnce(photo());
  const view = renderInspection();
  const comparison = await screen.findByAltText('변화 강조');
  const url = comparison.getAttribute('src');
  expect(comparison).toHaveClass(styles.diffImage);
  expect(url).toMatch(/^blob:/);
  expect(fetchWithAuthRetry).toHaveBeenCalledWith(
    photoPath(23), { cache: 'no-store', signal: expect.any(AbortSignal) }, { auth: true },
  );
  fireEvent.click(screen.getByRole('button', { name: '변화 강조 사진 확대' }));
  const modal = screen.getByRole('dialog', { name: '변화 강조 사진 확대' });
  expect(within(modal).getByRole('img')).toHaveAttribute('src', url);
  expect(fetchWithAuthRetry).toHaveBeenCalledTimes(4);
  view.unmount();
  expect(revokeObjectURL).toHaveBeenCalledWith(url);
});

test.each([401, 403])('explains a photo permission failure from HTTP %s and avoids the stored URL', async (status) => {
  fetchWithAuthRetry.mockResolvedValueOnce(json({ ...fixture, beforeFileId: null }))
    .mockResolvedValueOnce(json(null, status));
  renderInspection();
  expect(await screen.findByText('점검 사진을 볼 권한이 없습니다.')).toBeInTheDocument();
  expect(screen.queryByAltText('이번 점검')).not.toBeInTheDocument();
  expect(createObjectURL).not.toHaveBeenCalled();
  expect(fetchWithAuthRetry.mock.calls.map(([path]) => path)).toEqual([currentPath, photoPath(22)]);
});

test('aborts a pending photo when navigating to a different inspection', async () => {
  let resolveOldPhoto;
  const pending = new Promise((resolve) => { resolveOldPhoto = resolve; });
  fetchWithAuthRetry.mockImplementation((path) => {
    if (path === currentPath) return Promise.resolve(json({ ...fixture, beforeFileId: null }));
    if (path === photoPath(22)) return pending;
    if (path === nextPath) return Promise.resolve(json({ ...fixture, inspectionId: 8, beforeFileId: null, afterFileId: 23 }));
    return Promise.resolve(photo());
  });
  renderInspection();
  await screen.findByText('점검 사진을 불러오는 중…');
  const [, { signal }] = fetchWithAuthRetry.mock.calls.find(([path]) => path === photoPath(22));
  fireEvent.click(screen.getByRole('link', { name: '다음 점검 열기' }));
  expect(await screen.findByRole('heading', { name: '점검 #8' })).toBeInTheDocument();
  const nextPhoto = await screen.findByAltText('이번 점검');
  expect(signal.aborted).toBe(true);
  await act(() => { resolveOldPhoto(photo()); });
  expect(createObjectURL).toHaveBeenCalledOnce();
  expect(nextPhoto).toHaveAttribute('src', 'blob:inspection-1');
});

test('refreshes the inspection badge after saving a ticket as closed', async () => {
  const closed = { ...ticket, ticketStatus: 'closed' };
  const detail = { ...fixture, beforeFileId: null, inspectionStatus: 'issue_detected', tickets: [ticket] };
  fetchWithAuthRetry.mockResolvedValueOnce(json(detail)).mockResolvedValueOnce(photo())
    .mockResolvedValueOnce(json(closed))
    .mockResolvedValueOnce(json({ ...detail, inspectionStatus: 'completed', tickets: [closed] }));
  renderInspection();
  expect(await screen.findByText('문제 감지')).toBeInTheDocument();
  await screen.findByAltText('이번 점검');
  fireEvent.change(screen.getByRole('combobox'), { target: { value: 'closed' } });
  expect(await screen.findByText('완료')).toBeInTheDocument();
  expect(screen.getByRole('combobox')).toHaveValue('closed');
  expect(fetchWithAuthRetry.mock.calls.map(([path]) => path)).toEqual([
    currentPath, photoPath(22), '/admin/inspections/tickets/39/status', currentPath,
  ]);
  await waitFor(() => expect(screen.getByRole('combobox')).toBeEnabled());
});

test.each([
  {
    action: 'closing a ticket',
    status: 403,
    detail: { inspectionStatus: 'issue_detected', tickets: [ticket] },
    trigger: () => fireEvent.change(screen.getByRole('combobox'), { target: { value: 'closed' } }),
  },
  {
    action: 'retrying analysis',
    status: 401,
    detail: { inspectionStatus: 'analysis_failed' },
    trigger: () => fireEvent.click(screen.getByRole('button', { name: '분석 다시 시도' })),
  },
  {
    action: 'deleting an inspection',
    status: 403,
    detail: {},
    trigger: () => fireEvent.click(screen.getByRole('button', { name: /점검 삭제/ })),
  },
])('clears mounted previews if permission is denied while $action', async ({ status, detail, trigger }) => {
  let finishAction;
  const actionReply = new Promise((resolve) => { finishAction = resolve; });
  const confirm = vi.spyOn(window, 'confirm').mockReturnValue(true);
  fetchWithAuthRetry.mockResolvedValueOnce(json({ ...fixture, beforeFileId: null, ...detail }))
    .mockResolvedValueOnce(photo())
    .mockReturnValueOnce(actionReply);
  try {
    renderInspection();
    const original = await screen.findByAltText('이번 점검');
    const url = original.getAttribute('src');
    trigger();
    fireEvent.click(screen.getByRole('button', { name: '이번 점검 사진 확대' }));
    expect(screen.getByRole('dialog')).toBeInTheDocument();
    await act(() => { finishAction(json(null, status)); });
    expect(await screen.findByRole('alert')).toHaveTextContent('점검 정보를 볼 권한이 없습니다.');
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    expect(screen.queryByAltText('이번 점검')).not.toBeInTheDocument();
    expect(revokeObjectURL).toHaveBeenCalledWith(url);
    expect(fetchWithAuthRetry).toHaveBeenCalledTimes(3);
  } finally {
    confirm.mockRestore();
  }
});

const analysisId = 'a'.repeat(32);
const pending = { ...fixture, beforeFileId: null, afterFileId: null, inspectionStatus: 'analysis_pending', analysisId };
const running = { ...pending, inspectionStatus: 'analysis_running' };

async function advanceRefresh(delay = 2000) {
  await act(async () => { await vi.advanceTimersByTimeAsync(delay); });
}

test('polls pending and running analyses using GET and stops after publishing the result', async () => {
  vi.useFakeTimers();
  fetchWithAuthRetry.mockResolvedValueOnce(json(pending))
    .mockResolvedValueOnce(json(running))
    .mockResolvedValueOnce(json({ ...running, tickets: [ticket], inspectionStatus: 'issue_detected' }));
  renderInspection();
  await advanceRefresh(0);
  expect(screen.getByText('분석 대기')).toBeInTheDocument();
  expect(screen.getByText('분석을 시작할 때 이전 점검 사진을 확인합니다.')).toBeInTheDocument();
  await advanceRefresh();
  expect(screen.getByText('분석 중')).toBeInTheDocument();
  expect(screen.getByText('비교할 이전 점검 사진이 없습니다.')).toBeInTheDocument();
  await advanceRefresh();
  expect(screen.getByText('문제 감지')).toBeInTheDocument();
  expect(screen.getByText('벽 균열')).toBeInTheDocument();
  await advanceRefresh(6000);
  expect(fetchWithAuthRetry.mock.calls.map(([path, options]) => [path, options.method])).toEqual(
    Array(3).fill([currentPath, 'GET']),
  );
});

test('cancels the active attempt, ignores an outdated status reply, and explicitly retries the cancelled ID', async () => {
  vi.useFakeTimers();
  let resolveStatus;
  const delayed = new Promise((resolve) => { resolveStatus = resolve; });
  const nextAnalysisId = 'b'.repeat(32);
  fetchWithAuthRetry.mockResolvedValueOnce(json(running))
    .mockReturnValueOnce(delayed)
    .mockResolvedValueOnce(json({ ...running, inspectionStatus: 'analysis_cancelled' }))
    .mockResolvedValueOnce(json({ ...pending, analysisId: nextAnalysisId }, 202))
    .mockResolvedValueOnce(json({ ...pending, inspectionId: 8, inspectionStatus: 'completed' }));
  renderInspection();
  await advanceRefresh(0);
  await advanceRefresh();
  const [, poll] = fetchWithAuthRetry.mock.calls[1];
  fireEvent.click(screen.getByRole('button', { name: '분석 취소' }));
  await advanceRefresh(0);
  expect(poll.signal.aborted).toBe(true);
  expect(screen.getByText('분석 취소')).toBeInTheDocument();
  await act(() => { resolveStatus(json(running)); });
  expect(screen.getByText('분석 취소')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: '분석 다시 시도' }));
  await advanceRefresh(0);
  expect(screen.getByText('분석 대기')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('link', { name: '다음 점검 열기' }));
  await advanceRefresh(6000);
  expect(screen.getByRole('heading', { name: '점검 #8' })).toBeInTheDocument();
  expect(fetchWithAuthRetry.mock.calls.map(([path, options]) => [path, options.method])).toEqual([
    [currentPath, 'GET'], [currentPath, 'GET'],
    [`${currentPath}/analysis/${analysisId}/cancel`, 'POST'],
    [`${currentPath}/retry?async=true&analysisId=${analysisId}`, 'POST'],
    [nextPath, 'GET'],
  ]);
});

test('pauses automatic reads after a failed status check and stops after permission loss on manual refresh', async () => {
  vi.useFakeTimers();
  fetchWithAuthRetry.mockResolvedValueOnce(json(running))
    .mockResolvedValueOnce(json(null, 503))
    .mockResolvedValueOnce(json(null, 403));
  renderInspection();
  await advanceRefresh(0);
  await advanceRefresh();
  expect(screen.getByRole('alert')).toHaveTextContent('분석 상태를 확인하지 못했습니다.');
  await advanceRefresh(6000);
  expect(fetchWithAuthRetry).toHaveBeenCalledTimes(2);
  fireEvent.click(screen.getByRole('button', { name: '분석 상태 새로고침' }));
  await advanceRefresh(0);
  expect(screen.getByRole('alert')).toHaveTextContent('점검 정보를 볼 권한이 없습니다.');
  await advanceRefresh(6000);
  expect(fetchWithAuthRetry).toHaveBeenCalledTimes(3);
});
