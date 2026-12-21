package org.myweb.uniplace.domain.payment.api.dto.response;

import java.util.List;
import org.myweb.uniplace.domain.payment.repository.PaymentRepository;
import org.springframework.data.domain.Page;

/** Keeps the existing one-based page fields. Totals cover the selected month across all pages. */
public record MyPaymentPage(List<MyPaymentResponse> content, int page, int size, long totalElements,
                            int totalPages, List<MonthlyTotal> monthlyTotals) {
    public record MonthlyTotal(String currency, String captured, String refunded, String netPaid, long unresolvedCount) {
        public static MonthlyTotal from(PaymentRepository.CurrencyTotal row) {
            return new MonthlyTotal(row.getCurrency(), PaymentAmounts.decimalText(row.getCaptured()),
                    PaymentAmounts.decimalText(row.getRefunded()),
                    PaymentAmounts.afterRefund(row.getCaptured(), row.getRefunded()), row.getUnresolvedCount());
        }
    }

    public static MyPaymentPage of(Page<MyPaymentResponse> result, List<PaymentRepository.CurrencyTotal> totals) {
        return new MyPaymentPage(result.getContent(), result.getNumber() + 1, result.getSize(),
                result.getTotalElements(), result.getTotalPages(),
                totals == null ? null : totals.stream().map(MonthlyTotal::from).toList());
    }
}
