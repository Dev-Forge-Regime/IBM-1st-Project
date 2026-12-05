// 경로: org/myweb/uniplace/domain/reservation/application/SpaceReservationServiceImpl.java
package org.myweb.uniplace.domain.reservation.application;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.regex.Pattern;

import org.myweb.uniplace.domain.property.api.dto.request.SpaceSearchRequest;
import org.myweb.uniplace.domain.property.api.dto.response.SpaceResponse;
import org.myweb.uniplace.domain.property.application.SpaceService;
import org.myweb.uniplace.domain.property.domain.entity.Building;
import org.myweb.uniplace.domain.property.domain.entity.CommonSpace;
import org.myweb.uniplace.domain.property.repository.BuildingRepository;
import org.myweb.uniplace.domain.property.repository.SpaceRepository;
import org.myweb.uniplace.domain.contract.repository.ContractRepository;

import org.myweb.uniplace.domain.reservation.api.dto.request.CancelSpaceReservationRequest;
import org.myweb.uniplace.domain.reservation.api.dto.request.CreateSpaceReservationRequest;
import org.myweb.uniplace.domain.reservation.api.dto.response.SpaceReservableResponse;
import org.myweb.uniplace.domain.reservation.api.dto.response.SpaceReservationResponse;
import org.myweb.uniplace.domain.reservation.domain.entity.SpaceReservationEntity;
import org.myweb.uniplace.domain.reservation.domain.enums.SpaceReservationStatus;
import org.myweb.uniplace.domain.reservation.domain.policy.ReservationValidator;
import org.myweb.uniplace.domain.reservation.domain.policy.SpaceReservationConflictPolicy;
import org.myweb.uniplace.domain.reservation.repository.SpaceReservationRepository;

import org.myweb.uniplace.domain.user.domain.entity.User;
import org.myweb.uniplace.domain.user.domain.enums.UserRole;
import org.myweb.uniplace.domain.user.repository.UserRepository;

import org.myweb.uniplace.domain.notification.application.NotificationService;
import org.myweb.uniplace.domain.notification.domain.enums.NotificationType;
import org.myweb.uniplace.domain.notification.domain.enums.TargetType;

import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.security.AuthUser;
import org.myweb.uniplace.global.slack.SlackNotificationService;
import org.springframework.data.domain.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
@Transactional
public class SpaceReservationServiceImpl implements SpaceReservationService {

    private static final Pattern REQUEST_KEY = Pattern.compile("[0-9a-f]{32}");

    private final SpaceReservationRepository spaceReservationRepository;
    private final BuildingRepository buildingRepository;
    private final SpaceRepository spaceRepository;
    private final ContractRepository contractRepository;

    private final SpaceService spaceService;
    private final UserRepository userRepository;

    private final ReservationValidator reservationValidator;
    private final SpaceReservationConflictPolicy spaceReservationConflictPolicy;

    // ✅ 알림
    private final NotificationService notificationService;
    private final SlackNotificationService slackNotificationService;

    private final SpaceSlotAvailability availability;

    /* =========================
       ✅ RESERVABLE
       ========================= */

