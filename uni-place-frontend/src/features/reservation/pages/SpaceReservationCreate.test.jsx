import React from 'react';
import { act, render, screen, fireEvent, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import SpaceReservationCreate from './SpaceReservationCreate';
import { contractApi } from '../../contract/api/contractApi';
import { reservationApi } from '../api/reservationApi';

const { auth } = vi.hoisted(() => ({ auth: { user: { userId: 'tenant-test' }, loading: false } }));
vi.mock('../../user/hooks/useAuth', () => ({ useAuth: () => auth }));
vi.mock('../../contract/api/contractApi', () => ({
  contractApi: { myContracts: vi.fn() },
}));
vi.mock('../../../app/layouts/components/Header', () => ({ default: () => null }));
vi.mock('../../../app/layouts/components/Footer', () => ({ default: () => null }));
vi.mock('../api/reservationApi', () => ({
  reservationApi: { reservableSpaces: vi.fn(), reservableSpace: vi.fn(), recommendSpaceSlot: vi.fn(), createSpaceReservation: vi.fn(), spaceReservationByRequestKey: vi.fn() },
}));

beforeEach(() => {
  vi.resetAllMocks();
  vi.useFakeTimers({ toFake: ['Date'] });
  vi.setSystemTime(new Date('2027-01-04T00:00:00Z'));
  auth.user = { userId: 'tenant-test' };
  sessionStorage.clear();
});

afterEach(() => vi.useRealTimers());

it('expires a selected Seoul slot while the form is open and leaves the next slot selectable', async () => {
  vi.useRealTimers();
  vi.useFakeTimers({ toFake: ['Date', 'setTimeout', 'clearTimeout'] });
  vi.setSystemTime(new Date('2027-01-05T00:59:59.800Z'));
  contractApi.myContracts.mockResolvedValue([{ contractStatus: 'active', buildingId: 1, buildingNm: 'A' }]);
  const alreadyStarted = { label: '08~10', startAt: '2027-01-05T08:00:00+09:00', endAt: '2027-01-05T10:00:00+09:00' };
  const selected = { label: '10~12', startAt: '2027-01-05T10:00:00', endAt: '2027-01-05T12:00:00' };
  const next = { label: '12~14', startAt: '2027-01-05T03:00:00Z', endAt: '2027-01-05T05:00:00Z' };
  reservationApi.reservableSpaces.mockResolvedValue({
    content: [{ spaceId: 3, spaceNm: '회의실', availableSlots: [alreadyStarted, selected, next] }],
  });
  await act(async () => {
    render(<MemoryRouter><SpaceReservationCreate inlineMode initBuildingId={1} initDate="2027-01-05" /></MemoryRouter>);
  });
  expect(screen.queryByRole('button', { name: alreadyStarted.label })).not.toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: selected.label }));
  expect(screen.getByRole('button', { name: /예약 확정/ })).toBeEnabled();

  act(() => vi.advanceTimersByTime(200));
  expect(screen.queryByRole('button', { name: selected.label })).not.toBeInTheDocument();
  expect(screen.getByText(/선택한 시간이 시작되었습니다/)).toBeInTheDocument();
  expect(screen.getByRole('button', { name: /예약 확정/ })).toBeDisabled();
  expect(reservationApi.createSpaceReservation).not.toHaveBeenCalled();

  fireEvent.click(screen.getByRole('button', { name: next.label }));
  expect(screen.getByRole('button', { name: /예약 확정/ })).toBeEnabled();
  vi.setSystemTime(new Date('2027-01-05T03:00:00Z'));
  fireEvent.focus(window);
  expect(screen.getByRole('button', { name: /예약 확정/ })).toBeDisabled();
  expect(screen.queryByRole('button', { name: next.label })).not.toBeInTheDocument();
});

it.each(['SPACE_RSV_409', 'SPACE_RSV_409_STARTED'])('refreshes stale availability for %s and permits reselection', async errorCode => {
  contractApi.myContracts.mockResolvedValue([{ contractStatus: 'active', buildingId: 1, buildingNm: 'A' }]);
  const slot = (label, start, end) => ({
    label, startAt: '2027-01-05T' + start, endAt: '2027-01-05T' + end,
  });
  const first = slot('10~12', '10:00', '12:00');
  const second = slot('12~14', '12:00', '14:00');
  const page = availableSlots => ({ content: [{ spaceId: 3, spaceNm: '회의실', availableSlots }] });
  reservationApi.reservableSpaces.mockResolvedValueOnce(page([first, second])).mockResolvedValue(page([second]));
  reservationApi.createSpaceReservation.mockRejectedValueOnce({ errorCode, status: 409 })
    .mockResolvedValueOnce({});
  const onSuccess = vi.fn();
  render(<MemoryRouter><SpaceReservationCreate inlineMode onSuccess={onSuccess}
    initBuildingId={1} initSpaceId={3} /></MemoryRouter>);
  fireEvent.click(await screen.findByRole('button', { name: first.label }));
  const submit = screen.getByRole('button', { name: /예약 확정/ });
  submit.focus();
  fireEvent.click(submit);
  await waitFor(() => expect(reservationApi.reservableSpaces).toHaveBeenCalledTimes(2));
  await waitFor(() => expect(screen.queryByRole('button', { name: first.label })).not.toBeInTheDocument());
  expect(screen.getByRole('button', { name: /예약 확정/ })).toBeDisabled();
  const replacement = await screen.findByRole('button', { name: second.label });
  expect(replacement).toHaveFocus();
  expect(replacement).toHaveAttribute('aria-pressed', 'false');
  fireEvent.click(replacement);
  expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: /예약 확정/ }));
  await waitFor(() => expect(onSuccess).toHaveBeenCalledOnce());
  expect(reservationApi.createSpaceReservation.mock.lastCall[0].srStartAt).toBe(second.startAt);
});

