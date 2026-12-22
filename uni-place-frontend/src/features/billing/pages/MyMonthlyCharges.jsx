import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { useSearchParams } from 'react-router-dom';
import Modal from '../../../shared/components/Modal/Modal';
import { formatMoney } from '../../../shared/utils/formatMoney';
import { currentSeoulDate } from '../../../shared/utils/seoulMonth';
import PaymentOptionPanel from '../../payment/components/PaymentOptionPanel';
import { contractApi } from '../../contract/api/contractApi';
import { billingApi } from '../api/billingApi';
import { CHARGE_LABELS, classifyCharges } from '../monthlyChargeStatus';
import styles from './MyMonthlyCharges.module.css';

const CONTRACT_FILTERS = [
  { key: 'ongoing', label: '계약 진행/예정' },
  { key: 'ended', label: '계약 만료' },
];

const BILLING_FILTERS = [
  { key: 'upcoming', label: '납부 예정' },
  { key: 'unpaid', label: '미납내역' },
  { key: 'paid', label: '결제 완료' },
  { key: 'overdue', label: '연체 내역' },
];

const OVERDUE_NOTICE = '연체 월세는 이번 결제에 포함되지 않습니다. 납부 방법은 관리자에게 문의해 주세요.';
// The payment adapters require a signed 32-bit whole-won amount.
const MAX_PAYMENT_KRW = 2_147_483_647;

const PAYMENT_OPTIONS = [
  {
    id: 'kakao',
    label: 'KakaoPay',
    description: 'Redirect to KakaoPay checkout',
    icon: 'K',
    tone: 'kakao',
    available: true,
  },
  {
    id: 'card',
    label: 'Card',
    description: 'Coming soon',
    icon: 'C',
    tone: 'card',
    available: false,
  },
  {
    id: 'toss',
    label: 'Toss Pay',
    description: 'Redirect to Toss Pay checkout',
    icon: 'T',
    tone: 'toss',
    available: true,
  },
  {
    id: 'naver',
    label: 'Naver Pay',
    description: 'Redirect to Naver Pay checkout',
    icon: 'N',
    tone: 'naver',
    available: true,
  },
];

function hasText(value) {
  return value !== null && value !== undefined && String(value).trim() !== '';
}

// Spring LocalDate values are calendar dates. Converting them to a browser time
// can move the first of a month into the preceding month.
function contractMonth(value) {
  const parts = /^(\d{4})-(0[1-9]|1[0-2])-\d{2}$/.exec(value);
  return parts ? Number(parts[1]) * 12 + Number(parts[2]) : null;
}

function nonnegativeInteger(value) {
  if (typeof value === 'string' && /^\d+(?:\.0+)?$/.test(value.trim())) {
    value = Number(value);
  }
  return Number.isSafeInteger(value) && value >= 0 ? value : null;
}

function chargeTotal(charges) {
  let amount = 0;
  for (const charge of charges) {
    if (charge.price == null) return null;
    amount += charge.price;
    if (!Number.isSafeInteger(amount)) return null;
  }
  return amount;
}

function paymentSelection(rows) {
  const selected = rows.filter((row) => row.selected && row.payPlan > 0);
  const charges = selected.flatMap((row) =>
    row.payableCharges.slice(0, row.payPlan).map((charge) => ({ ...charge, room: row.room }))
  );
  const chargeIds = charges.map((charge) => charge.chargeId);
  const invalidIds = charges.some((charge) => !charge.chargeId || charge.duplicateId) || new Set(chargeIds).size !== chargeIds.length;
  const duplicate = charges.find((charge) => charge.duplicateMonth);
  const amount = invalidIds || duplicate ? null : chargeTotal(charges);
  let error = '';
  if (invalidIds) {
    error = '청구 번호가 없거나 중복되었습니다. 청구 내역을 다시 조회해 주세요.';
  } else if (charges.some((charge) => !charge.billingDt)) {
    error = '선택한 월세의 청구월을 확인할 수 없습니다. 청구 내역을 다시 조회해 주세요.';
  } else if (duplicate) {
    error = `${duplicate.room} ${duplicate.billingDt} 월세가 중복 청구되었습니다. 관리자에게 확인해 주세요.`;
  } else if (amount == null) {
    error = '선택한 월세의 청구 금액을 확인할 수 없습니다. 청구 내역을 다시 조회해 주세요.';
  }
  const needsRefresh = !!error;
  if (!error && amount > MAX_PAYMENT_KRW) {
    const oversized = charges.find((charge) => charge.price > MAX_PAYMENT_KRW);
    const limit = formatMoney(MAX_PAYMENT_KRW);
    error = oversized
      ? `${oversized.room} ${oversized.billingDt} 월세가 1회 결제 한도 ${limit}을 초과합니다. 관리자에게 문의해 주세요.`
      : `1회 결제 한도는 ${limit}입니다. 선택한 계약이나 납부 횟수를 줄여 나누어 결제해 주세요.`;
  }
  return {
    charges, chargeIds, amount, count: selected.length, error, needsRefresh,
    hasOverdue: selected.some((row) => row.statusKey === 'overdue'),
  };
}

