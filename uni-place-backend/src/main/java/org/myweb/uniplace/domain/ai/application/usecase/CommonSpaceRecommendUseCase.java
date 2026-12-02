package org.myweb.uniplace.domain.ai.application.usecase;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.myweb.uniplace.domain.ai.application.gateway.AiGateway;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayRequest;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayResponse;
import org.myweb.uniplace.domain.ai.domain.AiIntent;
import org.myweb.uniplace.domain.contract.repository.ContractRepository;
import org.myweb.uniplace.domain.property.api.dto.response.SpaceResponse;
import org.myweb.uniplace.domain.property.domain.entity.CommonSpace;
import org.myweb.uniplace.domain.property.repository.SpaceRepository;
import org.myweb.uniplace.domain.reservation.api.dto.response.SpaceReservableResponse.TimeSlotResponse;
import org.myweb.uniplace.domain.reservation.application.SpaceSlotAvailability;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 공용시설 예약 추천 UseCase
 *
 * [핵심 로직]
 * 1. 로그인 사용자의 이용일에 유효한 active 계약에서 건물 ID를 자동 추출
 * 2. 해당 건물의 공용공간만 필터링 (다른 건물 공간 추천 불가)
 * 3. 각 공용공간의 비는 시간대를 탐색하여 추천
 */
@Component
public class CommonSpaceRecommendUseCase extends AbstractForwardUseCase {

    private static final int CANDIDATE_LIMIT = 20;

    private final SpaceSlotAvailability availability;

    private final SpaceRepository spaceRepository;
    private final ContractRepository contractRepository;

    public CommonSpaceRecommendUseCase(
        AiGateway aiGateway,
        SpaceRepository spaceRepository,
        ContractRepository contractRepository,
        SpaceSlotAvailability availability
    ) {
        super(aiGateway);
        this.availability = availability;
        this.spaceRepository = spaceRepository;
        this.contractRepository = contractRepository;
    }

    @Override
    @Transactional(readOnly = true)
    public AiGatewayResponse execute(AiGatewayRequest request) {
        Map<String, Object> slots = new HashMap<>();
        if (request.getSlots() != null) {
            slots.putAll(request.getSlots());
        }

        String userId = request.getUserId();

        LocalDateTime start = parseDateTime(stringSlot(slots, "srStartAt", "sr_start_at"));
        LocalDateTime end = parseDateTime(stringSlot(slots, "srEndAt", "sr_end_at"));
        LocalDateTime baseStart = start != null ? start : recommendationDate(slots).atStartOfDay();
        Integer buildingId = intSlot(slots, "buildingId", "building_id");
        List<Map<String, Object>> items = List.of();
        if (userId != null && !userId.isBlank()) {
            var contract = contractRepository.findSpaceBookingContract(userId, buildingId, baseStart.toLocalDate()).orElse(null);
            if (contract != null && !contract.getRoom().getBuilding().isDeleted()) {
                var building = contract.getRoom().getBuilding();
                buildingId = building.getBuildingId();
                items = fetchSpaceItems(slots, buildingId, baseStart, reservationDuration(start, end));
            } else {
                slots.put("no_active_contract", true);
            }
        } else {
            slots.put("auth_required", true);
        }

        // ── 3. 공용공간 목록 조회 + 비는 시간대 탐색 ─────────────────────
        slots.put("building_id", buildingId);
        slots.put("date", baseStart.toLocalDate().toString());
        slots.put("items", items);

        AiGatewayRequest enrichedRequest = AiGatewayRequest.builder()
            .intent(request.getIntent())
            .userId(request.getUserId())
            .userSegment(request.getUserSegment())
            .prompt(request.getPrompt())
            .slots(slots)
            .build();

        return super.execute(enrichedRequest);
    }

    @Override
    protected AiIntent getIntent() {
        return AiIntent.COMMON_SPACE_RECOMMEND;
    }

