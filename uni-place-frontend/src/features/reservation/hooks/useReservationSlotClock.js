import { useEffect, useState } from 'react';
import { slotTimestamp } from '../utils/slotTime';

export function slotStartTime(slot) {
  return slotTimestamp(slot?.startAt);
}

export default function useReservationSlotClock(slots, getStart = slotStartTime) {
  const [clock, setClock] = useState(Date.now);
  const nextSlotStart = slots.reduce((first, slot) => {
    const start = getStart(slot);
    return start > clock ? Math.min(first, start) : first;
  }, Infinity);

  useEffect(() => {
    if (!Number.isFinite(nextSlotStart)) return;
    const refreshClock = () => setClock(Date.now());
    const delay = Math.max(0, nextSlotStart - Date.now());
    const timer = setTimeout(refreshClock, Math.min(delay, 2_147_483_647));
    window.addEventListener('focus', refreshClock);
    document.addEventListener('visibilitychange', refreshClock);
    return () => {
      clearTimeout(timer);
      window.removeEventListener('focus', refreshClock);
      document.removeEventListener('visibilitychange', refreshClock);
    };
  }, [nextSlotStart, clock]);

  return [clock, setClock];
}
