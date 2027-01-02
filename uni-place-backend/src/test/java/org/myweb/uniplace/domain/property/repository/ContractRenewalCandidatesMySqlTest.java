package org.myweb.uniplace.domain.property.repository;

import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayRequest;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayResponse;
import org.myweb.uniplace.domain.ai.application.usecase.RoomAvailabilityUseCase;
import org.myweb.uniplace.domain.ai.domain.AiIntent;
import org.myweb.uniplace.domain.file.application.FileService;
import org.myweb.uniplace.domain.property.api.dto.request.RoomSearchRequest;
import org.myweb.uniplace.domain.property.api.dto.response.RoomSummaryResponse;
import org.myweb.uniplace.domain.property.application.BuildingService;
import org.myweb.uniplace.domain.property.application.RoomServiceImpl;
import org.myweb.uniplace.domain.property.domain.entity.Room;
import org.myweb.uniplace.domain.property.domain.enums.RentType;
import org.myweb.uniplace.domain.property.domain.enums.RoomStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DataJpaTest(showSql = false)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers(disabledWithoutDocker = true)
class ContractRenewalCandidatesMySqlTest {

    @Container
    private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");
    private static final int BUILDING = 730001;
    private static final int OTHER_BUILDING = 730002;
    private static final int DELETED_BUILDING = 730003;
    private static final int CURRENT = 731001;
    private static final long RENT = 2_147_483_648L;

