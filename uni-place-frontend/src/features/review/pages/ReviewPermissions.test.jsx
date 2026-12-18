import React from 'react';
import {
  act,
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from '@testing-library/react';
import { MemoryRouter, Routes, Route } from 'react-router-dom';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { adminApi } from '../../admin/api/adminApi';
import { contractApi } from '../../contract/api/contractApi';
import { communityApi } from '../../community/api/communityApi';
import { propertyApi } from '../../property/api/propertyApi';
import { useAuth } from '../../user/hooks/useAuth';
import { reviewApi } from '../api/reviewApi';
import { reviewRooms } from '../hooks/useReviewRooms';
import CommunityHome from '../../community/pages/CommunityHome';
import RoomDetail from '../../property/pages/RoomDetail';
import MyReviewsDetail from './MyReviewsDetail';
import MyReviewsList from './MyReviewsList';
import ReviewWrite from './ReviewWrite';
import ReviewModal from '../components/ReviewModal';

vi.mock('../../../app/layouts/components/Header', () => ({
  default: () => null,
}));
vi.mock('../../../app/layouts/components/Footer', () => ({
  default: () => null,
}));
vi.mock('../../reservation/pages/TourReservationCreate', () => ({
  default: () => null,
}));
vi.mock('../../reservation/pages/TourReservationList', () => ({
  default: () => null,
}));
vi.mock('../../file/components/ImageGallery', () => ({ default: () => null }));
vi.mock('../../user/hooks/useAuth', () => ({ useAuth: vi.fn() }));
vi.mock('../../user/components/UserStatusModal', () => ({
  default: ({ userId }) => <div role="dialog">{userId}</div>,
}));
vi.mock('../../contract/api/contractApi', () => ({
  contractApi: { myContracts: vi.fn() },
}));
vi.mock('../../community/api/communityApi', () => ({
  communityApi: { getBoards: vi.fn() },
}));
vi.mock('../../property/api/propertyApi', () => ({
  propertyApi: { getRoomDetail: vi.fn() },
}));
vi.mock('../../admin/api/adminApi', () => ({
  adminApi: { adminDeleteReview: vi.fn(), adminDeleteBoard: vi.fn() },
}));
vi.mock('../api/reviewApi', () => ({
  reviewApi: {
    getDetail: vi.fn(),
    getMyList: vi.fn(),
    getListByRoom: vi.fn(),
    getRoomSummary: vi.fn(),
    likeReview: vi.fn(),
    unlikeReview: vi.fn(),
    getAll: vi.fn(),
    update: vi.fn(),
    create: vi.fn(),
    remove: vi.fn(),
  },
}));

const reviewer = { userId: 'resident', userRole: 'user' };
const admin = { userId: 'moderator', userRole: 'admin' };
const review = {
  reviewId: 95,
  userId: '입주자',
  mine: true,
  reviewTitle: '거주 후기',
  reviewCtnt: '편안한 공간이었습니다.',
  rating: 4,
  likedByMe: true,
  likeCount: 5,
};
const prior = {
  roomId: 13,
  buildingNm: '하늘',
  roomNo: 701,
  contractStatus: 'ended',
  contractStart: '2020-01-01',
  contractEnd: '2099-02-01',
};
const viewer = (user) => useAuth.mockReturnValue({ user, loading: false });
const list = (item) => ({ content: [item], totalPages: 1, page: 1 });

function page(url = '/reviews/95') {
  return (
    <MemoryRouter initialEntries={[url]}>
      <Routes>
        <Route path="/reviews/:reviewId" element={<MyReviewsDetail />} />
        <Route path="/reviews/my" element={<MyReviewsList />} />
        <Route path="/reviews/:reviewId/edit" element={<ReviewWrite />} />
        <Route path="/reviews/write" element={<ReviewWrite />} />
        <Route path="/community" element={<CommunityHome />} />
        <Route path="/rooms/:roomId" element={<RoomDetail />} />
      </Routes>
    </MemoryRouter>
  );
}

function modal(mode = 'detail', id = 95) {
  return <ReviewModal mode={mode} reviewId={id} onClose={vi.fn()} />;
}

const button = (name) => screen.getByRole('button', { name });

beforeEach(() => {
  vi.resetAllMocks();
  vi.stubGlobal(
    'confirm',
    vi.fn(() => true)
  );
  viewer(reviewer);
  reviewApi.getDetail.mockResolvedValue(review);
  reviewApi.getMyList.mockResolvedValue(list(review));
  reviewApi.getAll.mockResolvedValue(list(review));
  reviewApi.getListByRoom.mockResolvedValue(list(review));
  reviewApi.getRoomSummary.mockResolvedValue({ reviewCount: 1, avgRating: 4 });
  contractApi.myContracts.mockResolvedValue([prior]);
  propertyApi.getRoomDetail.mockResolvedValue({
    roomId: 13,
    roomNo: 701,
    files: [],
  });
});

afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
  sessionStorage.clear();
});

