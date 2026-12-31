import React from 'react';
import { act, fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { api } from '../../../app/http/axiosInstance';
import AdminChatBot from './AdminChatBot';

vi.mock('../../../app/http/axiosInstance', () => ({ api: { get: vi.fn(), post: vi.fn() } }));

beforeEach(() => {
  Element.prototype.scrollIntoView = vi.fn();
  vi.resetAllMocks();
});

afterEach(() => {
  vi.useRealTimers();
  localStorage.clear();
});

it('displays the Spring alert once per Seoul date', async () => {
  vi.useFakeTimers({ toFake: ['Date'] });
  vi.setSystemTime(new Date('2026-12-02T15:30:00Z'));
  const key = 'uniplace_stock_alert_seen_fixture-admin';
  const message = '테스트 상품 재고 부족';
  localStorage.setItem(key, '2026-12-02');
  api.get.mockResolvedValue({ data: { success: true, data: { alert: message } } });
  render(<MemoryRouter><AdminChatBot user={{ userId: 'fixture-admin' }} /></MemoryRouter>);

  fireEvent.click(screen.getByRole('button', { name: '관리자 AI 챗봇' }));
  expect(await screen.findByText(message)).toBeInTheDocument();
  expect(localStorage.getItem(key)).toBe('2026-12-03');
  expect(api.get).toHaveBeenCalledWith('/ai/admin/stock-alerts');

  fireEvent.click(screen.getByRole('button', { name: '챗봇 닫기' }));
  await act(async () => fireEvent.click(screen.getByRole('button', { name: '관리자 AI 챗봇' })));
  expect(api.get).toHaveBeenCalledTimes(2);
  expect(screen.getAllByText(message)).toHaveLength(1);
});

function chat(userId = 'fixture-admin') {
  return <MemoryRouter><AdminChatBot user={{ userId }} /></MemoryRouter>;
}

function openChat() {
  fireEvent.click(screen.getByRole('button', { name: '관리자 AI 챗봇' }));
}

const alertResponse = (alert) => ({ data: { data: { alert } } });

it('removes legacy alerts while preserving chat messages and sends only the conversation', async () => {
  const key = 'uniplace_admin_chat_history';
  const message = { role: 'user', content: '이전 질문', ts: Date.now() };
  localStorage.setItem(key, JSON.stringify({
    'fixture-admin': [message, { role: 'assistant', content: '이전 알림', ts: Date.now(), isAlert: true }],
    'other': [message],
  }));
  api.get.mockResolvedValue(alertResponse('새 재고 알림'));
  api.post.mockResolvedValue({ data: { data: { answer: '조회 완료' } } });
  render(chat());
  openChat();
  expect(await screen.findByText('새 재고 알림')).toBeInTheDocument();
  expect(screen.queryByText('이전 알림')).not.toBeInTheDocument();
  expect(JSON.parse(localStorage.getItem(key))).toEqual({ 'fixture-admin': [message], other: [message] });
  fireEvent.change(screen.getByRole('textbox'), { target: { value: '새 질문' } });
  fireEvent.click(screen.getByRole('button', { name: '전송' }));
  expect(await screen.findByText('조회 완료')).toBeInTheDocument();
  expect(api.post.mock.calls[0][1].slots.history).toEqual([{ role: 'user', content: '이전 질문' }]);
  expect(localStorage.getItem(key)).not.toContain('알림');
});

it('discards an old alert before reopening and does not restore it on access denial', async () => {
  api.get.mockResolvedValueOnce(alertResponse('비공개 재고')).mockRejectedValueOnce({ response: { status: 403 } });
  render(chat());
  openChat();
  expect(await screen.findByText('비공개 재고')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: '챗봇 닫기' }));
  await act(async () => openChat());
  expect(screen.queryByText('비공개 재고')).not.toBeInTheDocument();
});

it('hides an alert immediately when a chat request loses administrator access', async () => {
  api.get.mockResolvedValue(alertResponse('관리자 재고'));
  api.post.mockRejectedValue({ response: { status: 403 } });
  render(chat());
  openChat();
  expect(await screen.findByText('관리자 재고')).toBeInTheDocument();
  fireEvent.change(screen.getByRole('textbox'), { target: { value: '문의' } });
  await act(async () => fireEvent.click(screen.getByRole('button', { name: '전송' })));
  expect(screen.queryByText('관리자 재고')).not.toBeInTheDocument();
});

it('ignores a delayed response after switching accounts and never shares an anonymous history', async () => {
  const pending = Promise.withResolvers();
  api.get.mockReturnValueOnce(pending.promise).mockResolvedValueOnce(alertResponse('두 번째 계정'));
  const view = render(chat('first'));
  openChat();
  view.rerender(chat('second'));
  openChat();
  expect(await screen.findByText('두 번째 계정')).toBeInTheDocument();
  await act(async () => pending.resolve(alertResponse('첫 번째 계정')));
  expect(screen.queryByText('첫 번째 계정')).not.toBeInTheDocument();
  expect(localStorage.getItem('uniplace_stock_alert_seen_first')).toBeNull();
  view.rerender(chat(null));
  expect(screen.queryByRole('button', { name: '관리자 AI 챗봇' })).not.toBeInTheDocument();
});

