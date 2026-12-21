import React from 'react';
import { fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { expect, it, vi } from 'vitest';
import { contractApi } from '../api/contractApi';
import { propertyApi } from '../../property/api/propertyApi';
import MyContractView from './MyContractView';

vi.mock('../api/contractApi', () => ({
  contractApi: { myContracts: vi.fn(), renewalRecommendations: vi.fn() },
}));
vi.mock('../../property/api/propertyApi', () => ({ propertyApi: { getRoomDetail: vi.fn() } }));

it.each([
  ['stay', 'monthly_rent', '단기', /청구 내역 확인 및 결제/],
  ['monthly_rent', 'stay', '월세', /월세 결제/],
  [undefined, 'stay', '단기', /청구 내역 확인 및 결제/],
  [undefined, 'monthly_rent', '월세', /월세 결제/],
])('prefers the contract type %s over the current room type %s', async (
  rentType, roomType, label, paymentLabel
) => {
  contractApi.myContracts.mockResolvedValue([
    { contractId: 13, contractStatus: 'active', roomId: 31, rentType, deposit: 0 },
  ]);
  propertyApi.getRoomDetail.mockResolvedValue({ rentType: roomType, deposit: 100000 });
  render(<MemoryRouter><MyContractView /></MemoryRouter>);
  expect(await screen.findByText(label)).toBeInTheDocument();
  expect(screen.getByText(/보증금 0원/)).toBeInTheDocument();
  expect(screen.getByRole('button', { name: paymentLabel })).toBeEnabled();
});

it('keeps an unspecified contract deposit separate from the current room deposit', async () => {
  contractApi.myContracts.mockResolvedValue([
    { contractId: 13, contractStatus: 'ended', roomId: 31, rentType: 'stay', deposit: null },
  ]);
  propertyApi.getRoomDetail.mockResolvedValue({ rentType: 'monthly_rent', deposit: 100000 });
  render(<MemoryRouter><MyContractView /></MemoryRouter>);
  expect(await screen.findByText(/보증금 미정/)).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: /결제/ })).not.toBeInTheDocument();
});

it('preserves contract terms when the room is no longer available', async () => {
  contractApi.myContracts.mockResolvedValue([
    { contractId: 13, contractStatus: 'active', roomId: 31, rentType: 'stay', deposit: 150000 },
  ]);
  propertyApi.getRoomDetail.mockRejectedValueOnce(new Error('방 조회 실패'));
  render(<MemoryRouter><MyContractView /></MemoryRouter>);
  expect(await screen.findByText('단기')).toBeInTheDocument();
  expect(screen.getByText(/보증금 150,000원/)).toBeInTheDocument();
  expect(screen.getByRole('button', { name: /청구 내역 확인 및 결제/ })).toBeEnabled();
});

it('keeps payment access without assigning a type to an older contract with no room data', async () => {
  contractApi.myContracts.mockResolvedValue([
    { contractId: 13, contractStatus: 'active', roomId: 31 },
  ]);
  propertyApi.getRoomDetail.mockResolvedValue(null);
  render(<MemoryRouter><MyContractView /></MemoryRouter>);
  expect(await screen.findByText('계약 유형 미확인')).toBeInTheDocument();
  expect(screen.getByText(/보증금 미정/)).toBeInTheDocument();
  expect(screen.getByRole('button', { name: /청구 내역 확인 및 결제/ })).toBeEnabled();
});

it('retries renewal recommendations for the active contract and links each result', async () => {
  contractApi.myContracts.mockResolvedValue([
    { contractId: 13, contractStatus: 'active', roomId: 31, buildingNm: '현재 건물' },
    { contractId: 12, contractStatus: 'ended', roomId: 30, buildingNm: '이전 건물' },
  ]);
  propertyApi.getRoomDetail.mockResolvedValue(null);
  contractApi.renewalRecommendations.mockRejectedValueOnce(new Error('temporary failure'))
    .mockResolvedValueOnce({ recommendations: [{ room_id: 39, name: '추천 방', rent_price: 0, rent_difference: -1000 }] });
  render(<MemoryRouter><MyContractView /></MemoryRouter>);

  const button = await screen.findByRole('button', { name: '재계약 추천 방 보기' });
  fireEvent.click(button);
  expect(await screen.findByRole('alert')).toHaveTextContent('다시 시도');
  fireEvent.click(button);
  expect(await screen.findByRole('link', { name: '추천 방' })).toHaveAttribute('href', '/rooms/39');
  expect(screen.getByText('월세 0원')).toBeInTheDocument();
  expect(screen.getByText('현재 대비 -1,000원')).toBeInTheDocument();
  expect(contractApi.renewalRecommendations.mock.calls.map(([roomId]) => roomId)).toEqual([31, 31]);
});
