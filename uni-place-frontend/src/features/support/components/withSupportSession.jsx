import { useLocation } from 'react-router-dom';
import { useAuth } from '../../user/hooks/useAuth';
import { useRequireAuth } from '../hooks/useRequireAuth';

// Remount before rendering another account, role or post. This also releases
// private previews and pending file selections held by the previous screen.
export default function withSupportSession(Page, serviceName) {
  return function SupportSession() {
    const { user } = useAuth();
    const { pathname } = useLocation();
    const blocked = useRequireAuth(user, serviceName);
    if (blocked) return null;

    const raw =
      user.userRole ??
      user.role ??
      user.userRl ??
      user.user_role ??
      user.authority ??
      user.authorities?.[0];
    const role = String(raw ?? '')
      .toLowerCase()
      .replace(/^role_/, '');
    if (!user.userId || role === 'guest')
      return <p role="alert">로그인 후 이용해 주세요.</p>;
    if (pathname.startsWith('/admin/') && role !== 'admin')
      return <p role="alert">관리자만 이용할 수 있습니다.</p>;

    return (
      <Page
        key={JSON.stringify([user.userId, role, pathname])}
        user={user}
        role={role}
      />
    );
  };
}
