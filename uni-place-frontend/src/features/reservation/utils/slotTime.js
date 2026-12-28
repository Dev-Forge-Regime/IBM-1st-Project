// The timetable uses whole minutes in Seoul. Links may carry an explicit UTC offset.
const slotPattern = /^(\d{4}-\d{2}-\d{2})[T ]((?:[01]\d|2[0-3]):[0-5]\d)(?::00(?:\.0{1,9})?)?(Z|[+-]\d{2}:?\d{2})?$/i;
const seoulTime = new Intl.DateTimeFormat('sv-SE', {
  timeZone: 'Asia/Seoul', year: 'numeric', month: '2-digit', day: '2-digit',
  hour: '2-digit', minute: '2-digit', hourCycle: 'h23',
});

export function slotTimestamp(value) {
  const parsed = typeof value === 'string' && slotPattern.exec(value);
  if (!parsed) return NaN;
  const [, date, time, offset = '+09:00'] = parsed;
  // Date.parse rolls a non-existent date such as February 30 into March.
  if (new Date(date).getUTCDate() !== Number(date.slice(8))) return NaN;
  return Date.parse(date + 'T' + time + offset);
}

export function slotMinute(value) {
  const timestamp = slotTimestamp(value);
  return Number.isFinite(timestamp) ? seoulTime.format(timestamp).replace(' ', 'T') : '';
}
