// src/features/admin/pages/inspection/AdminInspectionDetail.jsx
import React, { useEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { useNavigate, useParams } from 'react-router-dom';
import { inspectionApi } from '../../api/inspectionApi';
import { inspectionStatusLabels, isAnalysisActive } from './inspectionStatus';
import styles from './AdminInspectionDetail.module.css';

const SEVERITY_LABEL = {
  low: { text: '낮음', color: '#16a34a' },
  medium: { text: '중간', color: '#d97706' },
  high: { text: '높음', color: '#ea580c' },
  critical: { text: '위험!', color: '#dc2626' },
};

const TICKET_STATUS_OPTIONS = [
  { value: 'open', label: '처리 대기' },
  { value: 'in_progress', label: '처리 중' },
  { value: 'resolved', label: '처리 완료' },
  { value: 'closed', label: '종료' },
];

const ANALYSIS_MESSAGE = {
  analysis_pending: '분석 차례를 기다리는 중입니다.',
  analysis_running: '저장된 점검 사진을 분석하는 중입니다.',
  analysis_cancelled: '분석을 취소했습니다. 저장한 사진으로 다시 분석할 수 있습니다.',
};
const STATUS_REFRESH_DELAY = 2000;

const ISSUE_TYPE_LABEL = {
  wall_crack: '벽 균열',
  water_leak: '누수',
  ceiling_stain: '천장 얼룩',
  broken_light: '조명 파손',
  structural_damage: '구조적 손상',
  paint_peeling: '도장 벗겨짐',
  mold: '곰팡이',
  floor_damage: '바닥 손상',
  window_damage: '창문 손상',
  door_damage: '문 손상',
  general_wear: '일반 노후화',
  room_disorder: '객실 무단 훼손',
  furniture_damage: '가구 손상',
  trash_left: '쓰레기 방치',
  stain_on_surface: '표면 오염',
  missing_item: '비품 분실',
  unauthorized_use: '무단 사용',
};

function isPermissionError(error) {
  return error?.status === 401 || error?.status === 403;
}

function InspectionPhoto({ fileId, label, alt, missingText, imageClassName = styles.image }) {
  const [preview, setPreview] = useState(null);
  const [expanded, setExpanded] = useState(false);

  useEffect(() => {
    if (!fileId) return;
    const request = new AbortController();
    let objectUrl;
    inspectionApi.getPhoto(fileId, request.signal).then((image) => {
      if (request.signal.aborted) return;
      if (!image.type.startsWith('image/')) {
        throw new Error('Expected an inspection photo');
      }
      objectUrl = URL.createObjectURL(image);
      setPreview({ url: objectUrl });
    }).catch((error) => {
      if (!request.signal.aborted) {
        setPreview({ error: isPermissionError(error)
          ? '점검 사진을 볼 권한이 없습니다.'
          : '점검 사진을 불러오지 못했습니다.' });
      }
    });
    return () => {
      request.abort();
      if (objectUrl) URL.revokeObjectURL(objectUrl);
    };
  }, [fileId]);

  return (
    <div className={styles.imageBox}>
      <p className={styles.imageLabel}>{label}</p>
      {preview?.url ? (
        <button
          type="button"
          className={styles.imageClickable}
          aria-label={`${alt} 사진 확대`}
          onClick={() => setExpanded(true)}
        >
          <img src={preview.url} alt={alt} className={imageClassName} />
        </button>
      ) : (
        <div className={styles.noImage} role={fileId ? 'status' : undefined}>
          {fileId ? preview?.error ?? '점검 사진을 불러오는 중…' : missingText}
        </div>
      )}
      {expanded && preview?.url && createPortal(
        <div className={styles.lightboxOverlay} onClick={() => setExpanded(false)}>
          <div
            role="dialog"
            aria-modal="true"
            aria-label={`${alt} 사진 확대`}
            className={styles.lightboxContent}
            onClick={(e) => e.stopPropagation()}
          >
            <div className={styles.lightboxHeader}>
              <span className={styles.lightboxLabel}>{label}</span>
              <button
                type="button"
                className={styles.lightboxClose}
                aria-label="사진 확대 닫기"
                onClick={() => setExpanded(false)}
              >
                ✕
              </button>
            </div>
            <img src={preview.url} alt={label} className={styles.lightboxImage} />
          </div>
        </div>,
        document.body
      )}
    </div>
  );
}

function InspectionDetail({ inspectionId }) {
  const navigate = useNavigate();

  const [data, setData] = useState(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [updatingTicket, setUpdatingTicket] = useState(null);
  const [ticketError, setTicketError] = useState('');
  const [deleting, setDeleting] = useState(false);
  const [analysisAction, setAnalysisAction] = useState('');
  const [analysisError, setAnalysisError] = useState('');
  const [statusError, setStatusError] = useState('');
  const [refreshing, setRefreshing] = useState(false);
  const statusRequest = useRef(null);
  const status = data?.inspectionStatus;
  const analysisActive = isAnalysisActive(status);
  const canRetry = status === 'analysis_failed' || status === 'analysis_cancelled';
  const canCancel = analysisActive && /^[0-9a-f]{32}$/.test(data.analysisId ?? '');
  const actionInProgress = Boolean(analysisAction || deleting || updatingTicket !== null);

  useEffect(() => {
    const request = new AbortController();
    inspectionApi.getInspection(inspectionId, request.signal)
      .then((result) => {
        if (!request.signal.aborted) setData(result);
      })
      .catch((e) => {
        if (!request.signal.aborted) setError(e?.message || '점검 정보를 불러오지 못했습니다.');
      })
      .finally(() => {
        if (!request.signal.aborted) setLoading(false);
      });
    return () => request.abort();
  }, [inspectionId]);

  useEffect(() => {
    if (error || actionInProgress || (!refreshing && (!analysisActive || statusError))) return;
    const request = new AbortController();
    statusRequest.current = request;
    let timer;
    async function refresh() {
      try {
        const latest = await inspectionApi.getInspection(inspectionId, request.signal);
        if (request.signal.aborted) return;
        setData(latest);
        if (refreshing) {
          setRefreshing(false);
        } else if (isAnalysisActive(latest.inspectionStatus)) {
          timer = setTimeout(refresh, STATUS_REFRESH_DELAY);
        }
      } catch (e) {
        if (request.signal.aborted) return;
        setRefreshing(false);
        if (e?.status === 404) {
          setError('점검 기록을 찾을 수 없습니다.');
        } else if (isPermissionError(e)) {
          setError('점검 정보를 볼 권한이 없습니다.');
        } else {
          setStatusError('분석 상태를 확인하지 못했습니다. 상태를 다시 확인해 주세요.');
        }
      }
    }
    if (refreshing) refresh();
    else timer = setTimeout(refresh, STATUS_REFRESH_DELAY);
    return () => {
      clearTimeout(timer);
      request.abort();
      if (statusRequest.current === request) statusRequest.current = null;
    };
  }, [inspectionId, analysisActive, actionInProgress, refreshing, statusError, error]);

  function showPermissionError(error) {
    if (!isPermissionError(error)) return false;
    setError('점검 정보를 볼 권한이 없습니다.');
    return true;
  }

  const handleDelete = async () => {
    if (
      !window.confirm(
        `점검 #${data.inspectionId}을 삭제할까요?\n관련 티켓과 이미지도 함께 삭제됩니다.`
      )
    )
      return;
    setDeleting(true);
    try {
      await inspectionApi.deleteInspection(data.inspectionId);
      navigate('/admin/inspections');
    } catch (e) {
      if (!showPermissionError(e)) alert('삭제 실패: ' + (e?.message || ''));
    } finally {
      setDeleting(false);
    }
  };

  const handleTicketStatusChange = async (ticketId, newStatus) => {
    setUpdatingTicket(ticketId);
    setTicketError('');
    try {
      const updated = await inspectionApi.updateTicketStatus(
        ticketId,
        newStatus
      );
      setData((prev) => ({
        ...prev,
        tickets: prev.tickets.map((t) =>
          t.ticketId === ticketId ? updated : t
        ),
      }));
      if (updated.ticketStatus === 'closed') {
        try {
          setData(await inspectionApi.getInspection(inspectionId));
        } catch (e) {
          if (!showPermissionError(e)) {
            setTicketError('티켓 상태를 저장했습니다. 점검 상태를 확인하려면 새로고침해 주세요.');
          }
        }
      }
    } catch (e) {
      if (!showPermissionError(e)) setTicketError(e?.message || '티켓 상태를 변경하지 못했습니다.');
    } finally {
      setUpdatingTicket(null);
    }
  };

  const changeAnalysis = async (action) => {
    statusRequest.current?.abort();
    setAnalysisAction(action);
    setAnalysisError('');
    setStatusError('');
    try {
      const updated = action === 'cancel'
        ? await inspectionApi.cancelAnalysis(inspectionId, data.analysisId)
        : await inspectionApi.retryAnalysis(inspectionId, data.analysisId);
      setData((previous) =>
        previous?.inspectionId === updated.inspectionId ? updated : previous
      );
    } catch (e) {
      if (!showPermissionError(e)) {
        setAnalysisError(action === 'cancel'
          ? '취소 결과를 확인하지 못했습니다. 분석 상태를 다시 확인해 주세요.'
          : '재분석 요청 결과를 확인하지 못했습니다. 분석 상태를 다시 확인해 주세요.');
      }
    } finally {
      setAnalysisAction('');
    }
  };

  const refreshAnalysis = () => {
    statusRequest.current?.abort();
    setStatusError('');
    setAnalysisError('');
    setRefreshing(true);
  };

  if (loading) return <div className={styles.center}>불러오는 중...</div>;
  if (error) return <div role="alert" className={styles.errorBox}>{error}</div>;
  if (!data) return null;

  const st = inspectionStatusLabels[status] ?? {
    text: data.inspectionStatus,
    color: '#6b7280',
  };

  return (
    <div className={styles.wrap}>
      {/* 뒤로가기 + 삭제 */}
      <div
        style={{
          display: 'flex',
          justifyContent: 'space-between',
          alignItems: 'center',
        }}
      >
        <button className={styles.backBtn} onClick={() => navigate(-1)}>
          ← 목록으로
        </button>
        <button
          className={styles.deleteBtn}
          onClick={handleDelete}
          disabled={actionInProgress || refreshing || analysisActive}
        >
          {deleting ? '삭제 중...' : '🗑 점검 삭제'}
        </button>
      </div>

      {/* 기본 정보 */}
      <div className={styles.card}>
        <div className={styles.cardHeader}>
          <h2 className={styles.cardTitle}>점검 #{data.inspectionId}</h2>
          <span
            className={styles.badge}
            style={{ color: st.color, borderColor: st.color }}
          >
            {st.text}
          </span>
        </div>
        <div className={styles.infoGrid}>
          <div className={styles.infoItem}>
            <span>공간 종류</span>
            <b>{data.spaceType}</b>
          </div>
          <div className={styles.infoItem}>
            <span>공간 ID</span>
            <b>{data.spaceId}</b>
          </div>
          <div className={styles.infoItem}>
            <span>변화율</span>
            <b>
              {data.changePercent != null
                ? `${Number(data.changePercent).toFixed(2)}%`
                : '-'}
            </b>
          </div>
          <div className={styles.infoItem}>
            <span>점검 일시</span>
            <b>
              {data.createdAt
                ? new Date(data.createdAt).toLocaleString('ko-KR')
                : '-'}
            </b>
          </div>
          {data.inspectionMemo && (
            <div className={styles.infoItem} style={{ gridColumn: '1/-1' }}>
              <span>점검 메모</span>
              <b>{data.inspectionMemo}</b>
            </div>
          )}
        </div>
      </div>

      {/* AI 분석 요약 */}
      {(analysisActive || canRetry || data.aiSummary || statusError || analysisError) && (
        <div className={styles.card}>
          <h3 className={styles.sectionTitle}>🤖 AI 분석 요약</h3>
          <p className={styles.aiSummary}>
            {ANALYSIS_MESSAGE[status] || data.aiSummary || '이 점검에 저장한 사진으로 분석을 다시 시도할 수 있습니다.'}
          </p>
          {(analysisActive || canRetry || statusError || analysisError) && (
            <div className={styles.analysisActions}>
              {canCancel && (
                <button type="button" className={styles.backBtn} disabled={actionInProgress || refreshing}
                  onClick={() => changeAnalysis('cancel')}>
                  {analysisAction === 'cancel' ? '취소 중…' : '분석 취소'}
                </button>
              )}
              {canRetry && (
                <button type="button" className={styles.backBtn} disabled={actionInProgress || refreshing}
                  onClick={() => changeAnalysis('retry')}>
                  {analysisAction === 'retry' ? '재분석 요청 중…' : '분석 다시 시도'}
                </button>
              )}
              <button type="button" className={styles.backBtn} disabled={actionInProgress || refreshing}
                onClick={refreshAnalysis}>
                {refreshing ? '상태 확인 중…' : '분석 상태 새로고침'}
              </button>
            </div>
          )}
          {(analysisError || statusError) && (
            <p role="alert" className={styles.errorBox}>{analysisError || statusError}</p>
          )}
        </div>
      )}

      {/* 이미지 비교 */}
      <div className={styles.card}>
        <h3 className={styles.sectionTitle}>📸 점검 이미지</h3>
        <div className={styles.imageRow}>
          <InspectionPhoto
            key={`before-${data.beforeFileId}`}
            fileId={data.beforeFileId}
            label="이전 점검 (Before)"
            alt="이전 점검"
            missingText={status === 'analysis_pending'
              ? '분석을 시작할 때 이전 점검 사진을 확인합니다.'
              : '비교할 이전 점검 사진이 없습니다.'}
          />
          <InspectionPhoto
            key={`after-${data.afterFileId}`}
            fileId={data.afterFileId}
            label="이번 점검 (After)"
            alt="이번 점검"
            missingText="등록된 점검 사진이 없습니다."
          />
          {data.diffFileId && (
            <InspectionPhoto
              key={`diff-${data.diffFileId}`}
              fileId={data.diffFileId}
              label="변화 강조"
              alt="변화 강조"
              imageClassName={styles.diffImage}
            />
          )}
        </div>
      </div>

      {/* 유지보수 티켓 */}
      <div className={styles.card}>
        <h3 className={styles.sectionTitle}>🔧 유지보수 티켓</h3>
        {ticketError && <p role="alert" className={styles.errorBox}>{ticketError}</p>}
        {!data.tickets || data.tickets.length === 0 ? (
          <p className={styles.noTicket}>
            {analysisActive || canRetry ? '분석이 완료되면 티켓을 표시합니다.' : '감지된 문제가 없습니다.'}
          </p>
        ) : (
          <div className={styles.ticketList}>
            {data.tickets.map((ticket) => {
              const sev = SEVERITY_LABEL[ticket.severity] ?? {
                text: ticket.severity,
                color: '#6b7280',
              };
              return (
                <div key={ticket.ticketId} className={styles.ticketCard}>
                  <div className={styles.ticketHeader}>
                    <span className={styles.issueType}>
                      {ISSUE_TYPE_LABEL[ticket.issueType] ?? ticket.issueType}
                    </span>
                    <span
                      className={styles.badge}
                      style={{ color: sev.color, borderColor: sev.color }}
                    >
                      {sev.text}
                    </span>
                  </div>
                  <p className={styles.ticketDesc}>{ticket.description}</p>
                  <div className={styles.ticketFooter}>
                    <span className={styles.ticketLabel}>처리 상태</span>
                    <select
                      value={ticket.ticketStatus}
                      disabled={actionInProgress || refreshing}
                      onChange={(e) =>
                        handleTicketStatusChange(
                          ticket.ticketId,
                          e.target.value
                        )
                      }
                      className={styles.statusSelect}
                    >
                      {TICKET_STATUS_OPTIONS.map((o) => (
                        <option key={o.value} value={o.value}>
                          {o.label}
                        </option>
                      ))}
                    </select>
                    {updatingTicket === ticket.ticketId && (
                      <span className={styles.saving}>저장 중...</span>
                    )}
                  </div>
                </div>
              );
            })}
          </div>
        )}
      </div>

    </div>
  );
}

export default function AdminInspectionDetail() {
  const { inspectionId } = useParams();
  return <InspectionDetail key={inspectionId} inspectionId={Number(inspectionId)} />;
}
