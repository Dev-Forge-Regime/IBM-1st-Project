import React from 'react';
import { act, fireEvent, render, screen, within } from '@testing-library/react';
import { beforeEach, expect, test, vi } from 'vitest';
import { fetchWithAuthRetry } from '../../../../app/http/apiBase';
import AdminProductList from './AdminProductList';

vi.mock('../../../../app/http/apiBase', () => ({
  fetchWithAuthRetry: vi.fn(),
}));

const list = vi.fn();
const save = vi.fn();
const stockPath = '/admin/products/10/building-stocks';
const row = (buildingId, stock) => ({ buildingId, stock, prodId: 10 });
const ok = (data) => Response.json({ success: true, data });
const conflict = () =>
  Response.json(
    { success: false, errorCode: 'STOCK_CHANGED' },
    { status: 409 }
  );

beforeEach(() => {
  vi.resetAllMocks();
  list.mockResolvedValue([row(1, 5), row(2, 0)]);
  save.mockImplementation(async (path, { stock }) =>
    ok(row(Number(path.split('/').at(-1)), stock))
  );
  fetchWithAuthRetry.mockImplementation(async (path, options) => {
    if (options.method === 'PUT') return save(path, JSON.parse(options.body));
    if (path === stockPath) return ok(await list());
    if (path === '/admin/products')
      return ok([
        {
          prodId: 10,
          prodNm: '수건',
          prodSt: 'on_sale',
          buildingStocks: { 1: 5, 2: 0 },
        },
      ]);
    if (path.startsWith('/buildings?')) {
      const page = Number(
        new URL(path, 'http://test').searchParams.get('page')
      );
      const content = (page === 1 ? [1, 2] : page === 2 ? [3] : []).map(
        (id) => ({ buildingId: id, buildingNm: `건물 ${id}` })
      );
      return ok({ content, page, totalPages: 2 });
    }
    return ok([]);
  });
});

const group = (id) => within(screen.getByRole('group', { name: `건물 ${id}` }));
const input = (id) =>
  group(id).getByRole('spinbutton', { name: `건물 ${id} 재고` });
const edit = (id, value) => fireEvent.change(input(id), { target: { value } });
const submit = (id) =>
  fireEvent.click(group(id).getByRole('button', { name: '저장' }));

async function openPanel() {
  render(<AdminProductList />);
  fireEvent.click(await screen.findByRole('button', { name: '재고편집' }));
  await screen.findByRole('group', { name: '건물 3' });
}

test('a revoked administrator loses the open editor and cannot fall back to public products', async () => {
  await openPanel();
  fetchWithAuthRetry.mockResolvedValueOnce(
    Response.json({ success: false, errorCode: 'FORBIDDEN' }, { status: 403 })
  );
  fireEvent.click(screen.getByRole('button', { name: '새로고침' }));
  expect(await screen.findByRole('alert')).toHaveTextContent('관리자 권한');
  expect(screen.queryByRole('button', { name: '재고편집' })).not.toBeInTheDocument();
  expect(screen.getByRole('button', { name: /상품 등록/ })).toBeDisabled();
  expect(fetchWithAuthRetry.mock.calls.some(([path]) => path === '/products')).toBe(false);
});

test('zero is a stock value and a missing row on the next building page must be explicitly created', async () => {
  await openPanel();
  expect(group(2).getByText('현재: 0')).toBeVisible();
  expect(group(3).getByText('미등록')).toBeVisible();
  expect(input(3)).toHaveValue(null);
  edit(2, '7');
  edit(3, '0');
  submit(3);
  await group(3).findByText('저장 완료');
  expect(save).toHaveBeenCalledExactlyOnceWith(stockPath + '/3', {
    stock: 0,
    expectMissing: true,
  });
  expect(input(2)).toHaveValue(7);
  expect(group(3).getByText('현재: 0')).toBeVisible();
  submit(2);
  await group(2).findByText('저장 완료');
  expect(save).toHaveBeenLastCalledWith(stockPath + '/2', {
    stock: 7,
    expectedStock: 0,
  });
  expect(screen.getByText('합계 12')).toBeVisible();
  expect(list).toHaveBeenCalledTimes(1);
});