it('discards responses crossing Seoul midnight and expires a displayed alert at midnight', async () => {
  vi.useFakeTimers({ toFake: ['Date', 'setTimeout', 'clearTimeout'] });
  vi.setSystemTime(new Date('2026-12-02T14:59:59Z'));
  const pending = Promise.withResolvers();
  api.get.mockReturnValueOnce(pending.promise).mockResolvedValueOnce(alertResponse('오늘의 재고'));
  render(chat());
  openChat();
  await act(async () => {
    vi.advanceTimersByTime(1000);
    pending.resolve(alertResponse('어제의 재고'));
  });
  expect(screen.queryByText('어제의 재고')).not.toBeInTheDocument();
  expect(localStorage.getItem('uniplace_stock_alert_seen_fixture-admin')).toBeNull();
  fireEvent.click(screen.getByRole('button', { name: '챗봇 닫기' }));
  await act(async () => openChat());
  expect(screen.getByText('오늘의 재고')).toBeInTheDocument();
  act(() => vi.advanceTimersByTime(86400000));
  expect(screen.queryByText('오늘의 재고')).not.toBeInTheDocument();
});

async function showPriceReport(fields) {
  const report = {
    __type: 'price_report',
    target_room: { current_price_wan: 55, rent_type: 'monthly_rent' },
    market: { min: 40, max: 80, avg: 60, sample_count: 17 },
    recommendation: { low: 50, optimal: 55, high: 60, confidence: 'medium' },
    search_params: { radius_km: 3 },
    ...fields,
  };
  const answer = `__PRICE_REPORT__${JSON.stringify(report)}__END_PRICE_REPORT__`;
  api.get.mockResolvedValue(alertResponse(null));
  api.post.mockResolvedValue({ data: { data: { answer } } });
  render(chat());
  openChat();
  fireEvent.change(screen.getByRole('textbox'), { target: { value: '시세 분석' } });
  fireEvent.click(screen.getByRole('button', { name: '전송' }));
  await screen.findByText('주변 시세 분석 리포트');
}

it('labels sources only for displayed records and distinguishes the analytical sample', async () => {
  await showPriceReport({
    total_collected: 18,
    listings: Array.from({ length: 12 }, (_, i) => ({
      source: i ? '국토부실거래(오피스텔)' : '국토부실거래(아파트)',
      monthly_rent_wan: 40, deposit_wan: 0, deal_month: '202612',
    })),
  });
  expect(screen.getByText('수집 18건 · 분석 17건 · 표시 12건')).toBeInTheDocument();
  expect(screen.getByText('표시 자료 출처 · 국토부 실거래가')).toBeInTheDocument();
  expect(screen.queryByText(/직방|다방|반경|3km/)).not.toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: /비교 자료 12건/ }));
  expect(screen.getAllByText('2026.12 실거래')).toHaveLength(12);
  expect(screen.getByText('국토부실거래(아파트)')).toBeInTheDocument();
  expect(screen.getAllByText('월 40만 / 보증 0만')).toHaveLength(12);
});

it('keeps legacy sources distinct without inferring a transaction from a missing photo', async () => {
  await showPriceReport({
    listings: [
      { source: '직방', is_realtime: true, deal_month: '202611', deposit_wan: null, monthly_rent_wan: 50 },
      { source: '다방', deal_month: '202613' },
      { source: '  ' },
      { source: null },
    ],
  });
  expect(screen.getByText('표시 자료 출처 · 직방, 다방, 출처 미확인')).toBeInTheDocument();
  expect(screen.getByText('분석 17건 · 표시 4건')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: /비교 자료 4건/ }));
  expect(screen.getByText('현재 매물')).toBeInTheDocument();
  expect(screen.getByText('월 50만 / 보증 미확인')).toBeInTheDocument();
  expect(screen.getAllByText('출처 미확인')).toHaveLength(2);
  expect(screen.queryByText(/undefined|null|실거래/)).not.toBeInTheDocument();
});

it('keeps the reported collection count when there are no displayable records', async () => {
  await showPriceReport({ total_collected: 17, listings: [null] });
  expect(screen.getByText('수집 17건 · 분석 17건 · 표시 0건')).toBeInTheDocument();
  expect(screen.queryByText(/표시 자료 출처/)).not.toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: /비교 자료 0건/ }));
  expect(screen.getByText('표시할 비교 자료가 없습니다.')).toBeInTheDocument();
});

it('compares like-for-like monthly equivalents when provided by the report', async () => {
  await showPriceReport({
    recommendation: { low: 60, high: 70, optimal: 65, current_equiv_wan: 64.5 },
  });
  expect(screen.getByText('현재 환산 월세')).toBeInTheDocument();
  expect(screen.getByText('64.5만')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: /근거표/ }));
  expect(screen.getByRole('cell', { name: '현재 환산 월세' })).toBeInTheDocument();
  expect(screen.getByRole('cell', { name: '64.5' })).toBeInTheDocument();
});

it('omits an unavailable monthly equivalent from both comparisons', async () => {
  await showPriceReport({
    recommendation: { low: 60, high: 70, optimal: 65, verdict: 'unknown' },
  });
  expect(screen.queryByText('현재 임대료')).not.toBeInTheDocument();
  expect(screen.queryByText('현재가')).not.toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: /근거표/ }));
  expect(screen.queryByText('현재 임대료')).not.toBeInTheDocument();
});

it('keeps a recommended range below a flat sample visible and links only web listings', async () => {
  await showPriceReport({
    market: { min: 60, max: 60, avg: 60, sample_count: 2 },
    recommendation: { low: 41, high: 47, optimal: 44, current_equiv_wan: 55 },
    listings: [
      { source: '직방', listing_url: 'https://example.com/room/1' },
      { source: '미상', listing_url: 'javascript:void(0)' },
    ],
  });
  expect(screen.getByText('41만원')).toBeInTheDocument();
  expect(screen.getByText('60만원')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: /비교 자료 2건/ }));
  expect(screen.getByRole('link', { name: /직방/ })).toHaveAttribute('href', 'https://example.com/room/1');
  expect(screen.queryByRole('link', { name: /미상/ })).not.toBeInTheDocument();
});
