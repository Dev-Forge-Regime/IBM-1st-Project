// src/features/support/api/supportApi.js
import { fetchWithAuthRetry } from '../../../app/http/apiBase';

function normalizeSupportCode(value) {
  const raw = String(value ?? '').trim();
  if (!raw) return 'SUP_GENERAL';

  const upper = raw.toUpperCase();
  if (upper === 'ALL') return 'ALL';
  if (upper === 'SUP_GENERAL' || upper === 'GENERAL') return 'SUP_GENERAL';
  if (upper === 'SUP_BILLING' || upper === 'BILLING') return 'SUP_BILLING';

  // COMP_*, QNA_* 는 그대로 백엔드로 전달 (서버에서 직접 처리)
  if (upper.startsWith('QNA_') || upper.startsWith('COMP_')) return upper;

  return upper;
}

async function request(
  path,
  { method = 'GET', body, headers = {}, auth = false, signal } = {}
) {
  const res = await fetchWithAuthRetry(
    path,
    {
      method,
      signal,
      cache: auth ? 'no-store' : 'default',
      redirect: auth ? 'error' : 'follow',
      headers: {
        'Content-Type': 'application/json',
        ...headers,
      },
      credentials: 'same-origin',
      body: body ? JSON.stringify(body) : undefined,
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
      (typeof payload === 'string'
        ? payload
        : '\uC694\uCCAD\uC5D0 \uC2E4\uD328\uD588\uC2B5\uB2C8\uB2E4.');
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

// Keep bearer tokens on our own API paths. Storage and view URLs from file
// metadata are never used as request destinations.
function positiveId(value) {
  if (!Number.isSafeInteger(value) || value < 1)
    throw new Error('잘못된 파일 또는 게시글 번호입니다.');
  return value;
}

async function uploadFiles(fileParentType, fileParentId, files, signal) {
  const formData = new FormData();
  formData.append('fileParentType', fileParentType);
  formData.append('fileParentId', String(positiveId(fileParentId)));
  files.forEach((f) => formData.append('files', f));

  const res = await fetchWithAuthRetry(
    '/files',
    { method: 'POST', body: formData, signal, redirect: 'error' },
    { auth: true }
  );
  const payload = await res.json().catch(() => null);
  const data = payload?.data ?? payload;
  if (
    !res.ok ||
    payload?.success === false ||
    data?.files?.length !== files.length
  ) {
    throw new Error('사진 업로드를 확인할 수 없습니다.');
  }
  return data;
}

async function getFilesByParent(fileParentType, fileParentId, signal) {
  const query = buildQuery({
    fileParentType,
    fileParentId: positiveId(fileParentId),
  });
  const files = await request(`/files${query}`, { auth: true, signal });
  if (!Array.isArray(files)) throw new Error('첨부파일을 불러오지 못했습니다.');
  return files.filter(
    (file) =>
      Number.isSafeInteger(file?.fileId) &&
      file.fileId > 0 &&
      (file.fileParentId == null || file.fileParentId === fileParentId) &&
      (file.fileParentType == null || file.fileParentType === fileParentType)
  );
}

async function getAttachment(fileId, action, signal) {
  if (action !== 'view' && action !== 'download')
    throw new Error('잘못된 파일 요청입니다.');
  const res = await fetchWithAuthRetry(
    `/files/${positiveId(fileId)}/${action}`,
    { cache: 'no-store', redirect: 'error', signal },
    { auth: true }
  );
  if (!res.ok) {
    const error = new Error('첨부파일을 열 수 없습니다.');
    error.status = res.status;
    throw error;
  }
  const blob = await res.blob();
  if (!blob.size || /(?:json|html|xml)/i.test(blob.type))
    throw new Error('지원하지 않는 첨부파일입니다.');
  return blob;
}

export const supportApi = {
  // ===== 파일 =====
  uploadFiles,
  getFilesByParent,
  getAttachment,

  // ===== FAQ =====
  getFaqs: (params = {}) => {
    const defaults = { page: 1, size: 10, sort: 'faqId', direct: 'DESC' };
    return request(`/faqs${buildQuery({ ...defaults, ...params })}`);
  },
  getFaqDetail: (faqId) => request(`/faqs/${faqId}`),
  createFaq: (body) =>
    request('/faqs', {
      method: 'POST',
      body: {
        ...body,
        code: normalizeSupportCode(body?.code),
      },
      auth: true,
    }),
  updateFaq: (faqId, body) =>
    request(`/faqs/${faqId}`, {
      method: 'PUT',
      body: {
        ...body,
        code: normalizeSupportCode(body?.code),
      },
      auth: true,
    }),
  deleteFaq: (faqId) =>
    request(`/faqs/${faqId}`, { method: 'DELETE', auth: true }),

  // ===== Notice =====
  getNotices: (params = {}) => {
    const defaults = { page: 1, size: 10, sort: 'noticeId', direct: 'DESC' };
    return request(`/notices${buildQuery({ ...defaults, ...params })}`);
  },
  getNoticeDetail: (noticeId) => request(`/notices/${noticeId}`),
  createNotice: (body) =>
    request('/notices', {
      method: 'POST',
      body: {
        ...body,
        code: normalizeSupportCode(body?.code),
        importance: body?.importance ?? 'N',
        noticeSt: body?.noticeSt ?? 'notice',
      },
      auth: true,
    }),
  updateNotice: (noticeId, body) =>
    request(`/notices/${noticeId}`, {
      method: 'PUT',
      body: {
        ...body,
        code: body?.code ? normalizeSupportCode(body?.code) : body?.code,
      },
      auth: true,
    }),
  deleteNotice: (noticeId) =>
    request(`/notices/${noticeId}`, { method: 'DELETE', auth: true }),

  // ===== QnA =====
  getQnas: (params = {}) => {
    const defaults = { page: 1, size: 10, sort: 'qnaId', direct: 'DESC' };
    const merged = { ...defaults, ...params };
    if (merged.code) {
      const normalized = normalizeSupportCode(merged.code);
      merged.code = normalized === 'ALL' ? '' : normalized;
    }
    return request(`/qna${buildQuery(merged)}`, { auth: true });
  },
  getQnaDetail: (qnaId, signal) =>
    request(`/qna/${qnaId}`, { auth: true, signal }),
  getQnaReplies: (qnaId, signal) =>
    request(`/qna/${qnaId}/replies`, { auth: true, signal }),
  createQna: (body, signal) =>
    request('/qna', {
      signal,
      method: 'POST',
      body: { ...body, code: normalizeSupportCode(body?.code) },
      auth: true,
    }),
  createQnaAnswer: (qnaId, body) =>
    request(`/qna/${qnaId}/answer`, { method: 'POST', body, auth: true }),
  updateQnaAnswer: (qnaId, body) =>
    request(`/qna/${qnaId}/answer`, { method: 'PUT', body, auth: true }),
  updateQna: (qnaId, body, signal) =>
    request(`/qna/${qnaId}`, {
      signal,
      method: 'PUT',
      body: {
        qnaTitle: body?.qnaTitle,
        qnaCtnt: body?.qnaCtnt,
      },
      auth: true,
    }),
  deleteQna: (qnaId) =>
    request(`/qna/${qnaId}`, { method: 'DELETE', auth: true }),

  // ===== Complains =====
  getComplains: (params = {}) => {
    const defaults = { page: 1, size: 10 };
    const merged = { ...defaults, ...params };
    if (merged.code) {
      const normalized = normalizeSupportCode(merged.code);
      merged.code = normalized === 'ALL' ? '' : normalized;
    }
    return request(`/complains${buildQuery(merged)}`, { auth: true });
  },
  getMyComplains: (params = {}) => {
    const defaults = { page: 1, size: 10 };
    const merged = { ...defaults, ...params };
    return request(
      `/complains/me${buildQuery({ page: merged.page, size: merged.size })}`,
      { auth: true }
    );
  },
  getComplainDetail: (compId, signal) =>
    request(`/complains/${compId}`, { auth: true, signal }),
  createComplain: (body, signal) =>
    request('/complains', {
      signal,
      method: 'POST',
      body: { ...body, code: normalizeSupportCode(body?.code) },
      auth: true,
    }),
  updateComplain: (compId, body) =>
    request(`/complains/${compId}`, {
      method: 'PUT',
      body: {
        compTitle: body?.compTitle,
        compCtnt: body?.compCtnt,
      },
      auth: true,
    }),
  updateComplainStatus: (compId, compSt, { expectedCompSt, signal } = {}) =>
    request(`/complains/${compId}/status`, {
      method: 'PATCH',
      signal,
      body: { compSt, expectedCompSt },
      auth: true,
    }),
  /** 관리자 답변 등록 - reply_ck='Y' + 상태 변경 + 답변 내용 저장 */
  createComplainReply: (compId, body, signal) =>
    request(`/complains/${compId}/reply`, {
      method: 'POST',
      signal,
      body: {
        compSt: body?.compSt ?? 'resolved',
        expectedCompSt: body?.expectedCompSt,
        expectedReplyCtnt: body?.expectedReplyCtnt,
        replyCtnt: body?.replyCtnt,
      },
      auth: true,
    }),
  deleteComplain: (compId) =>
    request(`/complains/${compId}`, { method: 'DELETE', auth: true }),
};
