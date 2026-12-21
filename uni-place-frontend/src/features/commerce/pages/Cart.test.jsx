import React from 'react';
import {
  act,
  fireEvent,
  render,
  screen,
  waitFor,
} from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { fetchWithAuthRetry } from '../../../app/http/apiBase';
import Cart from './Cart';
import ProductList from './ProductList';

vi.mock('../../../app/layouts/components/Header', () => ({
  default: () => null,
}));
vi.mock('../../reservation/pages/TourReservationCreate', () => ({
  default: () => null,
}));
vi.mock('../../reservation/pages/TourReservationList', () => ({
  default: () => null,
}));
vi.mock('../../../app/http/apiBase', () => ({
  fetchWithAuthRetry: vi.fn(),
  withApiPrefix: (path) => path,
}));
vi.mock('../hooks/useTenantContract', () => {
  const contracts = [
    { buildingId: 1, buildingNm: '가동' },
    { buildingId: 2, buildingNm: '나동' },
  ];
  return { useTenantContract: () => ({ contracts }) };
});

const onNav = vi.fn();
const load = vi.fn();
const write = vi.fn();
const products = [
  { prodId: 4, prodNm: '비누', prodPrice: 500, buildingStocks: { 1: 8, 2: 4 } },
  { prodId: 5, prodNm: '수건', prodPrice: 800, buildingStocks: { 1: 6, 2: 3 } },
];
const cart = (revision, quantity = 1) => ({
  cartRevision: revision,
  totalQuantity: quantity,
  totalAmount: 500 * quantity,
  items: quantity
    ? [
        {
          cartItemId: 13,
          buildingId: 1,
          prodId: 4,
          prodNm: '비누',
          orderPrice: 500,
          orderQuantity: quantity,
        },
      ]
    : [],
});
const ok = (data) => Response.json({ success: true, data });
const conflict = (errorCode = 'CART_CHANGED') =>
  Response.json(
    { success: false, errorCode, message: '최신 장바구니 확인' },
    { status: 409 }
  );

function mount(Page) {
  return render(
    <MemoryRouter>
      <Page inlineMode onNav={onNav} />
    </MemoryRouter>
  );
}

const button = (name) => screen.getByRole('button', { name });

beforeEach(() => {
  vi.resetAllMocks();
  vi.stubGlobal('alert', vi.fn());
  vi.stubGlobal('confirm', vi.fn());
  vi.stubGlobal(
    'fetch',
    vi.fn(async () => ok([]))
  );
  load.mockResolvedValue(cart('v1'));
  fetchWithAuthRetry.mockImplementation(async (path, options) => {
    if (path === '/cart') return ok(await load());
    if (path === '/products') return ok(products);
    if (path.endsWith('/images')) return ok([]);
    return write(
      path,
      options.method,
      options.body && JSON.parse(options.body)
    );
  });
});

afterEach(() => vi.unstubAllGlobals());

test('the product list submits all deltas together exactly once, including existing lines', async () => {
  let finish;
  write.mockReturnValue(
    new Promise((done) => {
      finish = done;
    })
  );
  mount(ProductList);
  await screen.findByText('수건');
  const plus = screen.getAllByRole('button', { name: '+' });
  fireEvent.click(plus[0]);
  fireEvent.click(plus[1]);
  const submit = button('장바구니 담기 (2개)');
  fireEvent.click(submit);
  fireEvent.click(submit);
  expect(write).toHaveBeenCalledExactlyOnceWith('/cart/items/batch', 'POST', {
    expectedRevision: 'v1',
    buildingId: 1,
    replaceExisting: false,
    items: [
      { prodId: 4, quantity: 1 },
      { prodId: 5, quantity: 1 },
    ],
  });
  expect(button('나동')).toBeDisabled();
  expect(plus[0]).toBeDisabled();
  await act(async () => finish(ok(cart('v2', 3))));
  expect(button('장바구니 담기')).toBeDisabled();
});

test('browsing another building does not clear the cart, even if a replacement fails', async () => {
  write.mockResolvedValueOnce(conflict('PRODUCT_409_2'));
  mount(ProductList);
  await screen.findByText('비누');
  fireEvent.click(button('나동'));
  expect(confirm).not.toHaveBeenCalled();
  fireEvent.click(button(/장바구니 보기/));
  expect(onNav).toHaveBeenCalledExactlyOnceWith('/commerce/cart', {
    selectedBuildingId: 1,
    selectedBuildingNm: '가동',
  });
  fireEvent.click(screen.getAllByRole('button', { name: '+' })[0]);
  confirm.mockReturnValueOnce(false).mockReturnValueOnce(true);
  fireEvent.click(button(/장바구니 담기/));
  expect(write).not.toHaveBeenCalled();
  fireEvent.click(button(/장바구니 담기/));
  await waitFor(() => expect(alert).toHaveBeenCalledTimes(1));
  expect(confirm).toHaveBeenCalledTimes(2);
  expect(write).toHaveBeenCalledExactlyOnceWith('/cart/items/batch', 'POST', {
    expectedRevision: 'v1',
    buildingId: 2,
    replaceExisting: true,
    items: [{ prodId: 4, quantity: 1 }],
  });
  expect(screen.getByText(/가동.*비누 ×1/)).toBeVisible();
});