it.each([false, true])('returns to the date when all slots are taken without interrupting another field (moved=%s)', async moved => {
  const refresh = Promise.withResolvers();
  const slot = { label: '10~12', startAt: '2027-01-05T10:00', endAt: '2027-01-05T12:00' };
  const room = { spaceId: 3, spaceNm: '회의실' };
  contractApi.myContracts.mockResolvedValue([{ contractStatus: 'active', buildingId: 1, buildingNm: 'A' }]);
  reservationApi.reservableSpaces.mockResolvedValueOnce({ content: [{ ...room, availableSlots: [slot] }] })
    .mockReturnValueOnce(refresh.promise);
  reservationApi.createSpaceReservation.mockRejectedValueOnce({ errorCode: 'SPACE_RSV_409', status: 409 });
  render(<MemoryRouter><SpaceReservationCreate inlineMode initBuildingId={1} initDate="2027-01-05" /></MemoryRouter>);
  fireEvent.click(await screen.findByRole('button', { name: slot.label }));
  const submit = screen.getByRole('button', { name: /예약 확정/ });
  expect(submit).toBeEnabled();
  fireEvent.click(submit);
  expect(await screen.findByRole('alert')).toHaveTextContent('이미 예약된 시간대');
  const people = screen.getByRole('spinbutton', { name: /이용 인원/ });
  if (moved) people.focus();
  await act(async () => refresh.resolve({ content: [{ ...room, availableSlots: [] }] }));
  expect(moved ? people : screen.getByLabelText('날짜')).toHaveFocus();
  expect(screen.getByRole('button', { name: /예약 확정/ })).toBeDisabled();
  expect(reservationApi.createSpaceReservation).toHaveBeenCalledOnce();
});

it('restores only the signed-in tenant’s pending booking and checks it without submitting again', async () => {
  const slot = { label: '10~12', startAt: '2027-01-05T10:00', endAt: '2027-01-05T12:00' };
  contractApi.myContracts.mockResolvedValue([{ contractStatus: 'active', buildingId: 1, buildingNm: 'A' }]);
  reservationApi.reservableSpaces.mockResolvedValue({ content: [{ spaceId: 3, spaceNm: '회의실', availableSlots: [slot] }] });
  reservationApi.createSpaceReservation.mockRejectedValueOnce(new Error('Network interrupted'));
  const complete = vi.fn();
  const view = (props = {}) => <MemoryRouter><SpaceReservationCreate inlineMode onSuccess={complete}
    initBuildingId={1} initSpaceId={3} initDate="2027-01-05" {...props} /></MemoryRouter>;
  const first = render(view());
  fireEvent.click(await screen.findByRole('button', { name: slot.label }));
  fireEvent.click(screen.getByRole('button', { name: /예약 확정/ }));
  await screen.findByText(/예약 결과를 확인하지 못했습니다/);
  const submitted = reservationApi.createSpaceReservation.mock.calls[0][0];
  first.unmount();

  auth.user = { userId: 'other-tenant' };
  const other = render(view());
  await screen.findByRole('button', { name: slot.label });
  expect(screen.queryByRole('button', { name: '예약 결과 확인' })).not.toBeInTheDocument();
  other.unmount();

  auth.user = { userId: 'tenant-test' };
  reservationApi.reservableSpaces.mockResolvedValue({ content: [{ spaceId: 3, spaceNm: '회의실', availableSlots: [] }] });
  reservationApi.spaceReservationByRequestKey.mockResolvedValue({ reservationId: 77 });
  render(view());
  fireEvent.click(screen.getByRole('button', { name: '예약 결과 확인' }));
  expect(reservationApi.spaceReservationByRequestKey).toHaveBeenCalledWith(submitted.idempotencyKey, expect.any(AbortSignal));
  await waitFor(() => expect(complete).toHaveBeenCalledOnce());
  expect(reservationApi.createSpaceReservation).toHaveBeenCalledOnce();
  expect(sessionStorage.getItem('space-reservation-pending:tenant-test')).toBeNull();
});

it('retries the pending request as submitted when the result is missing', async () => {
  const body = { buildingId: 1, spaceId: 3, srStartAt: '2027-01-05T10:00', srEndAt: '2027-01-05T12:00', srNoPeople: 2 };
  const key = 'b'.repeat(32);
  sessionStorage.setItem('space-reservation-pending:tenant-test', JSON.stringify({ key, body, spaceName: '회의실' }));
  contractApi.myContracts.mockResolvedValue([]);
  reservationApi.spaceReservationByRequestKey.mockRejectedValueOnce({ status: 404, errorCode: 'SPACE_RSV_404' });
  reservationApi.createSpaceReservation.mockResolvedValue({ reservationId: 77 });
  const complete = vi.fn();
  render(<MemoryRouter><SpaceReservationCreate inlineMode onSuccess={complete} /></MemoryRouter>);
  fireEvent.click(screen.getByRole('button', { name: '예약 결과 확인' }));
  const repeat = await screen.findByRole('button', { name: '같은 요청으로 다시 신청' });
  expect(reservationApi.createSpaceReservation).not.toHaveBeenCalled();
  fireEvent.click(repeat);
  await waitFor(() => expect(complete).toHaveBeenCalledOnce());
  expect(reservationApi.createSpaceReservation).toHaveBeenCalledWith({ ...body, idempotencyKey: key }, expect.any(AbortSignal));
});

