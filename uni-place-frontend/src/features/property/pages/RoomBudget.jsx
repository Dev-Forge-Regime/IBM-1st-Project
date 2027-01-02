import { useEffect, useRef, useState } from 'react';
import { Link, useLocation } from 'react-router-dom';
import { formatMoney } from '../../../shared/utils/formatMoney';
import { formatBuildingDisplay } from '../../../shared/utils/branchLabel';
import RoomCostSummary from './RoomCostSummary';
import { propertyApi } from '../api/propertyApi';
import { budgetFields, budgetIssues, parseBudget } from '../utils/roomBudget';
import { matchesPreferences } from '../utils/roomPreferences';
import { roomTypeLabel, withUnit } from '../utils/roomLabels';
import { formatRoomCosts } from '../utils/roomCosts';
import { comparisonLimit, validRoomId } from '../hooks/useRoomSelection';
import { CompareToggle } from './RoomComparison';
import styles from './RoomBudget.module.css';

function rangeText(low, high) {
  if (low == null) return `${formatMoney(high)} 이하`;
  if (high == null) return `${formatMoney(low)} 이상`;
  if (low === high) return formatMoney(low);
  return `${formatMoney(low)} ~ ${formatMoney(high)}`;
}

async function fetchSuggestions(budget, filters, signal) {
  const data = await propertyApi.recommendByBudget({ ...budget, ...filters }, signal);
  const options = data?.metadata?.recommendations;
  if (!Array.isArray(options)) throw new Error('추천 결과를 확인할 수 없습니다.');
  const ids = [...new Set(options.map(item => item?.room_id).filter(validRoomId))].slice(0, 5);
  const rooms = [];
  // Keep the original ranking and only look up reserves when a candidate has changed.
  while (ids.length && rooms.length < comparisonLimit) {
    signal.throwIfAborted();
    const batch = ids.splice(0, comparisonLimit - rooms.length);
    const results = await Promise.allSettled(batch.map(id => propertyApi.getRoomDetail(id, signal)));
    results.forEach(({ value }, index) => {
      if (value?.roomId !== batch[index] || !matchesPreferences(value, filters) || budgetIssues(value, budget).length) return;
      const { roomId, buildingNm, buildingAddr, roomNo, roomType, roomSize, floor, rentMin } = value;
      rooms.push({ roomId, buildingNm, buildingAddr, roomNo, roomType, roomSize, floor, rentMin,
        costs: formatRoomCosts(value, filters.maxRentMin) });
    });
  }
  return { rooms, skipped: rooms.length < Math.min(comparisonLimit, options.length) };
}

