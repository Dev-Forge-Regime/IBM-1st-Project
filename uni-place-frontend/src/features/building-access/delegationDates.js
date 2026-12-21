const seoulTime = new Intl.DateTimeFormat('ko-KR', {
  timeZone: 'Asia/Seoul',
  dateStyle: 'medium',
  timeStyle: 'short',
});

export function formatDelegationInstant(value) {
  const instant = value ? new Date(value) : null;
  return instant && Number.isFinite(instant.getTime())
    ? seoulTime.format(instant)
    : '—';
}

export function seoulExpirationToInstant(value) {
  if (!/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}$/.test(value)) return null;
  const instant = new Date(`${value}:00+09:00`);
  return Number.isFinite(instant.getTime()) ? instant.toISOString() : null;
}