test('a stale edit refreshes only the conflicting row and requires a new decision', async () => {
  list
    .mockResolvedValueOnce([row(1, 5), row(2, 0)])
    .mockResolvedValueOnce([row(1, 3), row(2, 6)]);
  save.mockResolvedValueOnce(conflict());
  await openPanel();
  edit(1, '11');
  edit(2, '7');
  submit(1);
  expect(await group(1).findByRole('alert')).toHaveTextContent(
    '재고가 변경되었습니다'
  );
  expect(input(1)).toHaveValue(3);
  expect(input(2)).toHaveValue(7);
  expect(screen.getByText('합계 3')).toBeVisible();
  expect(group(1).getByRole('button', { name: '저장' })).toBeDisabled();
  expect(save).toHaveBeenCalledExactlyOnceWith(stockPath + '/1', {
    stock: 11,
    expectedStock: 5,
  });
  edit(1, '9');
  submit(1);
  await group(1).findByText('저장 완료');
  expect(save).toHaveBeenLastCalledWith(stockPath + '/1', {
    stock: 9,
    expectedStock: 3,
  });
  submit(2);
  await group(2).findByText('저장 완료');
  expect(save).toHaveBeenLastCalledWith(stockPath + '/2', {
    stock: 7,
    expectedStock: 0,
  });
});

test('blank, negative, fractional, exponent and overflowing quantities cannot be saved', async () => {
  await openPanel();
  for (const value of ['', '-1', '2.25', '1e3', '2147483648']) {
    edit(1, value);
    expect(group(1).getByRole('alert')).toHaveTextContent('정수');
    expect(group(1).getByRole('button', { name: '저장' })).toBeDisabled();
    submit(1);
  }
  expect(save).not.toHaveBeenCalled();
  edit(1, '2147483647');
  submit(1);
  await group(1).findByText('저장 완료');
  expect(save).toHaveBeenCalledExactlyOnceWith(stockPath + '/1', {
    stock: 2147483647,
    expectedStock: 5,
  });
});

test('double submit sends one request and other rows remain editable', async () => {
  let finish;
  save.mockReturnValueOnce(
    new Promise((resolve) => {
      finish = resolve;
    })
  );
  await openPanel();
  edit(1, '0');
  const button = group(1).getByRole('button', { name: '저장' });
  fireEvent.click(button);
  fireEvent.click(button);
  expect(input(1)).toBeDisabled();
  edit(2, '8');
  await act(async () => finish(ok(row(1, 0))));
  expect(save).toHaveBeenCalledExactlyOnceWith(stockPath + '/1', {
    stock: 0,
    expectedStock: 5,
  });
  expect(input(2)).toHaveValue(8);
  expect(input(1)).toHaveValue(0);
});

test('if conflict recovery fails, the next click reads the latest stock without another write', async () => {
  list
    .mockResolvedValueOnce([])
    .mockRejectedValueOnce(new Error('offline'))
    .mockResolvedValueOnce([row(3, 0)]);
  save.mockResolvedValueOnce(conflict());
  await openPanel();
  edit(3, '12');
  submit(3);
  const reload = await group(3).findByRole('button', {
    name: '재고 다시 조회',
  });
  expect(input(3)).toBeDisabled();
  fireEvent.click(reload);
  await group(3).findByText('현재: 0');
  expect(input(3)).toHaveValue(0);
  expect(save).toHaveBeenCalledTimes(1);
  edit(3, '2');
  submit(3);
  await group(3).findByText('저장 완료');
  expect(save).toHaveBeenLastCalledWith(stockPath + '/3', {
    stock: 2,
    expectedStock: 0,
  });
});

test('an interrupted response checks the current count instead of repeating the write', async () => {
  list.mockResolvedValueOnce([row(1, 5)]).mockResolvedValueOnce([row(1, 7)]);
  save.mockRejectedValueOnce(new TypeError('offline'));
  await openPanel();
  edit(1, '7');
  submit(1);
  expect(await group(1).findByRole('alert')).toHaveTextContent('저장 결과');
  expect(input(1)).toHaveValue(7);
  expect(save).toHaveBeenCalledTimes(1);
});
