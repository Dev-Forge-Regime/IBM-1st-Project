import {
  act,
  fireEvent,
  render,
  screen,
  waitFor,
} from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { useAuth } from '../../user/hooks/useAuth';
import QnaDetail from './QnaDetail';
import QnaWrite from './QnaWrite';
import ComplainDetail from './ComplainDetail';
import ComplainWrite from './ComplainWrite';
import ComplainList from './ComplainList';

vi.mock('../../user/hooks/useAuth', () => ({ useAuth: vi.fn() }));

const owner = { userId: 'owner', userRole: 'tenant' };
const moderator = { userId: 'moderator', userRole: 'admin' };
const question = {
  qnaId: 5,
  userId: owner.userId,
  qnaTitle: '조명 수리',
  qnaCtnt: '조명 수리를 요청드립니다.',
  code: 'QNA_FACILITY',
  qnaSt: 'waiting',
};
const complaint = {
  compId: 5,
  userId: owner.userId,
  compTitle: '소음 신고',
  compCtnt: '늦은 밤 소음이 들립니다.',
  code: 'COMP_NOISE',
  compSt: 'received',
  importance: 'high',
  aiReason: '관리자 평가 사유',
};
const attachment = {
  fileId: 27,
  originFilename: 'fixture.png',
  fileParentId: 5,
  viewUrl: 'https://storage.invalid/private.png',
  downloadUrl: '/files/999/download',
};
const json = (data, status = 200, success = status < 400) =>
  new Response(JSON.stringify({ success, data }), {
    status,
    headers: { 'content-type': 'application/json' },
  });
const photo = (type = 'image/png') =>
  new Response('synthetic', { headers: { 'content-type': type } });
const login = (user) => useAuth.mockReturnValue({ user, loading: false });
const button = (name) => screen.getByRole('button', { name });
const list = (type) => '/api/files?fileParentType=' + type + '&fileParentId=5';
const get = (path) =>
  fetch.mock.calls.filter(([url]) => url === path).map(([, init]) => init);
const createObjectURL = vi.fn();
const revokeObjectURL = vi.fn();

function page(path) {
  return (
    <MemoryRouter initialEntries={[path]}>
      <Routes>
        <Route path="/support/qna/:qnaId" element={<QnaDetail />} />
        <Route path="/admin/support/qna/:qnaId" element={<QnaDetail />} />
        <Route path="/support/complain/:id" element={<ComplainDetail />} />
        <Route
          path="/admin/support/complain/:id"
          element={<ComplainDetail />}
        />
        <Route path="/support/qna/write" element={<QnaWrite />} />
        <Route path="/support/qna/:qnaId/edit" element={<QnaWrite />} />
        <Route path="/support/complain/write" element={<ComplainWrite />} />
        <Route path="/support/complain" element={<ComplainList />} />
        <Route path="/support/qna" element={<p>문의 목록</p>} />
        <Route path="/login" element={<p>로그인</p>} />
      </Routes>
    </MemoryRouter>
  );
}

function respond(path) {
  switch (path) {
    case '/api/qna':
    case '/api/qna/5':
      return json(question);
    case '/api/qna/5/replies':
      return json([]);
    case '/api/complains/5':
      return json(complaint);
    case '/api/complains/me':
      return json({ content: [complaint] });
    case list('QNA'):
    case list('COMPLAIN'):
      return json([attachment]);
    case '/api/files/27/view':
    case '/api/files/27/download':
      return photo();
    case '/api/files':
      return json({ files: [attachment] });
    default: {
      const root = path.split('?')[0];
      if (root === '/api/complains')
        return json(path.includes('?') ? { content: [complaint] } : complaint);
      if (root === '/api/complains/me') return json({ content: [complaint] });
      return json(null, 404);
    }
  }
}

function choosePhoto() {
  const file = new File(['synthetic'], 'selected.png', { type: 'image/png' });
  fireEvent.change(screen.getByLabelText('사진 첨부'), {
    target: { files: [file] },
  });
}

