// features/payment/pages/MyPaymentHistory.jsx
import React, { useCallback, useEffect, useRef, useState } from 'react';
import { formatMoney } from '../../../shared/utils/formatMoney';
import { documentDownloadMessage, downloadDocument, isDocumentDownload } from '../../chat/api/downloadDocument';
import { paymentApi } from '../api/paymentApi';
import styles from './MyPaymentHistory.module.css';

// ── 상수 ─────────────────────────────────────────────────────
const TARGET_TYPE_LABEL = {
  monthly_charge: '월세',
  order: '룸서비스',
  space_rental: '공간대여',
  tour: '방문예약',
  contract: '계약',
};

const PAYMENT_ST_LABEL = {
  paid: '결제완료',
  ready: '결제대기',
  pending: '처리중',
  cancelled: '취소됨',
  failed: '결제실패',
  disputed: '분쟁중',
};

const PAYMENT_ST_COLOR = {
  paid: '#16a34a',
  ready: '#9a8c70',
  pending: '#d97706',
  cancelled: '#dc2626',
  failed: '#e74c3c',
  disputed: '#7c3aed',
};

const TYPE_OPTIONS = [
  { value: '', label: '전체' },
  { value: 'monthly_charge', label: '월세' },
  { value: 'order', label: '룸서비스' },
];

const SEOUL = 'Asia/Seoul';
const monthFormatter = new Intl.DateTimeFormat('ko-KR', { timeZone: SEOUL, year: 'numeric', month: 'numeric' });
const dateParts = { timeZone: SEOUL, year: 'numeric', month: 'numeric', day: 'numeric' };
const paymentDateFormat = new Intl.DateTimeFormat('ko-KR', { ...dateParts, hour: '2-digit', minute: '2-digit' });
const paymentDetailDateFormat = new Intl.DateTimeFormat('ko-KR', {
  ...dateParts, hour: 'numeric', minute: '2-digit', second: '2-digit',
});
const MONTH_OPTIONS = Array.from({ length: 12 }, (_, i) => i + 1);

function visiblePages(page, totalPages) {
  if (totalPages <= 5) return Array.from({ length: totalPages }, (_, index) => index + 1);
  const middle = Math.min(Math.max(page, 3), totalPages - 2);
  return [1, middle - 1, middle, middle + 1, totalPages];
}

function formatPaymentDate(value, formatter, fallback) {
  if (typeof value !== 'string' || !value) return fallback;
  // Spring LocalDateTime values are Seoul wall times. Older payloads can include an offset.
  const iso = value.replace(' ', 'T');
  const seoulTime = /(?:Z|[+-]\d{2}:?\d{2})$/i.test(iso) ? iso : `${iso}+09:00`;
  const timestamp = Date.parse(seoulTime);
  return Number.isFinite(timestamp) ? formatter.format(timestamp) : fallback;
}

function currentSeoulMonth() {
  const parts = monthFormatter.formatToParts();
  return {
    year: Number(parts.find((part) => part.type === 'year').value),
    month: Number(parts.find((part) => part.type === 'month').value),
  };
}

function getPaymentAmount(payment, kind) {
  if (payment.paymentAmounts) return payment.paymentAmounts[kind];
  return kind === 'requested' ? payment.totalPrice : payment.capturedPrice;
}

function getPaymentCurrency(payment) {
  return payment.paymentAmounts ? payment.paymentAmounts.currency ?? null : 'KRW';
}

function MonthlyTotals({ totals, items }) {
  if (!Array.isArray(totals)) {
    // Older servers only provide the current page.
    const captured = new Map();
    for (const payment of items) {
      const currency = getPaymentCurrency(payment);
      const amount = getPaymentAmount(payment, 'captured');
      if (currency && amount != null && amount !== '' && Number.isFinite(Number(amount))) {
        captured.set(currency, (captured.get(currency) ?? 0) + Number(amount));
      }
    }
    return captured.size > 0 && (
      <span className={styles.summaryAmount}>
        이 페이지 실결제 합계 {Array.from(captured, ([currency, amount]) => formatMoney(amount, currency)).join(' · ')}
      </span>
    );
  }
  return totals.map(({ currency, captured, refunded, netPaid, unresolvedCount }) => (
    <div key={currency} className={styles.currencyTotal}>
      <dl className={styles.monthlyFigures} aria-label={`${currency} 월 합계`}>
        <div><dt>실결제금액</dt><dd>{formatMoney(captured, currency)}</dd></div>
        <div><dt>확정 환불액</dt><dd>{formatMoney(refunded, currency)}</dd></div>
        <div><dt>환불 후 결제금액</dt><dd>{formatMoney(netPaid, currency)}</dd></div>
      </dl>
      {unresolvedCount > 0 && (
        <p className={styles.unresolved}>금액 미확인 {unresolvedCount}건이 있어 환불액과 환불 후 합계를 표시할 수 없습니다.</p>
      )}
    </div>
  ));
}

