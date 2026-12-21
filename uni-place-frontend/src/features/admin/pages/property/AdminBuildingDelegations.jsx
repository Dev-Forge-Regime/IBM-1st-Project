import React, { useEffect, useRef, useState } from 'react';
import Modal from '../../../../shared/components/Modal/Modal';
import { newRequestId } from '../../../../shared/utils/requestId';
import {
  buildingAccessApi,
  delegationScopes,
} from '../../../building-access/api/buildingAccessApi';
import {
  formatDelegationInstant,
  seoulExpirationToInstant,
} from '../../../building-access/delegationDates';
import DelegationPagination from '../../../building-access/DelegationPagination';
import styles from '../../../building-access/BuildingAccess.module.css';

const statuses = { ACTIVE: '유효', REVOKED: '회수됨', EXPIRED: '만료됨' };
const grantNotices = {
  ACTIVE: '읽기 위임을 부여했습니다.',
  REVOKED: '이 요청의 읽기 위임은 이미 회수되었습니다.',
  EXPIRED: '이 요청의 읽기 위임은 이미 만료되었습니다.',
};
const revokeNotices = {
  REVOKED: '읽기 위임이 회수된 상태입니다.',
  EXPIRED: '읽기 위임이 회수 전에 만료되었습니다.',
};

export default function AdminBuildingDelegations({ building, onClose }) {
  const { buildingId, buildingNm } = building;
  const [userId, setUserId] = useState('');
  const [scope, setScope] = useState('CONTRACT_READ');
  const [expiration, setExpiration] = useState('');
  const [page, setPage] = useState(1);
  const [version, setVersion] = useState(0);
  const [history, setHistory] = useState(null);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState(null);
  const [busy, setBusy] = useState(false);
  const [actionError, setActionError] = useState('');
  const [notice, setNotice] = useState('');
  const attempt = useRef(null);
  const mutation = useRef(null);
  const blocked = loadError?.status === 401 || loadError?.status === 403;

  useEffect(() => {
    const request = new AbortController();
    setLoading(true);
    setLoadError(null);
    buildingAccessApi
      .history(buildingId, page, request.signal)
      .then((data) => {
        if (!request.signal.aborted) setHistory(data);
      })
      .catch((error) => {
        if (!request.signal.aborted) {
          setHistory(null);
          setLoadError(error);
        }
      })
      .finally(() => {
        if (!request.signal.aborted) setLoading(false);
      });
    return () => request.abort();
  }, [buildingId, page, version]);

  useEffect(() => () => mutation.current?.abort(), []);

  function edit(setter, value) {
    attempt.current = null;
    setter(value);
  }

  async function runMutation(operation, notices, onConfirmed) {
    if (mutation.current) return;
    const request = new AbortController();
    mutation.current = request;
    setBusy(true);
    setActionError('');
    setNotice('');
    try {
      const result = await operation(request.signal);
      if (request.signal.aborted) return;
      if (Object.hasOwn(notices, result?.status)) {
        onConfirmed?.();
        setNotice(notices[result.status]);
      } else {
        setActionError(
          '요청 결과를 확인할 수 없습니다. 위임 이력을 확인해 주세요.'
        );
      }
      setVersion((value) => value + 1);
    } catch (error) {
      if (request.signal.aborted) return;
      if (error.status === 401 || error.status === 403) {
        setHistory(null);
        setLoadError(error);
      } else if (error.status === 409) {
        setActionError(
          '요청이 현재 위임 상태와 충돌합니다. 최근 이력에서 유효한 위임을 확인해 주세요.'
        );
        setVersion((value) => value + 1);
      } else {
        setActionError(error.message);
      }
    } finally {
      if (mutation.current === request) mutation.current = null;
      if (!request.signal.aborted) setBusy(false);
    }
  }

  function grant(event) {
    event.preventDefault();
    if (mutation.current || loading || blocked) return;
    const expiresAt = seoulExpirationToInstant(expiration);
    const target = userId.trim();
    if (
      !target ||
      !expiresAt ||
      (!attempt.current && Date.parse(expiresAt) <= Date.now())
    ) {
      setActionError(
        '대상 사용자 ID와 현재보다 뒤인 만료 시각을 입력해 주세요.'
      );
      return;
    }
    const requestId = attempt.current ?? newRequestId();
    attempt.current = requestId;
    runMutation(
      (signal) =>
        buildingAccessApi.grant(
          buildingId,
          { requestId, userId: target, scope, expiresAt },
          signal
        ),
      grantNotices,
      () => {
        attempt.current = null;
        setUserId('');
        setExpiration('');
        setPage(1);
      }
    );
  }

  function revoke(row) {
    if (mutation.current || loading || blocked) return;
    runMutation(
      (signal) =>
        buildingAccessApi.revoke(buildingId, row.delegationId, signal),
      revokeNotices
    );
  }

  return (
    <Modal
      open
      title={`${buildingNm || buildingId} 위임 관리`}
      onClose={onClose}
      size="lg"
    >
      <div className={styles.section}>
        {!blocked && (
          <form className={styles.form} onSubmit={grant}>
            <label>
              대상 사용자 ID
              <input
                required
                maxLength={50}
                value={userId}
                disabled={busy}
                onChange={(e) => edit(setUserId, e.target.value)}
              />
            </label>
            <label>
              읽기 권한
              <select
                value={scope}
                disabled={busy}
                onChange={(e) => edit(setScope, e.target.value)}
              >
                {Object.entries(delegationScopes).map(([value, option]) => (
                  <option key={value} value={value}>
                    {option.label}
                  </option>
                ))}
              </select>
            </label>
            <label>
              만료 시각 (한국시간)
              <input
                required
                type="datetime-local"
                value={expiration}
                disabled={busy}
                onChange={(e) => edit(setExpiration, e.target.value)}
              />
            </label>
            <button
              type="submit"
              className={styles.button}
              disabled={busy || loading}
            >
              위임 부여
            </button>
          </form>
        )}
        {actionError && (
          <p className={styles.error} role="alert">
            {actionError}
          </p>
        )}
        {notice && <p role="status">{notice}</p>}
        <div className={styles.actions}>
          <h3>위임 이력</h3>
          <button
            type="button"
            className={styles.button}
            disabled={loading || busy}
            onClick={() => setVersion((value) => value + 1)}
          >
            이력 새로고침
          </button>
        </div>
        {loading ? (
          <p role="status">위임 이력을 불러오는 중…</p>
        ) : loadError ? (
          <p className={styles.error} role="alert">
            {loadError.message}
          </p>
        ) : history?.content?.length ? (
          <div className={styles.tableWrap}>
            <table className={styles.table}>
              <thead>
                <tr>
                  <th scope="col">사용자 ID</th>
                  <th scope="col">권한</th>
                  <th scope="col">부여 (한국시간)</th>
                  <th scope="col">만료 (한국시간)</th>
                  <th scope="col">상태</th>
                  <th scope="col">관리</th>
                </tr>
              </thead>
              <tbody>
                {history.content.map((row) => (
                  <tr key={row.delegationId}>
                    <td>{row.userId}</td>
                    <td>{delegationScopes[row.scope]?.label ?? row.scope}</td>
                    <td>{formatDelegationInstant(row.grantedAt)}</td>
                    <td>{formatDelegationInstant(row.expiresAt)}</td>
                    <td>
                      {statuses[row.status] ?? row.status}
                      {row.revokedAt
                        ? ` · ${formatDelegationInstant(row.revokedAt)}`
                        : ''}
                    </td>
                    <td>
                      {row.status === 'ACTIVE' && (
                        <button
                          type="button"
                          className={styles.button}
                          disabled={busy}
                          aria-label={`${row.userId} ${delegationScopes[row.scope]?.label} 위임 회수`}
                          onClick={() => revoke(row)}
                        >
                          회수
                        </button>
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        ) : (
          <p>이 건물에 위임 기록이 없습니다.</p>
        )}
        {history && (
          <DelegationPagination
            page={page}
            totalPages={history.totalPages}
            busy={busy || loading}
            onChange={setPage}
          />
        )}
      </div>
    </Modal>
  );
}
