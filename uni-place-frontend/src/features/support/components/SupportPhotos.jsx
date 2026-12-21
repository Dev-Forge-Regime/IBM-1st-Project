import { useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import styles from '../pages/Support.module.css';

export const photoTypes = [
  'image/png',
  'image/jpeg',
  'image/gif',
  'image/webp',
];

function SelectedPhoto({ file, remove, disabled }) {
  const [url, setUrl] = useState('');
  useEffect(() => {
    const preview = URL.createObjectURL(file);
    setUrl(preview);
    return () => URL.revokeObjectURL(preview);
  }, [file]);

  return (
    <div className={styles.selectedPhoto}>
      {url && <img src={url} alt={file.name} />}
      <button
        type="button"
        aria-label={`${file.name} 제거`}
        disabled={disabled}
        onClick={remove}
      >
        ×
      </button>
    </div>
  );
}

export function SupportPhotos({ files, setFiles, disabled, label }) {
  const input = useRef(null);
  function addPhotos(event) {
    const selection = Array.from(event.target.files ?? []);
    event.target.value = '';
    const valid = selection.filter(
      (file) => photoTypes.includes(file.type) && file.size > 0
    );
    if (valid.length !== selection.length)
      alert(
        '내용이 있는 이미지 파일(PNG, JPG, GIF, WEBP)만 업로드 가능합니다.'
      );
    setFiles((previous) => [...previous, ...valid]);
  }

  return (
    <div>
      <input
        type="file"
        hidden
        ref={input}
        disabled={disabled}
        multiple
        aria-label="사진 첨부"
        accept={photoTypes.join(',')}
        onChange={addPhotos}
      />
      <button
        type="button"
        className={styles.pageBtn}
        disabled={disabled}
        onClick={() => input.current?.click()}
      >
        + {label}
      </button>
      {files.length > 0 && (
        <div className={styles.photoGrid}>
          {files.map((file, index) => (
            <SelectedPhoto
              key={index}
              file={file}
              disabled={disabled}
              remove={() =>
                setFiles((list) => list.filter((_, i) => i !== index))
              }
            />
          ))}
        </div>
      )}
    </div>
  );
}

export function UploadNotice({ saved, listPath }) {
  if (!saved) return null;
  return (
    <p role="alert" className={styles.errorMsg}>
      글은 저장했지만 사진 업로드를 확인할 수 없습니다.{' '}
      {saved.id ? (
        <>
          <Link to={`${listPath}/${saved.id}`}>저장한 글 보기</Link>
          에서 첨부 상태를 확인하거나 사진만 다시 업로드해 주세요.
        </>
      ) : (
        <Link to={listPath}>목록에서 저장한 글을 확인해 주세요.</Link>
      )}
    </p>
  );
}
