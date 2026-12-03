import React from 'react';
import styles from './PolicySources.module.css';

export default function PolicySources({ sources }) {
  const documents = Array.isArray(sources)
    ? sources.filter((source) => typeof source?.title === 'string' && typeof source?.version === 'string')
    : [];
  if (!documents.length) return null;

  return (
    <div className={styles.sources}>
      <p className={styles.label}>조회한 정책 문서</p>
      <ul>
        {documents.map(({ path, title, version }) => (
          <li key={JSON.stringify([path, version])} title={path}>
            {title} <span className={styles.version}>버전 {version}</span>
          </li>
        ))}
      </ul>
    </div>
  );
}
