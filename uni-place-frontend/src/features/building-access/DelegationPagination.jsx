import React from 'react';
import styles from './BuildingAccess.module.css';

export default function DelegationPagination({
  page,
  totalPages,
  busy,
  onChange,
}) {
  if (totalPages < 2) return null;
  return (
    <nav className={styles.actions} aria-label="페이지 이동">
      <button
        type="button"
        className={styles.button}
        disabled={busy || page <= 1}
        onClick={() => onChange(page - 1)}
      >
        이전
      </button>
      <span>
        {page} / {totalPages}
      </span>
      <button
        type="button"
        className={styles.button}
        disabled={busy || page >= totalPages}
        onClick={() => onChange(page + 1)}
      >
        다음
      </button>
    </nav>
  );
}
