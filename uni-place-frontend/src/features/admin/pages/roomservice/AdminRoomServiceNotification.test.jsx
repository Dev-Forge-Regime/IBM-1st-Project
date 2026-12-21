import React from 'react';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { expect, test, vi } from 'vitest';
import App from '../../../../App';
import { api } from '../../../../app/http/axiosInstance';
import { downloadDocument } from '../../../chat/api/downloadDocument';
import { resolveNotificationPath } from '../../../notification/utils/resolveNotificationPath';
import { propertyApi } from '../../../property/api/propertyApi';

const auth = vi.hoisted(() => ({ user: null, loading: false }));
vi.mock('../../../user/hooks/useAuth', () => ({ useAuth: () => auth }));
vi.mock('../../../user/pages/Login', async () => {
  const { useLocation, useNavigate } = await import('react-router-dom');
  return {
    default: function FixtureLogin() {
      const location = useLocation();
      const navigate = useNavigate();
      return (
        <button onClick={() => {
          auth.user = { userId: 'admin-a', userRole: 'admin' };
          navigate(location.state.from);
        }}>
          테스트 로그인
        </button>
      );
    },
  };
});
vi.mock('../../../../shared/components/ScrollToTop', () => ({ default: () => null }));
vi.mock('../../../../app/http/axiosInstance', () => ({ api: { get: vi.fn(), post: vi.fn() } }));
vi.mock('../../components/AdminShell', async () => ({ default: (await import('react-router-dom')).Outlet }));
vi.mock('../../../chat/components/ChatBot', () => ({ default: () => null }));
vi.mock('../../../chat/components/AdminChatBot', () => ({ default: () => null }));
vi.mock('./AdminRoomServiceDashboard', () => ({ default: () => null }));
vi.mock('./AdminRoomServiceOrderList', () => ({ default: () => null }));
vi.mock('../../../chat/api/downloadDocument', async (importOriginal) => ({
  ...await importOriginal(), downloadDocument: vi.fn(),
}));
vi.mock('../../../property/api/propertyApi', () => ({ propertyApi: { getBuildings: vi.fn() } }));

function CurrentPath() {
  const location = useLocation();
  return <output>{location.pathname}{location.search}</output>;
}

test('opens the notified workbook after login without replacing the saved workbook or sending a notification', async () => {
  const requestId = 'a'.repeat(32);
  const linkedFile = 'purchase_order_notification.xlsx';
  const savedFile = 'purchase_order_saved.xlsx';
  const storageKey = 'roomservice-order-forms:admin-a';
  const saved = JSON.stringify({ 2: { fileName: savedFile } });
  sessionStorage.setItem(storageKey, saved);
  const urlPath = `/admin/roomservice?orderRequestId=${requestId}`;
  const link = resolveNotificationPath({ urlPath });
  propertyApi.getBuildings.mockResolvedValue({ content: [{ buildingId: 2, buildingNm: '테스트 건물' }] });
  api.get.mockResolvedValue({ data: { data: { status: 'ready', metadata: {
    file_name: linkedFile, building_id: 2, event_status: { status: 'sent' },
  } } } });
  downloadDocument.mockResolvedValue(undefined);

  render(<MemoryRouter initialEntries={[link]}><App /><CurrentPath /></MemoryRouter>);
  fireEvent.click(await screen.findByRole('button', { name: '테스트 로그인' }));
  expect(await screen.findByText(`/admin/roomservice/room_orders?orderRequestId=${requestId}`)).toBeInTheDocument();
  fireEvent.click(await screen.findByRole('button', { name: '알림의 발주서 다운로드' }));
  expect(await screen.findByText('알림 전송 상태 · 전송 완료')).toBeInTheDocument();
  expect(api.get).toHaveBeenCalledExactlyOnceWith(`/ai/payment/order-form/requests/${requestId}`, { signal: expect.any(AbortSignal) });
  await waitFor(() => expect(downloadDocument).toHaveBeenCalledExactlyOnceWith(
    `/ai/payment/order-form/download/${linkedFile}`, expect.any(AbortSignal),
  ));
  expect(api.post).not.toHaveBeenCalled();
  expect(sessionStorage.getItem(storageKey)).toBe(saved);
  sessionStorage.removeItem(storageKey);
});