function sortByBillingDtAsc(list) {
  return [...list].sort((a, b) =>
    String(a?.billingDt || '').localeCompare(String(b?.billingDt || ''))
  );
}

function toStatusKey(contractStatus) {
  const key = String(contractStatus || '').toLowerCase();
  if (key === 'active' || key === 'approved' || key === 'requested') return 'ongoing';
  return 'ended';
}

function rentProgress(contract, rentCharges, today) {
  const months = (rows) => new Set(rows.map((row) => row.billingDt)).size;
  const due = rentCharges.filter((row) => !row.upcoming);
  const progress = {
    outstanding: months(due.filter((row) => row.status === 'unpaid')),
    prepaid: months(rentCharges.filter((row) => row.status === 'paid' && row.upcoming)),
  };
  if (rentCharges.length && rentCharges.every((charge) => charge.dueDate)) {
    return { ...progress, totalMonths: months(rentCharges), scheduledMonths: months(due) };
  }
  // Older responses have only a billing month. Count arrears from individual
  // invoices so a prepayment for a later month cannot cancel an earlier debt.
  const start = contractMonth(contract.contractStart);
  const end = contractMonth(contract.contractEnd);
  const totalMonths = start == null || end == null ? 0 : Math.max(0, end - start + 1);
  const scheduledMonths = totalMonths ? Math.max(0, Math.min(totalMonths, contractMonth(today) - start + 1)) : 0;
  return { ...progress, totalMonths, scheduledMonths };
}

function summarizeContract(contract, charges, today) {
  const owned = (charges ?? [])
    .filter((c) => c && (c.contractId == null || String(c.contractId) === String(contract.contractId)))
    .map((c) => ({ ...c, contractId: contract.contractId }));
  const counts = new Map();
  for (const row of owned) {
    const id = nonnegativeInteger(row.chargeId);
    counts.set(id, (counts.get(id) ?? 0) + 1);
  }
  const rentCharges = sortByBillingDtAsc(
    classifyCharges(owned, today).filter((row) => row.isRent).map((row) => {
      const chargeId = nonnegativeInteger(row.chargeId);
      const raw = String(row.chargeSt ?? '').toLowerCase();
      let status = ['paid', 'unpaid', 'overdue'].includes(raw) ? raw : 'unknown';
      if (status !== 'paid' && (row.amount === 0 || row.paymentId != null)) {
        status = ['linked', 'exempt'].includes(row.statusKey) ? row.statusKey : 'unknown';
      }
      return {
        chargeId, status, price: row.amount, billingDt: row.month, dueDate: row.deadline,
        duplicateMonth: row.duplicate, duplicateId: counts.get(chargeId) > 1,
        upcoming: row.deadline ? row.deadline > today : row.month > today.slice(0, 7),
      };
    })
  );
  const paidMonths = new Set(rentCharges.filter((charge) => charge.status === 'paid')
    .map((charge) => charge.billingDt)).size;
  const payableCharges = rentCharges.filter((charge) => charge.status === 'unpaid');
  const overdueCharges = rentCharges.filter((charge) => charge.status === 'overdue');
  const { totalMonths, scheduledMonths, outstanding, prepaid } = rentProgress(contract, rentCharges, today);

  let statusKey = 'paid';
  let statusLabel = '완납';
  if (!rentCharges.length) {
    statusKey = 'empty';
    statusLabel = charges == null ? '조회 실패' : '청구 없음';
  } else if (overdueCharges.length > 0) {
    statusKey = 'overdue';
    statusLabel = `연체(${overdueCharges.length})`;
  } else if (outstanding > 0) {
    statusKey = 'unpaid';
    statusLabel = `미납(${outstanding})`;
  } else if (rentCharges.some((charge) => charge.status === 'linked')) {
    statusKey = 'linked';
    statusLabel = CHARGE_LABELS.linked;
  } else if (prepaid > 0) {
    statusKey = 'paid';
    statusLabel = `선납(${prepaid})`;
  } else if (payableCharges.length) {
    statusKey = 'upcoming';
    statusLabel = '다음 납부 예정';
  } else if (rentCharges.every((charge) => charge.status === 'exempt')) {
    statusKey = 'exempt';
    statusLabel = CHARGE_LABELS.exempt;
  } else if (rentCharges.some((charge) => charge.duplicateMonth || charge.status === 'unknown')) {
    statusKey = 'unknown';
    statusLabel = '상태 미확인';
  }

  return {
    contractId: contract.contractId,
    room: `${contract.buildingNm || '-'} ${contract.roomNo || '-'}호`,
    contractStatusKey: toStatusKey(contract.contractStatus),
    monthProgress: `${totalMonths}개월 / 예정 ${scheduledMonths} / 납입 ${paidMonths}`,
    rentCharges,
    hasDuplicates: rentCharges.some((charge) => charge.duplicateMonth),
    statusKey,
    statusLabel,
    payableCharges,
    maxPlan: payableCharges.length,
    loadFailed: charges == null,
    selected: false,
    payPlan: 0,
  };
}

