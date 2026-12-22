// features/commerce/hooks/useOrders.js
// 주문 목록 조회 + 상세 조회 + 생성 + 취소
// 인증 필요 (로그인 상태에서만 호출)
//
// [목록 사용 예시]
// const { orders, loading, error, refetch } = useOrders();
//
// [상세 사용 예시]
// const { order, loading, error, cancel, refetch } = useOrder(orderId);
//
// [주문 생성]
// const { createOrder, loading, error } = useOrderCreate();
// await createOrder({ ... });

import { useCallback, useEffect, useRef, useState } from 'react';
import { toKoreanMessage } from '../../../app/http/errorMapper';
import { commerceApi } from '../api/commerceApi';

// ─── 내 주문 목록 훅 ──────────────────────────────────────────────────────────
// GET /orders/me
export function useOrders(refreshKey) {
  const [orders, setOrders] = useState([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState(null);
  const active = useRef(null);

  const fetchOrders = useCallback(async () => {
    const request = {};
    active.current = request;
    setLoading(true);
    setError(null);
    try {
      const data = await commerceApi.getMyOrders();
      if (active.current !== request) return;
      if (!Array.isArray(data))
        throw new Error('주문 목록을 확인할 수 없습니다.');
      setOrders(data);
    } catch (err) {
      if (active.current !== request) return;
      setError(toKoreanMessage(err, '주문 목록을 불러오는 데 실패했습니다.'));
      setOrders([]);
    } finally {
      if (active.current === request) setLoading(false);
    }
  }, []);

  useEffect(() => {
    fetchOrders();
    return () => {
      active.current = null;
    };
  }, [fetchOrders, refreshKey]);

  return {
    orders, // OrderResponse[]
    loading,
    error,
    refetch: fetchOrders,
  };
}

// ─── 주문 상세 훅 ─────────────────────────────────────────────────────────────
// GET /orders/{orderId}
// PATCH /orders/{orderId}/cancel
/**
 * @param {number | null} orderId - null이면 호출 안 함
 */
export function useOrder(orderId) {
  const [order, setOrder] = useState(null);
  const [action, setAction] = useState('read');
  const [error, setError] = useState(null);
  const [cancelError, setCancelError] = useState(null);
  const active = useRef(null);

  const fetchOrder = useCallback(
    async (denial = null) => {
      const request = {};
      active.current = request;
      setAction('read');
      setError(null);
      setCancelError(denial);
      try {
        if (!Number.isSafeInteger(orderId) || orderId <= 0) {
          throw new Error('주문 번호를 확인해 주세요.');
        }
        const data = await commerceApi.getOrder(orderId);
        if (active.current !== request) return;
        if (data?.orderId !== orderId)
          throw new Error('주문 정보를 확인할 수 없습니다.');
        setOrder(data);
      } catch (err) {
        if (active.current !== request) return;
        setError(toKoreanMessage(err, '주문 정보를 불러오는 데 실패했습니다.'));
        setOrder(null);
      } finally {
        if (active.current === request) {
          active.current = null;
          setAction(null);
        }
      }
    },
    [orderId]
  );

  useEffect(() => {
    fetchOrder();
    return () => {
      active.current = null;
    };
  }, [fetchOrder]);

  // ─── 주문 취소 ───────────────────────────────────────────────────────────
  const cancel = useCallback(async () => {
    if (active.current || order?.orderId !== orderId) return;
    const request = {};
    active.current = request;
    setAction('cancel');
    setCancelError(null);
    try {
      const updated = await commerceApi.cancelOrder(orderId);
      if (active.current !== request) return;
      if (updated?.orderId !== orderId)
        throw new Error('주문 취소 결과를 확인해 주세요.');
      setOrder(updated);
      return updated;
    } catch (err) {
      if (active.current !== request) return;
      // A rejected cancellation can mean the provider has already approved.
      void fetchOrder(toKoreanMessage(err, '주문 취소에 실패했습니다.'));
    } finally {
      if (active.current === request) {
        active.current = null;
        setAction(null);
      }
    }
  }, [order, orderId, fetchOrder]);

  const refetch = useCallback(() => {
    if (!active.current) return fetchOrder();
  }, [fetchOrder]);

  return {
    order, // OrderResponse | null
    loading: action === 'read',
    error,
    cancelLoading: action === 'cancel',
    cancelError, // 취소 에러
    cancel, // cancel() — 주문 취소 실행
    refetch,
  };
}

// ─── 주문 생성 훅 ─────────────────────────────────────────────────────────────
// POST /orders
export function useOrderCreate() {
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState(null);

  // OrderCreateRequest 필드는 백엔드 확인 후 채울 것
  const createOrder = useCallback(async (body) => {
    setLoading(true);
    setError(null);
    try {
      const data = await commerceApi.createOrder(body);
      return data; // OrderResponse 반환
    } catch (err) {
      setError(err?.message || '주문 생성에 실패했습니다.');
      throw err;
    } finally {
      setLoading(false);
    }
  }, []);

  return {
    createOrder, // createOrder(body) → OrderResponse
    loading,
    error,
  };
}
