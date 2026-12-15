/* eslint-disable react-hooks/exhaustive-deps, no-unused-vars */
// src/features/chat/api/chatApi.js
// Spring 백엔드 연동 (intent 분류는 AI 서버가 LLM으로 자동 처리)

import { api } from '../../../app/http/axiosInstance';
import { requestOrderForm } from './orderFormApi';
import {
  HISTORY_STORAGE_KEY,
  HISTORY_WINDOW,
  RETENTION_DAYS,
  FOLLOW_UP_PATTERN,
} from '../config/chatConfig';

const STORAGE_KEY = HISTORY_STORAGE_KEY;

function getRetentionDays(userRole) {
  return RETENTION_DAYS[userRole] !== undefined ? RETENTION_DAYS[userRole] : 1;
}

// ── 대화기록 로드 ─────────────────────────────────────────
export function loadHistory(userId, userRole) {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (!raw) return [];
    const all = JSON.parse(raw);
    const key = userId != null ? String(userId) : 'guest';
    const entry = all[key];
    const records = Array.isArray(entry) ? entry : entry?.role === userRole ? entry.messages : [];
    const retentionMs = getRetentionDays(userRole) * 24 * 60 * 60 * 1000;
    const now = Date.now();
    return records.filter(function (msg) {
      return now - msg.ts < retentionMs;
    });
  } catch (e) {
    return [];
  }
}

// ── 대화기록 저장 ─────────────────────────────────────────
export function saveHistory(userId, userRole, messages) {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    const all = raw ? JSON.parse(raw) : {};
    const key = userId != null ? String(userId) : 'guest';
    const retentionMs = getRetentionDays(userRole) * 24 * 60 * 60 * 1000;
    const now = Date.now();
    all[key] = {
      role: userRole,
      messages: messages.filter(function (m) {
        return now - m.ts < retentionMs;
      }),
    };
    localStorage.setItem(STORAGE_KEY, JSON.stringify(all));
  } catch (e) {}
}

// ── 대화기록 삭제 ─────────────────────────────────────────
export function clearHistory(userId) {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (!raw) return;
    const all = JSON.parse(raw);
    const key = userId != null ? String(userId) : 'guest';
    delete all[key];
    localStorage.setItem(STORAGE_KEY, JSON.stringify(all));
  } catch (e) {}
}

// prompt + 대화 맥락 전송 → AI 서버가 LLM으로 intent를 자동 분류하여 처리
export async function sendToBackend(prompt, userId, userSegment, history) {
  var recentHistory = Array.isArray(history)
    ? history.slice(-HISTORY_WINDOW).map(function (m) {
        return { role: m.role, content: m.content };
      })
    : [];

  // ── 맥락 기반 슬롯 자동 추출 ──────────────────────────────
  // 후속 질문("~는요", "~도요") 처리: 이전 대화에서 언급된 건물명 등을 자동 인계
  var contextSlots = extractContextSlots(prompt, recentHistory);

  var res = await api.post('/ai/chat/agent-chatbot', {
    intent: 'AI_AGENT_CHATBOT',
    prompt: prompt,
    userId: userId != null ? userId : null,
    userSegment: userSegment != null ? userSegment : 'GENERAL',
    slots: {
      ...contextSlots,
      // history를 slots 최상위에 노출 → Python intent_classifier가 바로 접근 가능
      history: recentHistory,
    },
  });
var data = res && res.data && res.data.data ? res.data.data : {};
var metadata = data.metadata || {};
var buttons = Array.isArray(metadata.action_buttons)
  ? metadata.action_buttons
  : [];

return {
  answer: data.answer || '응답을 받지 못했습니다.',
  metadata,
  buttons,
};
}

export async function createOrderForm(payload, userId, options) {
  var data = await requestOrderForm({
    userId: userId != null ? String(userId) : null,
    requestId: payload?.requestId,
    buildingId: payload && payload.buildingId != null ? payload.buildingId : null,
    month: payload && payload.month ? payload.month : null,
    approved: true,
    approvedItems:
      payload && Array.isArray(payload.approvedItems)
        ? payload.approvedItems
        : [],
    supplierName: payload && payload.supplierName ? payload.supplierName : null,
    supplierContact:
      payload && payload.supplierContact ? payload.supplierContact : null,
  }, options);

  var metadata = data.metadata || {};
  var buttons = Array.isArray(metadata.action_buttons)
    ? metadata.action_buttons
    : [];

  return {
    answer: data.answer || '발주서가 생성되었습니다.',
    metadata,
    buttons,
  };
}

// ── 대화 맥락에서 슬롯 자동 추출 ──────────────────────────────
// 후속 질문에서 건물명을 직접 추출하거나 이전 AI 답변에서 인계
// 건물명 추출은 백엔드(DB 목록 기반)에서 처리하므로
// 프론트는 원문 prompt + history를 그대로 전달하는 역할만 담당
function extractContextSlots(prompt, history) {
  var slots = {};

  // 후속 질문 패턴 감지 — config의 FOLLOW_UP_PATTERN 사용 (하드코딩 없음)
  var isFollowUp = FOLLOW_UP_PATTERN.test(prompt);
  if (!isFollowUp) return slots;

  // 후속 질문이면 이전 대화 전체를 context_prompt로 전달
  // → 백엔드(BuildingListUseCase 등)가 DB 건물명 목록과 비교해 정확히 매칭
  var lastAssistant = '';
  for (var i = history.length - 1; i >= 0; i--) {
    if (history[i].role === 'assistant') {
      lastAssistant = history[i].content || '';
      break;
    }
  }
  if (lastAssistant) {
    slots['context_prompt'] = lastAssistant;
  }

  return slots;
}
