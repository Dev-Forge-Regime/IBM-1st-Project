import { describe, expect, it } from 'vitest';
import { formatRoomCosts } from './roomCosts';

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
