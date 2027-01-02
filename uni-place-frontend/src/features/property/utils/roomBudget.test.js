import { describe, expect, it } from 'vitest';
import { budgetIssues, budgetMatchLabel, parseBudget, parseBudgetAmount, readBudget } from './roomBudget';

describe('room budgets', () => {
  it('retains zero and parses only the requested price fields', () => {
    const params = new URLSearchParams('maxManageFee=0&minRentPrice=50,000.25&maxDeposit=9000000&floor=7&items=99');
    expect(parseBudget(readBudget(params))).toEqual({
      budget: { maxManageFee: 0, minRentPrice: 50000.25, maxDeposit: 9000000 },
    });
    expect(parseBudget({ maxDeposit: '', floor: 2 })).toEqual({ budget: {} });
  });

  it.each(['-1', '1,2', '1e6', 'NaN', 'Infinity', '0.001', '1000000000000'])(
    'rejects an invalid or unsupported amount %s', amount => {
      expect(parseBudget({ rentType: 'monthly_rent', maxRentPrice: amount }).error).toContain('월세');
    }
  );

  it.each([
    ['stay', '단기 이용료'], ['monthly_rent', '월세'], [undefined, '임대료'],
  ])('labels the rent filter and comparisons for %s', (rentType, label) => {
    expect(parseBudget({ rentType, minRentPrice: 1, maxRentPrice: 0 }).error).toBe(
      `${label} 최솟값이 최댓값보다 큽니다.`
    );
    expect(parseBudget({ rentType, maxRentPrice: 0 })).toEqual({ budget: { maxRentPrice: 0 } });
    expect(budgetIssues({ rentType, rentPrice: 1 }, { maxRentPrice: 0 })).toEqual([`${label} 초과`]);
  });

  it('rejects inverted ranges and includes both endpoints', () => {
    expect(parseBudget({ minDeposit: 10, maxDeposit: 0 }).error).toContain('보증금');
    expect(budgetIssues({ deposit: 0, manageFee: 25.3 }, {
      minDeposit: 0, maxDeposit: 0, minManageFee: 25, maxManageFee: 25.3,
    })).toEqual([]);
    expect(budgetIssues({ rentType: 'monthly_rent', rentPrice: 999, manageFee: 27 }, {
      minRentPrice: 1000, maxManageFee: 25,
    })).toEqual(['월세 미달', '관리비 초과']);
  });

  it('checks decimal strings against both limits without rounding to the nearest number', () => {
    const limits = { maxRentPrice: 500000, minManageFee: 10000.01, maxDeposit: 10000000000 };
    expect(budgetIssues({ rentType: 'monthly_rent', rentPrice: '500000.000000000001',
      manageFee: '10000.009999999999999', deposit: '10000000000.00000001' }, limits))
      .toEqual(['월세 초과', '관리비 미달', '보증금 초과']);
    expect(budgetIssues({ rentPrice: '500000.00', manageFee: '10000.010', deposit: '10000000000' }, limits))
      .toEqual([]);
  });

  it('requires a known amount in won only for the selected components', () => {
    expect(budgetIssues({ rentType: 'monthly_rent', currency: 'USD', rentPrice: 500 }, { maxRentPrice: 500000 })).toEqual(['월세 확인 필요']);
    for (const override of [{ currency: 'USD' }, { unit: 'minor' }, { managementFee: null },
      { managementFee: false }, { managementFee: ['0'] }, { managementFee: '' }]) {
      const room = { manageFee: 0, rentalCosts: { currency: 'KRW', unit: 'major', managementFee: 0, ...override } };
      expect(budgetIssues(room, { maxManageFee: 0 })).toEqual(['관리비 확인 필요']);
      expect(budgetIssues(room, {})).toEqual([]);
    }
  });
});

describe('comparison limits', () => {
  it('names only the filters applied to this listing, including a zero cap', () => {
    expect(budgetMatchLabel('monthly_rent', { maxRentPrice: 530000 })).toBe('월세 조건 충족');
    expect(budgetMatchLabel('stay', { minRentPrice: 0, maxRentPrice: 300000, maxManageFee: 0 }))
      .toBe('단기 이용료·관리비 조건 충족');
    expect(budgetMatchLabel(null, { minDeposit: 0 })).toBe('보증금 조건 충족');
  });

  it('uses the same amount syntax and never forwards a comparison limit as a search filter', () => {
    expect(parseBudgetAmount('', '월 한도')).toEqual({});
    expect(parseBudgetAmount('0', '월 한도')).toEqual({ amount: 0 });
    expect(parseBudgetAmount('540,000.01', '월 한도')).toEqual({ amount: 540000.01 });
    for (const invalid of ['-1', '1_0', '1,2', '1e10', '1.005', '1000000000000']) {
      expect(parseBudgetAmount(invalid, '월 한도').error).toContain('월 한도');
    }
    expect(parseBudget({ monthlyLimit: 540000, maxRentPrice: 530000 })).toEqual({ budget: { maxRentPrice: 530000 } });
  });
});
