import React from 'react';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { beforeEach, expect, test, vi } from 'vitest';
import { downloadDocument } from '../../chat/api/downloadDocument';
import { paymentApi } from '../api/paymentApi';
import MyPaymentHistory from './MyPaymentHistory';

vi.mock('../api/paymentApi', () => ({
  paymentApi: {
    getMyPayments: vi.fn(), getMyPaymentDetail: vi.fn(), createPaymentSummary: vi.fn(), createMonthlyStatement: vi.fn(),
  },
}));
vi.mock('../../chat/api/downloadDocument', async (importOriginal) => ({
  ...await importOriginal(), downloadDocument: vi.fn(),
}));

beforeEach(() => vi.resetAllMocks());

function mockPagedPayments() {
  const partial = {
    paymentId: 31, targetType: 'order', paymentSt: 'paid', netPaid: '8000',
    paymentAmounts: { currency: 'KRW', unit: 'major', captured: '10000', refunded: '2000' },
  };
  const full = {
    paymentId: 32, targetType: 'monthly_charge', paymentSt: 'cancelled', netPaid: '0',
    paymentAmounts: { currency: 'KRW', unit: 'major', captured: '20000', refunded: '20000' },
  };
  const combined = { currency: 'KRW', captured: '30000', refunded: '22000', netPaid: '8000', unresolvedCount: 0 };
  paymentApi.getMyPayments.mockImplementation(async ({ page, targetType }) => ({
    data: { data: {
      content: [page === 1 ? partial : full],
      totalElements: targetType ? 1 : 2, totalPages: targetType ? 1 : 2,
      monthlyTotals: [targetType ? { ...combined, captured: '10000', refunded: '2000' } : combined],
    } },
  }));
  paymentApi.getMyPaymentDetail.mockResolvedValue({ data: { data: full } });
}

test('keeps monthly totals while opening a fully refunded payment on a later page', async () => {
  mockPagedPayments();
  render(<MyPaymentHistory inlineMode />);
  const totals = await screen.findByLabelText('KRW 월 합계');
  expect(totals).toHaveTextContent('실결제금액30,000원확정 환불액22,000원환불 후 결제금액8,000원');
  expect(within(screen.getByRole('list')).getByRole('button', { name: /룸서비스.*부분 환불.*8,000원/ })).toBeEnabled();
  fireEvent.click(screen.getByText('2', { selector: 'button' }));
  const secondPage = within(await screen.findByRole('list'));
  fireEvent.click(secondPage.getByRole('button', { name: /월세.*전액 환불.*환불 후 0원/ }));
  expect(await screen.findByRole('row', { name: '환불 후 결제금액 0원' })).toBeInTheDocument();
  expect(screen.getByLabelText('KRW 월 합계')).toHaveTextContent('30,000원');
});

test('selecting a payment type resets the page, closes the detail and replaces monthly totals', async () => {
  mockPagedPayments();
  render(<MyPaymentHistory inlineMode />);
  fireEvent.click(await screen.findByText('2', { selector: 'button' }));
  fireEvent.click(await screen.findByText('전액 환불'));
  await screen.findByRole('table');
  fireEvent.click(screen.getByText('룸서비스', { selector: 'button' }));
  expect(await screen.findByLabelText('KRW 월 합계')).toHaveTextContent('실결제금액10,000원확정 환불액2,000원');
  expect(paymentApi.getMyPayments).toHaveBeenLastCalledWith(expect.objectContaining({ targetType: 'order', page: 1 }));
  expect(screen.queryByRole('table')).toBeNull();
});

