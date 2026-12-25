import { act, renderHook } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { comparisonKey, useRoomSelection } from './useRoomSelection';

afterEach(() => {
  vi.restoreAllMocks();
  sessionStorage.clear();
});

it('restores only unique public room IDs within the limit and isolates account selections', () => {
  const user = { userId: 'tenant' };
  sessionStorage.setItem(comparisonKey(user), JSON.stringify([0, -1, 1.5, '3', 2147483648, 7, 7, 4, 5, 6]));
  const first = renderHook(() => useRoomSelection(user));
  expect(first.result.current.ids).toEqual([7, 4, 5]);
  act(() => first.result.current.toggle(9));
  expect(first.result.current.ids).toEqual([7, 4, 5]);
  act(() => first.result.current.toggle(4));
  expect(sessionStorage.getItem(comparisonKey(user))).toBe('[7,5]');
  first.unmount();
  expect(renderHook(() => useRoomSelection(null)).result.current.ids).toEqual([]);
  expect(renderHook(() => useRoomSelection({ userId: 'other' })).result.current.ids).toEqual([]);
  const restored = renderHook(() => useRoomSelection(user));
  expect(restored.result.current.ids).toEqual([7, 5]);
  act(() => restored.result.current.clear());
  expect(sessionStorage.getItem(comparisonKey(user))).toBeNull();
});

it('keeps comparison usable if storage is corrupt or unavailable', () => {
  sessionStorage.setItem(comparisonKey(null), '{');
  const { result } = renderHook(() => useRoomSelection(null));
  expect(result.current.ids).toEqual([]);
  vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => { throw new Error('blocked'); });
  act(() => result.current.toggle(5));
  expect(result.current.ids).toEqual([5]);
});
