/* eslint-disable react-hooks/exhaustive-deps, no-unused-vars */
// src/features/chat/hooks/useChat.js
import { useState, useCallback, useRef, useEffect } from 'react';
import {
  loadHistory,
  saveHistory,
  clearHistory,
  sendToGemini,
  sendToBackend,
  createOrderForm,
  SYSTEM_PROMPT,
} from '../api/chatApi';
import { HISTORY_WINDOW, SPACE_BOOKING_QUESTION } from '../config/chatConfig';
import { reservationApi } from '../../reservation/api/reservationApi';
import { newRequestId } from '../../../shared/utils/requestId';
import { documentDownloadMessage, downloadDocument } from '../api/downloadDocument';
import { orderFormRegenerationMessage } from '../api/orderFormApi';

function spaceBookingActions(recommendations, criteria) {
  const bookingActions = [];
  for (const option of Array.isArray(recommendations) ? recommendations : []) {
    const { space_id: spaceId, building_id: buildingId, space_name: spaceName,
      start_at: startAt, end_at: endAt } = option ?? {};
    const localTime = /^\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2}/;
    if (!Number.isInteger(spaceId) || spaceId <= 0 || !Number.isInteger(buildingId) || buildingId <= 0 ||
        typeof startAt !== 'string' || typeof endAt !== 'string' ||
        !localTime.test(startAt) || !localTime.test(endAt) ||
        startAt.slice(0, 10) !== endAt.slice(0, 10) || startAt.slice(11, 16) >= endAt.slice(11, 16) ||
        (criteria?.date && startAt.slice(0, 10) !== criteria.date)) continue;
    bookingActions.push({
      type: 'space_reserve', spaceId, buildingId, startAt, endAt, people: criteria?.srNoPeople,
      label: `${spaceName || '공용공간'} · ${startAt.slice(0, 16).replace('T', ' ')}~${endAt.slice(11, 16)} 선택`,
    });
  }
  bookingActions.push({
    type: 'space_reserve', label: '예약 시간표 열기', date: criteria?.date, people: criteria?.srNoPeople,
  });
  return bookingActions;
}

export function speakText(text, rate, onEnd) {
  if (!text || !text.trim()) return;
  window.speechSynthesis.cancel();
  var utter = new SpeechSynthesisUtterance(text);
  utter.lang = 'ko-KR';
  utter.rate = rate || 1.4;
  if (onEnd) utter.onend = onEnd;
  window.speechSynthesis.speak(utter);
}

