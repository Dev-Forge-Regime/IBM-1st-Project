import styles from './RoomCostSummary.module.css';

export default function RoomCostSummary({ costs, expanded = false }) {
  const monthly = costs.monthlyFixed != null;
  const { term } = costs;
  return (
    <div className={expanded ? styles.expanded : styles.summary}>
      <div className={styles.total}>
        {monthly ? '월 고정비' : costs.rentLabel} <b>{monthly ? costs.monthlyFixed : costs.rent}</b>
      </div>
      <div className={styles.items}>
        {monthly && <span>월세 {costs.rent}</span>}
        {monthly && <span aria-hidden="true">+</span>}
        <span>관리비 {costs.managementFee}</span>
      </div>
      {term && (
        <div className={term.reason ? styles.termWarning : styles.term}>
          {term.months}개월 {term.reason ? '거주' : '예상 고정비'} <b>{term.reason ?? term.total}</b>
        </div>
      )}
      <div className={styles.deposit}>보증금 {costs.deposit}</div>
      {expanded && term?.total && <small>월세와 관리비가 유지된다고 보고 계산한 금액입니다. 보증금은 별도입니다.</small>}
    </div>
  );
}
