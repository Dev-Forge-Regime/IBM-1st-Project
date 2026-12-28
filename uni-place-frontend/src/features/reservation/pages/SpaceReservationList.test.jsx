import React from 'react';
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { reservationApi } from '../api/reservationApi';
import * as calendarFiles from '../utils/spaceCalendar';
import SpaceReservationList from './SpaceReservationList';

vi.mock('../api/reservationApi', () => ({
  reservationApi: { mySpaceReservations: vi.fn(), cancelSpaceReservation: vi.fn() },
}));
vi.mock('../../../app/layouts/components/Header', () => ({ default: () => null }));
vi.mock('../../../app/layouts/components/Footer', () => ({ default: () => null }));

beforeEach(() => vi.resetAllMocks());
afterEach(() => vi.restoreAllMocks());

const entry = (reservationId, spaceNm, srSt) => ({ reservationId, spaceNm, srSt });
const page = (content, totalPages = 1) => ({ content, totalPages });

function openList() {
  render(<MemoryRouter><SpaceReservationList inlineMode /></MemoryRouter>);
}

it('returns to page one on filter changes and discards a delayed response from the old page', async () => {
  let resolveOldPage;
  const oldPage = new Promise(resolve => { resolveOldPage = resolve; });
  reservationApi.mySpaceReservations
    .mockResolvedValueOnce(page([entry(3, '첫 페이지', 'ended')], 2))
    .mockReturnValueOnce(oldPage)
    .mockResolvedValueOnce(page([entry(1, '찾은 예약', 'confirmed')]));
  openList();

  await screen.findByText('첫 페이지');
  fireEvent.click(screen.getByRole('button', { name: '다음', exact: true }));
  const oldSignal = reservationApi.mySpaceReservations.mock.lastCall[1];
  expect(reservationApi.mySpaceReservations).toHaveBeenLastCalledWith(expect.objectContaining({ page: 2 }), oldSignal);
  fireEvent.click(screen.getByRole('button', { name: '확정', exact: true }));
  expect(oldSignal.aborted).toBe(true);
  expect(reservationApi.mySpaceReservations).toHaveBeenLastCalledWith(
    expect.objectContaining({ page: 1, status: 'confirmed' }), expect.any(AbortSignal),
  );
  expect(await screen.findByText('찾은 예약')).toBeInTheDocument();
  await act(async () => resolveOldPage(page([entry(2, '이전 요청 결과', 'ended')], 2)));
  expect(screen.queryByText('이전 요청 결과')).not.toBeInTheDocument();
});

it('shows a fetch failure separately from an empty reservation list and allows a refresh', async () => {
  reservationApi.mySpaceReservations.mockRejectedValueOnce(new Error('조회가 지연되었습니다.'))
    .mockResolvedValueOnce(page([]));
  openList();
  expect(await screen.findByRole('alert')).toHaveTextContent('조회가 지연되었습니다.');
  expect(screen.queryByText('예약 내역이 없습니다.')).not.toBeInTheDocument();

  fireEvent.click(screen.getByRole('button', { name: '새로고침' }));
  expect(await screen.findByText('예약 내역이 없습니다.')).toBeInTheDocument();
  expect(screen.queryByRole('alert')).not.toBeInTheDocument();
});

