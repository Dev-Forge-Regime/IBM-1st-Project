import React from 'react';
import { currentSeoulDate } from '../../../../shared/utils/seoulMonth';
import styles from './AdminContractDashboard.module.css';

function Donut({ percent, label }) {
  const p = Math.max(0, Math.min(100, Number(percent) || 0));

  const r = 52; // 🔥 키움 (기존 36 → 52)
  const c = 2 * Math.PI * r;
  const dash = (p / 100) * c;

  return (
    <div className={styles.donutWrap}>
      <svg viewBox="0 0 140 140" className={styles.donut}>
        {/* 배경 */}
        <circle
          cx="70"
          cy="70"
          r={r}
          stroke="#eee"
          strokeWidth="14"
          fill="none"
        />

        {/* 값 */}
        <circle
          cx="70"
          cy="70"
          r={r}
          stroke="#5b5bd6"
          strokeWidth="14"
          fill="none"
          strokeDasharray={`${dash} ${c - dash}`}
          strokeLinecap="round"
          transform="rotate(-90 70 70)"
        />
      </svg>

      <div className={styles.donutCenter}>
        <strong>{p.toFixed(1)}%</strong>
        <span>{label}</span>
      </div>
    </div>
  );
}

export default function AdminContractDashboard({ billing }) {
  const { rows, loading, error } = billing;
  if (loading) return <div>계약 현황을 불러오는 중입니다.</div>;
  if (error) return <div>계약 현황을 확인할 수 없습니다.</div>;

  const today = currentSeoulDate();
  const count = (status) => rows.filter(({ contract }) => contract.contractStatus === status).length;
  const requested = count('requested');
  const approved = count('approved');
  const active = count('active');
  const approvalRate = rows.length ? (approved + active) * 100 / rows.length : 0;
  const todayCheckin = rows.filter(({ contract }) => contract.contractStart === today).length;
  const todayCheckout = rows.filter(({ contract }) => contract.contractEnd === today).length;
  const longUnpaid = rows.filter(({ contract, rents }) => {
    if (!['approved', 'active', 'ended'].includes(contract.contractStatus)) return false;
    const months = new Set(rents.filter((rent) =>
      (rent.statusKey === 'unpaid' || rent.statusKey === 'overdue') && rent.month
    ).map((rent) => rent.month));
    return months.size >= 2;
  }).length;

  return (
    <div className={styles.grid}>
      {/* 계약 승인율 */}
      <div className={styles.card}>
        <div className={styles.title}>계약 승인율</div>
        <Donut percent={approvalRate} label="승인율" />
      </div>

      {/* 계약 신청 */}
      <div className={styles.card}>
        <div className={styles.title}>계약 상태</div>
        <div className={styles.value}>
          <p>요청 {requested}건</p>
          <p>승인 {approved}건</p>
          <p>활성 {active}건</p>
        </div>
      </div>

      {/* 체크인/아웃 */}
      <div className={styles.card}>
        <div className={styles.title}>오늘 입퇴실 예정</div>
        <div className={styles.value}>
          <p>입실 {todayCheckin}건</p>
          <div className={styles.divider} />
          <p>퇴실 {todayCheckout}건</p>
        </div>
      </div>

      {/* 장기 미납 */}
      <div className={styles.card}>
        <div className={styles.title}>미납·연체 2개월 이상</div>
        <div className={styles.value}>{longUnpaid}건</div>
      </div>
    </div>
  );
}
