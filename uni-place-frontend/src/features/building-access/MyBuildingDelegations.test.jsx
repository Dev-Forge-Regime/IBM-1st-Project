import React from 'react';
import { act, fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { fetchWithAuthRetry } from '../../app/http/apiBase';
import MemberInfo from '../user/pages/MemberInfo';
import { useAuth } from '../user/hooks/useAuth';
import MyBuildingDelegations from './MyBuildingDelegations';

vi.mock('../../app/http/apiBase', () => ({ fetchWithAuthRetry: vi.fn() }));
vi.mock('../../app/layouts/components/Header', () => ({ default: () => null }));
vi.mock('../user/hooks/useAuth', () => ({ useAuth: vi.fn() }));
vi.mock('../user/api/authApi', () => ({
  authApi: { me: async () => ({}), meSocialAccounts: async () => [] },
}));

const accessPath = '/building-access';
const grant = {
  delegationId: 22,
  buildingId: 17,
  buildingName: '테스트 건물',
  userId: 'fixture-member',
  scope: 'CONTRACT_READ',
  expiresAt: '2099-01-02T00:30:00Z',
  status: 'ACTIVE',
};
const inspectionGrant = {
  ...grant,
  delegationId: 33,
  buildingId: 18,
  buildingName: '점검 건물',
  scope: 'INSPECTION_READ',
};
const contract = {
  contractId: 82,
  roomNo: 402,
  contractStatus: 'active',
  contractStart: '2026-12-01',
  contractEnd: null,
};
const inspection = {
  inspectionId: 92,
  spaceType: 'common_space',
  spaceId: 54,
  inspectionStatus: 'no_change',
  createdAt: '2026-12-01T09:30:22',
};
const answer = '계약 중 1건';
const json = (data, status = 200) =>
  new Response(JSON.stringify({ success: status < 400, data }), { status });
const firstPage = (...content) => ({ content, page: 1, totalPages: 1 });

beforeEach(() => {
  vi.resetAllMocks();
  vi.stubGlobal(
    'IntersectionObserver',
    class {
      observe() {}
      disconnect() {}
    }
  );
});
afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

function CurrentSearch() {
  return <span>{useLocation().search}</span>;
}

test.each(['user', 'tenant'])(
  'opens delegated building access from the %s member navigation',
  async (role) => {
    useAuth.mockReturnValue({
      user: { userId: 'fixture-member', userRole: role },
      loading: false,
    });
    fetchWithAuthRetry.mockResolvedValue(json([grant]));
    render(
      <MemoryRouter initialEntries={['/me']}>
        <MemberInfo />
        <CurrentSearch />
      </MemoryRouter>
    );
    fireEvent.click(screen.getAllByRole('button', { name: '건물 위임' })[0]);
    expect(
      await screen.findByRole('button', { name: '테스트 건물 · 계약 현황' })
    ).toBeInTheDocument();
    expect(screen.getByText('?tab=building-access')).toBeInTheDocument();
    expect(fetchWithAuthRetry).toHaveBeenCalledExactlyOnceWith(
      `${accessPath}/me`,
      expect.objectContaining({ method: 'GET' }),
      { auth: true }
    );
  }
);

test('keeps the delegation tab unavailable to administrators using the member page', async () => {
  useAuth.mockReturnValue({
    user: { userId: 'fixture-admin', userRole: 'admin' },
    loading: false,
  });
  await act(async () =>
    render(
      <MemoryRouter initialEntries={['/me?tab=building-access']}>
        <MemberInfo />
      </MemoryRouter>
    )
  );
  expect(screen.queryByRole('button', { name: '건물 위임' })).toBeNull();
  expect(fetchWithAuthRetry).not.toHaveBeenCalled();
});

test('shows only the selected scope and requests a fresh summary only when asked', async () => {
  fetchWithAuthRetry.mockImplementation(async (path) => {
    if (path === `${accessPath}/me`) return json([grant, inspectionGrant]);
    if (path === `${accessPath}/17/contracts?page=1&size=20`)
      return json(firstPage({ ...contract, fileId: 999 }));
    if (path === `${accessPath}/18/inspections?page=1&size=20`)
      return json(firstPage({ ...inspection, photoId: 888 }));
    if (path === `${accessPath}/17/summary?scope=CONTRACT_READ`)
      return json({ answer });
    throw new Error(`Unexpected path ${path}`);
  });
  render(<MyBuildingDelegations />);
  fireEvent.click(
    await screen.findByRole('button', { name: '테스트 건물 · 계약 현황' })
  );
  expect(await screen.findByRole('cell', { name: '402' })).toBeInTheDocument();
  expect(fetchWithAuthRetry.mock.calls.map(([path]) => path)).toEqual([
    `${accessPath}/me`,
    `${accessPath}/17/contracts?page=1&size=20`,
  ]);
  fireEvent.click(screen.getByRole('button', { name: 'AI 현황 요약' }));
  expect(await screen.findByText(answer)).toBeInTheDocument();
  const [, init, auth] = fetchWithAuthRetry.mock.calls.at(-1);
  expect(init).toEqual(
    expect.objectContaining({ method: 'POST', cache: 'no-store' })
  );
  expect(init.body).toBeUndefined();
  expect(auth).toEqual({ auth: true });
  fireEvent.click(
    screen.getByRole('button', { name: '점검 건물 · 점검 현황' })
  );
  expect(
    await screen.findByRole('cell', { name: '2026-12-01 09:30' })
  ).toBeInTheDocument();
  expect(screen.queryByText(answer)).toBeNull();
  expect(screen.queryByRole('cell', { name: '402' })).toBeNull();
  expect(screen.queryByRole('link')).toBeNull();
  expect(screen.queryByRole('cell', { name: /999|888/ })).toBeNull();
});

test('removes the summary and rows when paging reveals a revocation', async () => {
  let valid = true;
  fetchWithAuthRetry.mockImplementation(async (path) => {
    if (path === `${accessPath}/me`) return json(valid ? [grant] : []);
    if (path === `${accessPath}/17/contracts?page=1&size=20`)
      return json({ ...firstPage(contract), totalPages: 2 });
    if (path === `${accessPath}/17/summary?scope=CONTRACT_READ`)
      return json({ answer });
    if (path === `${accessPath}/17/contracts?page=2&size=20`) {
      valid = false;
      return json(null, 403);
    }
    throw new Error(`Unexpected path ${path}`);
  });
  render(<MyBuildingDelegations />);
  fireEvent.click(
    await screen.findByRole('button', { name: '테스트 건물 · 계약 현황' })
  );
  expect(await screen.findByRole('cell', { name: '402' })).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'AI 현황 요약' }));
  expect(await screen.findByText(answer)).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: '다음' }));
  expect(
    await screen.findByText('현재 받은 건물 위임이 없습니다.')
  ).toBeInTheDocument();
  expect(screen.queryByText(answer)).toBeNull();
  expect(screen.queryByRole('table')).toBeNull();
  expect(screen.queryByRole('button', { name: 'AI 현황 요약' })).toBeNull();
});

test('clears a selected grant at its deadline without requiring navigation', async () => {
  vi.useFakeTimers();
  vi.setSystemTime(new Date('2026-12-01T12:30:00Z'));
  fetchWithAuthRetry.mockImplementation(async (path) => {
    if (path === `${accessPath}/me`)
      return json([{ ...grant, expiresAt: '2026-12-01T12:30:05Z' }]);
    if (path === `${accessPath}/17/contracts?page=1&size=20`)
      return json(firstPage(contract));
    throw new Error(`Unexpected path ${path}`);
  });
  await act(async () => render(<MyBuildingDelegations />));
  await act(async () =>
    fireEvent.click(
      screen.getByRole('button', { name: '테스트 건물 · 계약 현황' })
    )
  );
  expect(screen.getByRole('cell', { name: '402' })).toBeInTheDocument();
  await act(async () => vi.advanceTimersByTimeAsync(5000));
  expect(
    screen.getByText('현재 받은 건물 위임이 없습니다.')
  ).toBeInTheDocument();
  expect(screen.queryByRole('table')).toBeNull();
});