it('preserves a newer saved request when an earlier mounted form finishes', async () => {
  const storageKey = 'space-reservation-pending:tenant-test';
  const body = { buildingId: 1, spaceId: 3, srStartAt: '2027-01-05T10:00', srEndAt: '2027-01-05T12:00', srNoPeople: 1 };
  const earlier = { key: 'a'.repeat(32), body };
  const newer = { key: 'b'.repeat(32), body: { ...body, spaceId: 4 } };
  sessionStorage.setItem(storageKey, JSON.stringify(earlier));
  contractApi.myContracts.mockResolvedValue([]);
  let resolveLookup;
  reservationApi.spaceReservationByRequestKey.mockReturnValue(new Promise((resolve) => { resolveLookup = resolve; }));
  const complete = vi.fn();
  render(<MemoryRouter><SpaceReservationCreate inlineMode onSuccess={complete} /></MemoryRouter>);
  fireEvent.click(screen.getByRole('button', { name: '예약 결과 확인' }));
  sessionStorage.setItem(storageKey, JSON.stringify(newer));
  resolveLookup({ reservationId: 77 });
  await waitFor(() => expect(complete).toHaveBeenCalledOnce());
  expect(JSON.parse(sessionStorage.getItem(storageKey))).toEqual(newer);
});

it('uses active contract buildings and clears a selection when its building is deleted', async () => {
  const booking = { contractStatus: 'active', buildingId: 2, buildingNm: '계약 건물' };
  contractApi.myContracts.mockResolvedValueOnce([
    booking, { ...booking, buildingId: '2' },
    { ...booking, buildingId: 3, buildingNm: '삭제 건물', buildingDeleted: true },
    { ...booking, buildingId: 4, buildingNm: '종료 계약', contractStatus: 'ended' },
  ]).mockResolvedValueOnce([{ ...booking, buildingDeleted: true }]);
  reservationApi.reservableSpaces.mockResolvedValue({ content: [{
    spaceId: 3, spaceNm: '회의실', availableSlots: [
      { label: '10~12', startAt: '2027-01-05T10:00', endAt: '2027-01-05T12:00' },
    ],
  }] });
  render(<MemoryRouter><SpaceReservationCreate inlineMode initDate="2027-01-05" /></MemoryRouter>);
  const buildingButton = await screen.findByRole('button', { name: '계약 건물' });
  expect(screen.getAllByRole('button', { name: '계약 건물' })).toHaveLength(1);
  expect(screen.queryByRole('button', { name: '삭제 건물' })).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: '종료 계약' })).not.toBeInTheDocument();
  fireEvent.click(buildingButton);
  await waitFor(() => expect(screen.getByRole('combobox', { name: '공용공간 선택' })).toBeEnabled());
  fireEvent.click(await screen.findByRole('button', { name: '10~12' }));
  expect(screen.getByRole('button', { name: /예약 확정/ })).toBeEnabled();
  fireEvent.click(screen.getByRole('button', { name: '새로고침' }));
  await screen.findByText('예약할 수 있는 활성 계약 건물이 없습니다.');
  expect(screen.queryByRole('button', { name: '계약 건물' })).not.toBeInTheDocument();
  expect(screen.getByRole('button', { name: /예약 확정/ })).toBeDisabled();
});

it('clears the time immediately on a manual space change, including identical time slots', async () => {
  const slot = { label: '10~12', startAt: '2027-01-05T10:00', endAt: '2027-01-05T12:00' };
  contractApi.myContracts.mockResolvedValue([{ contractStatus: 'active', buildingId: 1, buildingNm: 'A' }]);
  reservationApi.reservableSpaces.mockResolvedValue({ content: [
    { spaceId: 3, spaceNm: '회의실', availableSlots: [slot] },
    { spaceId: 4, spaceNm: '독서실', availableSlots: [slot] },
  ] });
  render(<MemoryRouter><SpaceReservationCreate inlineMode initBuildingId={1} initDate="2027-01-05" /></MemoryRouter>);
  const time = await screen.findByRole('button', { name: slot.label });
  fireEvent.click(time);
  const submit = screen.getByRole('button', { name: /예약 확정/ });
  expect(submit).toBeEnabled();
  fireEvent.change(screen.getByLabelText('공용공간 선택'), { target: { value: '4' } });
  expect(time).toHaveAttribute('aria-pressed', 'false');
  expect(submit).toBeDisabled();
  fireEvent.click(time);
  expect(submit).toBeEnabled();
});

function loadSchedule() {
  const slots = [
    { label: '08~10', startAt: '2027-01-05T08:00:00', endAt: '2027-01-05T10:00:00' },
    { label: '10~12', startAt: '2027-01-05T10:00:00', endAt: '2027-01-05T12:00:00' },
  ];
  contractApi.myContracts.mockResolvedValue([{ contractStatus: 'active', buildingId: 1, buildingNm: 'A' }]);
  reservationApi.reservableSpaces.mockResolvedValue({
    content: [{ spaceId: 3, spaceNm: '회의실', availableSlots: slots }],
  });
  return slots;
}

