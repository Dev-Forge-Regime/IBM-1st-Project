import { currentSeoulDate } from '../../../shared/utils/seoulMonth';

function isCalendarDate(value) {
  if (typeof value !== 'string' || !/^\d{4}-\d{2}-\d{2}$/.test(value)) return false;
  const date = new Date(value);
  return Number.isFinite(date.getTime()) && date.toISOString().slice(0, 10) === value;
}

function isActiveNow(contract, today) {
  if (!contract) return false;
  if (String(contract.contractStatus || '').toLowerCase() !== 'active') {
    return false;
  }
  const { contractStart: start, contractEnd: end } = contract;
  return isCalendarDate(start) && isCalendarDate(end) && start <= today && today <= end;
}

export function pickActiveTenantContract(contracts) {
  return pickActiveTenantContracts(contracts)[0] || null;
}

export function pickActiveTenantContracts(contracts) {
  const list = Array.isArray(contracts) ? contracts : [];
  const today = currentSeoulDate();
  return list.filter((contract) => isActiveNow(contract, today));
}