// Older reminders include only a charge ID. Resolve it against the user's
// fetched contracts and never use a notification ID to request a record.
function findNoticeCharge(rows, contractId, chargeId) {
  if (!/^[1-9]\d*$/.test(chargeId)) return null;
  const matches = rows
    .filter((row) => contractId == null || String(row.contractId) === contractId)
    .flatMap((row) => row.rentCharges.filter((charge) => String(charge.chargeId) === chargeId));
  return matches.length === 1 ? matches[0] : null;
}

function focusNotice(element) {
  element?.focus({ preventScroll: true });
  element?.scrollIntoView?.({ block: 'center' });
}

function RentCard({ row, notice, onSelect, onStep }) {
  const planned = row.payableCharges.slice(0, row.payPlan);
  const preview = row.payPlan ? planned : row.payableCharges.slice(0, 1);
  const overdue = row.statusKey === 'overdue';
  const planLabel = row.selected ? `납부 예정 ${row.payPlan}회` : `${row.payPlan}회 예상 금액 · 계약 선택 필요`;
  return (
    <article className={styles.contract} aria-label={row.room}>
      <header className={styles.heading}>
        <label className={styles.checkboxLabel}>
          <input
            type="checkbox"
            aria-label={`${row.room} 월세 선택`}
            disabled={!row.maxPlan}
            checked={row.selected}
            onChange={(event) => onSelect(event.target.checked)}
          />
          <strong>{row.room}</strong>
        </label>
        <span className={styles.progress}>{row.monthProgress}</span>
        <strong className={styles[row.statusKey]}>{row.statusLabel}</strong>
      </header>
      {overdue && <p className={styles.overdueNotice}>{OVERDUE_NOTICE}</p>}
      {row.rentCharges.length > 0 && (
        <details className={styles.history} open={overdue || !!notice || row.hasDuplicates}>
          <summary>월별 청구 내역 ({row.rentCharges.length}건)</summary>
          <ul aria-label={`${row.room} 월별 청구 내역`}>
            {row.rentCharges.map((charge, index) => {
              const current = charge === notice;
              const label = charge.upcoming && charge.status === 'unpaid' ? 'upcoming' : charge.status;
              return (
                <li
                  key={`${charge.chargeId}-${index}`}
                  aria-current={current ? 'true' : undefined}
                  tabIndex={current ? -1 : undefined}
                  ref={current ? focusNotice : undefined}
                >
                  <strong>{charge.billingDt || '청구월 미확인'}</strong>
                  <span className={styles[label]}>
                    {CHARGE_LABELS[label]}
                  </span>
                  <span>납부기한 {charge.dueDate || '미확인'}</span>
                  <span className={styles.chargePrice}>청구 {formatMoney(charge.price, 'KRW', '금액 미확인')}</span>
                  <span className={styles.marker}>
                    {charge.duplicateMonth && <strong className={styles.overdue}>중복 청구</strong>}
                    {current && <strong>알림 청구</strong>}
                    {row.selected && planned.includes(charge) && <strong>결제 선택</strong>}
                  </span>
                </li>
              );
            })}
          </ul>
        </details>
      )}
      <div className={styles.plan}>
        <div>
          <span className={styles.planLabel}>월세 납부 횟수 · 오래된 순</span>
          <div className={styles.stepper}>
            <button type="button" aria-label={`${row.room} 납부 횟수 줄이기`}
              disabled={row.payPlan === 0} onClick={() => onStep(-1)}>−</button>
            <span>{row.payPlan}</span>
            <button type="button" aria-label={`${row.room} 납부 횟수 늘리기`}
              disabled={row.payPlan >= row.maxPlan} onClick={() => onStep(1)}>+</button>
            <small>최대 {row.maxPlan}회</small>
          </div>
        </div>
        {row.maxPlan ? (
          <div className={styles.preview}>
            <span className={styles.planLabel}>{row.payPlan ? planLabel : '다음 납부 가능 월'}</span>
            <span>{preview.map((charge) => charge.billingDt || '청구월 미확인').join(', ')}</span>
            <strong>{formatMoney(chargeTotal(preview), 'KRW', '금액 미확인')}</strong>
          </div>
        ) : <span>납부 가능한 미납 월세 없음</span>}
      </div>
    </article>
  );
}

