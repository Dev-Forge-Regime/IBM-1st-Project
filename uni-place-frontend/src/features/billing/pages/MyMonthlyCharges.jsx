import React, { useCallback, useEffect, useMemo, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import Modal from '../../../shared/components/Modal/Modal';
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

function addMonths(date, months) {
  const out = new Date(date);
  out.setMonth(out.getMonth() + months);
  return out;
}

function formatMonth(date) {
  return `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(
    2,
    '0'
  )}`;
}

function formatMoney(value) {
  const n = Number(value || 0);
  return `${n.toLocaleString('ko-KR')}원`;
}

function sortByBillingDtAsc(list) {
  return [...list].sort((a, b) =>
    String(a?.billingDt || '').localeCompare(String(b?.billingDt || ''))
  );
}

function isPayableCharge(charge) {
  const status = String(charge?.chargeSt || '').toLowerCase();
  const price = Number(charge?.price);
  return (
    (status === 'unpaid' || status === 'overdue') &&
    charge.paymentId == null &&
    Number.isSafeInteger(charge.chargeId) &&
    charge.chargeId > 0 &&
    Number.isSafeInteger(price) &&
    price > 0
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
    charges.filter(
      (c) =>
        String(c?.chargeType || '').toLowerCase() === 'rent' ||
        !hasText(c?.chargeType)
    )
  );

  const paidCharges = rentCharges.filter(
    (c) => String(c?.chargeSt || '').toLowerCase() === 'paid'
  );
  const overdueCharges = rentCharges.filter(
    (c) => String(c?.chargeSt || '').toLowerCase() === 'overdue'
  );
  const payableCharges = rentCharges.filter(isPayableCharge);

  const paidMonths = paidCharges.length;
  const remainingMonths = Math.max(0, totalMonths - paidMonths);

  let statusKey = 'paid';
  let statusLabel = '완납';
  if (overdueCharges.length > 0) {
    statusKey = 'overdue';
    statusLabel = `연체(${overdueCharges.length})`;
  } else if (paidMonths < scheduledMonths) {
    statusKey = 'unpaid';
    statusLabel = `미납(${scheduledMonths - paidMonths})`;
  } else if (paidMonths > scheduledMonths) {
    statusKey = 'paid';
    statusLabel = `선납(${paidMonths - scheduledMonths})`;
  }

  const firstPayable = payableCharges[0] || null;
  const targetBillingMonth =
    firstPayable?.billingDt ||
    (contractStart && paidMonths < totalMonths
      ? formatMonth(addMonths(toMonthStart(contractStart), paidMonths))
      : '-');

  return {
    contractId: contract.contractId,
    buildingNm: contract.buildingNm || '-',
    roomNo: contract.roomNo || '-',
    contractStatusKey: toStatusKey(contract.contractStatus),
    monthProgress: `${totalMonths}개월 / 예정 ${scheduledMonths} / 납입 ${paidMonths}`,
    totalMonths,
    scheduledMonths,
    paidMonths,
    remainingMonths,
    billingMonth: targetBillingMonth,
    statusKey,
    statusLabel,
    monthlyRent: firstPayable?.price ?? contract.rentPrice,
    maxPlan: Math.min(remainingMonths, payableCharges.length),
    payableCharges,
    payPlan: 0,
    contractStart: contract?.contractStart || '-',
    contractEnd: contract?.contractEnd || '-',
  };
}

export default function MyMonthlyCharges({ focusContractId = null }) {
  const [searchParams] = useSearchParams();
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [rows, setRows] = useState([]);
  const [contractFilter, setContractFilter] = useState(new Set());
  const [billingFilter, setBillingFilter] = useState(new Set());
  const [payOpen, setPayOpen] = useState(false);
  const [payLoading, setPayLoading] = useState(false);
  const [payError, setPayError] = useState('');
  const [payMethod, setPayMethod] = useState('kakao');
  const [qrItems, setQrItems] = useState([]);

  const loadData = useCallback(async () => {
    setLoading(true);
    setError('');
    try {
      const contractsRaw = await contractApi.myContracts();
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
      const chargeMap = new Map(chargeResults);
      const now = new Date();

      const nextRows = contracts.map((contract) => {
        const charges = chargeMap.get(contract.contractId);
        const row = summarizeContract(contract, charges ?? [], now);
        if (!charges) {
          return {
            ...row,
            selected: false,
            statusKey: 'unknown',
            statusLabel: '청구 조회 실패',
            monthProgress: '-',
            billingMonth: '-',
            monthlyRent: null,
          };
        }
        return {
          ...row,
          selected: row.maxPlan > 0 && row.contractId === Number(focusContractId),
        };
      });
      setRows(nextRows);
    } catch (e) {
      setError(e?.message || '월세 정보를 불러오지 못했습니다.');
      setRows([]);
    } finally {
      setLoading(false);
    }
  }, [focusContractId]);

  useEffect(() => {
    loadData();
  }, [loadData]);

  useEffect(() => {
    if (!payOpen || qrItems.length === 0) return undefined;
    const timer = setInterval(() => {
      loadData();
    }, 5000);
    return () => clearInterval(timer);
  }, [loadData, payOpen, qrItems.length]);

  const shownRows = useMemo(() => {
    return rows.filter((row) => {
      if (contractFilter.size > 0 && !contractFilter.has(row.contractStatusKey)) {
        return false;
      }
      if (billingFilter.size > 0 && !billingFilter.has(row.statusKey)) {
        return false;
      }
      return true;
    });
  }, [rows, contractFilter, billingFilter]);

  const selectedRows = shownRows.filter((row) => row.selected && row.payPlan > 0);
  const selectedCharges = selectedRows.flatMap((row) =>
    row.payableCharges.slice(0, row.payPlan)
  );
  const totalAmount = selectedCharges.reduce(
    (sum, charge) => sum + Number(charge.price),
    0
  );

  const toggleContractFilter = (key) => {
    setContractFilter((prev) => {
      const next = new Set(prev);
      if (next.has(key)) next.delete(key);
      else next.add(key);
      return next;
    });
  };

  const toggleBillingFilter = (key) => {
    setBillingFilter((prev) => {
      const next = new Set(prev);
      if (next.has(key)) next.delete(key);
      else next.add(key);
      return next;
    });
  };

  const setRowValue = (contractId, updater) => {
    setRows((prev) =>
      prev.map((row) => (row.contractId === contractId ? updater(row) : row))
    );
  };

  const updatePlan = (row, delta) => {
    setRowValue(row.contractId, (current) => {
      const max = Number(current.maxPlan || 0);
      const nextPlan = Math.max(0, Math.min(max, Number(current.payPlan || 0) + delta));
      return { ...current, payPlan: nextPlan };
    });
  };

  const openPay = () => {
    if (selectedCharges.length === 0) {
      setPayError('결제할 항목을 선택하고 지불 예정 횟수를 1 이상으로 설정해주세요.');
      return;
    }
    setPayError('');
    setQrItems([]);
    setPayMethod((prev) => prev || 'kakao');
    setPayOpen(true);
  };

  const handleProviderPayment = async (provider) => {
    if (loading || payLoading || !selectedCharges.length) return;
    const providerMap = {
      kakao: 'KAKAO',
      naver: 'NAVER',
      toss: 'TOSS',
    };
    const providerCode = providerMap[String(provider || '').toLowerCase()];
    if (!providerCode) {
      setPayError('선택한 결제 수단을 사용할 수 없습니다.');
      return;
    }

    setPayLoading(true);
    setPayError('');
    setQrItems([]);
    try {
      const selectedChargeIds = selectedCharges.map((charge) => charge.chargeId);
      const pay = await billingApi.prepareMonthlyBatch(selectedChargeIds, providerCode);
      const openUrl =
        pay?.redirectPcUrl || pay?.redirectMobileUrl || pay?.redirectAppUrl;
      if (!hasText(openUrl)) {
        throw new Error('선택한 결제수단의 결제 URL을 가져오지 못했습니다.');
      }
      window.location.href = openUrl;
    } catch (e) {
      setPayError(e?.message || '월세 결제 준비에 실패했습니다.');
    } finally {
      setPayLoading(false);
    }
  };

  return (
    <section className={styles.wrap}>
      {searchParams.get('payment') === 'pending' && (
        <p role="status" className={styles.stateBox}>결제사에서 승인 여부를 확인 중입니다. 잠시 뒤 청구 내역을 새로고침해 주세요.</p>
      )}
      <div className={styles.filterBox}>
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
      {!loading && error && <div className={styles.errorBox}>{error}</div>}
      {!loading && !error && shownRows.length === 0 && (
        <div className={styles.stateBox}>표시할 월세 결제 내역이 없습니다.</div>
      )}

      {!loading && !error && shownRows.length > 0 && (
        <>
          <div className={styles.tableWrap}>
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
                  <th>가격(원)</th>
                </tr>
              </thead>
              <tbody>
                {shownRows.map((row) => (
                  <tr key={row.contractId}>
                    <td>
                      <input
                        type="checkbox"
                        aria-label={`${row.buildingNm} ${row.roomNo}호 월세 선택`}
                        disabled={row.maxPlan === 0}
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
                          aria-label="납부 개월 수 줄이기"
                          disabled={row.payPlan === 0}
                          onClick={() => updatePlan(row, -1)}
                        >
                          {'<'}
                        </button>
                        <span>{row.payPlan}</span>
                        <button
                          type="button"
                          aria-label="납부 개월 수 늘리기"
                          disabled={row.payPlan >= row.maxPlan}
                          onClick={() => updatePlan(row, 1)}
                        >
                          {'>'}
                        </button>
                      </div>
                      <div className={styles.maxText}>최대 {row.maxPlan}</div>
                    </td>
                    <td>{row.monthlyRent == null ? '-' : formatMoney(row.monthlyRent)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>

          <div className={styles.footerBar}>
            <div>결제 금액</div>
            <div>
              총 <strong>{formatMoney(totalAmount)}</strong>
            </div>
          </div>

          {payError && <div className={styles.errorBox}>{payError}</div>}

          <div className={styles.payRow}>
            <button
              type="button"
              className={styles.payBtn}
              disabled={!shownRows.some((row) => row.maxPlan > 0)}
              onClick={openPay}
            >
              결제하기
            </button>
          </div>
        </>
      )}

      <Modal
        open={payOpen}
        onClose={() => {
          setPayOpen(false);
          loadData();
        }}
        title="결제 수단 선택"
        size="md"
      >
        <div className={styles.modalBody}>
          <div className={styles.modalAmount}>
            결제 예정 금액: <strong>{formatMoney(totalAmount)}</strong>
          </div>

          <PaymentOptionPanel
            options={PAYMENT_OPTIONS}
            selectedOption={payMethod}
            amountText={formatMoney(totalAmount)}
            subtitle={`선택한 계약 ${selectedRows.length}건 · 월세 청구 ${selectedCharges.length}건`}
            loading={payLoading}
            error={payError}
            onSelect={(method) => {
              setPayMethod(method);
              setPayError('');
            }}
            onCancel={() => setPayOpen(false)}
            onConfirm={() => {
              handleProviderPayment(payMethod);
            }}
            confirmLabel="선택한 수단으로 결제"
          />

          <button
            type="button"
            className={styles.refreshMiniBtn}
            disabled={payLoading}
            onClick={() => {
              setPayOpen(false);
              loadData();
            }}
          >
            결제 상태 새로고침
          </button>

          {qrItems.length > 0 && (
            <div className={styles.qrList}>
              {qrItems.map((item, idx) => (
                <div key={`${idx}-${item.url}`} className={styles.qrCard}>
                  <div className={styles.qrTitle}>
                    {idx + 1}. {item.title} / {formatMoney(item.totalPrice)}
                  </div>
                  <img src={item.qrImageUrl} alt="카카오페이 QR" className={styles.qrImage} />
                  <a href={item.url} target="_blank" rel="noreferrer" className={styles.qrLink}>
                    결제창 열기
                  </a>
                </div>
              ))}
            </div>
          )}
        </div>
      </Modal>
    </section>
  );
}
