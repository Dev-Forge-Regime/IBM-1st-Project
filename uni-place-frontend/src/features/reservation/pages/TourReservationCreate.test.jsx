import React from 'react';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { propertyApi } from '../../property/api/propertyApi';
import { reservationApi } from '../api/reservationApi';
import TourReservationCreate from './TourReservationCreate';

vi.mock('../../property/api/propertyApi', () => ({
  propertyApi: { getBuildings: vi.fn(), getBuildingDetail: vi.fn(), getRoomDetail: vi.fn() },
}));
vi.mock('../api/reservationApi', () => ({
  reservationApi: {
    reservableRooms: vi.fn(),
    reservableTourSlots: vi.fn(),
    createTourReservation: vi.fn(),
  },
}));
vi.mock('../../../app/layouts/components/Header', () => ({ default: () => null }));
vi.mock('../../../app/layouts/components/Footer', () => ({ default: () => null }));

beforeEach(() => {
  vi.resetAllMocks();
  vi.useFakeTimers({ toFake: ['Date'] });
  vi.setSystemTime(new Date('2027-01-04T00:00:00Z'));
});
afterEach(() => vi.useRealTimers());

it.each([null, '2027-01-03'])('restores a sleeping tour form and refreshes only the default day (linked date %s)', async initialDate => {
  vi.setSystemTime(new Date('2026-12-31T14:59:00Z'));
  propertyApi.getBuildings.mockResolvedValue({ content: [{ buildingId: 1, buildingNm: '테스트 건물' }] });
  reservationApi.reservableRooms.mockResolvedValue({ content: [{ roomId: 2, roomNo: 101 }] });
  reservationApi.reservableTourSlots.mockResolvedValue({ availableSlots: [] });
  await act(async () => {
    render(<MemoryRouter><TourReservationCreate inlineMode initialBuildingId={1} initialDate={initialDate} /></MemoryRouter>);
  });
  const day = screen.getByLabelText('날짜');
  expect(day).toHaveValue(initialDate ?? '2026-12-31');
  const visitor = screen.getByPlaceholderText('방문자 이름');
  fireEvent.change(visitor, { target: { value: '방문자' } });
  vi.setSystemTime(new Date('2026-12-31T15:01:00Z'));
  await act(async () => { window.dispatchEvent(new Event('focus')); });
  expect(day).toHaveAttribute('min', '2027-01-01');
  expect(day).toHaveValue(initialDate ?? '2027-01-01');
  expect(visitor).toHaveValue('방문자');
  expect(screen.getByLabelText('방 선택')).toHaveValue('2');
  expect(reservationApi.reservableTourSlots.mock.calls.map(([query]) => query.date))
    .toEqual(initialDate ? [initialDate] : ['2026-12-31', '2027-01-01']);
  expect(reservationApi.createTourReservation).not.toHaveBeenCalled();
});

