import React, { useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { Link } from 'react-router-dom';
import Modal from '../../../../shared/components/Modal/Modal';
import { formatMoney } from '../../../../shared/utils/formatMoney';
import { currentSeoulDate } from '../../../../shared/utils/seoulMonth';
import { adminApi } from '../../api/adminApi';
import { isCalendarDate, rentDeadline, wonAmount } from '../../../billing/monthlyChargeStatus';
import styles from './AdminRentManagement.module.css';

export function canIssueRent(contract) {
  return ['active', 'approved'].includes(contract.contractStatus) &&
    contract.rentType === 'monthly_rent' && Number.isInteger(contract.contractId) && contract.contractId > 0 &&
    wonAmount(contract.rentPrice) != null &&
    isCalendarDate(contract.contractStart) && isCalendarDate(contract.contractEnd) &&
    contract.contractStart <= contract.contractEnd &&
    !!rentDeadline(contract.contractStart.slice(0, 7), contract.paymentDay);
}

export function OriginalContractLink({ contract }) {
  const { contractId, rentType, currentRoomRentType } = contract;
  if (!((rentType === 'monthly_rent' && currentRoomRentType === 'stay') ||
        (rentType === 'stay' && currentRoomRentType === 'monthly_rent'))) return null;
  return (
    <div className={styles.review}>
      계약과 방 유형이 다릅니다.{' '}
      <Link to={`/admin/contracts?contractId=${contractId}`}>원계약 확인</Link>
    </div>
  );
}

function validationMessage(contract, charges, deadline, month, price) {
  if (!deadline) return '청구월을 선택해 주세요.';
  if (deadline < contract.contractStart || deadline > contract.contractEnd) {
    return '납부기한이 계약 기간을 벗어납니다.';
  }
  if (charges.some((charge) => charge.month === month)) return '이 달의 월세가 이미 등록되었습니다.';
  if (price == null) return '0원부터 999,999,999,999원까지 정수로 입력해 주세요.';
  if (wonAmount(contract.rentPrice) === 0 && price > 0) return '계약 월세가 0원이므로 양수 금액을 등록할 수 없습니다.';
  return '';
}

export default function RentChargeDialog({ contract, charges, onClose, onComplete }) {
  const [month, setMonth] = useState(() => currentSeoulDate().slice(0, 7));
  const [amount, setAmount] = useState(() => String(wonAmount(contract.rentPrice)));
  const [review, setReview] = useState(false);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');
  const pending = useRef(false);
  const deadline = rentDeadline(month, contract.paymentDay);
  const price = /^\d{1,12}$/.test(amount) ? Number(amount) : null;
  const problem = validationMessage(contract, charges, deadline, month, price);

  async function submit(event) {
    event.preventDefault();
    if (pending.current || problem || !canIssueRent(contract)) return;
    if (!review) {
      setReview(true);
      setError('');
      return;
    }

    pending.current = true;
    setSaving(true);
    try {
      await adminApi.createRentCharge({ contractId: contract.contractId, billingDt: month, price });
      onComplete(false, month);
    } catch (e) {
      if (e.status === 409 && e.errorCode === 'BILLING_CHARGE_EXISTS') {
        onComplete(true, month);
        return;
      }
      setReview(false);
      setError(e.message || '월세를 등록하지 못했습니다. 청구 내역을 확인해 주세요.');
      setSaving(false);
      pending.current = false;
    }
  }

  return createPortal(
    <Modal open onClose={() => { if (!pending.current) onClose(); }}
      title={review ? '월세 청구 확인' : '월세 청구 등록'} size="sm">
      <form className={styles.form} noValidate onSubmit={submit}>
        <strong>계약 #{contract.contractId} · {contract.buildingNm || '-'} {contract.roomNo ?? '-'}호</strong>
        <span>{contract.contractStart} ~ {contract.contractEnd} · 계약 월세 {formatMoney(contract.rentPrice)}</span>
        <OriginalContractLink contract={contract} />
        {review ? (
          <dl className={styles.summary}>
            <dt>청구월</dt><dd>{month}</dd>
            <dt>납부기한</dt><dd>{deadline}</dd>
            <dt>청구 금액</dt><dd>{formatMoney(price)}</dd>
          </dl>
        ) : (
          <>
            <label>청구월
              <input type="month" value={month} min={contract.contractStart.slice(0, 7)}
                max={contract.contractEnd.slice(0, 7)} onChange={(e) => setMonth(e.target.value)} />
            </label>
            <span>납부기한 {deadline ?? '미확인'}</span>
            <label>청구 금액(원)
              <input type="text" inputMode="numeric" value={amount} onChange={(e) => setAmount(e.target.value)} />
            </label>
          </>
        )}
        {price === 0 && <span className={styles.review}>0원 청구는 결제가 필요하지 않습니다.</span>}
        {problem && <div className={styles.errorBox} role="alert">{problem}</div>}
        {error && <div className={styles.errorBox} role="alert">{error}</div>}
        <div className={styles.formActions}>
          <button type="button" className={styles.secondary} disabled={saving}
            onClick={review ? () => setReview(false) : onClose}>
            {review ? '다시 입력' : '취소'}
          </button>
          <button type="submit" className={styles.refreshBtn} disabled={!!problem || saving}>
            {saving ? '등록 중…' : review ? '등록 확정' : '등록 내용 확인'}
          </button>
        </div>
      </form>
    </Modal>,
    document.body
  );
}
