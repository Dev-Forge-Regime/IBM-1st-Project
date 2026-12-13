package org.myweb.uniplace.domain.billing.repository;

import jakarta.persistence.LockModeType;
import org.myweb.uniplace.domain.billing.domain.entity.MonthlyCharge;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

public interface MonthlyChargeRepository extends JpaRepository<MonthlyCharge, Integer> {

    List<MonthlyCharge> findByContractIdOrderByBillingDtDesc(Integer contractId);

    Optional<MonthlyCharge> findByContractIdAndBillingDtAndChargeType(
            Integer contractId,
            String billingDt,
            String chargeType
    );

    List<MonthlyCharge> findByChargeSt(String chargeSt);

    @Transactional
    @Modifying
    @Query("""
        update MonthlyCharge c set c.chargeSt = 'overdue'
        where c.chargeId = :id and c.chargeSt = 'unpaid' and c.paymentId is null
        """)
    int markOverdueIfUnpaid(@Param("id") Integer id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    List<MonthlyCharge> findByPaymentIdOrderByChargeIdAsc(Integer paymentId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from MonthlyCharge c where c.chargeId = :id")
    Optional<MonthlyCharge> findForPaymentUpdate(@Param("id") Integer id);

    @Query("""
        select charge.chargeSt from MonthlyCharge charge
        join Contract lease on lease.contractId = charge.contractId
        where charge.chargeId = :chargeId and lease.user.userId = :userId
        """)
    Optional<String> findOwnedChargeStatus(@Param("chargeId") Integer chargeId, @Param("userId") String userId);
}