function Suggestions({ budget, selection, preferences, unavailable }) {
  const [includeFilters, setIncludeFilters] = useState(false);
  const { search } = useLocation();
  const request = useRef(null);
  const [result, setResult] = useState(null);
  useEffect(() => () => request.current?.abort(), []);

  async function recommend() {
    request.current?.abort();
    const controller = new AbortController();
    request.current = controller;
    setResult({ loading: true });
    try {
      const next = await fetchSuggestions(budget, includeFilters ? preferences.filters : {}, controller.signal);
      if (!controller.signal.aborted) setResult(next);
    } catch {
      if (!controller.signal.aborted) setResult({ error: true });
    }
  }

  return (
    <div className={styles.suggestions}>
      {preferences.summary && !unavailable && (
        <label className={styles.include}>
          <input type="checkbox" checked={includeFilters} onChange={event => {
            request.current?.abort();
            setResult(null);
            setIncludeFilters(event.target.checked);
          }} />
          <strong>검색 조건도 적용</strong>
          <span>{preferences.summary}</span>
        </label>
      )}
      <div className={styles.actions}>
        <button type="button" onClick={recommend} disabled={result?.loading}>
          {result?.loading ? '추천 확인 중…' : result ? '다시 추천받기' : includeFilters ? 'AI 맞춤 추천' : 'AI 예산 추천'}
        </button>
        <span>{includeFilters
          ? '예산과 선택한 검색 조건에 맞는 입주 가능 방을 최대 3개 찾습니다.'
          : '전체 지점에서 예산 조건만 적용해 입주 가능한 방을 최대 3개 찾습니다.'}</span>
      </div>
      <div role="status">
        {result?.error && <p>추천을 불러오지 못했습니다. 다시 시도해 주세요.</p>}
        {result?.skipped && <p>조건이 바뀌었거나 최신 정보를 확인할 수 없는 방은 제외했습니다.</p>}
        {result?.rooms?.length === 0 && !result.skipped && <p>조건에 맞는 입주 가능 방이 없습니다.</p>}
      </div>
      {result?.rooms?.length > 0 && (
        <ul className={styles.cards} aria-label="예산에 맞는 추천 방">
          {result.rooms.map(room => (
            <li key={room.roomId}>
              <Link to={`/rooms/${room.roomId}`} state={{ fromList: true, search, budgetOnly: !includeFilters }}>
                {formatBuildingDisplay(room)} {room.roomNo}호
              </Link>
              <span>{roomTypeLabel[room.roomType] ?? '유형 미정'} · {withUnit(room.roomSize, '㎡')} · {withUnit(room.floor, '층')}</span>
              {includeFilters && preferences.filters.maxRentMin != null && (
                <span>최소 계약 {room.rentMin}개월</span>
              )}
              <RoomCostSummary costs={room.costs} />
              <CompareToggle room={room} selection={selection} />
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}

export default function RoomBudget({ values, budget, error, onChange, selection, signedIn, preferences }) {
  const [editing, setEditing] = useState(Boolean(error));
  const [warning, setWarning] = useState(error);
  const fields = budgetFields(values.rentType);
  const active = fields.filter(({ min, max }) => budget?.[min] != null || budget?.[max] != null);

  function apply(event) {
    event.preventDefault();
    const parsed = parseBudget({
      ...Object.fromEntries(new FormData(event.currentTarget)),
      rentType: values.rentType,
    });
    setWarning(parsed.error);
    if (parsed.error) return;
    setEditing(false);
    onChange(parsed.budget);
  }

  return (
    <section className={styles.panel} aria-label="방 예산">
      <div className={styles.actions}>
        <button type="button" className={styles.edit} aria-expanded={editing}
          onClick={() => { setEditing(!editing); setWarning(error); }}>
          {editing ? '접기' : active.length ? '예산 수정' : '예산 설정'}
        </button>
        {active.map(({ min, max, label }) => (
          <button key={min} type="button" className={styles.chip}
            aria-label={`${label} 조건 해제`} aria-description={rangeText(budget[min], budget[max])}
            onClick={() => onChange({ ...budget, [min]: undefined, [max]: undefined })}>
            {label} {rangeText(budget[min], budget[max])} <span aria-hidden="true">×</span>
          </button>
        ))}
        {!active.length && !error && <span>{fields.map(field => field.label).join(' · ')}</span>}
      </div>
      {editing && (
        <form onSubmit={apply}>
          {fields.map(({ min, max, label }) => (
            <fieldset key={min}>
              <legend>{label} (원)</legend>
              <div className={styles.range}>
                <input name={min} aria-label={`${label} 최소`} defaultValue={values[min]} inputMode="decimal" placeholder="최소" />
                <span>~</span>
                <input name={max} aria-label={`${label} 최대`} defaultValue={values[max]} inputMode="decimal" placeholder="최대" />
              </div>
            </fieldset>
          ))}
          <div className={styles.actions}>
            <span>항목별 한도는 각각 적용합니다. 설정한 항목의 금액이 미정인 방은 제외됩니다.</span>
            <button type="button" onClick={() => { setWarning(null); setEditing(false); onChange({}); }}>예산 초기화</button>
            <button className={styles.apply} type="submit">예산 적용</button>
          </div>
        </form>
      )}
      {warning && <p role="alert">{warning}</p>}
      {!editing && signedIn && active.length > 0 && !preferences.error && (
        <Suggestions key={JSON.stringify([values.roomSt, preferences.filters])}
          budget={budget} selection={selection} preferences={preferences}
          unavailable={values.roomSt != null && values.roomSt !== 'available'} />
      )}
    </section>
  );
}
