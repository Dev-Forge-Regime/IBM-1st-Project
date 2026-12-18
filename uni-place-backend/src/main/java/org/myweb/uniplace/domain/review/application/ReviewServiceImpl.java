// 경로: org/myweb/uniplace/domain/review/application/ReviewServiceImpl.java
package org.myweb.uniplace.domain.review.application;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;

import org.myweb.uniplace.domain.file.api.dto.request.FileUploadRequest;
import org.myweb.uniplace.domain.file.api.dto.response.FileResponse;
import org.myweb.uniplace.domain.file.application.FileService;
import org.myweb.uniplace.domain.notification.application.NotificationService;
import org.myweb.uniplace.domain.notification.domain.enums.NotificationType;
import org.myweb.uniplace.domain.notification.domain.enums.TargetType;
import org.myweb.uniplace.domain.property.repository.RoomRepository;
import org.myweb.uniplace.domain.contract.domain.enums.ContractStatus;
import org.myweb.uniplace.domain.review.api.dto.request.ReviewCreateRequest;
import org.myweb.uniplace.domain.review.api.dto.request.ReviewUpdateRequest;
import org.myweb.uniplace.domain.review.api.dto.response.ReviewResponse;
import org.myweb.uniplace.domain.review.api.dto.response.ReviewRoomOption;
import org.myweb.uniplace.domain.review.api.dto.response.ReviewRoomSummaryResponse;
import org.myweb.uniplace.domain.review.domain.entity.Review;
import org.myweb.uniplace.domain.review.repository.ReviewRepository;
import org.myweb.uniplace.domain.user.repository.UserRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.response.PageResponse;
import org.myweb.uniplace.global.security.CurrentAdministrator;
import org.myweb.uniplace.global.security.CurrentViewer;
import org.myweb.uniplace.domain.ai.application.moderation.BannedWordService;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
@Transactional
public class ReviewServiceImpl implements ReviewService {

    private static final String FILE_PARENT_TYPE = "REVIEW";

    private final ReviewRepository reviewRepository;
    private final ReviewResponses responses;
    private final CurrentAdministrator administrators;
    private final Clock clock;
    private final RoomRepository roomRepository;
    private final FileService fileService;
    private final NotificationService notificationService;
    private final UserRepository userRepository;
    private final BannedWordService bannedWordService;

    // ─────────────────────────────────────────────────────────────────────
    // 조회
    // ─────────────────────────────────────────────────────────────────────

    @Override
    @Transactional(readOnly = true)
    public PageResponse<ReviewResponse> getAllReviews(Pageable pageable) {
        Pageable pageReq = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize());
        return responses.page(reviewRepository.findAllByOrderByReviewIdDesc(pageReq), false);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<ReviewResponse> getReviewListByRoom(Integer roomId, Pageable pageable) {
        Pageable pageReq = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize());
        return responses.page(reviewRepository.findByRoomIdOrderByReviewIdDesc(roomId, pageReq), false);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ReviewRoomOption> getMyReviewRooms(Integer roomId) {
        return eligibleRooms(requireCurrentUserId(), roomId);
    }

    private List<ReviewRoomOption> eligibleRooms(String userId, Integer roomId) {
        return reviewRepository.findReviewRooms(userId, roomId, LocalDate.now(clock),
                List.of(ContractStatus.active, ContractStatus.ended));
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<ReviewResponse> getMyReviews(Pageable pageable) {
        String userId = requireCurrentUserId();
        Pageable pageReq = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize());
        return responses.page(reviewRepository.findByUserIdOrderByReviewIdDesc(userId, pageReq), false);
    }

    @Override
    public ReviewResponse getReviewDetail(int reviewId, boolean increaseReadCount) {
        if (increaseReadCount) {
            reviewRepository.incrementReadCount(reviewId);
        }
        return responses.detail(reviewRepository.findById(reviewId)
                .orElseThrow(() -> new BusinessException(ErrorCode.REVIEW_NOT_FOUND)));
    }

    @Override
    @Transactional(readOnly = true)
    public ReviewRoomSummaryResponse getRoomReviewSummary(Integer roomId) {
        double avg = reviewRepository.avgRatingByRoomId(roomId);
        long count = reviewRepository.countByRoomId(roomId);
        double rounded = Math.round(avg * 10.0) / 10.0;

        return ReviewRoomSummaryResponse.builder()
                .roomId(roomId)
                .avgRating(rounded)
                .reviewCount(count)
                .build();
    }

    // ─────────────────────────────────────────────────────────────────────
    // 등록
    // ─────────────────────────────────────────────────────────────────────

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void createReview(ReviewCreateRequest request, List<MultipartFile> files) {
        String userId = requireCurrentUserId();
        // 동일 계정의 동시 등록은 중복 검사 전에 직렬화한다.
        userRepository.findForCheckoutByUserId(userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));

