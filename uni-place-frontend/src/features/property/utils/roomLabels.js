export const roomTypeLabel = {
  one_room: '원룸',
  two_room: '투룸',
  three_room: '쓰리룸',
  share: '쉐어',
  loft: '로프트(복층)',
};

export const statusLabel = {
  available: '입주 가능',
  reserved: '예약 중',
  contracted: '계약 중',
  repair: '수리 중',
  cleaning: '청소 중',
};

export const rentTypeLabel = { monthly_rent: '월세', stay: '단기' };
export const sunLabel = { s: '남향', n: '북향', e: '동향', w: '서향' };
export const withUnit = (value, unit) => value == null || value === '' ? '미정' : `${value}${unit}`;
