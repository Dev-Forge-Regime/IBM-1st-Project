import { useEffect, useState } from 'react';
import { slotTimestamp } from '../utils/slotTime';

const DAY_MS = 86_400_000;
const SEOUL_OFFSET_MS = 9 * 60 * 60 * 1000;

export function slotStartTime(slot) {
  return slotTimestamp(slot?.startAt);
}

export default function useReservationSlotClock(slots, getStart = slotStartTime) {
  const [clock, setClock] = useState(Date.now);
  // Even an empty timetable needs to roll over to the next booking day.
  const nextMidnight = clock + DAY_MS - ((clock + SEOUL_OFFSET_MS) % DAY_MS);
  const nextRefresh = slots.reduce((first, slot) => {
    const start = getStart(slot);
    return start > clock ? Math.min(first, start) : first;
  }, nextMidnight);

  useEffect(() => {
    const refreshClock = () => setClock(Date.now());
    const delay = Math.max(0, nextRefresh - Date.now());
    const timer = setTimeout(refreshClock, Math.min(delay, 2_147_483_647));
    window.addEventListener('focus', refreshClock);
    window.addEventListener('pageshow', refreshClock);
    document.addEventListener('visibilitychange', refreshClock);
    return () => {
      clearTimeout(timer);
      window.removeEventListener('focus', refreshClock);
      window.removeEventListener('pageshow', refreshClock);
      document.removeEventListener('visibilitychange', refreshClock);
    };
  }, [nextRefresh, clock]);

  return [clock, setClock];
}
