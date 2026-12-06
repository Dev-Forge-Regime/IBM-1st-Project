// 경로: org/myweb/uniplace/domain/reservation/application/TourReservationServiceImpl.java
package org.myweb.uniplace.domain.reservation.application;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

import org.myweb.uniplace.domain.property.domain.entity.Building;
import org.myweb.uniplace.domain.property.domain.entity.Room;
import org.myweb.uniplace.domain.property.domain.enums.RoomStatus;
import org.myweb.uniplace.domain.property.repository.BuildingRepository;
import org.myweb.uniplace.domain.property.repository.RoomRepository;

import org.myweb.uniplace.domain.reservation.api.dto.request.CancelTourReservationRequest;
import org.myweb.uniplace.domain.reservation.api.dto.request.CreateTourReservationRequest;
import org.myweb.uniplace.domain.reservation.api.dto.request.LookupTourReservationRequest;
import org.myweb.uniplace.domain.reservation.api.dto.request.RecoverTourReservationRequest;
import org.myweb.uniplace.domain.reservation.api.dto.response.TourReservableResponse;
import org.myweb.uniplace.domain.reservation.api.dto.response.TourReservationResponse;
import org.myweb.uniplace.domain.reservation.domain.TourContact;
import org.myweb.uniplace.domain.reservation.domain.entity.TourReservationEntity;
import org.myweb.uniplace.domain.reservation.domain.enums.TourFixedSlot;
import org.myweb.uniplace.domain.reservation.domain.enums.TourStatus;
import org.myweb.uniplace.domain.reservation.domain.policy.ReservationValidator;
import org.myweb.uniplace.domain.reservation.domain.policy.TourReservationConflictPolicy;
import org.myweb.uniplace.domain.reservation.repository.TourReservationRepository;

import org.myweb.uniplace.domain.notification.application.NotificationService;
import org.myweb.uniplace.domain.notification.domain.enums.NotificationType;
import org.myweb.uniplace.domain.notification.domain.enums.TargetType;

import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.slack.SlackNotificationService;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
@Transactional
public class TourReservationServiceImpl implements TourReservationService {

    private final TourReservationRepository tourReservationRepository;
    private final BuildingRepository buildingRepository;
    private final RoomRepository roomRepository;

    private final ReservationValidator reservationValidator;
    private final TourReservationConflictPolicy reservationConflictPolicy;
    private final Clock bookingClock;
    private final TourPinProtection pinProtection;

    private final NotificationService notificationService;
    private final SlackNotificationService slackNotificationService;

    private static final List<TourStatus> INACTIVE = List.of(TourStatus.cancelled, TourStatus.ended);

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TourReservationResponse create(CreateTourReservationRequest request) {

        if (request == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }

        String requestKey = request.getIdempotencyKey();
        if (requestKey != null) {
            // Keep the request row locked until the booking and its notification commit.
            tourReservationRepository.claimRequest(requestKey);
            Integer previousId = tourReservationRepository.findClaimedTourId(requestKey);
            if (previousId != null) {
                return replayTour(request);
            }
        }

        reservationValidator.validateTourTime(request.getTourStartAt(), request.getTourEndAt());
        reservationValidator.validateTourFixedSlot(request.getTourStartAt(), request.getTourEndAt());
        requireUpcoming(request.getTourStartAt());

        Building building = buildingRepository.findById(request.getBuildingId())
                .orElseThrow(() -> new BusinessException(ErrorCode.BUILDING_NOT_FOUND));

        // ✅ 삭제된 건물로 투어 예약 불가
        if (building.isDeleted()) {
            throw new BusinessException(ErrorCode.BUILDING_NOT_FOUND);
        }

        Room room = roomRepository.findByIdForTourBooking(request.getRoomId())
                .orElseThrow(() -> new BusinessException(ErrorCode.ROOM_NOT_FOUND));

        requireBookableRoom(room, building);
        requireUpcoming(request.getTourStartAt());

        reservationConflictPolicy.validateDuplicateTelTime(
                request.getTourTel(),
                request.getTourStartAt(),
                request.getTourEndAt()
        );

        reservationConflictPolicy.validateRoomConflict(
                room.getRoomId(),
                request.getTourStartAt(),
                request.getTourEndAt()
        );
        requireUpcoming(request.getTourStartAt());

        String pinToken = pinProtection.newToken(TourContact.normalize(request.getTourTel()), request.getTourPwd());
        if (pinToken == null && tourReservationRepository.existsByTourPinTokenIsNotNull()) {
            throw new BusinessException(ErrorCode.TOUR_PIN_STORAGE_UNAVAILABLE);
        }
        TourReservationEntity saved = tourReservationRepository.save(
                TourReservationEntity.builder()
                        .building(building)
                        .room(room)
                        .tourStartAt(request.getTourStartAt())
                        .tourEndAt(request.getTourEndAt())
                        .tourNm(request.getTourNm())
                        .tourTel(request.getTourTel())
                        .tourPwd(pinToken == null ? request.getTourPwd() : null)
                        .tourPinToken(pinToken)
                        .tourSt(TourStatus.requested)
                        .build()
        );

        if (requestKey != null) {
            tourReservationRepository.recordCreatedTour(requestKey, saved.getTourId());
        }

        String timeMsg = saved.getTourStartAt() + " ~ " + saved.getTourEndAt();

        notificationService.notifyAdmins(
                NotificationType.TOUR_REQ.name(),
                "투어 예약 요청이 생성되었습니다. buildingId=" + building.getBuildingId()
                        + ", roomId=" + room.getRoomId()
                        + ", tel=" + saved.getTourTel()
                        + ", name=" + saved.getTourNm()
                        + ", time=" + timeMsg,
                null,
                TargetType.tour,
                saved.getTourId(),
                "/admin/reservations/tours?tourId=" + saved.getTourId()
        );
        
        slackNotificationService.sendTourReservationAlert(
        	    saved.getTourId(),
        	    saved.getTourNm(),
        	    saved.getTourTel(),
        	    timeMsg
        	);

        return TourReservationResponse.fromEntity(saved);
    }

