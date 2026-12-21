import { useCallback, useEffect, useRef, useState } from 'react';
import { adminApi } from '../api/adminApi';

// ─── 관리자 전체 룸서비스 주문 목록 훅 ───────────────────────────────────────
export function useAdminRoomServiceOrders({
  initialPage = 1, // 1-base
  size = 20,
  sort = 'createdAt',
  orderId = null,
} = {}) {
  const lastRequest = useRef(0);
  const [orders, setOrders] = useState([]);
  const [pagination, setPagination] = useState({
    currentPage: initialPage, // 1-base
    size,
    totalElements: 0,
    totalPages: 0,
  });
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState(null);

  /**
   * @param {number} page — 1-base 페이지 번호
   */
  const fetchOrders = useCallback(
    async (page = initialPage) => {
      const request = ++lastRequest.current;
      setLoading(true);
      setError(null);
      try {
        let data;
        if (orderId === null) {
          data = await adminApi.getAllRoomServiceOrders({
            page: page - 1,
            size,
            sort,
          });
        } else {
          if (
            !Number.isInteger(orderId) ||
            orderId < 1 ||
            orderId > 2147483647
          ) {
            throw new Error('올바르지 않은 주문번호입니다.');
          }
          const order = await adminApi.getRoomServiceOrderById(orderId);
          if (order?.orderId !== orderId)
            throw new Error('해당 주문을 찾을 수 없습니다.');
          data = {
            content: [order],
            totalElements: 1,
            totalPages: 1,
            number: 0,
          };
        }
        if (request !== lastRequest.current) return;
        setOrders(data?.content ?? []);
        setPagination({
          currentPage: (data?.number ?? 0) + 1, // 0-base → 1-base
          size: data?.size ?? size,
          totalElements: data?.totalElements ?? 0,
          totalPages: data?.totalPages ?? 0,
        });
      } catch (err) {
        if (request !== lastRequest.current) return;
        setError(
          err?.message || '룸서비스 주문 목록을 불러오는 데 실패했습니다.'
        );
        setOrders([]);
        setPagination({
          currentPage: page,
          size,
          totalElements: 0,
          totalPages: 0,
        });
      } finally {
        if (request === lastRequest.current) setLoading(false);
      }
    },
    [initialPage, size, sort, orderId]
  );

  useEffect(() => {
    fetchOrders(initialPage);
  }, [fetchOrders, initialPage]);

  /**
   * 특정 페이지로 이동 (1-base)
   * @param {number} page
   */
  const goToPage = useCallback(
    (page) => {
      fetchOrders(page);
    },
    [fetchOrders]
  );

  const refetch = useCallback(
    () => fetchOrders(pagination.currentPage),
    [fetchOrders, pagination.currentPage]
  );

  return {
    orders, // RoomServiceOrderResponse[]
    pagination, // { currentPage(1-base), size, totalElements, totalPages }
    loading,
    error,
    goToPage, // goToPage(page: number) — 1-base
    refetch,
  };
}

// ─── 룸서비스 주문 상태 변경 훅 ──────────────────────────────────────────────
// PATCH /admin/room-services/{id}/status
export function useAdminRoomServiceOrderStatus() {
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState(null);

  /**
   * @param {number} orderId
   * @param {{ orderSt: 'delivered' | 'cancelled' }} body — RoomServiceOrderStatusRequest
   * @returns {Promise<RoomServiceOrderResponse>}
   */
  const updateStatus = useCallback(async (orderId, body) => {
    setLoading(true);
    setError(null);
    try {
      const data = await adminApi.updateRoomServiceOrderStatus(orderId, body);
      return data;
    } catch (err) {
      setError(err?.message || '주문 상태 변경에 실패했습니다.');
      throw err;
    } finally {
      setLoading(false);
    }
  }, []);

  return {
    updateStatus, // updateStatus(orderId, { orderSt }) → RoomServiceOrderResponse
    loading,
    error,
  };
}
