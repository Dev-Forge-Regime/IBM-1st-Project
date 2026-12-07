package org.myweb.uniplace.domain.reservation.application;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.myweb.uniplace.domain.notification.application.NotificationService;
import org.myweb.uniplace.domain.property.domain.entity.Building;
import org.myweb.uniplace.domain.property.domain.entity.Room;
import org.myweb.uniplace.domain.property.domain.enums.RoomStatus;
import org.myweb.uniplace.domain.property.repository.BuildingRepository;
import org.myweb.uniplace.domain.property.repository.RoomRepository;
import org.myweb.uniplace.domain.reservation.api.dto.request.CreateTourReservationRequest;
import org.myweb.uniplace.domain.reservation.domain.entity.TourReservationEntity;
import org.myweb.uniplace.domain.reservation.domain.enums.TourStatus;
import org.myweb.uniplace.domain.reservation.domain.policy.ReservationValidator;
import org.myweb.uniplace.domain.reservation.domain.policy.TourReservationConflictPolicy;
import org.myweb.uniplace.domain.reservation.repository.TourReservationRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.slack.SlackNotificationService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class TourSlotAvailabilityTest {
    private final TourReservationRepository tours = mock(TourReservationRepository.class);
    private final BuildingRepository buildings = mock(BuildingRepository.class);
    private final RoomRepository rooms = mock(RoomRepository.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-05T00:00:00Z"), ZoneId.of("Asia/Seoul"));
    private final TourReservationServiceImpl service = new TourReservationServiceImpl(
            tours, buildings, rooms, new ReservationValidator(), mock(TourReservationConflictPolicy.class),
            clock, new TourPinProtection("", ""), mock(NotificationService.class), mock(SlackNotificationService.class));
    private final LocalDate date = LocalDate.of(2026, 12, 5);

    @Test void excludesStartedTimesAndTheSlotsOverlappingLegacyBookings() {
        var building = mock(Building.class);
        var room = mock(Room.class);
        when(building.getBuildingId()).thenReturn(1);
        when(room.getBuilding()).thenReturn(building);
        when(room.getRoomSt()).thenReturn(RoomStatus.available);
        when(buildings.findById(1)).thenReturn(Optional.of(building));
        when(rooms.findById(2)).thenReturn(Optional.of(room));
        when(tours.findActiveInDayRange(2, List.of(TourStatus.cancelled, TourStatus.ended),
                date.atStartOfDay(), date.plusDays(1).atStartOfDay())).thenReturn(List.of(
                        TourReservationEntity.builder().tourStartAt(date.atTime(10, 30))
                                .tourEndAt(date.atTime(11, 0)).build()));

        assertThat(service.reservableSlots(1, 2, date).getAvailableSlots().getFirst().getStartAt())
                .isEqualTo(date.atTime(11, 0));

        when(room.getRoomSt()).thenReturn(RoomStatus.contracted);
        assertThat(service.reservableSlots(1, 2, date).getAvailableSlots()).isEmpty();
    }

    @Test void rejectsCreationAtTheExactStartInSeoul() {
        var request = CreateTourReservationRequest.builder()
                .buildingId(1).roomId(2).tourStartAt(date.atTime(9, 0)).tourEndAt(date.atTime(10, 0))
                .build();
        assertThatThrownBy(() -> service.create(request)).isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.TOUR_RESERVATION_STARTED));
        verifyNoInteractions(rooms, tours);
    }

    @Test void rejectsCreationIfTheStartTimeArrivesWhileCheckingConflicts() {
        var adjustableClock = mock(Clock.class);
        when(adjustableClock.getZone()).thenReturn(clock.getZone());
        when(adjustableClock.instant()).thenReturn(clock.instant().minusSeconds(1));
        var building = mock(Building.class);
        var room = mock(Room.class);
        when(building.getBuildingId()).thenReturn(1);
        when(buildings.findById(1)).thenReturn(Optional.of(building));
        when(rooms.findByIdForTourBooking(2)).thenReturn(Optional.of(room));
        when(room.getRoomId()).thenReturn(2);
        when(room.getBuilding()).thenReturn(building);
        when(room.getRoomSt()).thenReturn(RoomStatus.available);
        var conflicts = mock(TourReservationConflictPolicy.class);
        var startAt = date.atTime(9, 0);
        var endAt = startAt.plusHours(1);
        doAnswer(invocation -> {
            when(adjustableClock.instant()).thenReturn(clock.instant());
            return null;
        }).when(conflicts).validateDuplicateTelTime("01099908210", startAt, endAt);
        var booking = new TourReservationServiceImpl(
                tours, buildings, rooms, new ReservationValidator(), conflicts, adjustableClock, new TourPinProtection("", ""),
                mock(NotificationService.class), mock(SlackNotificationService.class));
        var request = CreateTourReservationRequest.builder().buildingId(1).roomId(2)
                .tourStartAt(startAt).tourEndAt(endAt).tourTel("01099908210").build();

        assertThatThrownBy(() -> booking.create(request)).isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.TOUR_RESERVATION_STARTED));
        verifyNoInteractions(tours);
    }
}
