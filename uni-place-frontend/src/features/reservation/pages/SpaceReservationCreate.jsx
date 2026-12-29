// features/reservation/pages/SpaceReservationCreate.jsx
import React, { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { useNavigate, useSearchParams } from 'react-router-dom';

import { reservationApi } from '../api/reservationApi';
import { contractApi } from '../../contract/api/contractApi';
import { useAuth } from '../../user/hooks/useAuth';
import Header from '../../../app/layouts/components/Header';
import Footer from '../../../app/layouts/components/Footer';

import BuildingSlotButtons from '../components/BuildingSlotButtons';
import TimeSlotButtons from '../components/TimeSlotButtons';
import styles from './SpaceReservationCreate.module.css';
import { toKoreanMessage } from '../../../app/http/errorMapper';
import { currentSeoulDate } from '../../../shared/utils/seoulMonth';
import { formatBuildingDisplay } from '../../../shared/utils/branchLabel';
import useSpaceReservationSubmission from '../hooks/useSpaceReservationSubmission';
import useReservationSlotClock, { slotStartTime } from '../hooks/useReservationSlotClock';
import { slotMinute, slotTimestamp } from '../utils/slotTime';
import { readSpaceBookingLink } from '../utils/spaceBookingLink';
import { bookingBuildings, isContractDay } from '../utils/spaceContracts';

const SPACES_PER_PAGE = 50;

/**
 * inlineMode=true  → Header/Footer/topBar 없이 컨텐츠만 렌더 (마이페이지 탭 용)
 * inlineMode=false → 기존 독립 페이지로 렌더 (직접 URL 접근 시)
 * onSuccess        → inlineMode에서 예약 완료 후 콜백 (예: 조회탭으로 전환)
 */
export default function SpaceReservationCreate(props) {
  const auth = useAuth();
  const [params] = useSearchParams();
  const link = props.inlineMode ? null : readSpaceBookingLink(params);
  const initPeople = props.initPeople ?? link?.people;
  const initSpaceId = Number(props.initSpaceId ?? link?.spaceId) || null;
  const initBuildingId = Number(props.initBuildingId ?? link?.buildingId) || null;
  const requestedDate = props.initDate ?? link?.date;
  const initDate = isContractDay(requestedDate) ? requestedDate : null;
  const initStartAt = props.initStartAt ?? link?.startAt;
  const initEndAt = props.initEndAt ?? link?.endAt;
  const linkKey = JSON.stringify([
    auth.user?.userId, initBuildingId, initSpaceId, initStartAt, initEndAt, initDate, initPeople,
  ]);

  return <SpaceReservationForm key={linkKey} {...props} auth={auth}
    initDate={initDate} initPeople={initPeople} initBuildingId={initBuildingId} initSpaceId={initSpaceId}
    initStartAt={initStartAt} initEndAt={initEndAt} />;
}

function SpaceReservationForm({
  auth: { user, loading: authLoading },
  inlineMode = false,
  onSuccess,
  initDate,
  initPeople = 1,
  initSpaceId,
  initBuildingId,
  initStartAt,
  initEndAt,
}) {
  const nav = useNavigate();

  // 로그인 필수 (독립 페이지일 때만 리다이렉트)
  useEffect(() => {
    if (!inlineMode && !authLoading && !user) {
      nav('/login', {
        state: { from: window.location.pathname + window.location.search },
      });
    }
  }, [authLoading, user, nav, inlineMode]);

  const today = currentSeoulDate();
  const [contracts, setContracts] = useState(null);
  const buildings = useMemo(() => bookingBuildings(contracts, today), [contracts, today]);
  const [bLoading, setBLoading] = useState(false);
  const [bError, setBError] = useState('');
  const [preferred, setPreferred] = useState({
    buildingId: initBuildingId, spaceId: initSpaceId, startAt: initStartAt, endAt: initEndAt,
  });
  const [pickedBuildingId, setPickedBuildingId] = useState(initBuildingId);
  const selectedBuilding = buildings.find(
    (building) => building.buildingId === Number(pickedBuildingId)
  ) ?? null;

  const periods = selectedBuilding?.periods;
  const firstDay = periods?.[0]?.start ?? today;
  const lastDay = periods?.at(-1)?.end;
  const initialDate = (slotMinute(initStartAt) || slotMinute(initEndAt)).slice(0, 10) || initDate || null;
  const [manualDate, setManualDate] = useState(null);
  const date = manualDate ?? (preferred ? initialDate : null) ?? firstDay;
  const outsideContract = Boolean(periods && date && !periods.some(p => p.start <= date && date <= p.end));
  const recoveryDay = outsideContract && (periods.find(p => p.start > date)?.start ?? lastDay);
  const dateHintId = React.useId();
  const [spacesPage, setSpacesPage] = useState(null);
  const [spaceListPage, setSpaceListPage] = useState(1);
  const [spaceTotalPages, setSpaceTotalPages] = useState(0);
  const [spaceSearch, setSpaceSearch] = useState('');
  const [spaceKeyword, setSpaceKeyword] = useState('');
  const spaceSearchId = React.useId();
  const spaceSelectId = React.useId();
  const buildingHeadingId = React.useId();
  const timeLabelId = React.useId();
  const dateInput = useRef(null);
  const firstSlotButton = useRef(null);
  const focusAfterRefresh = useRef(false);
  const [availabilityVersion, setAvailabilityVersion] = useState(0);
  const [spacesLoading, setSpacesLoading] = useState(false);
  const [spacesError, setSpacesError] = useState('');
  const spaces = useMemo(() => spacesPage?.content ?? [], [spacesPage]);

  const [spaceId, setSpaceId] = useState(
    initSpaceId ? String(initSpaceId) : ''
  );
  const [chosenSlot, setSelectedSlot] = useState(null);
  const [recommendation, setRecommendation] = useState(null);
  const [recommendationMessage, setRecommendationMessage] = useState('');
  const [recommendationLoading, setRecommendationLoading] = useState(false);
  const recommendationRequest = useRef(null);
  const [srNoPeople, setSrNoPeople] = useState(String(initPeople));
  const capacityMessageId = React.useId();

  // AI 추천 시간 자동 선택 (availableSlots 로드 후)
  const aiSlotAppliedRef = React.useRef(false);

  const loadBuildings = useCallback(async () => {
    setBLoading(true);
    setBError('');
    try {
      const result = await contractApi.myContracts();
      if (!Array.isArray(result)) throw new Error('계약 정보를 불러오지 못했습니다.');
      setContracts(result.filter(c => c?.contractStatus?.toLowerCase() === 'active' && !c.buildingDeleted)
        .map(({ buildingId, buildingNm, buildingAddr, contractStart, contractEnd }) =>
          ({ buildingId, buildingNm, buildingAddr, contractStart, contractEnd })));
    } catch (e) {
      setBError(e?.message || '빌딩 조회 실패');
      setContracts(null);
    } finally {
      setBLoading(false);
    }
  }, []);

  const signedIn = Boolean(user);
  useEffect(() => {
    if (signedIn) loadBuildings();
  }, [loadBuildings, signedIn]);

  const buildingId = selectedBuilding?.buildingId;
  // Validate linked dates on the server. Avoid fetching known gaps during manual edits.
  const canLoadTimetable = !bLoading && (!outsideContract || manualDate === null);
  const targetSpaceId = !spaceKeyword && spaceListPage === 1 &&
    (!preferred?.buildingId || preferred.buildingId === buildingId) ? preferred?.spaceId : null;
  useEffect(() => {
    let ignore = false;
    setSelectedSlot(null);
    setSpacesPage(null);
    setSpacesError('');
    if (!buildingId || !date || !canLoadTimetable) {
      setSpacesLoading(false);
      return;
    }
    setSpacesLoading(true);
    const params = { buildingId: Number(buildingId), date };
    const loadSpaces = async () => {
      const page = await reservationApi.reservableSpaces({
        ...params, spaceName: spaceKeyword, page: spaceListPage,
        size: SPACES_PER_PAGE, sort: 'spaceId', direct: 'DESC',
      });
      const content = (page?.content ?? []).filter(space =>
        space.buildingId == null || space.buildingId === buildingId);
      if (ignore || !targetSpaceId || content.some(space => space.spaceId === targetSpaceId)) {
        return { ...page, content };
      }

      try {
        const suggested = await reservationApi.reservableSpace({ ...params, spaceId: targetSpaceId });
        if (suggested?.spaceId !== targetSpaceId || suggested.buildingId !== buildingId) {
          return { ...page, content };
        }
        return { ...page, content: [...content, suggested] };
      } catch (error) {
        if (!ignore && error?.status !== 404) {
          setSpacesError(toKoreanMessage(error, '공용공간 조회 실패'));
        }
        return { ...page, content };
      }
    };
    loadSpaces().then(page => {
      if (ignore) return;
      const totalPages = page?.totalPages ?? 0;
      setSpaceTotalPages(totalPages);
      if (spaceListPage > Math.max(totalPages, 1)) {
        setSpaceListPage(Math.max(totalPages, 1));
      } else {
        setSpacesPage(page);
      }
    }).catch(error => {
      if (!ignore) setSpacesError(toKoreanMessage(error, '공용공간 조회 실패'));
    }).finally(() => {
      if (!ignore) setSpacesLoading(false);
    });
    return () => { ignore = true; };
  }, [buildingId, date, canLoadTimetable, availabilityVersion, targetSpaceId, spaceListPage, spaceKeyword]);

  const missingTarget = Boolean(targetSpaceId && spacesPage &&
    !spaces.some(space => space.spaceId === targetSpaceId));
  useEffect(() => {
    if (!spacesPage) return;
    setSpaceId(current => {
      if (spaces.some(space => String(space.spaceId) === current)) return current;
      if (missingTarget || !spaces.length) return '';
      return String(targetSpaceId ?? spaces[0].spaceId);
    });
  }, [spaces, spacesPage, targetSpaceId, missingTarget]);

  const currentSpace = useMemo(
    () => spaces.find((s) => String(s.spaceId) === String(spaceId)),
    [spaces, spaceId]
  );
  const slots = currentSpace?.availableSlots ?? [];
  const [slotClock, setSlotClock] = useReservationSlotClock(slots);
  const availableSlots = slots.filter(slot => slotStartTime(slot) > slotClock);
  const selectedSlot = availableSlots.includes(chosenSlot) ? chosenSlot : null;
  const expiredSelection = chosenSlot && slotStartTime(chosenSlot) <= slotClock;
  const recommendedSlot = availableSlots.includes(recommendation) ? recommendation : null;

  const capacity = currentSpace?.spaceCapacity;
  const people = Number(srNoPeople);
  const exceedsCapacity = capacity != null && people > capacity;
  const validPeople = Number.isInteger(people) && people > 0 && !exceedsCapacity;

  const matchingRecommendationDate = Boolean(!spaceKeyword && spaceListPage === 1 &&
    manualDate === null && preferred?.startAt && preferred.endAt && spacesPage && date === initialDate &&
    (!preferred.buildingId || buildingId === preferred.buildingId));
  const suggestedSpace = spaces.find(space => space.spaceId === targetSpaceId);
  const suggestedSlot = matchingRecommendationDate && suggestedSpace?.availableSlots?.find(slot =>
    slotStartTime(slot) > slotClock &&
    slotStartTime(slot) === slotTimestamp(preferred.startAt) && slotTimestamp(slot.endAt) === slotTimestamp(preferred.endAt));
  const recommendationUnavailable = matchingRecommendationDate && !suggestedSlot && !selectedSlot;

  useEffect(() => {
    if (aiSlotAppliedRef.current || !matchingRecommendationDate) return;
    if (suggestedSlot && suggestedSpace?.spaceId !== currentSpace?.spaceId) return;
    aiSlotAppliedRef.current = true;
    if (suggestedSlot) setSelectedSlot(suggestedSlot);
  }, [currentSpace, suggestedSpace, suggestedSlot, matchingRecommendationDate]);

  useEffect(() => {
    setRecommendation(null);
    setRecommendationMessage('');
    setRecommendationLoading(false);
    return () => {
      recommendationRequest.current?.abort();
      recommendationRequest.current = null;
    };
  }, [buildingId, date, canLoadTimetable, spaceId, availabilityVersion, srNoPeople, spaceListPage, spaceKeyword]);

  const recommendSlot = async () => {
    if (!currentSpace || !validPeople || recommendationRequest.current) return;
    const request = new AbortController();
    recommendationRequest.current = request;
    setRecommendation(null);
    setRecommendationMessage('');
    setRecommendationLoading(true);
    try {
      const result = await reservationApi.recommendSpaceSlot({
        buildingId: Number(buildingId), spaceId: currentSpace.spaceId, date, srNoPeople: people,
      }, request.signal);
      if (request.signal.aborted) return;
      const results = result?.metadata?.recommendations;
      const now = Date.now();
      const match = Array.isArray(results) && availableSlots.find(slot => slotStartTime(slot) > now && results.some(result =>
        Number(result?.space_id) === Number(spaceId) &&
        Number(result.building_id) === Number(buildingId) &&
        slotTimestamp(result.start_at) === slotStartTime(slot) &&
        slotTimestamp(result.end_at) === slotTimestamp(slot.endAt)
      ));
      setRecommendation(match || null);
      if (!match) setRecommendationMessage('추천 시간이 없습니다. 시간표에서 직접 선택할 수 있습니다.');
    } catch {
      if (!request.signal.aborted) {
        setRecommendationMessage('AI 추천을 불러오지 못했습니다. 시간표에서 직접 선택해 예약할 수 있습니다.');
      }
    } finally {
      if (recommendationRequest.current === request) {
        recommendationRequest.current = null;
        setRecommendationLoading(false);
      }
    }
  };


  const submission = useSpaceReservationSubmission(user?.userId, () => {
    if (inlineMode && onSuccess) onSuccess();
    else nav('/me?tab=space&sub=list');
  }, () => {
    focusAfterRefresh.current = true;
    setSpacesPage(null);
    setSelectedSlot(null);
    setAvailabilityVersion(version => version + 1);
  });
  const { pending, loading: submitLoading, error: submitError } = submission;
  useLayoutEffect(() => {
    if (!focusAfterRefresh.current || spacesLoading || (!spacesPage && !spacesError)) return;
    if (spaces.length && !currentSpace) return;
    focusAfterRefresh.current = false;
    // A conflicting submission disables its button. Respect any focus move during the reload.
    if (submitError && (document.activeElement === document.body || document.activeElement?.disabled)) {
      (firstSlotButton.current ?? dateInput.current)?.focus();
    }
  }, [spacesLoading, spacesPage, spacesError, submitError, spaces.length, currentSpace]);

  const booking = canLoadTimetable && !spacesLoading && selectedBuilding && currentSpace && validPeople && availableSlots.includes(selectedSlot)
    ? {
        buildingId: Number(buildingId), spaceId: Number(spaceId), srStartAt: selectedSlot.startAt,
        srEndAt: selectedSlot.endAt, srNoPeople: people,
      }
    : null;
  const canSubmit = booking && (!pending || JSON.stringify(booking) === JSON.stringify(pending.body));

  const selectSlot = (slot) => {
    const now = Date.now();
    if (slotStartTime(slot) > now) {
      if (!pending) submission.clearError();
      setSelectedSlot(slot);
    } else setSlotClock(now);
  };

  const onSubmit = async (e) => {
    e.preventDefault();
    if (!canSubmit) return;
    const now = Date.now();
    if (slotStartTime(selectedSlot) <= now) {
      setSlotClock(now);
      return;
    }
    await submission.submit(booking, currentSpace.spaceNm);
  };

  const changeSpacePage = (page) => {
    setSelectedSlot(null);
    submission.clearError();
    setSpaceListPage(page);
  };

  const applySpaceSearch = (value) => {
    const keyword = value.trim();
    setSpaceSearch(keyword);
    if (keyword === spaceKeyword) return;
    changeSpacePage(1);
    setSpaceTotalPages(0);
    setSpaceKeyword(keyword);
  };

  const selectBuilding = (building) => {
    if (building.buildingId === buildingId) return;
    changeSpacePage(1);
    setSpaceTotalPages(0);
    setSpaceSearch('');
    setSpaceKeyword('');
    setSpaceId('');
    setPickedBuildingId(building.buildingId);
  };

  const selectDate = (nextDate) => {
    if (date === nextDate) return;
    // The selected space may be outside the first page of the new timetable.
    if (currentSpace && !spaceKeyword) {
      setPreferred({ buildingId, spaceId: currentSpace.spaceId });
    }
    changeSpacePage(spaceKeyword ? spaceListPage : 1);
    setSpaceTotalPages(0);
    setManualDate(nextDate);
  };

  const resetForm = () => {
    if (submitLoading) return;
    setPreferred(null);
    setPickedBuildingId(null);
    setSpaceId('');
    setSpaceSearch('');
    setSpaceKeyword('');
    setSpaceListPage(1);
    setSpaceTotalPages(0);
    setSpacesPage(null);
    setSelectedSlot(null);
    setSrNoPeople('1');
    setManualDate(null);
    if (!pending) submission.clearError();
    document.getElementById(buildingHeadingId)?.focus();
  };

  // ── 폼 내용 (공통) ──────────────────────────────────────────
  const formContent = (
    <form
      className={inlineMode ? styles.formInline : styles.form}
      onSubmit={onSubmit}
    >
      {pending && (
        <section className={styles.summaryBox} aria-label="이전 예약 신청" aria-busy={submitLoading}>
          <p className={styles.summaryTitle}>이전 예약 신청</p>
          <p className={styles.selectedHint}>
            {pending.spaceName || '공용공간'} · {slotMinute(pending.body.srStartAt).replace('T', ' ')}~
            {slotMinute(pending.body.srEndAt).slice(11)} · {pending.body.srNoPeople}명
          </p>
          <div className={styles.spaceSearch}>
            <button type="button" className={styles.refreshBtn} disabled={submitLoading} onClick={submission.check}>
              예약 결과 확인
            </button>
            {submission.canRetry && (
              <button type="button" className={styles.refreshBtn} disabled={submitLoading} onClick={() => submission.submit()}>
                같은 요청으로 다시 신청
              </button>
            )}
            <button type="button" className={styles.refreshBtn} disabled={submitLoading} onClick={submission.dismiss}>
              이전 신청 숨기기
            </button>
          </div>
          {submitError && <div role="alert" className={styles.submitError}>{submitError}</div>}
        </section>
      )}
      <section className={styles.section}>
        <div className={styles.sectionHead}>
          <h2 id={buildingHeadingId} tabIndex={-1} className={styles.sectionTitle}>건물 선택</h2>
          <button
            className={styles.refreshBtn}
            type="button"
            onClick={loadBuildings}
            disabled={bLoading}
          >
            {bLoading ? '조회중…' : '새로고침'}
          </button>
        </div>
        {bError && <p role="alert" className={styles.errMsg}>{bError}</p>}
        {!bLoading && buildings.length > 0 && initBuildingId && pickedBuildingId === initBuildingId && !selectedBuilding && (
          <p role="status" className={styles.mutedMsg}>
            이전 건물의 활성 계약이 없습니다. 예약할 건물을 다시 선택해 주세요.
          </p>
        )}
        {!bLoading && contracts && buildings.length === 0 && (
          <p role="alert" className={styles.errMsg}>예약할 수 있는 활성 계약 건물이 없습니다.</p>
        )}
        <BuildingSlotButtons
          buildings={buildings}
          labelledBy={buildingHeadingId}
          selectedId={selectedBuilding?.buildingId}
          onSelect={selectBuilding}
        />
        {selectedBuilding && (
          <p className={styles.selectedHint}>
            선택됨: <strong>{formatBuildingDisplay(selectedBuilding)}</strong>
          </p>
        )}
      </section>

      <section className={styles.section}>
        <h2 className={styles.sectionTitle}>공용공간 · 날짜 · 시간 선택</h2>
        <div className={styles.rowGroup}>
          <div className={styles.formGroup}>
            <label className={styles.label}>
              날짜
              <input
                ref={dateInput}
                className={styles.input}
                type="date"
                value={date}
                min={firstDay}
                max={lastDay}
                aria-describedby={periods ? dateHintId : undefined}
                onChange={(e) => selectDate(e.target.value)}
                disabled={!selectedBuilding || bLoading}
              />
            </label>
            {periods && (
              <div id={dateHintId} className={styles.contractDates}>
                계약 기간 내 이용일
                {periods.map(({ start, end }) => (
                  <span key={start}>{start === end ? start : start + ' ~ ' + end}</span>
                ))}
                {outsideContract && <span role="status">선택한 날짜는 계약 기간에 포함되지 않습니다.</span>}
              </div>
            )}
            {recoveryDay && (
              <button className={styles.refreshBtn} type="button" disabled={bLoading || submitLoading}
                onClick={() => {
                  selectDate(recoveryDay);
                  dateInput.current?.focus();
                }}>
                {recoveryDay} 시간표 보기
              </button>
            )}
          </div>
          <div className={styles.formGroup}>
            <label className={styles.label}>
              이용 인원{capacity != null && ` (최대 ${capacity}명)`}
              <input
                className={styles.input}
                type="number"
                min={1}
                max={capacity ?? undefined}
                value={srNoPeople}
                onChange={(e) => setSrNoPeople(e.target.value)}
                disabled={!selectedBuilding}
                aria-invalid={exceedsCapacity}
                aria-describedby={exceedsCapacity ? capacityMessageId : undefined}
                style={{ maxWidth: 100 }}
              />
            </label>
            {exceedsCapacity && (
              <p id={capacityMessageId} role="status" className={styles.errMsg}>
                최대 {capacity}명까지 예약할 수 있습니다.
              </p>
            )}
          </div>
        </div>
        <div className={styles.formGroup}>
          <label className={styles.label} htmlFor={spaceSearchId}>공용공간 이름 검색</label>
          <div className={styles.spaceSearch}>
            <input
              id={spaceSearchId}
              className={styles.input}
              type="search"
              maxLength={50}
              value={spaceSearch}
              disabled={!selectedBuilding || submitLoading}
              onChange={(e) => setSpaceSearch(e.target.value)}
              onKeyDown={(e) => {
                if (e.key !== 'Enter' || e.nativeEvent.isComposing) return;
                e.preventDefault();
                applySpaceSearch(spaceSearch);
              }}
            />
            <button type="button" className={styles.refreshBtn}
              disabled={!selectedBuilding || submitLoading}
              onClick={() => applySpaceSearch(spaceSearch)}>
              검색
            </button>
            {(spaceSearch || spaceKeyword) && (
              <button type="button" className={styles.refreshBtn}
                disabled={submitLoading}
                onClick={() => applySpaceSearch('')}>
                검색 초기화
              </button>
            )}
          </div>
          {spaceKeyword && spacesPage && (
            <p role="status" className={styles.mutedMsg}>
              {spacesPage.totalElements ? `공용공간 ${spacesPage.totalElements}개` : '검색 결과가 없습니다.'}
            </p>
          )}
        </div>
        {spacesLoading && <p role="status" className={styles.mutedMsg}>공용공간 조회 중…</p>}
        {spacesError && <p role="alert" className={styles.errMsg}>{spacesError}</p>}
        <div className={styles.formGroup}>
          <label className={styles.label} htmlFor={spaceSelectId}>공용공간 선택</label>
          {missingTarget && !spacesError && !currentSpace && (
            <p role="status" className={styles.mutedMsg}>
              이전 공간을 찾을 수 없습니다. 다른 공간을 선택해 주세요.
            </p>
          )}
          {targetSpaceId && currentSpace?.spaceId === targetSpaceId && (
            <p className={styles.autoSelectedBadge}>
              🛋️ 자동 선택: {currentSpace.spaceNm}
            </p>
          )}
          <select
            id={spaceSelectId}
            className={styles.select}
            value={spaceId}
            onChange={(e) => {
              setSelectedSlot(null);
              setSpaceId(e.target.value);
            }}
            disabled={!selectedBuilding || spacesLoading}
          >
            <option value="">선택하세요</option>
            {spaces.map((s) => (
              <option key={s.spaceId} value={s.spaceId}>
                {s.spaceNm ?? '공용공간'} (#{s.spaceId})
                {s.spaceCapacity != null && ` · 최대 ${s.spaceCapacity}명`}
              </option>
            ))}
          </select>
          {spaceTotalPages > 1 && (
            <div className={styles.spacePager} role="group" aria-label="공용공간 목록 페이지">
              <button type="button" className={styles.refreshBtn}
                aria-label="이전 공간 목록"
                disabled={spacesLoading || submitLoading || spaceListPage === 1}
                onClick={() => changeSpacePage(spaceListPage - 1)}>
                이전
              </button>
              <span aria-live="polite">{spaceListPage} / {spaceTotalPages} 페이지</span>
              <button type="button" className={styles.refreshBtn}
                aria-label="다음 공간 목록"
                disabled={spacesLoading || submitLoading || spaceListPage >= spaceTotalPages}
                onClick={() => changeSpacePage(spaceListPage + 1)}>
                다음
              </button>
            </div>
          )}
        </div>
        <div className={styles.formGroup}>
          <span id={timeLabelId} className={styles.label}>예약 가능 시간</span>
          {suggestedSlot && selectedSlot === suggestedSlot && (
            <p className={styles.autoSelectedBadge}>
              🤖 AI 추천 시간 자동 선택: {slotMinute(selectedSlot.startAt).slice(11)} ~ {slotMinute(selectedSlot.endAt).slice(11)}
            </p>
          )}
          {recommendationUnavailable && (
            <p role="status" className={styles.mutedMsg}>
              추천 시간이 더 이상 예약 가능하지 않습니다. 최신 시간표에서 다른 시간을 선택해 주세요.
            </p>
          )}
          <button
            type="button"
            className={styles.refreshBtn}
            onClick={recommendSlot}
            disabled={spacesLoading || !availableSlots.length || !validPeople || recommendationLoading}
          >
            {recommendationLoading ? '추천 확인 중…' : 'AI 시간 추천'}
          </button>
          {recommendationMessage && (
            <p role="status" className={styles.mutedMsg}>{recommendationMessage}</p>
          )}
          {recommendedSlot && (
            <button
              type="button"
              className={styles.refreshBtn}
              onClick={() => selectSlot(recommendedSlot)}
            >
              추천 시간 선택 · {recommendedSlot.label}
            </button>
          )}
          {expiredSelection && (
            <p role="status" className={styles.mutedMsg}>
              선택한 시간이 시작되었습니다. 다른 시간을 선택해 주세요.
            </p>
          )}
          <TimeSlotButtons
            slots={availableSlots}
            firstButtonRef={firstSlotButton}
            labelledBy={timeLabelId}
            selectedKey={selectedSlot ? String(selectedSlot.startAt) : ''}
            onSelect={selectSlot}
          />
        </div>
      </section>

      {selectedSlot && currentSpace && (
        <div className={styles.summaryBox}>
          <p className={styles.summaryTitle}>📋 예약 요약</p>
          <div className={styles.summaryGrid}>
            <span>건물</span>
            <span>{formatBuildingDisplay(selectedBuilding)}</span>
            <span>공용공간</span>
            <span>{currentSpace.spaceNm}</span>
            <span>날짜</span>
            <span>{date}</span>
            <span>시간</span>
            <span>
              {slotMinute(selectedSlot.startAt).slice(11)} ~{' '}
              {slotMinute(selectedSlot.endAt).slice(11)}
            </span>
            <span>인원</span>
            <span>{srNoPeople}명</span>
          </div>
        </div>
      )}

      {!pending && submitError && (
        <div role="alert" className={styles.submitError}>{submitError}</div>
      )}
      <div className={styles.btnRow}>
        <button
          type="button"
          className={styles.cancelBtn}
          onClick={inlineMode ? resetForm : () => nav(-1)}
          disabled={inlineMode && submitLoading}
        >
          {inlineMode ? '초기화' : '취소'}
        </button>
        <button
          type="submit"
          className={styles.submitBtn}
          disabled={!canSubmit || submitLoading}
        >
          {submitLoading ? '예약 중…' : '📅 예약 확정'}
        </button>
      </div>

    </form>
  );

  // ── 인라인 모드: 래퍼 없이 바로 폼 반환 ──────────────────────
  if (inlineMode) {
    if (authLoading)
      return (
        <div className={styles.centerBox}>
          <span className={styles.spinner} />
        </div>
      );
    if (!user)
      return (
        <div className={styles.centerBox}>
          <p className={styles.errMsg}>
            🔒 공용공간 예약은 로그인 후 이용 가능합니다.
          </p>
        </div>
      );
    return formContent;
  }

  // ── 독립 페이지 모드 ──────────────────────────────────────────
  if (authLoading) {
    return (
      <div className={styles.page}>
        <Header />
        <div className={styles.centerBox}>
          <span className={styles.spinner} />
        </div>
        <Footer />
      </div>
    );
  }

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
        <h1 className={styles.pageTitle}>🛋️ 공용공간 예약</h1>
        <button
          className={styles.listLink}
          type="button"
          onClick={() => nav('/me?tab=space&sub=list')}
        >
          내 예약 목록
        </button>
      </div>
      {formContent}
      <Footer />
    </div>
  );
}