it('opens a UTC link on the Seoul booking day and submits the exact timetable values', async () => {
  const [slot] = loadSchedule();
  reservationApi.createSpaceReservation.mockResolvedValue({ reservationId: 30 });
  const url = '/reservations/space/create?buildingId=1&spaceId=3&startAt=2027-01-04T23:00Z&endAt=2027-01-05T01:00Z';
  render(<MemoryRouter initialEntries={[url]}><SpaceReservationCreate /></MemoryRouter>);
  await screen.findByRole('button', { name: slot.label });
  expect(screen.getByLabelText('날짜')).toHaveValue('2027-01-05');
  expect(reservationApi.reservableSpaces).toHaveBeenCalledWith(expect.objectContaining({ date: '2027-01-05' }));
  expect(await screen.findByText(/AI 추천 시간 자동 선택/)).toHaveTextContent('08:00 ~ 10:00');
  fireEvent.click(screen.getByRole('button', { name: /예약 확정/ }));
  await waitFor(() => expect(reservationApi.createSpaceReservation).toHaveBeenCalledWith(
    expect.objectContaining({ spaceId: 3, srStartAt: slot.startAt, srEndAt: slot.endAt }), expect.any(AbortSignal),
  ));
});

it.each([
  ['10:00Z', '12:00Z'],
  ['10:00:01', '12:00'],
  ['10:00', '12:00:00.001'],
  ['10:00', '12:00invalid'],
])('does not preselect local 10–12 from the different or invalid range %s – %s', async (start, end) => {
  loadSchedule();
  render(<MemoryRouter><SpaceReservationCreate inlineMode initSpaceId={3} initBuildingId={1}
    initStartAt={'2027-01-05T' + start} initEndAt={'2027-01-05T' + end} /></MemoryRouter>);
  await screen.findByText(/추천 시간이 더 이상 예약 가능하지 않습니다/);
  const slot = screen.getByRole('button', { name: '10~12' });
  expect(slot).toHaveAttribute('aria-pressed', 'false');
  expect(screen.getByRole('button', { name: /예약 확정/ })).toBeDisabled();
  fireEvent.click(slot);
  expect(screen.getByRole('button', { name: /예약 확정/ })).toBeEnabled();
});

it('replaces a previous suggestion when the next link targets the same space and day', async () => {
  const [first, second] = loadSchedule();
  const view = slot => <MemoryRouter><SpaceReservationCreate inlineMode initSpaceId={3} initBuildingId={1}
    initStartAt={slot.startAt} initEndAt={slot.endAt} /></MemoryRouter>;
  const { rerender } = render(view(first));
  await waitFor(() => expect(screen.getByRole('button', { name: first.label })).toHaveAttribute('aria-pressed', 'true'));
  rerender(view(second));
  await waitFor(() => expect(screen.getByRole('button', { name: second.label })).toHaveAttribute('aria-pressed', 'true'));
  expect(screen.getByRole('button', { name: first.label })).toHaveAttribute('aria-pressed', 'false');
});

it('matches both ends of the live recommendation in Seoul and waits for selection', async () => {
  loadSchedule();
  reservationApi.recommendSpaceSlot.mockResolvedValue({ metadata: { recommendations: [
    { space_id: 3, building_id: 1, start_at: '2027-01-05T08:00', end_at: '2027-01-05T10:00Z' },
    { space_id: 3, building_id: 1, start_at: '2027-01-05T01:00Z', end_at: '2027-01-05T03:00Z' },
  ] } });
  render(<MemoryRouter><SpaceReservationCreate inlineMode initSpaceId={3} initBuildingId={1}
    initDate="2027-01-05" /></MemoryRouter>);
  await screen.findByRole('button', { name: '10~12' });
  fireEvent.click(screen.getByRole('button', { name: 'AI 시간 추천' }));
  const suggestion = await screen.findByRole('button', { name: '추천 시간 선택 · 10~12' });
  expect(screen.getByRole('button', { name: /예약 확정/ })).toBeDisabled();
  fireEvent.click(suggestion);
  expect(screen.getByRole('button', { name: '10~12' })).toHaveAttribute('aria-pressed', 'true');
  expect(reservationApi.createSpaceReservation).not.toHaveBeenCalled();
});

it('keeps a manual booking dialog separate from a recommendation in the underlying page URL', async () => {
  loadSchedule();
  const url = '/reservations/space/create?buildingId=1&spaceId=3&startAt=2027-01-05T08:00&endAt=2027-01-05T10:00';
  render(<MemoryRouter initialEntries={[url]}>
    <SpaceReservationCreate inlineMode initBuildingId={1} initDate="2027-01-06" />
  </MemoryRouter>);
  await screen.findByRole('button', { name: '08~10' });
  expect(screen.getByLabelText('날짜')).toHaveValue('2027-01-06');
  expect(screen.getByRole('button', { name: /예약 확정/ })).toBeDisabled();
  expect(screen.queryByText(/AI 추천 시간 자동 선택/)).toBeNull();
});

it('does not assign a recommendation without a space ID to the first room in the list', async () => {
  const [first] = loadSchedule();
  render(<MemoryRouter><SpaceReservationCreate inlineMode initBuildingId={1}
    initStartAt={first.startAt} initEndAt={first.endAt} /></MemoryRouter>);
  await screen.findByText(/추천 시간이 더 이상 예약 가능하지 않습니다/);
  expect(await screen.findByRole('button', { name: first.label })).toHaveAttribute('aria-pressed', 'false');
  expect(screen.getByRole('button', { name: /예약 확정/ })).toBeDisabled();
});

