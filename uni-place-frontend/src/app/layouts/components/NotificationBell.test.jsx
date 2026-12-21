import { fireEvent, render, screen, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { notificationApi } from '../../../features/notification/api/notificationApi';
import { useAuth } from '../../../features/user/hooks/useAuth';
import NotificationBell from './NotificationBell';

vi.mock('../../../features/notification/api/notificationApi', () => ({
  notificationApi: { getUnread: vi.fn() },
}));
vi.mock('../../../features/user/hooks/useAuth', () => ({ useAuth: vi.fn() }));

const admin = { userId: 'moderator', userRole: 'admin' };
const notification = {
  notificationId: 81,
  code: 'COMP_NEW',
  message: '민원이 접수되었습니다. compId=42, userId=fixture-user',
  targetId: 17,
  urlPath: '/admin/support/complain/17',
};

function shell() {
  return (
    <MemoryRouter initialEntries={['/admin']}>
      <NotificationBell />
      <Routes>
        <Route path="/admin" element={<p>관리자 홈</p>} />
        <Route path="/admin/support/complain/17" element={<p>민원 상세</p>} />
      </Routes>
    </MemoryRouter>
  );
}

beforeEach(() => {
  vi.resetAllMocks();
  vi.stubGlobal(
    'IntersectionObserver',
    class {
      observe() {}
      disconnect() {}
    }
  );
  useAuth.mockReturnValue({ user: admin });
  notificationApi.getUnread.mockResolvedValue({
    notifications: { content: [notification], totalElements: 1 },
    unreadCount: 1,
  });
});

afterEach(() => vi.unstubAllGlobals());

test('opening a complaint from the full inbox closes the overlay in a persistent admin shell', async () => {
  render(shell());
  fireEvent.click(screen.getByRole('button', { name: '알림' }));
  await screen.findByText('민원이 접수되었습니다.');
  fireEvent.click(screen.getByRole('button', { name: /알림 전체 보기/ }));
  const inbox = within(screen.getByRole('dialog'));
  fireEvent.click(await inbox.findByText('민원이 접수되었습니다.'));
  expect(await screen.findByText('민원 상세')).toBeVisible();
  expect(screen.queryByRole('dialog')).toBeNull();
});

test.each([
  { ...admin, userRole: 'tenant' },
  { ...admin, userId: 'next-moderator' },
])(
  'the previous inbox and badge disappear when the session becomes %o',
  async (user) => {
    const view = render(shell());
    fireEvent.click(screen.getByRole('button', { name: '알림' }));
    await screen.findByText('민원이 접수되었습니다.');
    notificationApi.getUnread.mockResolvedValue({ unreadCount: 0 });
    useAuth.mockReturnValue({ user });
    view.rerender(shell());
    expect(screen.queryByText('민원이 접수되었습니다.')).toBeNull();
    expect(screen.queryByText('1')).toBeNull();
  }
);

test('an urgent legacy message opens its admin detail without displaying either ID', async () => {
  notificationApi.getUnread.mockResolvedValue({
    notifications: {
      content: [
        {
          ...notification,
          code: 'COMP_URGENT',
          targetId: null,
          urlPath: null,
          message: '긴급 민원 compId=17, userId=fixture-user',
        },
      ],
    },
    unreadCount: 1,
  });
  render(shell());
  fireEvent.click(screen.getByRole('button', { name: '알림' }));
  const item = await screen.findByText(/긴급 민원/);
  expect(screen.queryByText(/compId|userId|fixture-user/)).toBeNull();
  fireEvent.click(item);
  expect(await screen.findByText('민원 상세')).toBeVisible();
});

test('a guest never starts polling for private notifications', () => {
  useAuth.mockReturnValue({ user: { userId: 'guest', userRole: 'guest' } });
  render(shell());
  expect(notificationApi.getUnread).not.toHaveBeenCalled();
  expect(screen.queryByRole('button', { name: '알림' })).toBeNull();
});