test('keeps totals separate by currency and leaves unresolved refunds unknown', async () => {
  const payment = {
    paymentId: 40, targetType: 'order', paymentSt: 'disputed', netPaid: null,
    paymentAmounts: { currency: 'KRW', unit: 'major', captured: '10000', refunded: null },
  };
  paymentApi.getMyPayments.mockResolvedValue({ data: { content: [payment], totalElements: 2, monthlyTotals: [
    { currency: 'KRW', captured: '10000', refunded: null, netPaid: null, unresolvedCount: 1 },
    { currency: 'USD', captured: '9007199254740993', refunded: '0', netPaid: '9007199254740993', unresolvedCount: 0 },
  ] } });
  paymentApi.getMyPaymentDetail.mockResolvedValue({ data: payment });
  render(<MyPaymentHistory inlineMode />);
  expect(await screen.findByLabelText('KRW 월 합계')).toHaveTextContent('실결제금액10,000원확정 환불액-환불 후 결제금액-');
  expect(screen.getByLabelText('USD 월 합계')).toHaveTextContent('확정 환불액0 USD환불 후 결제금액9,007,199,254,740,993 USD');
  expect(screen.getByText(/금액 미확인 1건/)).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: /환불 후 금액 미확인/ }));
  expect(await screen.findByRole('row', { name: '환불 후 결제금액 -' })).toBeInTheDocument();
});

test('keeps a missing requested amount distinct from a captured zero', async () => {
  const payment = {
    paymentId: 1, targetType: 'order', paymentSt: 'paid', totalPrice: 55,
    paymentAmounts: { currency: 'KRW', unit: 'major', requested: null, captured: '0' },
  };
  paymentApi.getMyPayments.mockResolvedValue({ data: { content: [payment], totalElements: 1 } });
  paymentApi.getMyPaymentDetail.mockResolvedValue({ data: payment });

  render(<MyPaymentHistory inlineMode />);
  fireEvent.click(await screen.findByText('결제완료'));
  const detail = within(await screen.findByRole('table'));
  expect(screen.getByText('이 페이지 실결제 합계 0원')).toBeInTheDocument();
  expect(screen.queryByText('월별 내역 엑셀 다운로드')).toBeNull();
  expect(detail.queryByText('환불 후 결제금액')).toBeNull();
  expect(detail.queryByText('확정 환불액')).toBeNull();
  expect(detail.getByRole('row', { name: '결제 요청 금액 -' })).toBeInTheDocument();
  expect(detail.getByRole('row', { name: '실결제금액 0원' })).toBeInTheDocument();
});

test.each([['5000', '5,000원'], ['0', '0원'], [null, '-']])('shows confirmed refund %s separately from captured funds', async (refunded, display) => {
  const payment = {
    paymentId: 2, targetType: 'order', paymentSt: 'paid',
    paymentAmounts: { currency: 'KRW', unit: 'major', requested: '10000', captured: '10000', refunded },
  };
  paymentApi.getMyPayments.mockResolvedValue({ data: { content: [payment], totalElements: 1 } });
  paymentApi.getMyPaymentDetail.mockResolvedValue({ data: payment });

  render(<MyPaymentHistory inlineMode />);
  fireEvent.click(await screen.findByText('결제완료'));
  const detail = within(await screen.findByRole('table'));
  expect(detail.getByRole('row', { name: '실결제금액 10,000원' })).toBeInTheDocument();
  expect(detail.getByRole('row', { name: `확정 환불액 ${display}` })).toBeInTheDocument();
});

test('shows Seoul time and labels a recorded payment date separately from a request date', async () => {
  const cancelled = {
    paymentId: 11, targetType: 'order', paymentSt: 'cancelled',
    paidAt: '2026-11-30T15:00:01Z', createdAt: '2026-11-30T23:59:00',
  };
  const failed = {
    paymentId: 12, targetType: 'monthly_charge', paymentSt: 'failed',
    paidAt: null, createdAt: '2026-12-01T00:00:02',
  };
  paymentApi.getMyPayments.mockResolvedValue({ data: { content: [cancelled, failed], totalElements: 2 } });
  paymentApi.getMyPaymentDetail.mockResolvedValueOnce({ data: cancelled }).mockResolvedValueOnce({ data: failed });

  render(<MyPaymentHistory inlineMode />);
  const cancelledRow = await screen.findByRole('button', { name: /룸서비스.*취소됨/ });
  expect(cancelledRow).toHaveTextContent(/2026\.\s*12\.\s*1\./);
  fireEvent.click(cancelledRow);
  expect(await screen.findByRole('row', { name: /결제일시.*2026\. 12\. 1\..*12:00:01/ })).toBeInTheDocument();

  fireEvent.click(screen.getByRole('button', { name: /월세.*결제실패/ }));
  expect(await screen.findByRole('row', { name: /요청일시.*2026\. 12\. 1\..*12:00:02/ })).toBeInTheDocument();
});

