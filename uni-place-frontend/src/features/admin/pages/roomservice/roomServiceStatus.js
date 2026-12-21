export const STATUS_LABELS = {
  requested: '요청됨',
  ready: '결제 대기',
  payment_pending: '결제 확인 중',
  paid: '결제완료',
  delivered: '배송완료',
  cancelled: '취소됨',
  failed: '결제 실패',
  unknown: '상태 확인 필요',
};

const normalized = (value) =>
  String(value ?? '')
    .trim()
    .toLowerCase();

export function roomServiceStatus(order) {
  const status = normalized(order.orderSt);
  const parent = normalized(order.parentOrderSt);
  const payment = normalized(order.paymentSt);

  if (['cancelled', 'delivered', 'failed'].includes(status)) return { status };
  if (['cancelled', 'failed'].includes(parent)) return { status: parent };
  if (['pending', 'disputed'].includes(payment))
    return { status: 'payment_pending' };

  if (
    parent === 'paid' &&
    payment === 'paid' &&
    ['requested', 'paid'].includes(status)
  ) {
    return { status: 'paid', action: 'delivered' };
  }
  if (status === 'requested' && parent === 'ordered') {
    if (!payment || payment === 'ready') {
      return { status: payment || 'requested', action: 'cancelled' };
    }
    if (payment === 'failed' || payment === 'cancelled') {
      return { status: 'failed', action: 'cancelled' };
    }
  }
  return { status: 'unknown' };
}
