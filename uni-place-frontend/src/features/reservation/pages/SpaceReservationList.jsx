// features/reservation/pages/SpaceReservationList.jsx
import React, { useLayoutEffect, useId, useRef, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import useSpaceReservations from '../hooks/useSpaceReservations';
import useReservationSlotClock from '../hooks/useReservationSlotClock';
import { reservationTimestamp, seoulMinute } from '../utils/slotTime';
import { downloadSpaceCalendar, spaceCalendarEvent } from '../utils/spaceCalendar';
import Header from '../../../app/layouts/components/Header';
import Footer from '../../../app/layouts/components/Footer';
import { toKoreanMessage } from '../../../app/http/errorMapper';
import styles from './SpaceReservationList.module.css';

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

function reservationStart(item) {
  return reservationTimestamp(item.srStartAt ?? item.startAt);
}

function restoreFocusOnRemoval(button) {
  return () => {
    if (button === document.activeElement) button.closest('[role="group"]')?.focus();
  };
}

function SpaceCard({ item, calendar, onSave, checkingId, onRebook, onCancel, cancellingIds, cardRef }) {
  const id = item.reservationId ?? item.id;
  const cancelling = cancellingIds.includes(id);
  const detailsId = useId();
  const numberId = useId();
  const start = seoulMinute(reservationStart(item));
  const end = seoulMinute(reservationTimestamp(item.srEndAt ?? item.endAt));
  const sameDay = start && start.slice(0, 10) === end.slice(0, 10);
  const period = `${start || '-'} ~ ${sameDay ? end.slice(11) : end || '-'}`;
  const status = item.srSt ?? item.status;
  const spaceName = item.spaceNm ?? `공용공간 #${item.spaceId ?? '-'}`;
  const description = `${detailsId} ${numberId}`;
  const { buildingId, spaceId } = item;
  const people = item.srNoPeople ?? item.noPeople;
  const canRebook = [buildingId, spaceId, people].every(value => Number.isSafeInteger(value) && value > 0);

  return (
    <div className={styles.card} role="group" aria-labelledby={description} tabIndex={-1} ref={cardRef}>
      <div className={styles.cardTop} id={detailsId}>
        <div>
          <p className={styles.cardSpaceId}>{spaceName}</p>
          <p className={styles.cardTime}>{period}</p>
        </div>
        <StatusBadge status={status} />
      </div>
      <div className={styles.cardBody}>
        <span className={styles.metaItem}>
          👥 {people ?? '-'}명
        </span>
        {item.buildingNm && (
          <span className={styles.metaItem}>🏢 {item.buildingNm}</span>
        )}
      </div>
      <div className={styles.cardBottom}>
        <span className={styles.cardId} id={numberId}>예약 #{id}</span>
        <div className={styles.cardActions}>
          {calendar && (
            <button
              ref={restoreFocusOnRemoval}
              className={styles.calendarBtn}
              type="button"
              aria-describedby={description}
              onClick={() => onSave([calendar])}
              aria-busy={checkingId === id}
              aria-disabled={cancellingIds.length > 0 || checkingId != null}
              disabled={cancellingIds.length > 0}
            >
              {checkingId === id ? '예약 확인 중…' : '캘린더에 저장'}
            </button>
          )}
          {canRebook && (
            <button
              className={styles.rebookBtn}
              type="button"
              aria-describedby={description}
              onClick={() => onRebook({ buildingId, spaceId, people })}
              disabled={cancellingIds.length > 0 || checkingId != null}
            >
              다시 예약
            </button>
          )}
          {status !== 'cancelled' && status !== 'ended' && (
            <button
              className={styles.cancelBtn}
              type="button"
              aria-describedby={description}
              onClick={() => onCancel(id, spaceName, period)}
              disabled={cancelling}
            >
              {cancelling ? '취소 중…' : '예약 취소'}
            </button>
          )}
        </div>
      </div>
    </div>
  );
}

/**
 * inlineMode=true  → Header/Footer/topBar 없이 컨텐츠만 (마이페이지 탭 용)
 * onGoCreate       → 예약 모달 열기. 다시 예약할 때는 건물, 공간, 인원만 전달한다.
 */
export default function SpaceReservationList({
  inlineMode = false,
  onGoCreate,
}) {
  const nav = useNavigate();
  const { myQuery, setMyQuery, myPage, myLoading, myError, stale, reloadMy, refreshMy, cancel } =
    useSpaceReservations();
  const [cancellingIds, setCancellingIds] = useState([]);
  const [calendarCheck, setCalendarCheck] = useState(null);
  const [finishedId, setFinishedId] = useState(null);
  const calendarError = useRef(null);
  const finishedCard = useRef(null);
  const selectedFilter = useRef(null);
  const items = myPage?.content ?? [];
  const [clock, setClock] = useReservationSlotClock(items, reservationStart);
  const cards = items.map(item => ({ item, calendar: spaceCalendarEvent(item, clock) }));
  const upcoming = cards.map(card => card.calendar).filter(Boolean);

  useLayoutEffect(() => {
    if (calendarCheck?.error && document.activeElement === document.body) calendarError.current?.focus();
  }, [calendarCheck]);

  useLayoutEffect(() => {
    if (!myPage) setCalendarCheck(null);
    if (myLoading || finishedId == null) return;
    // A filtered row can disappear, including when its page becomes empty.
    if (document.activeElement === document.body) {
      (finishedCard.current ?? selectedFilter.current)?.focus();
    }
    setFinishedId(null);
  }, [finishedId, myLoading, myPage]);

  const saveCalendar = async selection => {
    if (calendarCheck?.id != null || cancellingIds.length > 0) return;
    const batch = selection.length > 1;
    const clickedAt = Date.now();
    if (selection.some(event => event.start <= clickedAt)) {
      setClock(clickedAt);
      if (batch) setCalendarCheck({ error: '이미 시작된 예약이 있어 저장하지 않았습니다. 남은 예약을 확인해 주세요.' });
      return;
    }
    setCalendarCheck({ id: batch ? 'page' : selection[0].id });
    let page;
    try {
      page = await refreshMy();
    } catch {
      setCalendarCheck({ error: '예약 상태를 확인하지 못했습니다. 다시 시도해 주세요.' });
      return;
    }
    if (!page) return;
    // Only include the bookings the user saw, even if rows moved during the request.
    const byId = new Map(page.content.map(item => [item.reservationId ?? item.id, item]));
    const selected = selection.map(event => byId.get(event.id));
    const now = Date.now();
    setClock(now);
    const latest = selected.map(item => item && spaceCalendarEvent(item, now));
    if (latest.some(event => !event)) {
      const cancelled = selected.some(item => (item?.srSt ?? item?.status) === 'cancelled');
      const message = cancelled
        ? '취소된 예약이 있어 저장하지 않았습니다. 이미 추가한 일정은 캘린더에서 삭제해 주세요.'
        : '예약이 변경되었거나 시작되어 저장하지 않았습니다. 최신 예약 내역을 확인해 주세요.';
      setCalendarCheck({ error: message });
      return;
    }
    try {
      downloadSpaceCalendar(batch ? latest.sort((a, b) => a.start - b.start) : latest[0], now);
      setCalendarCheck(null);
    } catch {
      setCalendarCheck({ error: '캘린더 파일을 저장하지 못했습니다. 다시 시도해 주세요.' });
    }
  };

  const onCancel = async (reservationId, spaceName, period) => {
    if (cancellingIds.includes(reservationId)) return;
    if (!window.confirm(`${spaceName} · 예약 #${reservationId}\n${period}\n예약을 취소하시겠습니까?`)) return;
    setCalendarCheck(null);
    setCancellingIds(ids => [...ids, reservationId]);
    try {
      const booking = await cancel(reservationId);
      alert(booking.srSt === 'ended' ? '이미 완료된 예약입니다.' : '취소 완료. 이미 추가한 일정은 캘린더에서 삭제해 주세요.');
    } catch (e) {
      alert(toKoreanMessage(e, '취소 처리 중 오류가 발생했습니다.'));
    } finally {
      setFinishedId(reservationId);
      reloadMy();
      setCancellingIds(ids => ids.filter(id => id !== reservationId));
    }
  };

  const goCreate = (spaceRebooking) => {
    if (inlineMode && onGoCreate) return onGoCreate(spaceRebooking);
    nav('/me?tab=space&sub=create', { state: spaceRebooking ? { spaceRebooking } : null });
  };

  const listContent = (
    <>
      {/* 상단: 필터 + 액션 같은 행 */}
      <div className={styles.topRow}>
        <div className={styles.filterChips}>
          {[
            { value: '', label: '전체' },
            { value: 'requested', label: '대기' },
            { value: 'confirmed', label: '확정' },
            { value: 'cancelled', label: '취소' },
            { value: 'ended', label: '완료' },
          ].map((f) => (
            <button
              key={f.value}
              ref={myQuery.status === f.value ? selectedFilter : null}
              type="button"
              className={`${styles.filterChip} ${myQuery.status === f.value ? styles.filterChipActive : ''}`}
              aria-pressed={myQuery.status === f.value}
              onClick={() => setMyQuery(query => query.status === f.value ? query : { ...query, status: f.value, page: 1 })}
            >
              {f.label}
            </button>
          ))}
        </div>
        <div className={styles.topActions}>
          <button
            className={styles.refreshBtn}
            type="button"
            onClick={reloadMy}
            disabled={myLoading}
          >
            새로고침
          </button>
          <button
            className={styles.createLink}
            type="button"
            onClick={() => goCreate()}
          >
            + 예약 생성
          </button>
        </div>
      </div>

      {myLoading && (
        <div className={styles.centerBox} role="status" aria-label="예약 내역 불러오는 중">
          <span className={styles.spinner} aria-hidden="true" />
        </div>
      )}
      {myError && <p className={styles.errMsg} role="alert">{myError}</p>}

      {calendarCheck?.error && <p className={styles.errMsg} ref={calendarError} tabIndex={-1} role="alert">{calendarCheck.error}</p>}
      {stale && !myError && !calendarCheck?.error && (
        <p className={styles.errMsg} role="status">예약 내역을 갱신하지 못했습니다. 새로고침해 주세요.</p>
      )}

      {!myLoading && !myError && items.length === 0 && (
        <div className={styles.empty}>
          <span className={styles.emptyIcon}>🛋️</span>
          <p>예약 내역이 없습니다.</p>
          <button
            className={styles.goCreateBtn}
            type="button"
            onClick={() => goCreate()}
          >
            공용공간 예약하기
          </button>
        </div>
      )}

      {!myLoading && items.length > 0 && (
        <div className={styles.cardList}>
          {upcoming.length > 0 && (
            <p className={styles.calendarNote}>
              캘린더 파일(.ics)을 저장하기 전에 최신 예약 상태를 확인합니다. 대기 예약은 미확정 일정으로 저장됩니다.
              캘린더에 추가한 일정에는 변경과 취소가 자동으로 반영되지 않습니다.
            </p>
          )}
          {upcoming.length > 1 && (
            <button
              className={styles.calendarBtn}
              type="button"
              onClick={() => saveCalendar(upcoming)}
              aria-busy={calendarCheck?.id === 'page'}
              aria-disabled={cancellingIds.length > 0 || calendarCheck?.id != null}
              disabled={cancellingIds.length > 0}
            >
              {calendarCheck?.id === 'page' ? '예약 확인 중…' : `이 페이지 예약 ${upcoming.length}건 저장`}
            </button>
          )}
          {cards.map(({ item: it, calendar }) => (
            <SpaceCard
              key={it.reservationId ?? it.id}
              cardRef={finishedId === (it.reservationId ?? it.id) ? finishedCard : null}
              item={it}
              calendar={calendar}
              onSave={saveCalendar}
              onRebook={goCreate}
              checkingId={calendarCheck?.id}
              onCancel={onCancel}
              cancellingIds={cancellingIds}
            />
          ))}
        </div>
      )}

      {/* 페이지네이션 */}
      <div className={styles.paginationRow}>
        <button
          className={styles.pageBtn}
          type="button"
          disabled={myLoading || myQuery.page <= 1}
          onClick={() =>
            setMyQuery((p) => ({ ...p, page: Math.max(1, p.page - 1) }))
          }
        >
          이전
        </button>
        <span className={styles.pageInfo}>{myQuery.page}페이지</span>
        <button
          className={styles.pageBtn}
          type="button"
          disabled={myLoading || myQuery.page >= (myPage?.totalPages ?? 0)}
          onClick={() => setMyQuery((p) => ({ ...p, page: p.page + 1 }))}
        >
          다음
        </button>
      </div>
    </>
  );

  if (inlineMode) return <div className={styles.inlineWrap}>{listContent}</div>;

  return (
    <div className={styles.page}>
      <Header />
      <div className={styles.topBar}>
        <button
          className={styles.backBtn}
          aria-label="뒤로 가기"
          type="button"
          onClick={() => nav(-1)}
        >
          ←
        </button>
        <h1 className={styles.pageTitle}>🛋️ 내 공용공간 예약</h1>
        <div className={styles.topActionsHeader}>
          <button
            className={styles.refreshBtn}
            type="button"
            onClick={reloadMy}
            disabled={myLoading}
          >
            새로고침
          </button>
          <button
            className={styles.createLink}
            type="button"
            onClick={() => goCreate()}
          >
            + 예약 생성
          </button>
        </div>
      </div>
      {listContent}
      <Footer />
    </div>
  );
}