    private TourReservationResponse replayTour(CreateTourReservationRequest request) {
        String phone = TourContact.normalize(request.getTourTel());
        String pin = request.getTourPwd();
        TourReservationEntity tour = tourReservationRepository.findTourByRequestAndCredentials(
                request.getIdempotencyKey(), phone, pin, pinProtection.lookupTokens(phone, pin))
                .orElseThrow(() -> new BusinessException(ErrorCode.TOUR_RESERVATION_REQUEST_KEY_CONFLICT));
        if (!Objects.equals(tour.getBuilding().getBuildingId(), request.getBuildingId())
                || !Objects.equals(tour.getRoom().getRoomId(), request.getRoomId())
                || !Objects.equals(tour.getTourStartAt(), request.getTourStartAt())
                || !Objects.equals(tour.getTourEndAt(), request.getTourEndAt())
                || !Objects.equals(tour.getTourNm(), request.getTourNm())) {
            throw new BusinessException(ErrorCode.TOUR_RESERVATION_REQUEST_KEY_CONFLICT);
        }
        return TourReservationResponse.fromEntity(tour);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<TourReservationResponse> lookup(LookupTourReservationRequest request, TourStatus status,
                                                Pageable pageable) {
        String phone = TourContact.normalize(request.getTourTel());
        String pin = request.getTourPwd();
        List<String> tokens = pinProtection.lookupTokens(phone, pin);
        var page = tourReservationRepository.findByCredentials(phone, pin, tokens, status, pageable);

        if (page.isEmpty()
                && (status == null || !tourReservationRepository.existsByCredentials(phone, pin, tokens))) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }

        return page.map(TourReservationResponse::fromEntity);
    }

    @Override
    @Transactional(readOnly = true)
    public TourReservationResponse recover(RecoverTourReservationRequest request) {
        String phone = TourContact.normalize(request.getTourTel());
        String pin = request.getTourPwd();
        return tourReservationRepository.findTourByRequestAndCredentials(
                request.getIdempotencyKey(), phone, pin, pinProtection.lookupTokens(phone, pin))
                .map(TourReservationResponse::fromEntity)
                .orElseThrow(() -> new BusinessException(ErrorCode.TOUR_RESERVATION_NOT_FOUND));
    }

    @Override
    public TourReservationResponse cancel(Integer tourId, CancelTourReservationRequest request) {

        String phone = TourContact.normalize(request.getTourTel());
        String pin = request.getTourPwd();
        TourReservationEntity resv = tourReservationRepository.findByCredentialsForUpdate(
                tourId, phone, pin, pinProtection.lookupTokens(phone, pin))
                .orElseThrow(() -> new BusinessException(ErrorCode.TOUR_RESERVATION_ALREADY_CANCELLED));

        if (resv.getTourSt() == TourStatus.cancelled) {
            return TourReservationResponse.fromEntity(resv);
        }
        if (resv.getTourSt() == TourStatus.ended) {
            throw new BusinessException(ErrorCode.TOUR_RESERVATION_CANNOT_CANCEL);
        }

        resv.setTourSt(TourStatus.cancelled);

        String timeMsg = resv.getTourStartAt() + " ~ " + resv.getTourEndAt();

        notificationService.notifyAdmins(
                NotificationType.TOUR_CAN.name(),
                "투어 예약이 취소되었습니다. tourId=" + resv.getTourId()
                        + ", tel=" + resv.getTourTel()
                        + ", name=" + resv.getTourNm()
                        + ", time=" + timeMsg,
                null,
                TargetType.tour,
                resv.getTourId(),
                "/admin/reservations/tours?tourId=" + resv.getTourId()
        );

        return TourReservationResponse.fromEntity(resv);
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void adminChangeStatus(Integer tourId, TourStatus status) {
        Integer roomId = tourReservationRepository.findRoomIdForStatusChange(tourId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TOUR_STATUS_NOT_FOUND));
        Room room = roomRepository.findByIdForTourBooking(roomId)
                .orElseThrow(() -> new BusinessException(ErrorCode.ROOM_NOT_FOUND));
        TourReservationEntity booking = tourReservationRepository.findByIdForUpdate(tourId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TOUR_STATUS_NOT_FOUND));

