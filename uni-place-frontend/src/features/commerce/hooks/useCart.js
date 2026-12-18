import { useCallback, useEffect, useRef, useState } from 'react';
import { commerceApi } from '../api/commerceApi';

function checkedCart(cart) {
  if (
    typeof cart?.cartRevision !== 'string' ||
    !cart.cartRevision ||
    !Array.isArray(cart.items)
  ) {
    throw new Error('장바구니 정보를 확인할 수 없습니다. 다시 조회해 주세요.');
  }
  return cart;
}

export function useCart() {
  const [cart, setCart] = useState(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState(null);
  const [actionLoading, setActionLoading] = useState(false);
  const latest = useRef(null);
  const writing = useRef(false);

  const fetchCart = useCallback(async () => {
    const request = Symbol();
    latest.current = request;
    setLoading(true);
    setError(null);
    try {
      const data = checkedCart(await commerceApi.getCart());
      if (request === latest.current) setCart(data);
    } catch (err) {
      if (request !== latest.current) return;
      setError(err?.message || '장바구니를 불러오는 데 실패했습니다.');
      setCart(null);
    } finally {
      if (request === latest.current) setLoading(false);
    }
  }, []);

  useEffect(() => {
    fetchCart();
    return () => {
      latest.current = null;
    };
  }, [fetchCart]);

  const revision = cart?.cartRevision;
  const runAction = useCallback(
    async (action, clearing = false) => {
      if (writing.current || loading || !revision) {
        throw new Error(
          '장바구니를 확인하고 있습니다. 잠시 후 다시 시도해 주세요.'
        );
      }
      writing.current = true;
      setActionLoading(true);
      const request = Symbol();
      latest.current = request;
      try {
        const result = await action(revision);
        if (request === latest.current)
          setCart(clearing ? null : checkedCart(result));
      } catch (err) {
        // A lost response can still mean the change was committed. Never retry a delta.
        if (
          request === latest.current &&
          (err.errorCode === 'CART_CHANGED' || !err.status || err.status >= 500)
        ) {
          await fetchCart();
        }
        throw err;
      } finally {
        writing.current = false;
        setActionLoading(false);
      }
    },
    [fetchCart, loading, revision]
  );

  const addItems = useCallback(
    (body) =>
      runAction((expectedRevision) =>
        commerceApi.addCartItems({ ...body, expectedRevision })
      ),
    [runAction]
  );

  const updateItem = useCallback(
    (cartItemId, { quantity }) =>
      runAction((expectedRevision) =>
        commerceApi.updateCartItem(cartItemId, { quantity, expectedRevision })
      ),
    [runAction]
  );

  const removeItem = useCallback(
    (cartItemId) =>
      runAction((revision) => commerceApi.removeCartItem(cartItemId, revision)),
    [runAction]
  );

  const clear = useCallback(
    () => runAction((revision) => commerceApi.clearCart(revision), true),
    [runAction]
  );

  return {
    cart,
    loading,
    error,
    actionLoading,
    addItems,
    updateItem,
    removeItem,
    clear,
    refetch: fetchCart,
  };
}
