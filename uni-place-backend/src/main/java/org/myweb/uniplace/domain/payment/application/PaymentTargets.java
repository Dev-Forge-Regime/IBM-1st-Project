package org.myweb.uniplace.domain.payment.application;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.domain.billing.domain.entity.MonthlyCharge;
import org.myweb.uniplace.domain.billing.repository.MonthlyChargeRepository;
import org.myweb.uniplace.domain.commerce.domain.entity.Order;
import org.myweb.uniplace.domain.commerce.domain.enums.OrderStatus;
import org.myweb.uniplace.domain.commerce.repository.OrderRepository;
import org.myweb.uniplace.domain.contract.domain.enums.ContractStatus;
import org.myweb.uniplace.domain.contract.repository.ContractRepository;
import org.myweb.uniplace.domain.payment.domain.entity.Payment;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
@RequiredArgsConstructor
public class PaymentTargets {
    static final String MONTHLY_BATCH_IDEMPOTENCY_PREFIX = "MCB:";
    private static final String TARGET_TYPE_MONTHLY_CHARGE = "monthly_charge";

    private final OrderRepository orders;
    private final MonthlyChargeRepository charges;
    private final ContractRepository contracts;

    Settlement lockForSettlement(Payment payment) {
        return lockTargets(payment, false);
    }

    Settlement lockForRecovery(Payment payment) {
        return lockTargets(payment, true);
    }

    void checkRentMonths(List<Integer> chargeIds) {
        if (charges.hasDuplicateRentMonth(chargeIds, MonthlyCharge.RENT_TYPES)) {
            throw new BusinessException(ErrorCode.BILLING_DUPLICATE_RENT);
        }
    }

