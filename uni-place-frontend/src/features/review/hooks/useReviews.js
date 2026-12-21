// features/review/hooks/useReviews.js
import { useCallback, useEffect, useRef, useState } from 'react';
import { reviewApi } from '../api/reviewApi';

/* ── 에러 코드 → 사용자 메세지 매핑 ── */
export function reviewErrorMessage(e, fallback) {
  const code = e?.errorCode || '';
  const msg = e?.message || '';
  const MAP = {
    REVIEW_409: '이미 이 방에 리뷰를 작성하셨습니다.',
    REVIEW_403: '해당 리뷰에 접근 권한이 없습니다.',
    REVIEW_403_1: '입주자만 리뷰를 작성·수정·삭제할 수 있습니다.',
    REVIEW_403_2:
      '입주를 시작했거나 거주한 적이 있는 방에만 리뷰를 작성할 수 있습니다.',
    REVIEW_404: '리뷰를 찾을 수 없습니다.',
    ROOM_404: '해당 방을 찾을 수 없습니다.',
  };
  return MAP[code] || msg || fallback || '오류가 발생했어요.';
}

// ── 내부 공통 페이지 훅 ──────────────────────────────────────
function usePaginatedReviews(fetcher) {
  const latest = useRef(null);
  const [items, setItems] = useState([]);
  const [pagination, setPagination] = useState({
    page: 0,
    size: 10,
    totalElements: 0,
    totalPages: 0,
  });
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState(null);

  const fetch = useCallback(
    async (page = 0) => {
      const request = Symbol();
      latest.current = request;
      setLoading(true);
      setError(null);
      try {
        const data = await fetcher(page);
        if (request !== latest.current) return;
        setItems(data?.content ?? []);
        setPagination({
          // Requests are zero-based, while PageResponse.page starts at 1.
          page,
          size: data?.size ?? 10,
          totalElements: data?.totalElements ?? 0,
          totalPages: data?.totalPages ?? 0,
        });
      } catch (e) {
        if (request !== latest.current) return;
        setError(e.message || '불러오지 못했어요.');
        setItems([]);
      } finally {
        if (request === latest.current) setLoading(false);
      }
    },
    [fetcher]
  );

  const goToPage = useCallback((p) => fetch(p), [fetch]);
  const refetch = useCallback(
    () => fetch(pagination.page),
    [fetch, pagination.page]
  );

  return { items, pagination, loading, error, goToPage, refetch, fetch };
}

/* ──────────────────────────────────────────
 * 1. 방별 리뷰 목록 (public)
 *    roomId 필수 / 자동 최초 조회
 * ────────────────────────────────────────── */
export function useRoomReviews(roomId, size = 10) {
  const { items, pagination, loading, error, goToPage, refetch, fetch } =
    usePaginatedReviews(
      useCallback(
        (page) => reviewApi.getListByRoom(roomId, { page, size }),
        [roomId, size]
      )
    );

  useEffect(() => {
    if (roomId) fetch(0);
  }, [roomId, fetch]);

  return { reviews: items, pagination, loading, error, goToPage, refetch };
}

/* ──────────────────────────────────────────
 * 2. 내 리뷰 목록 (auth)
 * ────────────────────────────────────────── */
export function useMyReviews(size = 10) {
  const { items, pagination, loading, error, goToPage, refetch, fetch } =
    usePaginatedReviews(
      useCallback((page) => reviewApi.getMyList({ page, size }), [size])
    );

  useEffect(() => {
    fetch(0);
  }, [fetch]);

  return { reviews: items, pagination, loading, error, goToPage, refetch };
}

// ── 리뷰 상세 조회 시 중복 조회수 방지 ──
// StrictMode에서 useEffect가 2번 실행되는 것을 막기 위해 5000ms로 설정
const READ_COUNT_DEDUPE_MS = 5000;
function shouldIncreaseReviewReadCount(reviewId) {
  if (!reviewId) return false;
  const key = `review-read:${reviewId}`;
  const now = Date.now();
  try {
    const prev = Number(sessionStorage.getItem(key) || 0);
    if (now - prev < READ_COUNT_DEDUPE_MS) return false;
    sessionStorage.setItem(key, String(now));
    return true;
  } catch {
    return true;
  }
}

/* ──────────────────────────────────────────
 * 3. 리뷰 상세 (public)
 * ────────────────────────────────────────── */
