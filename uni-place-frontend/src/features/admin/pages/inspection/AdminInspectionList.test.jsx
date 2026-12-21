import React from 'react';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useParams } from 'react-router-dom';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { fetchWithAuthRetry } from '../../../../app/http/apiBase';
import AdminInspectionList from './AdminInspectionList';

vi.mock('../../../../app/http/apiBase', () => ({ fetchWithAuthRetry: vi.fn() }));
vi.mock('../../../user/hooks/useAuth', () => ({ useAuth: () => ({ user: { userId: 'admin-fixture' } }) }));

const listPath = '/admin/inspections';
const createPath = `${listPath}?async=true`;
const storageKey = 'inspection-requests:admin-fixture';
const json = (data, status = 200) => new Response(JSON.stringify({ success: status < 400, data }), {
  status,
  headers: { 'Content-Type': 'application/json' },
});
const registered = { inspectionId: 82, inspectionStatus: 'analysis_pending' };

beforeEach(() => {
  vi.resetAllMocks();
  sessionStorage.clear();
  vi.stubGlobal('URL', Object.assign(class extends URL {}, {
    createObjectURL: vi.fn(() => 'blob:inspection-upload'),
    revokeObjectURL: vi.fn(),
  }));
});
afterEach(() => vi.unstubAllGlobals());

function DetailFixture() {
  const { inspectionId } = useParams();
  return <h1>점검 {inspectionId} 상세</h1>;
}

function renderList() {
  return render(
    <MemoryRouter initialEntries={[listPath]}>
      <Routes>
        <Route path={listPath} element={<AdminInspectionList />} />
        <Route path={`${listPath}/:inspectionId`} element={<DetailFixture />} />
      </Routes>
    </MemoryRouter>
  );
}

async function fillForm() {
  fireEvent.click(await screen.findByRole('button', { name: /새 점검 등록/ }));
  fireEvent.change(screen.getByLabelText('공간 ID'), { target: { value: '23' } });
  fireEvent.change(screen.getByLabelText(/점검 이미지/), {
    target: { files: [new File(['private fixture image'], 'fixture.png', { type: 'image/png' })] },
  });
}

function submissions() {
  return fetchWithAuthRetry.mock.calls.filter(([path]) => path === createPath).map(([, request]) => request.body);
}

test('submits an asynchronous registration with a request ID and opens the accepted inspection', async () => {
  fetchWithAuthRetry.mockImplementation((path) =>
    Promise.resolve(path === createPath ? json(registered, 202) : json({ content: [] }))
  );
  renderList();
  await fillForm();
  fireEvent.click(screen.getByRole('button', { name: '점검 등록' }));
  expect(await screen.findByRole('heading', { name: '점검 82 상세' })).toBeInTheDocument();
  const [form] = submissions();
  expect(form.get('requestId')).toMatch(/^[0-9a-f]{32}$/);
  expect(form.get('spaceId')).toBe('23');
  expect(form.get('afterImage').name).toBe('fixture.png');
  expect(sessionStorage.getItem(storageKey)).toBeNull();
  await waitFor(() => expect(URL.revokeObjectURL).toHaveBeenCalledWith('blob:inspection-upload'));
});

test('recovers a registration across reload with an authenticated GET and only persists its request ID', async () => {
  fetchWithAuthRetry.mockImplementation((path) => {
    if (path === createPath) return Promise.reject(new TypeError('Lost response'));
    return Promise.resolve(path === listPath + '?page=0&size=10' ? json({ content: [] }) : json(null, 404));
  });
  const original = renderList();
  await fillForm();
  fireEvent.change(screen.getByLabelText(/점검 메모/), { target: { value: 'private fixture memo' } });
  fireEvent.click(screen.getByRole('button', { name: '점검 등록' }));
  expect(await screen.findByRole('alert')).toHaveTextContent('등록 결과를 확인하지 못했습니다.');
  const [form] = submissions();
  const requestId = form.get('requestId');
  const recoveryPath = `${listPath}/requests/${requestId}`;
  expect(sessionStorage.getItem(storageKey)).toBe(JSON.stringify([requestId]));
  original.unmount();

  fetchWithAuthRetry.mockImplementation((path) =>
    Promise.resolve(path === recoveryPath ? json(registered) : json({ content: [] }))
  );
  renderList();
  expect(await screen.findByRole('heading', { name: '점검 82 상세' })).toBeInTheDocument();
  expect(fetchWithAuthRetry).toHaveBeenCalledWith(
    recoveryPath, { cache: 'no-store', signal: expect.any(AbortSignal) }, { auth: true },
  );
  expect(submissions()).toHaveLength(1);
  expect(sessionStorage.getItem(storageKey)).toBeNull();
});

test('uses the same ID for unchanged input and a new ID after choosing another photo', async () => {
  fetchWithAuthRetry.mockImplementation((path) => {
    if (path === createPath) return Promise.reject(new TypeError('Lost response'));
    return Promise.resolve(path.startsWith(`${listPath}/requests/`) ? json(null, 404) : json({ content: [] }));
  });
  renderList();
  await fillForm();
  const submit = () => fireEvent.click(screen.getByRole('button', { name: '점검 등록' }));
  submit();
  await screen.findByRole('alert');
  submit();
  await waitFor(() => expect(submissions()).toHaveLength(2));
  await screen.findByRole('alert');
  fireEvent.change(screen.getByLabelText(/점검 이미지/), {
    target: { files: [new File(['another image'], 'another.png', { type: 'image/png' })] },
  });
  submit();
  await waitFor(() => expect(submissions()).toHaveLength(3));
  const [first, second, third] = submissions().map((form) => form.get('requestId'));
  expect(first).toBe(second);
  expect(third).not.toBe(first);
  expect(sessionStorage.getItem(storageKey)).toBe(JSON.stringify([third, first]));
});

test('keeps the form open on a receipt conflict and never navigates to the other inspection', async () => {
  fetchWithAuthRetry.mockImplementation((path) => {
    if (path === createPath) return Promise.resolve(json(null, 409));
    return Promise.resolve(path.startsWith(`${listPath}/requests/`) ? json(registered) : json({ content: [] }));
  });
  renderList();
  await fillForm();
  fireEvent.click(screen.getByRole('button', { name: '점검 등록' }));
  expect(await screen.findByRole('alert')).toHaveTextContent('이미 다른 점검에 사용한 요청 번호');
  expect(sessionStorage.getItem(storageKey)).toBeNull();
  expect(fetchWithAuthRetry.mock.calls.some(([url]) => url.startsWith(`${listPath}/requests/`))).toBe(false);
});
