// 경로: org/myweb/uniplace/domain/reservation/api/admin/AdminTourReservationController.java
package org.myweb.uniplace.domain.reservation.api.admin;

import org.myweb.uniplace.domain.reservation.api.dto.response.TourReservationResponse;
import org.myweb.uniplace.domain.reservation.application.TourReservationService;
import org.myweb.uniplace.domain.reservation.domain.entity.TourReservationEntity;
import org.myweb.uniplace.domain.reservation.domain.enums.TourStatus;
import org.myweb.uniplace.domain.reservation.repository.TourReservationRepository;
import org.myweb.uniplace.domain.user.domain.entity.User;
import org.myweb.uniplace.domain.user.domain.enums.UserRole;
import org.myweb.uniplace.domain.user.repository.UserRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.response.ApiResponse;
import org.myweb.uniplace.global.response.PageResponse;
import org.myweb.uniplace.global.security.AuthUser;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
@RequestMapping("/admin/tour-reservations") // ✅ 사용자용과 분리
public class AdminTourReservationController {

    private final TourReservationRepository tourReservationRepository;
    private final TourReservationService tourReservationService;
    private final UserRepository users;

    @GetMapping
    public ResponseEntity<ApiResponse<PageResponse<TourReservationResponse>>> list(
            @AuthenticationPrincipal AuthUser principal,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "size", defaultValue = "10") int size,
            @RequestParam(name = "sort", defaultValue = "tourId") String sort,
            @RequestParam(name = "direct", defaultValue = "DESC") String direct
    ) {
        requireAdministrator(principal);
        if (page < 1) page = 1;
        if (size < 1) size = 10;

        Sort.Direction direction =
                "ASC".equalsIgnoreCase(direct) ? Sort.Direction.ASC : Sort.Direction.DESC;

        Pageable pageable = PageRequest.of(page - 1, size, direction, sort);

        Page<TourReservationEntity> result = status == null || status.isBlank()
                ? tourReservationRepository.findAll(pageable)
                : tourReservationRepository.findByTourSt(TourStatus.valueOf(status), pageable);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.ok(PageResponse.of(result.map(TourReservationResponse::fromEntity))));
    }

    @GetMapping("/{tourId}")
    public ResponseEntity<ApiResponse<TourReservationResponse>> detail(
            @AuthenticationPrincipal AuthUser principal,
            @PathVariable("tourId") Integer tourId
    ) {
        requireAdministrator(principal);
        var response = tourReservationRepository.findByTourId(tourId)
                .map(TourReservationResponse::fromEntity)
                .orElseThrow(() -> new BusinessException(ErrorCode.TOUR_RESERVATION_NOT_FOUND));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.ok(response));
    }

    @PutMapping("/status/{tourId}")
    public ApiResponse<Void> changeStatus(
            @AuthenticationPrincipal AuthUser principal,
            @PathVariable("tourId") Integer tourId,
            @RequestParam("status") TourStatus status
    ) {
        requireAdministrator(principal);
        tourReservationService.adminChangeStatus(tourId, status);
        return ApiResponse.ok();
    }

    private void requireAdministrator(AuthUser principal) {
        if (principal == null) throw new BusinessException(ErrorCode.UNAUTHORIZED);
        var user = users.findById(principal.getUserId()).filter(User::canLogin)
                .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED));
        if (user.getUserRole() != UserRole.admin) throw new BusinessException(ErrorCode.FORBIDDEN);
    }
}
