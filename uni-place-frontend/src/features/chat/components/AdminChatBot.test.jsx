import React from 'react';
import { act, fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, expect, it, vi } from 'vitest';
import { api } from '../../../app/http/axiosInstance';
import AdminChatBot from './AdminChatBot';

vi.mock('../../../app/http/axiosInstance', () => ({ api: { get: vi.fn() } }));

afterEach(() => {
  vi.useRealTimers();
  localStorage.clear();
});

it('displays the Spring alert once per Seoul date', async () => {
  Element.prototype.scrollIntoView = vi.fn();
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