it('identifies the correct cancellation in a list and returns focus to its updated card', async () => {
  const first = entry(45, '회의실', 'confirmed');
  const second = { ...entry(41, '회의실', 'requested'), srStartAt: '2027-01-05T10:00', srEndAt: '2027-01-05T12:00' };
  const confirm = vi.spyOn(window, 'confirm').mockReturnValueOnce(false).mockReturnValueOnce(true);
  vi.spyOn(window, 'alert').mockImplementation(() => {});
  reservationApi.mySpaceReservations.mockResolvedValueOnce(page([first, second]))
    .mockResolvedValueOnce(page([first, { ...second, srSt: 'cancelled' }]));
  reservationApi.cancelSpaceReservation.mockResolvedValue({ srSt: 'cancelled' });
  openList();

  const [, cancel] = await screen.findAllByRole('button', { name: '예약 취소' });
  expect(cancel).toHaveAccessibleDescription(/회의실.*2027-01-05 10:00 ~ 12:00.*#41/);
  cancel.focus();
  fireEvent.click(cancel);
  expect(confirm).toHaveBeenCalledWith(expect.stringContaining('회의실 · 예약 #41\n2027-01-05 10:00 ~ 12:00'));
  expect(reservationApi.cancelSpaceReservation).not.toHaveBeenCalled();
  expect(cancel).toHaveFocus();
  fireEvent.click(cancel);
  expect(await screen.findByRole('group', { name: /취소됨.*#41/ })).toHaveFocus();
  expect(reservationApi.cancelSpaceReservation).toHaveBeenCalledExactlyOnceWith(41);
});

it('moves to the last remaining page when cancellation removes the final filtered row', async () => {
  const earlier = entry(2, '남은 예약', 'confirmed');
  const closing = entry(1, '마지막 페이지 예약', 'confirmed');
  vi.spyOn(window, 'confirm').mockReturnValue(true);
  vi.spyOn(window, 'alert').mockImplementation(() => {});
  reservationApi.mySpaceReservations
    .mockResolvedValueOnce(page([]))
    .mockResolvedValueOnce(page([earlier], 2))
    .mockResolvedValueOnce(page([closing], 2))
    .mockResolvedValueOnce(page([], 1))
    .mockResolvedValueOnce(page([earlier]));
  reservationApi.cancelSpaceReservation.mockResolvedValue({ srSt: 'cancelled' });
  openList();

  await screen.findByText('예약 내역이 없습니다.');
  fireEvent.click(screen.getByRole('button', { name: '확정', exact: true }));
  await screen.findByText('남은 예약');
  fireEvent.click(screen.getByRole('button', { name: '다음', exact: true }));
  await screen.findByText('마지막 페이지 예약');
  fireEvent.click(screen.getByRole('button', { name: '예약 취소' }));
  expect(await screen.findByText('남은 예약')).toBeInTheDocument();
  expect(screen.getByRole('button', { name: '확정', exact: true })).toHaveFocus();
  expect(screen.getByText('1페이지', { exact: true })).toBeInTheDocument();
  expect(reservationApi.cancelSpaceReservation).toHaveBeenCalledExactlyOnceWith(closing.reservationId);
  expect(reservationApi.mySpaceReservations).toHaveBeenLastCalledWith(
    expect.objectContaining({ page: 1, status: 'confirmed' }), expect.any(AbortSignal),
  );
});

it('offers a calendar file for upcoming bookings only, with Seoul time and a sync notice', async () => {
  const startAt = '2099-01-04T23:00:00Z';
  const endAt = '2099-01-05T01:00:00Z';
  const upcoming = { ...entry(11, '연습실', 'confirmed'), srStartAt: startAt, srEndAt: endAt };
  reservationApi.mySpaceReservations.mockResolvedValue(page([
    upcoming,
    { id: 12, status: 'requested', spaceNm: '회의실', startAt, endAt },
    { ...upcoming, reservationId: 13, srSt: 'cancelled' },
    { ...upcoming, reservationId: 14, srSt: 'ended' },
    { ...upcoming, reservationId: 15, srSt: 'unknown' },
    { ...upcoming, reservationId: 16, srStartAt: endAt },
    { ...upcoming, reservationId: 17, srEndAt: 'invalid' },
    { ...upcoming, reservationId: 18, srStartAt: '2020-01-05T08:00', srEndAt: '2020-01-05T10:00' },
  ]));
  openList();
  const actions = await screen.findAllByRole('button', { name: '캘린더에 저장' });
  expect(actions).toHaveLength(2);
  expect(actions[0]).toHaveAccessibleDescription(/연습실.*2099-01-05 08:00 ~ 10:00.*#11/);
  expect(actions[1]).toHaveAccessibleDescription(/회의실.*대기.*#12/);
  expect(screen.getByText(/자동으로 반영되지 않습니다/)).toBeVisible();
});

it('disables calendar export while cancelling and removes it on completion', async () => {
  const booking = { ...entry(21, '연습실', 'confirmed'), srStartAt: '2099-02-01T08:00', srEndAt: '2099-02-01T10:00' };
  const cancelled = { ...booking, srSt: 'cancelled' };
  const response = Promise.withResolvers();
  vi.spyOn(window, 'confirm').mockReturnValue(true);
  vi.spyOn(window, 'alert').mockImplementation(() => {});
  reservationApi.mySpaceReservations.mockResolvedValueOnce(page([booking])).mockResolvedValue(page([cancelled]));
  reservationApi.cancelSpaceReservation.mockReturnValueOnce(response.promise);
  openList();
  const save = await screen.findByRole('button', { name: '캘린더에 저장' });
  fireEvent.click(screen.getByRole('button', { name: '예약 취소' }));
  expect(save).toBeDisabled();
  await act(async () => response.resolve(cancelled));
  await screen.findByText('취소됨');
  expect(screen.queryByRole('button', { name: '캘린더에 저장' })).toBeNull();
});

it('rechecks the start time before download when a background tab wakes up', async () => {
  vi.useFakeTimers({ toFake: ['Date'] });
  try {
    vi.setSystemTime(new Date('2099-01-04T22:59:59Z'));
    reservationApi.mySpaceReservations.mockResolvedValue(page([{
      ...entry(31, '회의실', 'requested'), srStartAt: '2099-01-05T08:00', srEndAt: '2099-01-05T10:00',
    }]));
    openList();
    const save = await screen.findByRole('button', { name: '캘린더에 저장' });
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {});
    save.focus();
    vi.setSystemTime(new Date('2099-01-04T23:00:00Z'));
    fireEvent.click(save);
    expect(click).not.toHaveBeenCalled();
    expect(save).not.toBeInTheDocument();
    expect(screen.getByRole('group', { name: /회의실.*#31/ })).toHaveFocus();
  } finally {
    vi.useRealTimers();
  }
});

it('releases the file URL and lets the tenant retry a failed download', async () => {
  reservationApi.mySpaceReservations.mockResolvedValue(page([{
    ...entry(41, '연습실', 'confirmed'), srStartAt: '2099-01-05T08:00', srEndAt: '2099-01-05T10:00',
  }]));
  openList();
  const save = await screen.findByRole('button', { name: '캘린더에 저장' });
  const createObjectURL = vi.fn().mockReturnValueOnce('blob:first').mockReturnValueOnce('blob:retry');
  const revokeObjectURL = vi.fn();
  vi.stubGlobal('URL', Object.assign(class extends URL {}, { createObjectURL, revokeObjectURL }));
  vi.spyOn(HTMLAnchorElement.prototype, 'click')
    .mockImplementationOnce(() => { throw new Error('Download failed'); })
    .mockImplementationOnce(() => {});
  vi.useFakeTimers();
  try {
    await act(async () => fireEvent.click(save));
    expect(screen.getByRole('alert')).toHaveTextContent('캘린더 파일을 저장하지 못했습니다');
    expect(document.querySelector('a[download]')).toBeNull();
    await act(async () => fireEvent.click(save));
    expect(screen.queryByRole('alert')).toBeNull();
    expect(document.querySelector('a[download]')).toBeNull();
    vi.advanceTimersByTime(1000);
    expect(revokeObjectURL.mock.calls).toEqual([['blob:first'], ['blob:retry']]);
  } finally {
    vi.useRealTimers();
    vi.unstubAllGlobals();
  }
});

it('keeps older reservations with seconds visible in the list and cancellation dialog', async () => {
  const confirm = vi.spyOn(window, 'confirm').mockReturnValue(false);
  reservationApi.mySpaceReservations.mockResolvedValue(page([{
    ...entry(52, '휴게실', 'confirmed'), srStartAt: '2099-01-04T23:00:30Z', srEndAt: '2099-01-05T10:00:30',
  }]));
  openList();
  await screen.findByText('2099-01-05 08:00 ~ 10:00');
  fireEvent.click(screen.getByRole('button', { name: '예약 취소' }));
  expect(confirm).toHaveBeenCalledWith(expect.stringContaining('2099-01-05 08:00 ~ 10:00'));
});

const upcoming = {
  ...entry(71, '다목적실', 'requested'),
  srStartAt: '2099-01-05T08:00', srEndAt: '2099-01-05T10:00',
};
const confirmed = { ...upcoming, srSt: 'confirmed' };

function startCheck() {
  const pending = Promise.withResolvers();
  const download = vi.spyOn(calendarFiles, 'downloadSpaceCalendar').mockImplementation(() => {});
  reservationApi.mySpaceReservations.mockResolvedValueOnce(page([upcoming])).mockReturnValueOnce(pending.promise);
  openList();
  return { pending, download };
}

it('checks the current page and exports only the selected booking with its latest status', async () => {
  const { pending, download } = startCheck();
  const save = await screen.findByRole('button', { name: '캘린더에 저장' });
  fireEvent.click(save);
  fireEvent.click(save);
  expect(reservationApi.mySpaceReservations).toHaveBeenCalledTimes(2);
  expect(save).toHaveAttribute('aria-busy', 'true');
  expect(download).not.toHaveBeenCalled();
  await act(async () => pending.resolve(page([
    { ...upcoming, reservationId: 72 }, { ...confirmed, buildingNm: '새 이름' },
  ])));
  expect(download).toHaveBeenCalledExactlyOnceWith(
    expect.objectContaining({ id: 71, tentative: false, building: '새 이름' }), expect.any(Number),
  );
  expect(screen.getByRole('group', { name: /확정.*#71/ })).toBeInTheDocument();
});

it.each([
  ['cancelled', [{ ...upcoming, srSt: 'cancelled' }]],
  ['ended', [{ ...upcoming, srSt: 'ended' }]],
  ['moved to another page', [{ ...confirmed, reservationId: 72 }]],
  ['missing', []],
])('does not save the old calendar when a reservation is %s', async (_, items) => {
  const { pending, download } = startCheck();
  fireEvent.click(await screen.findByRole('button', { name: '캘린더에 저장' }));
  await act(async () => pending.resolve(page(items)));
  expect(download).not.toHaveBeenCalled();
  expect(screen.getByRole('alert')).toHaveTextContent(/저장하지 않았습니다/);
  expect(screen.queryByRole('group', { name: /대기.*#71/ })).not.toBeInTheDocument();
});

it('rechecks the clock after a slow response crosses the start time', async () => {
  vi.useFakeTimers({ toFake: ['Date'] });
  try {
    vi.setSystemTime(new Date('2099-01-04T22:59:59Z'));
    const { pending, download } = startCheck();
    fireEvent.click(await screen.findByRole('button', { name: '캘린더에 저장' }));
    vi.setSystemTime(new Date('2099-01-04T23:00:00Z'));
    await act(async () => pending.resolve(page([confirmed])));
    expect(download).not.toHaveBeenCalled();
    expect(screen.queryByRole('button', { name: '캘린더에 저장' })).toBeNull();
  } finally {
    vi.useRealTimers();
  }
});

it('keeps the list on a failed check and allows a retry without saving stale data', async () => {
  const { pending, download } = startCheck();
  const save = await screen.findByRole('button', { name: '캘린더에 저장' });
  fireEvent.click(save);
  await act(async () => pending.reject(new Error('offline')));
  expect(download).not.toHaveBeenCalled();
  expect(screen.getByRole('alert')).toHaveTextContent(/예약 상태를 확인하지 못했습니다/);
  expect(save).toBeEnabled();
  reservationApi.mySpaceReservations.mockResolvedValueOnce(page([confirmed]));
  await act(async () => fireEvent.click(save));
  expect(download).toHaveBeenCalledTimes(1);
  expect(screen.queryByRole('alert')).toBeNull();
});

it.each(['확정', '새로고침', '예약 취소'])('discards a pending export after %s', async action => {
  const { pending, download } = startCheck();
  vi.spyOn(window, 'confirm').mockReturnValue(true);
  vi.spyOn(window, 'alert').mockImplementation(() => {});
  reservationApi.cancelSpaceReservation.mockResolvedValueOnce({ ...upcoming, srSt: 'cancelled' });
  fireEvent.click(await screen.findByRole('button', { name: '캘린더에 저장' }));
  const signal = reservationApi.mySpaceReservations.mock.lastCall[1];
  reservationApi.mySpaceReservations.mockResolvedValueOnce(page([]));
  fireEvent.click(screen.getByRole('button', { name: action }));
  await screen.findByText('예약 내역이 없습니다.');
  expect(signal.aborted).toBe(true);
  await act(async () => pending.resolve(page([confirmed])));
  expect(download).not.toHaveBeenCalled();
  expect(screen.queryByText('다목적실')).toBeNull();
});

it('updates visible bookings on return to the tab without starting a download', async () => {
  const { pending, download } = startCheck();
  const visibility = vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('hidden');
  await screen.findByRole('group', { name: /대기.*#71/ });
  fireEvent(document, new Event('visibilitychange'));
  expect(reservationApi.mySpaceReservations).toHaveBeenCalledTimes(1);
  visibility.mockReturnValue('visible');
  fireEvent(document, new Event('visibilitychange'));
  expect(reservationApi.mySpaceReservations).toHaveBeenCalledTimes(2);
  await act(async () => pending.resolve(page([confirmed])));
  expect(screen.getByRole('group', { name: /확정.*#71/ })).toBeVisible();
  expect(download).not.toHaveBeenCalled();
});

it('never exports a response after leaving the page', async () => {
  const { pending, download } = startCheck();
  fireEvent.click(await screen.findByRole('button', { name: '캘린더에 저장' }));
  const signal = reservationApi.mySpaceReservations.mock.lastCall[1];
  cleanup();
  expect(signal.aborted).toBe(true);
  await act(async () => pending.resolve(page([confirmed])));
  expect(download).not.toHaveBeenCalled();
});

it('warns on a failed tab refresh and keeps the last result until a retry', async () => {
  const { pending, download } = startCheck();
  await screen.findByRole('group', { name: /대기.*#71/ });
  fireEvent(document, new Event('visibilitychange'));
  await act(async () => pending.reject(new Error('offline')));
  expect(screen.getByRole('status')).toHaveTextContent('예약 내역을 갱신하지 못했습니다');
  expect(screen.getByRole('group', { name: /대기.*#71/ })).toBeVisible();
  reservationApi.mySpaceReservations.mockResolvedValueOnce(page([confirmed]));
  fireEvent(document, new Event('visibilitychange'));
  await screen.findByRole('group', { name: /확정.*#71/ });
  expect(screen.queryByRole('status')).toBeNull();
  expect(download).not.toHaveBeenCalled();
});

it.each([401, 403])('clears private rows if the server denies a refresh with %i', async status => {
  const { pending, download } = startCheck();
  fireEvent.click(await screen.findByRole('button', { name: '캘린더에 저장' }));
  await act(async () => pending.reject(Object.assign(new Error('denied'), { status })));
  expect(download).not.toHaveBeenCalled();
  expect(screen.queryByText('다목적실')).toBeNull();
  expect(screen.getByRole('alert')).toHaveTextContent(/예약 내역에 접근할 수 없습니다/);
});

it('lets an explicit export supersede an older tab refresh', async () => {
  const { pending, download } = startCheck();
  const save = await screen.findByRole('button', { name: '캘린더에 저장' });
  fireEvent(document, new Event('visibilitychange'));
  const signal = reservationApi.mySpaceReservations.mock.lastCall[1];
  reservationApi.mySpaceReservations.mockResolvedValueOnce(page([confirmed]));
  await act(async () => fireEvent.click(save));
  expect(signal.aborted).toBe(true);
  await act(async () => pending.resolve(page([upcoming])));
  expect(screen.getByRole('group', { name: /확정.*#71/ })).toBeVisible();
  expect(download).toHaveBeenCalledTimes(1);
});

it('saves only the visible upcoming reservations in one file after a single refresh', async () => {
  const download = vi.spyOn(calendarFiles, 'downloadSpaceCalendar').mockImplementation(() => {});
  const next = { ...confirmed, reservationId: 83, srStartAt: '2099-02-08T08:00', srEndAt: '2099-02-08T10:00' };
  const other = { ...upcoming, reservationId: 84 };
  reservationApi.mySpaceReservations
    .mockResolvedValueOnce(page([
      next, { ...other, srSt: 'cancelled' }, upcoming,
      { ...confirmed, reservationId: 85, srStartAt: '2020-01-01T08:00', srEndAt: '2020-01-01T10:00' },
    ], 3))
    .mockResolvedValueOnce(page([other, confirmed, next], 3));
  openList();
  const save = await screen.findByRole('button', { name: '이 페이지 예약 2건 저장' });
  await act(async () => fireEvent.click(save));
  expect(reservationApi.mySpaceReservations).toHaveBeenCalledTimes(2);
  expect(download).toHaveBeenCalledExactlyOnceWith([
    expect.objectContaining({ id: 71, tentative: false }),
    expect.objectContaining({ id: 83, tentative: false }),
  ], expect.any(Number));
});

it('does not silently export an incomplete batch after another reservation is cancelled', async () => {
  const download = vi.spyOn(calendarFiles, 'downloadSpaceCalendar').mockImplementation(() => {});
  const other = { ...upcoming, reservationId: 84 };
  reservationApi.mySpaceReservations
    .mockResolvedValueOnce(page([confirmed, other]))
    .mockResolvedValueOnce(page([confirmed, { ...other, srSt: 'cancelled' }]));
  openList();
  const save = await screen.findByRole('button', { name: '이 페이지 예약 2건 저장' });
  save.focus();
  await act(async () => fireEvent.click(save));
  expect(download).not.toHaveBeenCalled();
  expect(screen.getByRole('alert')).toHaveTextContent(/저장하지 않았습니다/);
  expect(save).not.toBeInTheDocument();
  expect(screen.getByRole('button', { name: '캘린더에 저장' })).toBeVisible();
  expect(document.activeElement).not.toBe(document.body);
});

it('keeps other exports paused until a cancellation finishes refreshing the list', async () => {
  const other = { ...confirmed, reservationId: 72 };
  const cancelled = { ...upcoming, srSt: 'cancelled' };
  const pending = Promise.withResolvers();
  vi.spyOn(window, 'confirm').mockReturnValue(true);
  vi.spyOn(window, 'alert').mockImplementation(() => {});
  reservationApi.mySpaceReservations.mockResolvedValueOnce(page([upcoming, other]))
    .mockResolvedValue(page([cancelled, other]));
  reservationApi.cancelSpaceReservation.mockReturnValueOnce(pending.promise);
  openList();
  const save = await screen.findAllByRole('button', { name: '캘린더에 저장' });
  fireEvent.click(screen.getAllByRole('button', { name: '예약 취소' })[0]);
  expect(screen.getByRole('button', { name: '이 페이지 예약 2건 저장' })).toBeDisabled();
  expect(save[1]).toBeDisabled();
  fireEvent.click(save[1]);
  expect(reservationApi.mySpaceReservations).toHaveBeenCalledTimes(1);
  await act(async () => pending.resolve(cancelled));
  await screen.findByText('취소됨');
  expect(screen.getByRole('button', { name: '캘린더에 저장' })).toBeEnabled();
});

it('reuses only the building, space and party size, even for older and cancelled entries', async () => {
  const create = vi.fn();
  reservationApi.mySpaceReservations.mockResolvedValue(page([
    { ...upcoming, buildingId: 2, spaceId: 81, srNoPeople: 3, userId: 'tenant', idempotencyKey: 'old' },
    { ...entry(73, '회의실', 'cancelled'), buildingId: 1, spaceId: 3, srNoPeople: 2 },
    { id: 74, spaceNm: '휴게실', status: 'ended', buildingId: 2, spaceId: 4, noPeople: 1 },
    { ...entry(75, '누락', 'confirmed'), spaceId: 1, srNoPeople: 2 },
    { ...entry(76, '손상', 'ended'), buildingId: 1, spaceId: 0, srNoPeople: 2 },
  ]));
  render(<MemoryRouter><SpaceReservationList inlineMode onGoCreate={create} /></MemoryRouter>);
  const buttons = await screen.findAllByRole('button', { name: '다시 예약' });
  expect(buttons).toHaveLength(3);
  expect(buttons[1]).toHaveAccessibleDescription(/회의실.*취소됨.*#73/);
  buttons.forEach(button => fireEvent.click(button));
  expect(create.mock.calls).toEqual([
    [{ buildingId: 2, spaceId: 81, people: 3 }],
    [{ buildingId: 1, spaceId: 3, people: 2 }],
    [{ buildingId: 2, spaceId: 4, people: 1 }],
  ]);
  expect(reservationApi.cancelSpaceReservation).not.toHaveBeenCalled();
});
