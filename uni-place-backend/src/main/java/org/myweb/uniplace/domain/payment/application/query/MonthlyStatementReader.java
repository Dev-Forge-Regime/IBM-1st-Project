package org.myweb.uniplace.domain.payment.application.query;

import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.domain.payment.api.dto.response.MyPaymentPage.MonthlyTotal;
import org.myweb.uniplace.domain.payment.api.dto.response.PaymentAmounts;
import org.myweb.uniplace.domain.payment.repository.PaymentRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class MonthlyStatementReader {
    private static final int MAX_PAYMENTS = 2_000;
    private final PaymentRepository payments;
    private final PaymentAmountReader amounts;

    public record Row(int paymentId, String targetType, String paymentSt, LocalDateTime paidAt,
                      LocalDateTime createdAt, PaymentAmounts paymentAmounts, String netPaid) {}

    public record Statement(List<Row> payments, List<MonthlyTotal> totals) {}

    // Keep the rows and totals on one snapshot. Release it before the document upload calls Spring back.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Statement read(String owner, YearMonth month, String targetType) {
        var from = month.atDay(1).atStartOfDay();
        var until = from.plusMonths(1);
        var page = payments.findOwnedHistory(owner, null, targetType, from, until, PageRequest.of(0, MAX_PAYMENTS));
        if (page.isEmpty()) throw new BusinessException(ErrorCode.PAYMENT_NOT_FOUND);
        if (page.hasNext()) throw new BusinessException(ErrorCode.PAYMENT_STATEMENT_TOO_LARGE);

        var confirmed = amounts.forPayments(page.getContent());
        var rows = page.stream().map(payment -> {
            var facts = confirmed.get(payment.getPaymentId());
            return new Row(payment.getPaymentId(), payment.getTargetType(), payment.getPaymentSt(),
                    payment.getPaidAt(), payment.getCreatedAt(), facts, facts.netPaid());
        }).toList();
        var totals = payments.sumOwnedMonth(owner, targetType, from, until).stream().map(MonthlyTotal::from).toList();
        return new Statement(rows, totals);
    }
}
