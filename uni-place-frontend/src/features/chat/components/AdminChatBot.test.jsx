import React from 'react';
import { act, fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { api } from '../../../app/http/axiosInstance';
import AdminChatBot from './AdminChatBot';

vi.mock('../../../app/http/axiosInstance', () => ({ api: { get: vi.fn(), post: vi.fn() } }));

beforeEach(() => {
  Element.prototype.scrollIntoView = vi.fn();
  vi.resetAllMocks();
});

afterEach(() => {
  vi.useRealTimers();
  localStorage.clear();
});

it('displays the Spring alert once per Seoul date', async () => {
  vi.useFakeTimers({ toFake: ['Date'] });
  vi.setSystemTime(new Date('2026-12-02T15:30:00Z'));
  const key = 'uniplace_stock_alert_seen_fixture-admin';
  const message = '테스트 상품 재고 부족';
  localStorage.setItem(key, '2026-12-02');
  api.get.mockResolvedValue({ data: { success: true, data: { alert: message } } });
  render(<MemoryRouter><AdminChatBot user={{ userId: 'fixture-admin' }} /></MemoryRouter>);

  fireEvent.click(screen.getByRole('button', { name: '관리자 AI 챗봇' }));
  expect(await screen.findByText(message)).toBeInTheDocument();
  expect(localStorage.getItem(key)).toBe('2026-12-03');
  expect(api.get).toHaveBeenCalledWith('/ai/admin/stock-alerts');

  fireEvent.click(screen.getByRole('button', { name: '챗봇 닫기' }));
  await act(async () => fireEvent.click(screen.getByRole('button', { name: '관리자 AI 챗봇' })));
  expect(api.get).toHaveBeenCalledTimes(2);
  expect(screen.getAllByText(message)).toHaveLength(1);
});

function chat(userId = 'fixture-admin') {
  return <MemoryRouter><AdminChatBot user={{ userId }} /></MemoryRouter>;
}

function openChat() {
  fireEvent.click(screen.getByRole('button', { name: '관리자 AI 챗봇' }));
}

const alertResponse = (alert) => ({ data: { data: { alert } } });

it('removes legacy alerts while preserving chat messages and sends only the conversation', async () => {
  const key = 'uniplace_admin_chat_history';
  const message = { role: 'user', content: '이전 질문', ts: Date.now() };
  localStorage.setItem(key, JSON.stringify({
    'fixture-admin': [message, { role: 'assistant', content: '이전 알림', ts: Date.now(), isAlert: true }],
    'other': [message],
  }));
  api.get.mockResolvedValue(alertResponse('새 재고 알림'));
  api.post.mockResolvedValue({ data: { data: { answer: '조회 완료' } } });
  render(chat());
  openChat();
  expect(await screen.findByText('새 재고 알림')).toBeInTheDocument();
  expect(screen.queryByText('이전 알림')).not.toBeInTheDocument();
  expect(JSON.parse(localStorage.getItem(key))).toEqual({ 'fixture-admin': [message], other: [message] });
  fireEvent.change(screen.getByRole('textbox'), { target: { value: '새 질문' } });
  fireEvent.click(screen.getByRole('button', { name: '전송' }));
  expect(await screen.findByText('조회 완료')).toBeInTheDocument();
  expect(api.post.mock.calls[0][1].slots.history).toEqual([{ role: 'user', content: '이전 질문' }]);
  expect(localStorage.getItem(key)).not.toContain('알림');
});

it('discards an old alert before reopening and does not restore it on access denial', async () => {
  api.get.mockResolvedValueOnce(alertResponse('비공개 재고')).mockRejectedValueOnce({ response: { status: 403 } });
  render(chat());
  openChat();
  expect(await screen.findByText('비공개 재고')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: '챗봇 닫기' }));
  await act(async () => openChat());
  expect(screen.queryByText('비공개 재고')).not.toBeInTheDocument();
});

it('hides an alert immediately when a chat request loses administrator access', async () => {
  api.get.mockResolvedValue(alertResponse('관리자 재고'));
  api.post.mockRejectedValue({ response: { status: 403 } });
  render(chat());
  openChat();
  expect(await screen.findByText('관리자 재고')).toBeInTheDocument();
  fireEvent.change(screen.getByRole('textbox'), { target: { value: '문의' } });
  await act(async () => fireEvent.click(screen.getByRole('button', { name: '전송' })));
  expect(screen.queryByText('관리자 재고')).not.toBeInTheDocument();
});

it('ignores a delayed response after switching accounts and never shares an anonymous history', async () => {
  const pending = Promise.withResolvers();
  api.get.mockReturnValueOnce(pending.promise).mockResolvedValueOnce(alertResponse('두 번째 계정'));
  const view = render(chat('first'));
  openChat();
  view.rerender(chat('second'));
  openChat();
  expect(await screen.findByText('두 번째 계정')).toBeInTheDocument();
  await act(async () => pending.resolve(alertResponse('첫 번째 계정')));
  expect(screen.queryByText('첫 번째 계정')).not.toBeInTheDocument();
  expect(localStorage.getItem('uniplace_stock_alert_seen_first')).toBeNull();
  view.rerender(chat(null));
  expect(screen.queryByRole('button', { name: '관리자 AI 챗봇' })).not.toBeInTheDocument();
});

it('discards responses crossing Seoul midnight and expires a displayed alert at midnight', async () => {
  vi.useFakeTimers({ toFake: ['Date', 'setTimeout', 'clearTimeout'] });
  vi.setSystemTime(new Date('2026-12-02T14:59:59Z'));
  const pending = Promise.withResolvers();
  api.get.mockReturnValueOnce(pending.promise).mockResolvedValueOnce(alertResponse('오늘의 재고'));
  render(chat());
  openChat();
  await act(async () => {
    vi.advanceTimersByTime(1000);
    pending.resolve(alertResponse('어제의 재고'));
  });
  expect(screen.queryByText('어제의 재고')).not.toBeInTheDocument();
  expect(localStorage.getItem('uniplace_stock_alert_seen_fixture-admin')).toBeNull();
  fireEvent.click(screen.getByRole('button', { name: '챗봇 닫기' }));
  await act(async () => openChat());
  expect(screen.getByText('오늘의 재고')).toBeInTheDocument();
  act(() => vi.advanceTimersByTime(86400000));
  expect(screen.queryByText('오늘의 재고')).not.toBeInTheDocument();
});
