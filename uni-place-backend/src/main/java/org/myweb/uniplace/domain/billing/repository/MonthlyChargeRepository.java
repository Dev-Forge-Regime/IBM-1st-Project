package org.myweb.uniplace.domain.billing.repository;

import jakarta.persistence.LockModeType;
import org.myweb.uniplace.domain.billing.domain.entity.MonthlyCharge;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.Set;

public interface MonthlyChargeRepository extends JpaRepository<MonthlyCharge, Integer> {

    List<MonthlyCharge> findByContractIdOrderByBillingDtDesc(Integer contractId);

    default boolean existsForMonth(Integer contractId, String month, String type) {
        return existsForTypes(contractId, month, MonthlyCharge.isRentType(type) ? MonthlyCharge.RENT_TYPES : Set.of(type));
    }

    @Query("""
        select count(c) > 0 from MonthlyCharge c
        where c.contractId = :contractId and c.billingDt = :month and lower(trim(c.chargeType)) in :types
        """)
    boolean existsForTypes(@Param("contractId") Integer contractId, @Param("month") String month,
                           @Param("types") Set<String> types);

    @Query("""
        select count(c) > 0 from MonthlyCharge c
        where c.chargeId in :ids and lower(trim(c.chargeType)) in :types and exists (
            select 1 from MonthlyCharge other
            where other.contractId = c.contractId and other.billingDt = c.billingDt
              and lower(trim(other.chargeType)) in :types and other.chargeId <> c.chargeId
        )
        """)
    boolean hasDuplicateRentMonth(@Param("ids") List<Integer> ids, @Param("types") Set<String> types);

    interface BillingRow {
        MonthlyCharge getCharge();
        Integer getPaymentDay();
    }

    @Query("""
        select charge as charge, lease.paymentDay as paymentDay from MonthlyCharge charge
        join Contract lease on lease.contractId = charge.contractId
        where (:contractId is null or charge.contractId = :contractId)
        order by case when :contractId is not null then charge.billingDt end desc, charge.chargeId desc
        """)
    List<BillingRow> findAdminList(@Param("contractId") Integer contractId);

    @Query("""
        select charge as charge, lease.paymentDay as paymentDay from MonthlyCharge charge
        join Contract lease on lease.contractId = charge.contractId where charge.chargeId = :chargeId
        """)
    Optional<BillingRow> findDetails(@Param("chargeId") Integer chargeId);

    @Query("""
        select c.chargeId from MonthlyCharge c
        where c.chargeId > :after and lower(trim(c.chargeType)) in :types and c.chargeSt = 'unpaid'
          and c.paymentId is null and c.billingDt <= :through
        order by c.chargeId
        """)
    List<Integer> findNoticeCandidates(@Param("after") int after, @Param("through") String through,
                                       @Param("types") Set<String> types, Pageable page);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    List<MonthlyCharge> findByPaymentIdOrderByChargeIdAsc(Integer paymentId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from MonthlyCharge c where c.chargeId = :id")
    Optional<MonthlyCharge> findForPaymentUpdate(@Param("id") Integer id);

    @Query("""
        select charge as charge, lease.paymentDay as paymentDay from MonthlyCharge charge
        join Contract lease on lease.contractId = charge.contractId
        where charge.chargeId in :ids and lease.user.userId = :userId
        order by charge.billingDt, charge.chargeId
        """)
    List<BillingRow> findOwnedCharges(@Param("ids") List<Integer> ids, @Param("userId") String userId);
}
