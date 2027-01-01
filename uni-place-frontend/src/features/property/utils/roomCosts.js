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

export function monthlyBalance(total, limit) {
  const cost = roomAmount(total);
  const cap = roomAmount(limit);
  if (cost == null || cap == null) return null;
  if (cost === cap) return { over: false, text: '한도와 일치' };
  const over = cost > cap;
  const difference = formatMoney(amountText(over ? cost - cap : cap - cost));
  return { over, text: difference + (over ? ' 초과' : ' 여유') };
}

export function monthlyGaps(amounts) {
  const values = amounts.map(roomAmount);
  const known = values.filter(value => value != null);
  if (known.length < 2) return [];
  const minimum = known.reduce((a, b) => a < b ? a : b);
  const tied = known.filter(value => value === minimum).length > 1;
  return values.map(value => {
    if (value == null) return null;
    if (value === minimum) return tied ? '공동 최저' : '최저';
    return '+' + formatMoney(amountText(value - minimum));
  });
}

export function rentPriceLabel(rentType) {
  if (rentType === 'monthly_rent') return '월세';
  return rentType === 'stay' ? '단기 이용료' : '임대료';
}

export function formatRoomCosts(room) {
  const costs = roomCosts(room);
  const rent = roomAmount(costs.rent);
  const fee = roomAmount(costs.managementFee);
  const currency = costs.unit == null || costs.unit === 'major' ? costs.currency ?? null : null;
  const monthly = room.rentType === 'monthly_rent';
  const total = monthly && currency === 'KRW' && costs.unit === 'major' && rent != null && fee != null
    ? amountText(rent + fee) : null;
  return {
    rentLabel: rentPriceLabel(room.rentType),
    monthlyFixed: monthly ? formatMoney(total, 'KRW', '미정') : null,
    comparableMonthly: room.roomSt === 'available' ? total : null,
    rent: formatMoney(amountText(rent), currency, '미정'),
    managementFee: formatMoney(amountText(fee), currency, '미정'),
    deposit: formatMoney(amountText(roomAmount(costs.refundableDeposit)), currency, '미정'),
  };
}
