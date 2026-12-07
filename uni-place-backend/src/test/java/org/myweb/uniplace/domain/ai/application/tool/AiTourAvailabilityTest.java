package org.myweb.uniplace.domain.ai.application.tool;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.myweb.uniplace.domain.property.domain.entity.Building;
import org.myweb.uniplace.domain.property.domain.entity.Room;
import org.myweb.uniplace.domain.property.repository.RoomRepository;
import org.myweb.uniplace.domain.reservation.api.dto.response.TourReservableResponse;
import org.myweb.uniplace.domain.reservation.application.TourReservationService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AiTourAvailabilityTest {
    private final RoomRepository rooms = mock(RoomRepository.class);
    private final TourReservationService tours = mock(TourReservationService.class);
    private final Clock seoul = Clock.fixed(Instant.parse("2026-12-04T15:05:00Z"), ZoneId.of("Asia/Seoul"));
    private final AiToolExecutor executor = new AiToolExecutor(null, null, rooms, tours, null, seoul);

    @Test void marksOnlyPubliclyAvailableTimesAndUsesTheSeoulDate() {
        var room = mock(Room.class);
        var building = mock(Building.class);
        when(room.getBuilding()).thenReturn(building);
        when(building.getBuildingId()).thenReturn(1);
        when(rooms.findById(2)).thenReturn(Optional.of(room));
        when(tours.reservableSlots(eq(1), eq(2), any(LocalDate.class))).thenAnswer(call -> {
            LocalDate date = call.getArgument(2);
            return TourReservableResponse.builder().availableSlots(List.of(TourReservableResponse.TimeSlotResponse.builder()
                    .startAt(date.atTime(11, 0)).endAt(date.atTime(12, 0)).build())).build();
        });

        var reply = executor.execute(request(Map.of("room_id", 2)));
        assertThat(reply.isSuccess()).isTrue();
        assertThat(reply.getData()).extracting(row -> row.get("date")).contains("2026-12-05", "2026-12-11")
                .doesNotContain("2026-12-04", "2026-12-12");
        assertThat(reply.getData().stream().filter(row -> Boolean.TRUE.equals(row.get("available"))))
                .hasSize(7).allSatisfy(row -> assertThat(row.get("start_time").toString()).endsWith("T11:00"));

        var dated = executor.execute(request(Map.of("room_id", 2, "date", "2026-12-20")));
        assertThat(dated.getData()).hasSize(9)
                .allSatisfy(row -> assertThat(row.get("date")).isEqualTo("2026-12-20"));
    }

    @Test void doesNotInventDatesWhenTheRoomIsMissing() {
        assertThat(executor.execute(request(Map.of())).isSuccess()).isFalse();
        verifyNoInteractions(rooms, tours);
    }

    private static AiToolRequest request(Map<String, Object> args) {
        var request = mock(AiToolRequest.class);
        when(request.getTool()).thenReturn("get_tour_available_slots");
        when(request.getArgs()).thenReturn(args);
        return request;
    }
}