    /**
     * 건물 내 공용공간 목록 + 비는 시간대 탐색
     */
    private List<Map<String, Object>> fetchSpaceItems(Map<String, Object> slots, Integer buildingId,
            LocalDateTime baseStart, Duration duration) {
        Integer preferredSpaceId = intSlot(slots, "spaceId", "space_id");

        Integer people = intSlot(slots, "srNoPeople", "sr_no_people");
        if (preferredSpaceId != null) {
            var spaces = spaceRepository.findBySpaceIdAndBuilding_BuildingId(preferredSpaceId, buildingId)
                .filter(space -> people == null || space.getSpaceCapacity() == null || space.getSpaceCapacity() >= people)
                .stream().toList();
            return toItems(spaces, baseStart, duration, 0);
        }

        List<Map<String, Object>> items = new ArrayList<>();
        var page = PageRequest.of(0, CANDIDATE_LIMIT);
        Slice<CommonSpace> candidates;
        do {
            candidates = spaceRepository.findBookingCandidates(buildingId, people, page);
            items.addAll(toItems(candidates.getContent(), baseStart, duration, items.size()));
            page = page.next();
        } while (items.size() < CANDIDATE_LIMIT && candidates.hasNext());
        return items.stream().limit(CANDIDATE_LIMIT).toList();
    }

    private List<Map<String, Object>> toItems(List<CommonSpace> spaces, LocalDateTime baseStart,
            Duration duration, int collected) {
        var availableBySpace = availability.forDay(spaces.stream().map(CommonSpace::getSpaceId).toList(),
            baseStart.toLocalDate());
        int[] rank = {100 - collected * 5};
        return spaces.stream()
            .map(SpaceResponse::fromEntity)
            .map(space -> toItem(space, availableBySpace.get(space.getSpaceId()), baseStart, duration, rank))
            .filter(item -> item != null)
            .toList();
    }

    /**
     * 공용공간 아이템 생성 + 비는 시간대 목록 포함
     */
    private Map<String, Object> toItem(
        SpaceResponse space,
        List<TimeSlotResponse> slots,
        LocalDateTime baseStart,
        Duration duration,
        int[] rank
    ) {
        // 최대 5개의 가능 시간 슬롯 탐색
        var availableSlots = slots.stream()
            .filter(slot -> !slot.getStartAt().isBefore(baseStart))
            .filter(slot -> Duration.between(slot.getStartAt(), slot.getEndAt()).compareTo(duration) >= 0)
            .limit(5)
            .map(slot -> Map.of("start_at", slot.getStartAt().toString(), "end_at", slot.getEndAt().toString()))
            .toList();
        if (availableSlots.isEmpty()) return null;

        Map<String, Object> item = new HashMap<>();
        item.put("space_id",   space.getSpaceId());
        item.put("space_name", space.getSpaceNm());
        item.put("building_id", space.getBuildingId());
        item.put("capacity",   space.getSpaceCapacity());
        item.put("floor",      space.getSpaceFloor());
        item.put("options",    space.getSpaceOptions());

        // 첫 번째 가능 슬롯을 대표 시간으로
        item.put("start_at", availableSlots.get(0).get("start_at"));
        item.put("end_at",   availableSlots.get(0).get("end_at"));

        // 비는 시간대 전체 목록 (AI가 자연어로 안내할 수 있도록)
        item.put("available_slots", availableSlots);
        item.put("score", Math.max(rank[0], 1));
        rank[0] -= 5;
        return item;
    }

    private LocalDate recommendationDate(Map<String, Object> slots) {
        String requestedDate = stringSlot(slots, "date");
        if (requestedDate == null) {
            return LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(1);
        }
        try {
            return LocalDate.parse(requestedDate);
        } catch (DateTimeParseException e) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
    }

    private Duration reservationDuration(LocalDateTime start, LocalDateTime end) {
        if (start != null && end != null && end.isAfter(start)) {
            Duration d = Duration.between(start, end);
            if (!d.isNegative() && !d.isZero()) return d;
        }
        return Duration.ofHours(1);
    }

    private Integer intSlot(Map<String, Object> slots, String... keys) {
        Object v = slotValue(slots, keys);
        if (v == null) return null;
        if (v instanceof Number n) return n.intValue();
        try { return Integer.parseInt(String.valueOf(v)); } catch (NumberFormatException e) { return null; }
    }

    private String stringSlot(Map<String, Object> slots, String... keys) {
        Object v = slotValue(slots, keys);
        if (v == null) return null;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    private Object slotValue(Map<String, Object> slots, String... keys) {
        for (String k : keys) {
            if (slots.containsKey(k)) return slots.get(k);
        }
        return null;
    }

    private LocalDateTime parseDateTime(String value) {
        if (value == null || value.isBlank()) return null;
        try { return LocalDateTime.parse(value.replace(' ', 'T').replace("Z", "")); } catch (Exception e) { return null; }
    }
}