test('a former tenant can edit with mine alone; editing and reloading never increment the public view count', async () => {
  render(<React.StrictMode>{page()}</React.StrictMode>);
  await screen.findByText('거주 후기');
  expect(reviewApi.getDetail).toHaveBeenCalledExactlyOnceWith(95, {
    increaseReadCount: true,
  });
  expect(button('삭제')).toBeVisible();
  expect(button(/좋아요 5/)).toHaveAttribute('aria-pressed', 'true');
  fireEvent.click(button('수정'));
  const dialog = within(screen.getByRole('dialog', { name: '리뷰 수정' }));
  const title = await dialog.findByDisplayValue('거주 후기');
  fireEvent.change(title, { target: { value: '수정된 후기' } });
  reviewApi.getDetail.mockResolvedValue({
    ...review,
    reviewTitle: '수정된 후기',
  });
  fireEvent.click(dialog.getByRole('button', { name: '수정 완료' }));
  await screen.findByText('수정된 후기');
  expect(reviewApi.update).toHaveBeenCalledExactlyOnceWith(
    95,
    expect.objectContaining({ reviewTitle: '수정된 후기' }),
    false,
    []
  );
  expect(
    reviewApi.getDetail.mock.calls.map(
      ([, options]) => options.increaseReadCount
    )
  ).toEqual([true, false, false]);
  expect(button(/좋아요 5/)).toHaveAttribute('aria-pressed', 'true');
});

test('matching a display name or stale ID never grants edit permission, including direct URLs and modals', async () => {
  reviewApi.getDetail.mockResolvedValue({
    ...review,
    mine: false,
    userId: 'resident',
    realUserId: 'resident',
  });
  const detail = render(page());
  await screen.findByText('거주 후기');
  expect(screen.queryByRole('button', { name: '수정' })).toBeNull();
  expect(screen.queryByRole('button', { name: '삭제' })).toBeNull();
  detail.unmount();
  const edit = render(page('/reviews/95/edit'));
  expect(await screen.findByRole('alert')).toHaveTextContent(
    '본인이 작성한 리뷰'
  );
  expect(screen.queryByRole('textbox')).toBeNull();
  edit.unmount();
  render(modal('edit'));
  expect(await screen.findByRole('alert')).toHaveTextContent(
    '본인이 작성한 리뷰'
  );
  expect(screen.queryByRole('textbox')).toBeNull();
  expect(reviewApi.update).not.toHaveBeenCalled();
});

test('the moderator targets the account ID, and a role change clears the prior modal and privileges', async () => {
  viewer(admin);
  reviewApi.getDetail.mockResolvedValue({
    ...review,
    mine: false,
    realUserId: 'private-id',
  });
  const view = render(page());
  await screen.findByText('거주 후기');
  fireEvent.click(button('입주자'));
  expect(screen.getByRole('dialog')).toHaveTextContent('private-id');
  viewer({ ...admin, userRole: 'user' });
  view.rerender(page());
  expect(screen.queryByRole('dialog')).toBeNull();
  await screen.findByText('거주 후기');
  expect(screen.queryByRole('button', { name: /관리자 삭제/ })).toBeNull();
  expect(screen.queryByTitle('회원 정보/상태 변경')).toBeNull();
});

