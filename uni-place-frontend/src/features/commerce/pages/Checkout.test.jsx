import React from 'react';
import {
  act,
  fireEvent,
  render,
  screen,
  waitFor,
} from '@testing-library/react';
import { Link, MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { api } from '../../../app/http/axiosInstance';
import { authApi } from '../../user/api/authApi';
import { commerceApi } from '../api/commerceApi';
import Cart from './Cart';
import Checkout from './Checkout';
import OrderDetail from './OrderDetail';
import OrderList from './OrderList';

vi.mock('../../../app/layouts/components/Header', () => ({
  default: () => null,
}));
vi.mock('../../reservation/pages/TourReservationCreate', () => ({
  default: () => null,
}));
vi.mock('../../reservation/pages/TourReservationList', () => ({
  default: () => null,
}));
vi.mock('../../../app/http/axiosInstance', () => ({ api: { post: vi.fn() } }));
vi.mock('../../user/api/authApi', () => ({ authApi: { me: vi.fn() } }));
vi.mock('../hooks/useTenantContract', () => ({
  useTenantContract: () => ({
    contracts: [
      {
        contractId: 7,
        roomNo: 101,
        roomId: 3,
        buildingId: 2,
        buildingNm: '테스트',
      },
    ],
  }),
}));
vi.mock('../api/commerceApi', () => ({
  commerceApi: {
    getProducts: vi.fn(),
    getCart: vi.fn(),
    clearCart: vi.fn(),
    createOrder: vi.fn(),
    getOrder: vi.fn(),
    getMyOrders: vi.fn(),
    cancelOrder: vi.fn(),
  },
}));

const go = vi.fn();
const cart = (price = 7300, qty = 1) => ({
  userId: 'resident',
  cartId: 1,
  cartRevision: 'shown-cart',
  totalAmount: price * qty,
  totalQuantity: qty,
  items: [
    {
      prodId: 45,
      cartItemId: 13,
      prodNm: '비누',
      buildingId: 2,
      orderPrice: price,
      orderQuantity: qty,
      lineTotal: price * qty,
    },
  ],
});
const ordered = { orderId: 77, orderSt: 'ordered', totalPrice: 7300 };
function mount(Page = Checkout) {
  return render(
    <MemoryRouter>
      <Page inlineMode buildingId={2} orderId={77} onNav={go} />
    </MemoryRouter>
  );
}

async function pay() {
  await screen.findByDisplayValue('김주문');
  await screen.findByText('비누');
  fireEvent.click(screen.getByText('결제 옵션 선택창'));
  fireEvent.click(screen.getByText('토스페이'));
  fireEvent.click(screen.getByText('이 수단으로 계속'));
  fireEvent.click(screen.getByRole('button', { name: '결제하기' }));
}

beforeEach(() => {
  vi.resetAllMocks();
  commerceApi.getProducts.mockResolvedValue([]);
  commerceApi.getCart.mockResolvedValue(cart());
  commerceApi.createOrder.mockResolvedValue(ordered);
  authApi.me.mockResolvedValue({ userNm: '김주문', userTel: '01012341234' });
  api.post.mockResolvedValue({
    data: { success: true, data: { paymentId: 41, redirectPcUrl: window.location.origin + '/#gateway' } },
  });
});
afterEach(() => {
  sessionStorage.clear();
  window.history.replaceState(null, '', '/');
});

test('the cart and both payment entry points block totals above the gateway range', async () => {
  commerceApi.getCart.mockResolvedValue(cart(1073741824, 2));
  const view = mount(Cart);
  await screen.findByText('비누');
  expect(screen.getByRole('alert')).toHaveTextContent('2,147,483,647원');
  expect(screen.getByText('주문 정보 입력 →')).toBeDisabled();
  view.unmount();
  mount();
  await screen.findByText('비누');
  expect(screen.getByRole('alert')).toHaveTextContent('2,147,483,647원');
  expect(
    screen.getByRole('button', { name: /결제 옵션 선택창/ })
  ).toBeDisabled();
  expect(
    screen.getByRole('button', { name: /결제 수단 선택 후 진행/ })
  ).toBeDisabled();
  expect(commerceApi.createOrder).not.toHaveBeenCalled();
});

test.each([null, 0, 0.5, -100, 7400])(
  'invalid or inconsistent cart total %s cannot open payment',
  async (totalAmount) => {
    commerceApi.getCart.mockResolvedValue({ ...cart(), totalAmount });
    mount();
    await screen.findByText('비누');
    expect(screen.getByRole('alert')).toBeVisible();
    expect(
      screen.getByRole('button', { name: /결제 옵션 선택창/ })
    ).toBeDisabled();
  }
);

test('the exact limit submits one price-confirmed order and opens payment once', async () => {
  commerceApi.getCart.mockResolvedValue(cart(2147483647));
  commerceApi.createOrder.mockResolvedValue({
    ...ordered,
    totalPrice: 2147483647,
  });
  mount();
  await pay();
  await waitFor(() => expect(window.location.hash).toBe('#gateway'));
  expect(commerceApi.createOrder).toHaveBeenCalledExactlyOnceWith({
    buildingId: 2,
    roomId: 3,
    items: [{ prodId: 45, orderQuantity: 1 }],
    roomServiceDesc: '[101호] 김주문 / 01012341234',
    expectedTotalPrice: 2147483647,
    expectedCartRevision: 'shown-cart',
    idempotencyKey: expect.stringMatching(/^[a-f0-9]{32}$/),
  });
  expect(api.post).toHaveBeenCalledExactlyOnceWith('/payments/prepare', {
    orderId: 77,
    serviceGoodsId: 1,
    provider: 'TOSS',
  });
  expect(commerceApi.clearCart).toHaveBeenCalledExactlyOnceWith('shown-cart');
  expect(sessionStorage.getItem('pending_kakao_payment_id')).toBe('41');
});

test('a cart change before order creation requires confirmation of the latest cart', async () => {
  commerceApi.getCart
    .mockResolvedValueOnce(cart())
    .mockResolvedValueOnce({ ...cart(7300, 2), cartRevision: 'updated' });
  commerceApi.createOrder.mockRejectedValueOnce(
    Object.assign(new Error('conflict'), {
      status: 409,
      errorCode: 'CART_CHANGED',
    })
  );
  mount();
  await pay();
  expect(await screen.findByRole('alert')).toHaveTextContent('장바구니가 변경');
  expect(api.post).not.toHaveBeenCalled();
  expect(commerceApi.clearCart).not.toHaveBeenCalled();
  expect(commerceApi.createOrder).toHaveBeenCalledTimes(1);
  commerceApi.createOrder.mockResolvedValue({ ...ordered, totalPrice: 14600 });
  await pay();
  await waitFor(() => expect(window.location.hash).toBe('#gateway'));
  const [first, second] = commerceApi.createOrder.mock.calls;
  expect(first[0].expectedCartRevision).toBe('shown-cart');
  expect(second[0].expectedCartRevision).toBe('updated');
  expect(first[0].idempotencyKey).not.toBe(second[0].idempotencyKey);
  expect(commerceApi.clearCart).toHaveBeenCalledExactlyOnceWith('updated');
});

test('a cart change after payment preparation preserves the cart and opens the gateway once', async () => {
  commerceApi.clearCart.mockRejectedValueOnce(
    Object.assign(new Error('conflict'), {
      status: 409,
      errorCode: 'CART_CHANGED',
    })
  );
  mount();
  await pay();
  await waitFor(() => expect(window.location.hash).toBe('#gateway'));
  expect(commerceApi.clearCart).toHaveBeenCalledExactlyOnceWith('shown-cart');
  expect(commerceApi.createOrder).toHaveBeenCalledTimes(1);
  expect(api.post).toHaveBeenCalledTimes(1);
  expect(screen.getByRole('alert')).toHaveTextContent('변경된 장바구니');
  expect(
    screen.getByRole('button', { name: /결제 옵션 선택창/ })
  ).toBeDisabled();
  expect(sessionStorage.getItem('pending_kakao_payment_id')).toBe('41');
});

test('retrying a lost order response after remount reuses the key without storing contact details', async () => {
  commerceApi.createOrder.mockRejectedValueOnce(new Error('offline'));
  const view = mount();
  await pay();
  await screen.findByRole('alert');
  expect(api.post).not.toHaveBeenCalled();
  expect(commerceApi.clearCart).not.toHaveBeenCalled();
  const first = commerceApi.createOrder.mock.calls[0][0];
  expect(first.idempotencyKey).toMatch(/^[a-f0-9]{32}$/);
  expect(JSON.stringify(sessionStorage)).not.toMatch(/01012341234|김주문/);
  view.unmount();
  mount();
  await pay();
  await waitFor(() => expect(window.location.hash).toBe('#gateway'));
  expect(commerceApi.createOrder).toHaveBeenLastCalledWith(first);
});

test('a lost order response does not share a key with another account', async () => {
  commerceApi.createOrder.mockRejectedValueOnce(new Error('offline'));
  const view = mount();
  await pay();
  await screen.findByRole('alert');
  view.unmount();
  commerceApi.getCart.mockResolvedValue({ ...cart(), userId: 'other' });
  mount();
  await pay();
  await waitFor(() => expect(window.location.hash).toBe('#gateway'));
  const [a, b] = commerceApi.createOrder.mock.calls;
  expect(a[0].idempotencyKey).not.toBe(b[0].idempotencyKey);
});

test('a changed price reloads the cart before a new confirmation', async () => {
  commerceApi.getCart
    .mockResolvedValueOnce(cart())
    .mockResolvedValueOnce(cart(8500));
  commerceApi.createOrder.mockRejectedValueOnce(
    Object.assign(new Error('conflict'), {
      status: 409,
      errorCode: 'ORDER_SELECTION_CHANGED',
    })
  );
  mount();
  await pay();
  await waitFor(() => expect(commerceApi.getCart).toHaveBeenCalledTimes(2));
  expect(screen.getByRole('alert')).toHaveTextContent('금액');
  expect(api.post).not.toHaveBeenCalled();
  expect(commerceApi.clearCart).not.toHaveBeenCalled();
  commerceApi.createOrder.mockResolvedValue({ ...ordered, totalPrice: 8500 });
  await pay();
  await waitFor(() => expect(window.location.hash).toBe('#gateway'));
  expect(commerceApi.createOrder.mock.calls[1][0].expectedTotalPrice).toBe(
    8500
  );
});

test('an explicit refusal followed by a cancelled replay cannot double-charge or empty the cart', async () => {
  commerceApi.createOrder
    .mockResolvedValueOnce(ordered)
    .mockResolvedValueOnce({ ...ordered, orderSt: 'cancelled' });
  api.post.mockRejectedValueOnce({
    response: {
      status: 400,
      data: {
        errorCode: 'PAYMENT_400_3',
        message: '결제 대상 정보가 올바르지 않습니다.',
      },
    },
  });
  mount();
  await pay();
  expect(await screen.findByRole('alert')).toHaveTextContent(
    '결제 대상 정보가 올바르지 않습니다.'
  );
  await pay();
  await waitFor(() =>
    expect(screen.getByRole('alert')).toHaveTextContent('취소')
  );
  expect(commerceApi.createOrder.mock.calls[0][0].idempotencyKey).toBe(
    commerceApi.createOrder.mock.calls[1][0].idempotencyKey
  );
  expect(api.post).toHaveBeenCalledTimes(1);
  expect(commerceApi.clearCart).not.toHaveBeenCalled();
  fireEvent.click(screen.getByText('주문 상세 확인'));
  expect(go).toHaveBeenCalledWith('/commerce/orders/77', undefined);
});

test('a refresh after a denied cancellation replaces outdated actions and shows the reason', async () => {
  commerceApi.getOrder
    .mockResolvedValueOnce(ordered)
    .mockResolvedValue({ ...ordered, orderSt: 'paid' });
  commerceApi.cancelOrder.mockRejectedValue(
    new Error('결제 확인이 필요합니다.')
  );
  mount(OrderDetail);
  fireEvent.click(await screen.findByRole('button', { name: '주문 취소' }));
  fireEvent.click(screen.getAllByRole('button', { name: '주문 취소' }).at(-1));
  expect(await screen.findByRole('alert')).toHaveTextContent(
    '결제 확인이 필요합니다.'
  );
  expect(await screen.findByText('결제 완료')).toBeVisible();
  expect(screen.queryByText('주문 취소')).toBeNull();
  fireEvent.click(screen.getByRole('button', { name: '주문 상태 새로고침' }));
  await waitFor(() => expect(screen.queryByRole('alert')).toBeNull());
  expect(commerceApi.cancelOrder).toHaveBeenCalledTimes(1);
});

test('double clicking the final confirmation only sends one order', async () => {
  let resolve;
  commerceApi.createOrder.mockReturnValueOnce(
    new Promise((done) => {
      resolve = done;
    })
  );
  mount();
  await screen.findByDisplayValue('김주문');
  await screen.findByText('비누');
  fireEvent.click(screen.getByText('결제 옵션 선택창'));
  fireEvent.click(screen.getByText('토스페이'));
  fireEvent.click(screen.getByText('이 수단으로 계속'));
  const button = screen.getByRole('button', { name: '결제하기' });
  fireEvent.click(button);
  fireEvent.click(button);
  await waitFor(() => expect(commerceApi.createOrder).toHaveBeenCalledTimes(1));
  await act(async () => resolve(ordered));
  await waitFor(() => expect(window.location.hash).toBe('#gateway'));
  expect(api.post).toHaveBeenCalledTimes(1);
});

test('unsupported cards cannot bypass payment and create unpaid orders from the brand picker', async () => {
  mount();
  await screen.findByDisplayValue('김주문');
  await screen.findByText('비누');
  fireEvent.click(screen.getByText('결제 옵션 선택창'));
  expect(screen.getByText(/신용·체크카드.*준비 중/)).toBeVisible();
  expect(
    screen.queryByRole('button', {
      name: /카드|국민|무통장입금|계좌이체|휴대폰/,
    })
  ).toBeNull();
  const next = screen.getByRole('button', { name: '이 수단으로 계속' });
  expect(next).toBeDisabled();
  fireEvent.click(next);
  expect(commerceApi.createOrder).not.toHaveBeenCalled();
  expect(commerceApi.clearCart).not.toHaveBeenCalled();
  expect(api.post).not.toHaveBeenCalled();
});

test.each([
  ['카카오페이', 'KAKAO'],
  ['네이버페이', 'NAVER'],
])(
  'the %s option prepares an order with its own gateway',
  async (method, provider) => {
    mount();
    await screen.findByDisplayValue('김주문');
    await screen.findByText('비누');
    fireEvent.click(screen.getByText('결제 옵션 선택창'));
    fireEvent.click(screen.getByText(method));
    fireEvent.click(screen.getByText('이 수단으로 계속'));
    fireEvent.click(screen.getByRole('button', { name: '결제하기' }));
    await waitFor(() => expect(window.location.hash).toBe('#gateway'));
    expect(api.post).toHaveBeenCalledExactlyOnceWith('/payments/prepare', {
      orderId: 77,
      serviceGoodsId: 1,
      provider,
    });
  }
);

test('a replay conflict requires an explicit new order and confirmation', async () => {
  commerceApi.createOrder.mockRejectedValueOnce(
    Object.assign(new Error('conflict'), {
      status: 409,
      errorCode: 'ORDER_REQUEST_CONFLICT',
    })
  );
  mount();
  await pay();
  expect(await screen.findByRole('alert')).toHaveTextContent('이전 요청');
  expect(
    screen.getByRole('button', { name: /결제 옵션 선택창/ })
  ).toBeDisabled();
  expect(api.post).not.toHaveBeenCalled();
  expect(commerceApi.clearCart).not.toHaveBeenCalled();
  fireEvent.click(screen.getByText('새 주문 시작'));
  await waitFor(() =>
    expect(
      screen.getByRole('button', { name: /결제 옵션 선택창/ })
    ).toBeEnabled()
  );
  expect(commerceApi.createOrder).toHaveBeenCalledTimes(1);
  await pay();
  await waitFor(() => expect(window.location.hash).toBe('#gateway'));
  const [one, two] = commerceApi.createOrder.mock.calls;
  expect(one[0].idempotencyKey).not.toBe(two[0].idempotencyKey);
});

test('a server-side price increase above the gateway limit reloads and blocks the new amount', async () => {
  commerceApi.getCart
    .mockResolvedValueOnce(cart())
    .mockResolvedValueOnce(cart(2147483648));
  commerceApi.createOrder.mockRejectedValueOnce(
    Object.assign(new Error('limit'), {
      status: 400,
      errorCode: 'PAYMENT_AMOUNT_TOO_LARGE',
    })
  );
  mount();
  await pay();
  await waitFor(() =>
    expect(screen.getByRole('alert')).toHaveTextContent('2,147,483,647원')
  );
  expect(
    screen.getByRole('button', { name: /결제 옵션 선택창/ })
  ).toBeDisabled();
  expect(api.post).not.toHaveBeenCalled();
  expect(commerceApi.clearCart).not.toHaveBeenCalled();
});

test.each(['paid', 'failed', 'ended'])(
  'a replay of a %s order never opens a payment page',
  async (orderSt) => {
    commerceApi.createOrder.mockResolvedValue({ ...ordered, orderSt });
    mount();
    await pay();
    await screen.findByText('주문 상세 확인');
    expect(
      screen.getByRole('button', { name: /결제 옵션 선택창/ })
    ).toBeDisabled();
    expect(api.post).not.toHaveBeenCalled();
    expect(commerceApi.clearCart).not.toHaveBeenCalled();
  }
);

test('a cart cleanup error offers the existing order and retains the key for the next retry', async () => {
  commerceApi.clearCart.mockRejectedValueOnce(new Error('offline'));
  mount();
  await pay();
  expect(await screen.findByRole('alert')).toHaveTextContent('#77');
  expect(window.location.hash).toBe('');
  fireEvent.click(screen.getByText('주문 상세 확인'));
  expect(go).toHaveBeenCalledWith('/commerce/orders/77', undefined);
  await pay();
  await waitFor(() => expect(window.location.hash).toBe('#gateway'));
  const [one, two] = commerceApi.createOrder.mock.calls;
  expect(one[0].idempotencyKey).toBe(two[0].idempotencyKey);
});

test.each(['pending', 'disputed', 'paid'])(
  'the customer cannot cancel a %s payment',
  async (paymentSt) => {
    commerceApi.getOrder.mockResolvedValue({
      ...ordered,
      roomServiceOrders: [
        { orderId: 52, orderSt: 'requested', roomNo: 101, paymentSt },
      ],
    });
    mount(OrderDetail);
    await screen.findByText('#77');
    expect(screen.queryByText('주문 취소')).toBeNull();
    expect(
      screen.getByText(paymentSt === 'paid' ? '결제 완료' : '결제 확인 중')
    ).toBeVisible();
  }
);

test('an order without delivery rows can be refreshed after an approval or a failed read', async () => {
  commerceApi.getOrder
    .mockResolvedValueOnce({ ...ordered, paymentSt: 'pending' })
    .mockRejectedValueOnce(new Error('주문 조회 실패'))
    .mockResolvedValueOnce({ ...ordered, paymentSt: 'paid' });
  mount(OrderDetail);
  await screen.findByText('#77');
  expect(screen.getByText('결제 확인 중')).toBeVisible();
  expect(screen.queryByText('주문 취소')).toBeNull();
  const refresh = screen.getByRole('button', { name: '주문 상태 새로고침' });
  fireEvent.click(refresh);
  expect(refresh).toBeDisabled();
  expect(await screen.findByRole('alert')).toHaveTextContent('주문 조회 실패');
  fireEvent.click(refresh);
  expect(await screen.findByText('결제 완료')).toBeVisible();
  expect(screen.queryByRole('alert')).toBeNull();
  expect(screen.queryByText('주문 취소')).toBeNull();
  expect(commerceApi.getOrder).toHaveBeenCalledTimes(3);
  expect(commerceApi.cancelOrder).not.toHaveBeenCalled();
  expect(api.post).not.toHaveBeenCalled();
});

function detail(orderId) {
  return (
    <MemoryRouter>
      <OrderDetail inlineMode orderId={orderId} />
    </MemoryRouter>
  );
}

test('a late lookup cannot replace the next order or enable cancellation', async () => {
  const first = Promise.withResolvers();
  commerceApi.getOrder
    .mockReturnValueOnce(first.promise)
    .mockResolvedValueOnce({ ...ordered, orderId: 78, paymentSt: 'disputed' });
  const view = render(detail(77));
  view.rerender(detail(78));
  await screen.findByText('#78');
  await act(async () => first.resolve(ordered));
  expect(screen.queryByText('#77')).toBeNull();
  expect(screen.getByText('결제 확인 중')).toBeVisible();
  expect(screen.queryByText('주문 취소')).toBeNull();
});

test('switching orders closes the previous cancellation confirmation', async () => {
  commerceApi.getOrder
    .mockResolvedValueOnce(ordered)
    .mockResolvedValueOnce({ ...ordered, orderId: 78 });
  const view = render(detail(77));
  fireEvent.click(await screen.findByRole('button', { name: '주문 취소' }));
  expect(screen.getByText('주문을 취소할까요?')).toBeVisible();
  view.rerender(detail(78));
  await screen.findByText('#78');
  expect(screen.queryByText('주문을 취소할까요?')).toBeNull();
  expect(commerceApi.cancelOrder).not.toHaveBeenCalled();
});

test('a late cancellation failure does not refetch or show errors on the next order', async () => {
  const cancellation = Promise.withResolvers();
  commerceApi.getOrder
    .mockResolvedValueOnce(ordered)
    .mockResolvedValueOnce({ ...ordered, orderId: 78, orderSt: 'paid' });
  commerceApi.cancelOrder.mockReturnValueOnce(cancellation.promise);
  const view = render(detail(77));
  fireEvent.click(await screen.findByRole('button', { name: '주문 취소' }));
  fireEvent.click(screen.getAllByRole('button', { name: '주문 취소' }).at(-1));
  view.rerender(detail(78));
  await screen.findByText('#78');
  await act(async () => cancellation.reject(new Error('이전 주문 취소 실패')));
  expect(screen.queryByRole('alert')).toBeNull();
  expect(screen.getByText('결제 완료')).toBeVisible();
  expect(commerceApi.cancelOrder).toHaveBeenCalledExactlyOnceWith(77);
  expect(commerceApi.getOrder).toHaveBeenCalledTimes(2);
});

test('the remaining ready order can be cancelled once after a sibling cancellation', async () => {
  const roomServiceOrders = [
    { orderId: 50, orderSt: 'requested', roomNo: 101, paymentSt: 'ready' },
    { orderId: 51, orderSt: 'cancelled', roomNo: 101, paymentSt: 'ready' },
  ];
  commerceApi.getOrder.mockResolvedValue({ ...ordered, roomServiceOrders });
  let finish;
  commerceApi.cancelOrder.mockReturnValue(
    new Promise((done) => {
      finish = done;
    })
  );
  mount(OrderDetail);
  fireEvent.click(await screen.findByRole('button', { name: '주문 취소' }));
  const confirm = screen.getAllByRole('button', { name: '주문 취소' }).at(-1);
  fireEvent.click(confirm);
  fireEvent.click(confirm);
  await waitFor(() =>
    expect(commerceApi.cancelOrder).toHaveBeenCalledExactlyOnceWith(77)
  );
  await act(async () => finish({ ...ordered, orderSt: 'cancelled' }));
  expect(screen.queryByText('주문 취소')).toBeNull();
  expect(screen.getByText('취소됨')).toBeVisible();
});

test.each([
  ['pending', 'delivery'],
  ['disputed', 'delivery'],
  ['paid', 'delivery'],
  ['pending', 'order'],
  ['disputed', 'order'],
  ['paid', 'order'],
])(
  'an order replay with a %s approval on the %s cannot be charged again',
  async (paymentSt, source) => {
    commerceApi.createOrder.mockResolvedValue(
      source === 'order'
        ? { ...ordered, paymentSt }
        : {
            ...ordered,
            roomServiceOrders: [
              { orderId: 501, orderSt: 'requested', paymentSt },
            ],
          }
    );
    mount();
    await pay();
    await screen.findByText('주문 상세 확인');
    expect(api.post).not.toHaveBeenCalled();
    expect(commerceApi.clearCart).not.toHaveBeenCalled();
    if (paymentSt !== 'paid') {
      expect(screen.getByRole('alert')).toHaveTextContent('확인 중');
      expect(screen.queryByText('새 주문 시작')).toBeNull();
    }
  }
);

test('the combined delivery description is limited to the server field length', async () => {
  mount();
  await screen.findByText('비누');
  await screen.findByDisplayValue('김주문');
  fireEvent.change(screen.getByPlaceholderText('문 앞에 놓아주세요. (선택)'), {
    target: { value: '가'.repeat(200) },
  });
  fireEvent.click(
    screen.getByRole('button', { name: /결제 수단 선택 후 진행/ })
  );
  expect(screen.getByRole('alert')).toHaveTextContent('200자');
  expect(commerceApi.createOrder).not.toHaveBeenCalled();
});

test.each([
  {
    source: 'gateway',
    error: {
      response: {
        status: 502,
        data: { errorCode: 'PAYMENT_502', message: '민감한 응답 내용' },
      },
    },
  },
  {
    source: 'legacy gateway',
    error: {
      response: {
        status: 502,
        data: { message: 'PG[TOSS/TEST] 민감한 응답 내용' },
      },
    },
  },
  {
    source: 'network',
    error: { code: 'ERR_NETWORK', message: '민감한 응답 내용' },
  },
  {
    source: 'timeout',
    error: { code: 'ECONNABORTED', message: '민감한 응답 내용' },
  },
  {
    source: 'gateway timeout',
    error: { response: { status: 504, data: { message: '민감한 응답 내용' } } },
  },
  {
    source: 'proxy response',
    error: { response: { status: 502, data: { message: 'Bad Gateway' } } },
  },
  { source: 'placeholder', data: { paymentId: 41, redirectPcUrl: '#' } },
  { source: 'missing redirect', data: { paymentId: 41 } },
  { source: 'blank redirect', data: { paymentId: 41, redirectPcUrl: '  ' } },
  { source: 'invalid redirect', data: { paymentId: 41, redirectPcUrl: 'https://' } },
  { source: 'non-payment scheme', data: { paymentId: 41, redirectAppUrl: 'data:text/plain,test' } },
])(
  'an uncertain payment ($source) hides diagnostics and routes the user to the existing order',
  async ({ error, data }) => {
    if (error) api.post.mockRejectedValueOnce(error);
    else api.post.mockResolvedValueOnce({ data: { success: true, data } });
    mount();
    await pay();
    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent(
      '결제사 처리 결과를 확인하지 못했습니다. 결제 내역을 먼저 확인해 주세요.'
    );
    expect(alert).not.toHaveTextContent(/PG\[|민감한|Bad Gateway|다시 시도/);
    expect(
      screen.getByRole('button', { name: /결제 옵션 선택창/ })
    ).toBeDisabled();
    expect(screen.getByRole('button', { name: /결제하기/ })).toBeDisabled();
    expect(screen.queryByText('새 주문 시작')).toBeNull();
    fireEvent.click(screen.getByText('주문 상세 확인'));
    expect(go).toHaveBeenCalledWith('/commerce/orders/77', undefined);
    expect(commerceApi.createOrder).toHaveBeenCalledOnce();
    expect(api.post).toHaveBeenCalledOnce();
    expect(commerceApi.clearCart).not.toHaveBeenCalled();
    expect(commerceApi.cancelOrder).not.toHaveBeenCalled();
    expect(window.location.hash).toBe('');
  }
);

test('a blank PC redirect falls back to the mobile payment page', async () => {
  api.post.mockResolvedValueOnce({
    data: {
      success: true,
      data: {
        paymentId: 41,
        redirectPcUrl: '  ',
        redirectMobileUrl: window.location.origin + '/#mobile',
      },
    },
  });
  mount();
  await pay();
  await waitFor(() => expect(window.location.hash).toBe('#mobile'));
  expect(api.post).toHaveBeenCalledOnce();
  expect(commerceApi.clearCart).toHaveBeenCalledExactlyOnceWith('shown-cart');
});

test('an unrelated preparation message remains visible', async () => {
  api.post.mockRejectedValueOnce({
    response: { status: 400, data: { message: '결제 준비 확인' } },
  });
  mount();
  await pay();
  expect(await screen.findByRole('alert')).toHaveTextContent('결제 준비 확인');
});

test.each([
  ['success', '결제가 완료되었습니다. 주문 내역에서 확인하세요.'],
  [
    'pending',
    '결제사에서 승인 여부를 확인 중입니다. 주문 내역을 새로고침해 주세요.',
  ],
])(
  'the %s callback does not infer a provider or start a new payment',
  async (outcome, message) => {
    commerceApi.getMyOrders.mockResolvedValueOnce([]);
    render(
      <MemoryRouter initialEntries={['/commerce/orders?payment=' + outcome]}>
        <OrderList inlineMode />
      </MemoryRouter>
    );
    await screen.findByText('주문 내역이 없습니다');
    expect(screen.getByText(message)).toBeVisible();
    expect(api.post).not.toHaveBeenCalled();
    expect(commerceApi.cancelOrder).not.toHaveBeenCalled();
  }
);

test('refreshing the pending callback uses each order’s payment state', async () => {
  commerceApi.getMyOrders
    .mockResolvedValueOnce([
      { ...ordered, paymentSt: 'pending' },
      {
        ...ordered,
        orderId: 78,
        roomServiceOrders: [{ paymentSt: 'disputed' }],
      },
      { ...ordered, orderId: 79, orderSt: 'cancelled', paymentSt: 'pending' },
      { ...ordered, orderId: 80, paymentSt: 'ready' },
    ])
    .mockResolvedValueOnce([{ ...ordered, paymentSt: 'paid' }]);
  render(
    <MemoryRouter initialEntries={['/commerce/orders?payment=pending']}>
      <OrderList inlineMode />
    </MemoryRouter>
  );
  await screen.findByText('주문 #77');
  const card = (id) =>
    screen.getByRole('button', { name: new RegExp('주문 #' + id) });
  expect(card(77)).toHaveTextContent('결제 확인 중');
  expect(card(78)).toHaveTextContent('결제 확인 중');
  expect(card(79)).toHaveTextContent('취소됨');
  expect(card(80)).toHaveTextContent('결제 대기');
  fireEvent.click(screen.getByRole('button', { name: /새로고침/ }));
  expect(await screen.findByText('결제 완료')).toBeVisible();
  expect(screen.queryByText(/승인 여부를 확인 중/)).toBeNull();
  expect(commerceApi.getMyOrders).toHaveBeenCalledTimes(2);
  expect(commerceApi.createOrder).not.toHaveBeenCalled();
  expect(commerceApi.cancelOrder).not.toHaveBeenCalled();
  expect(api.post).not.toHaveBeenCalled();
});

test('a failed order lookup never shows an empty history and can be retried', async () => {
  commerceApi.getMyOrders
    .mockRejectedValueOnce(new Error('주문 목록 조회 실패'))
    .mockResolvedValueOnce([]);
  mount(OrderList);
  expect(await screen.findByRole('alert')).toHaveTextContent(
    '주문 목록 조회 실패'
  );
  expect(screen.queryByText('주문 내역이 없습니다')).toBeNull();
  fireEvent.click(screen.getByRole('button', { name: /새로고침/ }));
  expect(await screen.findByText('주문 내역이 없습니다')).toBeVisible();
  expect(screen.queryByRole('alert')).toBeNull();
});

test('a late order list cannot overwrite the callback refresh', async () => {
  const first = Promise.withResolvers();
  commerceApi.getMyOrders
    .mockReturnValueOnce(first.promise)
    .mockResolvedValueOnce([{ ...ordered, paymentSt: 'pending' }]);
  render(
    <MemoryRouter>
      <Link to="/commerce/orders?payment=pending">결제에서 돌아오기</Link>
      <OrderList inlineMode />
    </MemoryRouter>
  );
  fireEvent.click(screen.getByText('결제에서 돌아오기'));
  await screen.findByText('결제 확인 중');
  await act(async () => first.resolve([ordered]));
  expect(screen.getByText('결제 확인 중')).toBeVisible();
  expect(screen.queryByText('결제 대기')).toBeNull();
});
