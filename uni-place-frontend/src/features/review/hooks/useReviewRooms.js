import { useEffect, useState } from 'react';
import { currentSeoulDate } from '../../../shared/utils/seoulMonth';
import { contractApi } from '../../contract/api/contractApi';

// A former tenant may have the user role again. An early termination can
// precede the original end date, but a future start never grants access.
export function reviewRooms(contracts, today = currentSeoulDate()) {
  const rooms = new Map();
  for (const contract of Array.isArray(contracts) ? contracts : []) {
    const { roomId, contractStatus, contractStart } = contract ?? {};
    if (!['active', 'ended'].includes(String(contractStatus).toLowerCase()))
      continue;
    if (!Number.isSafeInteger(roomId) || roomId <= 0) continue;
    if (!/^\d{4}-\d{2}-\d{2}$/.test(contractStart) || contractStart > today)
      continue;
    const date = new Date(contractStart);
    if (
      !Number.isFinite(date.getTime()) ||
      date.toISOString().slice(0, 10) !== contractStart
    )
      continue;
    if (!rooms.has(roomId))
      rooms.set(roomId, {
        roomId,
        roomNo: contract.roomNo,
        buildingNm: contract.buildingNm,
      });
  }
  return Array.from(rooms.values());
}

export function useReviewRooms(enabled) {
  const [rooms, setRooms] = useState([]);
  const [loading, setLoading] = useState(enabled);
  const [error, setError] = useState('');
  useEffect(() => {
    if (!enabled) return;
    let active = true;
    setLoading(true);
    contractApi
      .myContracts()
      .then((data) => {
        if (active) setRooms(reviewRooms(data));
      })
      .catch(() => {
        if (active)
          setError('입주 이력을 불러오지 못했습니다. 다시 시도해 주세요.');
      })
      .finally(() => {
        if (active) setLoading(false);
      });
    return () => {
      active = false;
    };
  }, [enabled]);
  return { rooms, loading, error };
}
