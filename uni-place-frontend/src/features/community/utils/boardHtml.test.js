import { expect, test } from 'vitest';
import { sanitizeBoardHtml, boardFileUrl } from './boardHtml';

test('the board editor keeps formatting, colors, sizes and alignment but strips non-editor CSS', () => {
  const clean = sanitizeBoardHtml(
    '<div style="text-align: center; position:fixed; background: url(https://example.invalid/pixel)">' +
      '<b>제목</b><br><i>설명</i><u>밑줄</u><font style="font-size: 18px" color="#ef4444">색</font>' +
      '<span style="color: rgb(17, 24, 39); font-size: 99px; text-decoration: underline">내용</span></div>'
  );
  expect(clean).toContain('<b>제목</b><br><i>설명</i><u>밑줄</u>');
  expect(clean).toContain('text-align: center');
  expect(clean).toContain('font-size: 18px');
  expect(clean).toContain('color="#ef4444"');
  expect(clean).toContain('color: rgb(17, 24, 39)');
  expect(clean).toContain('text-decoration: underline');
  expect(clean).not.toMatch(/position|background|example.invalid|99px/);
});

test('only inert formatting and safe links survive untrusted rich text', () => {
  const clean = sanitizeBoardHtml(
    '<div data-x="a" id="test" onclick="void(0)"><style>body{display:none}</style>' +
      '<script type="text/plain">not-code</script><iframe></iframe><form><input></form><svg></svg>' +
      '<a href="javascript:void(0)">bad</a><a href="//example.invalid">ambiguous</a>' +
      '<a href="https://example.invalid/page" ping="/ping">good</a><a href="/community">community</a></div>'
  );
  expect(clean).not.toMatch(
    /onclick|data-x|id=|<style|script|<iframe|<input|<form|<svg|javascript|ping=|href="\/\//
  );
  expect(clean).toContain(
    'href="https://example.invalid/page" rel="noreferrer noopener"'
  );
  expect(clean).toContain('href="/community"');
});

test('only local file views and known board uploads may load images', () => {
  const clean = sanitizeBoardHtml(
    '<img src="https://example.invalid/pixel"><img src="data:image/png;base64,AA==">' +
      '<img src="/api/files/1/view?query=private"><img src="/api/users/me">' +
      '<img src="/api/files/5/view" srcset="https://example.invalid/pixel" onerror="void(0)">' +
      '<img src="/files/6/view"><img src="https://example.invalid/known"><img src="blob:pending">',
    [{ fileId: 7, viewUrl: 'https://example.invalid/known' }, { fileId: 8 }],
    [null, { blobUrl: 'blob:pending' }]
  );
  expect(clean).toBe(
    [5, 6, 7, 8].map((id) => `<img src="/api/files/${id}/view">`).join('')
  );
  expect(
    boardFileUrl(
      { fileId: 10, downloadUrl: 'https://example.invalid/download' },
      'download'
    )
  ).toBe('/api/files/10/download');
  expect(
    boardFileUrl({ viewUrl: 'https://example.invalid/unknown' })
  ).toBeNull();
});
