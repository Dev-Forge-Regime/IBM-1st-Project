package org.myweb.uniplace.domain.payment.api.dto.response;

import java.math.BigDecimal;

import org.myweb.uniplace.domain.payment.domain.entity.Payment;

public record PaymentAmounts(String currency, String unit, String requested, String captured, String refunded) {

    public static PaymentAmounts from(Payment payment, BigDecimal confirmedRefund) {
        return new PaymentAmounts(payment.getCurrency(), "major",
                decimalText(payment.getTotalPrice()), decimalText(payment.getCapturedPrice()), decimalText(confirmedRefund));
    }

    public String netPaid() {
        if (captured == null || refunded == null) return null;
        return afterRefund(new BigDecimal(captured), new BigDecimal(refunded));
    }

    static String afterRefund(BigDecimal captured, BigDecimal refunded) {
        if (captured == null || refunded == null || refunded.signum() < 0 || refunded.compareTo(captured) > 0) {
            return null;
        }
        return decimalText(captured.subtract(refunded));
    }

    static String decimalText(BigDecimal amount) {
        return amount == null ? null : amount.toPlainString();
    }
}