it('looks up a previous space outside the first page and checks its current capacity', async () => {
  const [slot] = loadSchedule();
  reservationApi.reservableSpace.mockResolvedValue({
    buildingId: 1, spaceId: 71, spaceNm: '연습실', spaceCapacity: 2, availableSlots: [slot],
  });
  render(<MemoryRouter><SpaceReservationCreate inlineMode initBuildingId={1} initSpaceId={71}
    initPeople={4} /></MemoryRouter>);
  await screen.findByText(/자동 선택: 연습실/);
  expect(reservationApi.reservableSpace).toHaveBeenCalledWith({ buildingId: 1, spaceId: 71, date: '2027-01-04' });
  expect(screen.getByLabelText('공용공간 선택')).toHaveValue('71');
  expect(screen.getByText('최대 2명까지 예약할 수 있습니다.')).toBeVisible();
  const time = screen.getByRole('button', { name: slot.label });
  expect(time).toHaveAttribute('aria-pressed', 'false');
  fireEvent.click(time);
  const submit = screen.getByRole('button', { name: /예약 확정/ });
  expect(submit).toBeDisabled();
  fireEvent.change(screen.getByLabelText(/이용 인원/), { target: { value: '2' } });
  expect(submit).toBeEnabled();
  expect(reservationApi.createSpaceReservation).not.toHaveBeenCalled();
});

it.each(['deleted', 'another building', 'different ID'])('requires a new choice when the original space is %s', async reason => {
  const [slot] = loadSchedule();
  if (reason === 'deleted') reservationApi.reservableSpace.mockRejectedValueOnce({ status: 404 });
  else reservationApi.reservableSpace.mockResolvedValueOnce({
    buildingId: reason === 'another building' ? 2 : 1, spaceId: reason === 'different ID' ? 52 : 71,
    spaceNm: '다른 공간', availableSlots: [slot],
  });
  render(<MemoryRouter><SpaceReservationCreate inlineMode initBuildingId={1} initSpaceId={71} /></MemoryRouter>);
  await screen.findByText(/이전 공간을 찾을 수 없습니다/);
  const choice = screen.getByLabelText('공용공간 선택');
  expect(choice).toHaveValue('');
  expect(screen.queryByRole('button', { name: slot.label })).toBeNull();
  expect(screen.getByRole('button', { name: /예약 확정/ })).toBeDisabled();
  fireEvent.change(choice, { target: { value: '3' } });
  expect(screen.queryByText(/이전 공간을 찾을 수 없습니다/)).toBeNull();
  expect(screen.getByRole('button', { name: slot.label })).toHaveAttribute('aria-pressed', 'false');
});

it('does not silently switch to another contract after the original one has ended', async () => {
  loadSchedule();
  render(<MemoryRouter><SpaceReservationCreate inlineMode initBuildingId={9} initSpaceId={71} /></MemoryRouter>);
  await screen.findByText(/이전 건물의 활성 계약이 없습니다/);
  expect(reservationApi.reservableSpaces).not.toHaveBeenCalled();
  fireEvent.click(screen.getByRole('button', { name: 'A' }));
  await screen.findByRole('button', { name: '08~10' });
  expect(reservationApi.reservableSpace).not.toHaveBeenCalled();
  expect(screen.queryByText(/이전 건물의 활성 계약이 없습니다/)).toBeNull();
});

it('resets the inline form to Seoul today without reapplying the linked time', async () => {
  const [slot] = loadSchedule();
  render(<MemoryRouter><SpaceReservationCreate inlineMode initBuildingId={1} initSpaceId={3}
    initPeople={3} initStartAt={slot.startAt} initEndAt={slot.endAt} /></MemoryRouter>);
  await screen.findByText(/AI 추천 시간 자동 선택/);
  fireEvent.change(screen.getByLabelText('공용공간 이름 검색'), { target: { value: '연습실' } });
  vi.setSystemTime(new Date('2027-01-04T15:10:00Z'));
  fireEvent.click(screen.getByRole('button', { name: '초기화' }));
  expect(screen.getByRole('button', { name: 'A' })).toHaveAttribute('aria-pressed', 'false');
  expect(screen.getByLabelText('날짜')).toHaveValue('2027-01-05');
  expect(screen.getByLabelText('이용 인원')).toHaveValue(1);
  expect(screen.getByLabelText('공용공간 이름 검색')).toHaveValue('');
  expect(screen.getByLabelText('공용공간 선택')).toHaveValue('');
  expect(screen.getByRole('button', { name: /예약 확정/ })).toBeDisabled();
  fireEvent.click(screen.getByRole('button', { name: 'A' }));
  expect(await screen.findByRole('button', { name: slot.label })).toHaveAttribute('aria-pressed', 'false');
  expect(screen.queryByText(/AI 추천 시간 자동 선택/)).toBeNull();
  expect(reservationApi.createSpaceReservation).not.toHaveBeenCalled();
});

