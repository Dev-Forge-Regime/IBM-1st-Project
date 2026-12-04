package org.myweb.uniplace.domain.ai.application.usecase;

import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.myweb.uniplace.domain.ai.application.gateway.AiGateway;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayRequest;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayResponse;
import org.myweb.uniplace.domain.ai.domain.AiIntent;
import org.myweb.uniplace.domain.billing.repository.MonthlyChargeRepository;
import org.myweb.uniplace.domain.payment.api.dto.response.PaymentAmounts;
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
    private final MonthlyChargeRepository charges;

    public PaymentStatusUseCase(AiGateway aiGateway, PaymentRepository payments, MonthlyChargeRepository charges) {
        super(aiGateway);
        this.payments = payments;
        this.charges = charges;
    }

    @Override
    @Transactional(readOnly = true)
    public AiGatewayResponse execute(AiGatewayRequest request) {
        String userId = request.getUserId();
        if (userId == null || userId.isBlank()) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        Map<String, Object> slots = request.getSlots() == null ? Map.of() : request.getSlots();
        Integer paymentId = parsePaymentId(criterion(slots, "paymentId", "payment_id"));
        String status = criterion(slots, "paymentSt", "payment_st");
        YearMonth month = parseYearMonth(criterion(slots, "billingMonth", "billing_month", "month"));
        Payment payment = resolvePayment(userId, paymentId, status, month);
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
        facts.put("paymentAmounts", PaymentAmounts.from(payment));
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

    private String criterion(Map<String, Object> slots, String... keys) {
        String value = firstCriterion(slots, keys);
        if (value == null && slots.get("slots") instanceof Map<?, ?> nested) {
            value = firstCriterion(nested, keys);
        }
        return value;
    }

    private String firstCriterion(Map<?, ?> slots, String[] keys) {
        for (String key : keys) {
            if (slots.get(key) != null) {
                String value = slots.get(key).toString().strip();
                if (!value.isEmpty()) {
                    return value;
                }
            }
        }
        return null;
    }

    private Integer parsePaymentId(String text) {
        if (text == null) {
            return null;
        }
        try {
            int id = Integer.parseInt(text);
            if (id > 0) return id;
        } catch (NumberFormatException ignored) {
        }
        throw new BusinessException(ErrorCode.BAD_REQUEST);
    }

    private YearMonth parseYearMonth(String text) {
        if (text == null) {
            return null;
        }
        try {
            if (text.length() > 7) {
                return YearMonth.from(LocalDate.parse(text));
            }
            return YearMonth.parse(text);
        } catch (DateTimeParseException e) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
    }
}
