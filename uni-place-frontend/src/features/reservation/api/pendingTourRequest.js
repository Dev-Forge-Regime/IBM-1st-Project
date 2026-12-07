const storageKey = 'uniplace.pending-tour-request';

export function readPendingTourRequest() {
  try {
    const key = sessionStorage.getItem(storageKey);
    return key && /^[0-9a-f]{32}$/.test(key) ? key : null;
  } catch {
    return null;
  }
}

export function rememberPendingTourRequest(key) {
  try {
    sessionStorage.setItem(storageKey, key);
  } catch {
    // The form can still retry with its in-memory key.
  }
}

export function clearPendingTourRequest(key) {
  try {
    if (key && readPendingTourRequest() === key) sessionStorage.removeItem(storageKey);
  } catch {
    // Storage may be disabled.
  }
}
