const moneyFormatter = new Intl.NumberFormat('ko-KR', { maximumFractionDigits: 20 });

export function formatMoney(value, currency = 'KRW', missing = '-') {
  if (!currency || value == null || String(value).trim() === '' || !Number.isFinite(Number(value))) return missing;
  // Preserve the server's decimal string even when a monthly total exceeds Number.MAX_SAFE_INTEGER.
  const formatted = moneyFormatter.format(value);
  return currency === 'KRW' ? `${formatted}원` : `${formatted} ${currency}`;
}
