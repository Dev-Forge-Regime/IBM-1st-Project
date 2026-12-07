// 경로: org/myweb/uniplace/domain/reservation/repository/SpaceReservationRepository.java
package org.myweb.uniplace.domain.reservation.repository;

import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.myweb.uniplace.domain.reservation.domain.entity.SpaceReservationEntity;
import org.myweb.uniplace.domain.reservation.domain.enums.SpaceReservationStatus;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface SpaceReservationRepository extends JpaRepository<SpaceReservationEntity, Integer> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from SpaceReservationEntity s where s.reservationId = :reservationId")
    Optional<SpaceReservationEntity> findByIdForUpdate(@Param("reservationId") Integer reservationId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<SpaceReservationEntity> findByReservationIdAndUser_UserId(Integer reservationId, String userId);

    @Modifying
    @Query(value = """
            INSERT INTO space_reservation_requests (user_id, idempotency_key)
            VALUES (:userId, :key)
            ON DUPLICATE KEY UPDATE idempotency_key = idempotency_key
            """, nativeQuery = true)
    void claimRequest(@Param("userId") String userId, @Param("key") String key);

    @Query(value = """
            SELECT reservation_id FROM space_reservation_requests
            WHERE user_id = :userId AND idempotency_key = :key FOR UPDATE
            """, nativeQuery = true)
    Integer findClaimedReservationId(@Param("userId") String userId, @Param("key") String key);

    @Query(value = """
            SELECT r.* FROM space_reservation_requests req
            JOIN space_reservations r ON r.reservation_id = req.reservation_id AND r.user_id = req.user_id
            WHERE req.user_id = :userId AND req.idempotency_key = :key
            """, nativeQuery = true)
    Optional<SpaceReservationEntity> findReservationByRequestKey(@Param("userId") String userId, @Param("key") String key);

    @Modifying
    @Query(value = """
            UPDATE space_reservation_requests SET reservation_id = :reservationId
            WHERE user_id = :userId AND idempotency_key = :key
            """, nativeQuery = true)
    void recordCreatedReservation(@Param("userId") String userId, @Param("key") String key,
            @Param("reservationId") Integer reservationId);

    @Query("""
        select count(s) > 0
          from SpaceReservationEntity s
         where s.space.spaceId = :spaceId
           and s.srSt not in :inactive
           and (:startAt < s.srEndAt and :endAt > s.srStartAt)
    """)
    boolean existsSpaceTimeConflict(
            @Param("spaceId") Integer spaceId,
            @Param("inactive") Collection<SpaceReservationStatus> inactive,
            @Param("startAt") LocalDateTime startAt,
            @Param("endAt") LocalDateTime endAt
    );

    @Query("""
        select s.space.spaceId as spaceId, s.srStartAt as startAt, s.srEndAt as endAt
          from SpaceReservationEntity s
         where s.space.spaceId in :spaceIds
           and s.srSt not in :inactive
           and s.srStartAt < :dayEnd
           and s.srEndAt   > :dayStart
    """)
    List<OccupiedSlot> findActiveInDayRange(
            @Param("spaceIds") Collection<Integer> spaceIds,
            @Param("inactive") Collection<SpaceReservationStatus> inactive,
            @Param("dayStart") LocalDateTime dayStart,
            @Param("dayEnd") LocalDateTime dayEnd
    );

    interface OccupiedSlot {
        Integer getSpaceId();
        LocalDateTime getStartAt();
        LocalDateTime getEndAt();
    }

    Page<SpaceReservationEntity> findByUser_UserIdAndSrStNotIn(
            String userId,
            Collection<SpaceReservationStatus> inactive,
            Pageable pageable
    );

    // 전체 상태 조회 (취소/완료 포함)
    Page<SpaceReservationEntity> findByUser_UserId(
            String userId,
            Pageable pageable
    );

    Page<SpaceReservationEntity> findByUser_UserIdAndSrSt(
            String userId,
            SpaceReservationStatus status,
            Pageable pageable
    );

    /* =========================
       ✅ ADMIN SEARCH
       ========================= */

    @Query("""
        select s
          from SpaceReservationEntity s
          join s.building b
          join s.space sp
          join s.user u
         where (:buildingId is null or b.buildingId = :buildingId)
           and (:spaceId is null or sp.spaceId = :spaceId)
           and (:userId is null or :userId = '' or u.userId = :userId)
           and (:dayStart is null or :dayEnd is null or (s.srStartAt < :dayEnd and s.srEndAt > :dayStart))
    """)
    Page<SpaceReservationEntity> adminSearch(
            @Param("buildingId") Integer buildingId,
            @Param("spaceId") Integer spaceId,
            @Param("userId") String userId,
            @Param("dayStart") LocalDateTime dayStart,
            @Param("dayEnd") LocalDateTime dayEnd,
            Pageable pageable
    );
}
