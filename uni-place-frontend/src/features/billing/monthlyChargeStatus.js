import { currentSeoulDate } from '../../shared/utils/seoulMonth';

export const CHARGE_LABELS = {
  upcoming: '납부 예정',
  unpaid: '미납',
  overdue: '연체',
  prepaid: '선납',
  paid: '납부 완료',
  exempt: '결제 불필요',
  linked: '결제 확인 필요',
  duplicate: '중복 청구',
  amountUnknown: '금액 미확인',
  deadlineUnknown: '납부기한 미확인',
  pending: '대기',
  unknown: '상태 미확인',
};

const MONTH = /^[1-9]\d{3}-(0[1-9]|1[0-2])$/;

export function wonAmount(value) {
  if (typeof value === 'string' && /^\d{1,12}(?:\.0+)?$/.test(value)) value = Number(value);
  return Number.isInteger(value) && value >= 0 && value <= 999999999999 ? value : null;
}

export function rentDeadline(month, day) {
  if (!MONTH.test(month) || !Number.isInteger(day) || day < 1 || day > 31) return null;
  const [year, monthNumber] = month.split('-').map(Number);
  const lastDay = new Date(Date.UTC(year, monthNumber, 0)).getUTCDate();
  return month + '-' + String(Math.min(day, lastDay)).padStart(2, '0');
}

export function isCalendarDate(value) {
  return typeof value === 'string' && value.length === 10 &&
    rentDeadline(value.slice(0, 7), Number(value.slice(8))) === value;
}

function statusOf(charge, today) {
  if (charge.duplicate) return 'duplicate';
  if (charge.amount == null) return 'amountUnknown';
  const status = String(charge.chargeSt ?? '').toLowerCase();
  if (charge.isRent && ['unpaid', 'overdue'].includes(status)) {
    if (charge.paymentId != null) return 'linked';
    if (charge.amount === 0) return 'exempt';
  }
  if (status === 'paid') return charge.deadline > today ? 'prepaid' : 'paid';
  if (status === 'overdue' || status === 'pending') return status;
  if (status !== 'unpaid' || !charge.chargeType) return 'unknown';
  if (charge.isRent && !charge.deadline) return 'deadlineUnknown';
  return charge.deadline > today ? 'upcoming' : 'unpaid';
}

// Check the entire response before applying status filters or pagination.
export function classifyCharges(charges, today = currentSeoulDate()) {
  const counts = new Map();
  const rows = charges.map((charge) => {
    const isRent = ['rent', 'monthly_rent', 'charge'].includes(String(charge.chargeType ?? '').trim().toLowerCase());
    const month = MONTH.test(charge.billingDt) ? charge.billingDt : null;
    const deadline = isCalendarDate(charge.dueDate) && charge.dueDate.slice(0, 7) === month
      ? charge.dueDate : null;
    const rentKey = isRent && month && charge.contractId ? charge.contractId + '/' + month : null;
    if (rentKey) counts.set(rentKey, (counts.get(rentKey) || 0) + 1);
    return { ...charge, isRent, month, deadline, rentKey, amount: wonAmount(charge.price) };
  });
  for (const row of rows) {
    row.duplicate = counts.get(row.rentKey) > 1;
    row.statusKey = statusOf(row, today);
  }
  return rows;
}
