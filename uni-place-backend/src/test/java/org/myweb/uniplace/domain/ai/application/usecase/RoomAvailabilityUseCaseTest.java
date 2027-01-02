package org.myweb.uniplace.domain.ai.application.usecase;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.myweb.uniplace.domain.ai.application.gateway.AiGateway;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayRequest;
import org.myweb.uniplace.domain.ai.domain.AiIntent;
import org.myweb.uniplace.domain.property.api.dto.request.RoomSearchRequest;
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
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class RoomAvailabilityUseCaseTest {
    private final AiGateway gateway = mock(AiGateway.class);
    private final RoomService rooms = mock(RoomService.class);
    private final BuildingService buildings = mock(BuildingService.class);
    private final RoomAvailabilityUseCase useCase = new RoomAvailabilityUseCase(gateway, rooms, buildings);

    private RoomSearchRequest search(Map<String, Object> slots, RoomSummaryResponse... matches) {
        when(buildings.searchPageWithFilters(any(), any(), any(), any())).thenReturn(Page.empty());
        when(rooms.searchPage(any(), any())).thenReturn(new PageImpl<>(List.of(matches)));
        useCase.execute(AiGatewayRequest.builder().intent(AiIntent.ROOM_AVAILABILITY_SEARCH).slots(slots).build());
        var query = ArgumentCaptor.forClass(RoomSearchRequest.class);
        var page = ArgumentCaptor.forClass(Pageable.class);
        verify(rooms).searchPage(query.capture(), page.capture());
        assertThat(page.getValue().getPageNumber()).isZero();
        assertThat(page.getValue().getPageSize()).isEqualTo(30);
        return query.getValue();
    }

    @Test
    void chatFiltersApplyTogetherWithTheBudgetBeforeSelectingTheFirstPage() {
        var query = search(Map.of("slots", Map.ofEntries(
                Map.entry("buildingId", "17"), Map.entry("building_nm", "가람"), Map.entry("room_no", 202),
                Map.entry("rentType", "monthly_rent"), Map.entry("sun_direction", "s"),
                Map.entry("roomType", "투룸"), Map.entry("pet_allowed_yn", "N"), Map.entry("floor", -1),
                Map.entry("min_room_capacity", 2), Map.entry("maxRoomCapacity", 4),
                Map.entry("min_rent_min", "3"), Map.entry("maxRentMin", 6),
                Map.entry("minParkingCapacity", 0), Map.entry("minRoomSize", 0), Map.entry("max_room_size", "23.25"),
                Map.entry("maxRentPrice", "600000"), Map.entry("max_manage_fee", 0),
                Map.entry("roomSt", "contracted"))));
        assertThat(query.getBuildingId()).isEqualTo(17);
        assertThat(query.getBuildingNm()).isEqualTo("가람");
        assertThat(query.getRoomNo()).isEqualTo(202);
        assertThat(query.getRentType()).isEqualTo(RentType.monthly_rent);
        assertThat(query.getSunDirection()).isEqualTo(SunDirection.s);
        assertThat(query.getRoomType()).isEqualTo(RoomType.two_room);
        assertThat(query.getPetAllowedYn()).isEqualTo(PetAllowedYn.N);
        assertThat(query.getFloor()).isEqualTo(-1);
        assertThat(query.getMinRoomCapacity()).isEqualTo(2);
        assertThat(query.getMaxRoomCapacity()).isEqualTo(4);
        assertThat(query.getMinRentMin()).isEqualTo(3);
        assertThat(query.getMaxRentMin()).isEqualTo(6);
        assertThat(query.getMinParkingCapacity()).isZero();
        assertThat(query.getMinRoomSize()).isZero();
        assertThat(query.getMaxRoomSize()).isEqualByComparingTo("23.25");
        assertThat(query.getMaxRentPrice()).isEqualByComparingTo("600000");
        assertThat(query.getMaxManageFee()).isZero();
        assertThat(query.getRoomSt()).isEqualTo(RoomStatus.available);
    }

    @Test
    void legacyCapacityStillAppliesWhenExplicitMinimumIsMissing() {
        var slots = new HashMap<String, Object>();
        slots.put("minRoomCapacity", null);
        slots.put("roomCapacity", "2");
        slots.put("floor", 0);
        slots.put("sunDirection", null);
        var query = search(slots);
        assertThat(query.getMinRoomCapacity()).isEqualTo(2);
        assertThat(query.getMaxRoomCapacity()).isNull();
        assertThat(query.getFloor()).isZero();
        assertThat(query.getSunDirection()).isNull();
        assertThat(query.getRentType()).isNull();
        assertThat(query.getMinRentMin()).isNull();
        assertThat(query.getMaxRentMin()).isNull();
        assertThat(query.getMinParkingCapacity()).isNull();
    }

    @Test
    void monthsRestrictMonthlyCandidatesInSpringWithoutForwardingTheSearchBounds() {
        var query = search(Map.of("slots", Map.of("max_rent_min", "6", "maxRentPrice", 520000)));
        assertThat(query.getRentType()).isEqualTo(RentType.monthly_rent);
        assertThat(query.getRoomSt()).isEqualTo(RoomStatus.available);
        assertThat(query.getMinRentMin()).isOne();
        assertThat(query.getMaxRentMin()).isEqualTo(6);

        var forwarded = ArgumentCaptor.forClass(AiGatewayRequest.class);
        verify(gateway).execute(forwarded.capture());
        assertThat(forwarded.getValue().getSlots()).containsEntry("maxRentPrice", 520000)
                .doesNotContainKeys("slots", "minRentMin", "min_rent_min", "maxRentMin", "max_rent_min");
    }

    @Test
    void flatTermBoundsAreInclusiveAndConsumedWithoutChangingTheInput() {
        Map<String, Object> filters = Map.of("minRentMin", 1, "max_rent_min", 1);
        var query = search(filters);
        assertThat(query.getMinRentMin()).isOne();
        assertThat(query.getMaxRentMin()).isOne();
        var forwarded = ArgumentCaptor.forClass(AiGatewayRequest.class);
        verify(gateway).execute(forwarded.capture());
        assertThat(forwarded.getValue().getSlots())
                .doesNotContainKeys("minRentMin", "min_rent_min", "maxRentMin", "max_rent_min");
    }

    @Test
    void lowerBoundAloneDoesNotCapTheMinimumLease() {
        var query = search(Map.of("min_rent_min", 3));
        assertThat(query.getMinRentMin()).isEqualTo(3);
        assertThat(query.getMaxRentMin()).isNull();
        assertThat(query.getRentType()).isEqualTo(RentType.monthly_rent);
    }

    @Test
    void sendsOnlyServerCandidatesWithTheirRecordedStatusAndComparisonFields() {
        var candidate = RoomSummaryResponse.builder().roomId(35).buildingId(12).rentType(RentType.stay)
                .sunDirection(SunDirection.w).roomSt(RoomStatus.reserved).build();
        var query = search(Map.of("building_id", 12, "roomNo", "304", "rent_type", "stay", "sunDirection", "w",
                "minRoomCapacity", 2, "room_capacity", 1, "max_room_capacity", 3,
                "slots", Map.of("items", List.of(Map.of("room_id", 99)), "matched_room_count", 300)), candidate);
        assertThat(query.getRoomSt()).isEqualTo(RoomStatus.available);
        assertThat(query.getMinRoomCapacity()).isEqualTo(2);
        assertThat(query.getMaxRoomCapacity()).isEqualTo(3);
        assertThat(query.getRoomNo()).isEqualTo(304);
        assertThat(query.getRentType()).isEqualTo(RentType.stay);
        assertThat(query.getSunDirection()).isEqualTo(SunDirection.w);

        var forwarded = ArgumentCaptor.forClass(AiGatewayRequest.class);
        verify(gateway).execute(forwarded.capture());
        var slots = forwarded.getValue().getSlots();
        assertThat(slots).containsEntry("matched_room_count", 1L).doesNotContainKey("slots");
        @SuppressWarnings("unchecked")
        var items = (List<Map<String, Object>>) slots.get("items");
        assertThat(items).singleElement().satisfies(item -> assertThat(item)
                .containsEntry("room_id", 35).containsEntry("building_id", 12)
                .containsEntry("room_st", "reserved").containsEntry("rent_type", "stay").containsEntry("sun_direction", "w"));
    }

    @Test
    void invalidComparisonFiltersCannotBeTruncatedOrSilentlyOmitted() {
        for (var invalid : List.of(
                Map.of("buildingId", 0), Map.of("room_no", 2.5), Map.of("minRoomCapacity", 0),
                Map.of("roomCapacity", -1), Map.of("max_room_capacity", 2147483648L),
                Map.of("minParkingCapacity", -1), Map.of("floor", "-2147483649"), Map.of("floor", "1.1"),
                Map.of("min_room_size", "-0.1"), Map.of("maxRoomSize", -1),
                Map.of("maxRentMin", 0), Map.of("min_rent_min", "-1"), Map.of("maxRentMin", 2.5),
                Map.of("max_rent_min", "1e3"), Map.of("minRentMin", " "), Map.of("maxRentMin", 2147483648L),
                Map.of("minRentMin", 7, "max_rent_min", 6), Map.of("maxRentMin", 6, "rentType", "stay"),
                Map.of("rentType", "unknown"), Map.of("sun_direction", "northwest"))) {
            var request = AiGatewayRequest.builder().intent(AiIntent.ROOM_AVAILABILITY_SEARCH)
                    .slots(Map.of("slots", invalid)).build();
            assertThatThrownBy(() -> useCase.execute(request)).as("filters %s", invalid)
                    .isInstanceOfSatisfying(BusinessException.class, error ->
                            assertThat(error.getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST));
        }
        verifyNoInteractions(rooms, gateway);
    }

    @Test
    void invalidBudgetNeverBecomesAnUnfilteredRecommendation() {
        for (Object value : List.of(false, "unknown", "1e101", "1e-101", List.of(1))) {
            var request = AiGatewayRequest.builder().intent(AiIntent.ROOM_AVAILABILITY_SEARCH)
                    .slots(Map.of("slots", Map.of("maxManageFee", value))).build();
            assertThatThrownBy(() -> useCase.execute(request))
                    .isInstanceOfSatisfying(BusinessException.class, error ->
                            assertThat(error.getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST));
        }
        verifyNoInteractions(rooms, gateway);
    }
}