export function useChat(params) {
  var user = params.user;
  var geminiApiKey = params.geminiApiKey;
  var useBackend = params.useBackend || false;
  var userId = user ? user.userId || user.id || null : null;
  var userRole = user ? user.userRole || user.role || 'guest' : 'guest';

  var messagesState = useState(function () {
    return loadHistory(userId, userRole);
  });
  var messages = messagesState[0];
  var setMessages = messagesState[1];
  var inputState = useState('');
  var input = inputState[0];
  var setInput = inputState[1];
  var loadingState = useState(false);
  var loading = loadingState[0];
  var setLoading = loadingState[1];
  var errorState = useState(null);
  var error = errorState[0];
  var setError = errorState[1];
  var modeState = useState(null);
  var mode = modeState[0];
  var setMode = modeState[1];
  var listeningState = useState(false);
  var listening = listeningState[0];
  var setListening = listeningState[1];

  var bottomRef = useRef(null);
  var recognitionRef = useRef(null);
  var activeMode = useRef(null);
  var isSendingRef = useRef(false); // 중복 전송 방지
  const orderRequests = useRef(new WeakMap());
  var messagesRef = useRef([]); // 항상 최신 messages를 ref로 유지 (클로저 버그 방지)

  function normalizeBackendResult(result) {
    if (typeof result === 'string') {
      return { answer: result, metadata: {} };
    }
    if (!result || typeof result !== 'object') {
      return { answer: '응답을 받지 못했습니다.', metadata: {} };
    }
    return {
      answer: result.answer || '응답을 받지 못했습니다.',
      metadata: result.metadata || {},
    };
  }

  function buildActions(metadata) {
    if (!metadata || typeof metadata !== 'object') return [];
    var actions = [];
    if (
      Array.isArray(metadata.suggestions) &&
      metadata.suggestions.length > 0
    ) {
      actions.push({
        type: 'create_order_form',
        label: '발주서 제작하기',
      });
    }
    if (metadata.file_name) {
      actions.push({
        type: 'download_order_form',
        label: '발주서 다운로드',
        fileName: metadata.file_name,
      });
    }
    // ── 공용공간 예약 자동 선택 액션 ──────────────────────────────
    if (metadata.recommend_type === 'space_reserve' && metadata.space_id) {
      actions.push({
        type: 'space_reserve',
        label: '🛋️ 바로 예약하기',
        spaceId: metadata.space_id,
        buildingId: metadata.building_id,
        startAt: metadata.start_at,
        endAt: metadata.end_at,
      });
      actions.push({
        type: 'space_list',
        label: '📋 내 예약 조회',
      });
    }
    // ── 사전방문(투어) 예약 자동 선택 액션 ────────────────────────
    if (metadata.recommend_type === 'tour_reserve' && metadata.building_id) {
      actions.push({
        type: 'tour_reserve',
        label: '📅 바로 예약하기',
        buildingId: metadata.building_id,
        roomId: metadata.room_id,
        date: metadata.date,
        startAt: metadata.start_at,
        endAt: metadata.end_at,
      });
      actions.push({
        type: 'tour_list',
        label: '📋 예약 조회',
      });
    }
    return actions;
  }

  // userId가 바뀌면(로그인/로그아웃) 해당 사용자의 히스토리로 교체
  var prevUserIdRef = useRef(userId);
  useEffect(
    function () {
      if (prevUserIdRef.current !== userId) {
        // 이전 userId의 현재 메시지를 먼저 저장 (전환 전 히스토리 보존)
        var prevMessages = messagesRef.current;
        if (prevMessages.length > 0) {
          saveHistory(prevUserIdRef.current, userRole, prevMessages);
        }
        prevUserIdRef.current = userId;
        var loaded = loadHistory(userId, userRole);
        setMessages(loaded);
      }
    },
    [userId, userRole]
  );

  useEffect(
    function () {
      // messages가 비어있을 때는 저장하지 않음 (초기 렌더링 또는 userId 전환 시 덮어쓰기 방지)
      if (messages.length > 0) {
        saveHistory(userId, userRole, messages);
      }
    },
    [messages, userId, userRole]
  );
  // messagesRef를 항상 최신 messages로 동기화 (클로저 버그 방지)
  useEffect(
    function () {
      messagesRef.current = messages;
    },
    [messages]
  );
  useEffect(
    function () {
      if (bottomRef.current) {
        bottomRef.current.scrollIntoView({ behavior: 'smooth' });
      }
    },
    [messages, loading]
  );

  useEffect(
    function () {
      activeMode.current = mode;
      if (!mode) {
        stopRecognition();
        window.speechSynthesis.cancel();
        isSendingRef.current = false;
      }
    },
    [mode]
  );

  function stopRecognition() {
    if (recognitionRef.current) {
      try {
        recognitionRef.current.abort();
      } catch (e) {}
      recognitionRef.current = null;
    }
    setListening(false);
  }

  function startListening(currentMode) {
    if (!currentMode) return;
    var SpeechRecognition =
      window.SpeechRecognition || window.webkitSpeechRecognition;
    if (!SpeechRecognition) {
      setError('Chrome 또는 Edge 브라우저를 사용해주세요.');
      setMode(null);
      return;
    }

    // 이전 인식 정리
    if (recognitionRef.current) {
      try {
        recognitionRef.current.abort();
      } catch (e) {}
      recognitionRef.current = null;
    }

    var recognition = new SpeechRecognition();
    recognition.lang = 'ko-KR';
    recognition.interimResults = false;
    recognition.maxAlternatives = 1;
    recognitionRef.current = recognition;

    var handled = false; // onresult/onerror 중복 처리 방지

    recognition.onstart = function () {
      setListening(true);
    };

    recognition.onresult = function (e) {
      if (handled) return;
      handled = true;
      setListening(false);
      recognitionRef.current = null;

      var transcript = '';
      if (e.results && e.results[0] && e.results[0][0]) {
        transcript = e.results[0][0].transcript.trim();
      }

      // 의미없는 짧은 소음("아", "어" 등 2글자 이하) → 재시작
      if (!transcript || transcript.length <= 1) {
        if (activeMode.current) {
          setTimeout(function () {
            startListening(activeMode.current);
          }, 300);
        }
        return;
      }

      sendMessageInternal(transcript, currentMode);
    };

    recognition.onerror = function (e) {
      if (handled) return;
      handled = true;
      setListening(false);
      recognitionRef.current = null;

      if (e.error === 'no-speech' || e.error === 'audio-capture') {
        // 무음 또는 캡처 실패 → 재시작
        if (activeMode.current) {
          setTimeout(function () {
            startListening(activeMode.current);
          }, 400);
        }
      } else if (e.error !== 'aborted') {
        setError('음성 오류: ' + e.error);
        if (activeMode.current) {
          setTimeout(function () {
            startListening(activeMode.current);
          }, 1000);
        }
      }
    };

    recognition.onend = function () {
      // handled 안 된 경우 안전망 (브라우저가 onresult 없이 onend 호출할 때)
      if (!handled) {
        handled = true;
        setListening(false);
        recognitionRef.current = null;
        if (activeMode.current) {
          setTimeout(function () {
            startListening(activeMode.current);
          }, 300);
        }
      }
    };

    try {
      recognition.start();
    } catch (e) {
      setListening(false);
      recognitionRef.current = null;
    }
  }

  function sendMessageInternal(text, currentMode, bookingCriteria) {
    if (!text || !text.trim()) return;
    // 중복 전송 방지
    if (isSendingRef.current) return;
    isSendingRef.current = true;

    setError(null);
    const prompt = text.trim();
    const requestingSpaceRecommendation =
      useBackend && userRole === 'tenant' && prompt === SPACE_BOOKING_QUESTION;
    const content = requestingSpaceRecommendation && bookingCriteria
      ? `${prompt} · ${bookingCriteria.date} · ${bookingCriteria.srNoPeople}명`
      : prompt;
    var userMsg = { role: 'user', content, ts: Date.now() };

    // messages를 함수형 업데이트로 처리해서 최신값 보장
    setMessages(function (prev) {
      return prev.concat([userMsg]);
    });
    setLoading(true);

    var promise;
    if (requestingSpaceRecommendation) {
      promise = reservationApi.recommendSpaceSlot(bookingCriteria).catch(() => ({
        answer: '공용공간 추천을 불러오지 못했습니다. 예약 시간표에서 직접 선택할 수 있습니다.',
      }));
    } else if (useBackend) {
      promise = sendToBackend(
        text.trim(),
        userId,
        userRole,
        messagesRef.current
      );
    } else {
      if (!geminiApiKey) {
        setError('API 키가 설정되지 않았습니다.');
        setLoading(false);
        isSendingRef.current = false;
        if (activeMode.current)
          setTimeout(function () {
            startListening(activeMode.current);
          }, 400);
        return;
      }
      // 현재 messages ref 없이 최신 히스토리 사용
      promise = sendToGemini(
        geminiApiKey,
        SYSTEM_PROMPT,
        messages.slice(-HISTORY_WINDOW),
        text.trim()
      );
    }

    promise
      .then(function (result) {
        var normalized = normalizeBackendResult(result);
        var actions = requestingSpaceRecommendation
          ? spaceBookingActions(normalized.metadata.recommendations, bookingCriteria)
          : buildActions(normalized.metadata);
        var buttons =
          typeof result === 'object' && result !== null
            ? result.buttons || []
            : [];

        // 단 한 번만 추가
        setMessages(function (prev) {
          return prev.concat([
            {
              role: 'assistant',

              content: normalized.answer,
              buttons: buttons,
              ts: Date.now(),
              metadata: normalized.metadata,
              actions: actions,
            },
          ]);
        });
        setLoading(false);
        isSendingRef.current = false;

        if (currentMode === 'blind') {
          // 시각장애인 모드: TTS 자동 → 끝나면 재시작
          speakText(normalized.answer, 1.4, function () {
            if (activeMode.current === 'blind') {
              setTimeout(function () {
                startListening('blind');
              }, 400);
            }
          });
        } else if (currentMode === 'voice') {
          // 일반 음성: TTS 없이 바로 재시작
          setTimeout(function () {
            if (activeMode.current === 'voice') {
              startListening('voice');
            }
          }, 400);
        }
      })
      .catch(function (e) {
        setError(e && e.message ? e.message : '오류가 발생했습니다.');
        setLoading(false);
        isSendingRef.current = false;
        if (activeMode.current) {
          setTimeout(function () {
            startListening(activeMode.current);
          }, 1000);
        }
      });
  }

  var sendMessage = useCallback(
    function (text, bookingCriteria) {
      var trimmed = (text != null ? text : input).trim();
      if (!trimmed) return;
      setInput('');
      isSendingRef.current = false; // 텍스트 전송은 항상 허용
      sendMessageInternal(trimmed, null, bookingCriteria);
    },
    [input, geminiApiKey, useBackend, userId, userRole]
  );

  var speakMessage = useCallback(function (text) {
    speakText(text, 1.4);
  }, []);

  var setVoiceMode = useCallback(
    function (newMode) {
      if (mode === newMode) {
        setMode(null);
      } else {
        isSendingRef.current = false;
        setMode(newMode);
        setTimeout(function () {
          startListening(newMode);
        }, 200);
      }
    },
    [mode]
  );

  var exitMode = useCallback(function () {
    setMode(null);
  }, []);

  var clear = useCallback(
    function () {
      clearHistory(userId);
      setMessages([]);
      setError(null);
      setMode(null);
      window.speechSynthesis.cancel();
      isSendingRef.current = false;
    },
    [userId]
  );

  var handleAction = useCallback(
    function (msg, action) {
      if (!action || !msg || msg.role !== 'assistant') return;
      if (action.type === 'download_order_form' && action.fileName) {
        downloadDocument('/api/ai/payment/order-form/download/' + encodeURIComponent(action.fileName))
          .catch((error) => setError(documentDownloadMessage(error, '발주서를 다운로드할 수 없습니다.')));
        return;
      }

      if (action.type === 'create_order_form') {
        var metadata = msg.metadata || {};
        var approvedItems = Array.isArray(metadata.suggestions)
          ? metadata.suggestions
          : [];
        if (!approvedItems.length) return;
        let order = orderRequests.current.get(msg);
        const recoverFirst = Boolean(order);
        if (!order) {
          order = { requestId: newRequestId(), pending: false };
          orderRequests.current.set(msg, order);
        }
        if (order.pending || order.completed) return;
        order.pending = true;

        setLoading(true);
        createOrderForm(
          {
            buildingId: metadata.building_id || null,
            month: metadata.month || null,
            requestId: order.requestId,
            approvedItems: approvedItems,
          },
          userId,
          { recoverFirst }
        )
          .then(function (result) {
            var normalized = normalizeBackendResult(result);
            order.completed = Boolean(normalized.metadata?.file_name);
            var buttons =
              typeof result === 'object' && result !== null
                ? result.buttons || []
                : [];

            setMessages(function (prev) {
              return prev.concat([
                {
                  role: 'assistant',
                  content: normalized.answer,
                  buttons: buttons,
                  ts: Date.now(),
                  metadata: normalized.metadata,
                  actions: buildActions(normalized.metadata),
                },
              ]);
            });
          })
          .catch(function (e) {
            const regenerationMessage = orderFormRegenerationMessage(e);
            if (regenerationMessage) {
              orderRequests.current.delete(msg);
              setError(regenerationMessage);
              return;
            }
            setError(
              e && e.message ? e.message : '발주서 생성 중 오류가 발생했습니다.'
            );
          })
          .finally(function () {
            order.pending = false;
            setLoading(false);
          });
      }
    },
    [userId]
  );

  return {
    messages: messages,
    input: input,
    setInput: setInput,
    loading: loading,
    error: error,
    sendMessage: sendMessage,
    clear: clear,
    bottomRef: bottomRef,
    userRole: userRole,
    mode: mode,
    listening: listening,
    setVoiceMode: setVoiceMode,
    exitMode: exitMode,
    speakMessage: speakMessage,
    handleAction: handleAction,
  };
}
