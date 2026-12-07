import React, { useEffect, useId, useRef, useState } from 'react';
import { api } from '../../../app/http/axiosInstance';
import styles from './PolicySources.module.css';

function PolicySource({ source, showEntry }) {
  const { path, title, version, revision, entry } = source;
  const panelId = useId();
  const request = useRef(null);
  const [panel, setPanel] = useState(null);
  useEffect(() => () => request.current?.abort(), []);

  const label = <>{title} <span className={styles.version}>버전 {version}{showEntry && ` · 항목 ${entry + 1}`}</span></>;
  if (typeof path !== 'string' || typeof revision !== 'string' || !Number.isInteger(entry)) return label;

  async function toggle() {
    if (panel) {
      request.current?.abort();
      request.current = null;
      setPanel(null);
      return;
    }
    const controller = new AbortController();
    request.current = controller;
    setPanel({ loading: true });
    try {
      const response = await api.post('/ai/policies/source', { path, revision, entry }, { signal: controller.signal });
      const text = response.data?.data?.answer;
      if (!controller.signal.aborted) {
        setPanel(typeof text === 'string' && text ? { text } : { error: '정책 문서를 열 수 없습니다.' });
      }
    } catch (error) {
      if (controller.signal.aborted) return;
      switch (error?.response?.status) {
        case 409:
          setPanel({ error: '정책 문서가 개정되었습니다. 챗봇에 다시 질문해 주세요.' });
          break;
        case 404:
          setPanel({ error: '정책 문서를 열 수 없습니다.' });
          break;
        default:
          setPanel({ error: '정책 문서를 불러오지 못했습니다. 닫은 뒤 다시 열어 주세요.' });
      }
    }
  }

  return (
    <>
      <button type="button" className={styles.sourceButton} aria-expanded={Boolean(panel)}
        aria-controls={panelId} onClick={toggle}>
        {label}
      </button>
      <div id={panelId} hidden={!panel}>
        {panel?.loading && <p role="status">정책 문서 불러오는 중…</p>}
        {panel?.error && <p role="alert">{panel.error}</p>}
        {panel?.text && <pre className={styles.sourceText}>{panel.text}</pre>}
      </div>
    </>
  );
}

export default function PolicySources({ sources }) {
  const documents = Array.isArray(sources)
    ? sources.filter((source) => typeof source?.title === 'string' && typeof source?.version === 'string')
    : [];
  if (!documents.length) return null;

  return (
    <div className={styles.sources}>
      <p className={styles.label}>조회한 정책 문서</p>
      <ul>
        {documents.map((source) => (
          <li key={JSON.stringify([source.path, source.revision, source.entry, source.version])}>
            <PolicySource source={source} showEntry={Number.isInteger(source.entry) && documents.some(other =>
              other.path === source.path && other.title === source.title &&
              other.version === source.version && Number.isInteger(other.entry) && other.entry !== source.entry
            )} />
          </li>
        ))}
      </ul>
    </div>
  );
}
