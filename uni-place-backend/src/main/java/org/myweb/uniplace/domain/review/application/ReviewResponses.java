package org.myweb.uniplace.domain.review.application;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.domain.file.api.dto.response.FileResponse;
import org.myweb.uniplace.domain.file.application.FileService;
import org.myweb.uniplace.domain.property.domain.entity.Room;
import org.myweb.uniplace.domain.property.repository.RoomRepository;
import org.myweb.uniplace.domain.review.api.dto.response.ReviewResponse;
import org.myweb.uniplace.domain.review.domain.entity.Review;
import org.myweb.uniplace.domain.review.repository.ReviewLikeRepository;
import org.myweb.uniplace.domain.user.domain.entity.User;
import org.myweb.uniplace.domain.user.repository.UserRepository;
import org.myweb.uniplace.global.response.PageResponse;
import org.myweb.uniplace.global.security.CurrentAdministrator;
import org.myweb.uniplace.global.security.CurrentViewer;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
class ReviewResponses {
    private final CurrentAdministrator administrators;
    private final ReviewLikeRepository likes;
    private final UserRepository users;
    private final RoomRepository rooms;
    private final FileService files;

    PageResponse<ReviewResponse> page(Page<Review> page, boolean adminFiles) {
        var viewer = CurrentViewer.current(administrators);
        List<Integer> ids = page.stream().map(Review::getReviewId).toList();
        Map<Integer, Long> counts = new HashMap<>();
        Set<Integer> liked = new HashSet<>();
        Map<String, User> authors = new HashMap<>();
        Map<Integer, Room> locations = new HashMap<>();
        if (!ids.isEmpty()) {
            likes.countGroupByReviewIds(ids).forEach(row -> counts.put((Integer) row[0], (Long) row[1]));
            if (viewer.userId() != null) liked.addAll(likes.findLikedReviewIds(viewer.userId(), ids));
            users.findAllById(page.stream().map(Review::getUserId).distinct().toList())
                    .forEach(user -> authors.put(user.getUserId(), user));
            rooms.findAllById(page.stream().map(Review::getRoomId).distinct().toList())
                    .forEach(room -> locations.put(room.getRoomId(), room));
        }
        boolean includeDeleted = adminFiles && viewer.administrator();
        Map<Integer, List<FileResponse>> attachments = includeDeleted ? Map.of()
                : files.getActiveFilesMap("REVIEW", page.stream().filter(ReviewResponses::hasFiles)
                        .map(Review::getReviewId).toList());
        return PageResponse.of(page.map(review -> {
            int id = review.getReviewId();
            List<FileResponse> images = includeDeleted && hasFiles(review)
                    ? files.getAllFilesForAdmin("REVIEW", id)
                    : attachments.getOrDefault(id, List.of()).stream().filter(ReviewResponse::isImage)
                            .limit(1).map(FileResponse::withoutStorageLocation).toList();
            return ReviewResponse.fromEntity(review, images, locations.get(review.getRoomId()),
                    authors.get(review.getUserId()), counts.getOrDefault(id, 0L), liked.contains(id), viewer);
        }));
    }

    ReviewResponse detail(Review review) {
        var viewer = CurrentViewer.current(administrators);
        int id = review.getReviewId();
        List<FileResponse> attachments = hasFiles(review)
                ? files.getActiveFiles("REVIEW", id).stream().map(FileResponse::withoutStorageLocation).toList() : null;
        boolean liked = viewer.userId() != null && likes.existsByIdUserIdAndIdReviewId(viewer.userId(), id);
        return ReviewResponse.fromEntity(review, attachments, rooms.findById(review.getRoomId()).orElse(null),
                users.findById(review.getUserId()).orElse(null), likes.countByIdReviewId(id), liked, viewer);
    }

    private static boolean hasFiles(Review review) {
        return "Y".equalsIgnoreCase(review.getFileCk());
    }
}