test('keeps the current month and the latest selected payment when older requests arrive late', async () => {
  const first = { paymentId: 21, targetType: 'monthly_charge', paymentSt: 'paid', capturedPrice: 0 };
  const second = { paymentId: 22, targetType: 'order', paymentSt: 'ready', capturedPrice: 0 };
  const stale = { paymentId: 23, targetType: 'contract', paymentSt: 'paid', capturedPrice: 0 };
  let finishPreviousMonth;
  let finishFirstDetail;
  paymentApi.getMyPayments.mockReturnValueOnce(new Promise((resolve) => { finishPreviousMonth = resolve; }))
    .mockResolvedValueOnce({ data: { content: [first, second], totalElements: 2 } });
  paymentApi.getMyPaymentDetail.mockReturnValueOnce(new Promise((resolve) => { finishFirstDetail = resolve; }))
    .mockResolvedValueOnce({ data: second });

  render(<MyPaymentHistory inlineMode />);
  await waitFor(() => expect(paymentApi.getMyPayments).toHaveBeenCalledOnce());
  const month = screen.getByLabelText('조회 월');
  fireEvent.change(month, { target: { value: month.value === '1' ? '2' : '1' } });
  await screen.findByRole('button', { name: /월세.*결제완료/ });
  await act(async () => finishPreviousMonth({ data: { content: [stale], totalElements: 1 } }));
  expect(paymentApi.getMyPayments.mock.calls[0][0].signal.aborted).toBe(true);
  expect(screen.queryByRole('button', { name: /계약/ })).toBeNull();

  fireEvent.click(screen.getByRole('button', { name: /월세.*결제완료/ }));
  fireEvent.click(screen.getByRole('button', { name: /룸서비스.*결제대기/ }));
  expect(await screen.findByRole('row', { name: '결제 ID 22' })).toBeInTheDocument();
  await act(async () => finishFirstDetail({ data: first }));
  expect(paymentApi.getMyPaymentDetail.mock.calls[0][1].aborted).toBe(true);
  expect(screen.queryByRole('row', { name: '결제 ID 21' })).toBeNull();
  expect(screen.getByRole('row', { name: '결제 ID 22' })).toBeInTheDocument();
});

test('downloads the selected payment summary and generates a fresh link after expiration', async () => {
  const payment = { paymentId: 34, targetType: 'order', paymentSt: 'paid', capturedPrice: 0 };
  const first = '/api/files/43/download';
  const fresh = '/api/files/44/download';
  paymentApi.getMyPayments.mockResolvedValue({ data: { content: [payment], totalElements: 1 } });
  paymentApi.getMyPaymentDetail.mockResolvedValue({ data: payment });
  paymentApi.createPaymentSummary.mockResolvedValueOnce({ data: { data: { downloadUrl: first } } })
    .mockResolvedValueOnce({ data: { data: { downloadUrl: fresh } } });
  downloadDocument.mockRejectedValueOnce(new Error('temporary connection failure'))
    .mockRejectedValueOnce({ response: { status: 410 } }).mockResolvedValueOnce(undefined);

  render(<MyPaymentHistory inlineMode />);
  fireEvent.click(await screen.findByRole('button', { name: /룸서비스.*결제완료/ }));
  const button = await screen.findByRole('button', { name: '결제 요약서 다운로드' });
  fireEvent.click(button);
  expect(await screen.findByRole('alert')).toHaveTextContent('다시 시도');
  fireEvent.click(button);
  expect(await screen.findByRole('alert')).toHaveTextContent('보관 기간이 끝났습니다');
  fireEvent.click(button);
  await waitFor(() => expect(downloadDocument).toHaveBeenCalledTimes(3));

  expect(downloadDocument.mock.calls.map(([url]) => url)).toEqual([first, first, fresh]);
  expect(paymentApi.createPaymentSummary.mock.calls.map(([id]) => id)).toEqual([34, 34]);
});