test('a display label without a verified ID cannot open an admin action', async () => {
  viewer(admin);
  reviewApi.getDetail.mockResolvedValue({ ...review, mine: false });
  render(page());
  await screen.findByText('입주자');
  expect(screen.queryByTitle('회원 정보/상태 변경')).toBeNull();
  expect(screen.queryByRole('button', { name: /관리자 삭제/ })).toBeNull();
});

test('a pending result for another account cannot restore a private modal or likes', async () => {
  let finish;
  reviewApi.getDetail.mockReturnValueOnce(
    new Promise((resolve) => {
      finish = resolve;
    })
  );
  const view = render(modal());
  await waitFor(() => expect(reviewApi.getDetail).toHaveBeenCalledTimes(1));
  viewer(null);
  reviewApi.getDetail.mockResolvedValue({
    ...review,
    mine: false,
    reviewTitle: '공개 리뷰',
  });
  view.rerender(modal());
  await screen.findByText('공개 리뷰');
  await act(async () => finish(review));
  expect(screen.queryByText('거주 후기')).toBeNull();
  expect(screen.queryByRole('button', { name: '수정' })).toBeNull();
  expect(screen.queryByRole('button', { name: /좋아요/ })).toBeNull();
});

test('community moderation deletes the actual review, including in the detail dialog', async () => {
  viewer(admin);
  const other = { ...review, mine: false, realUserId: 'private-id' };
  reviewApi.getAll.mockResolvedValue(list(other));
  reviewApi.getDetail.mockResolvedValue(other);
  render(page('/community?tab=REVIEW'));
  await screen.findByText('거주 후기');
  fireEvent.click(button('삭제'));
  await waitFor(() =>
    expect(adminApi.adminDeleteReview).toHaveBeenCalledExactlyOnceWith(95)
  );
  fireEvent.click(await screen.findByRole('button', { name: '거주 후기' }));
  fireEvent.click(await screen.findByRole('button', { name: /관리자 삭제/ }));
  expect(adminApi.adminDeleteReview.mock.calls).toEqual([[95], [95]]);
  expect(adminApi.adminDeleteBoard).not.toHaveBeenCalled();
  expect(reviewApi.remove).not.toHaveBeenCalled();
});

test('review likes stay synchronized with the list after editing and closing the dialog', async () => {
  render(page('/community?tab=REVIEW'));
  fireEvent.click(await screen.findByRole('button', { name: '거주 후기' }));
  fireEvent.click(await screen.findByRole('button', { name: '좋아요 5' }));
  await screen.findByRole('button', { name: '좋아요 4' });
  expect(reviewApi.unlikeReview).toHaveBeenCalledExactlyOnceWith(95);
  fireEvent.click(button('수정'));
  await screen.findByDisplayValue('거주 후기');
  fireEvent.click(button('상세로 돌아가기'));
  expect(button('좋아요 4')).toHaveAttribute('aria-pressed', 'false');
  fireEvent.click(button('리뷰 닫기'));
  expect(screen.getByRole('table')).toHaveTextContent('🤍 4');
  expect(reviewApi.getDetail).toHaveBeenCalledTimes(1);
});

test('a list page uses zero-based requests despite the one-based response', async () => {
  reviewApi.getMyList
    .mockResolvedValueOnce({ ...list(review), totalPages: 2 })
    .mockResolvedValueOnce({
      ...list({
        ...review,
        reviewId: 96,
        reviewTitle: '다음 후기',
        mine: false,
      }),
      totalPages: 2,
      page: 2,
    });
  render(page('/reviews/my'));
  await screen.findByText('거주 후기');
  expect(button('이전')).toBeDisabled();
  fireEvent.click(button('다음'));
  await screen.findByText('다음 후기');
  expect(button('다음')).toBeDisabled();
  expect(screen.queryByRole('button', { name: '삭제' })).toBeNull();
  expect(
    reviewApi.getMyList.mock.calls.map(([options]) => options.page)
  ).toEqual([0, 1]);
});

