import { useEffect, useReducer, useState } from 'react';
import { reviewApi } from '../api/reviewApi';

const validId = (value) => Number.isSafeInteger(value) && value > 0;

// The server applies KST eligibility and returns one row per room, including
// the current user's review ID when a review already exists.
export function useReviewRooms(enabled, roomId) {
  const [rooms, setRooms] = useState([]);
  const [loading, setLoading] = useState(enabled);
  const [error, setError] = useState('');
  const [version, reload] = useReducer((n) => n + 1, 0);

  useEffect(() => {
    setRooms([]);
    setError('');
    const filter = roomId == null ? undefined : Number(roomId);
    if (
      !enabled ||
      (filter !== undefined &&
        (!validId(filter) || String(filter) !== String(roomId)))
    ) {
      setLoading(false);
      return;
    }

    let active = true;
    setLoading(true);
    reviewApi
      .getMyRooms(filter)
      .then((rows) => {
        if (!active) return;
        setRooms(
          rows.filter(
            (room) =>
              validId(room?.roomId) &&
              (filter === undefined || room.roomId === filter) &&
              (room.reviewId == null || validId(room.reviewId))
          )
        );
      })
      .catch(() => {
        if (active) setError('리뷰를 작성할 수 있는 방을 불러오지 못했습니다.');
      })
      .finally(() => {
        if (active) setLoading(false);
      });
    return () => {
      active = false;
    };
  }, [enabled, roomId, version]);

  return { rooms, loading, error, reload };
}
