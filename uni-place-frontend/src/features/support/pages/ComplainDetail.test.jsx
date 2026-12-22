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
import ComplainDetail from './ComplainDetail';

vi.mock('../../user/hooks/useAuth', () => ({ useAuth: vi.fn() }));

const admin = { userId: 'moderator', userRole: 'admin' };
const tenant = { userId: 'owner', userRole: 'tenant' };
const original = {
  compId: 17,
  userId: tenant.userId,
  compTitle: '조명 수리',
  compCtnt: '조명이 고장 났어요.',
  compSt: 'received',
  replyCk: 'N',
  replyCtnt: null,
};
const answered = {
  ...original,
  replyCk: 'Y',
  replyCtnt: '수리했습니다.',
  compSt: 'resolved',
};
const path = '/api/complains/17';
const login = (user) => useAuth.mockReturnValue({ user, loading: false });
const button = (name) => screen.getByRole('button', { name });
const change = (element, value) =>
  fireEvent.change(element, { target: { value } });
const writes = () =>
  fetch.mock.calls.filter(([, init]) => init.method !== 'GET');
const json = (data, status = 200) =>
  Response.json({ success: status < 400, data }, { status });

function page() {
  return (
    <MemoryRouter initialEntries={['/support/complain/17']}>
      <Routes>
        <Route path="/support/complain/:id" element={<ComplainDetail />} />
      </Routes>
    </MemoryRouter>
  );
}

async function open(detail = original, user = admin) {
  login(user);
  fetch.mockImplementation(async (url) => {
    if (url.startsWith('/api/files?')) return json([]);
    if (url === path) return json(detail);
    throw new Error('Unexpected request');
  });
  const view = render(page());
  await screen.findByText(detail.compTitle);
  return view;
}

beforeEach(() => {
  vi.stubGlobal('alert', vi.fn());
  vi.stubGlobal('fetch', vi.fn());
});

afterEach(() => {
  vi.unstubAllGlobals();
  vi.resetAllMocks();
});

test('only a nonblank, changed answer within the storage limit can be submitted', async () => {
  await open({ ...original, replyCk: 'Y', replyCtnt: '   ' });
  const text = screen.getByRole('textbox', { name: '답변 내용' });
  expect(screen.queryByText('관리자 답변')).toBeNull();
  change(text, '  \n ');
  expect(button('답변 등록')).toBeDisabled();
  change(text, '가'.repeat(2001));
  expect(button('답변 등록')).toBeDisabled();
  expect(screen.getByRole('alert')).toHaveTextContent('2,000자');
  change(text, '가'.repeat(2000));
  expect(button('답변 등록')).toBeEnabled();
  expect(writes()).toHaveLength(0);
});

test('the reply uses the selected status, locks both writes and renders the saved response', async () => {
  await open();
  const text = screen.getByRole('textbox');
  const select = screen.getByRole('combobox', { name: '처리상태' });
  change(text, '  수리했습니다.  ');
  change(select, 'resolved');
  const pending = Promise.withResolvers();
  fetch.mockReturnValueOnce(pending.promise);
  const send = button('답변 등록');
  fireEvent.click(send);
  fireEvent.click(send);
  expect(select).toBeDisabled();
  expect(button('처리상태 변경')).toBeDisabled();
  expect(writes()).toHaveLength(1);
  const [[url, init]] = writes();
  expect(url).toBe(path + '/reply');
  expect(init.method).toBe('POST');
  expect(JSON.parse(init.body)).toEqual({
    compSt: 'resolved',
    replyCtnt: answered.replyCtnt,
    expectedCompSt: 'received',
    expectedReplyCtnt: '',
  });
  await act(async () => pending.resolve(json(answered)));
  expect(await screen.findByRole('status')).toHaveTextContent(
    '답변이 등록되었습니다.'
  );
  expect(screen.getByText(answered.replyCtnt, { selector: 'p' })).toBeVisible();
  expect(screen.getByText('처리완료', { selector: 'span' })).toBeVisible();
  expect(button('답변 수정')).toBeDisabled();
  expect(button('처리상태 변경')).toBeDisabled();
});

test('a status-only update does not repost the answer or discard an unsaved draft', async () => {
  await open(answered);
  expect(button('답변 수정')).toBeDisabled();
  const text = screen.getByRole('textbox');
  change(text, '추가 설명');
  change(screen.getByRole('combobox'), 'in_progress');
  fetch.mockResolvedValueOnce(json({ ...answered, compSt: 'in_progress' }));
  fireEvent.click(button('처리상태 변경'));
  await screen.findByText('처리중', { selector: 'span' });
  expect(text).toHaveValue('추가 설명');
  expect(writes()).toHaveLength(1);
  const [[url, init]] = writes();
  expect(url).toBe(path + '/status');
  expect(init.method).toBe('PATCH');
  expect(JSON.parse(init.body)).toEqual({
    compSt: 'in_progress',
    expectedCompSt: 'resolved',
  });
});

