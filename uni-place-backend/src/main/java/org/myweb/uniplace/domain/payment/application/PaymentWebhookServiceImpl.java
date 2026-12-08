package org.myweb.uniplace.domain.payment.application;

import jakarta.persistence.EntityManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.myweb.uniplace.domain.payment.api.dto.request.PaymentApproveRequest;
import org.myweb.uniplace.domain.payment.domain.entity.Payment;
import org.myweb.uniplace.domain.payment.domain.entity.PaymentIntent;
import org.myweb.uniplace.domain.payment.domain.entity.PaymentIntentStatus;
import org.myweb.uniplace.domain.payment.repository.PaymentIntentRepository;
import org.myweb.uniplace.domain.payment.repository.PaymentRepository;
import org.springframework.stereotype.Service;
import java.util.function.Supplier;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PaymentWebhookServiceImpl implements PaymentWebhookService {

    private final PaymentRepository paymentRepository;
    private final PaymentIntentRepository paymentIntentRepository;
    private final PaymentReconcileService paymentReconcileService;
    private final PaymentService paymentService;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactions;
    private final EntityManager entityManager;

    public PaymentWebhookServiceImpl(PaymentRepository paymentRepository, PaymentIntentRepository paymentIntentRepository,
                                     PaymentReconcileService paymentReconcileService, PaymentService paymentService,
                                     ObjectMapper objectMapper, PlatformTransactionManager manager, EntityManager entityManager) {
        this.paymentRepository = paymentRepository;
        this.paymentIntentRepository = paymentIntentRepository;
        this.paymentReconcileService = paymentReconcileService;
        this.paymentService = paymentService;
        this.objectMapper = objectMapper;
        this.entityManager = entityManager;
        this.transactions = new TransactionTemplate(manager);
        this.transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    private <T> T readCommitted(Supplier<T> phase) {
        return transactions.execute(status -> {
            entityManager.clear();
            return phase.get();
        });
    }

    @Override
    public void handleKakaoWebhook(String payload) {
        JsonNode root = readJson(payload);
        if (root == null) {
            return;
        }

        JsonNode data = root.path("data").isMissingNode() ? root : root.path("data");
        String merchantUid = firstText(data, "partner_order_id", "orderId", "merchant_uid");
        String providerRefId = firstText(data, "tid", "transaction_id", "providerRefId");
        readCommitted(() -> ingestWebhook("KAKAO", root, payload, merchantUid, providerRefId));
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
        if ("PAY_COMPLETE".equalsIgnoreCase(status)) {
            PaymentApproveRequest approval = readCommitted(() -> tossApproval(root, merchantUid, providerRefId));
            if (approval != null) {
                paymentService.approveFromCallback(approval);
            }
        }
        readCommitted(() -> ingestWebhook("TOSS", root, payload, merchantUid, providerRefId));
    }

    private PaymentApproveRequest tossApproval(JsonNode event, String merchantUid, String providerRefId) {
        if (!hasText(merchantUid)) {
            return null;
        }
        Payment payment = findPayment("TOSS", merchantUid, providerRefId);
        if (payment == null || !payment.isAwaitingApproval()) {
            return null;
        }
        PaymentIntent latest = paymentIntentRepository.findTopByPaymentIdOrderByPaymentIntentIdDesc(payment.getPaymentId())
            .orElse(null);
        if (latest == null || (hasText(providerRefId) && !providerRefId.equals(latest.getProviderRefId()))
                || event.equals(readJson(latest.getReturnedParamsJson()))) {
            return null;
        }
        PaymentApproveRequest approval = new PaymentApproveRequest();
        approval.setPaymentId(payment.getPaymentId());
        approval.setMerchantUid(merchantUid);
        approval.setPayToken(blankToNull(providerRefId));
        return approval;
    }

    private Void ingestWebhook(String provider, JsonNode event, String payload, String merchantUid,
                               String providerRefId) {
        Payment payment = findPayment(provider, merchantUid, providerRefId);
        if (payment == null) {
            return null;
        }

        PaymentIntent latest = paymentIntentRepository.findTopByPaymentIdOrderByPaymentIntentIdDesc(payment.getPaymentId())
            .orElse(null);
        PaymentIntent intent = resolveIntent(payment.getPaymentId(), provider, providerRefId, latest);
        if (event.equals(readJson(intent.getReturnedParamsJson()))) {
            return null;
        }

        intent.markReturned(payload);
        paymentIntentRepository.save(intent);
        paymentReconcileService.triggerFromWebhook(payment.getPaymentId());
        return null;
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