it('uses the Seoul date and refreshes the standalone form after the selected tour starts', async () => {
  vi.setSystemTime(new Date('2026-12-04T15:01:00Z'));
  const first = { label: '09:00~10:00', startAt: '2026-12-05T09:00:00', endAt: '2026-12-05T10:00:00' };
  const next = { label: '10:00~11:00', startAt: '2026-12-05T10:00:00', endAt: '2026-12-05T11:00:00' };
  propertyApi.getBuildings.mockResolvedValue({ content: [{ buildingId: 1, buildingNm: '테스트 건물' }] });
  reservationApi.reservableRooms.mockResolvedValue({ content: [{ roomId: 2, roomNo: 101 }] });
  reservationApi.reservableTourSlots
    .mockResolvedValueOnce({ availableSlots: [first, next] })
    .mockResolvedValueOnce({ availableSlots: [next] });
  reservationApi.createTourReservation.mockRejectedValueOnce({ errorCode: 'TOUR_RSV_409_STARTED', status: 409 });
  // Flush the mocked building, room and slot responses before advancing the reservation.
  await act(async () => {
    render(<MemoryRouter><TourReservationCreate initialBuildingId={1} /></MemoryRouter>);
  });
  const date = screen.getByLabelText('날짜');
  expect(date).toHaveValue('2026-12-05');
  expect(date).toHaveAttribute('min', '2026-12-05');
  expect(screen.getByLabelText('방 선택')).toHaveValue('2');
  fireEvent.click(screen.getByRole('button', { name: first.label }));
  fireEvent.change(screen.getByPlaceholderText('방문자 이름'), { target: { value: '테스트 방문' } });
  fireEvent.change(screen.getByPlaceholderText('010-0000-0000'), { target: { value: '01099900001' } });
  fireEvent.change(screen.getByPlaceholderText('조회·취소 시 사용'), { target: { value: '9031' } });
  const submit = screen.getByRole('button', { name: /예약 신청/ });
  fireEvent.click(submit);
  fireEvent.click(screen.getByRole('button', { name: '예', exact: true }));
  expect(await screen.findByRole('alert')).toHaveTextContent('이미 시작된 방문 시간입니다.');
  const nextSlot = await screen.findByRole('button', { name: next.label });
  expect(screen.queryByRole('button', { name: first.label })).not.toBeInTheDocument();
  expect(submit).toBeDisabled();
  expect(reservationApi.reservableTourSlots).toHaveBeenCalledTimes(2);
  expect(reservationApi.reservableTourSlots).toHaveBeenLastCalledWith(
    { buildingId: 1, roomId: 2, date: '2026-12-05' }, expect.any(AbortSignal),
  );
  fireEvent.click(nextSlot);
  expect(submit).toBeEnabled();
});

it('opens the exact building and room when both are outside their first list pages', async () => {
  const slot = { label: '09:00~10:00', startAt: '2027-01-05T09:00:00', endAt: '2027-01-05T10:00:00' };
  propertyApi.getBuildings.mockResolvedValue({ content: [{ buildingId: 2, buildingNm: '목록의 건물' }] });
  propertyApi.getBuildingDetail.mockResolvedValue({ buildingId: 1, buildingNm: '추천 건물' });
  reservationApi.reservableRooms.mockResolvedValue({ content: [{ roomId: 10, roomNo: 101 }] });
  propertyApi.getRoomDetail.mockResolvedValue({ roomId: 22, roomNo: 222, buildingId: 1, roomSt: 'available' });
  reservationApi.reservableTourSlots.mockResolvedValue({ availableSlots: [slot] });
  render(<MemoryRouter initialEntries={['/reservations/tour/create?buildingId=1&roomId=22'
    + '&startAt=2027-01-05T09:00&endAt=2027-01-05T10:00']}>
    <TourReservationCreate />
  </MemoryRouter>);

  await waitFor(() => expect(screen.getByRole('combobox', { name: '방 선택' })).toHaveValue('22'));
  expect(screen.getByLabelText('날짜')).toHaveValue('2027-01-05');
  const slotButton = await screen.findByRole('button', { name: slot.label });
  await waitFor(() => expect(slotButton).toHaveAttribute('aria-pressed', 'true'));
  expect(propertyApi.getBuildingDetail).toHaveBeenCalledOnce();
  expect(propertyApi.getRoomDetail).toHaveBeenCalledWith(22, expect.any(AbortSignal));
  expect(reservationApi.reservableTourSlots).toHaveBeenCalledExactlyOnceWith(
    { buildingId: 1, roomId: 22, date: '2027-01-05' }, expect.any(AbortSignal),
  );
});

it('opens the building from a room-only link and waits for a manual choice if that room is unavailable', async () => {
  const slot = { label: '10:00~11:00', startAt: '2027-01-05T10:00:00', endAt: '2027-01-05T11:00:00' };
  propertyApi.getBuildings.mockResolvedValue({ content: [{ buildingId: 1, buildingNm: '추천 건물' }] });
  propertyApi.getRoomDetail.mockResolvedValue({ roomId: 22, roomNo: 222, buildingId: 1, roomSt: 'contracted' });
  reservationApi.reservableRooms.mockResolvedValue({ content: [{ roomId: 10, roomNo: 101 }] });
  reservationApi.reservableTourSlots.mockResolvedValue({ availableSlots: [slot] });
  render(<MemoryRouter initialEntries={['/reservations/tour/create?roomId=22'
    + '&startAt=2027-01-05T10:00&endAt=2027-01-05T11:00']}>
    <TourReservationCreate />
  </MemoryRouter>);

  expect(await screen.findByRole('alert')).toHaveTextContent('추천 방은 현재 예약할 수 없습니다.');
  const room = screen.getByRole('combobox', { name: '방 선택' });
  expect(room).toHaveValue('');
  expect(reservationApi.reservableTourSlots).not.toHaveBeenCalled();
  fireEvent.change(room, { target: { value: '10' } });
  const slotButton = await screen.findByRole('button', { name: slot.label });
  expect(slotButton).toHaveAttribute('aria-pressed', 'false');
  expect(reservationApi.reservableTourSlots).toHaveBeenCalledExactlyOnceWith(
    { buildingId: 1, roomId: 10, date: '2027-01-05' }, expect.any(AbortSignal),
  );
});

