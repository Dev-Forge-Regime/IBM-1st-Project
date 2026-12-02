export function formatMoney(value, currency = 'KRW', missing = '-') {
  if (!currency || value == null || value === '' || !Number.isFinite(Number(value))) return missing;
  const formatted = Number(value).toLocaleString('ko-KR');
  return currency === 'KRW' ? `${formatted}원` : `${formatted} ${currency}`;
}
