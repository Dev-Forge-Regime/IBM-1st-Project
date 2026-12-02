package org.myweb.uniplace.domain.payment.api.dto.response;

import java.math.BigDecimal;

import org.myweb.uniplace.domain.payment.domain.entity.Payment;

public record PaymentAmounts(String currency, String unit, String requested, String captured) {

    public static PaymentAmounts from(Payment payment) {
        return new PaymentAmounts(payment.getCurrency(), "major",
                decimalText(payment.getTotalPrice()), decimalText(payment.getCapturedPrice()));
    }

    private static String decimalText(BigDecimal amount) {
        return amount == null ? null : amount.toPlainString();
    }
}
