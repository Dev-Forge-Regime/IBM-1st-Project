// features/admin/pages/reservation/AdminTourReservationList.jsx
import React, { useCallback, useEffect, useState } from 'react';
import { createPortal } from 'react-dom';
import { useSearchParams } from 'react-router-dom';
import { adminApi } from '../../api/adminApi';
import styles from './AdminReservation.module.css';

const TOUR_STATUS_OPTIONS = [
  { value: 'requested', label: '신청됨' },
  { value: 'confirmed', label: '확정' },
  { value: 'ended', label: '완료' },
  { value: 'cancelled', label: '취소됨' },
];

const STATUS_LABELS = {
  requested: { label: '신청됨', cls: styles.badgePending },
  confirmed: { label: '확정', cls: styles.badgeConfirmed },
  ended: { label: '완료', cls: styles.badgeCompleted },
  cancelled: { label: '취소됨', cls: styles.badgeCancelled },
};

function StatusBadge({ status }) {
  const s = STATUS_LABELS[status] ?? {
    label: status ?? '-',
    cls: styles.badgePending,
  };
  return <span className={`${styles.badge} ${s.cls}`}>{s.label}</span>;
}

export default function AdminTourReservationList() {
  const [searchParams, setSearchParams] = useSearchParams();
  const [items, setItems] = useState([]);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');
  const [totalElements, setTotalElements] = useState(0);
  const [totalPages, setTotalPages] = useState(1);
  const [listVersion, setListVersion] = useState(0);

  const [query, setQuery] = useState({
    page: 1,
    size: 15,
    sort: 'tourId',
    direct: 'DESC',
    status: '',
  });

  const [statusModal, setStatusModal] = useState(null);
  const [statusValue, setStatusValue] = useState('');
  const [statusLoading, setStatusLoading] = useState(false);
  const [detailError, setDetailError] = useState('');
  const [statusError, setStatusError] = useState('');
  const linkedTourId = searchParams.get('tourId');

  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    setLoading(true);
    setError('');
    adminApi.tourReservations(query, { signal }).then(res => {
      if (signal.aborted) return;
      const lastPage = Math.max(1, res?.totalPages ?? 1);
      if (query.page > lastPage) {
        setQuery(current => ({ ...current, page: lastPage }));
        return;
      }
      setItems(res?.content ?? []);
      setTotalElements(res?.totalElements ?? 0);
      setTotalPages(lastPage);
    }).catch(e => {
      if (signal.aborted) return;
      setItems([]);
      setTotalElements(0);
      setTotalPages(1);
      setError(e?.message || '투어예약 목록 조회 실패');
    }).finally(() => {
      if (!signal.aborted) setLoading(false);
    });
    return () => controller.abort();
  }, [query, listVersion]);

  const openStatusModal = useCallback((item) => {
    setStatusError('');
    setStatusModal(item);
    setStatusValue(item.tourSt ?? 'requested');
  }, []);

  useEffect(() => {
    setDetailError('');
    if (linkedTourId === null) {
      setStatusModal(current => current?.linked ? null : current);
      return;
    }

    setStatusModal(null);
    if (!/^[1-9][0-9]{0,9}$/.test(linkedTourId) || Number(linkedTourId) > 2147483647) {
      setDetailError('방문 예약 번호가 올바르지 않습니다.');
      return;
    }

    const controller = new AbortController();
    const { signal } = controller;
    adminApi.getTourReservationById(linkedTourId, { signal }).then(tour => {
      if (signal.aborted) return;
      if (String(tour?.tourId) === linkedTourId) openStatusModal({ ...tour, linked: true });
      else setDetailError('방문 예약을 찾을 수 없습니다.');
    }).catch(error => {
      if (!signal.aborted) setDetailError(error?.message || '방문 예약을 불러오지 못했습니다.');
    });
    return () => controller.abort();
  }, [linkedTourId, openStatusModal]);

  const closeStatusModal = () => {
    setStatusModal(null);
    if (linkedTourId !== null) {
      const params = new URLSearchParams(searchParams);
      params.delete('tourId');
      setSearchParams(params, { replace: true });
    }
  };

  const handleStatusChange = async () => {
    if (!statusModal || !statusValue || statusLoading) return;
    setStatusLoading(true);
    setStatusError('');
    try {
      await adminApi.changeTourStatus(statusModal.tourId, statusValue);
      closeStatusModal();
      setListVersion(version => version + 1);
    } catch (e) {
      setStatusError(e?.message || '상태 변경 실패');
    } finally {
      setStatusLoading(false);
    }
  };

  const fmtDt = (s) => (s ? s.replace('T', ' ').slice(0, 16) : '-');
  const pages = Array.from({ length: totalPages }, (_, i) => i + 1);

  return (
    <div className={styles.mainInner}>
      {/* 타이틀 */}
      <div className={styles.topRow}>
        <div className={styles.titleArea}>
          <h1 className={styles.pageTitle}>🔖 투어(방문) 예약 관리</h1>
          <p className={styles.pageSub}>
            총 <strong>{totalElements}</strong>건의 방문 예약이 있습니다.
          </p>
        </div>
        <div className={styles.actions}>
          <button
            type="button"
            className={styles.refreshBtn}
            onClick={() => setListVersion(version => version + 1)}
            disabled={loading}
          >
            새로고침
          </button>
        </div>
      </div>

      {(detailError || error) && <div className={styles.errorBox} role="alert">{detailError || error}</div>}

      {/* 필터 */}
      <div className={styles.filterBar}>
        <select
          className={styles.filterSelect}
          aria-label="예약 상태"
          value={query.status}
          onChange={(e) => setQuery((q) => ({ ...q, status: e.target.value, page: 1 }))}
        >
          <option value="">전체 상태</option>
          {TOUR_STATUS_OPTIONS.map(option => <option key={option.value} value={option.value}>{option.label}</option>)}
        </select>
        <select
          className={styles.filterSelect}
          value={query.size}
          onChange={(e) =>
            setQuery((q) => ({ ...q, size: Number(e.target.value), page: 1 }))
          }
        >
          {[10, 15, 20, 30].map((n) => (
            <option key={n} value={n}>
              {n}개씩
            </option>
          ))}
        </select>
        <select
          className={styles.filterSelect}
          value={query.direct}
          onChange={(e) =>
            setQuery((q) => ({ ...q, direct: e.target.value, page: 1 }))
          }
        >
          <option value="DESC">최신순</option>
          <option value="ASC">오래된순</option>
        </select>
      </div>

      {/* 테이블 */}
      {loading ? (
        <div className={styles.centerBox}>
          <div className={styles.spinner} />
          <p>불러오는 중...</p>
        </div>
      ) : items.length === 0 ? (
        <div className={styles.emptyBox}>
          <p className={styles.emptyIcon}>🗓️</p>
          <p>투어 예약이 없습니다.</p>
        </div>
      ) : (
        <div className={styles.tableWrap}>
          <table className={styles.table}>
            <thead>
              <tr>
                <th>예약 ID</th>
                <th>건물 ID</th>
                <th>방 ID</th>
                <th>예약자명</th>
                <th>연락처</th>
                <th>방문 시작</th>
                <th>방문 종료</th>
                <th>상태</th>
                <th>상태 변경</th>
              </tr>
            </thead>
            <tbody>
              {items.map((item) => (
                <tr key={item.tourId}>
                  <td className={styles.tdId}>#{item.tourId}</td>
                  <td>{item.buildingId ?? '-'}</td>
                  <td>{item.roomId ?? '-'}</td>
                  <td className={styles.tdName}>{item.tourNm ?? '-'}</td>
                  <td>{item.tourTel ?? '-'}</td>
                  <td className={styles.tdDate}>{fmtDt(item.tourStartAt)}</td>
                  <td className={styles.tdDate}>{fmtDt(item.tourEndAt)}</td>
                  <td>
                    <StatusBadge status={item.tourSt} />
                  </td>
                  <td>
                    <button
                      type="button"
                      className={styles.actionBtn}
                      onClick={() => openStatusModal(item)}
                    >
                      변경
                    </button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}

      {/* 페이지네이션 */}
      {totalPages > 1 && (
        <div className={styles.pagination}>
          <button
            className={styles.pageBtn}
            disabled={query.page === 1}
            onClick={() => setQuery((q) => ({ ...q, page: q.page - 1 }))}
          >
            ‹
          </button>
          {pages.map((p) => (
            <button
              key={p}
              className={`${styles.pageBtn} ${p === query.page ? styles.pageBtnActive : ''}`}
              onClick={() => setQuery((q) => ({ ...q, page: p }))}
            >
              {p}
            </button>
          ))}
          <button
            className={styles.pageBtn}
            disabled={query.page === totalPages}
            onClick={() => setQuery((q) => ({ ...q, page: q.page + 1 }))}
          >
            ›
          </button>
        </div>
      )}

      {/* 상태 변경 모달 */}
      {statusModal &&
        createPortal(
          <div
            className={styles.modalOverlay}
            onClick={() => { if (!statusLoading) closeStatusModal(); }}
          >
            <div className={styles.modal} role="dialog" aria-modal="true" aria-label="투어예약 상태 변경"
              onClick={(e) => e.stopPropagation()}
              onKeyDown={(e) => { if (e.key === 'Escape' && !statusLoading) closeStatusModal(); }}>
              <div className={styles.modalHeader}>
                <h2 className={styles.modalTitle}>투어예약 상태 변경</h2>
                <button
                  className={styles.modalClose}
                  aria-label="닫기"
                  autoFocus
                  disabled={statusLoading}
                  onClick={closeStatusModal}
                >
                  ×
                </button>
              </div>
              <div className={styles.modalBody}>
                <p className={styles.modalDesc}>
                  예약 <strong>#{statusModal.tourId}</strong>의 상태를
                  변경합니다.
                </p>
                <p className={styles.modalDesc}>
                  {statusModal.buildingNm || `건물 #${statusModal.buildingId}`} · {statusModal.roomNo ? `${statusModal.roomNo}호` : `방 #${statusModal.roomId}`}
                  {' · '}{fmtDt(statusModal.tourStartAt)}
                </p>
                <div className={styles.modalField}>
                  <label className={styles.modalLabel}>변경할 상태</label>
                  <div className={styles.statusBtnGroup}>
                    {TOUR_STATUS_OPTIONS.map((o) => (
                      <button
                        key={o.value}
                        type="button"
                        className={`${styles.statusPickBtn} ${statusValue === o.value ? styles.statusPickBtnActive : ''}`}
                        aria-pressed={statusValue === o.value}
                        disabled={statusLoading}
                        onClick={() => setStatusValue(o.value)}
                      >
                        {o.label}
                      </button>
                    ))}
                  </div>
                </div>
                {statusError && <div className={styles.errorBox} role="alert">{statusError}</div>}
              </div>
              <div className={styles.modalFooter}>
                <button
                  type="button"
                  className={styles.modalCancelBtn}
                  disabled={statusLoading}
                  onClick={closeStatusModal}
                >
                  취소
                </button>
                <button
                  type="button"
                  className={styles.modalConfirmBtn}
                  onClick={handleStatusChange}
                  disabled={statusLoading}
                >
                  {statusLoading ? '저장 중...' : '저장'}
                </button>
              </div>
            </div>
          </div>,
          document.body
        )}
    </div>
  );
}
