import { describe, expect, it } from 'vitest';
import { formatRoomCosts, monthlyBalance, monthlyGaps } from './roomCosts';

const monthly = { rentType: 'monthly_rent', rentPrice: 500000, manageFee: 50000, deposit: 10000000 };
const structured = (overrides) => ({
  ...monthly,
  rentalCosts: { currency: 'KRW', unit: 'major', rent: 460000, managementFee: 40000, ...overrides },
});

describe('monthly room costs', () => {
  it('excludes the refundable deposit and keeps explicit zeros', () => {
    expect(formatRoomCosts(monthly)).toMatchObject({ monthlyFixed: '550,000원', deposit: '10,000,000원' });
    expect(formatRoomCosts(structured({ rent: 0, managementFee: 0, refundableDeposit: 0 }))).toMatchObject({
      monthlyFixed: '0원', deposit: '0원',
    });
    expect(formatRoomCosts(structured({ refundableDeposit: null }))).toMatchObject({
      monthlyFixed: '500,000원', deposit: '미정',
    });
  });

  it('never substitutes stale legacy amounts for a partial current response', () => {
    expect(formatRoomCosts(structured({ managementFee: null }))).toMatchObject({
      managementFee: '미정', monthlyFixed: '미정',
    });
    expect(formatRoomCosts(structured({ rent: undefined })).monthlyFixed).toBe('미정');
  });

  it('adds decimal amounts exactly without rounding through floating point', () => {
    expect(formatRoomCosts(structured({ rent: 0.1, managementFee: 0.2 })).monthlyFixed).toBe('0.3원');
    expect(formatRoomCosts(structured({ rent: '500000.25', managementFee: '10000.5' })).monthlyFixed)
      .toBe('510,000.75원');
    expect(formatRoomCosts(structured({ rent: '9007199254740993.99', managementFee: '0.01' })).monthlyFixed)
      .toBe('9,007,199,254,740,994원');
  });

  it.each(['stay', undefined, 'other'])('does not invent a billing period for %s', rentType => {
    expect(formatRoomCosts({ ...monthly, rentType }).monthlyFixed).toBeNull();
  });

  it.each([{ unit: 'minor' }, { unit: undefined }, { currency: 'USD' }, { currency: null }])(
    'does not assume won when currency or unit is unsupported (%o)', override => {
      expect(formatRoomCosts(structured(override)).monthlyFixed).toBe('미정');
    }
  );

  it.each(['', ' ', '1,000', -10, 'NaN', false, [], Infinity, Number.MAX_SAFE_INTEGER + 1])(
    'discards invalid management fees (%j)', managementFee => {
      expect(formatRoomCosts(structured({ managementFee }))).toMatchObject({
        monthlyFixed: '미정', managementFee: '미정',
      });
    }
  );
});

describe('monthly differences for available rooms', () => {
  const available = overrides => formatRoomCosts({ ...monthly, roomSt: 'available', ...overrides }).comparableMonthly;

  it('uses the lowest verified monthly amount, including an explicit zero', () => {
    expect(monthlyGaps([
      available({}), available({ rentPrice: 530000, manageFee: 0 }), available({ manageFee: null }),
    ])).toEqual(['+20,000원', '최저', null]);
    expect(monthlyGaps([
      available({ rentPrice: 0, manageFee: 0 }), available({ deposit: 0 }),
    ])).toEqual(['최저', '+550,000원']);
  });

  it('marks ties and subtracts exact decimal strings even above the safe integer limit', () => {
    expect(monthlyGaps([
      available({ rentPrice: '9007199254740993.99', manageFee: '0.01' }),
      available({ rentPrice: '9007199254740994', manageFee: 0 }),
      available({ rentPrice: '9007199254740994', manageFee: '0.01' }),
    ])).toEqual(['공동 최저', '공동 최저', '+0.01원']);
  });

  it.each([{ roomSt: 'contracted' }, { roomSt: null }, { rentType: 'stay' }, { rentType: null },
    { manageFee: null }, { currency: 'USD' }, { unit: 'minor' }])(
    'does not declare a single eligible listing lowest when the other is %o', override => {
      expect(monthlyGaps([available({}), available(override)])).toEqual([]);
    }
  );
});

describe('monthly spending limit', () => {
  it('reports exact differences above, below and at the limit', () => {
    expect(monthlyBalance('550000', 540000)).toEqual({ over: true, text: '10,000원 초과' });
    expect(monthlyBalance('530000', 540000)).toEqual({ over: false, text: '10,000원 여유' });
    expect(monthlyBalance('0', 0)).toEqual({ over: false, text: '한도와 일치' });
    expect(monthlyBalance('500000.01000000000001', 500000.01).text).toBe('0.00000000000001원 초과');
    expect(monthlyBalance('9007199254740993.25', 1).text).toBe('9,007,199,254,740,992.25원 초과');
  });

  it('does not treat an unknown amount or unset limit as zero', () => {
    expect(monthlyBalance(null, 500000)).toBeNull();
    expect(monthlyBalance('500000', undefined)).toBeNull();
  });
});
