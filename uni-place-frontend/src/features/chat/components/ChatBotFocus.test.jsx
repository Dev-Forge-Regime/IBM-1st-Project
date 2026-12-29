import React from 'react';
import { act, fireEvent, render, screen, within } from '@testing-library/react';
import { MemoryRouter, useLocation } from 'react-router-dom';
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

async function openSpaceButton(url, metadata) {
  vi.useFakeTimers({ toFake: ['Date'] });
  vi.setSystemTime(new Date('2027-01-04T07:00:00+09:00'));
  chat.messages = [
    { role: 'assistant', ts: 1, content: '공용공간 안내', metadata, buttons: [{ label: '시간표 열기', url }] },
    { role: 'assistant', ts: 2, content: '다른 추천 building_id: 1 space_id: 9' },
  ];
  contractApi.myContracts.mockResolvedValue([
    { contractStatus: 'active', buildingId: 1, buildingNm: '가온관' },
    { contractStatus: 'active', buildingId: 2, buildingNm: '한빛관' },
  ]);
  reservationApi.reservableSpaces.mockImplementation(async ({ buildingId, date }) => ({
    content: (buildingId === 2 ? [5, 4] : [9]).map(spaceId => ({
      buildingId, spaceId, spaceNm: '공간 ' + spaceId, spaceCapacity: 6,
      availableSlots: [{ label: '08:00~10:00', startAt: date + 'T08:00', endAt: date + 'T10:00' }],
    })),
  }));
  render(<MemoryRouter><ChatBot user={{ userId: 'resident' }} /></MemoryRouter>);
  fireEvent.click(screen.getByRole('button', { name: 'AI 챗봇 열기' }));
  fireEvent.click(screen.getByRole('button', { name: '시간표 열기' }));
  const dialog = within(screen.getByRole('heading', { name: /공용시설 예약/ }).closest('[role=dialog]'));
  await dialog.findByRole('button', { name: '한빛관' });
  return dialog;
}

it('does not borrow a building or space from another reply for a generic booking button', async () => {
  const dialog = await openSpaceButton('/reservations/space/create');
  expect(dialog.getByRole('button', { name: '가온관' })).toHaveAttribute('aria-pressed', 'false');
  expect(dialog.getByLabelText('공용공간 선택')).toHaveValue('');
  expect(reservationApi.reservableSpaces).not.toHaveBeenCalled();
});

it('opens the clicked link with its own space, Seoul time and party size despite a newer reply', async () => {
  const dialog = await openSpaceButton('/reservations/space/create?buildingId=2&spaceId=4&date=2027-01-05' +
    '&srNoPeople=3&startAt=2027-01-04T23:00Z&endAt=2027-01-05T01:00Z');
  const time = await dialog.findByRole('button', { name: '08:00~10:00' });
  expect(dialog.getByLabelText('공용공간 선택')).toHaveValue('4');
  expect(dialog.getByLabelText('날짜')).toHaveValue('2027-01-05');
  expect(dialog.getByLabelText(/이용 인원/)).toHaveValue(3);
  await dialog.findByText(/AI 추천 시간 자동 선택/);
  expect(time).toHaveAttribute('aria-pressed', 'true');
  expect(reservationApi.createSpaceReservation).not.toHaveBeenCalled();
});

it('preserves the date of a My Page booking link without selecting a time', async () => {
  const dialog = await openSpaceButton('/me?tab=space&sub=create&buildingId=2&spaceId=4&date=2027-01-06');
  const time = await dialog.findByRole('button', { name: '08:00~10:00' });
  expect(dialog.getByLabelText('날짜')).toHaveValue('2027-01-06');
  expect(dialog.getByLabelText('공용공간 선택')).toHaveValue('4');
  expect(time).toHaveAttribute('aria-pressed', 'false');
  expect(dialog.getByRole('button', { name: /예약 확정/ })).toBeDisabled();
});

it('uses the recommendation attached to the clicked reply when its button has no IDs', async () => {
  const dialog = await openSpaceButton('/reservations/space/create', {
    recommend_type: 'space_reserve', building_id: 2, space_id: 4,
  });
  await dialog.findByRole('button', { name: '08:00~10:00' });
  expect(dialog.getByRole('button', { name: '한빛관' })).toHaveAttribute('aria-pressed', 'true');
  expect(dialog.getByLabelText('공용공간 선택')).toHaveValue('4');
});

function CurrentLink() {
  const { pathname, search } = useLocation();
  return <output data-testid="location">{pathname + search}</output>;
}

const tour = {
  recommend_type: 'tour_reserve', building_id: 1, room_id: 22, date: '2027-01-05',
  start_at: '2027-01-05T09:00', end_at: '2027-01-05T10:00',
};

function followTourButton(query, metadata, content = '방문 예약 안내') {
  const path = '/reservations/tour/create';
  chat.messages = [
    { role: 'assistant', ts: 1, content: '이전 추천', metadata: tour },
    { role: 'assistant', ts: 2, content, metadata, buttons: [{ label: '방문 예약 열기', url: path + query }] },
  ];
  render(<MemoryRouter><ChatBot /><CurrentLink /></MemoryRouter>);
  fireEvent.click(screen.getByRole('button', { name: 'AI 챗봇 열기' }));
  fireEvent.click(screen.getByRole('button', { name: '방문 예약 열기' }));
  const link = new URL(screen.getByTestId('location').textContent, 'https://example.invalid');
  expect(link.pathname).toBe(path);
  return Object.fromEntries(link.searchParams);
}

it('opens a generic visit button without borrowing an earlier recommendation', () => {
  expect(followTourButton('')).toEqual({});
});

it('never fills a partial visit URL with a different room or time from the reply', () => {
  expect(followTourButton('?roomId=11&date=2027-01-05', tour)).toEqual({ roomId: '11', date: tour.date });
});

it('keeps a verified visit room independent of both the button query and displayed times', () => {
  const verified = { recommend_type: 'tour_reserve', building_id: 2, room_id: 20, tour_prefill_verified: true };
  expect(followTourButton('?roomId=11', verified, '2027-01-05 09:00~10:00'))
    .toEqual({ buildingId: '2', roomId: '20' });
});

it('does not pick the first of several legacy visit times', () => {
  const metadata = { recommend_type: 'tour_reserve', room_id: 20 };
  expect(followTourButton('', metadata, '2027-01-05 09:00~10:00 또는 11:00~12:00'))
    .toEqual({ roomId: '20', date: tour.date });
});

it('keeps a single visit range in an older reply with a room-only recommendation', () => {
  const room = { recommend_type: 'tour_reserve', room_id: 22 };
  expect(followTourButton('', room, '2027-01-05 9:00 ~ 10:00 방문 가능'))
    .toEqual({ roomId: '22', date: tour.date, startAt: tour.start_at, endAt: tour.end_at });
});

it('does not fall back to visit metadata for a duplicated room query', () => {
  expect(followTourButton('?roomId=11&roomId=22', tour)).toEqual({});
});
