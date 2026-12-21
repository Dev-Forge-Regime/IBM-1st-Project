import React, { useCallback, useEffect, useRef, useState } from 'react';
import { buildingAccessApi, delegationScopes } from './api/buildingAccessApi';
import DelegatedBuildingRecords from './DelegatedBuildingRecords';
import { formatDelegationInstant } from './delegationDates';
import styles from './BuildingAccess.module.css';

function isActive(grant) {
  return (
    grant.status === 'ACTIVE' &&
    Object.hasOwn(delegationScopes, grant.scope) &&
    Date.parse(grant.expiresAt) > Date.now()
  );
}

export default function MyBuildingDelegations() {
  const [grants, setGrants] = useState([]);
  const [selectedId, setSelectedId] = useState(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const currentRequest = useRef(null);

  const loadGrants = useCallback(async () => {
    currentRequest.current?.abort();
    const request = new AbortController();
    currentRequest.current = request;
    setLoading(true);
    setError('');
    try {
      const data = await buildingAccessApi.mine(request.signal);
      if (request.signal.aborted) return;
      if (!Array.isArray(data))
        throw new Error('위임 목록을 불러오지 못했습니다. 다시 시도해 주세요.');
      const active = data.filter(isActive);
      setGrants(active);
      setSelectedId((id) =>
        active.some((grant) => grant.delegationId === id) ? id : null
      );
    } catch (failure) {
      if (request.signal.aborted) return;
      setGrants([]);
      setSelectedId(null);
      setError(failure.message);
    } finally {
      if (!request.signal.aborted) setLoading(false);
    }
  }, []);

  useEffect(() => {
    loadGrants();
    window.addEventListener('focus', loadGrants);
    return () => {
      window.removeEventListener('focus', loadGrants);
      currentRequest.current?.abort();
    };
  }, [loadGrants]);

  useEffect(() => {
    if (!grants.length) return undefined;
    const nearestExpiry = Math.min(
      ...grants.map((grant) => Date.parse(grant.expiresAt))
    );
    const timeout = setTimeout(
      () => {
        const active = grants.filter(isActive);
        setGrants(active);
        setSelectedId((id) =>
          active.some((grant) => grant.delegationId === id) ? id : null
        );
      },
      Math.min(2_147_483_647, Math.max(0, nearestExpiry - Date.now()))
    );
    return () => clearTimeout(timeout);
  }, [grants]);

  const handleAccessLost = useCallback(() => {
    setSelectedId(null);
    setNotice('위임 권한을 확인할 수 없어 현황을 숨겼습니다.');
    loadGrants();
  }, [loadGrants]);

  const selected = grants.find(
    (grant) => grant.delegationId === selectedId && isActive(grant)
  );

  return (
    <section className={styles.section} aria-label="받은 건물 위임">
      <div className={styles.actions}>
        <h2>받은 건물 위임</h2>
        <button
          type="button"
          className={styles.button}
          disabled={loading}
          onClick={() => {
            setNotice('');
            loadGrants();
          }}
        >
          위임 새로고침
        </button>
      </div>
      {notice && <p role="status">{notice}</p>}
      {loading ? (
        <p role="status">위임을 확인하는 중…</p>
      ) : error ? (
        <p className={styles.error} role="alert">
          {error}
        </p>
      ) : grants.length ? (
        <ul className={styles.list}>
          {grants.map((grant) => (
            <li key={grant.delegationId} className={styles.grant}>
              <button
                type="button"
                className={styles.button}
                aria-pressed={selected?.delegationId === grant.delegationId}
                onClick={() => {
                  setNotice('');
                  setSelectedId(grant.delegationId);
                }}
              >
                {grant.buildingName} · {delegationScopes[grant.scope].label}
              </button>
              <span>
                만료 (한국시간) {formatDelegationInstant(grant.expiresAt)}
              </span>
            </li>
          ))}
        </ul>
      ) : (
        <p>현재 받은 건물 위임이 없습니다.</p>
      )}
      {!loading && selected && (
        <DelegatedBuildingRecords
          key={selected.delegationId}
          grant={selected}
          onAccessLost={handleAccessLost}
        />
      )}
    </section>
  );
}