it('retries the room list when a visitor refreshes the linked building', async () => {
  propertyApi.getBuildings.mockResolvedValue({ content: [{ buildingId: 1, buildingNm: '추천 건물' }] });
  reservationApi.reservableRooms.mockRejectedValueOnce(new Error('방 목록을 불러오지 못했습니다.'))
    .mockResolvedValueOnce({ content: [{ roomId: 22, roomNo: 222 }] });
  reservationApi.reservableTourSlots.mockResolvedValue({ availableSlots: [] });
  render(<MemoryRouter><TourReservationCreate inlineMode initialBuildingId={1} initialRoomId={22} /></MemoryRouter>);

  expect(await screen.findByRole('alert')).toHaveTextContent('방 목록을 불러오지 못했습니다.');
  fireEvent.click(screen.getByRole('button', { name: '새로고침' }));
  await waitFor(() => expect(screen.getByRole('combobox', { name: '방 선택' })).toHaveValue('22'));
  expect(screen.queryByRole('alert')).not.toBeInTheDocument();
});

it('clears the linked selection when paging and retries a failed building page in place', async () => {
  vi.setSystemTime(new Date('2026-12-04T15:01:00Z'));
  const first = { content: [{ buildingId: 2, buildingNm: '첫 페이지 건물' }], totalPages: 2 };
  const second = { content: [{ buildingId: 1, buildingNm: '둘째 페이지 건물' }], totalPages: 2 };
  const slot = { label: '09:00~10:00', startAt: '2026-12-06T09:00:00', endAt: '2026-12-06T10:00:00' };
  propertyApi.getBuildings
    .mockResolvedValueOnce(first)
    .mockRejectedValueOnce(new Error('건물 목록을 가져오지 못했습니다.'))
    .mockResolvedValueOnce(second)
    .mockResolvedValueOnce(first);
  reservationApi.reservableRooms.mockResolvedValue({ content: [{ roomId: 22, roomNo: 222 }] });
  reservationApi.reservableTourSlots.mockResolvedValue({ availableSlots: [slot] });
  render(<MemoryRouter><TourReservationCreate inlineMode initialBuildingId={2} initialRoomId={22}
    initialDate="2026-12-06" initialSlotStartAt={slot.startAt} initialSlotEndAt={slot.endAt} /></MemoryRouter>);

  const time = await screen.findByRole('button', { name: slot.label });
  await waitFor(() => expect(time).toHaveAttribute('aria-pressed', 'true'));
  const name = screen.getByPlaceholderText('방문자 이름');
  fireEvent.change(name, { target: { value: '테스트 방문자' } });
  fireEvent.click(screen.getByRole('button', { name: '다음 건물 목록' }));
  expect(await screen.findByRole('alert')).toHaveTextContent('건물 목록을 가져오지 못했습니다.');
  expect(screen.getByRole('combobox', { name: '방 선택' })).toBeDisabled();
  expect(screen.queryByRole('button', { name: slot.label })).not.toBeInTheDocument();
  expect(screen.getByLabelText('날짜')).toHaveValue('2026-12-06');
  expect(name).toHaveValue('테스트 방문자');

  fireEvent.click(screen.getByRole('button', { name: '새로고침' }));
  expect(await screen.findByRole('button', { name: /둘째 페이지 건물/ })).toBeEnabled();
  expect(screen.getByRole('button', { name: '다음 건물 목록' })).toHaveAttribute('aria-disabled', 'true');
  expect(propertyApi.getBuildings.mock.calls.map(([request]) => request.page)).toEqual([1, 2, 2]);
  fireEvent.click(screen.getByRole('button', { name: '이전 건물 목록' }));
  expect(await screen.findByRole('button', { name: /첫 페이지 건물/ })).toHaveAttribute('aria-pressed', 'false');
  expect(reservationApi.reservableRooms).toHaveBeenCalledOnce();
});

