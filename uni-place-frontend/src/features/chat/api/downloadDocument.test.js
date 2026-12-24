import { afterEach, expect, it, vi } from 'vitest';
import { api } from '../../../app/http/axiosInstance';
import { documentDownloadMessage, downloadDocument, isDocumentDownload } from './downloadDocument';

vi.mock('../../../app/http/axiosInstance', () => ({ api: { get: vi.fn() } }));

afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
  vi.useRealTimers();
});

it('fetches the existing document link through the authenticated API and downloads its blob', async () => {
  vi.useFakeTimers();
  const createObjectURL = vi.fn(() => 'blob:synthetic-document');
  const revokeObjectURL = vi.fn();
  vi.stubGlobal('URL', Object.assign(class extends URL {}, { createObjectURL, revokeObjectURL }));
  const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function () {
    expect(this.download).toBe('보고서.xlsx');
    expect(this.href).toBe('blob:synthetic-document');
  });
  const content = new Blob(['fixture']);
  api.get.mockResolvedValueOnce({
    data: content, headers: { 'content-disposition': "attachment; filename*=UTF-8''%EB%B3%B4%EA%B3%A0%EC%84%9C.xlsx" },
  });

  await downloadDocument('/api/files/43/download');
  expect(api.get).toHaveBeenCalledWith('/api/files/43/download', { responseType: 'blob' });
  expect(createObjectURL).toHaveBeenCalledWith(content);
  expect(click).toHaveBeenCalledOnce();
  vi.runAllTimers();
  expect(revokeObjectURL).toHaveBeenCalledWith('blob:synthetic-document');
});

it('recognizes order links and excludes external hosts from the authenticated download', () => {
  expect(isDocumentDownload('/api/ai/payment/order-form/download/purchase_order_fixture.xlsx')).toBe(true);
  expect(isDocumentDownload('https://example.invalid/api/files/43/download')).toBe(false);
});

it('explains expiration when the download error has a blob response', () => {
  expect(documentDownloadMessage({ response: { status: 410, data: new Blob() } }))
    .toBe('문서 보관 기간이 끝났습니다. 새로 생성해 주세요.');
  expect(documentDownloadMessage({ response: { status: 403 } }, '발주서를 다운로드할 수 없습니다.'))
    .toBe('발주서를 다운로드할 수 없습니다.');
});

it('discards a completed download when the view closed while waiting', async () => {
  const request = new AbortController();
  const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {});
  let finish;
  api.get.mockReturnValueOnce(new Promise((resolve) => { finish = resolve; }));

  const pending = downloadDocument('/api/files/43/download', request.signal);
  request.abort();
  finish({ data: new Blob(['fixture']) });
  await pending;

  expect(api.get).toHaveBeenLastCalledWith('/api/files/43/download', { responseType: 'blob', signal: request.signal });
  expect(click).not.toHaveBeenCalled();
});

it('allows encoded building names but rejects path separators and malformed escapes', () => {
  const prefix = '/api/ai/payment/order-form/download/purchase_order_';
  expect(isDocumentDownload(prefix + encodeURIComponent('본관') + '.xlsx')).toBe(true);
  for (const name of ['%2f', '%5C', '%252f', '%zz']) {
    expect(isDocumentDownload(prefix + name + '.xlsx')).toBe(false);
  }
});
