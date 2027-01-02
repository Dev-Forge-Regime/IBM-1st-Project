import { rentPriceLabel, roomAmount, roomCosts } from './roomCosts';

export function budgetFields(rentType) {
  return [
    { label: rentPriceLabel(rentType), cost: 'rent', min: 'minRentPrice', max: 'maxRentPrice' },
    { label: '관리비', cost: 'managementFee', min: 'minManageFee', max: 'maxManageFee' },
    { label: '보증금', cost: 'refundableDeposit', min: 'minDeposit', max: 'maxDeposit' },
  ];
}

const keys = budgetFields().flatMap(({ min, max }) => [min, max]);

export function readBudget(params = new URLSearchParams()) {
  return Object.fromEntries(keys.map(key => [key, params.get(key) || undefined]));
}

export function budgetMatchLabel(rentType, budget) {
  const labels = budgetFields(rentType)
    .filter(({ min, max }) => budget[min] != null || budget[max] != null)
    .map(field => field.label);
  return labels.length ? labels.join('·') + ' 조건 충족' : '';
}

export function parseBudgetAmount(input, label) {
  const raw = String(input ?? '').trim();
  if (!raw) return {};
  if (!/^(?:\d+|\d{1,3}(?:,\d{3})+)(?:\.\d{1,2})?$/.test(raw)) {
    return { error: `${label}에 0원 이상의 금액을 입력해 주세요. 소수점 두 자리까지 가능합니다.` };
  }
  const value = Number(raw.replaceAll(',', ''));
  if (value >= 1e12) return { error: `${label} 금액은 1조 원 미만으로 입력해 주세요.` };
  return { amount: value };
}

// Keep budget-only requests limited to the six numeric filters.
export function parseBudget(values) {
  const budget = {};
  for (const { label, min, max } of budgetFields(values.rentType)) {
    for (const key of [min, max]) {
      const { amount, error } = parseBudgetAmount(values[key], label);
      if (error) return { error };
      if (amount != null) budget[key] = amount;
    }
    if (budget[min] > budget[max]) return { error: `${label} 최솟값이 최댓값보다 큽니다.` };
  }
  return { budget };
}

export function budgetIssues(room, budget) {
  const costs = roomCosts(room);
  const issues = [];
  for (const { label, cost, min, max } of budgetFields(room.rentType)) {
    if (budget[min] == null && budget[max] == null) continue;
    const value = roomAmount(costs[cost]);
    if (costs.currency !== 'KRW' || costs.unit !== 'major' || value == null) {
      issues.push(`${label} 확인 필요`);
    } else if (budget[max] != null && value > roomAmount(budget[max])) {
      issues.push(`${label} 초과`);
    } else if (budget[min] != null && value < roomAmount(budget[min])) {
      issues.push(`${label} 미달`);
    }
  }
  return issues;
}
