import { api } from '../../../app/http/axiosInstance';
import { fetchWithAuthRetry } from '../../../app/http/apiBase';

function getAccessToken() {
  return localStorage.getItem('access_token') || '';
}

async function request(
  path,
  { method = 'GET', body, headers = {}, auth = false, signal } = {}
) {
  const res = await fetchWithAuthRetry(
    path,
    {
      method,
      headers: {
        'Content-Type': 'application/json',
        ...(auth && getAccessToken()
          ? { Authorization: `Bearer ${getAccessToken()}` }
          : {}),
        ...headers,
      },
      credentials: 'same-origin',
      body: body ? JSON.stringify(body) : undefined,
      signal,
    },
    { auth }
  );

  if (res.status === 204) return null;

  const contentType = res.headers.get('content-type') || '';
  const isJson = contentType.includes('application/json');
  const payload = isJson
    ? await res.json().catch(() => null)
    : await res.text().catch(() => null);

  const api =
    payload && typeof payload === 'object' && 'success' in payload
      ? payload
      : null;

  if (!res.ok || (api && api.success === false)) {
    const message =
      (api && api.message) ||
      (payload && payload.message) ||
      (typeof payload === 'string' ? payload : '요청에 실패했습니다.');
    const error = new Error(message);
    error.status = res.status;
    error.errorCode = api?.errorCode;
    error.data = payload;
    throw error;
  }

  return api ? api.data : payload;
}

function buildQuery(params = {}) {
  const entries = Object.entries(params).filter(
    ([, v]) => v !== undefined && v !== null && v !== ''
  );
  if (!entries.length) return '';
  return '?' + new URLSearchParams(entries).toString();
}

export const reservationApi = {
  // ===== SpaceReservationController =====
  reservableSpaces: ({
    buildingId,
    date,
    spaceName,
    page = 1,
    size = 10,
    sort = 'spaceId',
    direct = 'DESC',
  }) => {
    const q = buildQuery({ buildingId, date, spaceName, page, size, sort, direct });
    // 주의: tenant(입주자) / 로그인한 사용자만 예약 가능하도록 서버에서 권한 검사 포함
    return request(`/space-reservations/spaces${q}`, { auth: true });
  },

  reservableSpace: ({ buildingId, date, spaceId }) =>
    request(`/space-reservations/spaces/${spaceId}${buildQuery({ buildingId, date })}`, { auth: true }),

  async recommendSpaceSlot({ buildingId, spaceId, date, srNoPeople, usagePattern } = {}, signal) {
    const response = await api.post('/ai/common-space/recommend', { buildingId, spaceId, date, srNoPeople, usagePattern }, {
      signal,
      timeout: 5000,
    });
    return response.data?.data;
  },

  async createSpaceReservation(body, signal) {
    const booking = await request('/space-reservations', { method: 'POST', body, auth: true, signal });
    if (!Number.isInteger(booking?.reservationId)) {
      throw new Error('예약 응답을 확인할 수 없습니다.');
    }
    return booking;
  },

  async spaceReservationByRequestKey(key, signal) {
    const booking = await request(`/space-reservations/requests/${encodeURIComponent(key)}`, { auth: true, signal });
    if (!Number.isInteger(booking?.reservationId)) {
      throw new Error('예약 응답을 확인할 수 없습니다.');
    }
    return booking;
  },

  mySpaceReservations: ({
    page = 1,
    size = 10,
    sort = 'reservationId',
    direct = 'DESC',
    status,
  } = {}, signal) => {
    const q = buildQuery({ page, size, sort, direct, status });
    return request(`/space-reservations/me${q}`, { auth: true, signal });
  },

  cancelSpaceReservation: (reservationId) =>
    request(`/space-reservations/cancel/${reservationId}`, {
      method: 'PUT',
      auth: true,
    }),

  // ===== TourReservationController =====
  reservableRooms: ({
    buildingId,
    buildingNm,
    page = 1,
    size = 10,
    sort = 'roomId',
    direct = 'DESC',
  }, signal) => {
    const q = buildQuery({ buildingId, buildingNm, page, size, sort, direct });
    return request(`/tour-reservations/rooms${q}`, { signal });
  },

  reservableTourSlots: ({ buildingId, roomId, date }, signal) => {
    const q = buildQuery({ buildingId, roomId, date });
    return request(`/tour-reservations/slots${q}`, { signal });
  },

  createTourReservation: (body) =>
    request(`/tour-reservations`, { method: 'POST', body }),

  lookupTourReservations: (
    body,
    { page = 1, size = 10, sort = 'tourId', direct = 'DESC', status } = {}
  ) => {
    const q = buildQuery({ page, size, sort, direct, status });
    return request(`/tour-reservations/lookup${q}`, { method: 'POST', body });
  },

  recoverTourReservation: (body) =>
    request('/tour-reservations/recover', { method: 'POST', body }),

  cancelTourReservation: (tourId, body) =>
    request(`/tour-reservations/cancel/${tourId}`, { method: 'PUT', body }),
};