const exportLabel = '월별 내역 엑셀 다운로드';

function statementResult(month, paymentCount = 2, downloadUrl = '/api/files/45/download') {
  return { data: { data: { month, paymentCount, downloadUrl } } };
}

test('exports the entire selected month even from page two and regenerates after filtering', async () => {
  mockPagedPayments();
  paymentApi.createMonthlyStatement.mockImplementation(async ({ month, targetType }) =>
    statementResult(month, targetType ? 1 : 2, targetType ? '/api/files/46/download' : '/api/files/45/download'));
  render(<MyPaymentHistory />);
  fireEvent.click(await screen.findByText('2', { selector: 'button' }));
  await screen.findByText('전액 환불');
  const month = screen.getByLabelText('조회 연도').value + '-' + screen.getByLabelText('조회 월').value.padStart(2, '0');
  fireEvent.click(screen.getByText(exportLabel));
  await screen.findByText(/2건의 다운로드/);
  fireEvent.click(screen.getByText('룸서비스', { selector: 'button' }));
  fireEvent.click(await screen.findByText(exportLabel));
  await screen.findByText(/1건의 다운로드/);
  expect(paymentApi.createMonthlyStatement.mock.calls.map(([filter]) => filter)).toEqual([
    { month, targetType: '' }, { month, targetType: 'order' },
  ]);
  expect(downloadDocument.mock.calls.map(([url]) => url)).toEqual(['/api/files/45/download', '/api/files/46/download']);
  expect(paymentApi.createPaymentSummary).not.toHaveBeenCalled();
});

test('prevents duplicate exports and ignores a late file link from the previous month', async () => {
  mockPagedPayments();
  let finish;
  paymentApi.createMonthlyStatement.mockImplementation(({ month }) => new Promise((resolve) => {
    finish = () => resolve(statementResult(month));
  }));
  render(<MyPaymentHistory inlineMode />);
  const button = await screen.findByText(exportLabel);
  fireEvent.click(button);
  expect(button).toBeDisabled();
  fireEvent.click(button);
  expect(paymentApi.createMonthlyStatement).toHaveBeenCalledOnce();
  fireEvent.click(screen.getByLabelText('이전 달'));
  await screen.findByText(exportLabel);
  expect(paymentApi.createMonthlyStatement.mock.calls[0][1].aborted).toBe(true);
  await act(async () => finish());
  expect(downloadDocument).not.toHaveBeenCalled();
  expect(screen.queryByRole('alert')).toBeNull();
});

test('cancels an in-progress file fetch when the type changes', async () => {
  mockPagedPayments();
  paymentApi.createMonthlyStatement.mockImplementation(async ({ month }) => statementResult(month));
  let finish;
  downloadDocument.mockReturnValueOnce(new Promise((resolve) => { finish = resolve; }));
  render(<MyPaymentHistory />);
  fireEvent.click(await screen.findByText(exportLabel));
  await waitFor(() => expect(downloadDocument).toHaveBeenCalledOnce());
  fireEvent.click(screen.getByText('룸서비스', { selector: 'button' }));
  expect(downloadDocument.mock.calls[0][1].aborted).toBe(true);
  await act(async () => finish());
  expect(screen.queryByText(/다운로드를 시작/)).toBeNull();
});

