import React from 'react';
import { act, fireEvent, render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, expect, it, vi } from 'vitest';
import ChatBot from './ChatBot';
import { reservationApi } from '../../reservation/api/reservationApi';
import { contractApi } from '../../contract/api/contractApi';

const chat = vi.hoisted(() => ({
  messages: [],
  input: '',
  userRole: 'tenant',
  setInput: vi.fn(),
  sendMessage: vi.fn(),
  bottomRef: { current: null },
}));
vi.mock('../hooks/useChat', () => ({ useChat: () => chat }));

vi.mock('../../user/hooks/useAuth', () => ({ useAuth: () => ({ user: { userId: 'resident' }, loading: false }) }));
vi.mock('../../contract/api/contractApi', () => ({ contractApi: { myContracts: vi.fn() } }));
vi.mock('../../reservation/api/reservationApi', () => ({
  reservationApi: { mySpaceReservations: vi.fn(), reservableSpaces: vi.fn(), createSpaceReservation: vi.fn() },
}));

afterEach(() => {
  chat.messages = [];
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

it('opens a fresh booking from chat history without copying the previous time or unrelated URL', async () => {
  chat.messages = [{
    role: 'assistant', ts: 1, content: '예약 내역',
    actions: [{ type: 'space_list', label: '예약 목록 열기' }],
  }];
  reservationApi.mySpaceReservations.mockResolvedValue({ content: [{
    reservationId: 20, buildingId: 2, spaceId: 4, spaceNm: '연습실', srNoPeople: 3, srSt: 'ended',
    srStartAt: '2022-01-02T12:00', srEndAt: '2022-01-02T14:00',
  }], totalPages: 1 });
  contractApi.myContracts.mockResolvedValue([{ contractStatus: 'active', buildingId: 2, buildingNm: '한빛관' }]);
  reservationApi.reservableSpaces.mockResolvedValue({ content: [{
    buildingId: 2, spaceId: 4, spaceNm: '연습실', spaceCapacity: 6, availableSlots: [],
  }] });
  render(<MemoryRouter initialEntries={['/?buildingId=1&spaceId=9&startAt=2022-01-02T12:00']}>
    <ChatBot user={{ userId: 'resident' }} />
  </MemoryRouter>);
  fireEvent.click(screen.getByRole('button', { name: 'AI 챗봇 열기' }));
  fireEvent.click(screen.getByRole('button', { name: '예약 목록 열기' }));
  fireEvent.click(await screen.findByRole('button', { name: '다시 예약' }));
  const dialog = within(screen.getByRole('heading', { name: /공용시설 예약/ }).closest('[role=dialog]'));
  await dialog.findByText(/자동 선택: 연습실/);
  expect(dialog.getByLabelText('공용공간 선택')).toHaveValue('4');
  expect(dialog.getByLabelText(/이용 인원/)).toHaveValue(3);
  expect(dialog.getByLabelText('날짜')).not.toHaveValue('2022-01-02');
  expect(dialog.getByRole('button', { name: /예약 확정/ })).toBeDisabled();
  expect(reservationApi.createSpaceReservation).not.toHaveBeenCalled();
});