export function useReviewDetail(reviewId, { countView = true } = {}) {
  const [review, setReview] = useState(null);
  const [loading, setLoading] = useState(!!reviewId);
  const [error, setError] = useState(null);
  const latest = useRef(null);

  const load = useCallback(
    async (count) => {
      if (!reviewId) return;
      const request = Symbol();
      latest.current = request;
      setLoading(true);
      setError(null);
      try {
        const increaseReadCount =
          count && shouldIncreaseReviewReadCount(reviewId);
        const data = await reviewApi.getDetail(reviewId, { increaseReadCount });
        if (request !== latest.current) return;
        if (Number(data?.reviewId) !== Number(reviewId))
          throw new Error('리뷰를 찾을 수 없습니다.');
        setReview(data);
      } catch (e) {
        if (request !== latest.current) return;
        setReview(null);
        setError(e.message || '불러오지 못했어요.');
      } finally {
        if (request === latest.current) setLoading(false);
      }
    },
    [reviewId]
  );

  useEffect(() => {
    if (!reviewId) return;
    // Skip the probe mount in StrictMode before counting the public view.
    let active = true;
    queueMicrotask(() => {
      if (active) load(countView);
    });
    return () => {
      active = false;
      latest.current = null;
    };
  }, [reviewId, countView, load]);

  const refetch = useCallback(() => load(false), [load]);
  return { review, loading, error, refetch };
}

export function useReviewLike(review, user, onLiked) {
  const [pending, setPending] = useState(false);
  const [change, setChange] = useState(null);
  const state = change?.review === review ? change : review;
  const liked = !!user && state?.likedByMe === true;
  const likeCount = state?.likeCount ?? 0;
  const [likeError, setLikeError] = useState('');
  const handleLike = async () => {
    if (!user || !review || pending) return;
    setPending(true);
    setLikeError('');
    try {
      if (liked) await reviewApi.unlikeReview(review.reviewId);
      else await reviewApi.likeReview(review.reviewId);
      const next = {
        likedByMe: !liked,
        likeCount: Math.max(0, likeCount + (liked ? -1 : 1)),
      };
      setChange({ review, ...next });
      onLiked?.(review.reviewId, next);
    } catch (error) {
      setLikeError(error.message || '좋아요를 변경할 수 없습니다.');
    } finally {
      setPending(false);
    }
  };
  return { liked, likeCount, likePending: pending, likeError, handleLike };
}

/* ──────────────────────────────────────────
 * 4. 방 리뷰 요약 (public)
 *    → { roomId, avgRating, reviewCount }
 * ────────────────────────────────────────── */
export function useRoomReviewSummary(roomId) {
  const [summary, setSummary] = useState(null);
  const [loading, setLoading] = useState(false);

  useEffect(() => {
    if (!roomId) return;
    setLoading(true);
    reviewApi
      .getRoomSummary(roomId)
      .then(setSummary)
      .catch(() => {})
      .finally(() => setLoading(false));
  }, [roomId]);

  return { summary, loading };
}

/* ──────────────────────────────────────────
 * 5. 리뷰 CRUD 액션 (auth)
 *    create / update / remove
 * ────────────────────────────────────────── */
export function useReviewActions() {
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState(null);

  const active = useRef(false);
  const pending = useRef(false);
  useEffect(() => {
    active.current = true;
    return () => {
      active.current = false;
    };
  }, []);

  const run = useCallback(async (action, message) => {
    if (pending.current) return false;
    pending.current = true;
    setSubmitting(true);
    setError(null);
    try {
      await action();
      // Callers navigate on success. Do not redirect a new account or page.
      return active.current;
    } catch (e) {
      if (active.current) setError(reviewErrorMessage(e, message));
      return false;
    } finally {
      pending.current = false;
      if (active.current) setSubmitting(false);
    }
  }, []);

  const create = useCallback(
    (body, files = []) =>
      run(() => reviewApi.create(body, files), '리뷰 등록에 실패했어요.'),
    [run]
  );
  const update = useCallback(
    (reviewId, body, deleteFiles, files = []) =>
      run(
        () => reviewApi.update(reviewId, body, deleteFiles, files),
        '리뷰 수정에 실패했어요.'
      ),
    [run]
  );
  const remove = useCallback(
    (reviewId) =>
      run(() => reviewApi.remove(reviewId), '리뷰 삭제에 실패했어요.'),
    [run]
  );

  return { create, update, remove, submitting, error };
}
