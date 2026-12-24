import { tokenStore } from '../../../app/http/tokenStore';
import { api } from '../../../app/http/axiosInstance';

export const expiredDocumentMessage = '문서 보관 기간이 끝났습니다. 새로 생성해 주세요.';

export function documentDownloadMessage(error, fallback = '파일을 다운로드할 수 없습니다.') {
  return error?.response?.status === 410 ? expiredDocumentMessage : fallback;
}

export function isDocumentDownload(url) {
  if (typeof url !== 'string') return false;
  if (/^\/(?:api\/)?files\/(?:admin\/)?\d+\/download$/.test(url)) return true;
  const match = url.match(/^\/(?:api\/)?ai\/payment\/order-form\/download\/([^/?#]+)$/);
  if (!match) return false;
  try {
    return /^purchase_order_[^/?#\\%]+\.xlsx$/i.test(decodeURIComponent(match[1]));
  } catch {
    return false;
  }
}

async function fetchDocument(url, signal) {
  const access = tokenStore.getAccess();

  const config = { responseType: 'blob' };
  if (signal) config.signal = signal;
  const response = await api.get(url, config);
  if (signal?.aborted || access !== tokenStore.getAccess()) return;
  return response;
}

export async function contractPreview(fileId, signal) {
  if (!Number.isSafeInteger(fileId) || fileId <= 0) throw new Error('잘못된 계약서 번호입니다.');
  const response = await fetchDocument(`/files/${fileId}/view`, signal);
  return response?.data;
}

export async function downloadDocument(url, signal) {
  if (!isDocumentDownload(url)) throw new Error('파일 주소가 올바르지 않습니다.');
  const response = await fetchDocument(url, signal);
  if (!response) return;
  const disposition = response.headers?.['content-disposition'] ?? '';
  const encodedFilename = disposition.match(/filename\*=UTF-8''([^;]+)/i)?.[1];
  const plainFilename = disposition.match(/filename="([^"]+)"/i)?.[1];
  const filename = encodedFilename ? decodeURIComponent(encodedFilename) : plainFilename ?? 'document.xlsx';
  const objectUrl = URL.createObjectURL(response.data);
  const link = document.createElement('a');
  link.href = objectUrl;
  link.download = filename;
  document.body.append(link);
  link.click();
  link.remove();
  setTimeout(() => URL.revokeObjectURL(objectUrl), 1000);
}