function fillForm(complain) {
  fireEvent.change(screen.getByRole('combobox'), {
    target: { value: complain ? complaint.code : question.code },
  });
  const [title, content] = screen.getAllByRole('textbox');
  fireEvent.change(title, { target: { value: '수리 요청' } });
  fireEvent.change(content, { target: { value: '불편 사항을 접수합니다.' } });
  choosePhoto();
}

beforeEach(() => {
  vi.resetAllMocks();
  login(owner);
  localStorage.setItem('access_token', 'session-token');
  vi.stubGlobal('alert', vi.fn());
  vi.stubGlobal(
    'fetch',
    vi.fn(async (path) => respond(path))
  );
  let count = 0;
  createObjectURL.mockImplementation(() => 'blob:fixture-' + ++count);
  vi.stubGlobal(
    'URL',
    Object.assign(class extends URL {}, { createObjectURL, revokeObjectURL })
  );
  vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {});
});

afterEach(() => {
  vi.useRealTimers();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
  localStorage.clear();
});

test.each([
  [owner, '/support/qna/5', 'QNA'],
  [moderator, '/admin/support/qna/5', 'QNA'],
  [owner, '/support/complain/5', 'COMPLAIN'],
  [moderator, '/admin/support/complain/5', 'COMPLAIN'],
])(
  'loads, expands and downloads only the authorized local attachment as %o at %s',
  async (user, path, type) => {
    login(user);
    const view = render(page(path));
    const image = await screen.findByAltText('fixture.png');
    expect(image).toHaveAttribute('src', 'blob:fixture-1');
    fireEvent.click(button('fixture.png 확대'));
    expect(button('fixture.png 축소')).toHaveAttribute('aria-expanded', 'true');
    expect(get('/api/files/27/view')).toHaveLength(1);
    expect(get(list(type))).toHaveLength(1);
    if (type === 'COMPLAIN') {
      expect(Boolean(screen.queryByText(/관리자 평가 사유/))).toBe(
        user === moderator
      );
      expect(Boolean(screen.queryByText(/AI 중요도/))).toBe(user === moderator);
    }
    vi.useFakeTimers();
    await act(async () => fireEvent.click(button('다운로드')));
    expect(get('/api/files/27/download')).toHaveLength(1);
    const saved = HTMLAnchorElement.prototype.click.mock.instances[0];
    expect(saved).toHaveAttribute('href', 'blob:fixture-2');
    expect(saved).toHaveAttribute('download', 'fixture.png');
    for (const [url, init] of fetch.mock.calls) {
      expect(url).toMatch(/^\/api\//);
      expect(init.headers.get('authorization')).toBe('Bearer session-token');
      expect(init.cache).toBe('no-store');
    }
    view.unmount();
    vi.runAllTimers();
    expect(revokeObjectURL.mock.calls).toEqual(
      expect.arrayContaining([['blob:fixture-1'], ['blob:fixture-2']])
    );
  }
);

test.each([
  ['/support/complain/5', null],
  ['/support/qna/5', null],
  ['/support/complain/5', { userId: 'visitor', userRole: 'guest' }],
  ['/support/qna/5', { userId: 'visitor', userRole: 'ROLE_GUEST' }],
  ['/admin/support/complain/5', owner],
  ['/admin/support/qna/5', owner],
])(
  'unauthorized access to %s by %o never requests private data',
  (path, user) => {
    login(user);
    render(page(path));
    expect(fetch).not.toHaveBeenCalled();
    expect(screen.queryByLabelText('사진 첨부')).toBeNull();
  }
);

test('a foreign parent or a denied file list never falls back to raw URLs', async () => {
  login({ ...owner, userId: 'other' });
  const view = render(page('/support/complain/5'));
  expect(await screen.findByRole('alert')).toHaveTextContent('본인의 민원');
  expect(get(list('COMPLAIN'))).toHaveLength(0);
  login(owner);
  fetch.mockImplementation(async (path) =>
    path === list('COMPLAIN') ? json(null, 403) : respond(path)
  );
  view.rerender(page('/support/complain/5'));
  expect(await screen.findByRole('alert')).toHaveTextContent('접근할 권한');
  expect(createObjectURL).not.toHaveBeenCalled();
  fetch.mockImplementation(async (path) => respond(path));
  fireEvent.click(button('다시 시도'));
  await screen.findByAltText('fixture.png');
});

test('an invalid attachment, mismatched parent, active content or denied download cannot become a blob URL', async () => {
  fetch.mockImplementation(async (path) => {
    if (path === list('QNA'))
      return json([
        { ...attachment, fileId: '../files/12' },
        { ...attachment, fileParentId: 6, fileId: 17 },
        { ...attachment, fileParentType: 'COMPLAIN', fileId: 18 },
        attachment,
      ]);
    if (path.endsWith('/view')) return photo('image/svg+xml');
    if (path.endsWith('/download')) return json(null, 403);
    return respond(path);
  });
  render(page('/support/qna/5'));
  await screen.findByText(/미리보기를 표시/);
  fireEvent.click(button('다운로드'));
  expect(await screen.findByRole('alert')).toHaveTextContent('접근할 권한');
  expect(createObjectURL).not.toHaveBeenCalled();
  expect(HTMLAnchorElement.prototype.click).not.toHaveBeenCalled();
  expect(fetch.mock.calls.map(([url]) => url)).toEqual([
    '/api/qna/5',
    '/api/qna/5/replies',
    list('QNA'),
    '/api/files/27/view',
    '/api/files/27/download',
  ]);
});

test('role change cancels a download and revokes both selected and private image URLs', async () => {
  login(moderator);
  let finish;
  fetch.mockImplementation(async (path) =>
    path.endsWith('/download')
      ? new Promise((resolve) => {
          finish = resolve;
        })
      : respond(path)
  );
  const view = render(page('/admin/support/complain/5'));
  await screen.findByAltText('fixture.png');
  choosePhoto();
  fireEvent.click(button('다운로드'));
  login({ ...moderator, userRole: 'user' });
  view.rerender(page('/admin/support/complain/5'));
  expect(screen.queryByText(/관리자 평가 사유/)).toBeNull();
  expect(screen.queryByRole('img')).toBeNull();
  expect(get('/api/files/27/download')[0].signal.aborted).toBe(true);
  expect(revokeObjectURL).toHaveBeenCalledTimes(2);
  await act(async () => finish(photo()));
  expect(HTMLAnchorElement.prototype.click).not.toHaveBeenCalled();
});

test('a late preview cannot appear for the next account', async () => {
  let finish;
  fetch.mockImplementation(async (path) =>
    path.endsWith('/view')
      ? new Promise((resolve) => {
          finish = resolve;
        })
      : respond(path)
  );
  const view = render(page('/support/qna/5'));
  await waitFor(() => expect(get('/api/files/27/view')).toHaveLength(1));
  login({ ...owner, userId: 'next' });
  view.rerender(page('/support/qna/5'));
  expect(get('/api/files/27/view')[0].signal.aborted).toBe(true);
  await act(async () => finish(photo()));
  expect(createObjectURL).not.toHaveBeenCalled();
  expect(screen.queryByText(question.qnaTitle)).toBeNull();
});

test.each([
  ['QNA', '/support/qna/write', '/api/qna'],
  ['COMPLAIN', '/support/complain/write', '/api/complains'],
  ['QNA', '/support/qna/5/edit', '/api/qna/5'],
])(
  'a saved %s post at %s retries only the photo after an upload error',
  async (type, path, endpoint) => {
    let uploads = 0;
    fetch.mockImplementation(async (url) => {
      if (url === '/api/files' && ++uploads === 1)
        return json(null, type === 'QNA' ? 403 : 200, false);
      return respond(url);
    });
    render(page(path));
    const edit = path.endsWith('edit');
    if (edit) {
      await screen.findByDisplayValue(question.qnaTitle);
      choosePhoto();
    } else fillForm(type === 'COMPLAIN');
    fireEvent.click(button(edit ? '수정' : '등록'));
    expect(await screen.findByRole('alert')).toHaveTextContent('글은 저장');
    expect(alert).not.toHaveBeenCalled();
    expect(screen.getAllByRole('textbox')[0]).toBeDisabled();
    fireEvent.click(button('사진 다시 업로드'));
    await waitFor(() => expect(alert).toHaveBeenCalledOnce());
    expect(
      get(endpoint).filter((req) => req.method === (edit ? 'PUT' : 'POST'))
    ).toHaveLength(1);
    expect(get('/api/files')).toHaveLength(2);
    for (const req of get('/api/files')) {
      expect(req.headers.get('authorization')).toBe('Bearer session-token');
      expect(req.headers.has('content-type')).toBe(false);
      expect(req.body.get('fileParentType')).toBe(type);
      expect(req.body.get('fileParentId')).toBe('5');
      expect(req.body.get('files').name).toBe('selected.png');
    }
    // Navigation and preview cleanup can finish after the success message.
    await waitFor(() =>
      expect(revokeObjectURL).toHaveBeenCalledWith('blob:fixture-1')
    );
  }
);

test('uploading from a detail page refreshes the list and releases local previews', async () => {
  let uploaded = false;
  fetch.mockImplementation(async (path) => {
    if (path === list('QNA') && !uploaded) return json([]);
    if (path === '/api/files') uploaded = true;
    return respond(path);
  });
  render(page('/support/qna/5'));
  await screen.findByText(question.qnaTitle);
  choosePhoto();
  fireEvent.click(button('사진 1장 업로드'));
  await screen.findByAltText('fixture.png');
  expect(get(list('QNA'))).toHaveLength(2);
  expect(revokeObjectURL).toHaveBeenCalledWith('blob:fixture-1');
});

test('an account switch during creation cannot send a private photo under the next session', async () => {
  let finish;
  fetch.mockImplementationOnce(
    async () =>
      new Promise((resolve) => {
        finish = resolve;
      })
  );
  const view = render(page('/support/qna/write'));
  fillForm(false);
  fireEvent.click(button('등록'));
  expect(button('등록 중...')).toBeDisabled();
  login({ ...owner, userId: 'next' });
  view.rerender(page('/support/qna/write'));
  expect(get('/api/qna')[0].signal.aborted).toBe(true);
  await act(async () => finish(json(question)));
  expect(get('/api/files')).toHaveLength(0);
  expect(screen.queryByRole('img')).toBeNull();
  expect(screen.getByPlaceholderText('제목을 입력하세요.')).toHaveValue('');
  expect(alert).not.toHaveBeenCalled();
});

test('complaint list priority is only shown to administrators', async () => {
  login(moderator);
  const view = render(page('/support/complain'));
  await screen.findByText('긴급');
  login(owner);
  view.rerender(page('/support/complain'));
  expect(screen.queryByText('긴급')).toBeNull();
  await screen.findByText('소음 신고');
  expect(screen.queryByText('중요도')).toBeNull();
  expect(screen.queryByText(/🚨/)).toBeNull();
});

test('a previous complaint lookup cannot redirect the next account when it finishes late', async () => {
  let finish;
  fetch.mockImplementationOnce(
    async () =>
      new Promise((resolve) => {
        finish = resolve;
      })
  );
  login(moderator);
  const view = render(page('/support/complain/5'));
  login(owner);
  view.rerender(page('/support/complain/5'));
  await screen.findByAltText('fixture.png');
  expect(get('/api/complains/5')[0].signal.aborted).toBe(true);
  await act(async () => finish(json(null, 404)));
  expect(screen.getByAltText('fixture.png')).toBeVisible();
  expect(screen.queryByText(/관리자 평가 사유/)).toBeNull();
});

test('a saved post without an ID directs the owner to their list without enabling another creation', async () => {
  fetch.mockResolvedValueOnce(json({}));
  render(page('/support/qna/write'));
  fillForm(false);
  fireEvent.click(button('등록'));
  expect(await screen.findByRole('alert')).toHaveTextContent(
    '목록에서 저장한 글'
  );
  expect(button('사진 다시 업로드')).toBeDisabled();
  expect(get('/api/qna')).toHaveLength(1);
  expect(get('/api/files')).toHaveLength(0);
});
