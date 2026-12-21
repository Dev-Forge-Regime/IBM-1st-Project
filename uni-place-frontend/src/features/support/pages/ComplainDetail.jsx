import React, { useEffect, useState } from 'react';
import { useParams, useNavigate, useLocation } from 'react-router-dom';
import { supportApi } from '../api/supportApi';
import SupportAttachments from '../components/SupportAttachments';
import withSupportSession from '../components/withSupportSession';
import styles from './Support.module.css';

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

  // 상태 변경
  const [statusValue, setStatusValue] = useState('received');
  const [statusSubmitting, setStatusSubmitting] = useState(false);

  // 관리자 답변
  const [replyCtnt, setReplyCtnt] = useState('');
  const [replySubmitting, setReplySubmitting] = useState(false);

  const isAdmin = role === 'admin';
  const isTenant = role === 'tenant';
  const isOwner = isTenant && data?.userId === user?.userId;
  const canEdit = isAdmin || isOwner;
  const canDelete = isAdmin || isOwner;

  // replyCk가 'Y'이면 이미 답변이 있는 상태
  const hasReply = data?.replyCk === 'Y';

  useEffect(() => {
    const request = new AbortController();
    const { signal } = request;
    const loadDetail = async () => {
      try {
        const res = await supportApi.getComplainDetail(id, signal);
        if (signal.aborted) return;
        setData(res);
        setStatusValue(res?.compSt ?? 'received');
        // 기존 답변 내용이 있으면 입력창에 채워두기
        if (res?.replyCtnt) setReplyCtnt(res.replyCtnt);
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

  const handleUpdateStatus = async () => {
    if (!isAdmin) return;
    setStatusSubmitting(true);
    try {
      const updated = await supportApi.updateComplainStatus(id, statusValue);
      setData((prev) => ({
        ...prev,
        ...(updated ?? {}),
        compSt: updated?.compSt ?? statusValue,
      }));
      alert('민원 처리상태가 변경되었습니다.');
    } catch (e) {
      alert(e.message || '민원 상태 변경에 실패했습니다.');
    } finally {
      setStatusSubmitting(false);
    }
  };

  /** 관리자 답변 등록 / 수정 */
  const handleCreateReply = async () => {
    if (!replyCtnt.trim()) return alert('답변 내용을 입력해주세요.');
    setReplySubmitting(true);
    try {
      const updated = await supportApi.createComplainReply(id, {
        replyCtnt,
        compSt: data.compSt,
      });
      setData((prev) => ({
        ...prev,
        ...(updated ?? {}),
        replyCk: 'Y',
        replyCtnt: updated?.replyCtnt ?? replyCtnt,
        compSt: updated?.compSt ?? data.compSt,
      }));
      alert('답변이 등록되었습니다.');
    } catch (e) {
      alert(e.message || '답변 등록에 실패했습니다.');
    } finally {
      setReplySubmitting(false);
    }
  };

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
                    value={statusValue}
                    onChange={(e) => setStatusValue(e.target.value)}
                    disabled={statusSubmitting}
                    style={{ maxWidth: 180 }}
                  >
                    <option value="received">접수완료</option>
                    <option value="in_progress">처리중</option>
                    <option value="resolved">처리완료</option>
                  </select>
                  <button
                    className={styles.buttonPrimary}
                    onClick={handleUpdateStatus}
                    disabled={statusSubmitting}
                  >
                    {statusSubmitting ? '변경 중...' : '처리상태 변경'}
                  </button>
                </>
              )}
            </div>
            <div style={{ marginTop: 16, display: 'flex', gap: 8 }}>
              <button
                className={styles.buttonPrimary}
                onClick={() => navigate(`/support/complain/edit/${id}`)}
              >
                수정
              </button>
              {canDelete && (
                <button className={styles.pageBtn} onClick={handleDelete}>
                  삭제
                </button>
              )}
            </div>
          </>
        )}
      </div>

      {/* ── 관리자 답변 표시 (replyCk=Y이고 내용 있을 때) ── */}
      {hasReply && data.replyCtnt && (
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

          <label className={styles.formLabel}>답변 내용</label>
          <textarea
            className={styles.formTextarea}
            placeholder="입주민에게 전달할 답변 내용을 입력하세요."
            value={replyCtnt}
            onChange={(e) => setReplyCtnt(e.target.value)}
            disabled={replySubmitting}
            style={{ minHeight: 120 }}
          />

          <div style={{ display: 'flex', gap: 8, marginTop: 12 }}>
            <button
              className={styles.buttonPrimary}
              onClick={handleCreateReply}
              disabled={replySubmitting}
            >
              {replySubmitting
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
