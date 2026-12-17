import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { formatMoney } from '../../../../shared/utils/formatMoney';
import { adminApi } from '../../api/adminApi';
import { CHARGE_LABELS, classifyCharges } from '../../../billing/monthlyChargeStatus';
import RentChargeDialog, { canIssueRent, OriginalContractLink } from './RentChargeDialog';
import styles from './AdminRentManagement.module.css';

const CONTRACT_FILTERS = [
  { key: 'active', label: '계약중' },
  { key: 'ended', label: '종료 내역' },
];

async function fetchAllContracts(signal) {
  const all = [];
  let page = 1;
  let totalPages = 1;
  while (!signal.aborted && page <= totalPages) {
    const res = await adminApi.getContracts({
      page, size: 100, sort: 'contractId', direct: 'DESC', signal,
    });
    if (!Array.isArray(res?.content)) throw new Error('계약 목록을 확인할 수 없습니다.');
    all.push(...res.content);
    totalPages = Number(res.totalPages ?? 1);
    page += 1;
  }
  return all;
}

function contractRows(contracts, charges) {
  const byContract = new Map();
  for (const row of classifyCharges(charges)) {
    if (!row.isRent || !row.contractId) continue;
    const key = String(row.contractId);
    if (!byContract.has(key)) byContract.set(key, []);
    byContract.get(key).push(row);
  }
  return contracts.filter((contract) => contract.contractStatus !== 'cancelled').map((contract) => {
    const rents = byContract.get(String(contract.contractId)) ?? [];
    const counts = new Map();
    for (const { statusKey } of rents) counts.set(statusKey, (counts.get(statusKey) || 0) + 1);
    return { contract, rents, counts };
  });
}

function RentHistory({ rents }) {
  if (!rents.length) return '–';
  return (
    <details className={styles.history}>
      <summary>청구 {rents.length}건</summary>
      <ul>
        {rents.map((row) => (
          <li key={row.chargeId}>
            <strong>{row.month ?? '청구월 미확인'} · {formatMoney(row.amount, 'KRW', '금액 미확인')}</strong>
            <div>납부기한 {row.deadline || '미확인'} · {CHARGE_LABELS[row.statusKey]}</div>
          </li>
        ))}
      </ul>
    </details>
  );
}

export default function AdminRentManagement() {
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [rows, setRows] = useState([]);
  const [filters, setFilters] = useState(new Set());
  const [chargeFilter, setChargeFilter] = useState('all');
  const [selected, setSelected] = useState(null);
  const [notice, setNotice] = useState(null);
  const active = useRef(null);

  const load = useCallback(async () => {
    active.current?.abort();
    const request = new AbortController();
    active.current = request;
    setLoading(true);
    setError('');
    try {
      const [contracts, charges] = await Promise.all([
        fetchAllContracts(request.signal), adminApi.getMonthlyCharges(),
      ]);
      if (request.signal.aborted) return;
      if (!Array.isArray(charges)) throw new Error('월세 청구 내역을 확인할 수 없습니다.');
      setRows(contractRows(contracts, charges));
    } catch (e) {
      if (request.signal.aborted) return;
      setRows([]);
      setError(e?.message || '월세 관리 데이터를 불러오지 못했습니다.');
    } finally {
      if (!request.signal.aborted) setLoading(false);
    }
  }, []);

  useEffect(() => {
    load();
    return () => active.current?.abort();
  }, [load]);

  const toggleFilter = (key) => {
    setFilters((prev) => {
      const next = new Set(prev);
      if (next.has(key)) next.delete(key);
      else next.add(key);
      return next;
    });
  };

  const filteredRows = useMemo(() => rows.filter(({ contract, rents, counts }) => {
    const state = contract.contractStatus === 'approved' ? 'active' : contract.contractStatus;
    if (filters.size && !filters.has(state)) return false;
    if (chargeFilter === 'empty') return !rents.length;
    return chargeFilter === 'all' || counts.has(chargeFilter);
  }), [rows, filters, chargeFilter]);

  const complete = (conflict, month) => {
    const target = `계약 #${selected.contract.contractId} · ${month} 월세`;
    setSelected(null);
    setNotice({
      conflict,
      text: conflict
        ? target + '가 이미 등록되었습니다. 새로 조회한 청구 내역을 다시 확인해 주세요.'
        : target + '를 등록했습니다.',
    });
    load();
  };

  return (
    <section className={styles.wrap}>
      <div className={styles.topRow}>
        <div>
          <h2 className={styles.title}>월세 관리</h2>
          <p className={styles.sub}>전체 계약 <strong>{filteredRows.length}</strong>건</p>
        </div>
        <button type="button" className={styles.refreshBtn} onClick={load} disabled={loading}>
          {loading ? '로딩중...' : '새로고침'}
        </button>
      </div>

      <div className={styles.filterBox}>
        {CONTRACT_FILTERS.map((item) => (
          <label key={item.key} className={styles.checkboxLabel}>
            <input type="checkbox" checked={filters.has(item.key)} onChange={() => toggleFilter(item.key)} />
            <span>{item.label}</span>
          </label>
        ))}
        <label className={styles.checkboxLabel}>청구 상태
          <select value={chargeFilter} onChange={(e) => setChargeFilter(e.target.value)}>
            <option value="all">전체</option>
            <option value="empty">청구 없음</option>
            {Object.entries(CHARGE_LABELS).map(([key, label]) => <option key={key} value={key}>{label}</option>)}
          </select>
        </label>
      </div>

      {notice && (
        <div className={notice.conflict ? styles.errorBox : styles.notice} role={notice.conflict ? 'alert' : 'status'}>
          {notice.text}
        </div>
      )}
      {error && <div className={styles.errorBox} role="alert">{error}</div>}

      {!loading && !error && (filteredRows.length === 0 ? (
        <div className={styles.emptyBox}>조회 결과가 없습니다.</div>
      ) : (
        <div className={styles.tableWrap}>
          <table className={styles.table}>
            <thead>
              <tr>
                <th>계약 ID</th><th>건물·방</th><th>회원 ID</th><th>계약기간</th>
                <th>청구 상태</th><th>월별 청구</th><th>관리</th>
              </tr>
            </thead>
            <tbody>
              {filteredRows.map((row) => {
                const { contract, rents, counts } = row;
                return (
                  <tr key={contract.contractId}>
                    <td>#{contract.contractId}</td>
                    <td>{contract.buildingNm ?? '-'} {contract.roomNo ?? '-'}호</td>
                    <td>{contract.tenantUserId ?? '-'}</td>
                    <td>
                      {contract.contractStart || '-'} ~ {contract.contractEnd || '-'}
                      <OriginalContractLink contract={contract} />
                    </td>
                    <td>
                      {!rents.length && '청구 없음'}
                      {[...counts].map(([status, count]) => <div key={status}>{CHARGE_LABELS[status]} {count}건</div>)}
                    </td>
                    <td><RentHistory rents={rents} /></td>
                    <td>
                      {canIssueRent(contract) ? (
                        <button type="button" className={styles.secondary}
                          onClick={() => { setNotice(null); setSelected(row); }}>
                          월세 청구 등록
                        </button>
                      ) : '–'}
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      ))}
      {selected && (
        <RentChargeDialog contract={selected.contract} charges={selected.rents}
          onClose={() => setSelected(null)} onComplete={complete} />
      )}
    </section>
  );
}
