import styles from './RoomCostSummary.module.css';

export default function RoomCostSummary({ costs, expanded = false }) {
  const monthly = costs.monthlyFixed != null;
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
      <div className={styles.deposit}>보증금 {costs.deposit}</div>
    </div>
  );
}
