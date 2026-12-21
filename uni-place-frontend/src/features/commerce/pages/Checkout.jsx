import React, { useEffect, useRef, useState } from 'react';
import { useNavigate, useLocation } from 'react-router-dom';
import Header from '../../../app/layouts/components/Header';
import { useCart } from '../hooks/useCart';
import { commerceApi } from '../api/commerceApi';
import { useOrderCreate } from '../hooks/useOrders';
import { useTenantContract } from '../hooks/useTenantContract';
import { authApi } from '../../user/api/authApi';
import { api } from '../../../app/http/axiosInstance';
import {
  checkCart,
  checkoutStatus,
  forgetOrderAttempt,
  orderAttempt,
} from '../utils/checkout';
import { formatMoney } from '../../../shared/utils/formatMoney';
import ConfirmModal from './components/ConfirmModal';
import styles from './Checkout.module.css';
import layoutStyles from '../../user/pages/MemberInfo.module.css';
import Modal from '../../../shared/components/Modal/Modal';
import PaymentOptionPanel from '../../payment/components/PaymentOptionPanel';
import TourReservationCreate from '../../reservation/pages/TourReservationCreate';
import TourReservationList from '../../reservation/pages/TourReservationList';

const ORDER_SERVICE_GOODS_ID = 1;
const PAY_METHOD_DISPLAY_NAME = {
  kakao: '카카오페이',
  toss: '토스페이',
  naver: '네이버페이',
};
const PAYMENT_OPTIONS = [
  {
    id: 'card',
    label: '카드결제',
    description: '준비 중',
    icon: '💳',
    tone: 'card',
    available: false,
  },
  {
    id: 'kakao',
    label: '카카오페이',
    description: '카카오페이 결제창으로 이동',
    icon: '🟡',
    tone: 'kakao',
    available: true,
  },
  {
    id: 'toss',
    label: '토스페이',
    description: '토스페이 결제창으로 이동',
    icon: '🔵',
    tone: 'toss',
    available: true,
  },
  {
    id: 'naver',
    label: '네이버페이',
    description: '네이버페이 결제창으로 이동',
    icon: '🟢',
    tone: 'naver',
    available: true,
  },
];

async function prepareEasyPay(orderId, provider) {
  try {
    const res = await api.post('/payments/prepare', {
      serviceGoodsId: ORDER_SERVICE_GOODS_ID,
      orderId,
      provider,
    });
    const body = res?.data;
    if (body?.success === false) {
      throw new Error(body.message || '결제 준비에 실패했습니다.');
    }
    return body?.data ?? body;
  } catch (e) {
    const message =
      e?.response?.data?.message ||
      e?.response?.data?.error?.message ||
      e?.message ||
      '결제 준비에 실패했습니다.';
    throw new Error(message);
  }
}

