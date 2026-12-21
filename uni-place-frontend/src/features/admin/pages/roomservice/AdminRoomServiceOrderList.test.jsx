import React from 'react';
import {
  act,
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { beforeEach, expect, test, vi } from 'vitest';
import { fetchWithAuthRetry } from '../../../../app/http/apiBase';
import AdminRoomServiceOrderList from './AdminRoomServiceOrderList';

vi.mock('../../../../app/http/apiBase', () => ({
  fetchWithAuthRetry: vi.fn(),
}));

const json = (data, status = 200) =>
  new Response(
    JSON.stringify({
      data,
      success: status < 400,
      message: status >= 400 ? '결제 상태를 확인해 주세요.' : undefined,
    }),
    { status, headers: { 'Content-Type': 'application/json' } }
  );
const make = (orderId, extra = {}) => ({
  orderId,
  parentOrderId: orderId + 300,
  userId: '테스트',
  roomId: 1,
  roomNo: 101,
  buildingNm: '가온',
  orderSt: 'requested',
  parentOrderSt: 'ordered',
  totalPrice: 17200,
  ...extra,
});
const paid = {
  parentOrderSt: 'paid',
  paymentSt: 'paid',
  paymentProvider: 'TOSS',
};
const path = '/admin/room-services';
const patches = () =>
  fetchWithAuthRetry.mock.calls.filter(([, init]) => init.method === 'PATCH');
const row = (id) => within(screen.getByText('#' + id).closest('tr'));

function mount(orders, onUpdate, query = '') {
  fetchWithAuthRetry.mockImplementation(async (url, init) => {
    if (init.method === 'PATCH') return onUpdate(url, JSON.parse(init.body));
    if (url.startsWith(path + '?'))
      return json({
        content: orders,
        number: 0,
        totalPages: 1,
        totalElements: orders.length,
      });
    if (url.startsWith(path + '/'))
      return json(orders.find((order) => path + '/' + order.orderId === url));
    throw new Error('Unexpected request ' + url);
  });
  render(
    <MemoryRouter initialEntries={['/admin/roomservice/room_orders' + query]}>
      <AdminRoomServiceOrderList />
    </MemoryRouter>
  );
}

beforeEach(() => vi.resetAllMocks());

test('pending payments are distinct from cancellations and only valid actions are offered', async () => {
  mount([
    make(1),
    make(2, { paymentSt: 'ready' }),
    make(3, { paymentSt: 'pending' }),
    make(4, { paymentSt: 'disputed' }),
    make(5, paid),
    make(6, { ...paid, orderSt: 'paid' }),
    make(7, { ...paid, orderSt: 'delivered' }),
    make(8, { orderSt: 'cancelled' }),
    make(9, { orderSt: 'failed' }),
    make(10, { parentOrderSt: 'paid' }),
    make(11, { paymentSt: 'paid' }),
    make(12, { orderSt: 'paid' }),
  ]);
  await screen.findByText('#1');
  expect(row(1).getByRole('button', { name: '주문 취소' })).toBeEnabled();
  expect(row(2).getByText('결제 대기')).toBeVisible();
  expect(row(2).getByRole('button', { name: '주문 취소' })).toBeEnabled();
  for (const id of [5, 6]) {
    expect(
      row(id).getByRole('button', { name: '배송 완료 처리' })
    ).toBeEnabled();
    expect(row(id).queryByText('주문 취소')).toBeNull();
  }
  for (const id of [3, 4, 7, 8, 9, 10, 11, 12])
    expect(row(id).queryByRole('button')).toBeNull();
  expect(row(3).getByText('결제 확인 중')).toBeVisible();
  expect(row(9).getByText('결제 실패')).toBeVisible();
  fireEvent.change(screen.getByRole('combobox', { name: '상태' }), {
    target: { value: 'cancelled' },
  });
  expect(screen.queryByText('#3')).toBeNull();
  expect(screen.getByText('#8')).toBeVisible();
  expect(patches()).toHaveLength(0);
});

test('a linked order outside the first page is fetched directly and refreshed after an approval race', async () => {
  const orders = [make(987654, { paymentSt: 'ready' })];
  mount(
    orders,
    () => {
      orders[0] = make(987654, paid);
      return json(null, 409);
    },
    '?orderId=987654'
  );
  await screen.findByText('#987654');
  expect(fetchWithAuthRetry).toHaveBeenCalledExactlyOnceWith(
    path + '/987654',
    expect.anything(),
    { auth: true }
  );
  fireEvent.click(row(987654).getByRole('button', { name: '주문 취소' }));
  const dialog = within(screen.getByRole('dialog'));
  expect(dialog.getByText(/17,200원/)).toHaveTextContent('#987654');
  expect(patches()).toHaveLength(0);
  fireEvent.click(dialog.getByRole('button', { name: '취소 확정' }));
  expect(await screen.findByRole('alert')).toBeVisible();
  await screen.findByText('배송 완료 처리');
  expect(row(987654).queryByText('주문 취소')).toBeNull();
  expect(patches()).toHaveLength(1);
  expect(patches()[0][0]).toBe(path + '/987654/status');
  expect(JSON.parse(patches()[0][1].body)).toEqual({ orderSt: 'cancelled' });
  expect(
    fetchWithAuthRetry.mock.calls.filter(([url]) => url === path + '/987654')
  ).toHaveLength(2);
});

test.each([
  '?orderId=1.2',
  '?orderId=42&orderId=43',
  '?orderId=0',
  '?orderId=2147483648',
])(
  'a malformed exact link cannot offer an action on another order %s',
  async (query) => {
    mount([make(1), make(42)], null, query);
    await screen.findByRole('alert');
    expect(screen.queryByText('주문 취소')).toBeNull();
    expect(fetchWithAuthRetry).not.toHaveBeenCalled();
  }
);

test('one confirmed delivery sends one patch and prevents later state changes', async () => {
  let finish;
  const orders = [make(7, paid)];
  mount(
    orders,
    () =>
      new Promise((done) => {
        finish = done;
      })
  );
  fireEvent.click(
    await screen.findByRole('button', { name: '배송 완료 처리' })
  );
  const confirm = within(screen.getByRole('dialog')).getByRole('button', {
    name: '배송 완료 확정',
  });
  fireEvent.click(confirm);
  fireEvent.click(confirm);
  await waitFor(() => expect(patches()).toHaveLength(1));
  expect(JSON.parse(patches()[0][1].body)).toEqual({ orderSt: 'delivered' });
  orders[0] = { ...orders[0], orderSt: 'delivered' };
  await act(async () => finish(json(orders[0])));
  expect(row(7).getByText('배송완료')).toBeVisible();
  expect(row(7).queryByRole('button')).toBeNull();
});