    @Override
    @Transactional(readOnly = true)
    public Page<SpaceReservableResponse> reservableSpaces(AuthUser me, Integer buildingId, LocalDate date, Pageable pageable) {
        return reservableSpaces(me, buildingId, date, null, pageable);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<SpaceReservableResponse> reservableSpaces(AuthUser me, Integer buildingId, LocalDate date,
            String spaceName, Pageable pageable) {
        requireReservableBuilding(me, buildingId, date);

        Page<SpaceResponse> spaces;
        if (spaceName == null || spaceName.isBlank()) {
            SpaceSearchRequest request = SpaceSearchRequest.builder().buildingId(buildingId).build();
            spaces = spaceService.searchPage(request, pageable);
        } else {
            spaces = spaceRepository.findByBuilding_BuildingIdAndSpaceNmContainingIgnoreCase(
                    buildingId, spaceName.strip(), pageable).map(SpaceResponse::fromEntity);
        }

        var availableBySpace = availability.forDay(spaces.map(SpaceResponse::getSpaceId).getContent(), date);
        return spaces.map(space -> toReservableSpace(space, availableBySpace.get(space.getSpaceId())));
    }

    @Override
    @Transactional(readOnly = true)
    public SpaceReservableResponse reservableSpace(AuthUser me, Integer buildingId, Integer spaceId, LocalDate date) {
        requireReservableBuilding(me, buildingId, date);
        SpaceResponse space = spaceRepository.findBySpaceIdAndBuilding_BuildingId(spaceId, buildingId)
                .map(SpaceResponse::fromEntity)
                .orElseThrow(() -> new BusinessException(ErrorCode.SPACE_NOT_FOUND));
        return toReservableSpace(space, availability.forDay(List.of(spaceId), date).get(spaceId));
    }

    private SpaceReservableResponse toReservableSpace(SpaceResponse space,
            List<SpaceReservableResponse.TimeSlotResponse> slots) {
        return SpaceReservableResponse.builder()
                .buildingId(space.getBuildingId())
                .spaceId(space.getSpaceId())
                .spaceNm(space.getSpaceNm())
                .spaceCapacity(space.getSpaceCapacity())
                .availableSlots(slots)
                .build();
    }

    private void requireReservableBuilding(AuthUser me, Integer buildingId, LocalDate date) {
        if (buildingId == null || date == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }

        requireBookingContract(requireRegisteredIdentity(me), buildingId, date);

        Building reservableBuilding = buildingRepository.findById(buildingId)
                .orElseThrow(() -> new BusinessException(ErrorCode.BUILDING_NOT_FOUND));

        // ✅ 삭제된 건물의 공간 예약 가능 목록 조회 불가
        if (reservableBuilding.isDeleted()) {
            throw new BusinessException(ErrorCode.BUILDING_NOT_FOUND);
        }
    }

    /* =========================
       ✅ CREATE
       ========================= */

    @Override
    public SpaceReservationResponse create(AuthUser me, CreateSpaceReservationRequest request) {

        User user = requireActiveAccount(me);

        // ✅ tenant만 예약 가능
        if (user.getUserRole() != UserRole.tenant) {
            throw new BusinessException(ErrorCode.SPACE_RESERVATION_TENANT_ONLY);
        }
        if (request == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }

        reservationValidator.validateSpaceTime(request.getSrStartAt(), request.getSrEndAt());
        reservationValidator.validateSpaceFixedSlot(request.getSrStartAt(), request.getSrEndAt());

        if (request.getSrNoPeople() == null || request.getSrNoPeople() < 1) {
            throw new BusinessException(ErrorCode.SPACE_RESERVATION_PEOPLE_INVALID);
        }

        String requestKey = request.getIdempotencyKey();
        if (requestKey != null) {
            // The upsert holds the request row until booking and in-app notifications commit.
            spaceReservationRepository.claimRequest(user.getUserId(), requestKey);
            Integer previousId = spaceReservationRepository.findClaimedReservationId(user.getUserId(), requestKey);
            if (previousId != null) {
                return replayReservation(previousId, request);
            }
        }

        requireBookingContract(user.getUserId(), request.getBuildingId(), request.getSrStartAt().toLocalDate());

        Building building = buildingRepository.findById(request.getBuildingId())
                .orElseThrow(() -> new BusinessException(ErrorCode.BUILDING_NOT_FOUND));

        // ✅ 삭제된 건물로 공간 예약 불가
        if (building.isDeleted()) {
            throw new BusinessException(ErrorCode.BUILDING_NOT_FOUND);
        }

        CommonSpace space = spaceRepository.findById(request.getSpaceId())
                .orElseThrow(() -> new BusinessException(ErrorCode.SPACE_NOT_FOUND));

        if (space.getBuilding() == null || !building.getBuildingId().equals(space.getBuilding().getBuildingId())) {
            throw new BusinessException(ErrorCode.SPACE_BUILDING_MISMATCH);
        }

        if (space.getSpaceCapacity() != null && request.getSrNoPeople() > space.getSpaceCapacity()) {
            throw new BusinessException(ErrorCode.SPACE_CAPACITY_EXCEEDED);
        }

        if (!availability.canStillBook(request.getSrStartAt())) {
            throw new BusinessException(ErrorCode.SPACE_RESERVATION_ALREADY_STARTED);
        }
        spaceReservationConflictPolicy.validateSpaceConflict(
                space.getSpaceId(),
                request.getSrStartAt(),
                request.getSrEndAt()
        );

        SpaceReservationEntity saved = spaceReservationRepository.save(
                SpaceReservationEntity.builder()
                        .building(building)
                        .space(space)
                        .user(user)
                        .srStartAt(request.getSrStartAt())
                        .srEndAt(request.getSrEndAt())
                        .srNoPeople(request.getSrNoPeople())
                        .srSt(SpaceReservationStatus.requested)
                        .build()
        );

        if (requestKey != null) {
            spaceReservationRepository.recordCreatedReservation(user.getUserId(), requestKey, saved.getReservationId());
        }

        // =========================
        // 알림(여기 라인에 넣기) - 예약 생성 직후
        // =========================
        String timeMsg = saved.getSrStartAt() + " ~ " + saved.getSrEndAt();

        // 1) 사용자 알림
        notificationService.notifyUser(
                user.getUserId(),
                NotificationType.SP_REQ.name(),
                "공간 예약 요청이 접수되었습니다. (" + timeMsg + ")",
                null,
                TargetType.space,
                saved.getReservationId(),
                "/space-reservations/my"
        );

        // 2) 관리자 알림
        notificationService.notifyAdmins(
                NotificationType.SP_REQ.name(),
                "공간 예약 요청이 생성되었습니다. userId=" + user.getUserId()
                        + ", buildingId=" + building.getBuildingId()
                        + ", spaceId=" + space.getSpaceId()
                        + ", time=" + timeMsg,
                user.getUserId(),
                TargetType.space,
                saved.getReservationId(),
                "/admin/space-reservations"
        );
        
        Integer reservationId = saved.getReservationId();
        String userId = user.getUserId();
        String spaceName = space.getSpaceNm();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                slackNotificationService.sendSpaceReservationAlert(reservationId, userId, spaceName, timeMsg);
            }
        });

        return SpaceReservationResponse.fromEntity(saved);
    }

    private SpaceReservationResponse replayReservation(Integer reservationId, CreateSpaceReservationRequest request) {
        // A locking read sees the original reservation even if this transaction started before it committed.
        SpaceReservationEntity original = spaceReservationRepository.findByIdForUpdate(reservationId).orElseThrow();
        if (!Objects.equals(original.getBuilding().getBuildingId(), request.getBuildingId())
                || !Objects.equals(original.getSpace().getSpaceId(), request.getSpaceId())
                || !original.getSrStartAt().equals(request.getSrStartAt())
                || !original.getSrEndAt().equals(request.getSrEndAt())
                || !Objects.equals(original.getSrNoPeople(), request.getSrNoPeople())) {
            throw new BusinessException(ErrorCode.SPACE_RESERVATION_REQUEST_KEY_CONFLICT);
        }
        return SpaceReservationResponse.fromEntity(original);
    }

    @Override
    @Transactional(readOnly = true)
    public SpaceReservationResponse findByRequestKey(AuthUser me, String key) {
        User owner = requireActiveAccount(me);
        if (key == null || !REQUEST_KEY.matcher(key).matches()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
        return spaceReservationRepository.findReservationByRequestKey(owner.getUserId(), key)
                .map(SpaceReservationResponse::fromEntity)
                .orElseThrow(() -> new BusinessException(ErrorCode.SPACE_RESERVATION_NOT_FOUND));
    }

    /* =========================
        USER CANCEL
       ========================= */

    @Override
    public SpaceReservationResponse cancel(AuthUser me, Integer reservationId) {

        User owner = requireActiveAccount(me);
        if (reservationId == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }

        SpaceReservationEntity e = spaceReservationRepository.findByReservationIdAndUser_UserId(
                reservationId, owner.getUserId())
                .orElseThrow(() -> new BusinessException(ErrorCode.SPACE_RESERVATION_ACCESS_DENIED));

        if (e.getSrSt() == SpaceReservationStatus.cancelled || e.getSrSt() == SpaceReservationStatus.ended) {
            return SpaceReservationResponse.fromEntity(e);
        }

        e.setSrSt(SpaceReservationStatus.cancelled);

        // =========================
        // ✅ 알림(여기 라인에 넣기) - 사용자 취소 직후
        // =========================
        String timeMsg = e.getSrStartAt() + " ~ " + e.getSrEndAt();

        // 1) 사용자 알림(자기 취소 확인)
        notificationService.notifyUser(
                e.getUser().getUserId(),
                NotificationType.SP_CAN.name(),
                "공간 예약이 취소되었습니다. (" + timeMsg + ")",
                null,
                TargetType.space,
                e.getReservationId(),
                "/space-reservations/my"
        );

        // 2) 관리자 알림
        notificationService.notifyAdmins(
                NotificationType.SP_CAN.name(),
                "사용자가 공간 예약을 취소했습니다. userId=" + e.getUser().getUserId()
                        + ", reservationId=" + e.getReservationId()
                        + ", time=" + timeMsg,
                e.getUser().getUserId(),
                TargetType.space,
                e.getReservationId(),
                "/admin/space-reservations"
        );

        return SpaceReservationResponse.fromEntity(e);
    }

    /* =========================
       ✅ MY RESERVATIONS
       ========================= */

    @Override
    @Transactional(readOnly = true)
    public Page<SpaceReservationResponse> myReservations(AuthUser me, SpaceReservationStatus status, Pageable pageable) {

        User owner = requireActiveAccount(me);
        Page<SpaceReservationEntity> page = status == null
                ? spaceReservationRepository.findByUser_UserId(owner.getUserId(), pageable)
                : spaceReservationRepository.findByUser_UserIdAndSrSt(owner.getUserId(), status, pageable);

        return page.map(SpaceReservationResponse::fromEntity);
    }

    /* =========================
       ✅ ADMIN
       ========================= */

    @Override
    @Transactional(readOnly = true)
    public Page<SpaceReservationResponse> adminSearch(
            AuthUser me,
            Integer buildingId,
            Integer spaceId,
            String userId,
            LocalDate date,
            Pageable pageable
    ) {
        requireAdmin(me);

        LocalDateTime dayStart = null;
        LocalDateTime dayEnd = null;
        if (date != null) {
            dayStart = date.atStartOfDay();
            dayEnd = date.plusDays(1).atStartOfDay();
        }

        Page<SpaceReservationEntity> page = spaceReservationRepository.adminSearch(
                buildingId,
                spaceId,
                userId,
                dayStart,
                dayEnd,
                pageable
        );

        return page.map(SpaceReservationResponse::fromEntity);
    }

    @Override
    @Transactional(readOnly = true)
    public SpaceReservationResponse adminDetail(AuthUser me, Integer reservationId) {
        requireAdmin(me);
        if (reservationId == null) throw new BusinessException(ErrorCode.BAD_REQUEST);

        SpaceReservationEntity e = spaceReservationRepository.findById(reservationId)
                .orElseThrow(() -> new BusinessException(ErrorCode.SPACE_RESERVATION_NOT_FOUND));

        return SpaceReservationResponse.fromEntity(e);
    }

    @Override
    public SpaceReservationResponse adminConfirm(AuthUser me, Integer reservationId) {
        requireAdmin(me);
        if (reservationId == null) throw new BusinessException(ErrorCode.BAD_REQUEST);

        SpaceReservationEntity e = spaceReservationRepository.findByIdForUpdate(reservationId)
                .orElseThrow(() -> new BusinessException(ErrorCode.SPACE_RESERVATION_NOT_FOUND));

        if (e.getSrSt() == SpaceReservationStatus.confirmed) {
            return SpaceReservationResponse.fromEntity(e);
        }
        if (e.getSrSt() == SpaceReservationStatus.cancelled || e.getSrSt() == SpaceReservationStatus.ended) {
            throw new BusinessException(ErrorCode.SPACE_RESERVATION_CANNOT_CANCEL);
        }

        e.setSrSt(SpaceReservationStatus.confirmed);

        // =========================
        // 알림 - 관리자 확정 직후
        // =========================
        String timeMsg = e.getSrStartAt() + " ~ " + e.getSrEndAt();

        notificationService.notifyUser(
                e.getUser().getUserId(),
                NotificationType.SP_CFM.name(),
                "공간 예약이 확정되었습니다. (" + timeMsg + ")",
                me.getUserId(), // sender=admin
                TargetType.space,
                e.getReservationId(),
                "/space-reservations/my"
        );

        return SpaceReservationResponse.fromEntity(e);
    }

    @Override
    public SpaceReservationResponse adminEnd(AuthUser me, Integer reservationId) {
        requireAdmin(me);
        if (reservationId == null) throw new BusinessException(ErrorCode.BAD_REQUEST);

        SpaceReservationEntity e = spaceReservationRepository.findByIdForUpdate(reservationId)
                .orElseThrow(() -> new BusinessException(ErrorCode.SPACE_RESERVATION_NOT_FOUND));

        if (e.getSrSt() == SpaceReservationStatus.ended) {
            return SpaceReservationResponse.fromEntity(e);
        }
        if (e.getSrSt() == SpaceReservationStatus.cancelled) {
            throw new BusinessException(ErrorCode.SPACE_RESERVATION_CANNOT_CANCEL);
        }

        e.setSrSt(SpaceReservationStatus.ended);

        // 종료 알림을 원하면 여기서 NotificationType 하나 더 추가해서 보내면 됨

        return SpaceReservationResponse.fromEntity(e);
    }

    @Override
    public SpaceReservationResponse adminCancel(AuthUser me, Integer reservationId, CancelSpaceReservationRequest request) {
        requireAdmin(me);
        if (reservationId == null) throw new BusinessException(ErrorCode.BAD_REQUEST);

        SpaceReservationEntity e = spaceReservationRepository.findByIdForUpdate(reservationId)
                .orElseThrow(() -> new BusinessException(ErrorCode.SPACE_RESERVATION_NOT_FOUND));

        if (e.getSrSt() == SpaceReservationStatus.cancelled) {
            return SpaceReservationResponse.fromEntity(e);
        }
        if (e.getSrSt() == SpaceReservationStatus.ended) {
            throw new BusinessException(ErrorCode.SPACE_RESERVATION_CANNOT_CANCEL);
        }

        e.setSrSt(SpaceReservationStatus.cancelled);

        // =========================
        // 알람 -관리자 취소 직후
        // =========================
        String timeMsg = e.getSrStartAt() + " ~ " + e.getSrEndAt();
        String reason = (request != null && request.getCancelReason() != null && !request.getCancelReason().isBlank())
                ? " 사유: " + request.getCancelReason()
                : "";

        notificationService.notifyUser(
                e.getUser().getUserId(),
                NotificationType.SP_CAN.name(),
                "관리자에 의해 공간 예약이 취소되었습니다. (" + timeMsg + ")" + reason,
                me.getUserId(),
                TargetType.space,
                e.getReservationId(),
                "/space-reservations/my"
        );

        return SpaceReservationResponse.fromEntity(e);
    }

    private void requireBookingContract(String userId, Integer buildingId, LocalDate date) {
        if (buildingId == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
        if (contractRepository.findSpaceBookingContract(userId, buildingId, date).isEmpty()) {
            throw new BusinessException(ErrorCode.SPACE_RESERVATION_BUILDING_MISMATCH);
        }
    }

    private String requireRegisteredIdentity(AuthUser me) {
        if (me == null || me.getUserId() == null || me.getUserId().isBlank()) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        if ("guest".equalsIgnoreCase(me.getRole())) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        return me.getUserId();
    }

    private User requireActiveAccount(AuthUser me) {
        User user = userRepository.findById(requireRegisteredIdentity(me))
                .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED));
        if (!user.canLogin()) {
            throw new BusinessException(ErrorCode.SPACE_RESERVATION_USER_INACTIVE);
        }
        return user;
    }

    private void requireAdmin(AuthUser me) {
        if (requireActiveAccount(me).getUserRole() != UserRole.admin) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
    }
}
