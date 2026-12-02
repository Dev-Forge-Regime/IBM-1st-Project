import { api } from '../../../app/http/axiosInstance';

export function isDocumentDownload(url) {
  return /^\/(?:api\/)?(?:files\/(?:admin\/)?\d+\/download|ai\/payment\/order-form\/download\/[^/?#]+)$/.test(url);
}

export async function downloadDocument(url) {
  if (!isDocumentDownload(url)) throw new Error('파일 주소가 올바르지 않습니다.');

  const response = await api.get(url, { responseType: 'blob' });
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
