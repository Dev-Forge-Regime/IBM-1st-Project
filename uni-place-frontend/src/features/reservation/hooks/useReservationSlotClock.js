import { useEffect, useState } from 'react';

export function slotStartTime(slot) {
  if (typeof slot?.startAt !== 'string' || !slot.startAt) return NaN;
  const start = slot.startAt.replace(' ', 'T');
  return Date.parse(/(?:Z|[+-]\d{2}:\d{2})$/i.test(start) ? start : start + '+09:00');
}

export default function useReservationSlotClock(slots) {
  const [clock, setClock] = useState(Date.now);
  const nextSlotStart = slots.reduce((first, slot) => {
    const start = slotStartTime(slot);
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
