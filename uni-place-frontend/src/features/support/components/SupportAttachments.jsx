import { useEffect, useReducer, useRef, useState } from 'react';
import { supportApi } from '../api/supportApi';
import { useSupportSubmission } from '../hooks/useSupportSubmission';
import { photoTypes, SupportPhotos } from './SupportPhotos';
import styles from '../pages/Support.module.css';

const previewFallback = '미리보기를 표시할 수 없습니다.';

function fileError(error, fallback) {
  if (error.status === 401 || error.status === 403)
    return '첨부파일에 접근할 권한이 없습니다.';
  if (error.status === 404) return '첨부파일을 찾을 수 없습니다.';
  return fallback;
}

function Attachment({ file }) {
  const { fileId, originFilename } = file;
  const name = originFilename || `첨부파일-${fileId}`;
  const [preview, setPreview] = useState(null);
  const [previewError, setPreviewError] = useState('');
  const [expanded, setExpanded] = useState(false);
  const [downloading, setDownloading] = useState(false);
  const [downloadError, setDownloadError] = useState('');
  const download = useRef(null);

  useEffect(() => {
    const request = new AbortController();
    let url;
    supportApi
      .getAttachment(fileId, 'view', request.signal)
      .then((blob) => {
        if (request.signal.aborted) return;
        if (!photoTypes.includes(blob.type)) {
          setPreviewError(previewFallback);
          return;
        }
        url = URL.createObjectURL(blob);
        setPreview(url);
      })
      .catch((error) => {
        if (!request.signal.aborted)
          setPreviewError(fileError(error, previewFallback));
      });
    return () => {
      request.abort();
      download.current?.abort();
      if (url) URL.revokeObjectURL(url);
    };
  }, [fileId]);

  async function handleDownload() {
    if (download.current) return;
    const request = new AbortController();
    download.current = request;
    setDownloading(true);
    setDownloadError('');
    try {
      const blob = await supportApi.getAttachment(
        fileId,
        'download',
        request.signal
      );
      if (request.signal.aborted) return;
      const link = document.createElement('a');
      const url = URL.createObjectURL(blob);
      try {
        link.href = url;
        link.download = name.replace(/[/\\]/g, '_');
        document.body.append(link);
        link.click();
      } finally {
        link.remove();
        setTimeout(() => URL.revokeObjectURL(url), 1000);
      }
    } catch (error) {
      if (!request.signal.aborted)
        setDownloadError(
          fileError(error, '첨부파일을 다운로드할 수 없습니다.')
        );
    } finally {
      download.current = null;
      if (!request.signal.aborted) setDownloading(false);
    }
  }

  return (
    <div className={styles.attachment}>
      {previewError ? (
        <span>
          {name} {previewError}
        </span>
      ) : preview ? (
        <button
          className={styles.attachmentPreview}
          type="button"
          aria-label={`${name} ${expanded ? '축소' : '확대'}`}
          aria-expanded={expanded}
          onClick={() => setExpanded(!expanded)}
        >
          <img
            src={preview}
            alt={name}
            onError={() => setPreviewError(previewFallback)}
          />
        </button>
      ) : (
        <span>사진 불러오는 중…</span>
      )}
      <button
        type="button"
        className={styles.pageBtn}
        onClick={handleDownload}
        disabled={downloading}
      >
        {downloading ? '다운로드 중…' : '다운로드'}
      </button>
      {downloadError && <p role="alert">{downloadError}</p>}
    </div>
  );
}

export default function SupportAttachments({
  parentType,
  parentId,
  canUpload,
}) {
  const [attachments, setAttachments] = useState([]);
  const [listError, setListError] = useState('');
  const [version, reload] = useReducer((n) => n + 1, 0);
  const { files, setFiles, submitting, saved, submit } =
    useSupportSubmission(parentType);

  useEffect(() => {
    const request = new AbortController();
    setListError('');
    supportApi
      .getFilesByParent(parentType, parentId, request.signal)
      .then((result) => {
        if (!request.signal.aborted) setAttachments(result);
      })
      .catch((error) => {
        if (request.signal.aborted) return;
        setAttachments([]);
        setListError(fileError(error, '첨부파일 목록을 불러오지 못했습니다.'));
      });
    return () => request.abort();
  }, [parentType, parentId, version]);

  async function upload() {
    if (!canUpload || !files.length) return;
    if (await submit(() => parentId)) reload();
  }

  return (
    <section aria-label="첨부파일" className={styles.attachments}>
      {listError && (
        <p role="alert">
          {listError}{' '}
          <button type="button" onClick={reload}>
            다시 시도
          </button>
        </p>
      )}
      {attachments.length > 0 && (
        <>
          <p className={styles.formLabel}>첨부 사진</p>
          <div className={styles.photoGrid}>
            {attachments.map((file) => (
              <Attachment key={file.fileId} file={file} />
            ))}
          </div>
        </>
      )}
      {canUpload && (
        <>
          <SupportPhotos
            files={files}
            setFiles={setFiles}
            disabled={submitting}
            label="사진 추가"
          />
          {saved && (
            <p role="alert">
              사진 업로드를 확인할 수 없습니다. 첨부 상태를 확인하고 다시 시도해
              주세요.
            </p>
          )}
          {files.length > 0 && (
            <button
              type="button"
              className={styles.buttonPrimary}
              onClick={upload}
              disabled={submitting}
            >
              {submitting ? '업로드 중...' : `사진 ${files.length}장 업로드`}
            </button>
          )}
        </>
      )}
    </section>
  );
}
