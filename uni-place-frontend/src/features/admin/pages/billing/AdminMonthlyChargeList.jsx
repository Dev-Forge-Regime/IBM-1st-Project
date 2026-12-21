import React, { useCallback, useEffect, useMemo, useState } from 'react';
import { adminApi } from '../../api/adminApi';
import ErrorActionNotice from '../../../../shared/components/ErrorActionNotice/ErrorActionNotice';
import { formatMoney } from '../../../../shared/utils/formatMoney';
import { SEOUL } from '../../../../shared/utils/seoulMonth';
import { CHARGE_LABELS, classifyCharges } from '../../../billing/monthlyChargeStatus';
import styles from '../payment/AdminPaymentTable.module.css';

const TARGET_LABELS = {
  monthly_rent: '월세',
  charge: '월세',
  rent: '월세',
  manage_fee: '관리비',
  deposit: '보증금',
  parking: '주차비',
  order: '주문',
};

const paymentTime = new Intl.DateTimeFormat('sv-SE', {
  timeZone: SEOUL, year: 'numeric', month: '2-digit', day: '2-digit',
  hour: '2-digit', minute: '2-digit',
});

function formatDateTime(value) {
  if (!value) return '–';
  // Spring LocalDateTime is already a Seoul calendar value.
  const date = new Date(/(Z|[+-]\d{2}:\d{2})$/.test(value) ? value : value + '+09:00');
  return Number.isNaN(date.getTime()) ? '–' : paymentTime.format(date);
}

function pageWindow(page, totalPages, radius = 2) {
  const from = Math.max(1, page - radius);
  const to = Math.min(totalPages, page + radius);
  const result = [];
  for (let p = from; p <= to; p += 1) result.push(p);
  return result;
}

function ChargeStatusBadge({ status }) {
  const colors = {
    paid: styles.badgePaid, prepaid: styles.badgePaid, unpaid: styles.badgeReady,
    overdue: styles.badgeOverdue, duplicate: styles.badgeOverdue,
  };
  return (
    <span className={`${styles.badge} ${colors[status] || styles.badgePending}`}>
      {CHARGE_LABELS[status]}
    </span>
  );
}

async function fetchAllContracts() {
  const contracts = [];
  let page = 1;
  let totalPages = 1;

  while (page <= totalPages) {
    const res = await adminApi.getContracts({
      page,
      size: 200,
      sort: 'contractId',
      direct: 'DESC',
    });
    const content = Array.isArray(res?.content) ? res.content : [];
    contracts.push(...content);

    const nextTotal = Number(res?.totalPages ?? 1);
    totalPages = Number.isFinite(nextTotal) && nextTotal > 0 ? nextTotal : 1;
    page += 1;
  }

  return contracts;
}

function normalizeTargetLabel(chargeType) {
  const key = String(chargeType ?? '').trim().toLowerCase();
  return TARGET_LABELS[key] ?? (chargeType ? String(chargeType) : '유형 미확인');
}

