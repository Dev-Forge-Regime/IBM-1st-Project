// Stored reservations can have seconds. Only whole minutes can match timetable links.
const timePattern = /^(\d{4}-\d{2}-\d{2})[T ]((?:[01]\d|2[0-3]):[0-5]\d)(?::([0-5]\d)(?:\.0{1,9})?)?(Z|[+-]\d{2}:?\d{2})?$/i;
const seoulTime = new Intl.DateTimeFormat('sv-SE', {
  timeZone: 'Asia/Seoul', year: 'numeric', month: '2-digit', day: '2-digit',
  hour: '2-digit', minute: '2-digit', hourCycle: 'h23',
});

export function reservationTimestamp(value) {
  const parsed = typeof value === 'string' && timePattern.exec(value);
  if (!parsed) return NaN;
  const [, date, time, seconds = '00', offset = '+09:00'] = parsed;
  // Date.parse rolls a non-existent date such as February 30 into March.
  if (new Date(date).getUTCDate() !== Number(date.slice(8))) return NaN;
  return Date.parse(date + 'T' + time + ':' + seconds + offset);
}

export function slotTimestamp(value) {
  const timestamp = reservationTimestamp(value);
  return timestamp % 60_000 === 0 ? timestamp : NaN;
}

export function seoulMinute(timestamp) {
  return Number.isFinite(timestamp) ? seoulTime.format(timestamp) : '';
}

export function slotMinute(value) {
  return seoulMinute(slotTimestamp(value)).replace(' ', 'T');
}
