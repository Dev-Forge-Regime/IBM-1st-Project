package org.myweb.uniplace.domain.reservation.application;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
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
        return forSlots(spaceIds, upcomingSlots(date));
    }

    public List<TimeSlotResponse> upcomingSlots(LocalDate date) {
        LocalDateTime now = LocalDateTime.now(bookingClock);
        return Arrays.stream(SpaceFixedSlot.values())
                .map(slot -> new TimeSlotResponse(slot.label(), date.atTime(slot.getStart()), date.atTime(slot.getEnd())))
                .filter(slot -> slot.getStartAt().isAfter(now))
                .toList();
    }

    public Map<Integer, List<TimeSlotResponse>> forSlots(Collection<Integer> spaceIds, List<TimeSlotResponse> slots) {
        if (spaceIds.isEmpty()) return Map.of();
        if (slots.isEmpty()) {
            return spaceIds.stream().distinct().collect(Collectors.toMap(id -> id, id -> List.of()));
        }

        var firstStart = slots.stream().map(TimeSlotResponse::getStartAt).min(Comparator.naturalOrder()).orElseThrow();
        var lastEnd = slots.stream().map(TimeSlotResponse::getEndAt).max(Comparator.naturalOrder()).orElseThrow();
        Map<Integer, List<OccupiedSlot>> occupiedBySpace = reservations.findActiveInDayRange(spaceIds,
                List.of(SpaceReservationStatus.cancelled, SpaceReservationStatus.ended), firstStart, lastEnd).stream()
                .collect(Collectors.groupingBy(OccupiedSlot::getSpaceId));

        return spaceIds.stream().distinct().collect(Collectors.toMap(spaceId -> spaceId, spaceId -> {
            var occupied = occupiedBySpace.getOrDefault(spaceId, List.of());
            return slots.stream()
                    .filter(slot -> occupied.stream().noneMatch(booking ->
                            slot.getStartAt().isBefore(booking.getEndAt()) && slot.getEndAt().isAfter(booking.getStartAt())))
                    .toList();
        }));
    }
}
