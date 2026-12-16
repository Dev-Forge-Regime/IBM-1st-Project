package org.myweb.uniplace.domain.contract.domain;

import java.time.LocalDate;
import java.time.YearMonth;

public final class RentDueDates {
    private RentDueDates() {}

    public static LocalDate forMonth(YearMonth month, Integer paymentDay) {
        if (paymentDay == null || paymentDay < 1 || paymentDay > 31) return null;
        return month.atDay(Math.min(paymentDay, month.lengthOfMonth()));
    }

    public static boolean hasPaymentDate(LocalDate start, LocalDate end, Integer paymentDay) {
        YearMonth month = YearMonth.from(start);
        LocalDate first = forMonth(month, paymentDay);
        if (first == null) return false;
        if (first.isBefore(start)) first = forMonth(month.plusMonths(1), paymentDay);
        return !first.isAfter(end);
    }
}
