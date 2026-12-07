import { useEffect, useRef, useState } from 'react';
import { toKoreanMessage } from '../../../app/http/errorMapper';
import { newRequestId } from '../../../shared/utils/requestId';
import { reservationApi } from '../api/reservationApi';

function readPending(key) {
  if (!key) return null;
  try {
    const entry = JSON.parse(sessionStorage.getItem(key));
    if (!/^[0-9a-f]{32}$/.test(entry?.key) || typeof entry.body?.srStartAt !== 'string' ||
        typeof entry.body?.srEndAt !== 'string' || !Number.isInteger(entry.body?.srNoPeople)) return null;
    return { ...entry, spaceName: typeof entry.spaceName === 'string' ? entry.spaceName : '' };
  } catch {
    return null;
  }
}

export default function useSpaceReservationSubmission(accountId, onComplete, refreshAvailability) {
  const storageKey = accountId ? `space-reservation-pending:${accountId}` : null;
  const [pending, setPending] = useState(() => readPending(storageKey));
  const [error, setError] = useState('');
  const [loading, setLoading] = useState(false);
  const [canRetry, setCanRetry] = useState(false);
  const active = useRef(null);

  useEffect(() => () => active.current?.abort(), []);

  function save(entry, completedKey) {
    setPending(entry);
    if (!storageKey) return;
    try {
      if (entry) sessionStorage.setItem(storageKey, JSON.stringify(entry));
      else if (readPending(storageKey)?.key === completedKey) sessionStorage.removeItem(storageKey);
    } catch {
      // The mounted form can still reuse its request when browser storage is unavailable.
    }
  }

  async function run(action) {
    if (active.current) return;
    const controller = new AbortController();
    active.current = controller;
    setLoading(true);
    setError('');
    try {
      await action(controller.signal);
    } finally {
      active.current = null;
      if (!controller.signal.aborted) setLoading(false);
    }
  }

  function finish(key) {
    save(null, key);
    setCanRetry(false);
    onComplete();
  }

  function submit(body, spaceName) {
    const stored = readPending(storageKey);
    if (stored && stored.key !== pending?.key) {
      setPending(stored);
      setCanRetry(false);
      return;
    }
    const entry = pending ?? { body, spaceName, key: newRequestId() };
    return run(async (signal) => {
      save(entry);
      setCanRetry(false);
      try {
        await reservationApi.createSpaceReservation({ ...entry.body, idempotencyKey: entry.key }, signal);
        if (!signal.aborted) finish(entry.key);
      } catch (failure) {
        if (signal.aborted) return;
        if (!failure?.status || [401, 408, 429].includes(failure.status) || failure.status >= 500) {
          setError('예약 결과를 확인하지 못했습니다. 같은 내용으로 다시 신청할 수 있습니다.');
          return;
        }
        save(null, entry.key);
        setError(toKoreanMessage(failure));
        if (['SPACE_RSV_409', 'SPACE_RSV_409_STARTED'].includes(failure.errorCode)) refreshAvailability();
      }
    });
  }

  function check() {
    return run(async (signal) => {
      setCanRetry(false);
      try {
        await reservationApi.spaceReservationByRequestKey(pending.key, signal);
        if (!signal.aborted) finish(pending.key);
      } catch (failure) {
        if (signal.aborted) return;
        if (failure?.status === 404 && failure.errorCode === 'SPACE_RSV_404') {
          setCanRetry(true);
          setError('접수된 예약을 찾지 못했습니다. 같은 요청으로 다시 신청할 수 있습니다.');
          return;
        }
        setError('예약 결과를 확인할 수 없습니다. 잠시 후 다시 확인해 주세요.');
      }
    });
  }

  function dismiss() {
    if (active.current) return;
    save(null, pending.key);
    setCanRetry(false);
    setError('');
    refreshAvailability();
  }

  return { pending, loading, error, canRetry, submit, check, dismiss, clearError: () => setError('') };
}
