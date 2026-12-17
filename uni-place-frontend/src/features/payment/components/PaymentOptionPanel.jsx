import React from 'react';
import styles from './PaymentOptionPanel.module.css';

import tossPayLogo from '../PGlogos/toss2.png';
import naverPayLogo from '../PGlogos/logo_navergr_small.svg';
import kakaoPayLogo from '../PGlogos/payment_icon_yellow_small.png';

const EASY_PAY = [
  { id: 'toss', label: '토스페이', logo: tossPayLogo },
  { id: 'naver', label: '네이버페이', logo: naverPayLogo },
  { id: 'kakao', label: '카카오페이', logo: kakaoPayLogo },
];

export default function PaymentOptionPanel({
  options = [],
  selectedOption = '',
  amountText = '',
  subtitle = '',
  loading = false,
  error = '',
  confirmLabel = '선택한 수단으로 결제',
  onSelect,
  onConfirm,
  onCancel,
}) {
  const available = EASY_PAY.filter(({ id }) =>
    options.some((option) => option.id === id && option.available)
  );
  const canConfirm = available.some(({ id }) => selectedOption === id);

  return (
    <div className={styles.wrap}>
      <h3 className={styles.title}>결제 방법</h3>
      <div className={styles.easyPayGrid}>
        {available.map(({ id, label, logo }) => (
          <button
            key={id}
            type="button"
            className={styles.easyPayBtn}
            aria-pressed={selectedOption === id}
            onClick={() => onSelect?.(id)}
            disabled={loading}
          >
            <img src={logo} alt="" className={styles.easyLogoImg} />
            <span>{label}</span>
          </button>
        ))}
      </div>

      <div className={styles.infoBlock}>
        {options.some((option) => option.id === 'card' && !option.available) && (
          <p className={styles.heroSub}>신용·체크카드 결제는 준비 중입니다.</p>
        )}
        {subtitle ? <div className={styles.heroSub}>{subtitle}</div> : null}
        {amountText ? (
          <div className={styles.amountBox}>
            결제 예정 금액 <strong>{amountText}</strong>
          </div>
        ) : null}
      </div>

      {error ? <div role="alert" className={styles.error}>{error}</div> : null}

      <div className={styles.actions}>
        <button
          type="button"
          onClick={onCancel}
          disabled={loading}
          className={styles.cancelBtn}
        >
          취소
        </button>
        <button
          type="button"
          onClick={onConfirm}
          disabled={loading || !canConfirm}
          className={styles.confirmBtn}
        >
          {loading ? '처리 중..' : confirmLabel}
        </button>
      </div>
    </div>
  );
}
