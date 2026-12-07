package org.myweb.uniplace.domain.billing.repository;

import org.myweb.uniplace.domain.billing.domain.entity.MonthlyCharge;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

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

    @Query("""
        select charge.chargeSt from MonthlyCharge charge
        join Contract lease on lease.contractId = charge.contractId
        where charge.chargeId = :chargeId and lease.user.userId = :userId
        """)
    Optional<String> findOwnedChargeStatus(@Param("chargeId") Integer chargeId, @Param("userId") String userId);
}