test.each(['conflict', 'lost response'])(
  'a %s requires a fresh selection without replaying the batch',
  async (reason) => {
    load
      .mockResolvedValueOnce(cart('v1'))
      .mockResolvedValueOnce(cart('newer', 2));
    if (reason === 'conflict') write.mockResolvedValueOnce(conflict());
    else write.mockRejectedValueOnce(new TypeError('offline'));
    mount(ProductList);
    await screen.findByText('비누');
    fireEvent.click(screen.getAllByRole('button', { name: '+' })[0]);
    fireEvent.click(button(/장바구니 담기/));
    await screen.findByText('비누 ×2');
    expect(write).toHaveBeenCalledTimes(1);
    expect(alert).toHaveBeenCalledWith(expect.stringContaining('장바구니'));
    expect(button('장바구니 담기')).toBeDisabled();
    write.mockResolvedValueOnce(ok(cart('done', 3)));
    fireEvent.click(screen.getAllByRole('button', { name: '+' })[0]);
    fireEvent.click(button(/장바구니 담기/));
    await screen.findByText('비누 ×3');
    expect(write.mock.calls[1][2].expectedRevision).toBe('newer');
  }
);

test('quantity and delete requests carry the displayed revision and reload after a lost race', async () => {
  const revision = 'a+b=/';
  load.mockResolvedValueOnce(cart('v1')).mockResolvedValueOnce(cart('v3', 5));
  write
    .mockResolvedValueOnce(ok(cart(revision, 2)))
    .mockResolvedValueOnce(conflict());
  mount(Cart);
  await screen.findByText('비누');
  await waitFor(() => expect(button('+')).toBeEnabled());
  fireEvent.click(button('+'));
  await screen.findByText('총 2개');
  expect(write).toHaveBeenCalledExactlyOnceWith('/cart/items/13', 'PATCH', {
    quantity: 2,
    expectedRevision: 'v1',
  });
  fireEvent.click(button('✕'));
  fireEvent.click(button('확인'));
  await screen.findByText('총 5개');
  expect(write.mock.calls[1][0]).toBe(
    '/cart/items/13?expectedRevision=a%2Bb%3D%2F'
  );
  expect(alert).toHaveBeenCalledWith('최신 장바구니 확인');
  expect(screen.queryByText('상품 제거')).toBeNull();
  write.mockResolvedValueOnce(ok(null));
  fireEvent.click(button('전체 비우기'));
  fireEvent.click(button('확인'));
  await screen.findByText('장바구니가 비어 있어요');
  expect(write).toHaveBeenLastCalledWith(
    '/cart/clear?expectedRevision=v3',
    'DELETE',
    undefined
  );
});

test('missing stock blocks editing and checkout without blocking removal', async () => {
  load.mockResolvedValue({
    ...cart('v1'),
    items: [{ ...cart('v1').items[0], prodId: 42 }],
  });
  mount(Cart);
  await screen.findByText('판매 중단');
  expect(button('주문 정보 입력 →')).toBeDisabled();
  expect(button('+')).toBeDisabled();
  expect(screen.getByRole('textbox')).toBeDisabled();
  expect(button('✕')).toBeEnabled();
  expect(button('전체 비우기')).toBeEnabled();
});

test('no mutation can run on a missing cart revision and the user can retry', async () => {
  load.mockResolvedValueOnce(cart(undefined));
  mount(ProductList);
  await screen.findByText('비누');
  await screen.findByRole('alert');
  expect(screen.getAllByRole('button', { name: '+' })[0]).toBeDisabled();
  fireEvent.click(button('장바구니 다시 조회'));
  await screen.findByText('비누 ×1');
  expect(screen.getAllByRole('button', { name: '+' })[0]).toBeEnabled();
  expect(write).not.toHaveBeenCalled();
});

test('an older cart load cannot overwrite the result of a more recent edit', async () => {
  let delayed;
  load.mockReturnValueOnce(
    new Promise((resolve) => {
      delayed = resolve;
    })
  );
  write.mockResolvedValueOnce(ok(cart('latest', 2)));
  render(
    <React.StrictMode>
      <MemoryRouter>
        <Cart inlineMode />
      </MemoryRouter>
    </React.StrictMode>
  );
  await screen.findByText('비누');
  await waitFor(() => expect(button('+')).toBeEnabled());
  fireEvent.click(button('+'));
  await screen.findByText('총 2개');
  await act(async () => delayed(cart('stale', 7)));
  expect(screen.getByText('총 2개')).toBeVisible();
  expect(screen.queryByText('총 7개')).toBeNull();
});
