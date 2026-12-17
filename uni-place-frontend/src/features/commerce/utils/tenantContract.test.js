import { afterEach, expect, it, vi } from 'vitest';
import { pickActiveTenantContract, pickActiveTenantContracts } from './tenantContract';

const lease = {
  contractStatus: 'active',
  contractStart: '2024-02-29',
  contractEnd: '2024-02-29',
};

afterEach(() => vi.useRealTimers());

it.each([
  ['2024-02-28T14:59:59.999Z', false],
  ['2024-02-28T15:00:00.000Z', true],
  ['2024-02-29T14:59:59.999Z', true],
  ['2024-02-29T15:00:00.000Z', false],
])('checks both inclusive lease dates in Seoul at %s', (now, active) => {
  vi.useFakeTimers().setSystemTime(new Date(now));
  expect(pickActiveTenantContract([lease])).toBe(active ? lease : null);
});

it('excludes invalid calendar dates and inactive leases', () => {
  vi.useFakeTimers().setSystemTime(new Date('2024-02-29T02:00:00Z'));
  expect(pickActiveTenantContracts([
    null, { ...lease, contractStatus: 'ended' },
    { ...lease, contractStart: null }, { ...lease, contractEnd: '2024-02-30' }, lease,
  ])).toEqual([lease]);
});
