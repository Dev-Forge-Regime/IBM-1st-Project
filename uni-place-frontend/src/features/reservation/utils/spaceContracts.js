import { slotTimestamp } from './slotTime';

export function isContractDay(value) {
  return typeof value === 'string' && Number.isFinite(slotTimestamp(value + 'T00:00'));
}

// Spring returns ISO calendar dates. Keep separate leases separate across gaps.
export function bookingBuildings(contracts, today) {
  const byId = new Map();
  for (const contract of contracts ?? []) {
    const buildingId = Number(contract.buildingId);
    if (!Number.isInteger(buildingId) || buildingId < 1) continue;

    const { contractStart: start, contractEnd: end } = contract;
    const dated = isContractDay(start) && isContractDay(end) && start <= end;
    if (dated && end < today) continue;
    const building = byId.get(buildingId) ?? {
      buildingId,
      buildingNm: contract.buildingNm || `건물 ${buildingId}`,
      buildingAddr: contract.buildingAddr,
      periods: [],
    };
    // Older responses can omit the dates. Leave eligibility to the timetable API.
    if (!dated) building.periods = null;
    else building.periods?.push({ start: start < today ? today : start, end });
    byId.set(buildingId, building);
  }
  for (const building of byId.values()) {
    if (!building.periods) continue;
    const periods = [];
    for (const period of building.periods.sort((a, b) => a.start.localeCompare(b.start))) {
      const last = periods.at(-1);
      if (!last || period.start > last.end) periods.push(period);
      else if (period.end > last.end) last.end = period.end;
    }
    building.periods = periods;
  }
  return [...byId.values()].sort((a, b) => b.buildingId - a.buildingId);
}
