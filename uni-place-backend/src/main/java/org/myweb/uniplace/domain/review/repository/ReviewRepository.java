// 경로: org/myweb/uniplace/domain/review/repository/ReviewRepository.java
package org.myweb.uniplace.domain.review.repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import org.myweb.uniplace.domain.contract.domain.enums.ContractStatus;
import org.myweb.uniplace.domain.review.api.dto.response.ReviewRoomOption;

import org.myweb.uniplace.domain.review.domain.entity.Review;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface ReviewRepository extends JpaRepository<Review, Integer> {

    /** 방별 리뷰 목록 (최신순) */
    Page<Review> findByRoomIdOrderByReviewIdDesc(Integer roomId, Pageable pageable);

    /** 내 리뷰 목록 (최신순) */
    Page<Review> findByUserIdOrderByReviewIdDesc(String userId, Pageable pageable);

    /** 전체 리뷰 목록 (관리자, 최신순) */
    Page<Review> findAllByOrderByReviewIdDesc(Pageable pageable);

    /** 방별 평균 별점 */
    @Query("select coalesce(avg(r.rating), 0.0) from Review r where r.roomId = :roomId")
    double avgRatingByRoomId(@Param("roomId") Integer roomId);

    /** 방별 리뷰 수 */
    long countByRoomId(Integer roomId);

    // 계약 갱신이나 재입주 이력이 있어도 방마다 한 행만 반환한다.
    @Query("""
        select new org.myweb.uniplace.domain.review.api.dto.response.ReviewRoomOption(
            rm.roomId, b.buildingNm, rm.roomNo, review.reviewId)
          from Room rm
          join rm.building b
          left join Review review on review.roomId = rm.roomId and review.userId = :userId
         where rm.deleteYn = 'N' and b.deleteYn = 'N'
           and (:roomId is null or rm.roomId = :roomId)
           and exists (select 1 from Contract c
                        where c.user.userId = :userId
                          and c.room.roomId = rm.roomId
                          and c.contractStart <= :today
                          and c.contractSt in :statuses)
         order by b.buildingNm, rm.roomNo, rm.roomId
        """)
    List<ReviewRoomOption> findReviewRooms(@Param("userId") String userId, @Param("roomId") Integer roomId,
            @Param("today") LocalDate today, @Param("statuses") List<ContractStatus> statuses);

    /** 조회수 1 증가 */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update Review r set r.readCount = r.readCount + 1 where r.reviewId = :reviewId")
    void incrementReadCount(@Param("reviewId") int reviewId);

    @Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from Review r where r.reviewId = :id")
    Optional<Review> findForUpdate(@Param("id") int id);
}
