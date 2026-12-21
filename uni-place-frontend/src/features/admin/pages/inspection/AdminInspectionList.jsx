// src/features/admin/pages/inspection/AdminInspectionList.jsx
import React, { useCallback, useEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { useNavigate } from 'react-router-dom';
import { newRequestId } from '../../../../shared/utils/requestId';
import { useAuth } from '../../../user/hooks/useAuth';
import { inspectionApi } from '../../api/inspectionApi';
import { inspectionStatusLabels, isAnalysisActive } from './inspectionStatus';
import styles from './AdminInspectionList.module.css';

const SPACE_TYPE_LABEL = {
  room: '객실',
  building: '건물',
  common_space: '공용공간',
};

function readPendingRequests(storageKey) {
  try {
    const stored = JSON.parse(sessionStorage.getItem(storageKey));
    return Array.isArray(stored) ? stored.filter((id) => typeof id === 'string' && /^[0-9a-f]{32}$/.test(id)) : [];
  } catch {
    return [];
  }
}

function InspectionList({ adminId }) {
  const navigate = useNavigate();
  const storageKey = `inspection-requests:${adminId}`;

  // ── 목록 상태 ──────────────────────────────────────────
  const [rows, setRows] = useState([]);
  const [meta, setMeta] = useState({
    page: 0,
    totalPages: 1,
    totalElements: 0,
  });
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');
  const [page, setPage] = useState(0);
  const [deletingId, setDeletingId] = useState(null);

  // ── 점검 생성 모달 상태 ────────────────────────────────
  const [showModal, setShowModal] = useState(false);
  const [form, setForm] = useState({
    spaceType: 'room',
    spaceId: '',
    inspectionMemo: '',
  });
  const [imageFile, setImageFile] = useState(null);
  const [imagePreview, setImagePreview] = useState(null);
  const [submitting, setSubmitting] = useState(false);
  const [submitError, setSubmitError] = useState('');
  const fileInputRef = useRef(null);
  const submissionId = useRef(null);
  const requestRef = useRef(null);
  const [pendingRequests, setPendingRequests] = useState(() => readPendingRequests(storageKey));
  const pendingRef = useRef(pendingRequests);
  const [recovering, setRecovering] = useState(false);
  const [recoveryMessage, setRecoveryMessage] = useState('');

  const storePendingRequest = useCallback((requestId, retain) => {
    const remaining = pendingRef.current.filter((id) => id !== requestId);
    const ids = retain ? [requestId, ...remaining] : remaining;
    pendingRef.current = ids;
    setPendingRequests(ids);
    try {
      if (ids.length) sessionStorage.setItem(storageKey, JSON.stringify(ids));
      else sessionStorage.removeItem(storageKey);
    } catch {
      // Keep the identifiers in this view when browser storage is unavailable.
    }
  }, [storageKey]);

  const openRegisteredInspection = useCallback((requestId, result) => {
    if (!result?.inspectionId) return false;
    storePendingRequest(requestId, false);
    navigate(`/admin/inspections/${result.inspectionId}`);
    return true;
  }, [navigate, storePendingRequest]);

  const recoverPending = useCallback(async () => {
    if (requestRef.current || !pendingRef.current.length) return;
    const request = new AbortController();
    requestRef.current = request;
    setRecovering(true);
    setRecoveryMessage('');
    try {
      for (const id of pendingRef.current) {
        const result = await inspectionApi.getByRequestId(id, request.signal);
        if (request.signal.aborted || openRegisteredInspection(id, result)) return;
      }
      setRecoveryMessage('아직 확인된 점검이 없습니다. 잠시 후 다시 확인해 주세요.');
    } catch {
      if (!request.signal.aborted) setRecoveryMessage('등록 결과를 확인하지 못했습니다. 잠시 후 다시 확인해 주세요.');
    } finally {
      if (requestRef.current === request) requestRef.current = null;
      if (!request.signal.aborted) setRecovering(false);
    }
  }, [openRegisteredInspection]);

  useEffect(() => {
    recoverPending();
    return () => {
      requestRef.current?.abort();
      requestRef.current = null;
    };
  }, [recoverPending]);

  // ── 목록 로드 ──────────────────────────────────────────
  const loadList = useCallback(async () => {
    setLoading(true);
    setError('');
    try {
      const data = await inspectionApi.getInspections({ page, size: 10 });
      const content = data?.content ?? (Array.isArray(data) ? data : []);
      setRows(content);
      setMeta({
        page: data?.page ?? page,
        totalPages: data?.totalPages ?? 1,
        totalElements: data?.totalElements ?? content.length,
      });
    } catch (e) {
      setError(e?.message || '목록을 불러오지 못했습니다.');
      setRows([]);
    } finally {
      setLoading(false);
    }
  }, [page]);

  useEffect(() => {
    loadList();
  }, [loadList]);

  useEffect(() => {
    if (!imageFile) {
      setImagePreview(null);
      return;
    }
    const url = URL.createObjectURL(imageFile);
    setImagePreview(url);
    return () => URL.revokeObjectURL(url);
  }, [imageFile]);

  // ── 이미지 선택 ────────────────────────────────────────
  const handleImageChange = (e) => {
    const file = e.target.files?.[0];
    if (!file) return;
    submissionId.current = null;
    setImageFile(file);
  };

  const updateForm = (field, value) => {
    submissionId.current = null;
    setForm((current) => ({ ...current, [field]: value }));
  };

  // ── 점검 생성 제출 ─────────────────────────────────────
  const handleSubmit = async () => {
    if (requestRef.current) return;
    if (!imageFile) {
      setSubmitError('이미지를 선택해주세요.');
      return;
    }
    if (!/^[1-9][0-9]*$/.test(form.spaceId) || Number(form.spaceId) > 2147483647) {
      setSubmitError('공간 ID는 양의 정수로 입력해 주세요.');
      return;
    }

    const request = new AbortController();
    requestRef.current = request;
    const requestId = submissionId.current ?? newRequestId();
    submissionId.current = requestId;
    storePendingRequest(requestId, true);
    setSubmitting(true);
    setSubmitError('');
    try {
      const formData = new FormData();
      formData.append('afterImage', imageFile);
      formData.append('spaceType', form.spaceType);
      formData.append('spaceId', form.spaceId);
      formData.append('requestId', requestId);
      if (form.inspectionMemo)
        formData.append('inspectionMemo', form.inspectionMemo);

      const result = await inspectionApi.createInspection(formData, request.signal);
      if (request.signal.aborted || openRegisteredInspection(requestId, result)) return;
      throw new Error('등록 결과를 확인하지 못했습니다.');
    } catch (e) {
      if (request.signal.aborted) return;
      if (e?.status === 409) {
        // A conflicting receipt belongs to different input. Never open it as this submission.
        storePendingRequest(requestId, false);
        submissionId.current = null;
        setSubmitError('이미 다른 점검에 사용한 요청 번호입니다. 입력을 확인하고 다시 등록해 주세요.');
        return;
      }
      if ([400, 401, 403, 413, 415, 422].includes(e?.status)) {
        storePendingRequest(requestId, false);
        setSubmitError(e?.message || '점검 입력을 확인해 주세요.');
        return;
      }
      if (!e?.status || e.status === 408 || e.status >= 500) {
        try {
          const recovered = await inspectionApi.getByRequestId(requestId, request.signal);
          if (request.signal.aborted || openRegisteredInspection(requestId, recovered)) return;
        } catch {
          if (request.signal.aborted) return;
        }
        setSubmitError('등록 결과를 확인하지 못했습니다. 같은 입력으로 다시 시도하거나 등록 상태를 확인해 주세요.');
      } else {
        setSubmitError(e?.message || '점검을 등록하지 못했습니다.');
      }
    } finally {
      if (requestRef.current === request) requestRef.current = null;
      if (!request.signal.aborted) setSubmitting(false);
    }
  };

  const resetModal = () => {
    setForm({ spaceType: 'room', spaceId: '', inspectionMemo: '' });
    setImageFile(null);
    setImagePreview(null);
    setSubmitError('');
    submissionId.current = null;
    if (fileInputRef.current) fileInputRef.current.value = '';
  };

  const handleDelete = async (inspectionId) => {
    if (
      !window.confirm(
        `점검 #${inspectionId}을 삭제할까요?\n관련 티켓과 이미지도 함께 삭제됩니다.`
      )
    )
      return;
    setDeletingId(inspectionId);
    try {
      await inspectionApi.deleteInspection(inspectionId);
      loadList();
    } catch (e) {
      alert('삭제 실패: ' + (e?.message || ''));
    } finally {
      setDeletingId(null);
    }
  };

  const closeModal = () => {
    if (submitting) return;
    setShowModal(false);
    resetModal();
  };

  return (
    <div className={styles.wrap}>
      {/* 헤더 */}
      <div className={styles.topRow}>
        <div>
          <h2 className={styles.title}>건물 점검</h2>
          <p className={styles.sub}>
            Before/After 이미지를 AI로 비교해 손상 여부를 자동 감지합니다.
          </p>
        </div>
        <div className={styles.actions}>
          <button
            className={styles.btnTicket}
            onClick={() => navigate('/admin/inspections/tickets')}
          >
            하자 관리
          </button>
          <button
            className={styles.btnCreate}
            onClick={() => setShowModal(true)}
            disabled={recovering}
          >
            + 새 점검 등록
          </button>
        </div>
      </div>

      {/* 오류 */}
      {error && <div className={styles.error}>{error}</div>}
      {pendingRequests.length > 0 && (
        <div className={styles.actions}>
          <button type="button" className={styles.btnTicket} onClick={recoverPending} disabled={recovering || showModal}>
            {recovering ? '등록 상태 확인 중…' : '이전 등록 상태 확인'}
          </button>
          {recoveryMessage && <span role="status">{recoveryMessage}</span>}
        </div>
      )}

      {/* 테이블 */}
      <div className={styles.tableWrap}>
        <table className={styles.table}>
          <thead>
            <tr>
              <th>점검 ID</th>
              <th>공간 종류</th>
              <th>공간 ID</th>
              <th>변화율</th>
              <th>상태</th>
              <th>점검 일시</th>
              <th>상세</th>
            </tr>
          </thead>
          <tbody>
            {loading ? (
              <tr>
                <td colSpan={7} className={styles.center}>
                  불러오는 중...
                </td>
              </tr>
            ) : rows.length === 0 ? (
              <tr>
                <td colSpan={7} className={styles.center}>
                  점검 기록이 없습니다.
                </td>
              </tr>
            ) : (
              rows.map((row) => {
                const st = inspectionStatusLabels[row.inspectionStatus] ?? {
                  text: row.inspectionStatus,
                  color: '#6b7280',
                };
                return (
                  <tr key={row.inspectionId}>
                    <td>{row.inspectionId}</td>
                    <td>{SPACE_TYPE_LABEL[row.spaceType] ?? row.spaceType}</td>
                    <td>{row.spaceId}</td>
                    <td>
                      {row.changePercent != null
                        ? `${Number(row.changePercent).toFixed(2)}%`
                        : '-'}
                    </td>
                    <td>
                      <span
                        className={styles.badge}
                        style={{ color: st.color, borderColor: st.color }}
                      >
                        {st.text}
                      </span>
                    </td>
                    <td>
                      {row.createdAt
                        ? new Date(row.createdAt).toLocaleString('ko-KR')
                        : '-'}
                    </td>
                    <td>
                      <div style={{ display: 'flex', gap: '6px' }}>
                        <button
                          className={styles.btnDetail}
                          onClick={() =>
                            navigate(`/admin/inspections/${row.inspectionId}`)
                          }
                        >
                          상세보기
                        </button>
                        <button
                          className={styles.btnDelete}
                          disabled={deletingId === row.inspectionId || isAnalysisActive(row.inspectionStatus)}
                          title={isAnalysisActive(row.inspectionStatus) ? '상세 화면에서 먼저 분석을 취소해 주세요.' : undefined}
                          onClick={() => handleDelete(row.inspectionId)}
                        >
                          {deletingId === row.inspectionId ? '...' : '삭제'}
                        </button>
                      </div>
                    </td>
                  </tr>
                );
              })
            )}
          </tbody>
        </table>
      </div>

      {/* 페이징 */}
      <div className={styles.paging}>
        <button disabled={page === 0} onClick={() => setPage((p) => p - 1)}>
          ◀ 이전
        </button>
        <span>
          {page + 1} / {meta.totalPages}
        </span>
        <button
          disabled={page + 1 >= meta.totalPages}
          onClick={() => setPage((p) => p + 1)}
        >
          다음 ▶
        </button>
      </div>

      {/* 점검 생성 모달 */}
      {showModal && createPortal(
        <div className={styles.overlay} onClick={closeModal}>
          <div className={styles.modal} onClick={(e) => e.stopPropagation()}>
            <h3 className={styles.modalTitle}>새 점검 등록</h3>
            <p className={styles.modalSub}>
              이미지를 업로드하면 AI가 이전 점검과 비교해 손상 여부를 자동으로
              분석합니다.
            </p>

            <div className={styles.field}>
              <label htmlFor="inspection-space-type">공간 종류</label>
              <select
                id="inspection-space-type"
                value={form.spaceType}
                disabled={submitting}
                onChange={(e) => updateForm('spaceType', e.target.value)}
              >
                <option value="room">객실 (room)</option>
                <option value="building">건물 (building)</option>
                <option value="common_space">공용공간 (common_space)</option>
              </select>
            </div>

            <div className={styles.field}>
              <label htmlFor="inspection-space-id">공간 ID</label>
              <input
                id="inspection-space-id"
                type="number"
                placeholder="예: 101"
                value={form.spaceId}
                disabled={submitting}
                onChange={(e) => updateForm('spaceId', e.target.value)}
              />
            </div>

            <div className={styles.field}>
              <label htmlFor="inspection-photo">
                점검 이미지 <span className={styles.required}>*</span>
              </label>
              <input
                id="inspection-photo"
                ref={fileInputRef}
                type="file"
                accept="image/jpeg,image/png,image/gif,image/webp"
                onChange={handleImageChange}
                disabled={submitting}
                className={styles.fileInput}
              />
              {imagePreview && (
                <img
                  src={imagePreview}
                  alt="미리보기"
                  className={styles.preview}
                />
              )}
            </div>

            <div className={styles.field}>
              <label htmlFor="inspection-memo">점검 메모 (선택)</label>
              <textarea
                id="inspection-memo"
                maxLength={1000}
                placeholder="점검 내용을 간단히 적어주세요."
                value={form.inspectionMemo}
                disabled={submitting}
                onChange={(e) => updateForm('inspectionMemo', e.target.value)}
                rows={3}
              />
            </div>

            {submitError && <div role="alert" className={styles.error}>{submitError}</div>}

            <div className={styles.modalActions}>
              <button
                className={styles.btnCancel}
                onClick={closeModal}
                disabled={submitting}
              >
                취소
              </button>
              <button
                className={styles.btnSubmit}
                onClick={handleSubmit}
                disabled={submitting}
              >
                {submitting ? '등록 중…' : '점검 등록'}
              </button>
            </div>
          </div>
        </div>,
        document.body
      )}
    </div>
  );
}

export default function AdminInspectionList() {
  const { user } = useAuth();
  if (!user?.userId) return null;
  return <InspectionList key={user.userId} adminId={user.userId} />;
}
