import React, { useEffect, useMemo, useRef, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { adminApi } from '../../api/adminApi';
import { useAdminRoomServiceOrders } from '../../hooks/useAdminRoomServiceOrders';
import Modal from '../../../../shared/components/Modal/Modal';
import { formatMoney } from '../../../../shared/utils/formatMoney';
import { roomServiceStatus, STATUS_LABELS } from './roomServiceStatus';
import styles from './AdminRoomServiceOrderList.module.css';

function formatDateTime(value) {
  if (!value) return '-';
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return String(value);
  const yyyy = date.getFullYear();
  const mm = String(date.getMonth() + 1).padStart(2, '0');
  const dd = String(date.getDate()).padStart(2, '0');
  const hh = String(date.getHours()).padStart(2, '0');
  const mi = String(date.getMinutes()).padStart(2, '0');
  return `${yyyy}-${mm}-${dd} ${hh}:${mi}`;
}

function formatPaymentProvider(provider) {
  const key = String(provider ?? '')
    .trim()
    .toLowerCase();
  if (!key) return '-';
  if (key.includes('kakao')) return '카카오페이';
  if (key.includes('toss')) return '토스페이';
  if (key.includes('naver')) return '네이버페이';
  if (key.includes('card') || key === 'iamport') return '카드';
  return provider;
}

function windowedPages(currentPage, totalPages, radius = 2) {
  const pages = [];
  const from = Math.max(1, currentPage - radius);
  const to = Math.min(totalPages, currentPage + radius);
  for (let page = from; page <= to; page += 1) pages.push(page);
  return pages;
}

function StatusBadge({ status }) {
  const key = String(status ?? '').toLowerCase();
  const className =
    key === 'delivered'
      ? styles.badgeDelivered
      : key === 'paid'
        ? styles.badgePaid
        : key === 'cancelled' || key === 'failed'
          ? styles.badgeCancelled
          : key === 'payment_pending' || key === 'unknown'
            ? styles.badgePaymentPending
            : styles.badgeRequested;

  return (
    <span className={`${styles.badge} ${className}`}>
      {STATUS_LABELS[key] ?? status ?? '-'}
    </span>
  );
}

export default function AdminRoomServiceOrderList() {
  const [searchParams, setSearchParams] = useSearchParams();
  const ids = searchParams.getAll('orderId');
  const orderId =
    ids.length === 0
      ? null
      : ids.length === 1 && /^[1-9]\d*$/.test(ids[0])
        ? Number(ids[0])
        : 0;
  const [size, setSize] = useState(20);
  const [statusFilter, setStatusFilter] = useState('all');
  const [keyword, setKeyword] = useState('');
  const [confirmation, setConfirmation] = useState(null);
  const saving = useRef(false);
  const [savingOrderId, setSavingOrderId] = useState(null);
  const [actionError, setActionError] = useState('');
  const [notice, setNotice] = useState('');

  const { orders, pagination, loading, error, goToPage, refetch } =
    useAdminRoomServiceOrders({
      initialPage: 1,
      orderId,
      size,
      sort: 'createdAt,DESC',
    });

  useEffect(() => {
    const id = setInterval(() => {
      if (!saving.current) refetch();
    }, 10000);
    return () => clearInterval(id);
  }, [refetch]);

  const filteredOrders = useMemo(() => {
    if (orderId !== null)
      return orders.filter((order) => order.orderId === orderId);
    const query = keyword.trim().toLowerCase();
    return orders.filter((order) => {
      if (
        statusFilter !== 'all' &&
        roomServiceStatus(order).status !== statusFilter
      )
        return false;

      return [
        order.orderId,
        order.parentOrderId,
        order.userId,
        order.roomNo,
        order.roomId,
        order.buildingNm,
        order.roomServiceDesc,
      ].some((item) =>
        String(item ?? '')
          .toLowerCase()
          .includes(query)
      );
    });
  }, [orderId, keyword, orders, statusFilter]);

  const pages = useMemo(
    () => windowedPages(pagination.currentPage, pagination.totalPages),
    [pagination.currentPage, pagination.totalPages]
  );

  const closeConfirmation = () => {
    if (!saving.current) setConfirmation(null);
  };

  const onSaveStatus = async () => {
    if (saving.current || !confirmation) return;
    const { order, action } = confirmation;
    const current = filteredOrders.find(
      (item) => item.orderId === order.orderId
    );
    if (
      !current ||
      current.totalPrice !== order.totalPrice ||
      roomServiceStatus(current).action !== action
    ) {
      setActionError('주문 상태가 변경되었습니다. 다시 확인해 주세요.');
      closeConfirmation();
      return;
    }

    saving.current = true;
    setSavingOrderId(order.orderId);
    try {
      await adminApi.updateRoomServiceOrderStatus(order.orderId, {
        orderSt: action,
      });
      setNotice(`주문 #${order.orderId} 상태가 변경되었습니다.`);
    } catch (e) {
      setActionError(e?.message || '주문 상태 변경에 실패했습니다.');
    } finally {
      setConfirmation(null);
      await refetch();
      saving.current = false;
      setSavingOrderId(null);
    }
  };

  return (
    <section className={styles.wrap}>
      <div className={styles.topRow}>
        <div className={styles.titleArea}>
          <h2 className={styles.title}>룸서비스 주문내역</h2>
          <p className={styles.sub}>
            총 <strong>{pagination.totalElements}</strong>건
          </p>
        </div>

        <div className={styles.actions}>
          {orderId !== null ? (
            <button
              type="button"
              className={styles.btn}
              disabled={Boolean(savingOrderId)}
              onClick={() => {
                const next = new URLSearchParams(searchParams);
                next.delete('orderId');
                setSearchParams(next);
                setActionError('');
                setNotice('');
              }}
            >
              전체 주문 보기
            </button>
          ) : (
            <select
              aria-label="페이지 크기"
              className={styles.select}
              value={size}
              onChange={(e) => {
                setSize(Number(e.target.value));
                setActionError('');
                setNotice('');
              }}
            >
              {[10, 20, 30, 50].map((optionSize) => (
                <option key={optionSize} value={optionSize}>
                  {optionSize}개씩
                </option>
              ))}
            </select>
          )}

          <button
            type="button"
            className={`${styles.btn} ${styles.btnPrimary}`}
            onClick={refetch}
            disabled={loading || Boolean(savingOrderId)}
          >
            {loading ? '불러오는 중...' : '새로고침'}
          </button>
        </div>
      </div>

      {orderId === null && (
        <div className={styles.filterRow}>
          <label className={styles.filterItem}>
            <span className={styles.filterLabel}>상태</span>
            <select
              className={styles.select}
              value={statusFilter}
              onChange={(e) => setStatusFilter(e.target.value)}
            >
              <option value="all">전체</option>
              {Object.entries(STATUS_LABELS).map(([value, label]) => (
                <option key={value} value={value}>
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
              placeholder="주문번호 / 사용자ID / 객실 / 메모"
              onChange={(e) => setKeyword(e.target.value)}
            />
          </label>

          <button
            type="button"
            className={styles.btn}
            onClick={() => {
              setStatusFilter('all');
              setKeyword('');
            }}
          >
            필터 초기화
          </button>
        </div>
      )}

      <div className={styles.statusRow} aria-live="polite">
        {loading ? '주문 데이터를 불러오는 중...' : notice}
      </div>

      {error ? (
        <div role="alert" className={styles.errorBox}>
          {error}
        </div>
      ) : null}
      {actionError ? (
        <div role="alert" className={styles.errorBox}>
          {actionError}
        </div>
      ) : null}

      {!error &&
        (!loading && filteredOrders.length === 0 ? (
          <div className={styles.empty}>현재 조건에 맞는 주문이 없습니다.</div>
        ) : (
          <div className={styles.tableWrap}>
            <table className={styles.table}>
              <thead>
                <tr>
                  <th>주문</th>
                  <th>사용자 / 객실</th>
                  <th>금액</th>
                  <th>상태</th>
                  <th>요청일시</th>
                  <th>메모</th>
                </tr>
              </thead>
              <tbody>
                {filteredOrders.map((order) => {
                  const { status, action } = roomServiceStatus(order);
                  return (
                    <tr key={order.orderId}>
                      <td>
                        <strong>#{order.orderId}</strong>
                        <div className={styles.subCell}>
                          연결 주문 #{order.parentOrderId ?? '-'}
                        </div>
                      </td>
                      <td>
                        <div>{order.userId || '-'}</div>
                        <div className={styles.subCell}>
                          {order.buildingNm || '건물 미확인'} /{' '}
                          {order.roomNo ?? '-'} 호실
                        </div>
                      </td>
                      <td>
                        <div>{formatMoney(order.totalPrice)}</div>
                        <div className={styles.subCell}>
                          결제수단:{' '}
                          {formatPaymentProvider(order.paymentProvider)}
                        </div>
                      </td>
                      <td>
                        <div className={styles.statusCell}>
                          <StatusBadge status={status} />
                          {action && (
                            <button
                              type="button"
                              className={styles.btn}
                              onClick={() => {
                                setActionError('');
                                setNotice('');
                                setConfirmation({ order, action });
                              }}
                              disabled={loading || Boolean(savingOrderId)}
                            >
                              {action === 'cancelled'
                                ? '주문 취소'
                                : '배송 완료 처리'}
                            </button>
                          )}
                        </div>
                      </td>
                      <td>{formatDateTime(order.createdAt)}</td>
                      <td>{order.roomServiceDesc || '-'}</td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        ))}

      {confirmation && (
        <Modal
          open
          onClose={closeConfirmation}
          size="sm"
          title={
            confirmation.action === 'cancelled'
              ? '주문을 취소하시겠어요?'
              : '배송을 완료하셨나요?'
          }
        >
          <p>
            주문 #{confirmation.order.orderId} ·{' '}
            {formatMoney(confirmation.order.totalPrice)}
          </p>
          <div className={styles.actions}>
            <button
              type="button"
              className={styles.btn}
              disabled={Boolean(savingOrderId)}
              onClick={closeConfirmation}
            >
              돌아가기
            </button>
            <button
              type="button"
              className={`${styles.btn} ${styles.btnPrimary}`}
              disabled={loading || Boolean(savingOrderId)}
              onClick={onSaveStatus}
            >
              {savingOrderId
                ? '저장 중...'
                : confirmation.action === 'cancelled'
                  ? '취소 확정'
                  : '배송 완료 확정'}
            </button>
          </div>
        </Modal>
      )}

      {orderId === null && pagination.totalPages > 1 && (
        <div className={styles.pagination}>
          <button
            type="button"
            className={styles.pageBtn}
            onClick={() => goToPage(Math.max(1, pagination.currentPage - 1))}
            disabled={pagination.currentPage <= 1 || loading}
          >
            {'<'}
          </button>

          {pages.map((page) => (
            <button
              key={page}
              type="button"
              className={`${styles.pageBtn} ${page === pagination.currentPage ? styles.pageBtnActive : ''}`}
              onClick={() => goToPage(page)}
              disabled={loading}
            >
              {page}
            </button>
          ))}

          <button
            type="button"
            className={styles.pageBtn}
            onClick={() =>
              goToPage(
                Math.min(pagination.totalPages, pagination.currentPage + 1)
              )
            }
            disabled={
              pagination.currentPage >= pagination.totalPages || loading
            }
          >
            {'>'}
          </button>
        </div>
      )}
    </section>
  );
}
