import { api } from '../../../app/http/axiosInstance';

export const expiredDocumentMessage = '문서 보관 기간이 끝났습니다. 새로 생성해 주세요.';

export function documentDownloadMessage(error, fallback = '파일을 다운로드할 수 없습니다.') {
  return error?.response?.status === 410 ? expiredDocumentMessage : fallback;
}

export function isDocumentDownload(url) {
  return typeof url === 'string' &&
    /^\/(?:api\/)?(?:files\/(?:admin\/)?\d+\/download|ai\/payment\/order-form\/download\/[^/?#]+)$/.test(url);
}

export async function downloadDocument(url, signal) {
  if (!isDocumentDownload(url)) throw new Error('파일 주소가 올바르지 않습니다.');

  const config = { responseType: 'blob' };
  if (signal) config.signal = signal;
  const response = await api.get(url, config);
  if (signal?.aborted) return;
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
