// features/reservation/pages/TourReservationCreate.jsx
import React, { useCallback, useEffect, useId, useMemo, useRef, useState } from 'react';
import { useNavigate, useSearchParams } from 'react-router-dom';

import { propertyApi } from '../../property/api/propertyApi';
import { reservationApi } from '../api/reservationApi';
import { clearPendingTourRequest, readPendingTourRequest, rememberPendingTourRequest } from '../api/pendingTourRequest';
import Header from '../../../app/layouts/components/Header';
import Footer from '../../../app/layouts/components/Footer';

import BuildingSlotButtons from '../components/BuildingSlotButtons';
import TimeSlotButtons from '../components/TimeSlotButtons';
import styles from './TourReservationCreate.module.css';
import { toKoreanMessage } from '../../../app/http/errorMapper';
import { formatBuildingDisplay } from '../../../shared/utils/branchLabel';
import { currentSeoulDate } from '../../../shared/utils/seoulMonth';
import { newRequestId } from '../../../shared/utils/requestId';
import useReservationSlotClock, { slotStartTime } from '../hooks/useReservationSlotClock';
import { slotMinute, slotTimestamp } from '../utils/slotTime';
import { readTourBookingLink, tourBookingPrefill } from '../utils/bookingLink';
import {
  validatePhone,
  validateTourPwd,
} from '../../../shared/utils/validators';

const BUILDINGS_PER_PAGE = 50;
const ROOMS_PER_PAGE = 200;
const EMPTY_SLOTS = [];
const EMPTY_DIRECTORY = { buildings: [], linkedBuildingId: null, linkedRoom: null };

function positiveId(value) {
  const parsed = Number(value);
  return Number.isSafeInteger(parsed) && parsed > 0 ? parsed : null;
}

function matchesTimetable(response, query) {
  if (response?.buildingId != null && positiveId(response.buildingId) !== query.buildingId) return false;
  if (response?.roomId != null && positiveId(response.roomId) !== query.roomId) return false;
  return Array.isArray(response?.availableSlots) && response.availableSlots.every(slot => {
    const start = slotMinute(slot?.startAt);
    const end = slotMinute(slot?.endAt);
    return start.slice(0, 10) === query.date && end.slice(0, 10) === query.date && start < end;
  });
}

export default function TourReservationCreate({
  initialBuildingId = null,
  initialRoomId: propRoomId = '',
  initialDate = null, // AI 추천: 자동 선택할 날짜 (YYYY-MM-DD)
  initialSlotStartAt = null, // AI 추천: 자동 선택할 시작 시간
  initialSlotEndAt = null, // AI 추천: 자동 선택할 종료 시간
  ...props
}) {
  const [params] = useSearchParams();
  const fromProps = props.inlineMode || initialBuildingId != null || propRoomId !== '' ||
    initialDate != null || initialSlotStartAt != null || initialSlotEndAt != null;
  const link = fromProps ? tourBookingPrefill({
    buildingId: initialBuildingId, roomId: propRoomId === '' ? null : propRoomId, date: initialDate,
    startAt: initialSlotStartAt, endAt: initialSlotEndAt,
  }) : readTourBookingLink(params);
  const {
    buildingId: requestedBuilding = null, roomId: requestedRoom = null, date: initDate = null,
    startAt: initSlotStartAt, endAt: initSlotEndAt,
  } = link ?? {};
  const linkKey = JSON.stringify([requestedBuilding, requestedRoom, initDate, initSlotStartAt, initSlotEndAt]);

  return <TourReservationForm
    key={linkKey}
    requestedBuilding={requestedBuilding}
    requestedRoom={requestedRoom}
    initDate={initDate}
    initSlotStartAt={initSlotStartAt}
    initSlotEndAt={initSlotEndAt}
    {...props}
  />;
}

