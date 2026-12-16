import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { useSearchParams } from 'react-router-dom';
import Modal from '../../../shared/components/Modal/Modal';
import { formatMoney } from '../../../shared/utils/formatMoney';
import PaymentOptionPanel from '../../payment/components/PaymentOptionPanel';
import { contractApi } from '../../contract/api/contractApi';
import { billingApi } from '../api/billingApi';
import styles from './MyMonthlyCharges.module.css';

const CONTRACT_FILTERS = [
  { key: 'ongoing', label: '계약 진행/예정' },
  { key: 'ended', label: '계약 만료' },
];

const BILLING_FILTERS = [
  { key: 'unpaid', label: '미납내역' },
  { key: 'paid', label: '결제 완료' },
  { key: 'overdue', label: '연체 내역' },
];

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

function parseDate(value) {
  if (!value) return null;
  const d = new Date(value);
  return Number.isNaN(d.getTime()) ? null : d;
}

function toMonthStart(date) {
  return new Date(date.getFullYear(), date.getMonth(), 1);
}

function monthDiff(start, end) {
  return (
    (end.getFullYear() - start.getFullYear()) * 12 +
    (end.getMonth() - start.getMonth())
  );
}

function monthRangeInclusive(start, end) {
  if (!start || !end) return 0;
  const diff = monthDiff(toMonthStart(start), toMonthStart(end));
  return diff >= 0 ? diff + 1 : 0;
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
  const charges = selected.flatMap((row) => row.payableCharges.slice(0, row.payPlan));
  const chargeIds = charges.map((charge) => charge.chargeId);
  const invalidIds = chargeIds.some((id) => !id) || new Set(chargeIds).size !== chargeIds.length;
  const amount = invalidIds ? null : chargeTotal(charges);
  let error = '';
  if (invalidIds) {
    error = '청구 번호가 없거나 중복되었습니다. 청구 내역을 다시 조회해 주세요.';
  } else if (amount == null) {
    error = '선택한 월세의 청구 금액을 확인할 수 없습니다. 청구 내역을 다시 조회해 주세요.';
  } else if (charges.length && amount === 0) {
    error = '선택한 월세의 결제 금액이 0원입니다. 결제가 필요하지 않습니다.';
  }
  return { chargeIds, amount, count: selected.length, error };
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

function summarizeContract(contract, charges, now) {
  const contractStart = parseDate(contract?.contractStart);
  const contractEnd = parseDate(contract?.contractEnd);
  const totalMonths = monthRangeInclusive(contractStart, contractEnd);

  const elapsedMonthsRaw =
    contractStart && now ? monthDiff(toMonthStart(contractStart), toMonthStart(now)) + 1 : 0;
  const scheduledMonths = Math.max(0, Math.min(totalMonths, elapsedMonthsRaw));

  const rentCharges = sortByBillingDtAsc(
    (charges ?? []).filter((c) => String(c?.chargeType || '').toLowerCase() === 'rent')
  );

  const paidCharges = rentCharges.filter(
    (c) => String(c?.chargeSt || '').toLowerCase() === 'paid'
  );
  const payableCharges = rentCharges
    .filter((c) => String(c?.chargeSt || '').toLowerCase() === 'unpaid')
    .map((charge) => ({
      chargeId: nonnegativeInteger(charge.chargeId),
      billingDt: charge.billingDt,
      price: nonnegativeInteger(charge.price),
    }));
  const overdueCharges = rentCharges.filter(
    (c) => String(c?.chargeSt || '').toLowerCase() === 'overdue'
  );
  const paidMonths = paidCharges.length;

  let statusKey = 'paid';
  let statusLabel = '완납';
  if (!rentCharges.length) {
    statusKey = 'empty';
    statusLabel = charges == null ? '조회 실패' : '청구 없음';
  } else if (overdueCharges.length > 0) {
    statusKey = 'overdue';
    statusLabel = `연체(${overdueCharges.length})`;
  } else if (payableCharges.length > 0 && paidMonths < scheduledMonths) {
    statusKey = 'unpaid';
    statusLabel = `미납(${Math.min(payableCharges.length, scheduledMonths - paidMonths)})`;
  } else if (paidMonths > scheduledMonths) {
    statusKey = 'paid';
    statusLabel = `선납(${paidMonths - scheduledMonths})`;
  }

  return {
    contractId: contract.contractId,
    buildingNm: contract.buildingNm || '-',
    roomNo: contract.roomNo || '-',
    contractStatusKey: toStatusKey(contract.contractStatus),
    monthProgress: `${totalMonths}개월 / 예정 ${scheduledMonths} / 납입 ${paidMonths}`,
    billingMonth: payableCharges[0]?.billingDt || '-',
    statusKey,
    statusLabel,
    payableCharges,
    maxPlan: payableCharges.length,
    loadFailed: charges == null,
    selected: false,
    payPlan: 0,
  };
}

export default function MyMonthlyCharges({ focusContractId = null }) {
  const [searchParams] = useSearchParams();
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
      const now = new Date();

      setRows(contracts.map((contract) => {
        const row = summarizeContract(contract, chargeMap.get(contract.contractId), now);
        return { ...row, selected: row.maxPlan > 0 && Number(row.contractId) === Number(focusId) };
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
    loadData(focusContractId);
    return () => {
      activeLoad.current = null;
      activePayment.current = null;
    };
  }, [loadData, focusContractId]);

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
    if (!checkout || activePayment.current) return;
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
          <div className={styles.tableWrap} inert={!!checkout}>
            <table className={styles.table}>
              <thead>
                <tr>
                  <th />
                  <th>건물명</th>
                  <th>방호실</th>
                  <th>계약/예정/납입</th>
                  <th>청구월</th>
                  <th>상태</th>
                  <th>지불 예정</th>
                  <th>청구 금액</th>
                </tr>
              </thead>
              <tbody>
                {shownRows.map((row) => (
                  <tr key={row.contractId}>
                    <td>
                      <input
                        type="checkbox"
                        aria-label={`${row.buildingNm} ${row.roomNo}호 월세 선택`}
                        disabled={!row.maxPlan}
                        checked={row.selected}
                        onChange={(e) =>
                          setRowValue(row.contractId, (current) => ({
                            ...current,
                            selected: e.target.checked,
                          }))
                        }
                      />
                    </td>
                    <td>{row.buildingNm}</td>
                    <td>{row.roomNo}호</td>
                    <td>{row.monthProgress}</td>
                    <td>{row.billingMonth}</td>
                    <td style={
                      row.statusKey === 'overdue' ? { color: '#dc2626', fontWeight: 700 }
                      : row.statusKey === 'unpaid' ? { color: '#d97706', fontWeight: 600 }
                      : {}
                    }>{row.statusLabel}</td>
                    <td>
                      <div className={styles.stepper}>
                        <button
                          type="button"
                          aria-label={`${row.buildingNm} ${row.roomNo}호 납부 횟수 줄이기`}
                          disabled={row.payPlan === 0}
                          onClick={() => updatePlan(row, -1)}
                        >
                          {'<'}
                        </button>
                        <span>{row.payPlan}</span>
                        <button
                          type="button"
                          aria-label={`${row.buildingNm} ${row.roomNo}호 납부 횟수 늘리기`}
                          disabled={row.payPlan >= row.maxPlan}
                          onClick={() => updatePlan(row, 1)}
                        >
                          {'>'}
                        </button>
                      </div>
                      <div className={styles.maxText}>최대 {row.maxPlan}</div>
                    </td>
                    <td>
                      {row.maxPlan ? (
                        <>
                          {formatMoney(chargeTotal(row.payableCharges.slice(0, row.payPlan || 1)), 'KRW', '금액 미확인')}
                          <div className={styles.maxText}>{row.payPlan ? `${row.payPlan}회 합계` : '다음 1회'}</div>
                        </>
                      ) : '-'}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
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
              {selection.amount !== 0 && (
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
          onClose={closePay}
          title="결제 수단 선택"
          size="md"
        >
          <div className={styles.modalBody}>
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
