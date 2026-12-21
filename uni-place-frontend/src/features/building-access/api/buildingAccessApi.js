import { fetchWithAuthRetry } from '../../../app/http/apiBase';

export const delegationScopes = {
  CONTRACT_READ: { label: '계약 현황', path: 'contracts' },
  INSPECTION_READ: { label: '점검 현황', path: 'inspections' },
};

async function request(path, { signal, method = 'GET', body } = {}) {
  const response = await fetchWithAuthRetry(
    path,
    {
      method,
      signal,
      cache: 'no-store',
      ...(body === undefined
        ? {}
        : {
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify(body),
          }),
    },
    { auth: true }
  );
  const payload = await response.json().catch(() => null);
  if (!response.ok || !payload?.success) {
    const error = new Error(
      payload?.message || '요청을 처리하지 못했습니다. 다시 시도해 주세요.'
    );
    error.status = response.status;
    throw error;
  }
  return payload.data;
}

const adminPath = (buildingId) =>
  `/admin/buildings/${encodeURIComponent(buildingId)}/delegations`;
const memberPath = (buildingId) =>
  `/building-access/${encodeURIComponent(buildingId)}`;
const pageQuery = (page) => `?page=${page}&size=20`;

export const buildingAccessApi = {
  history: (buildingId, page, signal) =>
    request(adminPath(buildingId) + pageQuery(page), { signal }),
  grant: (buildingId, body, signal) =>
    request(adminPath(buildingId), { method: 'POST', body, signal }),
  revoke: (buildingId, delegationId, signal) =>
    request(
      `${adminPath(buildingId)}/${encodeURIComponent(delegationId)}/revoke`,
      { method: 'POST', signal }
    ),
  mine: (signal) => request('/building-access/me', { signal }),
  records: (buildingId, scope, page, signal) =>
    request(
      `${memberPath(buildingId)}/${delegationScopes[scope].path}${pageQuery(page)}`,
      { signal }
    ),
  summary: (buildingId, scope, signal) =>
    request(
      `${memberPath(buildingId)}/summary?scope=${encodeURIComponent(scope)}`,
      { method: 'POST', signal }
    ),
};