it('blocks reset during submission and retains the request key when a response was lost', async () => {
  const [slot] = loadSchedule();
  const submit = Promise.withResolvers();
  reservationApi.createSpaceReservation.mockReturnValueOnce(submit.promise);
  render(<MemoryRouter><SpaceReservationCreate inlineMode initBuildingId={1} initSpaceId={3}
    initPeople={2} initDate="2027-01-05" /></MemoryRouter>);
  fireEvent.click(await screen.findByRole('button', { name: slot.label }));
  fireEvent.click(screen.getByRole('button', { name: /예약 확정/ }));
  const reset = screen.getByRole('button', { name: '초기화' });
  expect(reset).toBeDisabled();
  const saved = sessionStorage.getItem('space-reservation-pending:tenant-test');
  expect(JSON.parse(saved).key).toBe(reservationApi.createSpaceReservation.mock.lastCall[0].idempotencyKey);
  await act(async () => submit.reject(new Error('Network interrupted')));
  fireEvent.click(reset);
  expect(screen.getByRole('heading', { name: '건물 선택' })).toHaveFocus();
  expect(screen.getByRole('button', { name: '예약 결과 확인' })).toBeEnabled();
  expect(sessionStorage.getItem('space-reservation-pending:tenant-test')).toBe(saved);
  expect(reservationApi.createSpaceReservation).toHaveBeenCalledTimes(1);
});

it.each(['', '공간'])('keeps a later-page selection on date change with search "%s"', async keyword => {
  const [slot] = loadSchedule();
  const space = (spaceId, day) => ({
    spaceId, buildingId: 1, spaceNm: '공간 ' + spaceId, availableSlots: [{
      ...slot, startAt: day + 'T08:00', endAt: day + 'T10:00',
    }],
  });
  reservationApi.reservableSpaces.mockImplementation(async ({ page, date }) => ({
    content: page === 1 ? [space(1, date)] : [space(73, date), space(72, date)], totalPages: 2,
  }));
  reservationApi.reservableSpace.mockImplementation(async ({ spaceId, date }) => space(spaceId, date));
  reservationApi.createSpaceReservation.mockResolvedValue({ reservationId: 30 });
  render(<MemoryRouter><SpaceReservationCreate inlineMode initBuildingId={1} initSpaceId={71}
    initPeople={3} initDate="2027-01-05" onSuccess={vi.fn()} /></MemoryRouter>);
  await screen.findByText(/자동 선택: 공간 71/);
  if (keyword) {
    fireEvent.change(screen.getByLabelText('공용공간 이름 검색'), { target: { value: keyword } });
    fireEvent.click(screen.getByRole('button', { name: '검색' }));
    await screen.findByRole('option', { name: /공간 1 / });
  }
  fireEvent.click(screen.getByRole('button', { name: '다음 공간 목록' }));
  const choice = screen.getByLabelText('공용공간 선택');
  await waitFor(() => expect(choice).toHaveValue('73'));
  fireEvent.change(choice, { target: { value: '72' } });
  fireEvent.click(screen.getByRole('button', { name: slot.label }));
  fireEvent.change(screen.getByLabelText('날짜'), { target: { value: '2027-01-06' } });
  const time = await screen.findByRole('button', { name: slot.label });
  expect(choice).toHaveValue('72');
  expect(time).toHaveAttribute('aria-pressed', 'false');
  fireEvent.click(time);
  fireEvent.click(screen.getByRole('button', { name: /예약 확정/ }));
  await waitFor(() => expect(reservationApi.createSpaceReservation).toHaveBeenCalledWith(
    expect.objectContaining({ spaceId: 72, srNoPeople: 3, srStartAt: '2027-01-06T08:00' }), expect.any(AbortSignal),
  ));
});

function contractPeriod(contractStart, contractEnd, buildingId = 1) {
  return { buildingId, buildingNm: '건물 ' + buildingId, contractStatus: 'active', contractStart, contractEnd };
}

it('advances an empty timetable to the next covered day at Seoul midnight without changing the space or party', async () => {
  vi.useRealTimers();
  vi.useFakeTimers({ toFake: ['Date', 'setTimeout', 'clearTimeout'] });
  vi.setSystemTime(new Date('2027-01-31T14:59:59Z'));
  contractApi.myContracts.mockResolvedValue([
    contractPeriod('2027-01-01', '2027-01-31'),
    contractPeriod('2027-02-03', '2027-02-28'),
    contractPeriod('2027-01-01', '2027-01-31', 2),
  ]);
  const space = { spaceId: 3, spaceNm: '회의실', availableSlots: [] };
  const slot = { label: '08~10', startAt: '2027-02-03T08:00', endAt: '2027-02-03T10:00' };
  reservationApi.reservableSpaces.mockResolvedValueOnce({ content: [space] })
    .mockResolvedValueOnce({ content: [{ ...space, availableSlots: [slot] }] });
  await act(async () => {
    render(<MemoryRouter><SpaceReservationCreate inlineMode initBuildingId={1} initSpaceId={3} /></MemoryRouter>);
  });
  const day = screen.getByLabelText('날짜');
  expect(day).toHaveValue('2027-01-31');
  expect(screen.getByRole('button', { name: '건물 2' })).toBeVisible();
  fireEvent.change(screen.getByLabelText('이용 인원'), { target: { value: '4' } });
  await act(async () => vi.advanceTimersByTime(1000));
  expect(day).toHaveValue('2027-02-03');
  expect(day).toHaveAttribute('min', '2027-02-03');
  expect(screen.queryByRole('button', { name: '건물 2' })).not.toBeInTheDocument();
  expect(screen.getByLabelText('이용 인원')).toHaveValue(4);
  expect(screen.getByLabelText('공용공간 선택')).toHaveValue('3');
  expect(screen.getByRole('button', { name: slot.label })).toHaveAttribute('aria-pressed', 'false');
  expect(reservationApi.reservableSpaces.mock.calls.map(([query]) => query.date))
    .toEqual(['2027-01-31', '2027-02-03']);
  expect(reservationApi.createSpaceReservation).not.toHaveBeenCalled();
});

