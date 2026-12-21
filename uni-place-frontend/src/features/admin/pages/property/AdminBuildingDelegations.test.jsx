import React from 'react';
import {
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { fetchWithAuthRetry } from '../../../../app/http/apiBase';
import { adminApi } from '../../api/adminApi';
import AdminBuildingList from './AdminBuildingList';

vi.mock('../../../../app/http/apiBase', () => ({
  fetchWithAuthRetry: vi.fn(),
}));
vi.mock('../../api/adminApi', () => ({ adminApi: { getBuildings: vi.fn() } }));

const building = { buildingId: 17, buildingNm: '테스트 건물' };
const member = 'fixture-tenant';
const path = '/admin/buildings/17/delegations';
const expiry = '2099-01-02T00:30:00.000Z';
const grant = {
  delegationId: 71,
  buildingId: 17,
  buildingName: building.buildingNm,
  userId: member,
  scope: 'INSPECTION_READ',
  grantedAt: '2026-01-01T00:00:00Z',
  expiresAt: expiry,
  status: 'ACTIVE',
};
const json = (data, status = 200, message) =>
  new Response(JSON.stringify({ success: status < 400, data, message }), {
    status,
  });
const firstPage = (content) => ({
  content,
  page: 1,
  totalPages: 1,
  totalElements: content.length,
});

beforeEach(() => {
  vi.resetAllMocks();
  adminApi.getBuildings.mockResolvedValue(firstPage([building]));
});
afterEach(() => vi.restoreAllMocks());

async function openDelegations() {
  render(<AdminBuildingList />);
  fireEvent.click(
    await screen.findByRole('button', { name: '테스트 건물 위임 관리' })
  );
  return within(screen.getByRole('dialog'));
}

test('grants one scope with Korean-time expiry, then revokes it from the selected building', async () => {
  let current = null;
  fetchWithAuthRetry.mockImplementation(async (requested, init) => {
    if (requested === `${path}?page=1&size=20` && init.method === 'GET')
      return json(firstPage(current ? [current] : []));
    if (requested === path && init.method === 'POST')
      return json((current = grant));
    if (requested === `${path}/71/revoke` && init.method === 'POST') {
      current = {
        ...grant,
        status: 'REVOKED',
        revokedAt: '2026-01-01T12:00:00Z',
      };
      return json(current);
    }
    throw new Error(`Unexpected path ${requested}`);
  });
  const dialog = await openDelegations();
  await dialog.findByText('이 건물에 위임 기록이 없습니다.');
  fireEvent.change(dialog.getByLabelText('대상 사용자 ID'), {
    target: { value: ` ${member} ` },
  });
  fireEvent.change(dialog.getByLabelText('읽기 권한'), {
    target: { value: 'INSPECTION_READ' },
  });
  fireEvent.change(dialog.getByLabelText('만료 시각 (한국시간)'), {
    target: { value: '2099-01-02T09:30' },
  });
  fireEvent.click(dialog.getByRole('button', { name: '위임 부여' }));
  const revoke = await dialog.findByRole('button', {
    name: `${member} 점검 현황 위임 회수`,
  });
  expect(dialog.getByText('읽기 위임을 부여했습니다.')).toBeInTheDocument();
  const [, request, auth] = fetchWithAuthRetry.mock.calls.find(
    ([requested]) => requested === path
  );
  expect(auth).toEqual({ auth: true });
  expect(JSON.parse(request.body)).toEqual({
    requestId: expect.stringMatching(/^[0-9a-f]{32}$/),
    userId: member,
    scope: 'INSPECTION_READ',
    expiresAt: expiry,
  });
  fireEvent.click(revoke);
  expect(await dialog.findByText(/회수됨/)).toBeInTheDocument();
  expect(
    dialog.getByText('읽기 위임이 회수된 상태입니다.')
  ).toBeInTheDocument();
  expect(
    dialog.queryByRole('button', { name: `${member} 점검 현황 위임 회수` })
  ).toBeNull();
  expect(fetchWithAuthRetry).toHaveBeenCalledWith(
    `${path}/71/revoke`,
    expect.objectContaining({ method: 'POST' }),
    { auth: true }
  );
});

test('can safely retry a lost grant response and shows state conflicts', async () => {
  let posts = 0;
  fetchWithAuthRetry.mockImplementation(async (requested) => {
    if (requested === `${path}?page=1&size=20`) return json(firstPage([]));
    if (requested !== path) throw new Error(`Unexpected path ${requested}`);
    posts += 1;
    if (posts === 1) throw new Error('응답 연결이 끊겼습니다.');
    return json(null, 409);
  });
  const dialog = await openDelegations();
  await dialog.findByText('이 건물에 위임 기록이 없습니다.');
  fireEvent.change(dialog.getByLabelText('대상 사용자 ID'), {
    target: { value: member },
  });
  fireEvent.change(dialog.getByLabelText('만료 시각 (한국시간)'), {
    target: { value: '2099-01-02T09:30' },
  });
  fireEvent.click(dialog.getByRole('button', { name: '위임 부여' }));
  expect(await dialog.findByRole('alert')).toHaveTextContent(
    '응답 연결이 끊겼습니다.'
  );
  await waitFor(() =>
    expect(dialog.getByRole('button', { name: '위임 부여' })).toBeEnabled()
  );
  fireEvent.click(dialog.getByRole('button', { name: '위임 부여' }));
  expect(await dialog.findByRole('alert')).toHaveTextContent(
    '현재 위임 상태와 충돌합니다'
  );
  const bodies = fetchWithAuthRetry.mock.calls
    .filter(([requested]) => requested === path)
    .map(([, init]) => init.body);
  expect(bodies).toHaveLength(2);
  expect(bodies[0]).toBe(bodies[1]);
});

test.each([
  ['REVOKED', '이 요청의 읽기 위임은 이미 회수되었습니다.', /회수됨/],
  ['EXPIRED', '이 요청의 읽기 위임은 이미 만료되었습니다.', /만료됨/],
])(
  'reports the saved %s state when retrying a grant',
  async (status, message, historyStatus) => {
    const requests = [];
    const saved = { ...grant, scope: 'CONTRACT_READ', status };
    fetchWithAuthRetry.mockImplementation(async (requested, init) => {
      if (requested === `${path}?page=1&size=20`) {
        return json(firstPage(requests.length ? [saved] : []));
      }
      if (requested !== path) throw new Error(`Unexpected path ${requested}`);
      requests.push(JSON.parse(init.body));
      if (requests.length === 1) throw new Error('응답 연결이 끊겼습니다.');
      return json(saved);
    });
    const dialog = await openDelegations();
    await dialog.findByText('이 건물에 위임 기록이 없습니다.');
    fireEvent.change(dialog.getByLabelText('대상 사용자 ID'), {
      target: { value: member },
    });
    fireEvent.change(dialog.getByLabelText('만료 시각 (한국시간)'), {
      target: { value: '2099-01-02T09:30' },
    });
    const submit = dialog.getByRole('button', { name: '위임 부여' });
    fireEvent.click(submit);
    expect(await dialog.findByRole('alert')).toHaveTextContent(
      '응답 연결이 끊겼습니다.'
    );
    if (status === 'EXPIRED')
      vi.spyOn(Date, 'now').mockReturnValue(Date.parse(expiry) + 1);
    fireEvent.click(submit);
    expect(await dialog.findByText(message)).toBeInTheDocument();
    expect(
      await dialog.findByRole('cell', { name: historyStatus })
    ).toBeInTheDocument();
    expect(dialog.queryByText('읽기 위임을 부여했습니다.')).toBeNull();
    expect(requests).toHaveLength(2);
    expect(requests[1]).toEqual(requests[0]);
  }
);

test('reports expiry when the grant expires before the revoke request completes', async () => {
  const expired = { ...grant, status: 'EXPIRED' };
  fetchWithAuthRetry
    .mockResolvedValueOnce(json(firstPage([grant])))
    .mockResolvedValueOnce(json(expired))
    .mockResolvedValueOnce(json(firstPage([expired])));
  const dialog = await openDelegations();
  fireEvent.click(
    await dialog.findByRole('button', { name: `${member} 점검 현황 위임 회수` })
  );
  expect(
    await dialog.findByText('읽기 위임이 회수 전에 만료되었습니다.')
  ).toBeInTheDocument();
  expect(
    await dialog.findByRole('cell', { name: '만료됨' })
  ).toBeInTheDocument();
  expect(dialog.queryByText('읽기 위임이 회수된 상태입니다.')).toBeNull();
  expect(
    dialog.queryByRole('button', { name: `${member} 점검 현황 위임 회수` })
  ).toBeNull();
});

test('hides controls and history after a denied request', async () => {
  fetchWithAuthRetry
    .mockResolvedValueOnce(json(firstPage([grant])))
    .mockResolvedValueOnce(json(null, 403, '접근 권한이 없습니다.'));
  const dialog = await openDelegations();
  fireEvent.click(
    await dialog.findByRole('button', { name: `${member} 점검 현황 위임 회수` })
  );
  expect(await dialog.findByRole('alert')).toHaveTextContent(
    '접근 권한이 없습니다.'
  );
  expect(dialog.queryByLabelText('대상 사용자 ID')).toBeNull();
  expect(dialog.queryByText(member)).toBeNull();
});