        var rooms = eligibleRooms(userId, request.getRoomId());
        if (rooms.isEmpty()) {
            roomRepository.findById(request.getRoomId())
                    .filter(room -> !room.isDeleted() && !room.getBuilding().isDeleted())
                    .orElseThrow(() -> new BusinessException(ErrorCode.ROOM_NOT_FOUND));
            throw new BusinessException(ErrorCode.REVIEW_NO_CONTRACT);
        }
        if (rooms.getFirst().reviewId() != null) {
            throw new BusinessException(ErrorCode.REVIEW_DUPLICATE);
        }

        Review review = Review.builder()
                .userId(userId)
                .roomId(request.getRoomId())
                .rating(request.getRating())
                .reviewTitle(bannedWordService.filter(request.getReviewTitle()))
                .reviewCtnt(bannedWordService.filter(request.getReviewCtnt()))
                .code(request.getCode())
                .build();

        Review saved = reviewRepository.save(review);

        boolean hasFile = uploadFiles(saved.getReviewId(), files);
        saved.markFile(hasFile);
        saved.markReply(false);

        notificationService.notifyAdmins(
                NotificationType.RVW_NEW.name(),
                "새 리뷰가 등록되었습니다. (roomId=" + request.getRoomId() + ", 별점=" + request.getRating() + "★)",
                userId,
                TargetType.review,
                saved.getReviewId(),
                "/admin/reviews"
        );
    }

    // ─────────────────────────────────────────────────────────────────────
    // 수정
    // ─────────────────────────────────────────────────────────────────────

    @Override
    public void updateReview(int reviewId, ReviewUpdateRequest request, boolean deleteFiles, List<MultipartFile> files) {
        String me = requireCurrentUserId();
        Review review = findReviewOrThrow(reviewId);

        if (!me.equals(review.getUserId())) {
            throw new BusinessException(ErrorCode.REVIEW_ACCESS_DENIED);
        }
        
        String filteredTitle = request.getReviewTitle() == null ? null : bannedWordService.filter(request.getReviewTitle());
        String filteredContent = request.getReviewCtnt() == null ? null : bannedWordService.filter(request.getReviewCtnt());

        review.update(request.getRating(), filteredTitle, filteredContent, request.getCode());

        if (deleteFiles) {
            softDeleteAllFiles(reviewId);
            review.markFile(false);
        }

        if (hasValidFiles(files)) {
            softDeleteAllFiles(reviewId);
            boolean uploaded = uploadFiles(reviewId, files);
            review.markFile(uploaded);
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // 삭제
    // ─────────────────────────────────────────────────────────────────────

    @Override
    public void deleteReview(int reviewId) {
        String me = requireCurrentUserId();
        Review review = findReviewOrThrow(reviewId);

        if (!me.equals(review.getUserId())) {
            throw new BusinessException(ErrorCode.REVIEW_ACCESS_DENIED);
        }

        softDeleteAllFiles(reviewId);
        reviewRepository.deleteById(reviewId);
    }

    // ─────────────────────────────────────────────────────────────────────
    // helpers
    // ─────────────────────────────────────────────────────────────────────

    private boolean uploadFiles(Integer reviewId, List<MultipartFile> files) {
        if (!hasValidFiles(files)) return false;

        FileUploadRequest req = FileUploadRequest.builder()
                .fileParentType(FILE_PARENT_TYPE)
                .fileParentId(reviewId)
                .files(files)
                .build();

        fileService.uploadFiles(req);
        return true;
    }

    private void softDeleteAllFiles(Integer reviewId) {
        List<FileResponse> existing = fileService.getActiveFiles(FILE_PARENT_TYPE, reviewId);
        if (existing != null && !existing.isEmpty()) {
            List<Integer> ids = existing.stream().map(FileResponse::getFileId).toList();
            fileService.softDeleteFilesByParent(FILE_PARENT_TYPE, reviewId, ids);
        }
    }

    private boolean hasValidFiles(List<MultipartFile> files) {
        return files != null && files.stream().anyMatch(f -> f != null && !f.isEmpty());
    }

    private Review findReviewOrThrow(int reviewId) {
        return reviewRepository.findForUpdate(reviewId)
                .orElseThrow(() -> new BusinessException(ErrorCode.REVIEW_NOT_FOUND));
    }

    private String requireCurrentUserId() {
        var viewer = CurrentViewer.current(administrators);
        if (viewer.userId() == null) throw new BusinessException(ErrorCode.UNAUTHORIZED);
        return viewer.userId();
    }
}
