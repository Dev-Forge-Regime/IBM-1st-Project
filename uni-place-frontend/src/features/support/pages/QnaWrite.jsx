import React, { useEffect, useState } from 'react';
import { useNavigate, useParams } from 'react-router-dom';
import { supportApi } from '../api/supportApi';
import withSupportSession from '../components/withSupportSession';
import { SupportPhotos, UploadNotice } from '../components/SupportPhotos';
import { useSupportSubmission } from '../hooks/useSupportSubmission';
import styles from './Support.module.css';
import {
  validateTitle,
  validateContent,
} from '../../../shared/utils/validators';

const QNA_CATEGORIES = [
  { code: 'QNA_CONTRACT', label: '계약 문의' },
  { code: 'QNA_PAYMENT', label: '결제/환불' },
  { code: 'QNA_FACILITY', label: '시설 이용' },
  { code: 'QNA_ROOMSERVICE', label: '룸서비스' },
  { code: 'QNA_MOVEINOUT', label: '입주/퇴거' },
  { code: 'QNA_ETC', label: '기타' },
];

export default withSupportSession(QnaWrite, '1:1 문의');

function QnaWrite({ role, user }) {
  const navigate = useNavigate();
  const { qnaId } = useParams();
  const isEdit = Boolean(qnaId);

  const [form, setForm] = useState({ qnaTitle: '', qnaCtnt: '', code: '' });
  const [loading, setLoading] = useState(isEdit);
  const { files, setFiles, submitting, saved, submit } =
    useSupportSubmission('QNA');

  const isAdmin = role === 'admin';
  const isTenant = role === 'tenant';
  const canCreate = isAdmin || isTenant;

  useEffect(() => {
    if (!isEdit || (!isAdmin && !isTenant)) {
      setLoading(false);
      return;
    }
    const request = new AbortController();
    const { signal } = request;
    supportApi
      .getQnaDetail(qnaId, signal)
      .then((res) => {
        if (signal.aborted) return;
        if (isTenant && !isAdmin && res.userId !== user.userId) {
          alert('본인이 작성한 문의만 수정할 수 있습니다.');
          navigate(`/support/qna/${qnaId}`);
          return;
        }
        setForm({
          qnaTitle: res.qnaTitle ?? '',
          qnaCtnt: res.qnaCtnt ?? '',
          code: res.code ?? '',
        });
      })
      .catch((err) => {
        if (signal.aborted) return;
        alert(err.message || '문의 내용을 불러오지 못했습니다.');
        navigate('/support/qna');
      })
      .finally(() => {
        if (!signal.aborted) setLoading(false);
      });
    return () => request.abort();
  }, [isEdit, isAdmin, isTenant, qnaId, user.userId, navigate]);

  if (!isEdit && !canCreate) {
    return (
      <div className={styles.container}>
        <div className={styles.card}>
          <h2 className={styles.sectionTitle}>접근 권한 없음</h2>
          <p style={{ marginBottom: 16 }}>
            1:1 문의 작성은 관리자와 입주자만 가능합니다.
          </p>
          <button
            className={styles.pageBtn}
            onClick={() => navigate('/support/qna')}
          >
            목록으로
          </button>
        </div>
      </div>
    );
  }
  if (isEdit && !isAdmin && !isTenant) {
    return (
      <div className={styles.container}>
        <div className={styles.card}>
          <h2 className={styles.sectionTitle}>접근 권한 없음</h2>
          <p style={{ marginBottom: 16 }}>
            1:1 문의 수정은 관리자 또는 본인만 가능합니다.
          </p>
          <button
            className={styles.pageBtn}
            onClick={() => navigate(`/support/qna/${qnaId}`)}
          >
            상세로
          </button>
        </div>
      </div>
    );
  }
  if (loading) return <div style={{ padding: 24 }}>로딩중...</div>;

  const handleChange = (field, value) =>
    setForm((prev) => ({ ...prev, [field]: value }));

  const handleSubmit = async () => {
    if (!isEdit && !form.code) return alert('문의 유형을 선택해주세요.');
    const titleErr = validateTitle(form.qnaTitle, '제목');
    if (titleErr) return alert(titleErr);
    const ctntErr = validateContent(form.qnaCtnt, '내용', 10);
    if (ctntErr) return alert(ctntErr);
    if (form.qnaCtnt.trim().length > 2000)
      return alert('내용은 2000자 이하로 입력해주세요.');
    try {
      const done = await submit(async (signal) => {
        if (isEdit) {
          await supportApi.updateQna(qnaId, form, signal);
          return Number(qnaId);
        }
        const created = await supportApi.createQna(form, signal);
        return created?.qnaId;
      });
      if (!done) return;
      alert(isEdit ? '문의가 수정되었습니다.' : '문의가 등록되었습니다.');
      navigate(isEdit ? `/support/qna/${qnaId}` : '/support/qna');
    } catch (err) {
      alert(
        err.message ||
          (isEdit ? '수정에 실패했습니다.' : '등록에 실패했습니다.')
      );
    }
  };

  return (
    <div className={styles.container}>
      <div className={styles.card}>
        <h2 className={styles.sectionTitle}>
          {isEdit ? '1:1 문의 수정' : '1:1 문의 작성'}
        </h2>

        <label className={styles.formLabel}>문의 유형</label>
        <select
          className={styles.formSelect}
          value={form.code}
          onChange={(e) => handleChange('code', e.target.value)}
          disabled={submitting || !!saved || isEdit}
        >
          <option value="">유형 선택</option>
          {QNA_CATEGORIES.map((cat) => (
            <option key={cat.code} value={cat.code}>
              {cat.label}
            </option>
          ))}
        </select>

        <label className={styles.formLabel}>제목</label>
        <input
          className={styles.formInput}
          type="text"
          placeholder="제목을 입력하세요."
          value={form.qnaTitle}
          onChange={(e) => handleChange('qnaTitle', e.target.value)}
          disabled={submitting || !!saved}
        />

        <label className={styles.formLabel}>내용</label>
        <textarea
          className={styles.formTextarea}
          placeholder="문의 내용을 입력하세요."
          value={form.qnaCtnt}
          onChange={(e) => handleChange('qnaCtnt', e.target.value)}
          disabled={submitting || !!saved}
        />

        {/* 사진 첨부 */}
        <label className={styles.formLabel}>사진 첨부 (선택)</label>
        <SupportPhotos
          files={files}
          setFiles={setFiles}
          disabled={submitting}
          label="사진 선택"
        />
        <UploadNotice saved={saved} listPath="/support/qna" />

        <div style={{ display: 'flex', gap: 8, marginTop: 8 }}>
          <button
            className={styles.buttonPrimary}
            onClick={handleSubmit}
            disabled={submitting || (!!saved && (!saved.id || !files.length))}
          >
            {saved
              ? submitting
                ? '업로드 중...'
                : '사진 다시 업로드'
              : submitting
                ? isEdit
                  ? '수정 중...'
                  : '등록 중...'
                : isEdit
                  ? '수정'
                  : '등록'}
          </button>
          <button
            className={styles.pageBtn}
            onClick={() =>
              isEdit
                ? navigate(`/support/qna/${qnaId}`)
                : navigate('/support/qna')
            }
            disabled={submitting}
          >
            {saved ? '돌아가기' : '취소'}
          </button>
        </div>
      </div>
    </div>
  );
}