export default function MyMonthlyCharges({ focusContractId = null }) {
  const [searchParams] = useSearchParams();
  const contractId = searchParams.get('contractId') ?? focusContractId?.toString();
  const chargeId = searchParams.get('chargeId');
  const ambiguous = searchParams.getAll('contractId').length > 1 || searchParams.getAll('chargeId').length > 1;
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [rows, setRows] = useState([]);
  const [contractFilter, setContractFilter] = useState(new Set());
  const [billingFilter, setBillingFilter] = useState(new Set());
  const [checkout, setCheckout] = useState(null);
  const activePayment = useRef(null);
  const activeLoad = useRef(null);
  const [payLoading, setPayLoading] = useState(false);
  const [payError, setPayError] = useState('');
  const [payMethod, setPayMethod] = useState('kakao');

  const loadData = useCallback(async (focusId) => {
    const request = {};
    activeLoad.current = request;
    setLoading(true);
    setError('');
    try {
      const contractsRaw = await contractApi.myContracts();
      if (activeLoad.current !== request) return;
      const contracts = (Array.isArray(contractsRaw) ? contractsRaw : []).filter(
        (contract) => {
          const status = String(contract?.contractStatus || '').toLowerCase();
          return status !== 'cancelled' && status !== 'requested';
        }
      );

      const chargeResults = await Promise.all(
        contracts.map(async (contract) => {
          try {
            const charges = await billingApi.listByContract(contract.contractId);
            return [contract.contractId, Array.isArray(charges) ? charges : null];
          } catch {
            return [contract.contractId, null];
          }
        })
      );
      if (activeLoad.current !== request) return;
      const chargeMap = new Map(chargeResults);
      const today = currentSeoulDate();

      setRows(contracts.map((contract) => {
        const row = summarizeContract(contract, chargeMap.get(contract.contractId), today);
        return { ...row, selected: row.maxPlan > 0 && String(row.contractId) === focusId };
      }));
    } catch (e) {
      if (activeLoad.current !== request) return;
      setError(e?.message || '월세 정보를 불러오지 못했습니다.');
      setRows([]);
    } finally {
      if (activeLoad.current === request) setLoading(false);
    }
  }, []);

  useEffect(() => {
    setCheckout(null);
    setPayError('');
    setPayLoading(false);
    setContractFilter(new Set());
    setBillingFilter(new Set());
    loadData(!ambiguous && chargeId == null ? contractId : null);
    return () => {
      activeLoad.current = null;
      activePayment.current = null;
    };
  }, [loadData, contractId, chargeId, ambiguous]);

  const linkedContract = rows.find((row) => String(row.contractId) === contractId);
  const notice = ambiguous ? null : findNoticeCharge(rows, contractId, chargeId);
  const missingNotice = ambiguous ||
    (contractId != null && !linkedContract) ||
    (chargeId != null && !notice && !(linkedContract?.loadFailed ?? rows.some((row) => row.loadFailed)));

  const shownRows = useMemo(() => {
    return rows.filter((row) => {
      if (contractFilter.size > 0 && !contractFilter.has(row.contractStatusKey)) {
        return false;
      }
      return billingFilter.size === 0 || billingFilter.has(row.statusKey);
    });
  }, [rows, contractFilter, billingFilter]);

  const selection = useMemo(() => paymentSelection(shownRows), [shownRows]);

  const toggleContractFilter = (key) => {
    setPayError('');
    setContractFilter((prev) => {
      const next = new Set(prev);
      if (next.has(key)) next.delete(key);
      else next.add(key);
      return next;
    });
  };

  const toggleBillingFilter = (key) => {
    setPayError('');
    setBillingFilter((prev) => {
      const next = new Set(prev);
      if (next.has(key)) next.delete(key);
      else next.add(key);
      return next;
    });
  };

  const setRowValue = (contractId, updater) => {
    setPayError('');
    setRows((prev) =>
      prev.map((row) => (row.contractId === contractId ? updater(row) : row))
    );
  };

  const updatePlan = (row, delta) => {
    setRowValue(row.contractId, (current) => {
      const nextPlan = Math.max(0, Math.min(current.maxPlan, current.payPlan + delta));
      return { ...current, payPlan: nextPlan };
    });
  };

  const openPay = () => {
    if (checkout || activePayment.current || selection.error) return;
    if (!selection.count) {
      setPayError(shownRows.some((row) => row.maxPlan > 0)
        ? '결제할 항목을 선택하고 지불 예정 횟수를 1 이상으로 설정해 주세요.'
        : '현재 결제할 수 있는 미납 월세가 없습니다.');
      return;
    }
    setPayError('');
    setCheckout(selection);
  };

  const closePay = () => {
    if (activePayment.current) return;
    setCheckout(null);
    setPayError('');
  };

  const refresh = () => {
    if (activePayment.current) return;
    closePay();
    loadData();
  };

  const handleProviderPayment = async () => {
    if (!checkout || checkout.needsReview || activePayment.current) return;
    const provider = PAYMENT_OPTIONS.find((option) => option.id === payMethod && option.available);
    if (!provider) {
      setPayError('지원하는 결제 수단을 선택해 주세요.');
      return;
    }

    const request = {};
    activePayment.current = request;
    setPayLoading(true);
    setPayError('');
    try {
      const pay = await billingApi.prepareMonthlyBatch(
        checkout.chargeIds, provider.id.toUpperCase(), checkout.amount
      );
      if (activePayment.current !== request) return;
      const openUrl = pay?.redirectPcUrl || pay?.redirectMobileUrl || pay?.redirectAppUrl;
      if (!hasText(openUrl)) {
        throw new Error('선택한 결제수단의 결제 URL을 가져오지 못했습니다.');
      }
      window.location.href = openUrl;
    } catch (e) {
      if (activePayment.current !== request) return;
      if (e?.status === 409 && e.errorCode === 'PAYMENT_SELECTION_CHANGED') {
        setCheckout(null);
        setPayError('청구 내역이나 금액이 변경되었습니다. 최신 내역을 확인하고 다시 선택해 주세요.');
        loadData();
      } else {
        if (['PAYMENT_502', 'PAYMENT_409'].includes(e?.errorCode)) {
          setCheckout({ ...checkout, needsReview: true });
        }
        setPayError(e?.message || '결제를 준비하지 못했습니다. 다시 시도해 주세요.');
      }
    } finally {
      if (activePayment.current === request) {
        activePayment.current = null;
        setPayLoading(false);
      }
    }
  };

  return (
    <section className={styles.wrap}>
      {searchParams.get('payment') === 'pending' && (
        <p role="status" className={styles.stateBox}>결제사에서 승인 여부를 확인 중입니다. 잠시 뒤 청구 내역을 새로고침해 주세요.</p>
      )}
      <div className={styles.filterBox} inert={!!checkout}>
        <div className={styles.filterGroup}>
          <strong>계약 필터</strong>
          {CONTRACT_FILTERS.map((item) => (
            <label key={item.key} className={styles.checkboxLabel}>
              <input
                type="checkbox"
                checked={contractFilter.has(item.key)}
                onChange={() => toggleContractFilter(item.key)}
              />
              <span>{item.label}</span>
            </label>
          ))}
        </div>

        <div className={styles.filterGroup}>
          <strong>청구 상태 필터</strong>
          {BILLING_FILTERS.map((item) => (
            <label key={item.key} className={styles.checkboxLabel}>
              <input
                type="checkbox"
                checked={billingFilter.has(item.key)}
                onChange={() => toggleBillingFilter(item.key)}
              />
              <span>{item.label}</span>
            </label>
          ))}
        </div>
      </div>

      {loading && <div className={styles.stateBox}>불러오는 중..</div>}
      {!loading && !error && missingNotice && (
        <div role="alert" className={styles.errorBox}>
          알림에 해당하는 월세 청구를 찾을 수 없습니다. 내 계약과 청구 내역을 확인해 주세요.
        </div>
      )}
      {!checkout && payError && <div role="alert" className={styles.errorBox}>{payError}</div>}
      {!loading && (error || rows.some((row) => row.loadFailed)) && (
        <div role="alert" className={styles.errorBox}>
          {error || '일부 계약의 월세 청구 내역을 불러오지 못했습니다.'}
          <button type="button" className={styles.refreshMiniBtn} disabled={!!checkout} onClick={refresh}>
            다시 조회
          </button>
        </div>
      )}
      {!loading && !error && shownRows.length === 0 && (
        <div className={styles.stateBox}>표시할 월세 결제 내역이 없습니다.</div>
      )}

      {!loading && !error && shownRows.length > 0 && (
        <>
          <div className={styles.contracts} inert={!!checkout}>
            {shownRows.map((row) => (
              <RentCard
                key={row.contractId}
                row={row}
                notice={row.rentCharges.includes(notice) ? notice : null}
                onSelect={(selected) => setRowValue(row.contractId, (current) => ({ ...current, selected }))}
                onStep={(delta) => updatePlan(row, delta)}
              />
            ))}
          </div>

          <div className={styles.footerBar} aria-live="polite">
            <div>결제 금액</div>
            <div>
              총 <strong>{formatMoney(selection.amount, 'KRW', '금액 미확인')}</strong>
            </div>
          </div>

          {selection.error && (
            <div role="alert" className={styles.errorBox}>
              {selection.error}
              {selection.needsRefresh && (
                <button type="button" className={styles.refreshMiniBtn} onClick={refresh}>다시 조회</button>
              )}
            </div>
          )}

          <div className={styles.payRow}>
            <button type="button" className={styles.payBtn} disabled={!!checkout || !!selection.error} onClick={openPay}>
              결제하기
            </button>
          </div>
        </>
      )}

      {/* Keep the checkout above the profile page's animated container and mobile navigation. */}
      {checkout && createPortal(
        <Modal
          open
          onClose={checkout.needsReview ? refresh : closePay}
          title={checkout.needsReview ? '결제 상태 확인' : '결제 수단 선택'}
          size="md"
        >
          <div className={styles.modalBody}>
            <div className={styles.review}>
              <strong>납부할 월세 확인</strong>
              <ul aria-label="결제할 월세">
                {checkout.charges.map((charge) => (
                  <li key={charge.chargeId}>
                    <span>{charge.room} · {charge.billingDt}</span>
                    <strong>{formatMoney(charge.price)}</strong>
                  </li>
                ))}
              </ul>
              {checkout.hasOverdue && <p className={styles.overdueNotice}>{OVERDUE_NOTICE}</p>}
            </div>
            {!checkout.needsReview && (
              <PaymentOptionPanel
                options={PAYMENT_OPTIONS}
                selectedOption={payMethod}
                amountText={formatMoney(checkout.amount)}
                subtitle={`계약 ${checkout.count}건 · 월세 ${checkout.chargeIds.length}건`}
                loading={payLoading}
                onSelect={(method) => {
                  setPayMethod(method);
                  setPayError('');
                }}
                onCancel={closePay}
                onConfirm={handleProviderPayment}
                confirmLabel="선택한 수단으로 결제"
              />
            )}
            {payError && <div role="alert" className={styles.errorBox}>{payError}</div>}
            <button type="button" className={styles.refreshMiniBtn} disabled={payLoading} onClick={refresh}>
              결제 상태 새로고침
            </button>
          </div>
        </Modal>,
        document.body
      )}
    </section>
  );
}
