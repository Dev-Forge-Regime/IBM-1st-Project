import React from 'react';
import { fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, expect, it, vi } from 'vitest';
import { propertyApi } from '../../property/api/propertyApi';
import { reservationApi } from '../api/reservationApi';
import TourReservationCreate from './TourReservationCreate';

vi.mock('../../property/api/propertyApi', () => ({ propertyApi: { getBuildings: vi.fn() } }));
vi.mock('../api/reservationApi', () => ({
  reservationApi: {
    reservableRooms: vi.fn(),
    reservableTourSlots: vi.fn(),
    createTourReservation: vi.fn(),
  },
}));
vi.mock('../../../app/layouts/components/Header', () => ({ default: () => null }));
vi.mock('../../../app/layouts/components/Footer', () => ({ default: () => null }));

afterEach(() => vi.useRealTimers());

it('uses the Seoul date and refreshes the standalone form after the selected tour starts', async () => {
  vi.useFakeTimers({ toFake: ['Date'] });
  vi.setSystemTime(new Date('2026-12-04T15:01:00Z'));
  const first = { label: '09:00~10:00', startAt: '2026-12-05T09:00:00', endAt: '2026-12-05T10:00:00' };
  const next = { label: '10:00~11:00', startAt: '2026-12-05T10:00:00', endAt: '2026-12-05T11:00:00' };
  propertyApi.getBuildings.mockResolvedValue({ content: [{ buildingId: 1, buildingNm: '테스트 건물' }] });
  reservationApi.reservableRooms.mockResolvedValue({ content: [{ roomId: 2, roomNo: 101 }] });
  reservationApi.reservableTourSlots
    .mockResolvedValueOnce({ availableSlots: [first, next] })
    .mockResolvedValueOnce({ availableSlots: [next] });
  reservationApi.createTourReservation.mockRejectedValueOnce({ errorCode: 'TOUR_RSV_409_STARTED', status: 409 });
  const { container } = render(<MemoryRouter><TourReservationCreate initialBuildingId={1} /></MemoryRouter>);
  const date = container.querySelector('input[type="date"]');
  expect(date).toHaveValue('2026-12-05');
  expect(date).toHaveAttribute('min', '2026-12-05');
  fireEvent.click(await screen.findByRole('button', { name: first.label }));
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