test('rejects wrong months and unrelated links, then requests a new statement after expiration', async () => {
  mockPagedPayments();
  paymentApi.createMonthlyStatement
    .mockResolvedValueOnce(statementResult('2000-01'))
    .mockImplementationOnce(async ({ month }) => statementResult(month, 2, '/api/files/admin/45/download'))
    .mockImplementationOnce(async ({ month }) => statementResult(month, 2, 'https://example.invalid/file'))
    .mockImplementationOnce(async ({ month }) => statementResult(month, 0))
    .mockImplementationOnce(async ({ month }) => statementResult(month))
    .mockImplementation(async ({ month }) => statementResult(month, 3, '/api/files/47/download'));
  downloadDocument.mockRejectedValueOnce({ response: { status: 410 } });
  render(<MyPaymentHistory />);
  const button = await screen.findByText(exportLabel);
  for (let i = 0; i < 4; i++) {
    fireEvent.click(button);
    await screen.findByText(/내역을 확인하지 못했습니다/);
    expect(downloadDocument).not.toHaveBeenCalled();
  }
  fireEvent.click(button);
  await screen.findByText(/보관 기간이 끝났습니다/);
  fireEvent.click(button);
  await screen.findByText(/3건의 다운로드/);
  expect(downloadDocument.mock.calls.map(([url]) => url)).toEqual(['/api/files/45/download', '/api/files/47/download']);
});

test('explains the row limit and a missing document service without starting a partial download', async () => {
  mockPagedPayments();
  paymentApi.createMonthlyStatement.mockRejectedValueOnce({ response: { status: 422 } })
    .mockRejectedValueOnce({ response: { status: 503 } });
  render(<MyPaymentHistory />);
  const button = await screen.findByText(exportLabel);
  fireEvent.click(button);
  await screen.findByText(/최대 2,000건/);
  fireEvent.click(button);
  await screen.findByText(/잠시 후 다시 시도/);
  expect(downloadDocument).not.toHaveBeenCalled();
});

test('does not offer a statement for an empty month', async () => {
  paymentApi.getMyPayments.mockResolvedValue({ data: { content: [], totalElements: 0, monthlyTotals: [] } });
  render(<MyPaymentHistory />);
  await screen.findByText(/해당 기간의 결제 내역이 없습니다/);
  expect(screen.queryByText(exportLabel)).toBeNull();
});

test('keeps a large month navigable and offers only the applicable limit advice', async () => {
  paymentApi.getMyPayments.mockImplementation(async ({ page }) => ({
    data: { content: [{ paymentId: page, targetType: 'order', paymentSt: 'paid' }],
      totalElements: 2001, totalPages: 201, monthlyTotals: [] },
  }));
  paymentApi.createMonthlyStatement.mockRejectedValue({ response: { status: 422 } });
  render(<MyPaymentHistory />);
  const first = within(await screen.findByLabelText('결제 내역 페이지'));
  expect(first.getAllByRole('button')).toHaveLength(7);
  expect(first.getByLabelText('이전 페이지')).toBeDisabled();
  fireEvent.click(first.getByText('201'));
  const last = within(await screen.findByLabelText('결제 내역 페이지'));
  expect(last.getByText('201')).toHaveAttribute('aria-current', 'page');
  expect(last.getByLabelText('다음 페이지')).toBeDisabled();
  fireEvent.click(last.getByLabelText('이전 페이지'));
  expect(await screen.findByText('200')).toHaveAttribute('aria-current', 'page');
  fireEvent.click(screen.getByText('룸서비스', { selector: 'button' }));
  fireEvent.click(await screen.findByText(exportLabel));
  expect(await screen.findByRole('alert')).toHaveTextContent('선택한 구분의 내역');
  expect(screen.getByText('1')).toHaveAttribute('aria-current', 'page');
});
