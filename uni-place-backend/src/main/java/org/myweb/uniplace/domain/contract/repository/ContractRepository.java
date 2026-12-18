package org.myweb.uniplace.domain.contract.repository;

import jakarta.persistence.LockModeType;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Collection;
import java.util.Optional;

import org.myweb.uniplace.domain.contract.domain.entity.Contract;
import org.myweb.uniplace.domain.contract.domain.enums.ContractStatus;
import org.myweb.uniplace.domain.user.domain.enums.UserRole;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface ContractRepository extends JpaRepository<Contract, Integer> {

    boolean existsByContractIdAndUser_UserId(Integer contractId, String userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from Contract c where c.contractId = :id")
    Optional<Contract> lockForBilling(@Param("id") Integer id);

    @Query("""
        select c.contractId from Contract c
        where c.contractId > :after and c.contractSt in :statuses and c.rentType = :type
          and :due between c.contractStart and c.contractEnd and c.rentPrice > 0
          and c.paymentDay between :firstDay and :lastDay
          and not exists (select 1 from MonthlyCharge ch where ch.contractId = c.contractId
                          and lower(trim(ch.chargeType)) in :chargeTypes and ch.billingDt = :month)
        order by c.contractId
        """)
    java.util.List<Integer> findMissingRentInvoices(
            @Param("after") int after, @Param("statuses") Collection<ContractStatus> statuses,
            @Param("type") Contract.RentType type, @Param("due") LocalDate due,
            @Param("firstDay") int firstDay, @Param("lastDay") int lastDay,
            @Param("month") String month, @Param("chargeTypes") Collection<String> chargeTypes, Pageable page);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Contract> findByContractIdAndUser_UserId(Integer contractId, String userId);

    java.util.List<Contract> findTop30ByUser_UserIdOrderByCreatedAtDescContractIdDesc(String userId);

    @Query("""
        select c
          from Contract c
         where c.user.userId = :userId
         order by c.createdAt desc
    """)
    java.util.List<Contract> findMyContracts(@Param("userId") String userId);

    @Query("""
        select c
          from Contract c
          join fetch c.room r
          join fetch r.building b
         where c.user.userId = :userId
           and c.contractSt = :status
           and c.contractStart <= :onDate
           and c.contractEnd >= :onDate
         order by c.contractStart desc, c.contractId desc
    """)
    java.util.List<Contract> findActiveContractsWithRoomAndBuilding(
            @Param("userId") String userId,
            @Param("status") ContractStatus status,
            @Param("onDate") LocalDate onDate
    );

    @Query("""
        select count(c) > 0
          from Contract c
         where c.room.roomId = :roomId
           and c.contractSt in :statuses
           and c.contractStart <= :endDt
           and c.contractEnd >= :startDt
    """)
    boolean existsOverlappedContract(
            @Param("roomId") Integer roomId,
            @Param("startDt") LocalDate startDt,
            @Param("endDt") LocalDate endDt,
            @Param("statuses") Collection<ContractStatus> statuses
    );

    default boolean existsOverlappedContract(
            Integer roomId,
            LocalDate startDt,
            LocalDate endDt,
            ContractStatus status1,
            ContractStatus status2
    ) {
        return existsOverlappedContract(roomId, startDt, endDt, Arrays.asList(status1, status2));
    }

    @Query("""
        select count(c) > 0
          from Contract c
         where c.user.userId = :userId
           and c.contractSt in :statuses
           and c.contractStart <= :endDt
           and c.contractEnd >= :startDt
    """)
    boolean existsOverlappedContractByUser(
            @Param("userId") String userId,
            @Param("startDt") LocalDate startDt,
            @Param("endDt") LocalDate endDt,
            @Param("statuses") Collection<ContractStatus> statuses
    );

    default boolean existsOverlappedContractByUser(
            String userId,
            LocalDate startDt,
            LocalDate endDt,
            ContractStatus status1,
            ContractStatus status2
    ) {
        return existsOverlappedContractByUser(userId, startDt, endDt, Arrays.asList(status1, status2));
    }

    // 추가: room + building fetch join (계약서 이미지 생성 시 LAZY 로딩 문제 방지)
    @Query("""
        select c
          from Contract c
          join fetch c.room r
          join fetch r.building b
         where c.contractId = :contractId
    """)
    Optional<Contract> findWithRoomAndBuilding(@Param("contractId") Integer contractId);

    // Compare the two separately mapped enums in the database before counting or paging.
    @EntityGraph(attributePaths = {"room.building", "user"})
    @Query("""
        select c
          from Contract c
          join c.room r
          join r.building b
          join c.user u
         where
               (:status is null or c.contractSt = :status)
           and (:contractId is null or c.contractId = :contractId)
           and (:mismatchOnly = false or cast(c.rentType as string) <> cast(r.rentType as string))
           and (:buildingId is null or b.buildingId = :buildingId)
           and (:roomNo is null or r.roomNo = :roomNo)
           and (:startFrom is null or c.contractStart >= :startFrom)
           and (:endTo is null or c.contractEnd <= :endTo)
           and (
                 :keyword is null or :keyword = ''
                 or lower(b.buildingNm) like lower(concat('%', :keyword, '%'))
                 or lower(c.lessorNm) like lower(concat('%', :keyword, '%'))
                 or lower(u.userId) like lower(concat('%', :keyword, '%'))
               )
    """)
    Page<Contract> searchAdminPage(
            @Param("keyword") String keyword,
            @Param("contractId") Integer contractId,
            @Param("mismatchOnly") boolean mismatchOnly,
            @Param("status") ContractStatus status,
            @Param("buildingId") Integer buildingId,
            @Param("roomNo") Integer roomNo,
            @Param("startFrom") LocalDate startFrom,
            @Param("endTo") LocalDate endTo,
            Pageable pageable
    );
    
    /** A missing building selects the most recently started eligible contract. */
    default Optional<Contract> findSpaceBookingContract(String userId, Integer buildingId, LocalDate bookingDate) {
        return findActiveContractsWithRoomAndBuilding(userId, ContractStatus.active, bookingDate).stream()
                .filter(contract -> contract.getUser().canLogin() && contract.getUser().getUserRole() == UserRole.tenant)
                .filter(contract -> buildingId == null || buildingId.equals(contract.getRoom().getBuilding().getBuildingId()))
                .findFirst();
    }

    @Query("""
        select c
          from Contract c
          join fetch c.user u
          join fetch c.room r
          join fetch r.building b
         where c.contractSt = :status
           and c.contractStart <= :today
           and c.contractEnd >= :today
    """)
    java.util.List<Contract> findForAutoActivate(
            @Param("status") ContractStatus status,
            @Param("today") LocalDate today
    );

    @Query("""
        select c
          from Contract c
          join fetch c.user u
          join fetch c.room r
          join fetch r.building b
         where c.contractSt = :status
           and c.contractEnd < :today
    """)
    java.util.List<Contract> findForAutoEnd(
            @Param("status") ContractStatus status,
            @Param("today") LocalDate today
    );

    boolean existsByUser_UserIdAndContractSt(String userId, ContractStatus status);

    boolean existsByRoom_RoomIdAndContractSt(Integer roomId, ContractStatus status);

    /** 특정 방에 대해 active 또는 ended 계약 이력이 있는지 확인 (리뷰 작성 권한 체크용) */
    @Query("""
        select count(c) > 0
          from Contract c
         where c.user.userId = :userId
           and c.room.roomId = :roomId
           and c.contractStart <= :onDate
           and c.contractSt in :statuses
    """)
    boolean hasStartedContract(
            @Param("userId") String userId,
            @Param("roomId") Integer roomId,
            @Param("onDate") LocalDate onDate,
            @Param("statuses") Collection<ContractStatus> statuses
    );
}
