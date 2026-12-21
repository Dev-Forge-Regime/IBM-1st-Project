import React from 'react';
import { fireEvent, render, screen, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { fetchWithAuthRetry } from '../../../app/http/apiBase';
import { useAuth } from '../../user/hooks/useAuth';
import BoardDetail from './BoardDetail';
import CommunityHome from './CommunityHome';
import MyPosts from './MyPosts';

vi.mock('../../../app/layouts/components/Header', () => ({
  default: () => null,
}));
vi.mock('../../../app/layouts/components/Footer', () => ({
  default: () => null,
}));
vi.mock('../../../app/http/apiBase', () => ({ fetchWithAuthRetry: vi.fn() }));
vi.mock('../../user/hooks/useAuth', () => ({ useAuth: vi.fn() }));
vi.mock('../../review/components/ReviewModal', () => ({ default: () => null }));
vi.mock('../../review/api/reviewApi', () => ({ reviewApi: {} }));
vi.mock('../../user/components/UserStatusModal', () => ({
  default: ({ userId }) => <div role="dialog">{userId}</div>,
}));

const tenant = { userId: 'reader', userRole: 'tenant' };
const admin = { userId: 'moderator', userRole: 'admin' };
const ok = (data) => Response.json({ success: true, data });
const viewer = (user) => useAuth.mockReturnValue({ user, loading: false });
let board, root, child;

beforeEach(() => {
  vi.resetAllMocks();
  localStorage.setItem('access_token', 'test-current');
  viewer(tenant);
  board = {
    boardId: 7,
    boardTitle: '우리 동네',
    userId: '익명(글쓴이)',
    anonymity: 'Y',
    mine: true,
    boardCtnt:
      '<b>게시글</b><img src="https://example.invalid/pixel"><a href="javascript:void(0)">링크</a>',
  };
  root = {
    replyId: 10,
    replyCtnt: '댓글 본문',
    anonymity: 'Y',
    anonymousNumber: 6,
    mine: false,
  };
  child = {
    replyId: 11,
    replyCtnt: '답글 본문',
    anonymity: 'Y',
    anonymousNumber: 3,
    mine: true,
  };
  fetchWithAuthRetry.mockImplementation(async (path, init) => {
    const [url] = path.split('?');
    if (url === '/boards/7') return ok(board);
    if (url === '/boards/me') return ok({ content: [board], totalPages: 1 });
    if (url === '/boards' || url === '/boards/search')
      return ok({ content: [board], totalPages: 1 });
    if (url === '/boards/7/replies') return ok([root]);
    if (url === '/boards/7/replies/10/children') return ok([child]);
    if (url === '/replies/11' && init.method === 'PUT') {
      child = { ...child, replyCtnt: init.body.get('replyCtnt') };
      return ok(null);
    }
    throw new Error('Unexpected request ' + url);
  });
});

afterEach(() => {
  sessionStorage.clear();
  localStorage.removeItem('access_token');
});

function page(to = '/community/7') {
  return (
    <MemoryRouter initialEntries={[to]}>
      <Routes>
        <Route path="/community/:boardId" element={<BoardDetail />} />
        <Route path="/community" element={<CommunityHome />} />
      </Routes>
    </MemoryRouter>
  );
}

test('an owner can edit an anonymous board and child reply with no account identifiers or history scan', async () => {
  render(page());
  await screen.findByText('답글 본문');
  const article = screen.getByRole('article');
  expect(within(article).getByRole('button', { name: '수정' })).toBeVisible();
  expect(screen.getAllByRole('button', { name: '삭제' })).toHaveLength(2);
  expect(screen.getByText('익명(글쓴이)')).toBeVisible();
  expect(screen.getByText('익명6')).toBeVisible();
  expect(screen.getByText('익명3')).toBeVisible();
  expect(article.querySelector('img, a[href]')).toBeNull();
  expect(article.querySelector('b')).toHaveTextContent('게시글');
  const calls = fetchWithAuthRetry.mock.calls;
  expect(calls.map(([path]) => path)).toEqual([
    '/boards/7',
    '/boards/7/replies',
    '/boards/7/replies/10/children',
  ]);
  for (const [, init, options] of calls) {
    expect(options.auth).toBe(true);
    expect(init.headers.Authorization).toBe('Bearer test-current');
  }
  fireEvent.click(screen.getAllByRole('button', { name: '수정' })[1]);
  fireEvent.change(screen.getByDisplayValue('답글 본문'), {
    target: { value: '답글 수정' },
  });
  fireEvent.click(screen.getByRole('button', { name: '저장' }));
  await screen.findByText('답글 수정');
  const [, update] = calls.find(([path]) => path === '/replies/11');
  expect(update.body.get('anonymity')).toBe('Y');
  expect(calls.some(([path]) => path.startsWith('/boards/me'))).toBe(false);
});

test('equal display names or legacy real IDs do not imply ownership', async () => {
  board = {
    ...board,
    mine: false,
    userId: 'reader',
    anonymity: 'N',
    realUserId: 'reader',
  };
  root = { ...root, userId: 'reader', realUserId: 'reader', anonymity: 'N' };
  child = {
    ...child,
    mine: false,
    anonymousNumber: null,
    realUserId: 'reader',
  };
  render(page());
  await screen.findByText('답글 본문');
  expect(screen.getAllByText('reader')).toHaveLength(2);
  expect(screen.queryByRole('button', { name: '수정' })).toBeNull();
  expect(screen.queryByRole('button', { name: '삭제' })).toBeNull();
  expect(screen.queryByTitle('회원 정보/상태 변경')).toBeNull();
});

test('an administrator targets account IDs and a changed role discards the old detail and modal', async () => {
  viewer(admin);
  board = {
    ...board,
    mine: false,
    realUserId: 'writer-id',
    realUserNickname: '작성자 별명',
  };
  root = { ...root, realUserId: 'reply-id' };
  child = { ...child, realUserId: 'child-id', mine: false };
  const view = render(page());
  await screen.findByText('답글 본문');
  fireEvent.click(screen.getByRole('button', { name: '작성자 별명' }));
  expect(screen.getByRole('dialog')).toHaveTextContent('writer-id');
  fireEvent.click(screen.getByRole('button', { name: 'child-id' }));
  expect(screen.getByRole('dialog')).toHaveTextContent('child-id');
  expect(screen.getByRole('button', { name: /관리자 삭제/ })).toBeVisible();

  viewer({ ...admin, userRole: 'tenant' });
  view.rerender(page());
  expect(screen.queryByRole('dialog')).toBeNull();
  await screen.findByText('답글 본문');
  expect(screen.queryByText('작성자 별명')).toBeNull();
  expect(screen.queryByText('child-id')).toBeNull();
  expect(screen.queryByTitle('회원 정보/상태 변경')).toBeNull();
  expect(screen.getByText('익명3')).toBeVisible();
});

test('a guest sees the same anonymous number across levels and does not send stored credentials', async () => {
  viewer(null);
  child.anonymousNumber = root.anonymousNumber;
  render(page());
  await screen.findByText('답글 본문');
  expect(screen.getAllByText('익명6')).toHaveLength(2);
  expect(screen.queryByRole('button', { name: '수정' })).toBeNull();
  for (const [, init, options] of fetchWithAuthRetry.mock.calls) {
    expect(options.auth).toBe(false);
    expect(init.headers.Authorization).toBeUndefined();
  }
});

test.each(['/community', '/community?searchType=title&keyword=test'])(
  'a logged-in list at %s protects author labels when the session changes',
  async (route) => {
    board = {
      ...board,
      realUserId: 'account-private',
      realUserNickname: '작성자 별명',
    };
    viewer(admin);
    const view = render(page(route));
    await screen.findByRole('button', { name: '작성자 별명' });
    expect(fetchWithAuthRetry.mock.calls[0][2].auth).toBe(true);
    if (route.includes('keyword'))
      expect(fetchWithAuthRetry.mock.calls[0][0]).toContain('/boards/search?');
    viewer(null);
    view.rerender(page(route));
    await screen.findByText('익명(글쓴이)');
    expect(screen.queryByText('작성자 별명')).toBeNull();
    expect(fetchWithAuthRetry.mock.calls.at(-1)[2].auth).toBe(false);
  }
);

test('authored posts disappear immediately when the account changes or signs out', async () => {
  const page = () => (
    <MemoryRouter>
      <MyPosts />
    </MemoryRouter>
  );
  const view = render(page());
  await screen.findByText('우리 동네');
  board = { ...board, boardTitle: '다른 글' };
  viewer({ ...tenant, userId: 'second-reader' });
  view.rerender(page());
  expect(screen.queryByText('우리 동네')).toBeNull();
  await screen.findByText('다른 글');
  viewer(null);
  view.rerender(page());
  expect(screen.queryByText('다른 글')).toBeNull();
  expect(fetchWithAuthRetry).toHaveBeenCalledTimes(2);
});
