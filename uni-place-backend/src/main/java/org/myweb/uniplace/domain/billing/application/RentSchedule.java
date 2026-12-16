package org.myweb.uniplace.domain.billing.application;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Set;
import org.myweb.uniplace.domain.billing.domain.entity.MonthlyCharge;
import org.myweb.uniplace.domain.contract.domain.entity.Contract;
import org.myweb.uniplace.domain.contract.domain.enums.ContractStatus;

final class RentSchedule {
    static final Set<ContractStatus> BILLABLE = Set.of(ContractStatus.approved, ContractStatus.active);

    private RentSchedule() {}

    static boolean covers(Contract contract, LocalDate due) {
        return contract.getRentType() == Contract.RentType.monthly_rent && due != null
                && contract.getContractStart() != null && !due.isBefore(contract.getContractStart())
                && contract.getContractEnd() != null && !due.isAfter(contract.getContractEnd());
    }

    static MonthlyCharge invoiceFor(Contract contract, YearMonth month) {
        if (contract.getContractSt() == null || !BILLABLE.contains(contract.getContractSt())
                || contract.getRentPrice() == null || contract.getRentPrice().signum() <= 0) return null;
        var charge = MonthlyCharge.builder()
                .contractId(contract.getContractId())
                .chargeType("rent")
                .billingDt(month.toString())
                .price(contract.getRentPrice())
                .build();
        return covers(contract, charge.rentDueDate(contract.getPaymentDay())) ? charge : null;
    }
}
