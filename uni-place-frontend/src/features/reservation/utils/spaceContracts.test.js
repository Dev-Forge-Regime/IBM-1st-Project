import { expect, it } from 'vitest';
import { bookingBuildings } from './spaceContracts';

const day = '2028-02-29';
function period(contractStart, contractEnd, buildingId = 1) {
  return { buildingId, contractStart, contractEnd };
}

it('clips active leases to Seoul today, merges overlaps, and keeps the days between leases unavailable', () => {
  const leases = [
    period('2028-03-10', '2028-03-15'),
    period('2028-03-03', '2028-03-04'),
    period('2028-02-28', '2028-03-02', '1'),
    period('2028-03-02', '2028-03-06'),
    period('2028-02-01', '2028-02-28', 2),
    period(day, day, 3),
  ];
  for (const order of [leases, [...leases].reverse()]) {
    expect(bookingBuildings(order, day)).toMatchObject([
      { buildingId: 3, periods: [{ start: day, end: day }] },
      { buildingId: 1, periods: [
        { start: day, end: '2028-03-06' },
        { start: '2028-03-10', end: '2028-03-15' },
      ] },
    ]);
  }
});

it('leaves incomplete date ranges to server validation only in the affected building', () => {
  const leases = [
    period(day, '2028-03-06'),
    period('2028-02-30', '2028-03-08'),
    period(day, null, 2),
    period(day, day, 2),
    period(day, day, 3),
  ];
  expect(bookingBuildings(leases, day)).toMatchObject([
    { buildingId: 3, periods: [{ start: day, end: day }] },
    { buildingId: 2, periods: null },
    { buildingId: 1, periods: null },
  ]);
});