it('updates the earliest booking day on tab return without losing a future choice', async () => {
  contractApi.myContracts.mockResolvedValue([contractPeriod('2027-01-01', '2027-01-31')]);
  reservationApi.reservableSpaces.mockResolvedValue({ content: [{ spaceId: 3, spaceNm: '회의실', availableSlots: [] }] });
  render(<MemoryRouter><SpaceReservationCreate inlineMode initBuildingId={1} /></MemoryRouter>);
  const day = screen.getByLabelText('날짜');
  await waitFor(() => expect(day).toBeEnabled());
  fireEvent.change(day, { target: { value: '2027-01-09' } });
  await waitFor(() => expect(screen.getByLabelText('공용공간 선택')).toBeEnabled());
  vi.setSystemTime(new Date('2027-01-05T15:01:00Z'));
  fireEvent(document, new Event('visibilitychange'));
  expect(day).toHaveAttribute('min', '2027-01-06');
  expect(day).toHaveValue('2027-01-09');
  expect(reservationApi.reservableSpaces.mock.calls.map(([query]) => query.date))
    .toEqual(['2027-01-04', '2027-01-09']);
});

it('opens the earliest covered day for each building and restores that default after reset', async () => {
  loadSchedule();
  contractApi.myContracts.mockResolvedValue([
    contractPeriod('2027-02-01', '2027-02-28'),
    contractPeriod('2026-12-01', '2027-01-03'),
    contractPeriod('2027-01-05', '2027-01-07'),
    contractPeriod('2027-01-01', '2027-01-04', 2),
  ]);
  render(<MemoryRouter><SpaceReservationCreate inlineMode initBuildingId={1} initSpaceId={3} /></MemoryRouter>);
  await screen.findByRole('button', { name: '08~10' });
  const day = screen.getByLabelText('날짜');
  expect(day).toHaveValue('2027-01-05');
  expect(day).toHaveAttribute('min', '2027-01-05');
  expect(day).toHaveAttribute('max', '2027-02-28');
  expect(reservationApi.reservableSpaces.mock.calls.map(([query]) => query.date)).toEqual(['2027-01-05']);
  fireEvent.click(screen.getByRole('button', { name: '건물 2' }));
  expect(day).toHaveValue('2027-01-04');
  expect(day).toHaveAttribute('max', '2027-01-04');
  fireEvent.click(screen.getByRole('button', { name: '초기화' }));
  fireEvent.click(screen.getByRole('button', { name: '건물 1' }));
  expect(day).toHaveValue('2027-01-05');
});

it('leaves a manually selected gap visible and lets the tenant jump to the next contract', async () => {
  loadSchedule();
  contractApi.myContracts.mockResolvedValue([
    contractPeriod('2027-01-15', '2027-01-16'),
    contractPeriod('2027-01-01', '2027-01-06'),
    contractPeriod('2027-01-05', '2027-01-09'),
  ]);
  render(<MemoryRouter><SpaceReservationCreate inlineMode initBuildingId={1} /></MemoryRouter>);
  fireEvent.click(await screen.findByRole('button', { name: '08~10' }));
  const day = screen.getByLabelText('날짜');
  fireEvent.change(day, { target: { value: '2027-01-10' } });
  expect(day).toHaveValue('2027-01-10');
  expect(screen.getByRole('button', { name: /예약 확정/ })).toBeDisabled();
  expect(screen.getByRole('button', { name: 'AI 시간 추천' })).toBeDisabled();
  expect(reservationApi.reservableSpaces).toHaveBeenCalledTimes(1);
  fireEvent.click(screen.getByRole('button', { name: '2027-01-15 시간표 보기' }));
  expect(day).toHaveValue('2027-01-15');
  expect(await screen.findByRole('button', { name: '08~10' })).toHaveAttribute('aria-pressed', 'false');
  expect(day).toHaveFocus();
  expect(reservationApi.reservableSpaces.mock.lastCall[0].date).toBe('2027-01-15');
  expect(reservationApi.createSpaceReservation).not.toHaveBeenCalled();
});

it('keeps a dated link intact for server validation and offers a covered date after rejection', async () => {
  const [slot] = loadSchedule();
  contractApi.myContracts.mockResolvedValue([contractPeriod('2027-01-07', '2027-01-09')]);
  reservationApi.reservableSpaces.mockRejectedValueOnce({ status: 403, errorCode: 'SPACE_RSV_403_3' });
  render(<MemoryRouter><SpaceReservationCreate inlineMode initBuildingId={1} initSpaceId={3}
    initStartAt={slot.startAt} initEndAt={slot.endAt} /></MemoryRouter>);
  await screen.findByText(/선택한 이용일에 해당 건물의 활성 계약/);
  expect(screen.getByLabelText('날짜')).toHaveValue('2027-01-05');
  expect(reservationApi.reservableSpaces.mock.lastCall[0].date).toBe('2027-01-05');
  fireEvent.click(screen.getByRole('button', { name: '2027-01-07 시간표 보기' }));
  expect(await screen.findByRole('button', { name: slot.label })).toHaveAttribute('aria-pressed', 'false');
  expect(screen.getByRole('button', { name: /예약 확정/ })).toBeDisabled();
});

