package org.myweb.uniplace.domain.ai.application.usecase;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.myweb.uniplace.domain.ai.application.gateway.AiGateway;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayRequest;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayResponse;
import org.myweb.uniplace.domain.ai.domain.AiIntent;
import org.myweb.uniplace.domain.property.api.dto.request.RoomSearchRequest;
import org.myweb.uniplace.domain.property.api.dto.response.BuildingSummaryResponse;
import org.myweb.uniplace.domain.property.api.dto.response.RoomSummaryResponse;
import org.myweb.uniplace.domain.property.application.BuildingService;
import org.myweb.uniplace.domain.property.application.RoomService;
import org.myweb.uniplace.domain.property.domain.enums.PetAllowedYn;
import org.myweb.uniplace.domain.property.domain.enums.RentType;
import org.myweb.uniplace.domain.property.domain.enums.RoomStatus;
import org.myweb.uniplace.domain.property.domain.enums.RoomType;
import org.myweb.uniplace.domain.property.domain.enums.SunDirection;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 방 가용성 검색 UseCase.
 *
 * ─ 건물명 매칭 전략 ─────────────────────────────────────────
 * Java에서 한글↔영문 건물명 파싱을 하지 않고,
 * available_building_names + history를 LLM에 전달해
 * LLM이 사용자 표현에 맞는 건물을 직접 판단하도록 합니다.
 *
 * Python intent_classifier가 extracted_slots.building_nm에
 * 정확한 건물명을 담아주면 그것을 우선 사용합니다.
 */
@Component
public class RoomAvailabilityUseCase extends AbstractForwardUseCase {

    private static final Set<String> PARKING_OPTIONS = Set.of("parking", "park", "주차", "주차 가능", "주차가능");
    private static final Set<String> SEARCH_FIELDS = Set.of(
            "buildingId", "buildingNm", "buildingAddr", "roomNo", "roomType", "rentType", "sunDirection",
            "roomCapacity", "minRoomCapacity", "maxRoomCapacity", "minParkingCapacity",
            "minRentMin", "maxRentMin",
            "minRoomSize", "maxRoomSize", "floor", "petAllowedYn", "option", "rentPrice",
            "minRentPrice", "maxRentPrice", "minDeposit", "maxDeposit", "minManageFee", "maxManageFee");

    private final RoomService roomService;
    private final BuildingService buildingService;

    public RoomAvailabilityUseCase(AiGateway aiGateway,
                                   RoomService roomService,
                                   BuildingService buildingService) {
        super(aiGateway);
        this.roomService = roomService;
        this.buildingService = buildingService;
    }

