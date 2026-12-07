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
