import React from 'react';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, expect, it, vi } from 'vitest';
import { contractApi } from '../api/contractApi';
import { propertyApi } from '../../property/api/propertyApi';
import ContractApply from './ContractApply';

vi.mock('../../../app/layouts/components/Header', () => ({ default: () => null }));
vi.mock('../../../app/layouts/components/Footer', () => ({ default: () => null }));
vi.mock('../../user/hooks/useAuth', () => ({ useAuth: () => ({ user: { userId: 'applicant' } }) }));
vi.mock('../api/contractApi', () => ({
  contractApi: { myContracts: vi.fn(), createContract: vi.fn() },
}));
vi.mock('../../property/api/propertyApi', () => ({ propertyApi: { getRoomDetail: vi.fn() } }));

afterEach(() => vi.useRealTimers());

async function openForm(instant, contracts = []) {
  vi.useFakeTimers({ toFake: ['Date'] });
  vi.setSystemTime(new Date(instant));
  propertyApi.getRoomDetail.mockResolvedValue({ roomId: 31, rentMin: 2 });
  contractApi.myContracts.mockResolvedValue(contracts);
  render(
    <MemoryRouter initialEntries={['/contracts/apply?roomId=31']}>
      <ContractApply />
    </MemoryRouter>
  );
  const start = await screen.findByLabelText(/계약 시작일/);
  const end = screen.getByLabelText(/계약 종료일/);
  return { start, end };
}

it('uses the new Seoul date at midnight and counts calendar days across DST', async () => {
  const { start, end } = await openForm('2027-03-09T15:00:00Z');
  expect(start).toHaveValue('2027-03-10');
  expect(start.min).toBe('2027-03-10');
  expect(end.min).toBe('2027-03-17');
  await waitFor(() => expect(end).toHaveValue('2027-05-09'));
  fireEvent.click(screen.getByRole('button', { name: /단기/ }));
  expect(end).toHaveValue('2027-04-09');
});

it('rechecks the Seoul date when a form stays open past midnight', async () => {
  const { start } = await openForm('2026-12-31T14:59:59Z');
  expect(start).toHaveValue('2026-12-31');
  vi.setSystemTime(new Date('2026-12-31T15:00:00Z'));
  fireEvent.submit(start.form);
  expect(screen.getByText(/계약 시작일은 오늘 이후/)).toBeInTheDocument();
  expect(start.min).toBe('2027-01-01');
  expect(contractApi.createContract).not.toHaveBeenCalled();
});

it('treats both ends of an existing contract as occupied, allowing the next day', async () => {
  const { start, end } = await openForm('2028-01-01T10:00:00Z', [
    { roomId: 31, contractStatus: 'approved', contractStart: '2028-02-01', contractEnd: '2028-02-29' },
  ]);
  fireEvent.change(end, { target: { value: '2028-02-01' } });
  fireEvent.submit(start.form);
  expect(screen.getByText(/선택한 기간이 이미/)).toBeInTheDocument();
  fireEvent.change(start, { target: { value: '2028-02-29' } });
  fireEvent.submit(start.form);
  expect(screen.getByText(/선택한 기간이 이미/)).toBeInTheDocument();
  fireEvent.change(start, { target: { value: '2028-03-01' } });
  fireEvent.change(end, { target: { value: '2028-03-07' } });
  fireEvent.submit(start.form);
  expect(screen.getByText(/최소 7일 이후/)).toBeInTheDocument();
  fireEvent.change(end, { target: { value: '2028-03-08' } });
  fireEvent.submit(start.form);
  expect(screen.getByText(/납부일을 입력해주세요/)).toBeInTheDocument();
});
