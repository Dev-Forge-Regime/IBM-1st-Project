import { useEffect, useRef, useState } from 'react';
import { supportApi } from '../api/supportApi';

// Saving the post and attaching photos are separate requests. After a
// successful save, a retry must target that post even if the upload failed.
export function useSupportSubmission(parentType) {
  const [files, setFiles] = useState([]);
  const [saved, setSaved] = useState(null);
  const [submitting, setSubmitting] = useState(false);
  const request = useRef(null);
  useEffect(() => () => request.current?.abort(), []);

  const submit = async (savePost) => {
    if (request.current) return false;
    const controller = new AbortController();
    request.current = controller;
    const { signal } = controller;
    setSubmitting(true);
    try {
      const id = saved ? saved.id : await savePost(signal);
      if (signal.aborted) return false;
      if (!files.length) return true;
      if (!Number.isSafeInteger(id) || id < 1) {
        setSaved({ id: null });
        return false;
      }
      try {
        await supportApi.uploadFiles(parentType, id, files, signal);
        if (signal.aborted) return false;
        setSaved(null);
        setFiles([]);
        return true;
      } catch {
        if (!signal.aborted) setSaved({ id });
        return false;
      }
    } catch (error) {
      if (!signal.aborted) throw error;
      return false;
    } finally {
      request.current = null;
      if (!signal.aborted) setSubmitting(false);
    }
  };

  return { files, setFiles, saved, submitting, submit };
}
