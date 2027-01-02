import { rentTypeLabel, roomTypeLabel, statusLabel, sunLabel } from './roomLabels';
import { parseStayMonths } from './roomCosts';

const enums = {
  roomType: roomTypeLabel,
  rentType: rentTypeLabel,
  sunDirection: sunLabel,
  petAllowedYn: { Y: '반려동물 허용', N: '반려동물 불가' },
};

const integerFields = {
  buildingId: ['건물 번호', 1],
  roomNo: ['호실', 1],
  floor: ['층수', -2147483648],
  minRoomCapacity: ['최소 정원', 1],
  maxRoomCapacity: ['최대 정원', 1],
  minParkingCapacity: ['주차 대수', 0],
};

export function areaRange(min, max) {
  const range = {};
  for (const [key, value] of [['minRoomSize', min], ['maxRoomSize', max]]) {
    if (value == null || value === '') continue;
    if (!/^\d+(?:\.\d+)?$/.test(String(value)) || !Number.isFinite(Number(value))) {
      return { error: '면적은 0 이상의 숫자로 입력해 주세요.' };
    }
    range[key] = Number(value);
  }
  if (range.minRoomSize > range.maxRoomSize) return { error: '최소 면적이 최대 면적보다 큽니다.' };
  return { range };
}

export function rangeLabel(min, max, unit) {
  if (min == null && max == null) return '';
  if (min == null) return `${max}${unit} 이하`;
  if (max == null) return `${min}${unit} 이상`;
  return min === max ? `${min}${unit}` : `${min}~${max}${unit}`;
}

export function monthlySearch(months) {
  return { rentType: 'monthly_rent', roomSt: 'available', maxRentMin: months };
}

export function searchMonths(value) {
  const { months, error } = parseStayMonths(String(value ?? ''));
  if (!months || months > 2147483647) return { error: error || '거주 기간을 확인해 주세요.' };
  return { months };
}

// Only public search conditions may be added to the budget on explicit selection.
export function roomPreferences(query) {
  const { range, error } = areaRange(query.minRoomSize, query.maxRoomSize);
  if (error) return { error };
  if (query.roomSt && !Object.hasOwn(statusLabel, query.roomSt)) return { error: '입주 상태를 확인해 주세요.' };
  const filters = { ...range };
  for (const [key, [label, min]] of Object.entries(integerFields)) {
    const value = query[key];
    if (value == null || value === '') continue;
    const number = Number(value);
    if (!/^-?\d+$/.test(String(value)) || !Number.isInteger(number) || number < min || number > 2147483647) {
      return { error: `${label} 조건을 확인해 주세요.` };
    }
    filters[key] = number;
  }
  if (filters.minRoomCapacity > filters.maxRoomCapacity) return { error: '최소 정원이 최대 정원보다 큽니다.' };
  for (const [key, labels] of Object.entries(enums)) {
    if (!query[key]) continue;
    if (!Object.hasOwn(labels, query[key])) return { error: '지원하지 않는 검색 조건입니다.' };
    filters[key] = query[key];
  }
  if (query.buildingNm?.trim()) filters.buildingNm = query.buildingNm.trim();
  if (query.maxRentMin != null) {
    const term = searchMonths(query.maxRentMin);
    if (term.error) return { error: term.error };
    if ((query.rentType && query.rentType !== 'monthly_rent') || (query.roomSt && query.roomSt !== 'available')) {
      return { error: '거주 기간은 입주 가능한 월세방에만 적용할 수 있습니다.' };
    }
    // A zero or missing minimum does not confirm eligibility for the requested stay.
    filters.rentType = 'monthly_rent';
    filters.minRentMin = 1;
    filters.maxRentMin = term.months;
  }

  const summary = [
    filters.buildingNm || (filters.buildingId && `건물 번호 ${filters.buildingId}`),
    filters.roomNo && `${filters.roomNo}호`,
    filters.floor != null && `${filters.floor}층`,
    ...Object.entries(enums).map(([key, labels]) => labels[filters[key]]),
    filters.maxRentMin && `거주 ${filters.maxRentMin}개월`,
    rangeLabel(filters.minRoomSize, filters.maxRoomSize, '㎡'),
    rangeLabel(filters.minRoomCapacity, filters.maxRoomCapacity, '인'),
    filters.minParkingCapacity != null && `주차 ${filters.minParkingCapacity}대 이상`,
  ].filter(Boolean).join(' · ');
  return { filters, summary };
}

function inRange(value, min, max) {
  if (min == null && max == null) return true;
  if (!['number', 'string'].includes(typeof value) || !/^\d+(?:\.\d+)?$/.test(String(value))) return false;
  const number = Number(value);
  return Number.isFinite(number) && (min == null || number >= min) && (max == null || number <= max);
}

export function matchesPreferences(room, filters) {
  if (room.roomSt !== 'available') return false;
  if (filters.buildingNm && (typeof room.buildingNm !== 'string' ||
      !room.buildingNm.toLowerCase().includes(filters.buildingNm.toLowerCase()))) return false;
  for (const key of ['buildingId', 'roomNo', 'floor', ...Object.keys(enums)]) {
    if (filters[key] != null && filters[key] !== room[key]) return false;
  }
  if (filters.minRoomCapacity != null || filters.maxRoomCapacity != null) {
    if (!Number.isInteger(room.roomCapacity) || room.roomCapacity < 1) return false;
  }
  if (filters.minParkingCapacity != null && !Number.isInteger(room.parkingCapacity)) return false;
  if (filters.maxRentMin != null && (!Number.isInteger(room.rentMin) ||
      room.rentMin < 1 || room.rentMin > filters.maxRentMin)) return false;
  return inRange(room.roomCapacity, filters.minRoomCapacity, filters.maxRoomCapacity)
    && inRange(room.roomSize, filters.minRoomSize, filters.maxRoomSize)
    && inRange(room.parkingCapacity, filters.minParkingCapacity);
}
