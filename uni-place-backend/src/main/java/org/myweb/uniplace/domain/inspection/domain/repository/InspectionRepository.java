package org.myweb.uniplace.domain.inspection.domain.repository;

import jakarta.persistence.LockModeType;
import org.myweb.uniplace.domain.inspection.domain.entity.Inspection;
import org.myweb.uniplace.domain.inspection.domain.enums.InspectionSpaceType;
import org.myweb.uniplace.domain.inspection.domain.enums.InspectionStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface InspectionRepository extends JpaRepository<Inspection, Integer> {

    @Query(value = """
            SELECT b.building_id FROM building b
            WHERE b.delete_yn = 'N' AND b.building_id = CASE :type
                WHEN 'building' THEN :spaceId
                WHEN 'room' THEN (SELECT building_id FROM rooms WHERE room_id = :spaceId AND delete_yn = 'N')
                WHEN 'common_space' THEN (SELECT building_id FROM common_space WHERE space_id = :spaceId)
            END
            """, nativeQuery = true)
    Optional<Integer> resolveBuilding(@Param("type") String type, @Param("spaceId") Integer spaceId);

    @Query(value = """
            SELECT after_file_id FROM inspection
            WHERE space_type = :type AND space_id = :spaceId
              AND (:beforeId IS NULL OR inspection_id < :beforeId)
              AND inspection_st IN ('completed', 'no_change', 'issue_detected')
            ORDER BY created_at DESC, inspection_id DESC LIMIT 1
            """, nativeQuery = true)
    Optional<Integer> previousPhoto(@Param("type") String type, @Param("spaceId") Integer spaceId,
                                    @Param("beforeId") Integer beforeId);

    // A locked or running predecessor must not be skipped in favour of another photo of the same space.
    @Query(value = """
            SELECT job.* FROM inspection job
            WHERE job.inspection_st = 'analysis_pending' AND job.analysis_started_at IS NULL
              AND NOT EXISTS (
                  SELECT 1 FROM inspection other
                  WHERE other.space_type = job.space_type AND other.space_id = job.space_id
                    AND (other.inspection_st = 'analysis_running'
                      OR (other.inspection_st = 'analysis_pending' AND other.inspection_id < job.inspection_id))
              )
            ORDER BY job.inspection_id LIMIT 1 FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    Optional<Inspection> lockNextPending();

    boolean existsByInspectionIdAndAnalysisIdAndInspectionStatus(
            Integer inspectionId, String analysisId, InspectionStatus status);

    @Transactional
    @Modifying
    @Query(value = """
            UPDATE inspection SET inspection_st = 'analysis_failed', analysis_started_at = NULL, ai_summary = :message
            WHERE inspection_st = 'analysis_running' AND analysis_started_at < UTC_TIMESTAMP(6) - INTERVAL 90 SECOND
            """, nativeQuery = true)
    int expireInterruptedAnalyses(@Param("message") String message);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from Inspection i where i.inspectionId = :id")
    Optional<Inspection> findByIdForUpdate(@Param("id") Integer id);

    /** 특정 공간의 점검 목록 (최신순 페이징) */
    Page<Inspection> findBySpaceTypeAndSpaceIdOrderByCreatedAtDesc(
            InspectionSpaceType spaceType, Integer spaceId, Pageable pageable
    );

    /** 전체 점검 목록 (최신순 페이징) */
    Page<Inspection> findAllByOrderByCreatedAtDesc(Pageable pageable);
}
