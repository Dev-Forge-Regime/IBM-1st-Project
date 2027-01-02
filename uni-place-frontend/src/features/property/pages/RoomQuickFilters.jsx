import { useState } from 'react';
import { areaRange, monthlySearch, rangeLabel, searchMonths } from '../utils/roomPreferences';
import styles from './RoomList.module.css';

export default function RoomQuickFilters({ query, onChange }) {
  const [editing, setEditing] = useState(null);
  const [warning, setWarning] = useState(null);
  const size = rangeLabel(query.minRoomSize, query.maxRoomSize, '㎡');
  const toggle = (key, value, label, selected = query[key] === value) => (
    <button type="button" aria-label={label} aria-pressed={selected}
      onClick={() => onChange({ [key]: selected ? undefined : value })}>
      {label}
    </button>
  );

  function edit(field) {
    setEditing(editing === field ? null : field);
    setWarning(null);
  }

  function apply(filters) {
    setEditing(null);
    setWarning(null);
    onChange(filters);
  }

  function submit(event) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    const { range, error } = areaRange(data.get('min'), data.get('max'));
    if (error) return setWarning(error);
    apply({ minRoomSize: range.minRoomSize, maxRoomSize: range.maxRoomSize });
  }

  function submitTerm(event) {
    event.preventDefault();
    const { months, error } = searchMonths(new FormData(event.currentTarget).get('months'));
    if (error) return setWarning(error);
    apply(monthlySearch(months));
  }

  return (
    <section aria-label="자주 쓰는 검색 조건" className={styles.quickFilters}>
      <div>
        {toggle('roomSt', 'available', '입주 가능')}
        {toggle('petAllowedYn', 'Y', '반려동물 허용')}
        {toggle('minParkingCapacity', 1, query.minParkingCapacity === 0 ? '주차 정보 있음'
          : query.minParkingCapacity > 1 ? `주차 ${query.minParkingCapacity}대 이상` : '주차 가능',
          query.minParkingCapacity != null)}
        <button type="button" aria-expanded={editing === 'area'} data-active={Boolean(size)}
          onClick={() => edit('area')}>
          면적{size && ` ${size}`} <span aria-hidden="true">{editing === 'area' ? '⌃' : '⌄'}</span>
        </button>
        <button type="button" aria-expanded={editing === 'term'} data-active={query.maxRentMin != null}
          onClick={() => edit('term')}>
          거주 기간{query.maxRentMin != null && ` ${query.maxRentMin}개월`}{' '}
          <span aria-hidden="true">{editing === 'term' ? '⌃' : '⌄'}</span>
        </button>
      </div>
      {editing === 'area' && (
        <form onSubmit={submit}>
          <label>최소 면적 (㎡)<input name="min" inputMode="decimal" defaultValue={query.minRoomSize} /></label>
          <label>최대 면적 (㎡)<input name="max" inputMode="decimal" defaultValue={query.maxRoomSize} /></label>
          <button type="submit">면적 적용</button>
          <button type="button" onClick={() => apply({ minRoomSize: undefined, maxRoomSize: undefined })}>면적 초기화</button>
          {warning && <span role="alert">{warning}</span>}
        </form>
      )}
      {editing === 'term' && (
        <form onSubmit={submitTerm}>
          <span className={styles.termHint}>최소 계약 기간이 입력한 기간 이내인 입주 가능 월세방만 찾습니다.</span>
          <label>거주 기간 (개월)<input name="months" inputMode="numeric" defaultValue={query.maxRentMin}
            autoComplete="off" placeholder="예) 6" /></label>
          <button type="submit">기간 적용</button>
          <button type="button" onClick={() => apply({ maxRentMin: undefined })}>기간 초기화</button>
          {warning && <span role="alert">{warning}</span>}
        </form>
      )}
    </section>
  );
}
