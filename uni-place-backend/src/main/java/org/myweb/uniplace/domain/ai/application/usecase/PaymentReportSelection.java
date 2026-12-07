package org.myweb.uniplace.domain.ai.application.usecase;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.Map;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;

record PaymentReportSelection(Integer id, YearMonth month) {

    static PaymentReportSelection from(Map<String, Object> slots) {
        return new PaymentReportSelection(
            paymentId(criterion(slots, "paymentId", "payment_id")),
            billingMonth(criterion(slots, "billingMonth", "billing_month", "month"))
        );
    }

    static String criterion(Map<String, Object> slots, String... keys) {
        if (slots == null) return null;
        String value = firstValue(slots, keys);
        if (value == null && slots.get("slots") instanceof Map<?, ?> nested) {
            value = firstValue(nested, keys);
        }
        return value;
    }

    private static String firstValue(Map<?, ?> slots, String[] keys) {
        for (String key : keys) {
            if (slots.get(key) != null) {
                String value = slots.get(key).toString().strip();
                if (!value.isEmpty()) return value;
            }
        }
        return null;
    }

    private static Integer paymentId(String value) {
        if (value == null) return null;
        try {
            int id = Integer.parseInt(value);
            if (id > 0) return id;
        } catch (NumberFormatException ignored) {
        }
        throw new BusinessException(ErrorCode.BAD_REQUEST);
    }

    private static YearMonth billingMonth(String value) {
        if (value == null) return null;
        try {
            return value.length() == 7 ? YearMonth.parse(value) : YearMonth.from(LocalDate.parse(value));
        } catch (DateTimeParseException e) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
    }
}