export default function AdminMonthlyChargeList() {
  const [charges, setCharges] = useState([]);
  const [paymentById, setPaymentById] = useState({});
  const [contractById, setContractById] = useState({});
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState(null);

  const [statusFilter, setStatusFilter] = useState('all');
  const [keyword, setKeyword] = useState('');
  const [size, setSize] = useState(20);
  const [page, setPage] = useState(1);

  const load = useCallback(async () => {
    setLoading(true);
    setError(null);

    try {
      const [chargeData, paymentData, contracts] = await Promise.all([
        adminApi.getMonthlyCharges(undefined),
        adminApi.getPayments().catch(() => []),
        fetchAllContracts().catch(() => []),
      ]);

      if (!Array.isArray(chargeData)) throw new Error('정산 내역을 확인할 수 없습니다.');
      const chargeRows = classifyCharges(chargeData);
      chargeRows.sort(
        (a, b) => Number(b?.chargeId ?? 0) - Number(a?.chargeId ?? 0)
      );
      setCharges(chargeRows);

      const paymentMap = (Array.isArray(paymentData) ? paymentData : []).reduce(
        (acc, payment) => {
          acc[payment.paymentId] = payment;
          return acc;
        },
        {}
      );
      setPaymentById(paymentMap);

      setContractById(Object.fromEntries(contracts.map((row) => [row.contractId, row])));
    } catch (e) {
      setCharges([]);
      setPaymentById({});
      setContractById({});
      setError(e);
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    load();
  }, [load]);

  const filtered = useMemo(() => {
    const q = keyword.trim().toLowerCase();

    return charges.filter((charge) => {
      if (statusFilter !== 'all' && charge.statusKey !== statusFilter)
        return false;
      if (!q) return true;

      const payment = paymentById[charge?.paymentId] || {};
      const contract = contractById[charge.contractId] || {};

      const haystack = [
        charge?.chargeId,
        charge?.contractId,
        charge?.chargeType,
        charge?.paymentId,
        payment?.provider,
        payment?.merchantUid,
        contract.tenantUserId,
        contract.tenantNm,
        charge.month,
        charge.deadline,
        normalizeTargetLabel(charge.chargeType),
      ]
        .map((v) => String(v ?? '').toLowerCase())
        .join(' ');

      return haystack.includes(q);
    });
  }, [
    charges,
    keyword,
    paymentById,
    statusFilter,
    contractById,
  ]);

  const totalPages = Math.max(1, Math.ceil(filtered.length / size));
  const safePage = Math.min(page, totalPages);

  const rows = useMemo(() => {
    const from = (safePage - 1) * size;
    return filtered.slice(from, from + size);
  }, [filtered, safePage, size]);

  useEffect(() => {
    if (page !== safePage) setPage(safePage);
  }, [page, safePage]);

  const pages = useMemo(
    () => pageWindow(safePage, totalPages),
    [safePage, totalPages]
  );

  return (
    <section className={styles.wrap}>
      <div className={styles.topRow}>
        <div className={styles.titleArea}>
          <h2 className={styles.title}>정산 내역</h2>
          <p className={styles.sub}>
            총 <strong>{filtered.length}</strong>건
          </p>
        </div>

        <div className={styles.actions}>
          <select
            className={styles.select}
            value={size}
            onChange={(e) => {
              setSize(Number(e.target.value));
              setPage(1);
            }}
          >
            {[10, 20, 30, 50].map((n) => (
              <option key={n} value={n}>
                {n}개 / 페이지
              </option>
            ))}
          </select>

          <button
            type="button"
            className={`${styles.btn} ${styles.btnPrimary}`}
            onClick={load}
            disabled={loading}
          >
            {loading ? '로딩중...' : '새로고침'}
          </button>
        </div>
      </div>

      <div className={styles.filterRow}>
        <label className={styles.filterItem}>
          <span className={styles.filterLabel}>상태</span>
          <select
            className={styles.select}
            value={statusFilter}
            onChange={(e) => {
              setStatusFilter(e.target.value);
              setPage(1);
            }}
          >
            <option value="all">전체</option>
            {Object.entries(CHARGE_LABELS).map(([key, label]) => (
              <option key={key} value={key}>
                {label}
              </option>
            ))}
          </select>
        </label>

        <label className={styles.filterItem}>
          <span className={styles.filterLabel}>검색</span>
          <input
            className={styles.input}
            value={keyword}
            placeholder="계약·정산·결제 ID, 이름, 청구월"
            onChange={(e) => {
              setKeyword(e.target.value);
              setPage(1);
            }}
          />
        </label>

        <button
          type="button"
          className={styles.btn}
          onClick={() => {
            setStatusFilter('all');
            setKeyword('');
            setPage(1);
          }}
        >
          필터 초기화
        </button>
      </div>

      {error ? (
        <ErrorActionNotice
          error={error}
          fallback="정산 데이터를 불러오지 못했습니다."
          onRetry={load}
        />
      ) : null}

      {error || loading ? null : rows.length === 0 ? (
        <div className={styles.empty}>조건에 맞는 정산 내역이 없습니다.</div>
      ) : (
        <div className={styles.tableWrap}>
          <table className={styles.table}>
            <thead>
              <tr>
                <th>결제대상</th>
                <th>청구월</th>
                <th>납부기한</th>
                <th>결제ID</th>
                <th>유저이름</th>
                <th>금액</th>
                <th>상태</th>
                <th>결제사 정보</th>
                <th>식별키</th>
                <th>결제시각</th>
              </tr>
            </thead>
            <tbody>
              {rows.map((charge) => {
                const payment = paymentById[charge.paymentId] || {};
                const contract = contractById[charge.contractId] || {};

                return (
                  <tr key={charge.chargeId}>
                    <td>
                      {normalizeTargetLabel(charge.chargeType)}
                      <div className={styles.subCell}>계약 #{charge.contractId ?? '-'}</div>
                    </td>
                    <td className={styles.dateCell}>{charge.month || '미확인'}</td>
                    <td className={styles.dateCell}>{charge.deadline || (charge.isRent ? '미확인' : '–')}</td>
                    <td>
                      <div>#{charge.paymentId ?? '-'}</div>
                      <div className={styles.subCell}>
                        정산ID: #{charge.chargeId ?? '-'}
                      </div>
                    </td>
                    <td>
                      <div>{contract.tenantNm || '-'}</div>
                      <div className={styles.subCell}>
                        회원ID: {contract.tenantUserId || '-'}
                      </div>
                    </td>
                    <td>
                      {formatMoney(charge.amount, payment.currency || 'KRW', '금액 미확인')}
                    </td>
                    <td>
                      <ChargeStatusBadge status={charge.statusKey} />
                    </td>
                    <td>
                      <div>{payment.provider || '-'}</div>
                      <div className={styles.subCell}>
                        결제사 ID: {payment.providerPaymentId || '-'}
                      </div>
                    </td>
                    <td>
                      <div className={styles.ellipsis}>
                        {payment.merchantUid || '-'}
                      </div>
                      <div className={styles.subCell}>
                        멱등키: {payment.idempotencyKey || '-'}
                      </div>
                    </td>
                    <td>
                      {formatDateTime(payment.paidAt)}
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      )}

      {totalPages > 1 && (
        <div className={styles.pagination}>
          <button
            type="button"
            className={styles.pageBtn}
            onClick={() => setPage((prev) => Math.max(1, prev - 1))}
            disabled={safePage <= 1 || loading}
          >
            {'<'}
          </button>

          {pages.map((p) => (
            <button
              key={p}
              type="button"
              className={`${styles.pageBtn} ${p === safePage ? styles.pageBtnActive : ''}`}
              onClick={() => setPage(p)}
              disabled={loading}
            >
              {p}
            </button>
          ))}

          <button
            type="button"
            className={styles.pageBtn}
            onClick={() => setPage((prev) => Math.min(totalPages, prev + 1))}
            disabled={safePage >= totalPages || loading}
          >
            {'>'}
          </button>
        </div>
      )}
    </section>
  );
}