it('drops the selected time while refreshing a contract for the same building', async () => {
  const [slot] = loadSchedule();
  const refresh = Promise.withResolvers();
  contractApi.myContracts.mockResolvedValueOnce([contractPeriod('2027-01-05', '2027-01-06')])
    .mockReturnValueOnce(refresh.promise);
  render(<MemoryRouter><SpaceReservationCreate inlineMode initBuildingId={1} initSpaceId={3} /></MemoryRouter>);
  fireEvent.click(await screen.findByRole('button', { name: slot.label }));
  const submit = screen.getByRole('button', { name: /예약 확정/ });
  expect(submit).toBeEnabled();
  fireEvent.click(screen.getByRole('button', { name: '새로고침' }));
  expect(submit).toBeDisabled();
  await act(async () => refresh.resolve([contractPeriod('2027-01-12', '2027-01-31')]));
  expect(screen.getByLabelText('날짜')).toHaveValue('2027-01-12');
  expect(reservationApi.reservableSpaces.mock.lastCall[0].date).toBe('2027-01-12');
  expect(submit).toBeDisabled();
});

it.each([
  ['2027-01-09', '2027-01-09'],
  ['2027-02-30', '2027-01-07'],
])('validates date-only booking links (%s) without preselecting a time', async (requested, expected) => {
  const [slot] = loadSchedule();
  contractApi.myContracts.mockResolvedValue([contractPeriod('2027-01-07', '2027-01-09')]);
  render(<MemoryRouter initialEntries={['/reservations/space/create?buildingId=1&spaceId=3&date=' + requested]}>
    <SpaceReservationCreate />
  </MemoryRouter>);
  expect(await screen.findByRole('button', { name: slot.label })).toHaveAttribute('aria-pressed', 'false');
  expect(screen.getByLabelText('날짜')).toHaveValue(expected);
  expect(reservationApi.reservableSpaces.mock.lastCall[0].date).toBe(expected);
  expect(screen.getByRole('button', { name: /예약 확정/ })).toBeDisabled();
});

it.each(['srNoPeople', 'people'])('checks the party size from a %s link before confirming', async field => {
  const [slot] = loadSchedule();
  reservationApi.reservableSpaces.mockResolvedValue({ content: [{
    buildingId: 1, spaceId: 3, spaceNm: '회의실', spaceCapacity: 2, availableSlots: [slot],
  }] });
  const url = '/reservations/space/create?buildingId=1&spaceId=3&startAt=2027-01-04T23:00Z&endAt=2027-01-05T01:00Z&' + field + '=5';
  render(<MemoryRouter initialEntries={[url]}><SpaceReservationCreate /></MemoryRouter>);
  await screen.findByText(/AI 추천 시간 자동 선택/);
  expect(screen.getByLabelText(/이용 인원/)).toHaveValue(5);
  expect(screen.getByText('최대 2명까지 예약할 수 있습니다.')).toBeVisible();
  expect(screen.getByRole('button', { name: /예약 확정/ })).toBeDisabled();
  expect(reservationApi.createSpaceReservation).not.toHaveBeenCalled();
});

it('keeps the explicit booking day when the linked time falls on a different Seoul day', async () => {
  const [slot] = loadSchedule();
  const url = '/reservations/space/create?buildingId=1&spaceId=3&date=2027-01-06&startAt=2027-01-04T23:00Z&endAt=2027-01-05T01:00Z';
  render(<MemoryRouter initialEntries={[url]}><SpaceReservationCreate /></MemoryRouter>);
  expect(await screen.findByRole('button', { name: slot.label })).toHaveAttribute('aria-pressed', 'false');
  expect(screen.getByLabelText('날짜')).toHaveValue('2027-01-06');
  expect(reservationApi.reservableSpaces.mock.calls.map(([q]) => q.date)).toEqual(['2027-01-06']);
  expect(screen.getByRole('button', { name: /예약 확정/ })).toBeDisabled();
});

it.each(['spaceId=3&spaceId=4', 'spaceId=3&srNoPeople=1&people=7', 'spaceId=3&srNoPeople=0'])(
  'does not preselect a slot from an ambiguous or invalid booking link (%s)', async query => {
    loadSchedule();
    const url = '/reservations/space/create?buildingId=1&startAt=2027-01-05T08:00&endAt=2027-01-05T10:00&' + query;
    render(<MemoryRouter initialEntries={[url]}><SpaceReservationCreate /></MemoryRouter>);
    expect(await screen.findByRole('button', { name: 'A' })).toHaveAttribute('aria-pressed', 'false');
    expect(reservationApi.reservableSpaces).not.toHaveBeenCalled();
    expect(screen.getByRole('button', { name: /예약 확정/ })).toBeDisabled();
  });

it.each(['startAt=2027-01-04T15:00Z', 'endAt=2027-01-05T10:00'])(
  'opens the Seoul date of a legacy one-ended link without selecting a time (%s)', async partial => {
    const [slot] = loadSchedule();
    render(<MemoryRouter initialEntries={['/reservations/space/create?buildingId=1&spaceId=3&' + partial]}>
      <SpaceReservationCreate />
    </MemoryRouter>);
    expect(await screen.findByRole('button', { name: slot.label })).toHaveAttribute('aria-pressed', 'false');
    expect(screen.getByLabelText('날짜')).toHaveValue('2027-01-05');
    expect(reservationApi.reservableSpaces.mock.calls.map(([q]) => q.date)).toEqual(['2027-01-05']);
    expect(screen.getByRole('button', { name: /예약 확정/ })).toBeDisabled();
  });