    @Autowired private RoomRepository rooms;
    @Autowired private JdbcTemplate jdbc;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
    }

    @Test
    void ordersEligibleRoomsByRentDistanceBeforeApplyingTheLimit() {
        jdbc.update("""
            INSERT INTO building (building_id, building_nm, building_addr, delete_yn) VALUES
                (?, 'Renewal fixture', 'fixture', 'N'), (?, 'Other fixture', 'fixture', 'N'),
                (?, 'Deleted fixture', 'fixture', 'Y')
            """, BUILDING, OTHER_BUILDING, DELETED_BUILDING);
        room(CURRENT, BUILDING, RENT, "available", "N");
        room(731002, BUILDING, RENT + 3, "available", "N");
        room(731003, BUILDING, RENT - 3, "available", "N");
        room(731004, BUILDING, RENT, "contracted", "N");
        room(731005, BUILDING, RENT, "available", "Y");
        room(731006, OTHER_BUILDING, RENT, "available", "N");
        room(731007, DELETED_BUILDING, RENT, "available", "N");
        room(731008, BUILDING, RENT + 200_001, "available", "N");
        for (int id = 731010; id < 731045; id++) {
            room(id, BUILDING, RENT + 200_000, "available", "N");
        }

        var selected = rooms.findRenewalCandidates(BUILDING, CURRENT, BigDecimal.valueOf(RENT),
            BigDecimal.valueOf(RENT - 200_000), BigDecimal.valueOf(RENT + 200_000), PageRequest.of(0, 3));
        assertThat(selected).extracting(Room::getRoomId).containsExactly(731002, 731003, 731010);
        assertThat(selected.getFirst().getRentPrice()).isEqualByComparingTo(BigDecimal.valueOf(RENT + 3));
        assertThat(rooms.findRenewalCandidates(DELETED_BUILDING, null, null, null, null, PageRequest.of(0, 3)))
            .isEmpty();
    }

    private void room(int roomId, int building, long rent, String status, String deleted) {
        jdbc.update("""
            INSERT INTO rooms (room_id, building_id, room_no, floor, room_size, rent_price, room_st, delete_yn)
            VALUES (?, ?, ?, 2, 23, ?, ?, ?)
            """, roomId, building, roomId - 731000, rent, status, deleted);
    }

    @Test
    void costFiltersRequireKnownAmountsOnlyForTheRequestedFieldsBeforePagination() {
        jdbc.update("""
            INSERT INTO building (building_id, building_nm, building_addr, delete_yn)
            VALUES (?, 'Cost fixture', 'fixture', 'N')
            """, BUILDING);
        jdbc.update("""
            INSERT INTO rooms (building_id, room_no, floor, room_size, rent_price, deposit, manage_fee) VALUES
                (?, 1, 2, 23, 500000, NULL, NULL),
                (?, 2, 2, 23, 500000, 0, NULL),
                (?, 3, 2, 23, 500000, NULL, 0),
                (?, 4, 2, 23, 500000, 0, 0),
                (?, 5, 2, 23, 500000, 2147483648, 50000),
                (?, 6, 2, 23, 500000, 2147483649, 50001),
                (?, 7, 2, 23, -1, NULL, NULL),
                (?, 8, 2, 23, 500000, -1, NULL),
                (?, 9, 2, 23, 500000, NULL, -1),
                (?, 10, 2, 23, 0, NULL, NULL)
            """, BUILDING, BUILDING, BUILDING, BUILDING, BUILDING, BUILDING, BUILDING, BUILDING, BUILDING, BUILDING);

        var service = new RoomServiceImpl(rooms, null, mock(FileService.class));
        var sort = Sort.by("roomNo");
        var all = PageRequest.of(0, 10, sort);
        var query = RoomSearchRequest.builder().buildingId(BUILDING).build();
        assertThat(service.searchPage(query, all)).extracting(RoomSummaryResponse::getRoomNo)
                .containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9, 10);
        query.setMaxRentPrice(BigDecimal.ZERO);
        assertThat(service.searchPage(query, all))
                .extracting(RoomSummaryResponse::getRoomNo).containsExactly(10);
        query.setMaxRentPrice(BigDecimal.valueOf(500000));
        assertThat(service.searchPage(query, all))
                .extracting(RoomSummaryResponse::getRoomNo).containsExactly(1, 2, 3, 4, 5, 6, 8, 9, 10);
        query.setMaxRentPrice(null);
        query.setMaxDeposit(BigDecimal.ZERO);
        assertThat(service.searchPage(query, all))
                .extracting(RoomSummaryResponse::getRoomNo).containsExactly(2, 4);
        query.setMaxDeposit(null);
        query.setMaxManageFee(BigDecimal.ZERO);
        assertThat(service.searchPage(query, all))
                .extracting(RoomSummaryResponse::getRoomNo).containsExactly(3, 4);

        var bounded = RoomSearchRequest.builder().buildingId(BUILDING)
                .minDeposit(BigDecimal.ZERO).minManageFee(BigDecimal.ZERO).build();
        assertThat(service.searchPage(bounded, all))
                .extracting(RoomSummaryResponse::getRoomNo).containsExactly(4, 5, 6);
        bounded.setMaxDeposit(BigDecimal.valueOf(2_147_483_648L));
        bounded.setMaxManageFee(BigDecimal.valueOf(50_000));
        var first = service.searchPage(bounded, PageRequest.of(0, 1, sort));
        assertThat(first.getTotalElements()).isEqualTo(2);
        assertThat(first.getTotalPages()).isEqualTo(2);
        assertThat(first).extracting(RoomSummaryResponse::getRoomNo).containsExactly(4);
        assertThat(service.searchPage(bounded, PageRequest.of(1, 1, sort)))
                .extracting(RoomSummaryResponse::getRoomNo).containsExactly(5);
    }

    @Test
    void feeCeilingExcludesNegativeFeesBeforeCountingPagesAndSelectingThirtyCandidates() {
        jdbc.update("""
            INSERT INTO building (building_id, building_nm, building_addr, delete_yn)
            VALUES (?, 'Fee fixture', 'fixture', 'N')
            """, BUILDING);
        for (int id = 731001; id <= 731031; id++) {
            room(id, BUILDING, 500000, "available", "N");
        }
        jdbc.update("""
            UPDATE rooms SET manage_fee = CASE WHEN room_id = 731031 THEN 0 ELSE -3000 END
             WHERE building_id = ?
            """, BUILDING);

        var service = new RoomServiceImpl(rooms, null, mock(FileService.class));
        var query = RoomSearchRequest.builder().buildingId(BUILDING).maxManageFee(BigDecimal.ZERO).build();
        var first = service.searchPage(query, PageRequest.of(0, 1, Sort.by("roomId")));
        assertThat(first.getTotalElements()).isOne();
        assertThat(first.getTotalPages()).isOne();
        assertThat(first).extracting(RoomSummaryResponse::getRoomId).containsExactly(731031);

        var buildings = mock(BuildingService.class);
        when(buildings.searchPageWithFilters(any(), any(), any(), any())).thenReturn(Page.empty());
        var useCase = new RoomAvailabilityUseCase(request -> AiGatewayResponse.builder()
            .metadata(request.getSlots()).build(), service, buildings);
        var response = useCase.execute(AiGatewayRequest.builder().intent(AiIntent.ROOM_AVAILABILITY_SEARCH)
                .slots(Map.of("buildingId", BUILDING, "maxManageFee", 0)).build());
        @SuppressWarnings("unchecked")
        var candidates = (java.util.List<Map<String, Object>>) response.getMetadata().get("items");
        assertThat(response.getMetadata()).containsEntry("matched_room_count", 1L);
        assertThat(candidates).singleElement().satisfies(room -> assertThat(room)
                .containsEntry("room_id", 731031));
    }

    @Test
    void areaAndCapacityCeilingsExcludeInvalidValuesBeforePagingAndSelectingThirtyCandidates() {
        jdbc.update("""
            INSERT INTO building (building_id, building_nm, building_addr, delete_yn)
            VALUES (?, 'Size fixture', 'fixture', 'N')
            """, BUILDING);
        for (int id = 731001; id <= 731033; id++) {
            room(id, BUILDING, 530000, "available", "N");
        }
        // The first 30 rooms each fail just one of the two filters.
        jdbc.update("""
            UPDATE rooms SET
                room_size = CASE WHEN room_no <= 15 THEN -1 WHEN room_no = 31 THEN 0
                                 WHEN room_no = 33 THEN 26 ELSE 25 END,
                room_capacity = CASE WHEN room_no BETWEEN 16 AND 30 THEN 0 WHEN room_no = 31 THEN 1
                                     WHEN room_no = 33 THEN 3 ELSE 2 END
            WHERE building_id = ?
            """, BUILDING);

        var service = new RoomServiceImpl(rooms, null, mock(FileService.class));
        var query = RoomSearchRequest.builder().buildingId(BUILDING).roomSt(RoomStatus.available)
                .maxRentPrice(BigDecimal.valueOf(530000)).build();
        var page = PageRequest.of(0, 1, Sort.by("roomId"));
        assertThat(service.searchPage(query, page).getTotalElements()).isEqualTo(33);
        query.setMaxRoomSize(BigDecimal.valueOf(25));
        assertThat(service.searchPage(query, page).getTotalElements()).isEqualTo(17);
        query.setMaxRoomCapacity(2);
        var first = service.searchPage(query, page);
        assertThat(first.getTotalElements()).isEqualTo(2);
        assertThat(first.getTotalPages()).isEqualTo(2);
        assertThat(first).extracting(RoomSummaryResponse::getRoomId).containsExactly(731031);
        assertThat(service.searchPage(query, page.next())).extracting(RoomSummaryResponse::getRoomId)
                .containsExactly(731032);

        var buildings = mock(BuildingService.class);
        when(buildings.searchPageWithFilters(any(), any(), any(), any())).thenReturn(Page.empty());
        var useCase = new RoomAvailabilityUseCase(request -> AiGatewayResponse.builder()
                .metadata(request.getSlots()).build(), service, buildings);
        var filters = Map.of("buildingId", BUILDING, "maxRentPrice", 530000, "maxRoomSize", 25, "maxRoomCapacity", 2);
        var response = useCase.execute(AiGatewayRequest.builder().intent(AiIntent.ROOM_AVAILABILITY_SEARCH)
                .slots(Map.of("slots", filters)).build());
        @SuppressWarnings("unchecked")
        var candidates = (java.util.List<Map<String, Object>>) response.getMetadata().get("items");
        assertThat(response.getMetadata()).containsEntry("matched_room_count", 2L);
        assertThat(candidates).extracting(room -> room.get("room_id")).containsExactly(731031, 731032);
    }

    @Test
    void listAndChatApplyMinimumLeaseBeforePaginationAndTheThirtyRoomCutoff() {
        jdbc.update("""
            INSERT INTO building (building_id, building_nm, building_addr, delete_yn)
            VALUES (?, 'Term fixture', 'fixture', 'N')
            """, BUILDING);
        for (int id = 731001; id <= 731032; id++) {
            room(id, BUILDING, 500000, "available", "N");
        }
        room(731033, BUILDING, 500000, "contracted", "N");
        jdbc.update("""
            UPDATE rooms SET rent_type = CASE WHEN room_id = 731004 THEN 'stay' ELSE 'monthly_rent' END,
                rent_min = CASE room_id
                    WHEN 731001 THEN NULL WHEN 731002 THEN 0 WHEN 731003 THEN -1 WHEN 731004 THEN 1
                    WHEN 731031 THEN 1 WHEN 731032 THEN 6 WHEN 731033 THEN 6 ELSE 12 END
            WHERE building_id = ?
            """, BUILDING);

        var service = new RoomServiceImpl(rooms, null, mock(FileService.class));
        var query = RoomSearchRequest.builder().buildingId(BUILDING).roomSt(RoomStatus.available)
                .rentType(RentType.monthly_rent).minRentMin(1).maxRentMin(6).build();
        var first = service.searchPage(query, PageRequest.of(0, 1, Sort.by("roomId")));
        assertThat(first.getTotalElements()).isEqualTo(2);
        assertThat(first.getTotalPages()).isEqualTo(2);
        assertThat(first).extracting(RoomSummaryResponse::getRoomId).containsExactly(731031);
        assertThat(service.searchPage(query, PageRequest.of(1, 1, Sort.by("roomId"))))
                .extracting(RoomSummaryResponse::getRoomId).containsExactly(731032);

        var buildings = mock(BuildingService.class);
        when(buildings.searchPageWithFilters(any(), any(), any(), any())).thenReturn(Page.empty());
        var useCase = new RoomAvailabilityUseCase(request -> AiGatewayResponse.builder()
                .metadata(request.getSlots()).build(), service, buildings);
        var response = useCase.execute(AiGatewayRequest.builder().intent(AiIntent.ROOM_AVAILABILITY_SEARCH)
                .slots(Map.of("slots", Map.of("buildingId", BUILDING, "maxRentMin", 6, "maxRentPrice", 500000)))
                .build());
        @SuppressWarnings("unchecked")
        var candidates = (java.util.List<Map<String, Object>>) response.getMetadata().get("items");
        assertThat(response.getMetadata()).containsEntry("matched_room_count", 2L);
        assertThat(candidates).extracting(room -> room.get("room_id")).containsExactly(731031, 731032);
    }

    @Test
    void chatFiltersFindAnEligibleRoomBeyondTheFirstThirtyCandidates() {
        jdbc.update("""
            INSERT INTO building (building_id, building_nm, building_addr, delete_yn, parking_capacity)
            VALUES (?, 'Preference fixture', 'fixture', 'N', 1)
            """, BUILDING);
        for (int id = 731001; id <= 731032; id++) {
            room(id, BUILDING, 500000, "available", "N");
        }
        jdbc.update("""
            UPDATE rooms SET sun_direction = 's', room_capacity = 2, rent_type = 'stay',
                             pet_allowed_yn = 'Y', room_size = 22.75
             WHERE room_id IN (731031, 731032)
            """);
        jdbc.update("UPDATE rooms SET room_capacity = 3 WHERE room_id = 731032");
        var buildings = mock(BuildingService.class);
        when(buildings.searchPageWithFilters(any(), any(), any(), any())).thenReturn(Page.empty());
        var useCase = new RoomAvailabilityUseCase(request -> AiGatewayResponse.builder()
            .metadata(request.getSlots()).build(), new RoomServiceImpl(rooms, null, mock(FileService.class)), buildings);
        var filters = Map.of("buildingId", BUILDING, "maxRentPrice", 500000, "sun_direction", "s",
                "minRoomCapacity", 2, "maxRoomCapacity", 2, "rentType", "stay", "petAllowedYn", "Y",
                "minRoomSize", "22.75", "maxRoomSize", "22.75", "minParkingCapacity", 1);
        var response = useCase.execute(AiGatewayRequest.builder().intent(AiIntent.ROOM_AVAILABILITY_SEARCH)
                .slots(Map.of("slots", filters)).build());

        @SuppressWarnings("unchecked")
        var candidates = (java.util.List<Map<String, Object>>) response.getMetadata().get("items");
        assertThat(response.getMetadata()).containsEntry("matched_room_count", 1L);
        assertThat(candidates).singleElement().satisfies(room -> assertThat(room)
                .containsEntry("room_id", 731031).containsEntry("building_id", BUILDING)
                .containsEntry("rent_type", "stay").containsEntry("sun_direction", "s"));
    }

    @Test
    void availabilitySearchAppliesParkingAndBudgetBeforeSelectingTheFirstPage() {
        jdbc.update("""
            INSERT INTO building (building_id, building_nm, building_addr, delete_yn, parking_capacity) VALUES
                (?, 'Search fixture parked', 'Search fixture district', 'N', 3),
                (?, 'Search fixture other', 'Search fixture district', 'N', 1)
            """, BUILDING, OTHER_BUILDING);
        for (int id = 731001; id <= 731035; id++) {
            room(id, BUILDING, id - 731000, "available", "N");
        }
        room(731036, OTHER_BUILDING, 35, "available", "N");
        room(731037, BUILDING, 35, "contracted", "N");
        room(731038, BUILDING, 36, "available", "N");
        jdbc.update("UPDATE rooms SET room_options = 'desk' WHERE building_id IN (?, ?)", BUILDING, OTHER_BUILDING);

        var buildings = mock(BuildingService.class);
        when(buildings.searchPageWithFilters(any(), any(), any(), any())).thenReturn(Page.empty());
        var fileService = mock(FileService.class);
        var useCase = new RoomAvailabilityUseCase(request -> AiGatewayResponse.builder()
            .metadata(request.getSlots()).build(), new RoomServiceImpl(rooms, null, fileService), buildings);
        var response = useCase.execute(AiGatewayRequest.builder().intent(AiIntent.ROOM_AVAILABILITY_SEARCH)
            .slots(Map.of("buildingAddr", "Search fixture district", "option", "desk, 주차 가능",
                "minParkingCapacity", 2, "floor", 2, "minRoomSize", 22, "maxRentPrice", 35))
            .build());

        @SuppressWarnings("unchecked")
        var candidates = (java.util.List<Map<String, Object>>) response.getMetadata().get("items");
        assertThat(response.getMetadata()).containsEntry("matched_room_count", 35L);
        assertThat(candidates).hasSize(30).first().satisfies(room -> assertThat(room)
            .containsEntry("room_id", 731035).containsEntry("parking_capacity", 3));
        assertThat(candidates.getLast()).containsEntry("room_id", 731006);
    }
}
