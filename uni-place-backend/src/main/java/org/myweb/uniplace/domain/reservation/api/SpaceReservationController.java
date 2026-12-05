// 경로: org/myweb/uniplace/domain/reservation/api/SpaceReservationController.java
package org.myweb.uniplace.domain.reservation.api;

import jakarta.servlet.http.HttpServletResponse;
import java.time.LocalDate;

import org.myweb.uniplace.domain.reservation.api.dto.request.CreateSpaceReservationRequest;
import org.myweb.uniplace.domain.reservation.api.dto.response.SpaceReservableResponse;
import org.myweb.uniplace.domain.reservation.api.dto.response.SpaceReservationResponse;
import org.myweb.uniplace.domain.reservation.application.SpaceReservationService;
import org.myweb.uniplace.domain.reservation.domain.enums.SpaceReservationStatus;
import org.myweb.uniplace.global.response.ApiResponse;
import org.myweb.uniplace.global.response.PageResponse;
import org.myweb.uniplace.global.security.AuthUser;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
@RequestMapping("/space-reservations")
public class SpaceReservationController {

    private final SpaceReservationService spaceReservationService;

    // ✅ 건물 -> 공용공간 + 예약가능(고정) 시간대 조회
    // 예) /space-reservations/spaces?buildingId=1&date=2026-02-22&page=1&size=10
    @GetMapping("/spaces")
    public ApiResponse<PageResponse<SpaceReservableResponse>> reservableSpaces(
            @AuthenticationPrincipal AuthUser me,
            @RequestParam(name = "buildingId") Integer buildingId,
            @RequestParam(name = "date") LocalDate date,
            @RequestParam(name = "spaceName", required = false) String spaceName,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "size", defaultValue = "10") int size,
            @RequestParam(name = "sort", defaultValue = "spaceId") String sort,
            @RequestParam(name = "direct", defaultValue = "DESC") String direct
    ) {
        if (page < 1) page = 1;
        if (size < 1) size = 10;

        Sort.Direction direction =
                "ASC".equalsIgnoreCase(direct) ? Sort.Direction.ASC : Sort.Direction.DESC;

        Pageable pageable = PageRequest.of(page - 1, size, direction, sort);

        return ApiResponse.ok(PageResponse.of(
                spaceReservationService.reservableSpaces(me, buildingId, date, spaceName, pageable)
        ));
    }

    @GetMapping("/spaces/{spaceId}")
    public ApiResponse<SpaceReservableResponse> reservableSpace(
            @AuthenticationPrincipal AuthUser me,
            @PathVariable("spaceId") Integer spaceId,
            @RequestParam("buildingId") Integer buildingId,
            @RequestParam("date") LocalDate date
    ) {
        return ApiResponse.ok(spaceReservationService.reservableSpace(me, buildingId, spaceId, date));
    }

    // ✅ tenant만 예약 생성
    @PostMapping
    public ApiResponse<SpaceReservationResponse> create(
            @AuthenticationPrincipal AuthUser me,
            @Validated @RequestBody CreateSpaceReservationRequest request
    ) {
        return ApiResponse.ok(spaceReservationService.create(me, request));
    }

    @GetMapping("/requests/{key}")
    public ApiResponse<SpaceReservationResponse> reservationByRequestKey(
            @AuthenticationPrincipal AuthUser me,
            @PathVariable("key") String key,
            HttpServletResponse response
    ) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, CacheControl.noStore().getHeaderValue());
        return ApiResponse.ok(spaceReservationService.findByRequestKey(me, key));
    }

    // ✅ 내 예약 조회
    @GetMapping("/me")
    public ApiResponse<PageResponse<SpaceReservationResponse>> myReservations(
            @AuthenticationPrincipal AuthUser me,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "size", defaultValue = "10") int size,
            @RequestParam(name = "sort", defaultValue = "reservationId") String sort,
            @RequestParam(name = "direct", defaultValue = "DESC") String direct
    ) {
        if (page < 1) page = 1;
        if (size < 1) size = 10;

        Sort.Direction direction =
                "ASC".equalsIgnoreCase(direct) ? Sort.Direction.ASC : Sort.Direction.DESC;

        Pageable pageable = PageRequest.of(page - 1, size, direction, sort);

        return ApiResponse.ok(PageResponse.of(
                spaceReservationService.myReservations(me, parseStatus(status), pageable)
        ));
    }

    private static SpaceReservationStatus parseStatus(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        try {
            return SpaceReservationStatus.valueOf(status.strip());
        } catch (IllegalArgumentException ignored) {
            throw new IllegalArgumentException("예약 상태 값이 올바르지 않습니다.");
        }
    }

    // ✅ 내 예약 취소
    @PutMapping("/cancel/{reservationId}")
    public ApiResponse<SpaceReservationResponse> cancel(
            @AuthenticationPrincipal AuthUser me,
            @PathVariable("reservationId") Integer reservationId
    ) {
        return ApiResponse.ok(spaceReservationService.cancel(me, reservationId));
    }
}
