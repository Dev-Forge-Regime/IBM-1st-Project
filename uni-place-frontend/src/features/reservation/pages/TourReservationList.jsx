// features/reservation/pages/TourReservationList.jsx
// 팝업 내부 + 독립 페이지 겸용
import React, { useState } from 'react';
import { useNavigate } from 'react-router-dom';
import useTourReservations from '../hooks/useTourReservations';
import { clearPendingTourRequest, readPendingTourRequest } from '../api/pendingTourRequest';
import Header from '../../../app/layouts/components/Header';
import Footer from '../../../app/layouts/components/Footer';
import { toKoreanMessage } from '../../../app/http/errorMapper';
import styles from './TourReservationList.module.css';

function StatusBadge({ status }) {
  // 백엔드 enum: requested / confirmed / ended / cancelled
  const map = {
    requested: { label: '대기', cls: styles.statusPending },
    confirmed: { label: '확정', cls: styles.statusConfirmed },
    cancelled: { label: '취소됨', cls: styles.statusCancelled },
    ended: { label: '완료', cls: styles.statusCompleted },
  };
  const s = map[status] ?? { label: status ?? '-', cls: styles.statusPending };
  return <span className={`${styles.statusBadge} ${s.cls}`}>{s.label}</span>;
}

function TourCard({ item, onCancel, busy }) {
  const id = item.tourId ?? item.id;
  const startAt = item.tourStartAt ?? item.startAt ?? '-';
  const endAt = item.tourEndAt ?? item.endAt ?? '-';
  const formatDt = (s) =>
    s && s !== '-' ? s.replace('T', ' ').slice(0, 16) : '-';
  // 백엔드 필드: tourSt
  const status = item.tourSt ?? item.status;

  return (
    <div className={styles.card}>
      <div className={styles.cardTop}>
        <div>
          {item.buildingNm && (
            <p className={styles.cardBuilding}>🏢 {item.buildingNm}</p>
          )}
          <p className={styles.cardRoomId}>
            {item.roomNo ? `${item.roomNo}호` : `방 #${item.roomId ?? '-'}`}
          </p>
          <p className={styles.cardTime}>
            {formatDt(startAt)} ~ {formatDt(endAt).slice(11)}
          </p>
        </div>
        <StatusBadge status={status} />
      </div>
      <div className={styles.cardBody}>
        <span className={styles.metaItem}>👤 {item.tourNm ?? '-'}</span>
        <span className={styles.metaItem}>📞 {item.tourTel ?? '-'}</span>
      </div>
      <div className={styles.cardBottom}>
        <span className={styles.cardId}>예약 #{id}</span>
        {status !== 'cancelled' && status !== 'ended' && (
          <button
            className={styles.cancelBtn}
            type="button"
            disabled={busy}
            onClick={() => onCancel(id)}
          >
            예약 취소
          </button>
        )}
      </div>
    </div>
  );
}

/**
 * inlineMode=true  → Header/Footer/topBar 없이 (Modal 안에서 사용)
 * onGoCreate       → "예약 생성" 버튼 클릭 콜백
 * onClose          → "닫기" 콜백
 */
