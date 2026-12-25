import { useEffect, useState } from 'react';

export const comparisonLimit = 3;

export function comparisonKey(user) {
  const id = user?.userId ?? user?.id;
  return id == null ? 'room-comparison:guest' : `room-comparison:member:${id}`;
}

export const validRoomId = id => Number.isSafeInteger(id) && id > 0 && id <= 2_147_483_647;

function readIds(key) {
  try {
    const ids = JSON.parse(sessionStorage.getItem(key));
    if (Array.isArray(ids)) return [...new Set(ids.filter(validRoomId))].slice(0, comparisonLimit);
  } catch {
    // Tabs without storage still support comparing rooms in memory.
  }
  return [];
}

// The list and detail views remount when the signed-in account changes.
export function useRoomSelection(user) {
  const key = comparisonKey(user);
  const [ids, setIds] = useState(() => readIds(key));

  useEffect(() => {
    try {
      if (ids.length) sessionStorage.setItem(key, JSON.stringify(ids));
      else sessionStorage.removeItem(key);
    } catch {
      // Storage may be blocked or full.
    }
  }, [ids, key]);

  function toggle(id) {
    if (!validRoomId(id)) return;
    setIds(current => {
      if (current.includes(id)) return current.filter(item => item !== id);
      return current.length < comparisonLimit ? [...current, id] : current;
    });
  }

  return { ids, toggle, clear: () => setIds([]) };
}
