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

export function roomAmount(value) {
  if (typeof value === 'number' && (value < 0 || value > Number.MAX_SAFE_INTEGER)) return null;
  if (typeof value !== 'number' && typeof value !== 'string') return null;
  const amount = String(value);
  return /^\d+(?:\.\d{1,20})?$/.test(amount) && Number.isFinite(Number(amount)) ? amount : null;
}

// Align the decimal places before adding, including amounts sent as exact strings.
function monthlyFixed(costs, rent, fee) {
  if (costs.currency !== 'KRW' || costs.unit !== 'major' || rent == null || fee == null) return '미정';
  const [base, fraction = ''] = rent.split('.');
  const [extra, extraFraction = ''] = fee.split('.');
  const scale = Math.max(fraction.length, extraFraction.length);
  const total = BigInt(base + fraction.padEnd(scale, '0')) + BigInt(extra + extraFraction.padEnd(scale, '0'));
  const digits = String(total).padStart(scale + 1, '0');
  const amount = scale ? `${digits.slice(0, -scale)}.${digits.slice(-scale)}` : digits;
  return formatMoney(amount, 'KRW', '미정');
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
  return {
    rentLabel: rentPriceLabel(room.rentType),
    monthlyFixed: monthly ? monthlyFixed(costs, rent, fee) : null,
    rent: formatMoney(rent, currency, '미정'),
    managementFee: formatMoney(fee, currency, '미정'),
    deposit: formatMoney(roomAmount(costs.refundableDeposit), currency, '미정'),
  };
}