function PaymentListAmount({ payment }) {
  const currency = getPaymentCurrency(payment);
  const hasNet = Object.hasOwn(payment, 'netPaid');
  const refunded = hasNet && payment.netPaid != null && Number(payment.paymentAmounts?.refunded) > 0;
  return (
    <span className={styles.itemAmount}>
      {refunded && <span className={styles.itemRefund}>{Number(payment.netPaid) === 0 ? '전액 환불' : '부분 환불'}</span>}
      {refunded ? '환불 후 ' : ''}{formatMoney(refunded ? payment.netPaid : getPaymentAmount(payment, 'captured'), currency)}
      {hasNet && payment.netPaid == null && <span className={styles.itemRefund}>환불 후 금액 미확인</span>}
    </span>
  );
}

function MonthlyStatementDownload({ month, targetType }) {
  const pending = useRef(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');
  const [count, setCount] = useState(null);

  useEffect(() => () => pending.current?.abort(), []);

  async function download() {
    if (pending.current) return;
    const request = new AbortController();
    pending.current = request;
    setLoading(true);
    setError('');
    setCount(null);
    try {
      // Refunds can change after the list loaded. Request a fresh snapshot for every export.
      const { data } = await paymentApi.createMonthlyStatement({ month, targetType }, request.signal);
      if (request.signal.aborted) return;
      const statement = data?.data;
      if (statement?.month !== month || !Number.isInteger(statement.paymentCount) || statement.paymentCount < 1 ||
          typeof statement.downloadUrl !== 'string' || !/^\/api\/files\/[1-9]\d*\/download$/.test(statement.downloadUrl)) {
        setError('월별 내역을 확인하지 못했습니다. 다시 시도해 주세요.');
        return;
      }
      await downloadDocument(statement.downloadUrl, request.signal);
      if (!request.signal.aborted) setCount(statement.paymentCount);
    } catch (e) {
      if (request.signal.aborted) return;
      const status = e?.response?.status;
      if (status === 422) {
        setError(targetType
          ? '선택한 구분의 내역이 다운로드 한도인 2,000건을 초과했습니다.'
          : '한 번에 최대 2,000건까지 다운로드할 수 있습니다. 결제 구분을 선택해 주세요.');
      } else if (status === 503) {
        setError('지금은 월별 내역을 만들 수 없습니다. 잠시 후 다시 시도해 주세요.');
      } else {
        setError(documentDownloadMessage(e, '월별 내역을 다운로드하지 못했습니다. 다시 시도해 주세요.'));
      }
    } finally {
      pending.current = null;
      if (!request.signal.aborted) setLoading(false);
    }
  }

  return (
    <>
      <button type="button" className={styles.exportButton} onClick={download} disabled={loading}>
        <svg aria-hidden="true" viewBox="0 0 20 20" width="16" height="16" fill="none"
          stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round">
          <path d="M10 2v10m-4-4 4 4 4-4M3 12v5h14v-5" />
        </svg>
        {loading ? '엑셀 준비 중…' : '월별 내역 엑셀 다운로드'}
      </button>
      {error && <p className={styles.exportError} role="alert">{error}</p>}
      {count != null && <span className={styles.exportStatus}>결제 내역 {count}건의 다운로드를 시작했습니다.</span>}
    </>
  );
}

function PaymentSummaryDownload({ paymentId }) {
  const [link, setLink] = useState('');
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');
  const pending = useRef(null);

  useEffect(() => () => pending.current?.abort(), []);

  async function download() {
    if (pending.current) return;
    const request = new AbortController();
    pending.current = request;
    setLoading(true);
    setError('');
    try {
      let url = link;
      if (!url) {
        const { data } = await paymentApi.createPaymentSummary(paymentId, request.signal);
        if (request.signal.aborted) return;
        url = data?.data?.downloadUrl;
        if (!isDocumentDownload(url)) {
          setError('결제 요약서를 준비하지 못했습니다. 다시 시도해 주세요.');
          return;
        }
        setLink(url);
      }
      await downloadDocument(url, request.signal);
    } catch (e) {
      if (!request.signal.aborted) {
        if ([404, 410].includes(e?.response?.status)) setLink('');
        setError(documentDownloadMessage(e, '결제 요약서를 다운로드하지 못했습니다. 다시 시도해 주세요.'));
      }
    } finally {
      pending.current = null;
      if (!request.signal.aborted) setLoading(false);
    }
  }

  return (
    <div className={styles.summaryDownload}>
      <button type="button" onClick={download} disabled={loading}>
        {loading ? '요약서 준비 중…' : '결제 요약서 다운로드'}
      </button>
      {error && <p role="alert">{error}</p>}
    </div>
  );
}

// ── 상세 모달 ─────────────────────────────────────────────────
function PaymentDetailModal({ payment, onClose, inlineMode }) {
  if (!payment) return null;

  const currency = getPaymentCurrency(payment);
  const rows = [
    { label: '결제 ID', value: payment.paymentId },
    {
      label: '구분',
      value: TARGET_TYPE_LABEL[payment.targetType] ?? payment.targetType,
    },
    {
      label: '결제 상태',
      value: PAYMENT_ST_LABEL[payment.paymentSt] ?? payment.paymentSt,
    },
    {
      label: '결제 요청 금액',
      value: formatMoney(getPaymentAmount(payment, 'requested'), currency),
    },
    {
      label: '실결제금액',
      value: formatMoney(getPaymentAmount(payment, 'captured'), currency),
    },
    ...(payment.paymentAmounts && Object.hasOwn(payment.paymentAmounts, 'refunded')
      ? [{ label: '확정 환불액', value: formatMoney(payment.paymentAmounts.refunded, currency) }]
      : []),
    ...(Object.hasOwn(payment, 'netPaid')
      ? [{ label: '환불 후 결제금액', value: formatMoney(payment.netPaid, currency) }]
      : []),
    { label: '결제 수단', value: payment.provider ?? '-' },
    { label: '주문번호', value: payment.merchantUid ?? '-' },
    { label: 'PG 거래번호', value: payment.providerPaymentId ?? '-' },
    {
      label: payment.paidAt ? '결제일시' : '요청일시',
      value: formatPaymentDate(payment.paidAt || payment.createdAt, paymentDetailDateFormat, '-'),
    },
  ];

  const inner = (
    <div className={styles.modal} onClick={(e) => e.stopPropagation()}>
      <div className={styles.modalHeader}>
        <h3 className={styles.modalTitle}>결제 상세</h3>
        <button type="button" className={styles.modalClose} aria-label="결제 상세 닫기" onClick={onClose}>
          ✕
        </button>
      </div>
      <div className={styles.modalBody}>
        <div
          className={styles.detailBadge}
          style={{
            background: PAYMENT_ST_COLOR[payment.paymentSt] + '20',
            color: PAYMENT_ST_COLOR[payment.paymentSt],
          }}
        >
          {PAYMENT_ST_LABEL[payment.paymentSt] ?? payment.paymentSt}
        </div>
        <table className={styles.detailTable}>
          <tbody>
            {rows.map((r) => (
              <tr key={r.label}>
                <th>{r.label}</th>
                <td>{r.value}</td>
              </tr>
            ))}
          </tbody>
        </table>
        {payment.paymentId != null && <PaymentSummaryDownload key={payment.paymentId} paymentId={payment.paymentId} />}

        {/* 룸서비스 주문 상품 목록 */}
        {payment.targetType === 'order' &&
          payment.orderItems &&
          payment.orderItems.length > 0 && (
            <div className={styles.orderItemsWrap}>
              <p className={styles.orderItemsTitle}>주문 상품</p>
              <ul className={styles.orderItemsList}>
                {payment.orderItems.map((item, i) => (
                  <li key={i} className={styles.orderItem}>
                    <span className={styles.orderItemName}>
                      {item.productName}
                    </span>
                    <span className={styles.orderItemQty}>
                      ×{item.quantity}
                    </span>
                    <span className={styles.orderItemPrice}>
                      {formatMoney(item.price, currency)}
                    </span>
                  </li>
                ))}
              </ul>
            </div>
          )}
      </div>
    </div>
  );

  if (inlineMode) {
    return <div className={styles.inlinePanel}>{inner}</div>;
  }

  return (
    <div className={styles.overlay} onClick={onClose}>
      {inner}
    </div>
  );
}

// ── 메인 컴포넌트 ─────────────────────────────────────────────
export default function MyPaymentHistory({ inlineMode = false }) {
  const today = currentSeoulMonth();
  const [targetType, setTargetType] = useState('');
  const [year, setYear] = useState(today.year);
  const [month, setMonth] = useState(today.month);
  const [page, setPage] = useState(1);
  const SIZE = 10;

  const [items, setItems] = useState([]);
  const [monthlyTotals, setMonthlyTotals] = useState(null);
  const [totalPages, setTotalPages] = useState(1);
  const [total, setTotal] = useState(0);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');

  const [detail, setDetail] = useState(null);
  const [openPaymentId, setOpenPaymentId] = useState(null);
  const [detailLoading, setDetailLoading] = useState(false);
  const detailRequest = useRef(null);

  const closeDetail = useCallback(() => {
    detailRequest.current?.abort();
    detailRequest.current = null;
    setOpenPaymentId(null);
    setDetail(null);
    setDetailLoading(false);
  }, []);

  useEffect(() => {
    closeDetail();
    const request = new AbortController();
    setLoading(true);
    setError('');
    async function load() {
      try {
        const res = await paymentApi.getMyPayments({
          targetType: targetType || undefined, year, month, page, size: SIZE, signal: request.signal,
        });
        if (request.signal.aborted) return;
        const data = res?.data?.data ?? res?.data ?? {};
        setItems(data.content ?? []);
        setMonthlyTotals(data.monthlyTotals ?? null);
        setTotalPages(data.totalPages ?? 1);
        setTotal(data.totalElements ?? 0);
      } catch (e) {
        if (!request.signal.aborted) setError(e?.message || '결제 내역을 불러올 수 없습니다.');
      } finally {
        if (!request.signal.aborted) setLoading(false);
      }
    }
    load();
    return () => request.abort();
  }, [targetType, year, month, page, closeDetail]);
  useEffect(() => () => detailRequest.current?.abort(), []);

  const handleTypeChange = (v) => {
    setTargetType(v);
    setPage(1);
  };
  const handleYearChange = (v) => {
    setYear(Number(v));
    setPage(1);
  };
  const handleMonthChange = (v) => {
    setMonth(Number(v));
    setPage(1);
  };

  const openDetail = async (paymentId) => {
    if (openPaymentId === paymentId) {
      closeDetail();
      return;
    }
    detailRequest.current?.abort();
    const request = new AbortController();
    detailRequest.current = request;
    setOpenPaymentId(paymentId);
    setDetail(null);
    setDetailLoading(true);
    try {
      const res = await paymentApi.getMyPaymentDetail(paymentId, request.signal);
      if (!request.signal.aborted) setDetail(res?.data?.data ?? res?.data ?? null);
    } catch {
      if (!request.signal.aborted) alert('상세 정보를 불러올 수 없습니다.');
    } finally {
      if (!request.signal.aborted) {
        detailRequest.current = null;
        setDetailLoading(false);
      }
    }
  };

  // 월 이동
  const prevMonth = () => {
    if (month === 1) {
      setMonth(12);
      setYear((y) => y - 1);
    } else setMonth((m) => m - 1);
    setPage(1);
  };
  const nextMonth = () => {
    if (isNextDisabled) return;
    if (month === 12) {
      setMonth(1);
      setYear((y) => y + 1);
    } else setMonth((m) => m + 1);
    setPage(1);
  };

  const isNextDisabled =
    year > today.year || (year === today.year && month >= today.month);
  const selectedMonth = `${year}-${String(month).padStart(2, '0')}`;

  return (
    <div className={styles.wrap}>
      <h2 className={styles.heading}>전체 결제 내역</h2>

      {/* ── 필터 ── */}
      <div className={styles.filterRow}>
        {/* 구분 필터 */}
        <div className={styles.filterGroup}>
          {TYPE_OPTIONS.map((opt) => (
            <button
              key={opt.value}
              type="button"
              className={`${styles.chip} ${targetType === opt.value ? styles.chipActive : ''}`}
              onClick={() => handleTypeChange(opt.value)}
            >
              {opt.label}
            </button>
          ))}
        </div>

        {/* 월 네비게이터 */}
        <div className={styles.monthNav}>
          <button type="button" aria-label="이전 달" className={styles.navBtn} onClick={prevMonth}>
            ‹
          </button>
          <div className={styles.monthSelectors}>
            <select
              className={styles.monthSelect}
              aria-label="조회 연도"
              value={year}
              onChange={(e) => handleYearChange(e.target.value)}
            >
              {Array.from({ length: 3 }, (_, i) => today.year - i).map((y) => (
                <option key={y} value={y}>
                  {y}년
                </option>
              ))}
            </select>
            <select
              className={styles.monthSelect}
              aria-label="조회 월"
              value={month}
              onChange={(e) => handleMonthChange(e.target.value)}
            >
              {MONTH_OPTIONS.map((m) => (
                <option key={m} value={m}>
                  {m}월
                </option>
              ))}
            </select>
          </div>
          <button
            type="button"
            className={styles.navBtn}
            aria-label="다음 달"
            onClick={nextMonth}
            disabled={isNextDisabled}
          >
            ›
          </button>
        </div>
      </div>

      {/* ── 요약 ── */}
      <div className={styles.summary} aria-live="polite" aria-busy={loading}>
        <span className={styles.summaryMonth}>
          {year}년 {month}월
        </span>
        {!loading && !error && <span className={styles.summaryCount}>총 {total}건</span>}
        {!loading && !error && monthlyTotals?.length > 0 && (
          <span className={styles.summaryNote}>환불은 원래 결제한 달에 반영됩니다.</span>
        )}
        {!loading && !error && total > 0 && Array.isArray(monthlyTotals) && (
          <MonthlyStatementDownload key={`${selectedMonth}-${targetType}`} month={selectedMonth} targetType={targetType} />
        )}
        {!loading && !error && <MonthlyTotals totals={monthlyTotals} items={items} />}
      </div>

      {/* ── 일반 모드: 오버레이 로딩 ── */}
      {detailLoading && !inlineMode && (
        <div className={styles.overlay}>
          <div className={styles.modal} style={{ display:'flex', alignItems:'center', justifyContent:'center' }}>
            로딩 중...
          </div>
        </div>
      )}
      {!inlineMode && detail && (
        <PaymentDetailModal payment={detail} onClose={closeDetail} inlineMode={false} />
      )}

      {/* ── 목록 ── */}
      {loading ? (
        <div className={styles.stateBox}>불러오는 중...</div>
      ) : error ? (
        <div className={styles.stateBox} style={{ color: '#dc2626' }}>
          {error}
        </div>
      ) : items.length === 0 ? (
        <div className={styles.stateBox}>해당 기간의 결제 내역이 없습니다.</div>
      ) : (
        <ul className={styles.list}>
          {items.map((p) => (
            <React.Fragment key={p.paymentId}>
              <li>
                <button
                  type="button"
                  className={`${styles.item} ${openPaymentId === p.paymentId ? styles.itemOpen : ''}`}
                  onClick={() => openDetail(p.paymentId)}
                  aria-expanded={openPaymentId === p.paymentId}
                >
                  <span className={styles.itemLeft}>
                    <span className={styles.itemType}>
                      {TARGET_TYPE_LABEL[p.targetType] ?? p.targetType}
                    </span>
                    <span className={styles.itemDate}>
                      {formatPaymentDate(p.paidAt || p.createdAt, paymentDateFormat, '')}
                    </span>
                  </span>
                  <span className={styles.itemRight}>
                    <PaymentListAmount payment={p} />
                    <span
                      className={styles.itemStatus}
                      style={{ color: PAYMENT_ST_COLOR[p.paymentSt] ?? '#555' }}
                    >
                      {PAYMENT_ST_LABEL[p.paymentSt] ?? p.paymentSt}
                    </span>
                    <span aria-hidden="true" className={`${styles.itemArrow} ${openPaymentId === p.paymentId ? styles.itemArrowOpen : ''}`}>›</span>
                  </span>
                </button>
              </li>
              {/* 클릭한 항목 바로 아래 인라인 패널 */}
              {inlineMode && openPaymentId === p.paymentId && (
                detailLoading
                  ? <li className={styles.itemDetailLoading}>불러오는 중…</li>
                  : detail && <li className={styles.itemDetailWrap}>
                      <PaymentDetailModal payment={detail} onClose={closeDetail} inlineMode={true} />
                    </li>
              )}
            </React.Fragment>
          ))}
        </ul>
      )}

      {/* ── 페이지네이션 ── */}
      {!loading && !error && totalPages > 1 && (
        <nav className={styles.pagination} aria-label="결제 내역 페이지">
          <button
            type="button"
            aria-label="이전 페이지"
            className={styles.pageBtn}
            disabled={page <= 1}
            onClick={() => setPage((p) => p - 1)}
          >
            ‹
          </button>
          {visiblePages(page, totalPages).map((p, index, pages) => (
            <React.Fragment key={p}>
              {index > 0 && p > pages[index - 1] + 1 && <span aria-hidden="true">…</span>}
              <button
                type="button"
                aria-current={p === page ? 'page' : undefined}
                className={`${styles.pageBtn} ${p === page ? styles.pageBtnActive : ''}`}
                onClick={() => setPage(p)}
              >
                {p}
              </button>
            </React.Fragment>
          ))}
          <button
            type="button"
            aria-label="다음 페이지"
            className={styles.pageBtn}
            disabled={page >= totalPages}
            onClick={() => setPage((p) => p + 1)}
          >
            ›
          </button>
        </nav>
      )}

    </div>
  );
}