test('a conflict requires a fresh review while keeping the draft for an explicit retry', async () => {
  await open(answered);
  const text = screen.getByRole('textbox');
  change(text, '추가 점검 예정');
  fetch.mockResolvedValueOnce(json(null, 409));
  fireEvent.click(button('답변 수정'));
  expect(await screen.findByRole('alert')).toHaveTextContent('최신');
  expect(button('답변 수정')).toBeDisabled();
  const latest = {
    ...answered,
    compSt: 'in_progress',
    replyCtnt: ' 다른 담당자의 답변 ',
  };
  fetch.mockResolvedValueOnce(json(latest));
  fireEvent.click(button('최신 내용 확인'));
  await screen.findByText('다른 담당자의 답변', { selector: 'p' });
  expect(text).toHaveValue('추가 점검 예정');
  expect(screen.getByRole('combobox')).toHaveValue(latest.compSt);
  expect(writes()).toHaveLength(1);
  fetch.mockResolvedValueOnce(json({ ...latest, replyCtnt: '추가 점검 예정' }));
  fireEvent.click(button('답변 수정'));
  expect(await screen.findByText('답변이 수정되었습니다.')).toBeVisible();
  expect(JSON.parse(writes()[1][1].body)).toEqual({
    compSt: latest.compSt,
    expectedCompSt: latest.compSt,
    replyCtnt: '추가 점검 예정',
    expectedReplyCtnt: latest.replyCtnt,
  });
});

test('a lost response keeps the draft and retries the same request', async () => {
  await open();
  change(screen.getByRole('textbox'), answered.replyCtnt);
  fetch.mockRejectedValueOnce(new Error('연결 끊김'));
  fireEvent.click(button('답변 등록'));
  await screen.findByRole('alert');
  expect(screen.getByRole('textbox')).toHaveValue(answered.replyCtnt);
  fetch.mockResolvedValueOnce(json(answered));
  fireEvent.click(button('답변 등록'));
  await screen.findByText('관리자 답변');
  expect(writes()).toHaveLength(2);
  expect(writes()[0][1].body).toBe(writes()[1][1].body);
  expect(screen.getByRole('combobox')).toHaveValue(answered.compSt);
});

test('changing accounts aborts the old request and a tenant sees only their saved answer', async () => {
  const view = await open(answered);
  change(screen.getByRole('textbox'), '전송 중인 수정본');
  const pending = Promise.withResolvers();
  fetch.mockReturnValueOnce(pending.promise);
  fireEvent.click(button('답변 수정'));
  login(tenant);
  view.rerender(page());
  await waitFor(() => expect(writes()[0][1].signal.aborted).toBe(true));
  await act(async () =>
    pending.resolve(json({ ...answered, replyCtnt: '전송 중인 수정본' }))
  );
  expect(await screen.findByText(answered.replyCtnt)).toBeVisible();
  expect(screen.getByText('처리완료')).toBeVisible();
  expect(screen.queryByText('전송 중인 수정본')).toBeNull();
  expect(screen.queryByRole('textbox')).toBeNull();
  expect(screen.queryByRole('combobox')).toBeNull();
  expect(alert).not.toHaveBeenCalled();
});

test('a status update that discovers another answer requires review before retrying a draft', async () => {
  await open(answered);
  const text = screen.getByRole('textbox');
  change(text, '추가 점검 예정');
  change(screen.getByRole('combobox'), 'in_progress');
  const latest = {
    ...answered,
    compSt: 'in_progress',
    replyCtnt: '담당자의 새 답변',
  };
  fetch.mockResolvedValueOnce(json(latest));
  fireEvent.click(button('처리상태 변경'));
  expect(await screen.findByRole('alert')).toHaveTextContent('최신');
  expect(button('답변 수정')).toBeDisabled();
  fetch.mockResolvedValueOnce(json(null, 503));
  fireEvent.click(button('최신 내용 확인'));
  await screen.findByText(/최신 내용을 불러오지 못했습니다/);
  expect(button('답변 수정')).toBeDisabled();
  fetch.mockResolvedValueOnce(json(latest));
  fireEvent.click(button('최신 내용 확인'));
  await screen.findByRole('status');
  expect(text).toHaveValue('추가 점검 예정');
  expect(button('답변 수정')).toBeEnabled();
  expect(writes()).toHaveLength(1);
});

test('revoked access during a status change clears the private complaint and edit controls', async () => {
  await open(answered);
  change(screen.getByRole('combobox'), 'in_progress');
  fetch.mockResolvedValueOnce(json(null, 403));
  fireEvent.click(button('처리상태 변경'));
  expect(await screen.findByRole('alert')).toHaveTextContent('권한');
  expect(screen.queryByRole('textbox')).toBeNull();
  expect(screen.queryByText(answered.compCtnt)).toBeNull();
  expect(screen.queryByText(answered.replyCtnt)).toBeNull();
});