export default function Checkout({
  inlineMode = false,
  onNav,
  buildingId: propBuildingId,
  buildingNm: propBuildingNm,
}) {
  const navigate = useNavigate();
  const location = useLocation();
  const [tourCreateOpen, setTourCreateOpen] = useState(false);
  const [tourListOpen, setTourListOpen] = useState(false);

  const go = (path, state) => {
    if (inlineMode && onNav) onNav(path, state);
    else navigate(path, state ? { state } : undefined);
  };

  const fallbackBuildingId =
    propBuildingId ?? location.state?.selectedBuildingId ?? null;
  const fallbackBuildingNm =
    propBuildingNm ?? location.state?.selectedBuildingNm ?? '';

  const {
    contracts: tenantContracts,
    loading: tenantLoading,
    error: tenantError,
  } = useTenantContract();

  const { cart, loading: cartLoading, error: cartError, refetch } = useCart();
  const { createOrder } = useOrderCreate();
  const items = cart?.items ?? [];
  const cartBuildingId = items[0]?.buildingId ?? null;
  const selectedBuildingId =
    fallbackBuildingId ??
    cartBuildingId ??
    tenantContracts[0]?.buildingId ??
    null;
  const { total, problem } = checkCart(cart, selectedBuildingId);
  const amountText = formatMoney(total, 'KRW', '금액 미확인');
  const selectedBuildingNm =
    fallbackBuildingNm ||
    tenantContracts.find((c) => c?.buildingId === selectedBuildingId)
      ?.buildingNm ||
    '';
  const roomContracts = tenantContracts.filter(
    (c) => c?.buildingId === selectedBuildingId && c?.roomId != null
  );
  const [selectedRoomId, setSelectedRoomId] = useState(null);
  const selectedRoomContract = roomContracts.find(
    (c) => c.roomId === selectedRoomId
  );

  const [form, setForm] = useState({
    name: '',
    phone: '',
    roomNo: '',
    desc: '',
  });
  const [payMethod, setPayMethod] = useState(null);
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState('');
  const [methodModalOpen, setMethodModalOpen] = useState(false);
  const [methodModalError, setMethodModalError] = useState('');
  const [confirmModal, setConfirmModal] = useState(false);
  const [recovery, setRecovery] = useState(null);
  const attempt = useRef(null);
  const submittingRef = useRef(false);
  const blocked =
    submitting ||
    cartLoading ||
    !!cartError ||
    !!problem ||
    (recovery && !recovery.retryable);

  useEffect(() => {
    authApi
      .me()
      .then((me) =>
        setForm((prev) => ({
          ...prev,
          name: prev.name || me?.userNm || '',
          phone: prev.phone || me?.userTel || '',
        }))
      )
      .catch(() => {});
  }, []);

  useEffect(() => {
    setSelectedRoomId((prev) => {
      if (prev && roomContracts.some((c) => c.roomId === prev)) return prev;
      return roomContracts[0]?.roomId ?? null;
    });
  }, [roomContracts]);

  useEffect(() => {
    if (!selectedRoomContract?.roomNo) return;
    setForm((prev) => ({
      ...prev,
      roomNo: String(selectedRoomContract.roomNo),
    }));
  }, [selectedRoomContract?.roomNo]);

  const onChange = (e) => {
    const { name, value } = e.target;
    setForm((prev) => ({ ...prev, [name]: value }));
  };

  const handleRoomSelect = (e) => {
    const nextRoomId = e.target.value ? Number(e.target.value) : null;
    setSelectedRoomId(nextRoomId);
    const matched = roomContracts.find((c) => c.roomId === nextRoomId);
    setForm((prev) => ({
      ...prev,
      roomNo: matched?.roomNo ? String(matched.roomNo) : '',
    }));
  };

  const description = `[${form.roomNo}호] ${form.name.trim()} / ${form.phone.trim()}${form.desc.trim() ? ` / ${form.desc.trim()}` : ''}`;
  const validate = ({ requirePayMethod = true } = {}) => {
    if (cartError || problem) return cartError || problem;
    if (tenantLoading) return '입주 계약 정보를 확인 중입니다.';
    if (!tenantContracts.length) {
      return (
        tenantError || '현재 입주 중인 계약이 없어 룸서비스 주문이 불가합니다.'
      );
    }
    if (!selectedBuildingId) {
      return '빌딩 정보를 확인하지 못했습니다.';
    }
    if (!selectedRoomId || !selectedRoomContract) {
      return '계약된 호실을 선택해주세요.';
    }
    if (!form.roomNo.trim()) {
      return '호실 정보를 확인하지 못했습니다.';
    }
    if (!form.name.trim()) {
      return '이름을 입력해주세요.';
    }
    if (!form.phone.trim()) {
      return '전화번호를 입력해주세요.';
    }
    if (description.length > 200) {
      return '호실, 이름, 전화번호와 요청사항을 합쳐 200자 이내로 입력해 주세요.';
    }
    if (
      requirePayMethod &&
      !PAYMENT_OPTIONS.some(
        (option) => option.id === payMethod && option.available
      )
    ) {
      return '결제 수단을 선택해주세요.';
    }
    return null;
  };

  const handleClickPay = () => {
    setError('');
    const err = validate({ requirePayMethod: false });
    if (err) {
      setError(err);
      return;
    }
    setMethodModalError('');
    setMethodModalOpen(true);
  };

  const selectedPayMethodName =
    PAY_METHOD_DISPLAY_NAME[payMethod] || '결제수단';
  const selectedPayLabel = payMethod ? selectedPayMethodName : '선택 안됨';

  const resetAttempt = () => {
    forgetOrderAttempt(attempt.current);
    attempt.current = null;
    setRecovery(null);
    setError('');
  };

  const handleConfirmPay = async () => {
    if (submittingRef.current || blocked) return;
    const validationError = validate();
    if (validationError) {
      setError(validationError);
      return;
    }
    submittingRef.current = true;
    setSubmitting(true);
    setRecovery(null);
    setError('');
    let order;
    try {
      const entry = orderAttempt(cart.userId, payMethod, attempt.current);
      attempt.current = entry;
      if (entry.method !== payMethod) {
        setRecovery({});
        setError(
          '이전에 요청한 결제 수단과 다릅니다. 주문 내역을 먼저 확인해 주세요.'
        );
        return;
      }
      const orderItems = items.map((item) => ({
        prodId: item.prodId,
        orderQuantity: item.orderQuantity,
      }));

      order = await createOrder({
        buildingId: selectedBuildingId,
        roomId: selectedRoomId,
        items: orderItems,
        roomServiceDesc: description,
        expectedTotalPrice: total,
        expectedCartRevision: cart.cartRevision,
        idempotencyKey: entry.key,
      });
      if (!Number.isInteger(order?.orderId) || order.orderId <= 0) {
        throw new Error(
          '주문 결과를 확인할 수 없습니다. 같은 내용으로 다시 시도해 주세요.'
        );
      }
      const status = checkoutStatus(order);
      if (status !== 'ordered' || Number(order.totalPrice) !== total) {
        setRecovery({
          orderId: order.orderId,
          awaitingApproval: status === 'payment_pending',
        });
        setError(
          status === 'payment_pending'
            ? '이전 주문의 결제를 확인 중입니다. 주문 내역을 확인해 주세요.'
            : ['cancelled', 'failed'].includes(status)
              ? '이전 주문이 취소되었거나 결제에 실패했습니다. 주문 내역을 확인해 주세요.'
              : '이전 주문의 금액 또는 상태가 변경되었습니다. 주문 내역을 확인해 주세요.'
        );
        return;
      }
      const pay = await prepareEasyPay(order.orderId, payMethod.toUpperCase());
      const url =
        pay?.redirectPcUrl || pay?.redirectMobileUrl || pay?.redirectAppUrl;
      if (!url)
        throw new Error('선택한 결제수단의 결제 URL을 받지 못했습니다.');
      // The payment belongs to the confirmed order. A later cart edit belongs
      // to the next checkout and must never trigger an unconditional clear.
      let changed = false;
      try {
        await commerceApi.clearCart(cart.cartRevision);
      } catch (err) {
        if (err.errorCode !== 'CART_CHANGED') throw err;
        changed = true;
      }
      resetAttempt();
      setRecovery({ orderId: order.orderId, awaitingApproval: true });
      if (changed) {
        setError(
          '주문 후 변경된 장바구니를 그대로 두고 결제창으로 이동합니다.'
        );
      }
      try {
        sessionStorage.setItem('pending_kakao_order_id', String(order.orderId));
        if (pay.paymentId) {
          sessionStorage.setItem(
            'pending_kakao_payment_id',
            String(pay.paymentId)
          );
        }
      } catch {
        /* Still open the payment page when storage is unavailable. */
      }
      if (document.body) {
        document.body.style.transform = '';
        document.body.style.transformOrigin = '';
        document.body.style.zoom = '';
      }
      if (document.documentElement) document.documentElement.style.zoom = '';
      window.location.href = url;
    } catch (e) {
      if (e.errorCode === 'CART_CHANGED' && !order) {
        resetAttempt();
        setError(
          '장바구니가 변경되었습니다. 최신 상품과 수량을 확인하고 다시 주문해 주세요.'
        );
        await refetch();
      } else if (
        e.errorCode === 'ORDER_SELECTION_CHANGED' ||
        e.errorCode === 'PAYMENT_AMOUNT_TOO_LARGE'
      ) {
        resetAttempt();
        setError(
          '상품 금액이 변경되었습니다. 최신 금액을 확인하고 다시 주문해 주세요.'
        );
        await refetch();
      } else if (e.errorCode === 'ORDER_REQUEST_CONFLICT') {
        setRecovery({});
        setError(
          '이전 요청과 겹치거나 주문 내용이 변경되었습니다. 기존 주문 내역을 먼저 확인해 주세요.'
        );
      } else if (order?.orderId) {
        setRecovery({ orderId: order.orderId, retryable: true });
        setError(
          `주문 #${order.orderId} · ${e.message || '결제 중 오류가 발생했습니다.'} 같은 내용으로 다시 시도하거나 주문 상세에서 상태를 확인해 주세요.`
        );
      } else {
        setError(e.message || '결제 중 오류가 발생했습니다.');
      }
    } finally {
      submittingRef.current = false;
      setSubmitting(false);
    }
  };

  const inner = (
    <div>
      <div className={styles.header}>
        <button
          className={styles.backBtn}
          onClick={() =>
            go('/commerce/cart', { selectedBuildingId, selectedBuildingNm })
          }
        >
          ← 장바구니
        </button>
        <h1 className={styles.title}>주문 정보 입력</h1>
        <div style={{ width: 88 }} />
      </div>

      <div className={styles.body}>
        <section className={styles.section}>
          <h2 className={styles.sectionTitle}>
            <span>🧾</span> 주문 상품
          </h2>
          <div className={styles.orderBox}>
            {items.map((item) => (
              <div key={item.cartItemId} className={styles.orderItem}>
                <span className={styles.oiName}>{item.prodNm}</span>
                <span className={styles.oiQty}>× {item.orderQuantity}</span>
                <span className={styles.oiAmt}>
                  {formatMoney(item.lineTotal, 'KRW', '금액 미확인')}
                </span>
              </div>
            ))}
            <div className={styles.orderTotalRow}>
              <span className={styles.oTotalLabel}>합계</span>
              <span className={styles.oTotalAmt}>{amountText}</span>
            </div>
          </div>
        </section>

        <section className={styles.section}>
          <h2 className={styles.sectionTitle}>
            <span>🚚</span> 배달 정보
          </h2>
          <div className={styles.formBlock}>
            <div className={styles.fieldRow}>
              <label className={styles.label}>
                배달 빌딩 <span className={styles.req}>*</span>
              </label>
              <div className={styles.buildingDisplay}>
                {selectedBuildingNm ? (
                  <span className={styles.buildingSelected}>
                    🏢 {selectedBuildingNm}
                    <button
                      type="button"
                      className={styles.changeBuildingBtn}
                      onClick={() =>
                        go('/commerce/room-service', {
                          selectedBuildingId,
                          selectedBuildingNm,
                        })
                      }
                      disabled={submitting}
                    >
                      변경
                    </button>
                  </span>
                ) : (
                  <button
                    type="button"
                    className={styles.noBuildingBtn}
                    onClick={() => go('/commerce/room-service')}
                    disabled={submitting}
                  >
                    + 빌딩을 선택해주세요
                  </button>
                )}
              </div>
            </div>

            <div className={styles.fieldRow}>
              <label className={styles.label}>
                방 번호 <span className={styles.req}>*</span>
              </label>
              <div className={styles.inputUnit}>
                <select
                  className={styles.select}
                  value={selectedRoomId ?? ''}
                  onChange={handleRoomSelect}
                  disabled={submitting || roomContracts.length === 0}
                >
                  <option value="">계약된 호실 선택</option>
                  {roomContracts.map((c) => (
                    <option key={c.contractId ?? c.roomId} value={c.roomId}>
                      {c.roomNo}호
                    </option>
                  ))}
                </select>
              </div>
            </div>

            <div className={styles.fieldRow}>
              <label className={styles.label}>
                이름 <span className={styles.req}>*</span>
              </label>
              <input
                className={styles.input}
                name="name"
                value={form.name}
                onChange={onChange}
                placeholder="주문자 이름"
                disabled={submitting}
              />
            </div>

            <div className={styles.fieldRow}>
              <label className={styles.label}>
                전화번호 <span className={styles.req}>*</span>
              </label>
              <input
                className={styles.input}
                name="phone"
                value={form.phone}
                onChange={onChange}
                placeholder="010-0000-0000"
                disabled={submitting}
              />
            </div>

            <div className={styles.fieldRow} style={{ alignItems: 'stretch' }}>
              <label
                className={styles.label}
                style={{ display: 'flex', alignItems: 'center' }}
              >
                기타 요청사항
              </label>
              <textarea
                className={styles.textarea}
                name="desc"
                value={form.desc}
                onChange={onChange}
                placeholder="문 앞에 놓아주세요. (선택)"
                rows={3}
                disabled={submitting}
              />
            </div>
          </div>
        </section>

        <section className={styles.section}>
          <h2 className={styles.sectionTitle}>
            <span>💳</span> 결제 수단
          </h2>
          <div className={styles.payMethods}>
            <button
              className={styles.payCard}
              onClick={() => {
                setMethodModalError('');
                setMethodModalOpen(true);
              }}
              disabled={blocked}
              type="button"
            >
              <span className={styles.payEmoji}>🎛️</span>
              <div className={styles.payText}>
                <span className={styles.payName}>결제 옵션 선택창</span>
                <span className={styles.paySubtitle}>
                  현재 선택: {selectedPayLabel}
                </span>
              </div>
            </button>
          </div>
        </section>

        {!cartLoading && (cartError || problem || error) && (
          <div role="alert" className={styles.errorBox}>
            {cartError || problem || error}
          </div>
        )}
        {recovery && (
          <div className={styles.payMethods}>
            <button
              type="button"
              className={styles.payBtn}
              onClick={() =>
                go(
                  recovery.orderId
                    ? '/commerce/orders/' + recovery.orderId
                    : '/commerce/orders'
                )
              }
            >
              {recovery.orderId ? '주문 상세 확인' : '주문 내역 확인'}
            </button>
            {!recovery.retryable && !recovery.awaitingApproval && (
              <button
                type="button"
                className={styles.payCard}
                onClick={() => {
                  resetAttempt();
                  setPayMethod(null);
                  refetch();
                }}
              >
                새 주문 시작
              </button>
            )}
          </div>
        )}

        <button
          className={`${styles.payBtn} ${payMethod === 'kakao' ? styles.payBtnKakao : ''}`}
          onClick={handleClickPay}
          disabled={blocked || tenantLoading}
          type="button"
        >
          {submitting
            ? '처리 중...'
            : ['kakao', 'toss', 'naver'].includes(payMethod)
              ? `💳 ${amountText} ${selectedPayMethodName}로 결제하기`
              : `${amountText} 결제 수단 선택 후 진행`}
        </button>
      </div>
    </div>
  );

  const modals = (
    <>
      {confirmModal && (
        <ConfirmModal
          title={`${selectedPayMethodName} 결제를 진행할까요?`}
          desc={`${selectedBuildingNm} · ${form.roomNo}호 · ${form.name} · ${amountText}\n${selectedPayMethodName} 결제창으로 이동합니다.`}
          confirmLabel="결제하기"
          cancelLabel="다시 확인"
          danger={false}
          onConfirm={async () => {
            setConfirmModal(false);
            await handleConfirmPay();
          }}
          onCancel={() => setConfirmModal(false)}
        />
      )}

      <Modal
        open={methodModalOpen}
        onClose={() => setMethodModalOpen(false)}
        title="결제 옵션 선택"
        size="md"
      >
        <PaymentOptionPanel
          options={PAYMENT_OPTIONS}
          selectedOption={payMethod}
          amountText={amountText}
          subtitle={`${selectedBuildingNm} · ${form.roomNo || '-'}호 · ${form.name || '-'}`}
          error={methodModalError}
          onSelect={(method) => {
            setPayMethod(method);
            setMethodModalError('');
          }}
          onCancel={() => setMethodModalOpen(false)}
          onConfirm={() => {
            const err = validate({ requirePayMethod: true });
            if (err) {
              setMethodModalError(err);
              return;
            }
            setMethodModalOpen(false);
            setConfirmModal(true);
          }}
          confirmLabel="이 수단으로 계속"
        />
      </Modal>

      <Modal
        open={tourCreateOpen}
        onGoList={() => {
          setTourCreateOpen(false);
          setTourListOpen(true);
        }}
        onClose={() => setTourCreateOpen(false)}
        title="🧭 사전 방문 예약"
        size="lg"
      >
        <TourReservationCreate
          inlineMode
          onSuccess={() => {
            setTourCreateOpen(false);
            setTourListOpen(true);
          }}
          onClose={() => setTourCreateOpen(false)}
        />
      </Modal>

      <Modal
        open={tourListOpen}
        onClose={() => setTourListOpen(false)}
        title="📋 방문 예약 조회"
        size="lg"
      >
        <TourReservationList
          inlineMode
          onGoCreate={() => {
            setTourListOpen(false);
            setTourCreateOpen(true);
          }}
          onClose={() => setTourListOpen(false)}
        />
      </Modal>
    </>
  );

  if (inlineMode) {
    return (
      <>
        {inner}
        {modals}
      </>
    );
  }

  const SIDE_MENUS = [
    { label: '회원정보', path: '/me?tab=me' },
    { label: '마이룸', path: '/me?tab=myroom' },
    { label: '작성 목록', path: '/me?tab=posts' },
    { label: '공용 시설', path: '/me?tab=space' },
    { label: '사전 방문', path: '__TOUR_POPUP__' },
    { label: '룸서비스', path: '/commerce/room-service' },
  ];

  return (
    <div className={layoutStyles.page}>
      <Header />
      <main className={layoutStyles.container}>
        <aside className={layoutStyles.side}>
          <div className={layoutStyles.sideBox}>
            {SIDE_MENUS.map((menu) => (
              <button
                key={menu.label}
                className={layoutStyles.sideItem}
                onClick={() =>
                  menu.path === '__TOUR_POPUP__'
                    ? setTourCreateOpen(true)
                    : navigate(menu.path)
                }
              >
                {menu.label}
              </button>
            ))}
          </div>
        </aside>
        <section className={layoutStyles.content}>{inner}</section>
      </main>
      {modals}
    </div>
  );
}
