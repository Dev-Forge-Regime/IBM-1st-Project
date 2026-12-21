import { useCallback, useEffect, useRef, useState } from 'react';
import { adminApi } from '../../api/adminApi';
import { classifyCharges } from '../../../billing/monthlyChargeStatus';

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
  return contracts.map((contract) => {
    const rents = byContract.get(String(contract.contractId)) ?? [];
    const counts = new Map();
    for (const { statusKey } of rents) counts.set(statusKey, (counts.get(statusKey) || 0) + 1);
    return { contract, rents, counts };
  });
}

// The overview and monthly table must reflect the same invoices after a refresh or a conflict.
export default function useContractBilling(view) {
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [rows, setRows] = useState([]);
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
  }, [load, view]);

  return { rows, error, loading, load };
}