test('KST midnight makes started active and early ended tenancies eligible once per room', () => {
  vi.useFakeTimers();
  vi.setSystemTime(new Date('2026-01-01T14:59:59Z'));
  const rows = [
    prior,
    {
      ...prior,
      roomId: 14,
      contractStatus: 'active',
      contractStart: '2026-01-02',
    },
    prior,
    { ...prior, roomId: 15, contractStatus: 'cancelled' },
    { ...prior, roomId: 16, contractStart: '2026-02-31' },
    { ...prior, roomId: 17, contractStart: '2027-01-01' },
  ];
  expect(reviewRooms(rows).map((r) => r.roomId)).toEqual([13]);
  vi.setSystemTime(new Date('2026-01-01T15:00:00Z'));
  expect(reviewRooms(rows).map((r) => r.roomId)).toEqual([13, 14]);
});

test('the write route offers the previously missing room selection for a former tenant', async () => {
  render(page('/reviews/write'));
  const selector = await screen.findByRole('combobox', {
    name: '리뷰 작성할 방',
  });
  expect(button('리뷰 등록')).toBeDisabled();
  fireEvent.change(selector, { target: { value: '13' } });
  fireEvent.click(button('별점 5점'));
  fireEvent.click(button('리뷰 등록'));
  await waitFor(() =>
    expect(reviewApi.create).toHaveBeenCalledExactlyOnceWith(
      expect.objectContaining({ roomId: 13, rating: 5 }),
      []
    )
  );
});

test('switching role or account clears the selected room and ignores a late contract response', async () => {
  const view = render(page('/reviews/write'));
  const chooser = await screen.findByRole('combobox');
  fireEvent.change(chooser, { target: { value: '13' } });
  expect(chooser).toHaveValue('13');

  let finish;
  contractApi.myContracts.mockReturnValueOnce(
    new Promise((resolve) => {
      finish = resolve;
    })
  );
  viewer({ ...reviewer, userRole: 'tenant' });
  view.rerender(page('/reviews/write'));
  expect(screen.queryByRole('combobox')).toBeNull();
  contractApi.myContracts.mockResolvedValue([
    { ...prior, roomId: 22, roomNo: 904 },
  ]);
  viewer({ userId: 'second', userRole: 'tenant' });
  view.rerender(page('/reviews/write'));
  await screen.findByRole('option', { name: /904호/ });
  await act(async () => finish([prior]));
  expect(screen.getByRole('combobox')).toHaveValue('');
  expect(screen.queryByRole('option', { name: /701호/ })).toBeNull();
  expect(button('리뷰 등록')).toBeDisabled();
});

test('a future lease grants neither room page nor direct URL write access', async () => {
  contractApi.myContracts.mockResolvedValue([
    { ...prior, contractStart: '2099-01-01', contractStatus: 'active' },
  ]);
  const room = render(page('/rooms/13'));
  await screen.findByText('거주 후기');
  expect(button(/리뷰 작성/)).toBeDisabled();
  room.unmount();
  render(page('/reviews/write?roomId=13'));
  expect(await screen.findByRole('alert')).toHaveTextContent('입주');
  expect(screen.queryByRole('button', { name: '리뷰 등록' })).toBeNull();
});

test('room moderation opens the account without opening a review or increasing views', async () => {
  viewer(admin);
  reviewApi.getListByRoom.mockResolvedValue(
    list({ ...review, mine: false, realUserId: 'private-id' })
  );
  render(page('/rooms/13'));
  await screen.findByText('거주 후기');
  fireEvent.click(button('입주자'));
  expect(screen.getByRole('dialog')).toHaveTextContent('private-id');
  expect(reviewApi.getDetail).not.toHaveBeenCalled();
});

test('an older review response cannot overwrite the board tab after navigation', async () => {
  let finish;
  reviewApi.getAll.mockReturnValueOnce(
    new Promise((resolve) => {
      finish = resolve;
    })
  );
  communityApi.getBoards.mockResolvedValue(
    list({ boardId: 12, boardTitle: '게시판 소식', userId: '동네 주민' })
  );
  render(page('/community?tab=REVIEW'));
  fireEvent.click(button('전체'));
  await screen.findByText('게시판 소식');
  await act(async () => finish(list(review)));
  expect(screen.getByText('게시판 소식')).toBeVisible();
  expect(screen.queryByText('거주 후기')).toBeNull();
});
