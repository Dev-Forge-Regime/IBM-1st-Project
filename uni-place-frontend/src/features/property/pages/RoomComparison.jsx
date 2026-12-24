import { useRef } from 'react';
import { Link } from 'react-router-dom';
import { formatBuildingDisplay } from '../../../shared/utils/branchLabel';
import { formatRoomCosts } from '../utils/roomCosts';
import styles from './RoomList.module.css';

const withUnit = (value, unit) => value == null ? '미정' : `${value}${unit}`;
const rows = [
  ['월세', (_, costs) => costs.rent],
  ['관리비', (_, costs) => costs.managementFee],
  ['보증금', (_, costs) => costs.deposit],
  ['면적', room => withUnit(room.roomSize, '㎡')],
  ['최소 거주', room => withUnit(room.rentMin, '개월')],
  ['정원', room => withUnit(room.roomCapacity, '인')],
  ['반려동물', room => ({ Y: '가능', N: '불가' })[room.petAllowedYn] ?? '미정'],
  ['건물 주차', room => withUnit(room.parkingCapacity, '대')],
];

export default function RoomComparison({ rooms, onRemove, onClear }) {
  const dialog = useRef(null);
  if (!rooms.length) return null;
  const columns = rooms.map(room => ({
    room, costs: formatRoomCosts(room), name: `${formatBuildingDisplay(room)} ${room.roomNo}호`,
  }));
  return (
    <div className={styles.compareBar}>
      <strong aria-live="polite">비교 {rooms.length} / 3</strong>
      <button type="button" onClick={onClear}>전체 해제</button>
      <button type="button" onClick={() => dialog.current.showModal()}>비교표 보기</button>
      <dialog ref={dialog} className={styles.comparison} aria-label="방 비교">
        <header>
          <strong>방 비교</strong>
          <button type="button" onClick={() => dialog.current.close()}>닫기</button>
        </header>
        <div className={styles.tableScroll}>
          <table aria-label="비용과 입주 조건">
            <thead><tr><th scope="col">항목</th>
              {columns.map(({ room, name }) => (
                <th key={room.roomId} scope="col">
                  <Link to={`/rooms/${room.roomId}`} target="_blank" rel="noopener noreferrer">{name}</Link>
                  <button type="button" aria-label={`${name} 제외`} onClick={() => onRemove(room)}>제외</button>
                </th>
              ))}
            </tr></thead>
            <tbody>{rows.map(([label, read]) => (
              <tr key={label}><th scope="row">{label}</th>
                {columns.map(({ room, costs }) => <td key={room.roomId}>{read(room, costs)}</td>)}
              </tr>
            ))}</tbody>
          </table>
        </div>
        <p>선택 시점의 정보입니다. 방 이름을 누르면 최신 상세 정보가 새 탭에서 열립니다.</p>
      </dialog>
    </div>
  );
}
