import React from 'react';
import { act, fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, expect, it, vi } from 'vitest';
import ChatBot from './ChatBot';

const chat = vi.hoisted(() => ({
  messages: [],
  input: '',
  userRole: 'tenant',
  setInput: vi.fn(),
  sendMessage: vi.fn(),
  bottomRef: { current: null },
}));
vi.mock('../hooks/useChat', () => ({ useChat: () => chat }));

afterEach(() => {
  vi.useRealTimers();
  vi.clearAllMocks();
});

it.each(['button', 'building'])('preserves the booking field focus after opening from %s', source => {
  vi.useFakeTimers();
  render(<MemoryRouter><ChatBot user={{ userId: 'resident' }} /></MemoryRouter>);
  if (source === 'button') {
    fireEvent.click(screen.getByRole('button', { name: 'AI 챗봇 열기' }));
  } else {
    act(() => window.dispatchEvent(new CustomEvent('open-chatbot', { detail: { buildingNm: '한빛관' } })));
  }
  expect(screen.getByRole('textbox', { name: '메시지 입력' })).toHaveFocus();
  const people = screen.getByRole('spinbutton', { name: '이용 인원' });
  people.focus();
  act(() => vi.advanceTimersByTime(150));
  expect(people).toHaveFocus();
  if (source === 'building') expect(chat.setInput).toHaveBeenCalledWith('한빛관 건물에 대해 알려줘');
  fireEvent.change(people, { target: { value: '40' } });
  fireEvent.submit(screen.getByRole('form', { name: '공용공간 추천 조건' }));
  expect(chat.sendMessage).toHaveBeenCalledWith(expect.any(String), expect.objectContaining({ srNoPeople: 40 }));
});
