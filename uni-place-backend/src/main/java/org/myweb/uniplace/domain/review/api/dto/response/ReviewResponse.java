// 경로: org/myweb/uniplace/domain/review/api/dto/response/ReviewResponse.java
package org.myweb.uniplace.domain.review.api.dto.response;

import java.time.LocalDateTime;
import java.util.List;

import org.myweb.uniplace.domain.file.api.dto.response.FileResponse;
import org.myweb.uniplace.domain.property.domain.entity.Room;
import org.myweb.uniplace.domain.review.domain.entity.Review;
import org.myweb.uniplace.domain.user.domain.entity.User;

import org.myweb.uniplace.global.security.CurrentViewer;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.*;

@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ReviewResponse {

    private Integer reviewId;
    private String userId; // 기존 API의 표시용 닉네임
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String realUserId;
    private boolean mine;
    private Integer roomId;

    /** 별점 1~5 */
    private Integer rating;

    private String reviewTitle;
    private String reviewCtnt;

    private String code;
    private String fileCk;
    private String replyCk;

    private int readCount;
    private long likeCount;
    private boolean likedByMe;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    /**
     * 파일(이미지) 목록.
     * - 목록 API: 썸네일 1장만 포함
     * - 상세 API: 전체 파일 포함
     */
    private List<FileResponse> files;

    /**
     * 썸네일 URL: files 중 첫 번째 이미지의 viewUrl.
     * fileCk='N' 이거나 이미지 파일이 없으면 null.
     */
    private String thumbnailUrl;

    // ─── 방/건물 요약 정보 ─────────────────────────────────────────────
    private Integer buildingId;
    private String buildingNm;
    private Integer roomNo;

    /** 방 정보까지 채우는 버전 */
    public static ReviewResponse fromEntity(Review e, List<FileResponse> files, Room room, User author,
                                                long likeCount, boolean likedByMe, CurrentViewer viewer) {
        Integer buildingId = null;
        String buildingNm  = null;
        Integer roomNo     = null;

        if (room != null) {
            roomNo = room.getRoomNo();
            if (room.getBuilding() != null) {
                buildingId = room.getBuilding().getBuildingId();
                buildingNm = room.getBuilding().getBuildingNm();
            }
        }

        String nickname = author == null ? null : author.getUserNickname();
        String displayName = nickname == null || nickname.isBlank() || nickname.trim().equalsIgnoreCase(e.getUserId())
                ? "입주자" : nickname;

        return ReviewResponse.builder()
                .reviewId(e.getReviewId())
                .userId(displayName)
                .realUserId(viewer.administrator() ? e.getUserId() : null)
                .mine(viewer.owns(e.getUserId()))
                .roomId(e.getRoomId())
                .rating(e.getRating())
                .reviewTitle(e.getReviewTitle())
                .reviewCtnt(e.getReviewCtnt())
                .code(e.getCode())
                .fileCk(e.getFileCk())
                .replyCk(e.getReplyCk())
                .readCount(e.getReadCount())
                .likeCount(likeCount)
                .likedByMe(likedByMe)
                .createdAt(e.getCreatedAt())
                .updatedAt(e.getUpdatedAt())
                .files(files)
                .thumbnailUrl(resolveThumbnail(files))
                .buildingId(buildingId)
                .buildingNm(buildingNm)
                .roomNo(roomNo)
                .build();
    }

    /** 이미지 확장자인 첫 번째 파일의 viewUrl 반환 */
    public static String resolveThumbnail(List<FileResponse> files) {
        if (files == null || files.isEmpty()) return null;
        return files.stream().filter(ReviewResponse::isImage).map(FileResponse::getViewUrl).findFirst().orElse(null);
    }

    public static boolean isImage(FileResponse file) {
        if (file.getFileType() == null) return false;
        String type = file.getFileType().toLowerCase(java.util.Locale.ROOT);
        return type.startsWith("image/") || List.of(".png", ".jpg", ".jpeg", ".gif", ".webp").contains(type);
    }
}
