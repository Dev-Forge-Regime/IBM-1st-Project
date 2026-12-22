import { newRequestId } from '../../../shared/utils/requestId';
import { formatMoney } from '../../../shared/utils/formatMoney';

const MAX_ORDER_AMOUNT = 2_147_483_647;

function whole(value) {
  if (typeof value === 'string' && /^\d+(?:\.0+)?$/.test(value))
    value = Number(value);
  return Number.isSafeInteger(value) && value >= 0 ? value : null;
}

export function checkCart(cart, buildingId) {
  const total = whole(cart?.totalAmount);
  if (!cart?.items?.length)
    return { total, problem: '장바구니가 비어 있습니다.' };
  const invalid =
    '상품별 금액과 합계를 확인할 수 없습니다. 장바구니를 다시 조회해 주세요.';
  let sum = 0;
  for (const item of cart.items) {
    if (
      item.buildingId != null &&
      buildingId != null &&
      item.buildingId !== buildingId
    ) {
      return {
        total,
        problem:
          '배달 건물과 상품의 건물이 다릅니다. 장바구니를 확인해 주세요.',
      };
    }
    const price = whole(item.orderPrice);
    const quantity = whole(item.orderQuantity);
    if (price == null || !quantity || !whole(item.prodId))
      return { total, problem: invalid };
    const amount = price * quantity;
    if (item.lineTotal != null && whole(item.lineTotal) !== amount)
      return { total, problem: invalid };
    sum += amount;
  }
  if (total == null || total !== sum) return { total, problem: invalid };
  if (!total)
    return {
      total,
      problem: '결제 금액이 0원입니다. 장바구니를 확인해 주세요.',
    };
  if (total > MAX_ORDER_AMOUNT) {
    return {
      total,
      problem: `한 번에 주문할 수 있는 금액은 최대 ${formatMoney(MAX_ORDER_AMOUNT)}입니다. 상품 수량을 줄여 나누어 주문해 주세요.`,
    };
  }
  return { total, problem: '' };
}

// Retain just the opaque key and method across a reload. The server compares
// the confirmed lines, amount and delivery details before replaying an order.
export function orderAttempt(userId, method, fallback) {
  const scope = userId ? `room-service-order:${userId}` : null;
  if (scope) {
    try {
      const saved = JSON.parse(sessionStorage.getItem(scope));
      if (/^[a-f0-9]{32}$/.test(saved?.key)) return { ...saved, scope };
    } catch {
      /* A restricted tab can still retry on the mounted page. */
    }
  }
  if (fallback?.scope === scope) return fallback;
  const entry = { key: newRequestId(), method };
  if (scope) {
    try {
      sessionStorage.setItem(scope, JSON.stringify(entry));
    } catch {
      /* Use the in-memory request when storage is unavailable. */
    }
  }
  return { ...entry, scope };
}

export function forgetOrderAttempt(attempt) {
  if (!attempt?.scope) return;
  try {
    if (
      JSON.parse(sessionStorage.getItem(attempt.scope))?.key === attempt.key
    ) {
      sessionStorage.removeItem(attempt.scope);
    }
  } catch {
    /* Never interrupt a completed order because storage is unavailable. */
  }
}

export const ORDER_STATUS = {
  payment_pending: {
    text: '결제 확인 중',
    color: '#7c5d18',
    bg: 'rgba(197,138,58,0.1)',
  },
  ordered: { text: '결제 대기', color: '#c58a3a', bg: 'rgba(197,138,58,0.1)' },
  paid: { text: '결제 완료', color: '#2e7d32', bg: 'rgba(46,125,50,0.1)' },
  ended: { text: '완료', color: '#888', bg: 'rgba(0,0,0,0.06)' },
  failed: { text: '결제 실패', color: '#c0392b', bg: 'rgba(231,76,60,0.1)' },
  cancelled: { text: '취소됨', color: '#c0392b', bg: 'rgba(192,57,43,0.1)' },
};

// During approval the parent can remain ordered, with no paymentId yet.
export function checkoutStatus(order) {
  if (order?.orderSt !== 'ordered') return order?.orderSt;
  const state = String(order.paymentSt ?? '')
    .trim()
    .toLowerCase();
  const payments = state
    ? [state]
    : (order.roomServiceOrders ?? []).map((service) =>
        String(service.paymentSt ?? '')
          .trim()
          .toLowerCase()
      );
  if (payments.some((state) => state === 'pending' || state === 'disputed'))
    return 'payment_pending';
  if (order.paymentId != null || payments.includes('paid')) return 'paid';
  return 'ordered';
}