export default function TourReservationList({
  inlineMode = false,
  onGoCreate,
  onClose,
}) {
  const nav = useNavigate();
  const { lookup, recover, updateRecoveredTour, clearLookup, lookupPage, lookupLoading, lookupError, cancel } =
    useTourReservations();

  const [tourTel, setTourTel] = useState('');
  const [tourPwd, setTourPwd] = useState('');
  const [pendingKey, setPendingKey] = useState(readPendingTourRequest);

  const [statusFilter, setStatusFilter] = useState('all');
  const [cancelPending, setCancelPending] = useState(false);
  const busy = lookupLoading || cancelPending;
  const items = lookupPage?.content ?? [];
  const currentPage = lookupPage?.page ?? 1;
  const totalPages = lookupPage?.totalPages ?? 0;

  const credentials = () => {
    if (!tourTel.trim()) {
      alert('연락처를 입력해주세요.');
      return null;
    }
    if (!/^[0-9]{4}$/.test(tourPwd)) {
      alert('비밀번호는 숫자 4자리입니다.');
      return null;
    }
    return { tourTel: tourTel.trim(), tourPwd };
  };

  const onLookup = async (page = 1, status = statusFilter) => {
    const body = credentials();
    if (!body) return;
    try {
      await lookup(body, { page, status: status === 'all' ? undefined : status });
      setStatusFilter(status);
    } catch {
      /* lookupError via hook */
    }
  };

  const onRecover = async () => {
    const body = credentials();
    if (!body || !pendingKey) return;
    try {
      await recover({ ...body, idempotencyKey: pendingKey });
      clearPendingTourRequest(pendingKey);
      setPendingKey(null);
      setStatusFilter('all');
    } catch {
      /* lookupError via hook */
    }
  };

  const onCancel = async (tourId) => {
    if (!window.confirm('예약을 취소하시겠습니까?')) return;
    setCancelPending(true);
    try {
      const cancelled = await cancel(tourId, { tourTel: tourTel.trim(), tourPwd });
      alert('취소 완료');
      if (lookupPage?.recovered) {
        updateRecoveredTour(cancelled);
      } else {
        const page = statusFilter !== 'all' && items.length === 1 ? Math.max(1, currentPage - 1) : currentPage;
        await onLookup(page);
      }
    } catch (e) {
      alert(toKoreanMessage(e, '취소 처리 중 오류가 발생했습니다.'));
    } finally {
      setCancelPending(false);
    }
  };

  const editCredential = (setter, value) => {
    setter(value);
    clearLookup();
    setStatusFilter('all');
  };

  const handleKeyDown = (e) => {
    if (e.key !== 'Enter' || busy) return;
    if (pendingKey) onRecover();
    else onLookup(1);
  };

  const mainContent = (
    <>
      {/* 상단 바 - 인라인 모드에서는 숨김 (Modal headerAction으로 이동) */}
      {!inlineMode && (
        <div className={styles.topBarInline}>
          <span className={styles.inlineTitle}>📋 방문 예약 조회</span>
          <button
            className={styles.createLink}
            type="button"
            onClick={() => nav('/reservations/tour/create')}
          >
            + 예약 생성
          </button>
        </div>
      )}

      {/* 조회 폼 */}
      <div className={styles.lookupBox}>
        <p className={styles.lookupDesc}>
          예약 시 입력한 연락처와 비밀번호로 조회합니다.
        </p>
        <div className={styles.lookupRow}>
          <input
            className={styles.input}
            type="tel"
            placeholder="연락처 (예: 010-0000-0000)"
            value={tourTel}
            disabled={busy}
            onChange={(e) => editCredential(setTourTel, e.target.value)}
            onKeyDown={handleKeyDown}
          />
          <input
            className={styles.input}
            type="password"
            placeholder="비밀번호 4자리"
            value={tourPwd}
            maxLength={4}
            pattern="\d{4}"
            disabled={busy}
            onChange={(e) => editCredential(setTourPwd, e.target.value)}
            onKeyDown={handleKeyDown}
            style={{ maxWidth: 160 }}
          />
          <button
            className={styles.lookupBtn}
            type="button"
            onClick={() => onLookup(1)}
            disabled={busy}
          >
            {lookupLoading ? '조회 중…' : '🔍 조회'}
          </button>
          {pendingKey && (
            <button className={styles.lookupBtn} type="button" onClick={onRecover} disabled={busy}>
              이전 신청 확인
            </button>
          )}
        </div>
        {lookupError && <p className={styles.errMsg} role="alert">{lookupError}</p>}
      </div>

      {/* 결과 */}
      {lookupPage && (
        <>
          {!lookupPage.recovered && <div className={styles.filterRow}>
            {[
              { value: 'all', label: '전체' },
              { value: 'requested', label: '대기' },
              { value: 'confirmed', label: '확정' },
              { value: 'cancelled', label: '취소' },
              { value: 'ended', label: '완료' },
            ].map((f) => (
              <button
                key={f.value}
                type="button"
                className={`${styles.filterChip} ${statusFilter === f.value ? styles.filterChipActive : ''}`}
                aria-pressed={statusFilter === f.value}
                disabled={busy}
                onClick={() => { if (statusFilter !== f.value) onLookup(1, f.value); }}
              >
                {f.label}
              </button>
            ))}
          </div>}
          <div className={styles.resultHeader}>
            <span className={styles.resultCount}>
              {lookupPage.recovered ? '이전 신청 결과' : <>총 <strong>{lookupPage.totalElements ?? items.length}</strong>건</>}
            </span>
            {!lookupPage.recovered && <div className={styles.paging}>
              <button
                className={styles.pageBtn}
                type="button"
                disabled={busy || currentPage <= 1}
                onClick={() => onLookup(currentPage - 1)}
              >
                이전
              </button>
              <span className={styles.pageInfo}>
                {currentPage}페이지
              </span>
              <button
                className={styles.pageBtn}
                type="button"
                disabled={busy || currentPage >= totalPages}
                onClick={() => onLookup(currentPage + 1)}
              >
                다음
              </button>
            </div>}
          </div>
          {items.length === 0 ? (
            <div className={styles.empty}>
              <span className={styles.emptyIcon}>🗓️</span>
              <p>조회된 예약이 없습니다.</p>
            </div>
          ) : (
            <div className={styles.cardList}>
              {items.map((it) => (
                <TourCard
                  key={it.tourId ?? it.id}
                  item={it}
                  onCancel={onCancel}
                  busy={busy}
                />
              ))}
            </div>
          )}
        </>
      )}
    </>
  );

  if (inlineMode) return <div className={styles.inlineWrap}>{mainContent}</div>;

  return (
    <div className={styles.page}>
      <Header />
      <div className={styles.topBar}>
        <button
          className={styles.backBtn}
          type="button"
          onClick={() => nav(-1)}
        >
          ←
        </button>
        <h1 className={styles.pageTitle}>📋 방문 예약 조회</h1>
        <button
          className={styles.createLink}
          type="button"
          onClick={() => nav('/reservations/tour/create')}
        >
          + 예약 생성
        </button>
      </div>
      {mainContent}
      <Footer />
    </div>
  );
}
