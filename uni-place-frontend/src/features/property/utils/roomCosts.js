import { formatMoney } from '../../../shared/utils/formatMoney';

export function roomCosts(room) {
  return room.rentalCosts ?? {
    currency: room.currency ?? 'KRW',
    unit: room.unit ?? 'major',
    rent: room.rentPrice,
    managementFee: room.manageFee,
    refundableDeposit: room.deposit,
  };
}

// Match formatMoney's 20 decimal places. Keep sums, limits and differences exact.
const scale = 20;

export function roomAmount(value) {
  if (typeof value === 'number' && (value < 0 || value > Number.MAX_SAFE_INTEGER)) return null;
  if (typeof value !== 'number' && typeof value !== 'string') return null;
  const amount = String(value);
  if (!/^\d+(?:\.\d+)?$/.test(amount) || !Number.isFinite(Number(amount))) return null;
  const [whole, fraction = ''] = amount.split('.');
  if (fraction.length > scale) return null;
  return BigInt(whole + fraction.padEnd(scale, '0'));
}

function amountText(amount) {
  if (amount == null) return null;
  const digits = String(amount).padStart(scale + 1, '0');
  const fraction = digits.slice(-scale).replace(/0+$/, '');
  return digits.slice(0, -scale) + (fraction ? '.' + fraction : '');
}

export function parseStayMonths(input) {
  const raw = input.trim();
  if (!raw) return {};
  const months = Number(raw);
  if (!/^\d+$/.test(raw) || !Number.isSafeInteger(months) || months < 1) {
    return { error: '예상 거주 기간을 1개월 이상의 정수로 입력해 주세요.' };
  }
  return { months };
}

export function estimateRoomTerm(room, months) {
  if (!room || room.error) return { reason: '—' };
  if (room.rentType === 'stay') return { reason: '단기 제외' };
  if (room.roomSt !== 'available') return { reason: '입주 확인 필요' };
  if (room.rentType !== 'monthly_rent') return { reason: '임대 유형 확인' };
  if (months != null) {
    if (!Number.isSafeInteger(room.rentMin) || room.rentMin < 1) return { reason: '기간 확인 필요' };
    if (months < room.rentMin) return { reason: `최소 ${room.rentMin}개월` };
  }
  const monthly = room.comparableMonthly;
  const amount = roomAmount(monthly);
  if (amount == null) return { reason: '비용 확인 필요' };
  if (months == null) return { monthly };
  return { monthly, total: formatMoney(amountText(amount * BigInt(months))) };
}

export function monthlyBalance(total, limit) {
  const cost = roomAmount(total);
  const cap = roomAmount(limit);
  if (cost == null || cap == null) return null;
  if (cost === cap) return { over: false, text: '한도와 일치' };
  const over = cost > cap;
  const difference = formatMoney(amountText(over ? cost - cap : cap - cost));
  return { over, text: difference + (over ? ' 초과' : ' 여유') };
}

export function monthlyGaps(amounts, months = 1) {
  if (!Number.isSafeInteger(months) || months < 1) return [];
  const values = amounts.map(roomAmount);
  const known = values.filter(value => value != null);
  if (known.length < 2) return [];
  const minimum = known.reduce((a, b) => a < b ? a : b);
  const tied = known.filter(value => value === minimum).length > 1;
  return values.map(value => {
    if (value == null) return null;
    if (value === minimum) return tied ? '공동 최저' : '최저';
    return '+' + formatMoney(amountText((value - minimum) * BigInt(months)));
  });
}

export function rentPriceLabel(rentType) {
  if (rentType === 'monthly_rent') return '월세';
  return rentType === 'stay' ? '단기 이용료' : '임대료';
}

export function formatRoomCosts(room, months) {
  const costs = roomCosts(room);
  const rent = roomAmount(costs.rent);
  const fee = roomAmount(costs.managementFee);
  const currency = costs.unit == null || costs.unit === 'major' ? costs.currency ?? null : null;
  const monthly = room.rentType === 'monthly_rent';
  const total = monthly && currency === 'KRW' && costs.unit === 'major' && rent != null && fee != null
    ? amountText(rent + fee) : null;
  const comparableMonthly = room.roomSt === 'available' ? total : null;
  const term = Number.isSafeInteger(months) && months > 0
    ? estimateRoomTerm({ rentType: room.rentType, roomSt: room.roomSt, rentMin: room.rentMin, comparableMonthly }, months)
    : null;
  return {
    rentLabel: rentPriceLabel(room.rentType),
    monthlyFixed: monthly ? formatMoney(total, 'KRW', '미정') : null,
    comparableMonthly,
    term: term && { months, total: term.total, reason: term.reason },
    rent: formatMoney(amountText(rent), currency, '미정'),
    managementFee: formatMoney(amountText(fee), currency, '미정'),
    deposit: formatMoney(amountText(roomAmount(costs.refundableDeposit)), currency, '미정'),
  };
}
