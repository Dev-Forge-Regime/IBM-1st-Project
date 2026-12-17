package org.myweb.uniplace.domain.billing.application;

import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.domain.billing.api.dto.request.MonthlyChargeCreateRequest;
import org.myweb.uniplace.domain.billing.api.dto.response.MonthlyChargeDetailResponse;
import org.myweb.uniplace.domain.billing.api.dto.response.MonthlyChargeResponse;
import org.myweb.uniplace.domain.billing.domain.entity.MonthlyCharge;
import org.myweb.uniplace.domain.billing.repository.MonthlyChargeRepository;
import org.myweb.uniplace.domain.contract.domain.entity.Contract;
import org.myweb.uniplace.domain.contract.repository.ContractRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Transactional(isolation = Isolation.READ_COMMITTED)
public class MonthlyChargeServiceImpl implements MonthlyChargeService {
    private static final BigDecimal MAX_CHARGE = new BigDecimal("999999999999");

    private final MonthlyChargeRepository monthlyChargeRepository;
    private final ContractRepository contractRepository;

    @Override
    public MonthlyChargeResponse create(MonthlyChargeCreateRequest request) {
        if (request == null
                || request.getContractId() == null || request.getContractId() <= 0
                || request.getPaymentId() != null
                || (request.getChargeSt() != null && !MonthlyCharge.ST_UNPAID.equals(request.getChargeSt()))
                || request.getPrice() == null || request.getPrice().signum() < 0
                || request.getPrice().compareTo(MAX_CHARGE) > 0 || request.getPrice().stripTrailingZeros().scale() > 0
                || request.getChargeType() == null || request.getChargeType().isBlank()
                || request.getBillingDt() == null || !request.getBillingDt().matches("[1-9][0-9]{3}-(0[1-9]|1[0-2])")) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
        String type = request.getChargeType().strip().toLowerCase(Locale.ROOT);
        if (type.length() > 30) throw new BusinessException(ErrorCode.BAD_REQUEST);
        if ("monthly_rent".equals(type) || "charge".equals(type)) type = "rent";
        Contract contract = contractRepository.lockForBilling(request.getContractId())
                .orElseThrow(() -> new BusinessException(ErrorCode.BAD_REQUEST));
        if ("rent".equals(type) && (!RentSchedule.canBill(contract, YearMonth.parse(request.getBillingDt()))
                || (contract.getRentPrice().signum() == 0 && request.getPrice().signum() > 0))) {
            throw new BusinessException(ErrorCode.BILLING_INVALID_RENT);
        }
        if (monthlyChargeRepository.existsByContractIdAndBillingDtAndChargeType(
                request.getContractId(), request.getBillingDt(), type)) {
            throw new BusinessException(ErrorCode.BILLING_CHARGE_EXISTS);
        }

        MonthlyCharge charge = MonthlyCharge.builder()
                .contractId(request.getContractId())
                .chargeType(type)
                .billingDt(request.getBillingDt())
                .price(request.getPrice().setScale(0))
                .build();

        return new MonthlyChargeResponse(monthlyChargeRepository.save(charge), contract.getPaymentDay());
    }

    @Override
    public List<MonthlyChargeResponse> getByContract(String userId, Integer contractId) {
        if (userId == null || userId.isBlank() || contractId == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
        // The reminder job, manual creation and the first visit all lock the parent before checking for gaps.
        Contract contract = contractRepository.findByContractIdAndUser_UserId(contractId, userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.PAYMENT_ACCESS_DENIED));
        var charges = new ArrayList<>(monthlyChargeRepository.findByContractIdOrderByBillingDtDesc(contractId));
        ensureMonthlyRentCharges(contract, charges);
        return charges.stream()
                .sorted(Comparator.comparing(MonthlyCharge::getBillingDt).reversed())
                .map(charge -> new MonthlyChargeResponse(charge, contract.getPaymentDay()))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public MonthlyChargeDetailResponse getDetail(String userId, Integer chargeId) {
        var row = monthlyChargeRepository.findDetails(chargeId)
                .orElseThrow(() -> new BusinessException(ErrorCode.BILLING_CHARGE_NOT_FOUND));
        if (userId == null || userId.isBlank() || !contractRepository.existsByContractIdAndUser_UserId(
                row.getCharge().getContractId(), userId)) {
            throw new BusinessException(ErrorCode.PAYMENT_ACCESS_DENIED);
        }
        return new MonthlyChargeDetailResponse(row.getCharge(), row.getPaymentDay());
    }

    private void ensureMonthlyRentCharges(Contract contract, List<MonthlyCharge> charges) {
        var start = contract.getContractStart();
        var end = contract.getContractEnd();
        if (start == null || end == null || start.isAfter(end)) return;

        var existing = charges.stream().filter(c -> "rent".equalsIgnoreCase(c.getChargeType()))
                .map(MonthlyCharge::getBillingDt).collect(Collectors.toSet());
        YearMonth last = YearMonth.from(end);
        for (YearMonth month = YearMonth.from(start); !month.isAfter(last); month = month.plusMonths(1)) {
            if (existing.contains(month.toString())) continue;
            var invoice = RentSchedule.invoiceFor(contract, month);
            if (invoice != null) charges.add(monthlyChargeRepository.save(invoice));
        }
    }
}
