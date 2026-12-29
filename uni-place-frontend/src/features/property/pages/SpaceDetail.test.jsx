import { act, fireEvent, render, screen } from '@testing-library/react';
import { Link, MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { beforeEach, expect, it, vi } from 'vitest';
import SpaceDetail from './SpaceDetail';
import { propertyApi } from '../api/propertyApi';
import { contractApi } from '../../contract/api/contractApi';

const auth = vi.hoisted(() => ({ user: null }));
vi.mock('../../user/hooks/useAuth', () => ({ useAuth: () => auth }));
vi.mock('../../../app/layouts/components/Header', () => ({ default: () => null }));
vi.mock('../../../app/layouts/components/Footer', () => ({ default: () => null }));
vi.mock('../../file/components/ImageGallery', () => ({ default: () => null }));
vi.mock('../api/propertyApi', () => ({ propertyApi: { getSpaceDetail: vi.fn(), getSpaces: vi.fn() } }));
vi.mock('../../contract/api/contractApi', () => ({ contractApi: { myContracts: vi.fn() } }));

const room = spaceId => ({ spaceId, buildingId: 2, spaceNm: '회의실 ' + spaceId, buildingNm: '한빛관' });
const active = [{ buildingId: 2, contractStatus: 'active' }];

beforeEach(() => {
  vi.resetAllMocks();
  auth.user = { userId: 'tenant-a', userRole: 'tenant' };
  propertyApi.getSpaceDetail.mockImplementation(async id => room(id));
  propertyApi.getSpaces.mockResolvedValue({ content: [] });
  contractApi.myContracts.mockResolvedValue(active);
});

function Destination() {
  return <p>{useLocation().search}</p>;
}

function Details() {
  return (
    <MemoryRouter initialEntries={['/spaces/5']}>
      <Link to="/spaces/6">다른 공간</Link>
      <Routes>
        <Route path="/spaces/:spaceId" element={<SpaceDetail />} />
        <Route path="/me" element={<Destination />} />
      </Routes>
    </MemoryRouter>
  );
}

const reserve = () => screen.findByRole('button', { name: /공용공간 예약하기/ });

it('does not replace a new space with a late detail response from the previous route', async () => {
  const first = Promise.withResolvers();
  propertyApi.getSpaceDetail.mockReturnValueOnce(first.promise);
  render(<Details />);
  fireEvent.click(screen.getByRole('link', { name: '다른 공간' }));
  await screen.findByRole('heading', { name: '회의실 6' });
  await act(async () => first.resolve(room(5)));
  expect(screen.getByRole('heading', { name: '회의실 6' })).toBeVisible();
  fireEvent.click(await reserve());
  await screen.findByText('?tab=space&sub=create&spaceId=6&buildingId=2');
});

it.each(['route', 'account'])('ignores a previous contract check after a change of %s', async change => {
  const check = Promise.withResolvers();
  contractApi.myContracts.mockReturnValueOnce(check.promise);
  const { rerender } = render(<Details />);
  fireEvent.click(await reserve());
  if (change === 'route') fireEvent.click(screen.getByRole('link', { name: '다른 공간' }));
  else {
    auth.user = { userId: 'tenant-b', userRole: 'tenant' };
    rerender(<Details />);
  }
  await act(async () => check.resolve(active));
  expect(screen.queryByText(/tab=space/)).toBeNull();
  expect(await reserve()).toBeEnabled();
  expect(contractApi.myContracts.mock.calls[0][0].aborted).toBe(true);
});

it('allows one contract check at a time and permits a retry after failure', async () => {
  const check = Promise.withResolvers();
  contractApi.myContracts.mockReturnValueOnce(check.promise);
  render(<Details />);
  const button = await reserve();
  fireEvent.click(button);
  fireEvent.click(button);
  expect(contractApi.myContracts).toHaveBeenCalledOnce();
  expect(button).toBeDisabled();
  await act(async () => check.reject(new Error('network')));
  expect(screen.getByRole('alert')).toHaveTextContent(/계약 정보를 확인할 수 없습니다/);
  fireEvent.click(await reserve());
  await screen.findByText('?tab=space&sub=create&spaceId=5&buildingId=2');
});

it('does not offer a booking when the response identifies a different space', async () => {
  propertyApi.getSpaceDetail.mockResolvedValue(room(8));
  render(<Details />);
  await screen.findByText(/공용공간 정보를 찾을 수 없습니다/);
  expect(screen.queryByRole('button', { name: /공용공간 예약하기/ })).toBeNull();
  expect(contractApi.myContracts).not.toHaveBeenCalled();
});
