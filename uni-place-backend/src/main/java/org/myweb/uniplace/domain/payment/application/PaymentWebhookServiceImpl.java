package org.myweb.uniplace.domain.payment.application;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.domain.payment.api.dto.request.PaymentApproveRequest;
import org.myweb.uniplace.domain.payment.domain.entity.Payment;
import org.myweb.uniplace.domain.payment.domain.entity.PaymentIntent;
import org.myweb.uniplace.domain.payment.domain.entity.PaymentIntentStatus;
import org.myweb.uniplace.domain.payment.repository.PaymentIntentRepository;
import org.myweb.uniplace.domain.payment.repository.PaymentRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(isolation = Isolation.READ_COMMITTED)
public class PaymentWebhookServiceImpl implements PaymentWebhookService {

    private final PaymentRepository paymentRepository;
    private final PaymentIntentRepository paymentIntentRepository;
    private final PaymentReconcileService paymentReconcileService;
    private final PaymentService paymentService;
    private final ObjectMapper objectMapper;

    @Override
    public void handleKakaoWebhook(String payload) {
        JsonNode root = readJson(payload);
        if (root == null) {
            return;
        }

        JsonNode data = root.path("data").isMissingNode() ? root : root.path("data");
        String merchantUid = firstText(data, "partner_order_id", "orderId", "merchant_uid");
        String providerRefId = firstText(data, "tid", "transaction_id", "providerRefId");
        ingestWebhook("KAKAO", root, payload, merchantUid, providerRefId, false);
    }

    @Override
    public void handleTossWebhook(String payload) {
        JsonNode root = readJson(payload);
        if (root == null) {
            return;
        }

        JsonNode data = root.path("data").isMissingNode() ? root : root.path("data");
        String status = firstText(data, "status");
        String merchantUid = firstText(data, "orderNo", "orderId", "order_id", "merchantUid");
        String providerRefId = firstText(data, "payToken", "checkoutPaymentId", "checkout_payment_id", "providerRefId", "paymentKey");
        ingestWebhook("TOSS", root, payload, merchantUid, providerRefId, "PAY_COMPLETE".equalsIgnoreCase(status));
    }

    private void ingestWebhook(String provider, JsonNode event, String payload, String merchantUid,
                               String providerRefId, boolean autoApprove) {
        Payment payment = findPayment(provider, merchantUid, providerRefId);
        if (payment == null) {
            return;
        }

        PaymentIntent latest = paymentIntentRepository.findTopByPaymentIdOrderByPaymentIntentIdDesc(payment.getPaymentId())
            .orElse(null);
        PaymentIntent intent = resolveIntent(payment.getPaymentId(), provider, providerRefId, latest);
        if (event.equals(readJson(intent.getReturnedParamsJson()))) {
            return;
        }

        if (autoApprove && intent == latest && payment.isAwaitingApproval() && payment.getMerchantUid().equals(merchantUid)) {
            PaymentApproveRequest request = new PaymentApproveRequest();
            request.setPaymentId(payment.getPaymentId());
            request.setMerchantUid(merchantUid);
            request.setPayToken(blankToNull(providerRefId));
            paymentService.approveFromCallback(request);
        }

        intent.markReturned(payload);
        paymentIntentRepository.save(intent);
        paymentReconcileService.triggerFromWebhook(payment.getPaymentId());
    }

    private PaymentIntent resolveIntent(Integer paymentId, String provider, String providerRefId, PaymentIntent latest) {
        if (latest != null && (!hasText(providerRefId) || providerRefId.equals(latest.getProviderRefId()))) {
            return latest;
        }
        if (hasText(providerRefId)) {
            PaymentIntent existing = paymentIntentRepository
                .findByPaymentIdAndProviderRefId(paymentId, providerRefId)
                .orElse(null);
            if (existing != null) {
                return existing;
            }
        }

        return PaymentIntent.builder()
            .paymentId(paymentId)
            .provider(provider)
            .intentSt(PaymentIntentStatus.RETURNED)
            .providerRefId(blankToNull(providerRefId))
            .returnedParamsJson(null)
            .build();
    }

    private Payment findPayment(String provider, String merchantUid, String providerRefId) {
        if (hasText(merchantUid)) {
            return paymentRepository.findByMerchantUidAndProvider(merchantUid, provider).orElse(null);
        }
        if (!hasText(providerRefId)) {
            return null;
        }
        return paymentIntentRepository.findPaymentIdByProviderReference(provider, providerRefId)
            .flatMap(paymentRepository::findForUpdateById)
            .filter(payment -> provider.equalsIgnoreCase(payment.getProvider()))
            .orElse(null);
    }

    private JsonNode readJson(String payload) {
        if (!hasText(payload)) {
            return null;
        }
        try {
            return objectMapper.readTree(payload);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String firstText(JsonNode node, String... fields) {
        for (String field : fields) {
            JsonNode value = node.path(field);
            if (!value.isMissingNode() && !value.isNull() && value.isValueNode()) {
                String text = value.asText();
                if (hasText(text)) {
                    return text;
                }
            }
        }
        return null;
    }

    private static String blankToNull(String value) {
        return hasText(value) ? value : null;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

}
