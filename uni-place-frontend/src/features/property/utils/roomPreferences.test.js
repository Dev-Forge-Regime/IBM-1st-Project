import { describe, expect, it } from 'vitest';
import { areaRange, matchesPreferences, monthlySearch, roomPreferences } from './roomPreferences';

const request = {
  buildingId: 4, buildingNm: 'TEST', roomNo: 305, floor: 0,
  minRoomSize: 22.75, maxRoomSize: 22.75, minRoomCapacity: 2, maxRoomCapacity: 2,
  minParkingCapacity: 1, roomType: 'two_room', petAllowedYn: 'Y', rentType: 'stay', sunDirection: 's',
};
const room = {
  roomSt: 'available', buildingId: 4, buildingNm: 'My Test', roomNo: 305, floor: 0,
  roomSize: '22.75', roomCapacity: 2, parkingCapacity: 1, roomType: 'two_room',
  petAllowedYn: 'Y', rentType: 'stay', sunDirection: 's',
};

describe('room search preferences', () => {
  it('uses only the selected public conditions and keeps zero floors', () => {
    const { filters, summary } = roomPreferences({
      ...request, roomNo: '305', minRoomSize: '22.75', maxRoomSize: '22.750', userId: 'ignored',
      roomSt: 'available', sort: 'rentPrice', page: 2, maxRentPrice: 500000, items: [{}],
    });
    expect(filters).toEqual(request);
    expect(summary).toContain('0층');
    expect(summary).toContain('22.75㎡');
    expect(summary).toContain('투룸');
    expect(matchesPreferences(room, filters)).toBe(true);
    expect(roomPreferences({ floor: -1 }).filters).toEqual({ floor: -1 });
  });

  it.each([
    ['roomSt', 'reserved'], ['buildingId', 5], ['buildingNm', 'other'], ['roomNo', 401], ['floor', 1],
    ['roomSize', 22.751], ['roomSize', 22.749], ['roomCapacity', 1], ['roomCapacity', 3],
    ['parkingCapacity', 0], ['petAllowedYn', 'N'], ['roomType', 'loft'], ['rentType', 'monthly_rent'],
    ['sunDirection', 'w'],
  ])('drops a changed or unknown %s after the initial recommendation', (key, changed) => {
    expect(matchesPreferences({ ...room, [key]: changed }, request)).toBe(false);
    expect(matchesPreferences({ ...room, [key]: null }, request)).toBe(false);
  });

  it('requires availability even without extra conditions and distinguishes unknown parking from zero', () => {
    expect(matchesPreferences({}, {})).toBe(false);
    expect(matchesPreferences({ roomSt: 'available' }, {})).toBe(true);
    expect(matchesPreferences({ roomSt: 'available' }, { minParkingCapacity: 0 })).toBe(false);
    expect(matchesPreferences({ ...room, parkingCapacity: 0 }, { minParkingCapacity: 0 })).toBe(true);
    expect(matchesPreferences({ ...room, roomCapacity: 0 }, { maxRoomCapacity: 2 })).toBe(false);
    expect(matchesPreferences({ ...room, parkingCapacity: 1.5 }, { minParkingCapacity: 1 })).toBe(false);
    expect(areaRange('', '0')).toEqual({ range: { maxRoomSize: 0 } });
  });

  it('uses the planned months as an inclusive ceiling on a verified monthly minimum', () => {
    const criteria = monthlySearch(6);
    expect(criteria).toEqual({ roomSt: 'available', rentType: 'monthly_rent', maxRentMin: 6 });
    const { filters, summary } = roomPreferences({ ...criteria, maxRentMin: '06' });
    expect(filters).toEqual({ rentType: 'monthly_rent', minRentMin: 1, maxRentMin: 6 });
    expect(summary).toContain('거주 6개월');
    const listing = { ...room, rentType: 'monthly_rent' };
    for (const rentMin of [1, 3, 6]) expect(matchesPreferences({ ...listing, rentMin }, filters)).toBe(true);
    for (const rentMin of [7, 0, null, -1, 2.5, undefined, '3']) {
      expect(matchesPreferences({ ...listing, rentMin }, filters)).toBe(false);
    }
    expect(matchesPreferences({ ...room, rentMin: 3 }, filters)).toBe(false);
    expect(matchesPreferences(listing, {})).toBe(true);
  });

  it.each([
    { roomNo: 'one' }, { floor: 1.2 }, { buildingId: -2 }, { minParkingCapacity: -1 },
    { minRoomSize: '1e30' }, { minRoomSize: -1 }, { maxRoomCapacity: 0 },
    { minRoomSize: 25, maxRoomSize: 24 }, { minRoomCapacity: 3, maxRoomCapacity: 2 },
    { roomSt: 'invalid' }, { roomType: 'constructor' }, { sunDirection: 'x' }, { minRoomCapacity: 2147483648 },
    { maxRentMin: 0 }, { maxRentMin: '2e2' }, { maxRentMin: 1.5 }, { maxRentMin: 2147483648 },
    { rentType: 'stay', maxRentMin: 3 }, { roomSt: 'contracted', maxRentMin: 6 },
  ])('rejects invalid conditions before requesting recommendations %o', query => {
    expect(roomPreferences(query)).toEqual({ error: expect.any(String) });
  });
});
