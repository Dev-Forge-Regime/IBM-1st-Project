import React, { useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { supportApi } from '../api/supportApi';
import withSupportSession from '../components/withSupportSession';
import { SupportPhotos, UploadNotice } from '../components/SupportPhotos';
import { useSupportSubmission } from '../hooks/useSupportSubmission';
import styles from './Support.module.css';
import {
  validateTitle,
  validateContent,
} from '../../../shared/utils/validators';

const COMPLAIN_CATEGORIES = [
  { code: 'COMP_PERSONAL', label: '개인' },
  { code: 'COMP_FACILITY', label: '시설' },
  { code: 'COMP_NOISE', label: '소음' },
  { code: 'COMP_CONTRACT', label: '입주/계약' },
  { code: 'COMP_SAFETY', label: '안전' },
  { code: 'COMP_ETC', label: '기타' },
];

export default withSupportSession(ComplainWrite, '민원 접수');

function ComplainWrite({ role }) {
  const navigate = useNavigate();
  const [form, setForm] = useState({ compTitle: '', compCtnt: '', code: '' });
  const { files, setFiles, submitting, saved, submit } =
    useSupportSubmission('COMPLAIN');

  const canCreate = role === 'admin' || role === 'tenant';
  if (!canCreate) {
    return (
      <div className={styles.container}>
        <div className={styles.card}>
          <h2 className={styles.sectionTitle}>접근 권한 없음</h2>
          <p style={{ marginBottom: 16 }}>
            민원 작성은 관리자와 입주민만 가능합니다.
          </p>
          <button
            className={styles.pageBtn}
            onClick={() => navigate('/support/complain')}
          >
            목록으로
          </button>
        </div>
      </div>
    );
  }

  const handleChange = (field, value) =>
    setForm((prev) => ({ ...prev, [field]: value }));

  const handleSubmit = async () => {
    if (!form.code) return alert('민원 유형을 선택해주세요.');
    const titleErr = validateTitle(form.compTitle, '제목');
    if (titleErr) return alert(titleErr);
    const ctntErr = validateContent(form.compCtnt, '내용', 10);
    if (ctntErr) return alert(ctntErr);
    if (form.compCtnt.trim().length > 2000)
      return alert('내용은 2000자 이하로 입력해주세요.');
    try {
      const done = await submit(async (signal) => {
        const created = await supportApi.createComplain(form, signal);
        return created?.compId;
      });
      if (!done) return;
      alert('민원이 접수되었습니다.');
      navigate('/support/complain');
    } catch (err) {
      if (Number(err?.status) === 401) {
        alert('로그인이 만료되었습니다. 다시 로그인해주세요.');
        navigate('/login', { state: { from: '/support/complain/write' } });
        return;
      }
      alert(err.message || '등록에 실패했습니다.');
    }
  };

  return (
    <div className={styles.container}>
      <div className={styles.card}>
        <h2 className={styles.sectionTitle}>민원 작성</h2>

        <label className={styles.formLabel}>민원 유형</label>
        <select
          className={styles.formSelect}
          value={form.code}
          onChange={(e) => handleChange('code', e.target.value)}
          disabled={submitting || !!saved}
        >
          <option value="">유형 선택</option>
          {COMPLAIN_CATEGORIES.map((cat) => (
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
          value={form.compTitle}
          onChange={(e) => handleChange('compTitle', e.target.value)}
          disabled={submitting || !!saved}
        />

        <label className={styles.formLabel}>내용</label>
        <textarea
          className={styles.formTextarea}
          placeholder="민원 내용을 입력하세요."
          value={form.compCtnt}
          onChange={(e) => handleChange('compCtnt', e.target.value)}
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
        <UploadNotice saved={saved} listPath="/support/complain" />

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
                ? '등록 중...'
                : '등록'}
          </button>
          <button
            className={styles.pageBtn}
            onClick={() => navigate('/support/complain')}
            disabled={submitting}
          >
            {saved ? '돌아가기' : '취소'}
          </button>
        </div>
      </div>
    </div>
  );
}