it('shows an empty directory without requesting any room data', async () => {
  propertyApi.getBuildings.mockResolvedValue({ content: [], totalPages: 0 });
  render(<MemoryRouter><TourReservationCreate /></MemoryRouter>);
  expect(await screen.findByText('표시할 건물이 없습니다.')).toBeVisible();
  expect(screen.queryByRole('navigation', { name: '건물 목록 페이지' })).not.toBeInTheDocument();
  expect(reservationApi.reservableRooms).not.toHaveBeenCalled();
});

function loadLinkedTour() {
  propertyApi.getBuildings.mockResolvedValue({ content: [{ buildingId: 1, buildingNm: '추천 건물' }] });
  reservationApi.reservableRooms.mockResolvedValue({ content: [{ roomId: 22, roomNo: 222 }] });
  propertyApi.getRoomDetail.mockResolvedValue({ roomId: 22, roomNo: 222, buildingId: 1, roomSt: 'available' });
  reservationApi.reservableTourSlots.mockResolvedValue({ availableSlots: [
    { label: '09~10', startAt: '2027-01-05T09:00', endAt: '2027-01-05T10:00' },
  ] });
}

it('selects a tour by instant and shows the timetable time in Seoul', async () => {
  loadLinkedTour();
  render(<MemoryRouter><TourReservationCreate initialBuildingId={1} initialRoomId={22}
    initialSlotStartAt="2027-01-04T16:00:00-08:00" initialSlotEndAt="2027-01-04T17:00:00-08:00" /></MemoryRouter>);
  const button = await screen.findByRole('button', { name: '09~10' });
  expect(screen.getByLabelText('날짜')).toHaveValue('2027-01-05');
  await waitFor(() => expect(button).toHaveAttribute('aria-pressed', 'true'));
  expect(screen.getByText(/AI 추천 시간 자동 선택/)).toHaveTextContent('09:00 ~ 10:00');
});

it('does not copy a time from another room URL into the inline visit form', async () => {
  loadLinkedTour();
  const url = '/reservations/tour/create?roomId=44&startAt=2027-01-05T09:00&endAt=2027-01-05T10:00';
  render(<MemoryRouter initialEntries={[url]}><TourReservationCreate inlineMode
    initialBuildingId={1} initialRoomId={22} initialDate="2027-01-05" /></MemoryRouter>);
  const button = await screen.findByRole('button', { name: '09~10' });
  expect(button).toHaveAttribute('aria-pressed', 'false');
  expect(screen.queryByText(/AI 추천 시간 자동 선택/)).toBeNull();
});

it.each(['roomId=22&roomId=23', 'roomId=2.2e1', 'roomId=22&buildingId=-1', 'roomId=22&date=2027-01-04&date=2027-01-05'])(
  'leaves an ambiguous visit link unselected (%s)', async query => {
    loadLinkedTour();
    await act(async () => {
      render(<MemoryRouter initialEntries={['/reservations/tour/create?' + query]}><TourReservationCreate /></MemoryRouter>);
    });
    expect(screen.getByLabelText('방 선택')).toHaveValue('');
    expect(propertyApi.getRoomDetail).not.toHaveBeenCalled();
    expect(reservationApi.reservableRooms).not.toHaveBeenCalled();
    expect(reservationApi.reservableTourSlots).not.toHaveBeenCalled();
  },
);

it.each(['startAt=2027-01-05T00:00Z', 'endAt=2027-01-05T01:00Z'])(
  'uses a single visit timestamp for the date only (%s)', async time => {
    loadLinkedTour();
    render(<MemoryRouter initialEntries={['/reservations/tour/create?roomId=22&' + time]}>
      <TourReservationCreate />
    </MemoryRouter>);
    const button = await screen.findByRole('button', { name: '09~10' });
    expect(screen.getByLabelText('날짜')).toHaveValue('2027-01-05');
    expect(button).toHaveAttribute('aria-pressed', 'false');
    expect(reservationApi.createTourReservation).not.toHaveBeenCalled();
  },
);

