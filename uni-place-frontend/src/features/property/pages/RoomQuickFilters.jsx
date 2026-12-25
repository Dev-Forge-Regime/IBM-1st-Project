import { useState } from 'react';
import { areaRange, rangeLabel } from '../utils/roomPreferences';
import styles from './RoomList.module.css';

export default function RoomQuickFilters({ query, onChange }) {
  const [editing, setEditing] = useState(false);
  const [warning, setWarning] = useState(null);
  const size = rangeLabel(query.minRoomSize, query.maxRoomSize, '㎡');
  const toggle = (key, value, label, selected = query[key] === value) => (
    <button type="button" aria-pressed={selected} onClick={() => onChange({ [key]: selected ? undefined : value })}>
      {label}
    </button>
  );

  function apply(minRoomSize, maxRoomSize) {
    setEditing(false);
    setWarning(null);
    onChange({ minRoomSize, maxRoomSize });
  }

  function submit(event) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    const { range, error } = areaRange(data.get('min'), data.get('max'));
    if (error) return setWarning(error);
    apply(range.minRoomSize, range.maxRoomSize);
  }

  return (
    <section aria-label="자주 쓰는 검색 조건" className={styles.quickFilters}>
      <div>
        {toggle('roomSt', 'available', '입주 가능')}
        {toggle('petAllowedYn', 'Y', '반려동물 허용')}
        {toggle('minParkingCapacity', 1, query.minParkingCapacity === 0 ? '주차 정보 있음'
          : query.minParkingCapacity > 1 ? `주차 ${query.minParkingCapacity}대 이상` : '주차 가능',
          query.minParkingCapacity != null)}
        <button type="button" aria-expanded={editing} data-active={Boolean(size)}
          onClick={() => { setEditing(!editing); setWarning(null); }}>
          면적{size && ` ${size}`} <span aria-hidden="true">{editing ? '⌃' : '⌄'}</span>
        </button>
      </div>
      {editing && (
        <form onSubmit={submit}>
          <label>최소 면적 (㎡)<input name="min" inputMode="decimal" defaultValue={query.minRoomSize} /></label>
          <label>최대 면적 (㎡)<input name="max" inputMode="decimal" defaultValue={query.maxRoomSize} /></label>
          <button type="submit">면적 적용</button>
          <button type="button" onClick={() => apply()}>면적 초기화</button>
          {warning && <span role="alert">{warning}</span>}
        </form>
      )}
    </section>
  );
}