    @Override
    @Transactional(readOnly = true)
    public AiGatewayResponse execute(AiGatewayRequest request) {
        Map<String, Object> slots = new HashMap<>();
        if (request.getSlots() != null) slots.putAll(request.getSlots());
        // Chat wraps search filters in slots. Only the server supplies candidates, counts and identity.
        if (slots.remove("slots") instanceof Map<?, ?> filters) {
            for (String field : SEARCH_FIELDS) {
                String snake = field.replaceAll("([A-Z])", "_$1").toLowerCase(Locale.ROOT);
                if (slots.get(field) != null || slots.get(snake) != null) continue;
                Object value = filters.get(snake) != null ? filters.get(snake) : filters.get(field);
                if (value == null) continue;
                if (!(value instanceof Number || value instanceof String)) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST);
                }
                slots.put(field, value);
            }
        }

        var matches = fetchRooms(slots);

        // ── DB 전체 건물명 목록 조회 → LLM 건물명 매칭용 ────────────
        List<String> allBuildingNames = buildingService
            .searchPageWithFilters(null, null, null, PageRequest.of(0, 200))
            .getContent()
            .stream()
            .map(BuildingSummaryResponse::getBuildingNm)
            .filter(nm -> nm != null && !nm.isBlank())
            .toList();

        slots.put("available_building_names", allBuildingNames);

        slots.put("items", matches.stream().map(this::toItem).toList());
        slots.put("matched_room_count", matches.getTotalElements());
        slots.put("rental_costs_source", Map.of("source", "rooms", "as_of", Instant.now().toString()));

        return super.execute(AiGatewayRequest.builder()
            .intent(request.getIntent())
            .userId(request.getUserId())
            .userSegment(request.getUserSegment())
            .prompt(request.getPrompt())
            .slots(slots)
            .build());
    }

    @Override
    protected AiIntent getIntent() {
        return AiIntent.ROOM_AVAILABILITY_SEARCH;
    }

    private Page<RoomSummaryResponse> fetchRooms(Map<String, Object> slots) {
        String option = stringSlot(slots, "option");
        var options = option == null ? List.<String>of() : Arrays.stream(option.split("\\s*[,;/]\\s*")).toList();
        Integer minParking = intSlot(slots, 0, "min_parking_capacity", "minParkingCapacity");
        String roomOptions = option;
        if (options.stream().anyMatch(RoomAvailabilityUseCase::isParkingOption)) {
            minParking = minParking == null ? 1 : Math.max(minParking, 1);
            roomOptions = options.stream().filter(value -> !isParkingOption(value)).collect(Collectors.joining(","));
        }
        BigDecimal maxRent = decimalSlot(slots, "max_rent_price", "maxRentPrice", "rent_price", "rentPrice");
        RentType rentType = enumSlot(RentType.class, stringSlot(slots, "rent_type", "rentType"));
        Integer minMonths = takeMonthBound(slots, "min_rent_min", "minRentMin");
        Integer maxMonths = takeMonthBound(slots, "max_rent_min", "maxRentMin");
        if (minMonths != null || maxMonths != null) {
            if (minMonths == null) minMonths = 1;
            if (rentType == RentType.stay || (maxMonths != null && minMonths > maxMonths)) {
                throw new BusinessException(ErrorCode.BAD_REQUEST);
            }
            rentType = RentType.monthly_rent;
        }
        RoomSearchRequest roomSearchRequest = RoomSearchRequest.builder()
                .buildingId(intSlot(slots, 1, "building_id", "buildingId"))
                .buildingNm(stringSlot(slots, "building_nm", "buildingNm"))
                .buildingAddr(stringSlot(slots, "building_addr", "buildingAddr"))
                .roomNo(intSlot(slots, 1, "room_no", "roomNo"))
                .rentType(rentType)
                .minRentMin(minMonths)
                .maxRentMin(maxMonths)
                .sunDirection(enumSlot(SunDirection.class, stringSlot(slots, "sun_direction", "sunDirection")))
                .maxRentPrice(maxRent)
                .minRentPrice(decimalSlot(slots, "min_rent_price", "minRentPrice"))
                .minDeposit(decimalSlot(slots, "min_deposit", "minDeposit"))
                .maxDeposit(decimalSlot(slots, "max_deposit", "maxDeposit"))
                .minManageFee(decimalSlot(slots, "min_manage_fee", "minManageFee"))
                .maxManageFee(decimalSlot(slots, "max_manage_fee", "maxManageFee"))
                .minRoomCapacity(intSlot(slots, 1, "min_room_capacity", "minRoomCapacity", "room_capacity", "roomCapacity"))
                .maxRoomCapacity(intSlot(slots, 1, "max_room_capacity", "maxRoomCapacity"))
                .minRoomSize(areaSlot(slots, "min_room_size", "minRoomSize"))
                .maxRoomSize(areaSlot(slots, "max_room_size", "maxRoomSize"))
                .floor(intSlot(slots, Integer.MIN_VALUE, "floor"))
                .petAllowedYn(parsePetAllowed(stringSlot(slots, "pet_allowed_yn", "petAllowedYn")))
                .roomType(parseRoomType(stringSlot(slots, "room_type", "roomType")))
                .roomOptions(roomOptions == null || roomOptions.isBlank() ? null : roomOptions)
                .roomSt(RoomStatus.available)
                .minParkingCapacity(minParking)
                .build();

        Sort sort = Sort.by("roomId");
        if (maxRent != null) sort = Sort.by(Sort.Order.desc("rentPrice")).and(sort);
        return roomService.searchPage(roomSearchRequest, PageRequest.of(0, 30, sort));
    }

    private Map<String, Object> toItem(RoomSummaryResponse room) {
        Map<String, Object> item = new HashMap<>();
        item.put("room_id",        room.getRoomId());
        item.put("room_no",        room.getRoomNo());
        item.put("building_id",    room.getBuildingId());
        item.put("building_nm",    room.getBuildingNm() != null ? room.getBuildingNm() : "알 수 없음");
        item.put("building_addr",  room.getBuildingAddr());
        item.put("rent_price",     room.getRentPrice());
        item.put("deposit",        room.getDeposit());
        item.put("manage_fee",     room.getManageFee());
        item.put("rental_costs",   room.getRentalCosts());
        item.put("room_capacity",  room.getRoomCapacity());
        item.put("room_type",      room.getRoomType() != null ? room.getRoomType().name() : null);
        item.put("rent_type",      room.getRentType() != null ? room.getRentType().name() : null);
        item.put("sun_direction",  room.getSunDirection() != null ? room.getSunDirection().name() : null);
        item.put("parking",        room.getParkingCapacity() == null ? null : room.getParkingCapacity() > 0);
        item.put("parking_capacity", room.getParkingCapacity());
        item.put("pet_allowed_yn", room.getPetAllowedYn() != null ? room.getPetAllowedYn().name() : null);
        item.put("floor",          room.getFloor());
        item.put("room_size",      room.getRoomSize());
        item.put("room_st",        room.getRoomSt() != null ? room.getRoomSt().name() : null);
        return item;
    }

    private static boolean isParkingOption(String option) {
        return PARKING_OPTIONS.contains(option.toLowerCase(Locale.ROOT));
    }

    private PetAllowedYn parsePetAllowed(String value) {
        if (value == null || value.isBlank()) return null;
        return switch (value.trim().toUpperCase(Locale.ROOT)) {
            case "Y", "YES", "TRUE" -> PetAllowedYn.Y;
            case "N", "NO", "FALSE" -> PetAllowedYn.N;
            default -> null;
        };
    }

    private RoomType parseRoomType(String value) {
        if (value == null || value.isBlank()) return null;
        String v = value.trim().toLowerCase(Locale.ROOT);
        if (v.contains("single") || v.contains("one") || v.contains("원룸") || v.contains("one_room")) return RoomType.one_room;
        if (v.contains("double") || v.contains("two") || v.contains("투룸") || v.contains("two_room")) return RoomType.two_room;
        if (v.contains("triple") || v.contains("three") || v.contains("쓰리룸") || v.contains("three_room")) return RoomType.three_room;
        if (v.contains("loft") || v.contains("복층")) return RoomType.loft;
        if (v.contains("share") || v.contains("쉐어")) return RoomType.share;
        return null;
    }

    // ── 슬롯 헬퍼 ────────────────────────────────────────────────────

    private static <E extends Enum<E>> E enumSlot(Class<E> type, String value) {
        if (value == null) return null;
        try {
            return Enum.valueOf(type, value.toLowerCase(Locale.ROOT));
        } catch (IllegalArgumentException invalid) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
    }

    private Integer intSlot(Map<String, Object> slots, int minimum, String... keys) {
        BigDecimal value = decimalSlot(slots, keys);
        if (value == null) return null;
        try {
            int number = value.intValueExact();
            if (number < minimum) throw new BusinessException(ErrorCode.BAD_REQUEST);
            return number;
        } catch (ArithmeticException invalid) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
    }

    // Lease bounds apply to the database query only, not the recommendation payload.
    private Integer takeMonthBound(Map<String, Object> slots, String... keys) {
        for (String key : keys) {
            Object raw = slots.get(key);
            if (raw != null && !raw.toString().trim().matches("[0-9]+")) {
                throw new BusinessException(ErrorCode.BAD_REQUEST);
            }
        }
        Integer months = intSlot(slots, 1, keys);
        slots.keySet().removeAll(List.of(keys));
        return months;
    }

    private BigDecimal areaSlot(Map<String, Object> slots, String... keys) {
        BigDecimal area = decimalSlot(slots, keys);
        if (area != null && area.signum() < 0) throw new BusinessException(ErrorCode.BAD_REQUEST);
        return area;
    }

    private String stringSlot(Map<String, Object> slots, String... keys) {
        for (String key : keys) {
            Object value = slots.get(key);
            if (value == null) continue;
            String text = String.valueOf(value).trim();
            if (!text.isEmpty()) return text;
        }
        return null;
    }

    private BigDecimal decimalSlot(Map<String, Object> slots, String... keys) {
        String value = stringSlot(slots, keys);
        if (value == null) return null;
        try {
            BigDecimal amount = new BigDecimal(value);
            // Match FastAPI's exponent bound before binding a decimal in the database.
            if (amount.scale() < -100 || amount.scale() > 100) {
                throw new BusinessException(ErrorCode.BAD_REQUEST);
            }
            return amount;
        } catch (NumberFormatException invalid) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
    }
}
