import React, { useEffect, useRef, useState } from 'react';
import { buildingAccessApi, delegationScopes } from './api/buildingAccessApi';
import DelegationPagination from './DelegationPagination';
import styles from './BuildingAccess.module.css';

const contractLabels = {
  requested: '요청',
  approved: '승인',
  active: '계약 중',
  ended: '종료',
  cancelled: '취소',
};
const inspectionLabels = {
  completed: '완료',
  issue_detected: '문제 감지',
  no_change: '변화 없음',
  analysis_pending: '분석 대기',
  analysis_running: '분석 중',
  analysis_cancelled: '분석 취소',
  analysis_failed: '분석 실패',
};
const columns = {
  CONTRACT_READ: ['계약 번호', '방 번호', '계약 상태', '시작일', '종료일'],
  INSPECTION_READ: [
    '점검 번호',
    '공간 유형',
    '공간 번호',
    '점검 상태',
    '점검 일시 (한국시간)',
  ],
};

function isAccessLost(error) {
  return [401, 403, 404].includes(error.status);
}

function rowCells(scope, row) {
  if (scope === 'CONTRACT_READ') {
    return [
      row.contractId,
      row.roomNo,
      contractLabels[row.contractStatus] ?? row.contractStatus,
      row.contractStart,
      row.contractEnd,
    ];
  }
  return [
    row.inspectionId,
    row.spaceType,
    row.spaceId,
    inspectionLabels[row.inspectionStatus] ?? row.inspectionStatus,
    row.createdAt?.replace('T', ' ').slice(0, 16),
  ];
}

export default function DelegatedBuildingRecords({ grant, onAccessLost }) {
  const { buildingId, buildingName, scope } = grant;
  const [page, setPage] = useState(1);
  const [records, setRecords] = useState(null);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState('');
  const [summary, setSummary] = useState('');
  const [summaryBusy, setSummaryBusy] = useState(false);
  const [summaryError, setSummaryError] = useState('');
  const summaryRequest = useRef(null);

  useEffect(() => {
    const request = new AbortController();
    buildingAccessApi
      .records(buildingId, scope, page, request.signal)
      .then((data) => {
        if (request.signal.aborted) return;
        if (!Array.isArray(data?.content))
          throw new Error('건물 현황을 불러오지 못했습니다.');
        setRecords(data);
      })
      .catch((error) => {
        if (request.signal.aborted) return;
        if (isAccessLost(error)) onAccessLost();
        else setLoadError(error.message);
      })
      .finally(() => {
        if (!request.signal.aborted) setLoading(false);
      });
    return () => request.abort();
  }, [buildingId, scope, page, onAccessLost]);

  useEffect(() => () => summaryRequest.current?.abort(), []);

  function changePage(nextPage) {
    setRecords(null);
    setLoadError('');
    setLoading(true);
    setPage(nextPage);
  }

  async function loadSummary() {
    if (summaryRequest.current) return;
    const request = new AbortController();
    summaryRequest.current = request;
    setSummary('');
    setSummaryError('');
    setSummaryBusy(true);
    try {
      const data = await buildingAccessApi.summary(
        buildingId,
        scope,
        request.signal
      );
      if (request.signal.aborted) return;
      if (typeof data?.answer !== 'string' || !data.answer.trim())
        throw new Error('요약을 불러오지 못했습니다.');
      setSummary(data.answer);
    } catch (error) {
      if (request.signal.aborted) return;
      if (isAccessLost(error)) onAccessLost();
      else setSummaryError(error.message);
    } finally {
      if (summaryRequest.current === request) summaryRequest.current = null;
      if (!request.signal.aborted) setSummaryBusy(false);
    }
  }

  return (
    <section
      className={styles.section}
      aria-label={`${buildingName} ${delegationScopes[scope].label}`}
    >
      <div className={styles.actions}>
        <h3>
          {buildingName} · {delegationScopes[scope].label}
        </h3>
        <button
          type="button"
          className={styles.button}
          disabled={loading || Boolean(loadError) || summaryBusy}
          onClick={loadSummary}
        >
          AI 현황 요약
        </button>
      </div>
      {summaryBusy && <p role="status">요약을 불러오는 중…</p>}
      {summaryError && (
        <p className={styles.error} role="alert">
          {summaryError}
        </p>
      )}
      {summary && (
        <p className={styles.summary} role="status">
          {summary}
        </p>
      )}
      {loading ? (
        <p role="status">건물 현황을 불러오는 중…</p>
      ) : loadError ? (
        <p className={styles.error} role="alert">
          {loadError}
        </p>
      ) : records?.content.length ? (
        <div className={styles.tableWrap}>
          <table className={styles.table}>
            <thead>
              <tr>
                {columns[scope].map((label) => (
                  <th key={label} scope="col">
                    {label}
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {records.content.map((row) => {
                const cells = rowCells(scope, row);
                return (
                  <tr key={cells[0]}>
                    {cells.map((value, index) => (
                      <td key={columns[scope][index]}>{value ?? '—'}</td>
                    ))}
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      ) : (
        <p>조회할 현황이 없습니다.</p>
      )}
      {records && (
        <DelegationPagination
          page={page}
          totalPages={records.totalPages}
          busy={loading}
          onChange={changePage}
        />
      )}
    </section>
  );
}
