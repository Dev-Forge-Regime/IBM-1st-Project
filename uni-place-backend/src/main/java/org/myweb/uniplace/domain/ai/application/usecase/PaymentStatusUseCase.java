package org.myweb.uniplace.domain.ai.application.usecase;

import java.time.Instant;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.myweb.uniplace.domain.ai.application.gateway.AiGateway;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayRequest;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayResponse;
import org.myweb.uniplace.domain.ai.domain.AiIntent;
import org.myweb.uniplace.domain.billing.repository.MonthlyChargeRepository;
import org.myweb.uniplace.domain.payment.application.query.PaymentAmountReader;
import org.myweb.uniplace.domain.payment.domain.entity.Payment;
import org.myweb.uniplace.domain.payment.repository.PaymentRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class PaymentStatusUseCase extends AbstractForwardUseCase {

    private final PaymentRepository payments;
    private final PaymentAmountReader amountReader;
    private final MonthlyChargeRepository charges;

    public PaymentStatusUseCase(AiGateway aiGateway, PaymentRepository payments, MonthlyChargeRepository charges,
                                  PaymentAmountReader amountReader) {
        super(aiGateway);
        this.payments = payments;
        this.amountReader = amountReader;
        this.charges = charges;
    }

    @Override
    @Transactional(readOnly = true)
    public AiGatewayResponse execute(AiGatewayRequest request) {
        String userId = request.getUserId();
        if (userId == null || userId.isBlank()) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        var selection = PaymentReportSelection.from(request.getSlots());
        String status = PaymentReportSelection.criterion(request.getSlots(), "paymentSt", "payment_st");
        Payment payment = resolvePayment(userId, selection.id(), status, selection.month());
        if (payment == null) {
            throw new BusinessException(ErrorCode.PAYMENT_NOT_FOUND);
        }

        YearMonth transactionMonth = transactionMonth(payment);
        Map<String, Object> facts = new HashMap<>();
        facts.put("paymentId", payment.getPaymentId());
        facts.put("paymentSt", payment.getPaymentSt());
        facts.put("billingMonth", transactionMonth != null ? transactionMonth.toString() : null);
        facts.put("chargeStatus", chargeStatus(payment, userId));
        facts.put("paidAt", payment.getPaidAt() != null ? payment.getPaidAt().toString() : null);
        facts.put("totalPrice", payment.getTotalPrice());
        facts.put("paymentAmounts", amountReader.forPayment(payment));
        facts.put("paymentSource", Map.of("source", "payment", "as_of", Instant.now().toString()));

        return super.execute(AiGatewayRequest.builder()
            .intent(getIntent())
            .userId(userId)
            .slots(facts)
            .build());
    }

    @Override
    protected AiIntent getIntent() {
        return AiIntent.PAYMENT_STATUS_SUMMARY;
    }

    private Payment resolvePayment(String userId, Integer paymentId, String status, YearMonth month) {
        if (paymentId != null) {
            return payments.findByPaymentIdAndUserId(paymentId, userId)
                .filter(payment -> status == null || status.equalsIgnoreCase(payment.getPaymentSt()))
                .filter(payment -> month == null || month.equals(transactionMonth(payment)))
                .orElse(null);
        }
        String filter = status != null ? status.toLowerCase(Locale.ROOT) : "paid";
        return payments.findOwnedHistory(userId, filter, null,
                month != null ? month.atDay(1).atStartOfDay() : null,
                month != null ? month.plusMonths(1).atDay(1).atStartOfDay() : null,
                PageRequest.of(0, 1))
            .stream().findFirst().orElse(null);
    }

    private YearMonth transactionMonth(Payment payment) {
        var time = payment.getPaidAt() != null ? payment.getPaidAt() : payment.getCreatedAt();
        return time != null ? YearMonth.from(time) : null;
    }

    private String chargeStatus(Payment payment, String userId) {
        if ("monthly_charge".equals(payment.getTargetType()) && payment.getTargetId() != null) {
            return charges.findOwnedChargeStatus(payment.getTargetId(), userId).orElse("UNKNOWN");
        }
        return "UNKNOWN";
    }
}