function TourReservationForm({
  inlineMode = false,
  onSuccess,
  onClose,
  onGoList,
  requestedBuilding,
  requestedRoom,
  initDate,
  initSlotStartAt,
  initSlotEndAt,
}) {
  const nav = useNavigate();

  // 빌딩 목록
  const [directory, setDirectory] = useState(EMPTY_DIRECTORY);
  const [buildingPage, setBuildingPage] = useState(1);
  const [buildingPageCount, setBuildingPageCount] = useState(1);
  const [directoryVersion, setDirectoryVersion] = useState(0);
  const [bLoading, setBLoading] = useState(true);
  const [bError, setBError] = useState('');
  const [pickedBuildingId, setPickedBuildingId] = useState(undefined);
  const { buildings, linkedBuildingId, linkedRoom } = directory;
  const followLink = pickedBuildingId === undefined;
  const selectedBuildingId = followLink ? linkedBuildingId : pickedBuildingId;
  const selectedBuilding = buildings.find(building => Number(building.buildingId) === selectedBuildingId);
  const buildingId = positiveId(selectedBuilding?.buildingId);

  // rooms
  const [roomPage, setRoomPage] = useState(1);
  const [roomPageCount, setRoomPageCount] = useState(1);
  const [roomsPage, setRoomsPage] = useState(null);
  const [roomsLoading, setRoomsLoading] = useState(false);
  const [roomsError, setRoomsError] = useState('');
  const rooms = roomsPage?.buildingId === buildingId && roomsPage.number === roomPage ? roomsPage.content : [];

  // slot
  const today = currentSeoulDate();
  const [chosenDate, setChosenDate] = useState(initDate);
  const date = chosenDate ?? today;
  const [roomId, setRoomId] = useState('');
  const roomSelectId = useId();
  const dateInputId = useId();
  const timeLabelId = useId();
  const roomIsAvailable = !roomsLoading && rooms.some(room => String(room.roomId) === roomId);
  const [availabilityVersion, setAvailabilityVersion] = useState(0);
  const query = useMemo(() => buildingId && roomIsAvailable && date
    ? { buildingId, roomId: Number(roomId), date } : null, [buildingId, roomId, roomIsAvailable, date]);
  const [timetable, setTimetable] = useState(null);
  const current = timetable?.query === query && timetable.version === availabilityVersion ? timetable : null;
  const slotsLoading = Boolean(query && !current);
  const slotsError = current?.error;
  const slots = current?.slots ?? EMPTY_SLOTS;
  const [chosenSlot, setSelectedSlot] = useState(null);
  const [slotClock, setSlotClock] = useReservationSlotClock(slots);
  const availableSlots = useMemo(() => slots.filter(slot => slotStartTime(slot) > slotClock), [slots, slotClock]);
  const selectedSlot = availableSlots.includes(chosenSlot) ? chosenSlot : null;
  const expiredSelection = chosenSlot && slotStartTime(chosenSlot) <= slotClock;

  const [form, setForm] = useState({ tourNm: '', tourTel: '', tourPwd: '' });
  const [confirmOpen, setConfirmOpen] = useState(false);
  const [submitError, setSubmitError] = useState('');

  // AI 추천 슬롯 자동 선택 (slots 로드 후 한 번만 적용)
  const aiSlotAppliedRef = React.useRef(false);

  const loadBuildings = () => setDirectoryVersion(version => version + 1);
  const resetBuildingSelection = useCallback(nextBuildingId => {
    setPickedBuildingId(nextBuildingId);
    setRoomPage(1);
    setRoomPageCount(1);
    setRoomId('');
    setRoomsPage(null);
    setRoomsLoading(false);
    setRoomsError('');
    setSelectedSlot(null);
    setConfirmOpen(false);
  }, []);
  const selectBuilding = building => {
    const nextBuildingId = positiveId(building.buildingId);
    if (nextBuildingId !== buildingId) resetBuildingSelection(nextBuildingId);
  };
  const showBuildingPage = nextPage => {
    if (bLoading || nextPage < 1 || nextPage > buildingPageCount) return;
    resetBuildingSelection(null);
    setDirectory(EMPTY_DIRECTORY);
    setBLoading(true);
    setBError('');
    setBuildingPage(nextPage);
  };
  const selectRoom = event => {
    setRoomId(event.target.value);
    if (event.target.value) setRoomsError('');
  };

  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    setBLoading(true);
    setBError('');
    async function load() {
      const [page, room] = await Promise.allSettled([
        propertyApi.getBuildings({
          page: buildingPage, size: BUILDINGS_PER_PAGE, sort: 'buildingId', direct: 'DESC',
        }, signal),
        buildingPage === 1 && !requestedBuilding && requestedRoom
          ? propertyApi.getRoomDetail(requestedRoom, signal) : null,
      ]);
      if (signal.aborted) return;
      if (page.status === 'fulfilled') {
        const lastPage = Math.max(1, page.value?.totalPages ?? 1);
        setBuildingPageCount(lastPage);
        if (buildingPage > lastPage) {
          resetBuildingSelection(null);
          setDirectory(EMPTY_DIRECTORY);
          setBuildingPage(lastPage);
          return;
        }
      }
      const options = page.value?.content ?? [];
      let message = page.status === 'rejected' ? toKoreanMessage(page.reason, '건물 조회 실패') : '';
      const targetId = buildingPage === 1 ? requestedBuilding ?? positiveId(room.value?.buildingId) : null;
      if (targetId && !options.some(item => Number(item.buildingId) === targetId)) {
        try {
          const target = await propertyApi.getBuildingDetail(targetId, signal);
          if (signal.aborted) return;
          if (positiveId(target?.buildingId) === targetId) {
            setDirectory({ buildings: [target, ...options], linkedBuildingId: targetId, linkedRoom: room.value });
            setBError(message);
            return;
          }
          message = '추천 건물을 찾을 수 없습니다. 목록에서 건물을 선택해 주세요.';
        } catch (error) {
          if (signal.aborted) return;
          message = toKoreanMessage(error, '추천 건물을 불러오지 못했습니다.');
        }
      } else if (buildingPage === 1 && requestedRoom && !targetId) {
        message = toKoreanMessage(room.reason, '추천 방을 찾을 수 없습니다. 목록에서 건물을 선택해 주세요.');
      }
      setDirectory({ buildings: options, linkedBuildingId: targetId, linkedRoom: room.value });
      setBError(message);
    }
    load().catch(error => {
      if (!signal.aborted) setBError(toKoreanMessage(error, '건물 조회 실패'));
    }).finally(() => {
      if (!signal.aborted) setBLoading(false);
    });
    return () => controller.abort();
  }, [requestedBuilding, requestedRoom, directoryVersion, buildingPage, resetBuildingSelection]);

  // 빌딩 선택 → 방 목록 로드
  useEffect(() => {
    if (!buildingId) return;
    const controller = new AbortController();
    setRoomsLoading(true);
    setRoomsError('');
    setRoomsPage(null);
    setSelectedSlot(null);
    const preferred = roomPage === 1 && followLink && buildingId === linkedBuildingId ? requestedRoom : null;
    async function load() {
      const page = await reservationApi.reservableRooms({
        buildingId, page: roomPage, size: ROOMS_PER_PAGE, sort: 'roomNo', direct: 'ASC',
      }, controller.signal);
      if (controller.signal.aborted) return;
      const lastPage = Math.max(1, page?.totalPages ?? 1);
      setRoomPageCount(lastPage);
      if (roomPage > lastPage) {
        setRoomPage(lastPage);
        return;
      }
      let options = page?.content ?? [];
      let room = preferred ? options.find(option => positiveId(option.roomId) === preferred) : options[0];
      if (preferred && !room) {
        try {
          const target = linkedRoom ?? await propertyApi.getRoomDetail(preferred, controller.signal);
          if (controller.signal.aborted) return;
          if (positiveId(target?.roomId) === preferred && positiveId(target?.buildingId) === buildingId
              && target.roomSt === 'available') {
            room = target;
            options = [target, ...options];
          }
        } catch (error) {
          if (controller.signal.aborted) return;
          if (error?.status !== 404) setRoomsError(toKoreanMessage(error, '추천 방을 불러오지 못했습니다.'));
        }
        if (!room) setRoomsError(message => message || '추천 방은 현재 예약할 수 없습니다. 다른 방을 선택해 주세요.');
      }
      setRoomId(previous => options.some(option => String(option.roomId) === previous)
        ? previous : room ? String(room.roomId) : '');
      setRoomsPage({ buildingId, number: roomPage, content: options });
    }
    load().catch(error => {
      if (!controller.signal.aborted) setRoomsError(toKoreanMessage(error, '방 조회 실패'));
    }).finally(() => {
      if (!controller.signal.aborted) setRoomsLoading(false);
    });
    return () => controller.abort();
  }, [buildingId, linkedBuildingId, requestedRoom, linkedRoom, directoryVersion, roomPage, followLink]);

  // roomId/date/building 변경 → slots 조회
  useEffect(() => {
    setSubmitError('');
    setConfirmOpen(false);
    aiSlotAppliedRef.current = false;
  }, [buildingId, roomId, date, roomPage]);

  useEffect(() => {
    setSelectedSlot(null);
    if (!query) return;
    const controller = new AbortController();
    reservationApi.reservableTourSlots(query, controller.signal).then(response => {
      if (controller.signal.aborted) return;
      if (!matchesTimetable(response, query)) throw new Error('선택한 방과 날짜의 시간표를 확인할 수 없습니다.');
      setSlotClock(Date.now());
      setTimetable({ query, version: availabilityVersion, slots: response.availableSlots });
    }).catch(error => {
      if (controller.signal.aborted) return;
      setTimetable({ query, version: availabilityVersion, error: error?.message || '시간표 조회 실패' });
    });
    return () => controller.abort();
  }, [query, availabilityVersion, setSlotClock]);

  // 추천과 같은 방에서 조회한 시간표에 시작·종료 시각이 모두 일치할 때만 선택
  const isLinkedRoom = followLink && requestedRoom === positiveId(roomId)
    && requestedRoom !== null && buildingId === linkedBuildingId;
  const hasSuggestion = Boolean(isLinkedRoom && date === initDate && initSlotStartAt && initSlotEndAt);
  const suggestedSlot = hasSuggestion && availableSlots.find(slot =>
    slotStartTime(slot) === slotTimestamp(initSlotStartAt)
    && slotTimestamp(slot.endAt) === slotTimestamp(initSlotEndAt));
  useEffect(() => {
    if (!suggestedSlot || aiSlotAppliedRef.current) return;
    setSelectedSlot(suggestedSlot);
    aiSlotAppliedRef.current = true;
  }, [suggestedSlot]);

  useEffect(() => {
    if (expiredSelection) setConfirmOpen(false);
  }, [expiredSelection]);

  const canSubmit = useMemo(() => {
    if (!selectedBuilding?.buildingId) return false;
    if (!roomIsAvailable) return false;
    if (slotsLoading || !selectedSlot) return false;
    if (!form.tourNm || !form.tourTel || !form.tourPwd) return false;
    if (form.tourNm.trim().length < 2) return false;
    if (!/^01[016789]\d{7,8}$/.test(form.tourTel.replace(/-/g, '')))
      return false;
    if (!/^[0-9]{4}$/.test(form.tourPwd)) return false;
    return true;
  }, [selectedBuilding, roomIsAvailable, slotsLoading, selectedSlot, form]);

  const getFormError = () => {
    if (!form.tourNm || form.tourNm.trim().length < 2)
      return '방문자 이름을 2자 이상 입력해주세요.';
    const telErr = validatePhone(form.tourTel);
    if (telErr) return telErr;
    const pwdErr = validateTourPwd(form.tourPwd);
    if (pwdErr) return pwdErr;
    return '';
  };

  const [submitLoading, setSubmitLoading] = useState(false);
  const submitRef = useRef(false);
  const submittedTour = useRef(null);
  const hasPendingTour = Boolean(readPendingTourRequest());

  const doCreateTourReservation = async () => {
    if (submitRef.current || !canSubmit) return;
    const now = Date.now();
    if (slotStartTime(selectedSlot) <= now) {
      setSlotClock(now);
      return;
    }
    submitRef.current = true;
    setSubmitLoading(true);
    setSubmitError('');
    try {
      const booking = {
        buildingId: Number(selectedBuilding.buildingId),
        roomId: Number(roomId),
        tourStartAt: selectedSlot.startAt,
        tourEndAt: selectedSlot.endAt,
        tourNm: form.tourNm,
        tourTel: form.tourTel,
        tourPwd: form.tourPwd,
      };
      const signature = JSON.stringify(booking);
      if (submittedTour.current?.signature !== signature) {
        submittedTour.current = { signature, key: newRequestId() };
      }
      const idempotencyKey = submittedTour.current.key;
      rememberPendingTourRequest(idempotencyKey);
      await reservationApi.createTourReservation({ ...booking, idempotencyKey });
      clearPendingTourRequest(idempotencyKey);
      submittedTour.current = null;
      if (inlineMode && onSuccess) {
        onSuccess();
      } else {
        nav('/reservations/tour/list');
      }
    } catch (e) {
      if (e?.status === 400 || e?.status === 409) clearPendingTourRequest(submittedTour.current?.key);
      setSubmitError(!e?.status || e.status >= 500
        ? '예약 결과를 확인하지 못했습니다. 같은 내용으로 다시 신청하면 기존 접수 결과를 확인할 수 있습니다.'
        : toKoreanMessage(e));
      if (['TOUR_RSV_409_1', 'TOUR_RSV_409_STARTED'].includes(e?.errorCode)) {
        aiSlotAppliedRef.current = true;
        setSelectedSlot(null);
        setAvailabilityVersion(version => version + 1);
      }
    } finally {
      submitRef.current = false;
      setSubmitLoading(false);
    }
  };

  const onSubmit = async (e) => {
    e.preventDefault();
    if (!canSubmit) return;
    const now = Date.now();
    if (slotStartTime(selectedSlot) <= now) {
      setSlotClock(now);
      return;
    }
    const formErr = getFormError();
    if (formErr) {
      setSubmitError(formErr);
      return;
    }
    setConfirmOpen(true);
  };

  const selectedRoomInfo = rooms.find(
    (r) => String(r.roomId) === String(roomId)
  );
  const reservationMessage = submitError || (expiredSelection ? '선택한 방문 시간이 시작되었습니다. 다른 시간을 선택해 주세요.' : '');

  const buildingPicker = (
    <section className={styles.section} aria-busy={bLoading}>
      <div className={styles.sectionHead}>
        <h2 className={styles.sectionTitle}>1. 건물 선택</h2>
        <button className={styles.refreshBtn} type="button" onClick={loadBuildings} disabled={bLoading}>
          {bLoading ? '조회중…' : '새로고침'}
        </button>
      </div>
      {bError && <p className={styles.errMsg} role="alert">{bError}</p>}
      {buildingPageCount > 1 && (
        <nav className={styles.pageControls} aria-label="건물 목록 페이지">
          <button className={styles.refreshBtn} type="button"
            aria-disabled={bLoading || buildingPage <= 1} onClick={() => showBuildingPage(buildingPage - 1)}>
            이전 건물 목록
          </button>
          <span aria-live="polite">{buildingPage} / {buildingPageCount}</span>
          <button className={styles.refreshBtn} type="button"
            aria-disabled={bLoading || buildingPage >= buildingPageCount} onClick={() => showBuildingPage(buildingPage + 1)}>
            다음 건물 목록
          </button>
        </nav>
      )}
      {buildings.length > 0 && (
        <BuildingSlotButtons buildings={buildings} selectedId={selectedBuilding?.buildingId} onSelect={selectBuilding} />
      )}
      {!buildings.length && !bLoading && !bError && <p className={styles.mutedMsg}>표시할 건물이 없습니다.</p>}
      {selectedBuilding && (
        <p className={styles.selectedHint}>
          선택됨: <strong>{formatBuildingDisplay(selectedBuilding)}</strong>
        </p>
      )}
    </section>
  );

  const roomPicker = (
    <div className={styles.formGroup}>
      {roomsLoading && <p className={styles.mutedMsg}>방 목록 조회 중…</p>}
      {roomsError && <p className={styles.errMsg} role="alert">{roomsError}</p>}
      <label className={styles.label} htmlFor={roomSelectId}>방 선택</label>
      {selectedRoomInfo && (
        <p className={styles.autoSelectedBadge}>🏠 자동 선택: {selectedRoomInfo.roomNo}호</p>
      )}
      <select
        className={styles.select}
        id={roomSelectId}
        value={roomId}
        onChange={selectRoom}
        disabled={!selectedBuilding || roomsLoading}
      >
        <option value="">선택하세요</option>
        {rooms.map(room => <option key={room.roomId} value={room.roomId}>{room.roomNo}호</option>)}
      </select>
      {roomPageCount > 1 && (
        <nav className={styles.pageControls} aria-label="방 목록 페이지">
          <button
            className={styles.refreshBtn}
            type="button"
            disabled={roomsLoading || roomPage <= 1}
            onClick={() => setRoomPage(roomPage - 1)}
          >
            이전 방 목록
          </button>
          <span aria-live="polite">{roomPage} / {roomPageCount}</span>
          <button
            className={styles.refreshBtn}
            type="button"
            disabled={roomsLoading || roomPage >= roomPageCount}
            onClick={() => setRoomPage(roomPage + 1)}
          >
            다음 방 목록
          </button>
        </nav>
      )}
    </div>
  );

  const timePicker = (
    <div className={styles.formGroup} aria-busy={slotsLoading}>
      <div id={timeLabelId} className={styles.label}>
        예약 가능 시간 {slotsLoading && <span className={styles.mutedInline}>(조회중…)</span>}
      </div>
      {slotsError ? (
        <>
          <p className={styles.errMsg} role="alert">{slotsError}</p>
          <button type="button" className={styles.refreshBtn}
            onClick={() => setAvailabilityVersion(version => version + 1)}>
            시간표 다시 조회
          </button>
        </>
      ) : current && (
        <>
          {suggestedSlot && selectedSlot === suggestedSlot && (
            <p className={styles.autoSelectedBadge}>
              🤖 AI 추천 시간 자동 선택: {slotMinute(selectedSlot.startAt).slice(11)} ~{' '}
              {slotMinute(selectedSlot.endAt).slice(11)}
            </p>
          )}
          {hasSuggestion && !suggestedSlot && !chosenSlot && !submitError && (
            <p className={styles.mutedMsg} role="status">
              추천한 방문 시간은 현재 예약할 수 없습니다. 다른 날짜나 시간을 선택해 주세요.
            </p>
          )}
          <TimeSlotButtons
            labelledBy={timeLabelId}
            slots={availableSlots}
            selectedKey={selectedSlot ? String(selectedSlot.startAt) : ''}
            onSelect={setSelectedSlot}
          />
        </>
      )}
    </div>
  );

  // ── 인라인 모드: 팝업 안에서 폼만 렌더 ───────────────────────
  if (inlineMode) {
    return (
      <form
        className={inlineMode ? styles.formInline : styles.form}
        onSubmit={onSubmit}
      >
        {inlineMode && (
          <div className={styles.inlineTopBar}>
            <button
              type="button"
              className={styles.listLink}
              onClick={() => onGoList ? onGoList() : nav('/reservations/tour/list')}
            >
              {hasPendingTour ? '이전 신청 확인' : '📋 예약 조회'}
            </button>
          </div>
        )}
        {/* ── 1. 건물 선택 ── */}
        {buildingPicker}

        {/* ── 2. 방 · 날짜 · 슬롯 ── */}
        <section className={styles.section}>
          <h2 className={styles.sectionTitle}>2. 방 · 날짜 · 시간 선택</h2>

          <div className={styles.rowGroup}>
            <div className={styles.formGroup}>
              <label className={styles.label} htmlFor={dateInputId}>날짜</label>
              <input
                className={styles.input}
                id={dateInputId}
                type="date"
                value={date}
                min={today}
                onChange={(e) => setChosenDate(e.target.value)}
                disabled={!selectedBuilding}
              />
            </div>
          </div>

          {roomPicker}

          {timePicker}
        </section>

        {/* ── 3. 예약자 정보 ── */}
        <section className={styles.section}>
          <h2 className={styles.sectionTitle}>3. 예약자 정보</h2>
          <div className={styles.rowGroup}>
            <div className={styles.formGroup}>
              <label className={styles.label}>이름 *</label>
              <input
                className={styles.input}
                type="text"
                placeholder="방문자 이름"
                value={form.tourNm}
                onChange={(e) =>
                  setForm((p) => ({ ...p, tourNm: e.target.value }))
                }
                disabled={!selectedBuilding}
              />
            </div>
            <div className={styles.formGroup}>
              <label className={styles.label}>연락처 *</label>
              <input
                className={styles.input}
                type="tel"
                placeholder="010-0000-0000"
                value={form.tourTel}
                onChange={(e) =>
                  setForm((p) => ({ ...p, tourTel: e.target.value }))
                }
                disabled={!selectedBuilding}
              />
            </div>
          </div>
          <div className={styles.formGroup}>
            <label className={styles.label}>예약 비밀번호 (숫자 4자리) *</label>
            <input
              className={styles.input}
              type="password"
              placeholder="조회·취소 시 사용"
              value={form.tourPwd}
              maxLength={4}
              pattern="\d{4}"
              onChange={(e) =>
                setForm((p) => ({ ...p, tourPwd: e.target.value }))
              }
              disabled={!selectedBuilding}
              style={{ maxWidth: 180 }}
            />
            <p className={styles.inputHint}>예약 조회 및 취소 시 사용합니다.</p>
          </div>
        </section>

        {/* 예약 요약 */}
        {selectedSlot && selectedRoomInfo && (
          <div className={styles.summaryBox}>
            <p className={styles.summaryTitle}>📋 예약 요약</p>
            <div className={styles.summaryGrid}>
              <span>건물</span>
              <span>{formatBuildingDisplay(selectedBuilding)}</span>
              <span>방</span>
              <span>{`${selectedRoomInfo.roomNo}호`}</span>
              <span>날짜</span>
              <span>{date}</span>
              <span>시간</span>
              <span>
                {slotMinute(selectedSlot.startAt).slice(11)} ~{' '}
                {slotMinute(selectedSlot.endAt).slice(11)}
              </span>
            </div>
          </div>
        )}

        {reservationMessage && (
          <div className={styles.submitError} role="alert">⚠️ {reservationMessage}</div>
        )}

        <div className={styles.btnRow}>
          <button
            type="button"
            className={styles.cancelBtn}
            onClick={() => (inlineMode ? onClose?.() : nav(-1))}
          >
            취소
          </button>
          <button
            type="submit"
            className={styles.submitBtn}
            disabled={!canSubmit}
          >
            📅 예약 신청
          </button>
        </div>

        {/* 예약 확인 다이얼로그 */}
        {confirmOpen && selectedSlot && (
          <div
            style={{
              position: 'fixed',
              inset: 0,
              background: 'rgba(0,0,0,0.45)',
              zIndex: 2000,
              display: 'flex',
              alignItems: 'center',
              justifyContent: 'center',
            }}
          >
            <div
              style={{
                background: '#fff',
                borderRadius: '16px',
                padding: '32px 28px',
                boxShadow: '0 8px 32px rgba(0,0,0,0.18)',
                minWidth: '300px',
                textAlign: 'center',
              }}
            >
              <p
                style={{
                  margin: '0 0 8px',
                  fontSize: '16px',
                  fontWeight: '800',
                  color: '#2d2416',
                }}
              >
                예약을 신청하시겠습니까?
              </p>
              {selectedSlot && selectedRoomInfo && (
                <p
                  style={{
                    margin: '0 0 20px',
                    fontSize: '13px',
                    color: '#7a6a50',
                  }}
                >
                  {formatBuildingDisplay(selectedBuilding) || '-'} {'>'}{' '}
                  {`${selectedRoomInfo.roomNo}호`} · {date} ·{' '}
                  {slotMinute(selectedSlot.startAt).slice(11)}~
                  {slotMinute(selectedSlot.endAt).slice(11)}
                </p>
              )}
              <div
                style={{
                  display: 'flex',
                  gap: '12px',
                  justifyContent: 'center',
                }}
              >
                <button
                  type="button"
                  style={{
                    minWidth: '80px',
                    height: '40px',
                    borderRadius: '10px',
                    border: '1.5px solid #ccc',
                    background: '#fff',
                    color: '#666',
                    fontWeight: '700',
                    cursor: 'pointer',
                  }}
                  onClick={() => setConfirmOpen(false)}
                >
                  아니오
                </button>
                <button
                  type="button"
                  style={{
                    minWidth: '80px',
                    height: '40px',
                    borderRadius: '10px',
                    border: 0,
                    background: '#c58a3a',
                    color: '#fff',
                    fontWeight: '700',
                    cursor: 'pointer',
                  }}
                  disabled={submitLoading}
                  onClick={() => {
                    setConfirmOpen(false);
                    doCreateTourReservation();
                  }}
                >
                  {submitLoading ? '신청 중…' : '예'}
                </button>
              </div>
            </div>
          </div>
        )}
      </form>
    );
  }

  // ── 독립 페이지 모드 ─────────────────────────────────────────
  return (
    <div className={styles.page}>
      <Header />
      {/* 헤더 */}
      <div className={styles.topBar}>
        <button
          className={styles.backBtn}
          type="button"
          onClick={() => nav(-1)}
        >
          ←
        </button>
        <h1 className={styles.pageTitle}>📅 방문 예약</h1>
        <button
          className={styles.listLink}
          type="button"
          onClick={() => nav('/reservations/tour/list')}
        >
          {hasPendingTour ? '이전 신청 확인' : '내 예약 조회'}
        </button>
      </div>

      <form className={styles.form} onSubmit={onSubmit}>
        {/* ── 1. 건물 선택 ── */}
        {buildingPicker}

        {/* ── 2. 방 · 날짜 · 슬롯 ── */}
        <section className={styles.section}>
          <h2 className={styles.sectionTitle}>2. 방 · 날짜 · 시간 선택</h2>

          <div className={styles.rowGroup}>
            <div className={styles.formGroup}>
              <label className={styles.label} htmlFor={dateInputId}>날짜</label>
              <input
                className={styles.input}
                id={dateInputId}
                type="date"
                value={date}
                min={today}
                onChange={(e) => setChosenDate(e.target.value)}
                disabled={!selectedBuilding}
              />
            </div>
          </div>

          {roomPicker}

          {timePicker}
        </section>

        {/* ── 3. 예약자 정보 ── */}
        <section className={styles.section}>
          <h2 className={styles.sectionTitle}>3. 예약자 정보</h2>
          <div className={styles.rowGroup}>
            <div className={styles.formGroup}>
              <label className={styles.label}>이름 *</label>
              <input
                className={styles.input}
                type="text"
                placeholder="방문자 이름"
                value={form.tourNm}
                onChange={(e) =>
                  setForm((p) => ({ ...p, tourNm: e.target.value }))
                }
                disabled={!selectedBuilding}
              />
            </div>
            <div className={styles.formGroup}>
              <label className={styles.label}>연락처 *</label>
              <input
                className={styles.input}
                type="tel"
                placeholder="010-0000-0000"
                value={form.tourTel}
                onChange={(e) =>
                  setForm((p) => ({ ...p, tourTel: e.target.value }))
                }
                disabled={!selectedBuilding}
              />
            </div>
          </div>
          <div className={styles.formGroup}>
            <label className={styles.label}>예약 비밀번호 (숫자 4자리) *</label>
            <input
              className={styles.input}
              type="password"
              placeholder="조회·취소 시 사용"
              value={form.tourPwd}
              maxLength={4}
              pattern="\d{4}"
              onChange={(e) =>
                setForm((p) => ({ ...p, tourPwd: e.target.value }))
              }
              disabled={!selectedBuilding}
              style={{ maxWidth: 180 }}
            />
            <p className={styles.inputHint}>예약 조회 및 취소 시 사용합니다.</p>
          </div>
        </section>

        {/* 예약 요약 */}
        {selectedSlot && selectedRoomInfo && (
          <div className={styles.summaryBox}>
            <p className={styles.summaryTitle}>📋 예약 요약</p>
            <div className={styles.summaryGrid}>
              <span>건물</span>
              <span>{formatBuildingDisplay(selectedBuilding)}</span>
              <span>방</span>
              <span>{`${selectedRoomInfo.roomNo}호`}</span>
              <span>날짜</span>
              <span>{date}</span>
              <span>시간</span>
              <span>
                {slotMinute(selectedSlot.startAt).slice(11)} ~{' '}
                {slotMinute(selectedSlot.endAt).slice(11)}
              </span>
            </div>
          </div>
        )}

        {reservationMessage && (
          <div className={styles.submitError} role="alert">⚠️ {reservationMessage}</div>
        )}

        <div className={styles.btnRow}>
          <button
            type="button"
            className={styles.cancelBtn}
            onClick={() => nav(-1)}
          >
            취소
          </button>
          <button
            type="submit"
            className={styles.submitBtn}
            disabled={!canSubmit}
          >
            📅 예약 신청
          </button>
        </div>

        {/* 예약 확인 다이얼로그 */}
        {confirmOpen && selectedSlot && (
          <div
            style={{
              position: 'fixed',
              inset: 0,
              background: 'rgba(0,0,0,0.45)',
              zIndex: 2000,
              display: 'flex',
              alignItems: 'center',
              justifyContent: 'center',
            }}
          >
            <div
              style={{
                background: '#fff',
                borderRadius: '16px',
                padding: '32px 28px',
                boxShadow: '0 8px 32px rgba(0,0,0,0.18)',
                minWidth: '300px',
                textAlign: 'center',
              }}
            >
              <p
                style={{
                  margin: '0 0 8px',
                  fontSize: '16px',
                  fontWeight: '800',
                  color: '#2d2416',
                }}
              >
                예약을 신청하시겠습니까?
              </p>
              {selectedSlot && selectedRoomInfo && (
                <p
                  style={{
                    margin: '0 0 20px',
                    fontSize: '13px',
                    color: '#7a6a50',
                  }}
                >
                  {formatBuildingDisplay(selectedBuilding) || '-'} {'>'}{' '}
                  {`${selectedRoomInfo.roomNo}호`} · {date} ·{' '}
                  {slotMinute(selectedSlot.startAt).slice(11)}~
                  {slotMinute(selectedSlot.endAt).slice(11)}
                </p>
              )}
              <div
                style={{
                  display: 'flex',
                  gap: '12px',
                  justifyContent: 'center',
                }}
              >
                <button
                  type="button"
                  style={{
                    minWidth: '80px',
                    height: '40px',
                    borderRadius: '10px',
                    border: '1.5px solid #ccc',
                    background: '#fff',
                    color: '#666',
                    fontWeight: '700',
                    cursor: 'pointer',
                  }}
                  onClick={() => setConfirmOpen(false)}
                >
                  아니오
                </button>
                <button
                  type="button"
                  style={{
                    minWidth: '80px',
                    height: '40px',
                    borderRadius: '10px',
                    border: 0,
                    background: '#c58a3a',
                    color: '#fff',
                    fontWeight: '700',
                    cursor: 'pointer',
                  }}
                  disabled={submitLoading}
                  onClick={() => {
                    setConfirmOpen(false);
                    doCreateTourReservation();
                  }}
                >
                  {submitLoading ? '신청 중…' : '예'}
                </button>
              </div>
            </div>
          </div>
        )}
      </form>
      <Footer />
    </div>
  );
}
