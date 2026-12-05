import { useEffect, useReducer, useState } from 'react';
import { reservationApi } from '../api/reservationApi';

export default function useSpaceReservations() {
  const [myQuery, setMyQuery] = useState({
    page: 1,
    size: 10,
    sort: 'reservationId',
    direct: 'DESC',
    status: '',
  });
  const [revision, reloadMy] = useReducer(value => value + 1, 0);
  const [result, setResult] = useState(null);
  const current = result?.query === myQuery && result.revision === revision ? result : null;

  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    async function load() {
      try {
        const page = await reservationApi.mySpaceReservations(myQuery, signal);
        if (signal.aborted) return;
        const lastPage = Math.max(page.totalPages, 1);
        if (myQuery.page > lastPage) {
          setMyQuery(query => query === myQuery ? { ...query, page: lastPage } : query);
          return;
        }
        setResult({ query: myQuery, revision, page });
      } catch (error) {
        if (!signal.aborted) {
          setResult({ query: myQuery, revision, error: error?.message || '내 예약 조회 실패' });
        }
      }
    }
    load();
    return () => controller.abort();
  }, [myQuery, revision]);

  return {
    myQuery,
    setMyQuery,
    myPage: current?.page,
    myLoading: !current,
    myError: current?.error,
    reloadMy,
    cancel: reservationApi.cancelSpaceReservation,
  };
}
