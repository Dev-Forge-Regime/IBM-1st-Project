package org.myweb.uniplace.domain.reservation.application;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.domain.reservation.api.dto.response.SpaceReservableResponse.TimeSlotResponse;
import org.myweb.uniplace.domain.reservation.domain.enums.SpaceFixedSlot;
import org.myweb.uniplace.domain.reservation.domain.enums.SpaceReservationStatus;
import org.myweb.uniplace.domain.reservation.repository.SpaceReservationRepository;
import org.myweb.uniplace.domain.reservation.repository.SpaceReservationRepository.OccupiedSlot;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class SpaceSlotAvailability {
    private final SpaceReservationRepository reservations;

    private final Clock bookingClock;

    public boolean canStillBook(LocalDateTime startAt) {
        return startAt.isAfter(LocalDateTime.now(bookingClock));
    }

    public Map<Integer, List<TimeSlotResponse>> forDay(Collection<Integer> spaceIds, LocalDate date) {
        if (spaceIds.isEmpty()) {
            return Map.of();
        }

        LocalDateTime now = LocalDateTime.now(bookingClock);
        List<TimeSlotResponse> upcomingSlots = Arrays.stream(SpaceFixedSlot.values())
                .map(slot -> new TimeSlotResponse(slot.label(), date.atTime(slot.getStart()), date.atTime(slot.getEnd())))
                .filter(slot -> slot.getStartAt().isAfter(now))
                .toList();
        Map<Integer, List<OccupiedSlot>> occupiedBySpace = upcomingSlots.isEmpty() ? Map.of() :
                reservations.findActiveInDayRange(spaceIds,
                        List.of(SpaceReservationStatus.cancelled, SpaceReservationStatus.ended),
                        date.atStartOfDay(), date.plusDays(1).atStartOfDay()).stream()
                        .collect(Collectors.groupingBy(OccupiedSlot::getSpaceId));

        return spaceIds.stream().distinct().collect(Collectors.toMap(spaceId -> spaceId, spaceId -> {
            var occupied = occupiedBySpace.getOrDefault(spaceId, List.of());
            return upcomingSlots.stream()
                    .filter(slot -> occupied.stream().noneMatch(booking ->
                            slot.getStartAt().isBefore(booking.getEndAt()) && slot.getEndAt().isAfter(booking.getStartAt())))
                    .toList();
        }));
    }
}
