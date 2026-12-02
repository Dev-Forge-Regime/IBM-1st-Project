import React from 'react';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { expect, it, vi } from 'vitest';
import SpaceReservationCreate from './SpaceReservationCreate';
import { contractApi } from '../../contract/api/contractApi';
import { reservationApi } from '../api/reservationApi';

vi.mock('../../user/hooks/useAuth', () => ({ useAuth: () => ({ user: {}, loading: false }) }));
vi.mock('../../contract/api/contractApi', () => ({
  contractApi: { myContracts: vi.fn() },
}));
vi.mock('../../../app/layouts/components/Header', () => ({ default: () => null }));
vi.mock('../../../app/layouts/components/Footer', () => ({ default: () => null }));
vi.mock('../api/reservationApi', () => ({
  reservationApi: { reservableSpaces: vi.fn(), createSpaceReservation: vi.fn() },
}));

it.each(['SPACE_RSV_409', 'SPACE_RSV_409_STARTED'])('refreshes stale availability for %s and permits reselection', async errorCode => {
  vi.clearAllMocks();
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
  fireEvent.click(screen.getByRole('button', { name: /예약 확정/ }));
  await waitFor(() => expect(reservationApi.reservableSpaces).toHaveBeenCalledTimes(2));
  await waitFor(() => expect(screen.queryByRole('button', { name: first.label })).not.toBeInTheDocument());
  expect(screen.getByRole('button', { name: /예약 확정/ })).toBeDisabled();
  fireEvent.click(await screen.findByRole('button', { name: second.label }));
  fireEvent.click(screen.getByRole('button', { name: /예약 확정/ }));
  await waitFor(() => expect(onSuccess).toHaveBeenCalledOnce());
  expect(reservationApi.createSpaceReservation.mock.lastCall[0].srStartAt).toBe(second.startAt);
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
  fireEvent.click(await screen.findByRole('button', { name: '10~12' }));
  expect(screen.getByRole('button', { name: /예약 확정/ })).toBeEnabled();
  fireEvent.click(screen.getByRole('button', { name: '새로고침' }));
  await screen.findByText('예약할 수 있는 활성 계약 건물이 없습니다.');
  expect(screen.queryByRole('button', { name: '계약 건물' })).not.toBeInTheDocument();
  expect(screen.getByRole('button', { name: /예약 확정/ })).toBeDisabled();
});