    private Settlement lockTargets(Payment payment, boolean providerConfirmed) {
        if (payment.getTargetId() == null || payment.getTotalPrice() == null) {
            throw new BusinessException(ErrorCode.PAYMENT_INVALID_TARGET);
        }
        if ("order".equals(payment.getTargetType())) {
            var order = orders.findForPaymentUpdate(payment.getTargetId())
                .orElseThrow(() -> new BusinessException(ErrorCode.ORDER_NOT_FOUND));
            if (order.getOrderSt() != OrderStatus.ordered
                && !(order.getOrderSt() == OrderStatus.paid && Objects.equals(payment.getPaymentId(), order.getPaymentId()))) {
                throw new BusinessException(ErrorCode.PAYMENT_ALREADY_PAID);
            }
            if (!Objects.equals(payment.getUserId(), order.getUser().getUserId())
                || order.getTotalPrice() == null || order.getTotalPrice().compareTo(payment.getTotalPrice()) != 0) {
                throw new BusinessException(ErrorCode.PAYMENT_INVALID_TARGET);
            }
            if (order.getPaymentId() != null && !Objects.equals(payment.getPaymentId(), order.getPaymentId())) {
                throw new BusinessException(ErrorCode.PAYMENT_ALREADY_PAID);
            }
            return new Settlement(order, List.of());
        }

        if (!TARGET_TYPE_MONTHLY_CHARGE.equals(payment.getTargetType())) {
            throw new BusinessException(ErrorCode.PAYMENT_INVALID_TARGET);
        }
        List<Integer> ids = monthlyChargeIds(payment);
        if (ids.isEmpty()) {
            throw new BusinessException(ErrorCode.PAYMENT_INVALID_TARGET);
        }

        List<MonthlyCharge> targets = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (Integer id : ids.stream().sorted().toList()) {
            var charge = charges.findForPaymentUpdate(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.BILLING_CHARGE_NOT_FOUND));
            validateContract(charge.getContractId(), payment.getUserId());
            boolean samePayment = Objects.equals(payment.getPaymentId(), charge.getPaymentId());
            if (charge.getPaymentId() != null && !samePayment) {
                throw new BusinessException(ErrorCode.BILLING_CHARGE_ALREADY_PAID);
            }
            boolean unpaid = MonthlyCharge.ST_UNPAID.equalsIgnoreCase(charge.getChargeSt())
                || (providerConfirmed && MonthlyCharge.ST_OVERDUE.equalsIgnoreCase(charge.getChargeSt()));
            if (!unpaid && !(samePayment && MonthlyCharge.ST_PAID.equalsIgnoreCase(charge.getChargeSt()))) {
                throw new BusinessException(ErrorCode.BILLING_CHARGE_ALREADY_PAID);
            }
            if (charge.getPrice() == null) {
                throw new BusinessException(ErrorCode.PAYMENT_INVALID_TARGET);
            }
            total = total.add(charge.getPrice());
            targets.add(charge);
        }
        if (payment.getTotalPrice().compareTo(total) != 0) {
            throw new BusinessException(ErrorCode.PAYMENT_INVALID_TARGET);
        }
        // Provider-confirmed money must still be reconciled, even for legacy duplicate charges.
        if (!providerConfirmed) checkRentMonths(ids);
        return new Settlement(null, targets);
    }

    private void validateContract(Integer contractId, String userId) {
        var contract = contracts.findById(contractId)
            .orElseThrow(() -> new BusinessException(ErrorCode.CONTRACT_NOT_FOUND));
        if (contract.getUser() == null || !Objects.equals(userId, contract.getUser().getUserId())) {
            throw new BusinessException(ErrorCode.PAYMENT_ACCESS_DENIED);
        }
        ContractStatus status = contract.getContractSt();
        if (status == null || status == ContractStatus.requested || status == ContractStatus.cancelled) {
            throw new BusinessException(ErrorCode.PAYMENT_INVALID_TARGET);
        }
    }

    record Settlement(Order order, List<MonthlyCharge> charges) {
        void markPaid(Integer paymentId) {
            if (order != null) {
                order.completePayment(paymentId);
            }
            for (MonthlyCharge charge : charges) {
                charge.markPaid(paymentId);
            }
        }
    }

    public static List<Integer> monthlyChargeIds(Payment payment) {
        if (!TARGET_TYPE_MONTHLY_CHARGE.equals(payment.getTargetType()) || payment.getTargetId() == null) {
            return List.of();
        }
        if (!isMonthlyBatchPayment(payment)) return List.of(payment.getTargetId());
        List<Integer> ids = parseMonthlyBatchChargeIds(payment.getIdempotencyKey());
        return ids.contains(payment.getTargetId()) ? ids : List.of();
    }

    static boolean isMonthlyBatchPayment(Payment payment) {
        return payment != null
            && TARGET_TYPE_MONTHLY_CHARGE.equals(payment.getTargetType())
            && StringUtils.hasText(payment.getIdempotencyKey())
            && payment.getIdempotencyKey().startsWith(MONTHLY_BATCH_IDEMPOTENCY_PREFIX);
    }

    static List<Integer> parseMonthlyBatchChargeIds(String idempotencyKey) {
        if (!StringUtils.hasText(idempotencyKey) || !idempotencyKey.startsWith(MONTHLY_BATCH_IDEMPOTENCY_PREFIX)) {
            return List.of();
        }
        String raw = idempotencyKey.substring(MONTHLY_BATCH_IDEMPOTENCY_PREFIX.length());
        int providerSep = raw.indexOf(':');
        if (providerSep >= 0) {
            raw = raw.substring(providerSep + 1);
        }
        if (!StringUtils.hasText(raw)) return List.of();

        LinkedHashSet<Integer> out = new LinkedHashSet<>();
        for (String token : raw.split(",")) {
            String t = token.trim();
            if (t.isEmpty()) continue;
            try {
                int id = Integer.parseInt(t);
                if (id > 0) out.add(id);
            } catch (NumberFormatException ignored) {
                return List.of();
            }
        }
        return new ArrayList<>(out);
    }

}
