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
vi.mock('../../property/api/propertyApi', () => ({ propertyApi: { getRoomDetail: vi.fn() } }));

afterEach(() => {
  vi.useRealTimers();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

function renderApplication(instant, contracts, room) {
  vi.useFakeTimers({ toFake: ['Date'] });
  vi.setSystemTime(new Date(instant));
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue({ status: 204 }));
  propertyApi.getRoomDetail.mockResolvedValue(room);
  vi.spyOn(contractApi, 'myContracts').mockResolvedValue(contracts);
  render(
    <MemoryRouter initialEntries={['/contracts/apply?roomId=31']}>
      <ContractApply />
    </MemoryRouter>
  );
}

async function openForm(instant, contracts = [], room = {}) {
  renderApplication(instant, contracts, { roomId: 31, rentMin: 2, rentType: 'monthly_rent', ...room });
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
  expect(screen.queryByRole('button', { name: /단기/ })).not.toBeInTheDocument();
});

it.each([
  ['stay', '단기 체류 계약', '2027-04-09', 150000, '150,000원'],
  ['monthly_rent', '월세 계약', '2027-05-09', 0, '0원'],
])('submits the room’s %s type in the signed form without overriding its deposit', async (
  rentType, title, endDate, deposit, displayedDeposit
) => {
  const { start, end } = await openForm('2027-03-09T15:00:00Z', [], { rentType, deposit });
  await waitFor(() => expect(end).toHaveValue(endDate));
  expect(screen.getByText(title)).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: /월세|단기/ })).not.toBeInTheDocument();
  expect(screen.getByText(displayedDeposit)).toBeInTheDocument();

  for (const [name, value] of Object.entries({
    paymentDay: '15', lessorNm: '테스트', lessorTel: '010-0000-0000',
    lessorAddr: '테스트 주소', lessorRrn: '000000-0000000',
  })) {
    fireEvent.change(start.form.elements.namedItem(name), { target: { value } });
  }
  fireEvent.change(screen.getByLabelText(/서명 이미지 첨부/), {
    target: { files: [new File(['test'], 'sign.png', { type: 'image/png' })] },
  });
  fireEvent.click(screen.getByLabelText('전체 동의'));
  fireEvent.click(screen.getByRole('button', { name: /계약 신청하기/ }));
  expect(await screen.findByText(/계약 신청이 완료/)).toBeInTheDocument();
  expect(fetch).toHaveBeenCalledOnce();
  const [url, { body }] = fetch.mock.calls[0];
  expect(url).toBe('/api/contracts');
  expect(body).toBeInstanceOf(FormData);
  expect(body.get('roomId')).toBe('31');
  expect(body.get('rentType')).toBe(rentType);
  expect(body.get('signFile').name).toBe('sign.png');
  expect(body.has('deposit')).toBe(false);
});

it('keeps the suggested end date in February and checks the first rent deadline', async () => {
  const { start, end } = await openForm('2028-01-31T00:00:00Z', [], { rentMin: 1, rentPrice: 70000 });
  await waitFor(() => expect(end).toHaveValue('2028-02-28'));
  fireEvent.change(start, { target: { value: '2028-02-15' } });
  fireEvent.change(end, { target: { value: '2028-02-28' } });
  fireEvent.change(screen.getByLabelText(/월 납부일/), { target: { value: '31' } });
  fireEvent.submit(start.form);
  expect(screen.getByText(/계약 기간 안에 월세 납부일이 없습니다/)).toBeVisible();
  fireEvent.change(end, { target: { value: '2028-02-29' } });
  fireEvent.submit(start.form);
  expect(screen.queryByText(/계약 기간 안에 월세 납부일이 없습니다/)).toBeNull();
  expect(fetch).not.toHaveBeenCalled();
});

it('shows an unknown deposit separately from a zero deposit', async () => {
  await openForm('2027-03-09T15:00:00Z', [], {
    rentType: 'stay',
    rentalCosts: { currency: 'KRW', rent: 100000, managementFee: 20000, refundableDeposit: null },
  });
  expect(screen.getByText('미정')).toBeInTheDocument();
  expect(screen.queryByText('0원')).not.toBeInTheDocument();
});

it.each([
  null,
  { roomId: 31 },
  { roomId: 31, rentType: 'unknown' },
  { roomId: 32, rentType: 'stay' },
])('does not offer a contract without a verified room and type (%j)', async (room) => {
  renderApplication('2027-03-09T15:00:00Z', [], room);
  expect(await screen.findByText(/계약 유형을 확인할 수 없습니다/)).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: /계약 신청하기/ })).not.toBeInTheDocument();
  expect(fetch).not.toHaveBeenCalled();
});

it('rechecks the Seoul date when a form stays open past midnight', async () => {
  const { start } = await openForm('2026-12-31T14:59:59Z');
  expect(start).toHaveValue('2026-12-31');
  vi.setSystemTime(new Date('2026-12-31T15:00:00Z'));
  fireEvent.submit(start.form);
  expect(screen.getByText(/계약 시작일은 오늘 이후/)).toBeInTheDocument();
  expect(start.min).toBe('2027-01-01');
  expect(fetch).not.toHaveBeenCalled();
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
