// 경로: org/myweb/uniplace/domain/reservation/domain/policy/TourReservationConflictPolicyImpl.java
package org.myweb.uniplace.domain.reservation.domain.policy;

import java.time.LocalDateTime;
import java.util.List;

import org.myweb.uniplace.domain.reservation.domain.TourContact;
import org.myweb.uniplace.domain.reservation.domain.enums.TourStatus;
import org.myweb.uniplace.domain.reservation.repository.TourReservationRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class TourReservationConflictPolicyImpl implements TourReservationConflictPolicy {

    private final TourReservationRepository tourReservationRepository;

    private static final List<TourStatus> INACTIVE = List.of(TourStatus.cancelled, TourStatus.ended);

    @Override
    public void validateRoomConflict(Integer roomId, LocalDateTime startAt, LocalDateTime endAt) {
        boolean exists = tourReservationRepository.existsRoomTimeConflict(roomId, INACTIVE, startAt, endAt);
        if (exists) {
            throw new BusinessException(ErrorCode.TOUR_RESERVATION_TIME_CONFLICT);
        }
    }

    @Override
    public void validateDuplicateTelTime(String tourTel, LocalDateTime startAt, LocalDateTime endAt) {
        String normalizedPhone = TourContact.normalize(tourTel);
        // The booking transaction holds the contact lock across rooms until it commits.
        tourReservationRepository.lockContactForBooking(normalizedPhone);
        if (tourReservationRepository.existsContactTimeConflict(normalizedPhone, startAt, endAt) != 0) {
            throw new BusinessException(ErrorCode.TOUR_RESERVATION_DUPLICATE);
        }
    }
}
