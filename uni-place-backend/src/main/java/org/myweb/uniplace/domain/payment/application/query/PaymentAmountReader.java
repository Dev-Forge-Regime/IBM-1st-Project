package org.myweb.uniplace.domain.payment.application.query;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.domain.payment.api.dto.response.PaymentAmounts;
import org.myweb.uniplace.domain.payment.domain.entity.Payment;
import org.myweb.uniplace.domain.payment.domain.entity.PaymentRefund;
import org.myweb.uniplace.domain.payment.repository.PaymentRefundRepository;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class PaymentAmountReader {
    private final PaymentRefundRepository refunds;

    public PaymentAmounts forPayment(Payment payment) {
        return forPayments(List.of(payment)).get(payment.getPaymentId());
    }

    public Map<Integer, PaymentAmounts> forPayments(List<Payment> payments) {
        if (payments.isEmpty()) {
            return Map.of();
        }
        var ids = payments.stream().map(Payment::getPaymentId).toList();
        Map<Integer, BigDecimal> confirmed = new HashMap<>();
        for (var total : refunds.findTotals(ids, PaymentRefund.RefundSt.done)) {
            confirmed.put(total.getPaymentId(), total.getAmount());
        }
        Map<Integer, PaymentAmounts> amounts = new HashMap<>();
        for (Payment payment : payments) {
            boolean unresolved = "cancelled".equalsIgnoreCase(payment.getPaymentSt())
                || "disputed".equalsIgnoreCase(payment.getPaymentSt());
            BigDecimal refunded = confirmed.getOrDefault(payment.getPaymentId(), unresolved ? null : BigDecimal.ZERO);
            amounts.put(payment.getPaymentId(), PaymentAmounts.from(payment, refunded));
        }
        return amounts;
    }
}
