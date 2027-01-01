import { useEffect, useId, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import { formatBuildingDisplay } from '../../../shared/utils/branchLabel';
import { propertyApi } from '../api/propertyApi';
import { comparisonLimit } from '../hooks/useRoomSelection';
import { budgetIssues, budgetMatchLabel, parseBudgetAmount } from '../utils/roomBudget';
import { formatRoomCosts, monthlyBalance, monthlyGaps } from '../utils/roomCosts';
import { rentTypeLabel, roomTypeLabel, statusLabel, sunLabel, withUnit } from '../utils/roomLabels';
import styles from './RoomList.module.css';

const monthlyRow = ['월 고정비', (room, costs) =>
  costs.monthlyFixed ?? (room.rentType === 'stay' ? '해당 없음' : '미정')];

const rows = [
  ['입주 상태', room => statusLabel[room.roomSt] ?? '미정'],
  ['임대 유형', room => rentTypeLabel[room.rentType] ?? '미정'],
  monthlyRow,
  ['임대료', (_, costs) => costs.rent],
  ['관리비', (_, costs) => costs.managementFee],
  ['보증금', (_, costs) => costs.deposit],
  ['방 유형', room => roomTypeLabel[room.roomType] ?? '미정'],
  ['면적', room => withUnit(room.roomSize, '㎡')],
  ['층수', room => withUnit(room.floor, '층')],
  ['채광', room => sunLabel[room.sunDirection] ?? '미정'],
  ['최소 거주', room => withUnit(room.rentMin, '개월')],
  ['정원', room => withUnit(room.roomCapacity, '인')],
  ['반려동물', room => ({ Y: '가능', N: '불가' })[room.petAllowedYn] ?? '미정'],
  ['건물 주차', room => withUnit(room.parkingCapacity, '대')],
];

function roomName(room) {
  return `${formatBuildingDisplay(room)} ${withUnit(room.roomNo, '호')}`.trim();
}

export function CompareToggle({ room, selection }) {
  const chosen = selection.ids.includes(room.roomId);
  const full = !chosen && selection.ids.length >= comparisonLimit;
  return (
    <button type="button" className={styles.choose} aria-pressed={chosen}
      aria-label={`${roomName(room)} 비교`} disabled={full}
      onClick={() => selection.toggle(room.roomId)}>
      {chosen ? '✓ 비교 중' : full ? `최대 ${comparisonLimit}개까지 비교 가능` : '+ 비교 담기'}
    </button>
  );
}

// Read each room again when opening the table. Keep only the public comparison fields.
async function loadColumn(id, signal, budget) {
  try {
    const room = await propertyApi.getRoomDetail(id, signal);
    if (room?.roomId !== id) return { id, error: '정보 확인 실패' };
    const costs = formatRoomCosts(room);
    const issues = budget && Object.keys(budget).length ? budgetIssues(room, budget) : null;
    return {
      id, name: roomName(room), issues,
      budgetLabel: issues && (issues.join(' · ') || budgetMatchLabel(room.rentType, budget)),
      rentType: room.rentType, roomSt: room.roomSt, comparableMonthly: costs.comparableMonthly,
      values: rows.map(([, read]) => read(room, costs)),
    };
  } catch (error) {
    return { id, error: [403, 404, 410].includes(error.status) ? '조회 불가' : '불러오기 실패' };
  }
}

function MonthlyLimit({ value, onChange, error }) {
  const hintId = useId();
  return (
    <div className={styles.monthlyLimit}>
      <label>
        월 고정비 한도
        <input type="text" inputMode="decimal" placeholder="금액 입력" autoComplete="off"
          aria-describedby={hintId} aria-invalid={Boolean(error)} value={value}
          onChange={event => onChange(event.target.value)} />
        <span>원</span>
      </label>
      {value && <button type="button" onClick={() => onChange('')}>한도 지우기</button>}
      <span id={hintId} role={error ? 'alert' : undefined}>
        {error || '월세와 관리비의 합계를 이 표에서만 비교합니다.'}
      </span>
    </div>
  );
}

function BalanceCell({ column, limit }) {
  if (!column?.values) return <td>—</td>;
  if (column.rentType === 'stay') return <td>단기 제외</td>;
  if (column.roomSt !== 'available') return <td>입주 확인 필요</td>;
  const balance = monthlyBalance(column.comparableMonthly, limit);
  if (!balance) return <td>비용 확인 필요</td>;
  return <td className={balance.over ? styles.budgetWarning : styles.budgetMatch}>{balance.text}</td>;
}

function ComparisonDialog({ selection, onClose, budget }) {
  const dialog = useRef(null);
  const [differences, setDifferences] = useState(false);
  const [columns, setColumns] = useState({});
  const [limitInput, setLimitInput] = useState('');
  const { amount: limit, error: limitError } = parseBudgetAmount(limitInput, '월 고정비 한도');
  // Removing a room must not refresh the other columns.
  const [requested, setRequested] = useState(selection.ids);
  const { ids, toggle } = selection;

  useEffect(() => {
    dialog.current.showModal();
  }, []);

  useEffect(() => {
    const request = new AbortController();
    for (const id of requested) {
      loadColumn(id, request.signal, budget).then(column => {
        if (!request.signal.aborted) setColumns(current => ({ ...current, [id]: column }));
      });
    }
    return () => request.abort();
  }, [requested, budget]);

  const ready = ids.filter(id => columns[id]?.values);
  const hasMonthly = ready.some(id => columns[id].rentType === 'monthly_rent');
  const loading = ids.some(id => !columns[id]);
  const canCompare = !loading && ready.length >= 2;
  const gaps = canCompare ? monthlyGaps(ids.map(id => columns[id]?.comparableMonthly)) : [];
  const visibleRows = rows.map(([label], index) => ({
    label, index, different: new Set(ready.map(id => columns[id].values[index])).size > 1,
  })).filter(row => !differences || !canCompare || row.different);

  return (
    <dialog ref={dialog} className={styles.comparison} aria-label="방 비교" onClose={onClose}>
      <header>
        <strong>방 비교 {ids.length}개</strong>
        <label className={styles.differences}>
          <input type="checkbox" checked={canCompare && differences} disabled={!canCompare}
            onChange={event => setDifferences(event.target.checked)} />
          차이점만 보기
        </label>
        <button type="button" onClick={() => dialog.current.close()}>닫기</button>
      </header>
      {hasMonthly && <MonthlyLimit value={limitInput} onChange={setLimitInput} error={limitError} />}
      {ids.some(id => columns[id]?.error) && (
        <div role="alert" className={styles.compareError}>
          불러오지 못한 방은 차이점 계산에서 제외됩니다.
          <button type="button" onClick={() => { setColumns({}); setRequested([...ids]); }}>다시 시도</button>
        </div>
      )}
      <div className={styles.tableScroll} tabIndex={0} aria-busy={loading} role="region" aria-label="방별 비교 항목">
        <table aria-label="비용과 입주 조건">
          <thead><tr><th scope="col">항목</th>
            {ids.map((id, index) => {
              const column = columns[id];
              const name = column?.name ?? `${index + 1}번째 방`;
              return (
                <th key={id} scope="col">
                  {column?.values
                    ? <Link to={`/rooms/${id}`} target="_blank" rel="noopener noreferrer">{name}</Link>
                    : <span>{name} · {column?.error ?? '확인 중'}</span>}
                  {column?.budgetLabel && (
                    <span className={column.issues.length ? styles.budgetWarning : styles.budgetMatch}>
                      {column.budgetLabel}
                    </span>
                  )}
                  <button type="button" aria-label={`${name} 제외`} onClick={() => toggle(id)}>제외</button>
                </th>
              );
            })}
          </tr></thead>
          <tbody>
            {hasMonthly && limit != null && (
              <tr className={styles.balanceRow} aria-live="polite">
                <th scope="row">한도 대비</th>
                {ids.map(id => <BalanceCell key={id} column={columns[id]} limit={limit} />)}
              </tr>
            )}
            {visibleRows.map(({ label, index, different }) => (
              <tr key={label} className={different ? styles.differentRow : undefined}>
                <th scope="row">{label}</th>
                {ids.map((id, position) => (
                  <td key={id}>
                    {columns[id]?.values?.[index] ?? '—'}
                    {rows[index] === monthlyRow && gaps[position] && (
                      <small className={styles.monthlyGap}>{gaps[position]}</small>
                    )}
                  </td>
                ))}
              </tr>
            ))}
            {!visibleRows.length && (
              <tr><td className={styles.sameValues} colSpan={ids.length + 1}>확인한 방의 비교 항목이 모두 같습니다.</td></tr>
            )}
          </tbody>
        </table>
      </div>
      <p>
        {ids.length > 1 && <span className={styles.scrollHint}>옆으로 밀어 다른 방을 확인하세요. </span>}
        월 고정비는 월세와 관리비의 합계이며 보증금은 별도입니다. 단기 이용료는 월 단위로 환산하지 않습니다.
        {gaps.length > 0 && ' 차액은 입주 가능하고 월 고정비가 확인된 방 중 최저 금액을 기준으로 합니다. '}
        방 이름을 누르면 상세 정보가 새 탭에서 열립니다.
      </p>
    </dialog>
  );
}

export default function RoomComparison({ selection, budget }) {
  const [open, setOpen] = useState(false);
  return (
    <div className={styles.compareBar}>
      <strong aria-live="polite">비교 {selection.ids.length} / {comparisonLimit}</strong>
      <button type="button" onClick={selection.clear}>전체 해제</button>
      <button type="button" onClick={() => setOpen(true)}>비교표 보기</button>
      {open && <ComparisonDialog budget={budget} selection={selection} onClose={() => setOpen(false)} />}
    </div>
  );
}