        if (booking.getTourSt() == status) {
            return;
        }
        if (!INACTIVE.contains(status)) {
            requireUpcoming(booking.getTourStartAt());
            Building building = booking.getBuilding();
            if (building.isDeleted()) {
                throw new BusinessException(ErrorCode.BUILDING_NOT_FOUND);
            }
            requireBookableRoom(room, building);
            if (INACTIVE.contains(booking.getTourSt())) {
                reservationConflictPolicy.validateDuplicateTelTime(
                        booking.getTourTel(), booking.getTourStartAt(), booking.getTourEndAt());
                reservationConflictPolicy.validateRoomConflict(roomId, booking.getTourStartAt(), booking.getTourEndAt());
                requireUpcoming(booking.getTourStartAt());
            }
        }
        booking.setTourSt(status);
    }

    @Override
    @Transactional(readOnly = true)
    public TourReservableResponse reservableSlots(Integer buildingId, Integer roomId, LocalDate date) {

        if (buildingId == null || roomId == null || date == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }

        Building building = buildingRepository.findById(buildingId)
                .orElseThrow(() -> new BusinessException(ErrorCode.BUILDING_NOT_FOUND));

        // ✅ 삭제된 건물 슬롯 조회 불가
        if (building.isDeleted()) {
            throw new BusinessException(ErrorCode.BUILDING_NOT_FOUND);
        }

        Room room = roomRepository.findById(roomId)
                .orElseThrow(() -> new BusinessException(ErrorCode.ROOM_NOT_FOUND));

        // ✅ 삭제된 방 슬롯 조회 불가
        if (room.isDeleted()) {
            throw new BusinessException(ErrorCode.ROOM_NOT_FOUND);
        }

        if (room.getBuilding() == null || !building.getBuildingId().equals(room.getBuilding().getBuildingId())) {
            throw new BusinessException(ErrorCode.TOUR_RESERVATION_BUILDING_ROOM_MISMATCH);
        }

        var now = LocalDateTime.now(bookingClock);
        List<TourReservableResponse.TimeSlotResponse> available =
                room.getRoomSt() != RoomStatus.available || date.isBefore(now.toLocalDate())
                        ? List.of() : availableSlots(roomId, date, now);
        return TourReservableResponse.builder()
                .buildingId(buildingId)
                .roomId(roomId)
                .availableSlots(available)
                .build();
    }

    private List<TourReservableResponse.TimeSlotResponse> availableSlots(Integer roomId, LocalDate date, LocalDateTime now) {
        var dayStart = date.atStartOfDay();
        var dayEnd = date.plusDays(1).atStartOfDay();
        List<TourReservationEntity> reserved = tourReservationRepository.findActiveInDayRange(
                roomId, INACTIVE, dayStart, dayEnd
        );

        return Arrays.stream(TourFixedSlot.values())
                .map(slot -> {
                    LocalDateTime startAt = LocalDateTime.of(date, slot.getStart());
                    LocalDateTime endAt   = LocalDateTime.of(date, slot.getEnd());
                    return TourReservableResponse.TimeSlotResponse.builder()
                            .label(slot.label())
                            .startAt(startAt)
                            .endAt(endAt)
                            .build();
                })
                .filter(slot -> slot.getStartAt().isAfter(now))
                .filter(slot -> reserved.stream().noneMatch(booking ->
                        slot.getStartAt().isBefore(booking.getTourEndAt())
                                && slot.getEndAt().isAfter(booking.getTourStartAt())))
                .toList();
    }

    private void requireUpcoming(LocalDateTime startAt) {
        if (!startAt.isAfter(LocalDateTime.now(bookingClock))) {
            throw new BusinessException(ErrorCode.TOUR_RESERVATION_STARTED);
        }
    }

    private void requireBookableRoom(Room room, Building building) {
        if (room.isDeleted()) {
            throw new BusinessException(ErrorCode.ROOM_NOT_FOUND);
        }
        if (room.getBuilding() == null || !building.getBuildingId().equals(room.getBuilding().getBuildingId())) {
            throw new BusinessException(ErrorCode.TOUR_RESERVATION_BUILDING_ROOM_MISMATCH);
        }
        if (room.getRoomSt() != RoomStatus.available) {
            throw new BusinessException(ErrorCode.TOUR_RESERVATION_ROOM_UNAVAILABLE);
        }
    }
}
