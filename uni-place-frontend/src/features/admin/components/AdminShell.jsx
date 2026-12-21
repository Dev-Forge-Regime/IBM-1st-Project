// src/features/admin/components/AdminShell.jsx
import { Component, Suspense } from 'react';
import { Outlet, useLocation } from 'react-router-dom';

import Header from '../../../app/layouts/components/Header.jsx';
import AdminSidebar from './AdminSidebar';
import styles from './AdminShell.module.css';

class AdminPageBoundary extends Component {
  state = { failed: false };

  static getDerivedStateFromError() {
    return { failed: true };
  }

  componentDidUpdate(previousProps) {
    if (this.state.failed && previousProps.path !== this.props.path) {
      this.setState({ failed: false });
    }
  }

  render() {
    if (this.state.failed) {
      return (
        <div>
          <p role="alert">관리자 화면을 불러오지 못했습니다.</p>
          <button type="button" onClick={() => window.location.reload()}>새로고침</button>
        </div>
      );
    }
    return this.props.children;
  }
}

export default function AdminShell() {
  const { pathname } = useLocation();

  return (
    <div className={styles.page}>
      <Header />
      <div className={styles.body}>
        <AdminSidebar />
        <main className={styles.main}>
          <AdminPageBoundary path={pathname}>
            <Suspense fallback={<p role="status">관리자 화면을 불러오는 중…</p>}>
              <Outlet />
            </Suspense>
          </AdminPageBoundary>
        </main>
      </div>
    </div>
  );
}
