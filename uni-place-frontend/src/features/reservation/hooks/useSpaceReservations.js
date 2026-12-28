import { useCallback, useEffect, useLayoutEffect, useReducer, useRef, useState } from 'react';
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
  const pending = useRef(null);

  // A download must never use a response from an earlier page, filter or tab visit.
  const refreshMy = useCallback(async () => {
    pending.current?.abort();
    const controller = new AbortController();
    pending.current = controller;
    const { signal } = controller;
    try {
      const page = await reservationApi.mySpaceReservations(myQuery, signal);
      if (signal.aborted) return;
      if (!Array.isArray(page?.content)) throw new Error('내 예약 조회 실패');
      const lastPage = Math.max(page.totalPages, 1);
      if (myQuery.page > lastPage) {
        setMyQuery(query => query === myQuery ? { ...query, page: lastPage } : query);
      } else {
        setResult({ query: myQuery, revision, page });
      }
      return page;
    } catch (error) {
      if (signal.aborted) return;
      if (error?.status === 401 || error?.status === 403) {
        setResult({ query: myQuery, revision, error: '예약 내역에 접근할 수 없습니다. 로그인 상태를 확인해 주세요.' });
        return;
      }
      throw error;
    } finally {
      if (pending.current === controller) pending.current = null;
    }
  }, [myQuery, revision]);

  useLayoutEffect(() => () => pending.current?.abort(), [refreshMy]);

  useEffect(() => {
    refreshMy().catch(error => {
      setResult({ query: myQuery, revision, error: error?.message || '내 예약 조회 실패' });
    });
    const onReturn = () => {
      if (document.visibilityState !== 'visible' || pending.current) return;
      refreshMy().catch(() => {
        setResult(previous => previous && { ...previous, stale: true });
      });
    };
    document.addEventListener('visibilitychange', onReturn);
    return () => document.removeEventListener('visibilitychange', onReturn);
  }, [myQuery, revision, refreshMy]);

  const cancel = reservationId => {
    pending.current?.abort();
    return reservationApi.cancelSpaceReservation(reservationId);
  };

  return {
    myQuery,
    setMyQuery,
    myPage: current?.page,
    myLoading: !current,
    myError: current?.error,
    stale: current?.stale,
    reloadMy,
    refreshMy,
    cancel,
  };
}
