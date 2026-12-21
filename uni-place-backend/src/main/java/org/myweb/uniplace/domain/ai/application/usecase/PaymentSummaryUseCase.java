package org.myweb.uniplace.domain.ai.application.usecase;

import java.time.Instant;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Map;
import org.myweb.uniplace.domain.ai.application.gateway.AiGateway;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayRequest;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayResponse;
import org.myweb.uniplace.domain.ai.domain.AiIntent;
import org.myweb.uniplace.domain.payment.application.query.PaymentAmountReader;
import org.myweb.uniplace.domain.payment.domain.entity.Payment;
import org.myweb.uniplace.domain.payment.repository.PaymentRepository;
import org.myweb.uniplace.domain.payment.repository.ServiceGoodsRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class PaymentSummaryUseCase extends AbstractForwardUseCase {

    private final PaymentRepository payments;
    private final PaymentAmountReader amountReader;
    private final ServiceGoodsRepository serviceGoods;

    public PaymentSummaryUseCase(AiGateway aiGateway, PaymentRepository payments, ServiceGoodsRepository serviceGoods,
                                  PaymentAmountReader amountReader) {
        super(aiGateway);
        this.payments = payments;
        this.amountReader = amountReader;
        this.serviceGoods = serviceGoods;
    }

    @Override
    @Transactional(readOnly = true)
    public AiGatewayResponse execute(AiGatewayRequest request) {
        String userId = request.getUserId();
        if (userId == null || userId.isBlank()) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        var selection = PaymentReportSelection.from(request.getSlots());
        Payment payment = resolveTargetPayment(userId, selection);
        if (payment == null) {
            throw new BusinessException(ErrorCode.PAYMENT_NOT_FOUND);
        }

        var postedAt = payment.getPaidAt();
        var activityAt = postedAt != null ? postedAt : payment.getCreatedAt();
        Map<String, Object> facts = new HashMap<>();
        facts.put("payment_id", payment.getPaymentId());
        facts.put("total_price", payment.getTotalPrice());
        facts.put("paid_at", postedAt != null ? DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(postedAt) : null);
        facts.put("payment_st", payment.getPaymentSt());
        facts.put("target_type", payment.getTargetType());
        facts.put("month", activityAt != null ? YearMonth.from(activityAt).toString() : null);
        facts.put("payment_amounts", amountReader.forPayment(payment));
        facts.put("payment_source", Map.of("source", "payment", "as_of", Instant.now().toString()));
        serviceGoods.findById(payment.getServiceGoodsId())
            .ifPresent(goods -> facts.put("service_goods_nm", goods.getServiceGoodsNm()));

        return super.execute(AiGatewayRequest.builder()
            .intent(getIntent())
            .userId(userId)
            .slots(facts)
            .build());
    }

    @Override
    protected AiIntent getIntent() {
        return AiIntent.PAYMENT_SUMMARY_DOCUMENT;
    }

    private Payment resolveTargetPayment(String userId, PaymentReportSelection selection) {
        if (selection.id() != null) {
            return payments.findByPaymentIdAndUserId(selection.id(), userId).orElse(null);
        }
        var month = selection.month();
        return payments.findOwnedHistory(userId, null, null,
                month != null ? month.atDay(1).atStartOfDay() : null,
                month != null ? month.plusMonths(1).atDay(1).atStartOfDay() : null,
                PageRequest.of(0, 1))
            .stream().findFirst().orElse(null);
    }
}
