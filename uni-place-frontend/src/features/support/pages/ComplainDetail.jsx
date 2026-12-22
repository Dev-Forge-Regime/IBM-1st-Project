import React, { useEffect, useRef, useState } from 'react';
import { useParams, useNavigate, useLocation } from 'react-router-dom';
import { supportApi } from '../api/supportApi';
import SupportAttachments from '../components/SupportAttachments';
import withSupportSession from '../components/withSupportSession';
import styles from './Support.module.css';

const REPLY_LIMIT = 2000;

const STATUS_MAP = {
  received: '접수완료',
  in_progress: '처리중',
  resolved: '처리완료',
};

const IMPORTANCE_MAP = {
  high: { label: '긴급', color: '#e55353', bg: '#fff0f0' },
  medium: { label: '보통', color: '#f0952a', bg: '#fff7ee' },
  low: { label: '낮음', color: '#8c8c8c', bg: '#f5f5f5' },
};

export default withSupportSession(ComplainDetail, '민원 접수');

function ComplainDetail({ role, user }) {
  const { id } = useParams();
  const navigate = useNavigate();
  const location = useLocation();
  const complainListPath = location.pathname.startsWith('/admin/')
    ? '/admin/support/complain'
    : '/support/complain';

  const [data, setData] = useState(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState(null);

  const [statusDraft, setStatusDraft] = useState(null);
  const [replyDraft, setReplyDraft] = useState(null);
  const [pending, setPending] = useState(null);
  const [feedback, setFeedback] = useState(null);
  const activeRequest = useRef(null);
  useEffect(() => () => activeRequest.current?.abort(), []);

  const isAdmin = role === 'admin';
  const isTenant = role === 'tenant';
  const isOwner = isTenant && data?.userId === user?.userId;
  const canEdit = isAdmin || isOwner;
  const canDelete = isAdmin || isOwner;

  useEffect(() => {
    const request = new AbortController();
    const { signal } = request;
    const loadDetail = async () => {
      try {
        const res = await supportApi.getComplainDetail(id, signal);
        if (signal.aborted) return;
        setData(res);
      } catch (err) {
        if (signal.aborted) return;
        if (Number(err?.status) === 404) {
          navigate(complainListPath, { replace: true });
          return;
        }
        setError(err.message || '민원 정보를 불러오지 못했습니다.');
      } finally {
        if (!signal.aborted) setLoading(false);
      }
    };
    loadDetail();
    return () => request.abort();
  }, [id, complainListPath, navigate]);

  if (loading) return <div style={{ padding: 24 }}>로딩중...</div>;
  if (error)
    return (
      <div role="alert" style={{ padding: 24, color: 'red' }}>
        {error}
      </div>
    );
  if (!data) return null;
  if (!isAdmin && data.userId !== user.userId)
    return <p role="alert">본인의 민원만 확인할 수 있습니다.</p>;

  const handleDelete = async () => {
    if (!window.confirm('민원을 삭제하시겠습니까?')) return;
    try {
      await supportApi.deleteComplain(id);
      navigate(complainListPath);
    } catch (e) {
      alert(e.message || '삭제에 실패했습니다.');
    }
  };

  const statusValue = statusDraft ?? data.compSt;
  const savedReply = data.replyCk === 'Y' ? (data.replyCtnt?.trim() ?? '') : '';
  const hasReply = Boolean(savedReply);
  const replyCtnt = replyDraft ?? savedReply;
  const tooLong = replyCtnt.length > REPLY_LIMIT;
  const busy = pending !== null;
  const needsRefresh = Boolean(feedback?.refresh);
  const canSaveStatus = !busy && !needsRefresh && statusValue !== data.compSt;
  const canSaveReply =
    !busy &&
    !needsRefresh &&
    !tooLong &&
    replyCtnt.trim() !== '' &&
    replyCtnt.trim() !== savedReply;

  // Both edits depend on the last confirmed status. An outdated draft must
  // be reviewed against the latest answer before another write.
  const handleAction = async (action) => {
    if (!isAdmin || activeRequest.current) return;
    if (action === 'reply' && !canSaveReply) return;
    if (action === 'status' && !canSaveStatus) return;
    const controller = new AbortController();
    activeRequest.current = controller;
    const { signal } = controller;
    const target = action === 'refresh' ? feedback.target : action;
    setPending(action);
    if (action !== 'refresh') setFeedback(null);
    try {
      let updated;
      let message;
      if (action === 'refresh') {
        updated = await supportApi.getComplainDetail(id, signal);
        message =
          '최신 답변과 처리상태를 불러왔습니다. 변경 내용을 확인해 주세요.';
      } else if (action === 'status') {
        updated = await supportApi.updateComplainStatus(id, statusValue, {
          expectedCompSt: data.compSt,
          signal,
        });
        message = '민원 처리상태가 변경되었습니다.';
      } else {
        updated = await supportApi.createComplainReply(
          id,
          {
            replyCtnt: replyCtnt.trim(),
            compSt: statusValue,
            expectedCompSt: data.compSt,
            expectedReplyCtnt: data.replyCtnt ?? '',
          },
          signal
        );
        message = hasReply
          ? '답변이 수정되었습니다.'
          : '답변이 등록되었습니다.';
      }
      if (signal.aborted) return;
      if (
        updated?.compId !== data.compId ||
        !updated?.compSt ||
        (action === 'reply' &&
          (updated.replyCk !== 'Y' || !updated.replyCtnt?.trim()))
      )
        throw new Error('Incomplete complaint response');
      setData(updated);
      setStatusDraft(null);
      if (action === 'reply') setReplyDraft(null);
      if (
        action === 'status' &&
        replyDraft !== null &&
        updated.replyCtnt !== data.replyCtnt
      ) {
        // A concurrent answer can arrive with a successful status-only change.
        setFeedback({
          target,
          refresh: true,
          error: true,
          message:
            '처리상태를 변경했습니다. 다른 담당자가 수정한 최신 답변을 확인해 주세요.',
        });
      } else {
        setFeedback({ target, message });
      }
    } catch (e) {
      if (signal.aborted) return;
      if ([401, 403, 404].includes(e.status)) {
        setError('민원을 찾을 수 없거나 처리할 권한이 없습니다.');
        return;
      }
      if (e.status === 409 || e.errorCode === 'COMPLAIN_CHANGED') {
        setFeedback({
          target,
          refresh: true,
          error: true,
          message:
            '다른 관리자가 민원을 변경했습니다. 최신 답변과 처리상태를 확인해 주세요.',
        });
      } else {
        setFeedback({
          target,
          refresh: action === 'refresh',
          error: true,
          message:
            action === 'refresh'
              ? '최신 내용을 불러오지 못했습니다. 다시 시도해 주세요.'
              : '저장 결과를 확인하지 못했습니다. 다시 시도해 주세요.',
        });
      }
    } finally {
      activeRequest.current = null;
      if (!signal.aborted) setPending(null);
    }
  };

  const result = feedback && (
    <>
      <p role={feedback.error ? 'alert' : 'status'}>{feedback.message}</p>
      {needsRefresh && (
        <button
          className={styles.pageBtn}
          onClick={() => handleAction('refresh')}
          disabled={busy}
        >
          {pending === 'refresh' ? '불러오는 중...' : '최신 내용 확인'}
        </button>
      )}
    </>
  );

  return (
    <div className={styles.container}>
      {/* ── 민원 본문 카드 ── */}
      <div className={styles.card}>
        <div
          style={{
            display: 'flex',
            justifyContent: 'space-between',
            alignItems: 'flex-start',
            marginBottom: 8,
          }}
        >
          <h2 className={styles.cardTitle} style={{ margin: 0 }}>
            {data.compTitle}
          </h2>
          <span
            className={styles.statusBadge}
            style={
              data.compSt === 'resolved'
                ? { background: 'var(--highlight)' }
                : {}
            }
          >
            {STATUS_MAP[data.compSt] ?? data.compSt}
          </span>
        </div>

        <div className={styles.cardMeta} style={{ marginBottom: 8 }}>
          {data.createdAt ? data.createdAt.slice(0, 10) : '-'}
        </div>
        {isAdmin && (
          <div className={styles.cardMeta} style={{ marginBottom: 8 }}>
            작성자 ID: {data.userId || '-'}
          </div>
        )}

        {/* AI 중요도 표시 */}
        {isAdmin &&
          data.importance &&
          (() => {
            const imp = IMPORTANCE_MAP[data.importance];
            return imp ? (
              <div
                style={{
                  display: 'inline-flex',
                  alignItems: 'center',
                  gap: 8,
                  marginBottom: 16,
                  padding: '6px 14px',
                  borderRadius: 8,
                  background: imp.bg,
                  border: `1px solid ${imp.color}22`,
                }}
              >
                <span
                  style={{ fontWeight: 700, color: imp.color, fontSize: 13 }}
                >
                  AI 중요도: {imp.label}
                </span>
                {data.aiReason && (
                  <span style={{ color: 'var(--muted)', fontSize: 12 }}>
                    — {data.aiReason}
                  </span>
                )}
              </div>
            ) : null;
          })()}
        {(!isAdmin || !data.importance) && <div style={{ marginBottom: 16 }} />}

        <div style={{ lineHeight: 1.8, whiteSpace: 'pre-wrap' }}>
          {data.compCtnt}
        </div>

        <SupportAttachments
          parentType="COMPLAIN"
          parentId={Number(id)}
          canUpload={canEdit}
        />

        {/* 처리상태 변경 + 수정/삭제 버튼 (관리자/본인) */}
        {canEdit && (
          <>
            <div
              style={{
                marginTop: 20,
                display: 'flex',
                alignItems: 'center',
                gap: 8,
              }}
            >
              {isAdmin && (
                <>
                  <select
                    className={styles.formSelect}
                    aria-label="처리상태"
                    value={statusValue}
                    onChange={(e) => {
                      setStatusDraft(e.target.value);
                      setFeedback(null);
                    }}
                    disabled={busy || needsRefresh}
                    style={{ maxWidth: 180 }}
                  >
                    <option value="received">접수완료</option>
                    <option value="in_progress">처리중</option>
                    <option value="resolved">처리완료</option>
                  </select>
                  <button
                    className={styles.buttonPrimary}
                    onClick={() => handleAction('status')}
                    disabled={!canSaveStatus}
                  >
                    {pending === 'status' ? '변경 중...' : '처리상태 변경'}
                  </button>
                </>
              )}
            </div>
            {feedback?.target === 'status' && result}
            <div style={{ marginTop: 16, display: 'flex', gap: 8 }}>
              <button
                className={styles.buttonPrimary}
                disabled={busy}
                onClick={() => navigate(`/support/complain/edit/${id}`)}
              >
                수정
              </button>
              {canDelete && (
                <button
                  className={styles.pageBtn}
                  onClick={handleDelete}
                  disabled={busy}
                >
                  삭제
                </button>
              )}
            </div>
          </>
        )}
      </div>

      {/* ── 관리자 답변 표시 (replyCk=Y이고 내용 있을 때) ── */}
      {hasReply && (
        <div
          className={styles.card}
          style={{
            borderColor: 'var(--primary)',
            background: 'var(--b-5)',
          }}
        >
          <div
            style={{
              display: 'flex',
              alignItems: 'center',
              gap: 8,
              marginBottom: 12,
            }}
          >
            <span
              style={{
                display: 'inline-flex',
                alignItems: 'center',
                justifyContent: 'center',
                width: 28,
                height: 28,
                borderRadius: '50%',
                background: 'var(--primary)',
                color: '#fff',
                fontSize: 13,
                fontWeight: 700,
                flexShrink: 0,
              }}
            >
              A
            </span>
            <span
              style={{ fontWeight: 700, fontSize: 15, color: 'var(--text)' }}
            >
              관리자 답변
            </span>
            {data.updatedAt && (
              <span
                style={{
                  fontSize: 13,
                  color: 'var(--muted)',
                  marginLeft: 'auto',
                }}
              >
                {data.updatedAt.slice(0, 10)}
              </span>
            )}
          </div>
          <p
            style={{
              margin: 0,
              fontSize: 14,
              lineHeight: 1.8,
              color: 'var(--muted)',
              whiteSpace: 'pre-wrap',
              overflowWrap: 'anywhere',
            }}
          >
            {data.replyCtnt}
          </p>
        </div>
      )}

      {/* ── 관리자 답변 입력 카드 ── */}
      {isAdmin && (
        <div className={styles.card}>
          <h3
            style={{
              fontSize: 16,
              fontWeight: 700,
              marginBottom: 16,
              color: 'var(--text)',
            }}
          >
            {hasReply ? '✏️ 답변 수정' : '💬 답변 등록'}
          </h3>

          <label className={styles.formLabel} htmlFor="complaint-reply">
            답변 내용
          </label>
          <textarea
            id="complaint-reply"
            aria-describedby="reply-limit"
            aria-invalid={tooLong}
            className={styles.formTextarea}
            placeholder="입주민에게 전달할 답변 내용을 입력하세요."
            value={replyCtnt}
            onChange={(e) => {
              setReplyDraft(
                e.target.value === savedReply ? null : e.target.value
              );
              if (!needsRefresh) setFeedback(null);
            }}
            disabled={busy}
            style={{ minHeight: 120 }}
          />

          <div id="reply-limit" style={{ fontSize: 13, marginTop: 6 }}>
            {replyCtnt.length.toLocaleString('ko-KR')} /{' '}
            {REPLY_LIMIT.toLocaleString('ko-KR')}자
            {tooLong && (
              <span role="alert">
                {' '}
                답변은 {REPLY_LIMIT.toLocaleString('ko-KR')}자 이내로 입력해
                주세요.
              </span>
            )}
          </div>
          {canSaveStatus && (
            <p>답변과 함께 ‘{STATUS_MAP[statusValue]}’ 상태로 저장합니다.</p>
          )}
          {feedback?.target === 'reply' && result}
          <div style={{ display: 'flex', gap: 8, marginTop: 12 }}>
            <button
              className={styles.buttonPrimary}
              onClick={() => handleAction('reply')}
              disabled={!canSaveReply}
            >
              {pending === 'reply'
                ? '등록 중...'
                : hasReply
                  ? '답변 수정'
                  : '답변 등록'}
            </button>
          </div>
        </div>
      )}

      <button
        className={styles.pageBtn}
        onClick={() => navigate(complainListPath)}
        style={{ marginTop: 8 }}
      >
        목록으로
      </button>
    </div>
  );
}
