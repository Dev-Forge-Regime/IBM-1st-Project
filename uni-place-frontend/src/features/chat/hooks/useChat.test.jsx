import { act, cleanup, renderHook } from '@testing-library/react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { sendToBackend } from '../api/chatApi';
import { useChat } from './useChat';
import { reservationApi } from '../../reservation/api/reservationApi';
import { SPACE_BOOKING_QUESTION } from '../config/chatConfig';

vi.mock('../../reservation/api/reservationApi', () => ({ reservationApi: { recommendSpaceSlot: vi.fn() } }));

vi.mock('../api/chatApi', () => ({
  loadHistory: () => [],
  saveHistory: vi.fn(),
  clearHistory: vi.fn(),
  sendToBackend: vi.fn(),
  createOrderForm: vi.fn(),
}));

let recognizers;
let speechSynthesis;

beforeEach(() => {
  vi.useFakeTimers();
  sendToBackend.mockReset();
  recognizers = [];
  speechSynthesis = { cancel: vi.fn(), speak: vi.fn() };
  vi.stubGlobal('speechSynthesis', speechSynthesis);
  vi.stubGlobal('SpeechSynthesisUtterance', class {});
  vi.stubGlobal('SpeechRecognition', class {
    constructor() {
      recognizers.push(this);
      this.abort = vi.fn();
    }

    start() {
      this.onstart();
    }
  });
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  vi.useRealTimers();
});

function renderChat() {
  return renderHook(() => useChat({ user: { userId: 'fixture-tenant' } }));
}

function advance(milliseconds) {
  act(() => vi.advanceTimersByTime(milliseconds));
}

it('cancels a pending microphone start when the user exits', () => {
  const { result } = renderChat();
  act(() => result.current.setVoiceMode('voice'));
  act(() => result.current.exitMode());
  advance(200);

  expect(result.current.mode).toBeNull();
  expect(recognizers).toHaveLength(0);
});

it('ignores old recognition events after switching modes and aborts on unmount', () => {
  const { result, unmount } = renderChat();
  act(() => result.current.setVoiceMode('voice'));
  advance(200);
  const oldRecognizer = recognizers[0];

  act(() => result.current.setVoiceMode('blind'));
  expect(oldRecognizer.abort).toHaveBeenCalledOnce();
  advance(200);
  act(() => {
    oldRecognizer.onend();
    oldRecognizer.onresult({ results: [[{ transcript: '이전 모드 입력' }]] });
  });
  advance(1000);

  expect(result.current.listening).toBe(true);
  expect(recognizers).toHaveLength(2);
  expect(sendToBackend).not.toHaveBeenCalled();
  unmount();
  expect(recognizers[1].abort).toHaveBeenCalledOnce();
});

it('retries silence but stops listening after microphone access is denied', () => {
  const { result } = renderChat();
  act(() => result.current.setVoiceMode('voice'));
  advance(200);
  act(() => recognizers[0].onerror({ error: 'no-speech' }));
  advance(400);
  expect(result.current.listening).toBe(true);

  act(() => recognizers[1].onerror({ error: 'not-allowed' }));
  advance(2000);
  expect(result.current.mode).toBeNull();
  expect(result.current.listening).toBe(false);
  expect(result.current.error).toContain('마이크 권한');
  expect(recognizers).toHaveLength(2);
});

it('does not read an old answer aloud after the user exits and opens the same mode again', async () => {
  let resolveAnswer;
  sendToBackend.mockReturnValueOnce(new Promise((resolve) => {
    resolveAnswer = resolve;
  }));
  const { result } = renderChat();
  act(() => result.current.setVoiceMode('blind'));
  advance(200);
  act(() => recognizers[0].onresult({ results: [[{ transcript: '안녕하세요' }]] }));

  act(() => result.current.exitMode());
  act(() => result.current.setVoiceMode('blind'));
  advance(200);
  await act(async () => resolveAnswer({ answer: '이전 모드 응답' }));
  advance(1000);

  expect(speechSynthesis.speak).not.toHaveBeenCalled();
  expect(result.current.messages.at(-1).content).toBe('이전 모드 응답');
  expect(result.current.listening).toBe(true);
  expect(recognizers).toHaveLength(2);
});

it('offers only complete booking ranges on the requested Seoul day', async () => {
  vi.setSystemTime(new Date('2027-01-04T00:00:00Z'));
  const room = { space_id: 3, building_id: 1, space_name: '회의실' };
  reservationApi.recommendSpaceSlot.mockResolvedValueOnce({ metadata: { recommendations: [
    { ...room, start_at: '2027-01-04T23:00Z', end_at: '2027-01-05T01:00Z' },
    { ...room, start_at: '2027-01-05T16:00Z', end_at: '2027-01-05T18:00Z' },
    { ...room, start_at: '2027-01-05T10:00', end_at: '2027-01-05T12:00oops' },
  ] } });
  const { result } = renderHook(() => useChat({ user: { userId: 'fixture-tenant', userRole: 'tenant' } }));
  await act(async () => result.current.sendMessage(SPACE_BOOKING_QUESTION, { date: '2027-01-05', srNoPeople: 2 }));
  expect(result.current.messages.at(-1).actions).toEqual([
    expect.objectContaining({ label: '회의실 · 2027-01-05 08:00~10:00 선택', people: 2 }),
    expect.objectContaining({ label: '예약 시간표 열기' }),
  ]);
});

it('carries the date and party size on structured chat actions without using a conflicting slot', async () => {
  sendToBackend.mockResolvedValueOnce({ answer: '예약 가능 시간', metadata: {
    recommend_type: 'space_reserve', building_id: '2', space_id: 4, sr_no_people: 5, date: '2027-01-06',
    start_at: '2027-01-04T23:00Z', end_at: '2027-01-05T01:00Z',
  } });
  const { result } = renderChat();
  await act(async () => result.current.sendMessage('공용공간 이용 안내'));
  const [reserve, list] = result.current.messages.at(-1).actions;
  expect(reserve).toMatchObject({ type: 'space_reserve', buildingId: 2, spaceId: 4, people: 5, date: '2027-01-06' });
  expect(reserve.startAt).toBeUndefined();
  expect(reserve.endAt).toBeUndefined();
  expect(list.type).toBe('space_list');
});
