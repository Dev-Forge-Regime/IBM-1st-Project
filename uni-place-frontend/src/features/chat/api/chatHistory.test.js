import { beforeEach, expect, it, vi } from 'vitest';
import { loadHistory, saveHistory } from './chatApi';
import { HISTORY_STORAGE_KEY } from '../config/chatConfig';

vi.mock('../../../app/http/axiosInstance', () => ({ api: {} }));

beforeEach(() => localStorage.clear());

it('restores the same account and role without sharing resident policies after a role change', () => {
  const residentMessages = [{ role: 'assistant', content: '입주자 전용 기준', ts: Date.now() }];
  saveHistory('resident', 'tenant', residentMessages);
  expect(loadHistory('resident', 'tenant')).toEqual(residentMessages);
  expect(loadHistory('resident', 'user')).toEqual([]);
  expect(loadHistory('another-account', 'tenant')).toEqual([]);
});

it('can read existing chat data and records its account role on the next save', () => {
  const existing = [{ role: 'assistant', content: '이용 안내', ts: Date.now() }];
  localStorage.setItem(HISTORY_STORAGE_KEY, JSON.stringify({ resident: existing }));
  expect(loadHistory('resident', 'tenant')).toEqual(existing);
  saveHistory('resident', 'tenant', existing);
  expect(loadHistory('resident', 'tenant')).toEqual(existing);
  expect(loadHistory('resident', 'user')).toEqual([]);
});
