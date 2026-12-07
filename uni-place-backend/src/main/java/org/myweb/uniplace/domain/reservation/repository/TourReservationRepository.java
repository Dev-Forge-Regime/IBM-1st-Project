// Repository
// 경로: org/myweb/uniplace/domain/reservation/repository/TourReservationRepository.java
package org.myweb.uniplace.domain.reservation.repository;

import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.myweb.uniplace.domain.reservation.domain.entity.TourReservationEntity;
import org.myweb.uniplace.domain.reservation.domain.enums.TourStatus;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface TourReservationRepository extends JpaRepository<TourReservationEntity, Integer> {

    String MATCH_CREDENTIALS = """
            t.tourContactNormalized = :phone
            AND (t.tourPinToken IN :tokens OR (t.tourPinToken IS NULL AND t.tourPwd = :pin))
            """;

    @EntityGraph(attributePaths = {"building", "room"})
    Optional<TourReservationEntity> findByTourId(Integer tourId);

    boolean existsByTourPinTokenIsNotNull();

    @EntityGraph(attributePaths = {"building", "room"})
    Page<TourReservationEntity> findByTourSt(TourStatus status, Pageable pageable);

    @Modifying
    @Query(value = """
            INSERT INTO tour_reservation_requests (idempotency_key) VALUES (:key)
            ON DUPLICATE KEY UPDATE idempotency_key = idempotency_key
            """, nativeQuery = true)
    void claimRequest(@Param("key") String key);

    @Query(value = """
            SELECT tour_id FROM tour_reservation_requests WHERE idempotency_key = :key FOR UPDATE
            """, nativeQuery = true)
    Integer findClaimedTourId(@Param("key") String key);

    @Modifying
    @Query(value = """
            UPDATE tour_reservation_requests SET tour_id = :tourId WHERE idempotency_key = :key
            """, nativeQuery = true)
    void recordCreatedTour(@Param("key") String key, @Param("tourId") Integer tourId);

    @Query(value = """
            SELECT t.* FROM tour_reservation_requests req
            JOIN room_reservation t ON t.tour_id = req.tour_id
            WHERE req.idempotency_key = :key AND t.tour_contact_normalized = :phone
              AND (t.tour_pin_token IN (:tokens) OR (t.tour_pin_token IS NULL AND t.tour_pwd = :pin))
            """, nativeQuery = true)
    Optional<TourReservationEntity> findTourByRequestAndCredentials(@Param("key") String key,
            @Param("phone") String phone, @Param("pin") String pin, @Param("tokens") List<String> tokens);

    @Query("select t.room.roomId from TourReservationEntity t where t.tourId = :tourId")
    Optional<Integer> findRoomIdForStatusChange(@Param("tourId") Integer tourId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from TourReservationEntity t where t.tourId = :tourId")
    Optional<TourReservationEntity> findByIdForUpdate(@Param("tourId") Integer tourId);

    @Query("""
        select count(t) > 0
          from TourReservationEntity t
         where t.room.roomId = :roomId
           and t.tourSt not in :inactive
           and (:startAt < t.tourEndAt and :endAt > t.tourStartAt)
    """)
    boolean existsRoomTimeConflict(
            @Param("roomId") Integer roomId,
            @Param("inactive") Collection<TourStatus> inactive,
            @Param("startAt") LocalDateTime startAt,
            @Param("endAt") LocalDateTime endAt
    );

    @Query("""
        select t
          from TourReservationEntity t
         where t.room.roomId = :roomId
           and t.tourSt not in :inactive
           and t.tourStartAt < :dayEnd
           and t.tourEndAt   > :dayStart
    """)
    List<TourReservationEntity> findActiveInDayRange(
            @Param("roomId") Integer roomId,
            @Param("inactive") Collection<TourStatus> inactive,
            @Param("dayStart") LocalDateTime dayStart,
            @Param("dayEnd") LocalDateTime dayEnd
    );

    @Query("select count(t) > 0 from TourReservationEntity t where " + MATCH_CREDENTIALS)
    boolean existsByCredentials(@Param("phone") String phone, @Param("pin") String pin,
            @Param("tokens") List<String> tokens);

    @EntityGraph(attributePaths = {"building", "room"})
    @Query("select t from TourReservationEntity t where " + MATCH_CREDENTIALS
            + " and (:status is null or t.tourSt = :status)")
    Page<TourReservationEntity> findByCredentials(@Param("phone") String phone, @Param("pin") String pin,
            @Param("tokens") List<String> tokens, @Param("status") TourStatus status, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from TourReservationEntity t where t.tourId = :tourId and " + MATCH_CREDENTIALS)
    Optional<TourReservationEntity> findByCredentialsForUpdate(@Param("tourId") Integer tourId,
            @Param("phone") String phone, @Param("pin") String pin, @Param("tokens") List<String> tokens);
    
    @Modifying
    @Query(value = """
            INSERT INTO tour_contact_booking_locks (contact_key) VALUES (UNHEX(SHA2(:phone, 256)))
            ON DUPLICATE KEY UPDATE contact_key = contact_key
            """, nativeQuery = true)
    void lockContactForBooking(@Param("phone") String normalizedPhone);

    @Query(value = """
            SELECT EXISTS (SELECT 1 FROM room_reservation
                WHERE tour_contact_normalized = :phone AND tour_st IN ('requested', 'confirmed')
                  AND tour_start_at < :endAt AND tour_end_at > :startAt)
            """, nativeQuery = true)
    int existsContactTimeConflict(@Param("phone") String normalizedPhone,
            @Param("startAt") LocalDateTime startAt, @Param("endAt") LocalDateTime endAt);
    
}