it('discards a visit time that contradicts the supplied date, even after changing days', async () => {
  loadLinkedTour();
  const path = '/reservations/tour/create?roomId=22&date=2027-01-06&startAt=2027-01-05T09:00&endAt=2027-01-05T10:00';
  reservationApi.reservableTourSlots.mockResolvedValueOnce({ availableSlots: [] });
  await act(async () => { render(<MemoryRouter initialEntries={[path]}><TourReservationCreate /></MemoryRouter>); });
  const date = screen.getByLabelText('날짜');
  expect(date).toHaveValue('2027-01-06');
  fireEvent.change(date, { target: { value: '2027-01-05' } });
  expect(await screen.findByRole('button', { name: '09~10' })).toHaveAttribute('aria-pressed', 'false');
  expect(reservationApi.createTourReservation).not.toHaveBeenCalled();
});

it.each([true, false])('retries a linked timetable without losing visitor details and explains a missing time (inline=%s)', async inlineMode => {
  loadLinkedTour();
  reservationApi.reservableTourSlots.mockRejectedValueOnce(new Error('시간표 불러오기 실패'));
  render(<MemoryRouter><TourReservationCreate inlineMode={inlineMode} initialBuildingId={1} initialRoomId={22}
    initialSlotStartAt="2027-01-05T10:00" initialSlotEndAt="2027-01-05T11:00" /></MemoryRouter>);
  const retry = await screen.findByRole('button', { name: '시간표 다시 조회' });
  expect(screen.getByRole('alert')).toHaveTextContent('시간표 불러오기 실패');
  expect(screen.queryByText('예약 가능 슬롯 없음')).toBeNull();
  const visitor = screen.getByPlaceholderText('방문자 이름');
  fireEvent.change(visitor, { target: { value: '방문자' } });
  fireEvent.click(retry);
  const alternative = await screen.findByRole('button', { name: '09~10' });
  expect(screen.getByRole('status')).toHaveTextContent('추천한 방문 시간은 현재 예약할 수 없습니다.');
  expect(alternative).toHaveAttribute('aria-pressed', 'false');
  expect(visitor).toHaveValue('방문자');
  expect(reservationApi.reservableTourSlots).toHaveBeenCalledTimes(2);
  expect(reservationApi.reservableTourSlots).toHaveBeenLastCalledWith(
    { buildingId: 1, roomId: 22, date: '2027-01-05' }, expect.any(AbortSignal),
  );
  expect(reservationApi.reservableRooms).toHaveBeenCalledOnce();
  fireEvent.click(alternative);
  expect(screen.queryByText(/추천한 방문 시간은/)).toBeNull();
  expect(reservationApi.createTourReservation).not.toHaveBeenCalled();
});

it.each([
  { roomId: 11 },
  { buildingId: 2 },
  { availableSlots: [{ label: '09~10', startAt: '2027-01-06T09:00', endAt: '2027-01-06T10:00' }] },
])('rejects a timetable for a different booking and retries the requested room and day (%o)', async mismatch => {
  loadLinkedTour();
  reservationApi.reservableTourSlots.mockResolvedValueOnce({
    buildingId: 1, roomId: 22,
    availableSlots: [{ label: '09~10', startAt: '2027-01-05T09:00', endAt: '2027-01-05T10:00' }],
    ...mismatch,
  });
  await act(async () => {
    render(<MemoryRouter><TourReservationCreate initialBuildingId={1} initialRoomId={22}
      initialSlotStartAt="2027-01-05T09:00" initialSlotEndAt="2027-01-05T10:00" /></MemoryRouter>);
  });
  expect(screen.queryByRole('button', { name: '09~10' })).toBeNull();
  fireEvent.click(screen.getByRole('button', { name: '시간표 다시 조회' }));
  await waitFor(() => expect(screen.getByRole('button', { name: '09~10' })).toHaveAttribute('aria-pressed', 'true'));
  expect(reservationApi.createTourReservation).not.toHaveBeenCalled();
});
