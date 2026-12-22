package org.myweb.uniplace.domain.payment.application;

import tools.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.domain.notification.application.NotificationService;
import org.myweb.uniplace.domain.notification.domain.enums.NotificationType;
import org.myweb.uniplace.domain.notification.domain.enums.TargetType;
import org.myweb.uniplace.domain.payment.domain.entity.Payment;
import org.myweb.uniplace.domain.payment.domain.entity.PaymentAttempt;
import org.myweb.uniplace.domain.payment.domain.entity.PaymentIntent;
import org.myweb.uniplace.domain.payment.repository.PaymentAttemptRepository;
import org.myweb.uniplace.domain.payment.repository.PaymentIntentRepository;
import org.myweb.uniplace.domain.payment.repository.PaymentRepository;
import org.myweb.uniplace.domain.payment.application.gateway.kakao.KakaoPayClient;
import org.myweb.uniplace.domain.payment.application.gateway.kakao.KakaoPayProperties;
import org.myweb.uniplace.domain.payment.application.gateway.kakao.dto.KakaoOrderRequest;
import org.myweb.uniplace.domain.payment.application.gateway.kakao.dto.KakaoOrderResponse;
import org.myweb.uniplace.domain.payment.application.gateway.naver.NaverPayClient;
import org.myweb.uniplace.domain.payment.application.gateway.naver.dto.NaverHistoryByPaymentRequest;
import org.myweb.uniplace.domain.payment.application.gateway.naver.dto.NaverHistoryResponse;
import org.myweb.uniplace.domain.payment.application.gateway.toss.TossClient;
import org.myweb.uniplace.global.exception.BusinessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Limit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

@Service
@RequiredArgsConstructor
@Transactional
public class PaymentReconcileService {

    private static final Logger log = LoggerFactory.getLogger(PaymentReconcileService.class);

    private static final String ST_READY = "ready";
    private static final String ST_PENDING = "pending";

    // Let the request that just reserved approval begin before a competing webhook polls it.
    private static final long APPROVAL_START_GRACE_SECONDS = 15;
    private static final int BATCH_SIZE = 200;

    private int lastCheckedId;
    private int sweepEndId;

    private final TransactionTemplate transactions;
    private final PaymentRepository paymentRepository;
    private final PaymentIntentRepository paymentIntentRepository;
    private final PaymentAttemptRepository paymentAttemptRepository;
    private final PaymentAttemptService paymentAttemptService;
    private final PaymentOrderService paymentOrders;
    private final PaymentTargets paymentTargets;
    private final TossClient tossClient;
    private final KakaoPayClient kakaoPayClient;
    private final KakaoPayProperties kakaoPayProperties;
    private final NaverPayClient naverPayClient;
    private final NotificationService notificationService;

    @Value("${payment.reconcile.enabled:true}")
    private boolean reconcileEnabled;

    @Value("${payment.reconcile.max-attempts:5}")
    private int maxAttempts;

    @Value("${payment.reconcile.backoff-seconds:30,60,120,300,600}")
    private String backoffSecondsSpec;

    public void triggerFromWebhook(Integer paymentId) {
        if (!reconcileEnabled || paymentId == null) {
            return;
        }

        paymentRepository.findForUpdateById(paymentId).ifPresent(payment -> reconcileOne(payment, true));
    }

    @Scheduled(fixedDelayString = "${payment.reconcile.poll-fixed-delay-ms:60000}")
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void reconcilePendingPayments() {
        if (!reconcileEnabled) {
            return;
        }

        for (Integer paymentId : nextBatch()) {
            try {
                transactions.executeWithoutResult(status -> paymentRepository.findForUpdateById(paymentId)
                    .ifPresent(payment -> reconcileOne(payment, false)));
            } catch (Exception e) {
                log.warn("[ALERT][PAYMENT_RECONCILE] reconcile failed paymentId={} reason={}",
                    paymentId, e.getClass().getSimpleName());
                notifyAdmins(NotificationType.PAY_BATCH_FAIL.name(),
                    "결제 대사 실패. paymentId=" + paymentId,
                    null, paymentId, "/admin/payments/" + paymentId);
            }
        }
    }

    // A deferred approval still occupies a slot. Advance past it and bound the sweep
    // so that new checkouts cannot indefinitely postpone revisiting earlier payments.
    private synchronized List<Integer> nextBatch() {
        if (lastCheckedId == 0) {
            sweepEndId = paymentRepository.highestPaymentId();
        }
        List<Integer> ids = paymentRepository.findReconcileCandidateIds(
            List.of(ST_PENDING, ST_READY), lastCheckedId, sweepEndId, Limit.of(BATCH_SIZE + 1)
        );
        if (ids.size() <= BATCH_SIZE) {
            lastCheckedId = 0;
            return ids;
        }
        lastCheckedId = ids.get(BATCH_SIZE - 1);
        return ids.subList(0, BATCH_SIZE);
    }

    private void reconcileOne(Payment payment, boolean force) {
        if (!payment.isAwaitingApproval()) {
            return;
        }

        if (payment.hasUnresolvedApproval()
                && payment.getApprovalRequestedAt().plusSeconds(APPROVAL_START_GRACE_SECONDS).isAfter(LocalDateTime.now())) {
            return;
        }

        int requestedCount = toInt(paymentAttemptRepository.countByPaymentIdAndAttemptSt(
            payment.getPaymentId(),
            PaymentAttempt.AttemptSt.requested
        ));

        if (requestedCount >= maxAttempts) {
            markDisputed(payment, "REQUERY_LIMIT");
            return;
        }

        if (!force && !isBackoffElapsed(payment, requestedCount)) {
            return;
        }

        if (!ST_PENDING.equalsIgnoreCase(payment.getPaymentSt())) {
            payment.markPending();
            paymentRepository.save(payment);
        }

        paymentAttemptService.recordAttemptSt(payment.getPaymentId(), PaymentAttempt.AttemptSt.requested);
        int nextRequestedCount = requestedCount + 1;

        if ("TOSS".equalsIgnoreCase(payment.getProvider())) {
            reconcileToss(payment, nextRequestedCount);
            return;
        }
        if ("NAVER".equalsIgnoreCase(payment.getProvider())) {
            reconcileNaver(payment, nextRequestedCount);
            return;
        }

        if ("KAKAO".equalsIgnoreCase(payment.getProvider())) {
            reconcileKakao(payment, nextRequestedCount);
            return;
        }

        handleUnresolved(payment, nextRequestedCount, "UNSUPPORTED_PROVIDER_REQUERY");
    }

    private void reconcileToss(Payment payment, int requestedCount) {
        JsonNode payload;
        try {
            payload = tossClient.getByOrderId(payment.getMerchantUid());
        } catch (Exception e) {
            handleUnresolved(payment, requestedCount, "TOSS_QUERY_ERROR");
            return;
        }

        if (payload == null || payload.isNull()) {
            handleUnresolved(payment, requestedCount, "TOSS_QUERY_EMPTY");
            return;
        }

        String status = firstNonBlank(text(payload, "payStatus"), text(payload, "status"));
        if (!hasText(status)) {
            handleUnresolved(payment, requestedCount, "TOSS_STATUS_EMPTY");
            return;
        }

        String normalized = status.trim().toUpperCase(Locale.ROOT);
        if (isPartialCancellation(normalized)) {
            markDisputed(payment, "PARTIAL_REFUND_MISMATCH");
            paymentAttemptService.recordAttemptSt(payment.getPaymentId(), PaymentAttempt.AttemptSt.failed);
            return;
        }
        boolean approved = isApprovedStatus(normalized);
        if (approved || isCanceledStatus(normalized)) {
            String paymentKey = firstNonBlank(text(payload, "payToken"), text(payload, "paymentKey"));
            if (!matchesTossTransaction(payment, payload, paymentKey, approved, normalized)) {
                rejectMismatch(payment, approved ? "TOSS_APPROVE_MISMATCH" : "TOSS_CANCEL_MISMATCH");
            } else if (approved) {
                settleApproved(payment, paymentKey, payment.getTotalPrice());
            } else {
                settleCanceled(payment);
            }
            return;
        }

        handleUnresolved(payment, requestedCount, "TOSS_STATUS_" + normalized);
    }

    private void reconcileNaver(Payment payment, int requestedCount) {
        String lookupId = firstNonBlank(payment.getProviderPaymentId(), payment.getApprovalLookupRef());
        if (!hasText(lookupId)) {
            handleUnresolved(payment, requestedCount, "NAVER_PAYMENT_ID_EMPTY");
            return;
        }

        NaverHistoryResponse payload;
        try {
            payload = naverPayClient.getHistoryByPaymentId(
                lookupId,
                NaverHistoryByPaymentRequest.builder()
                    .approvalType("ALL")
                    .pageNumber(1)
                    .rowsPerPage(50)
                    .build()
            );
        } catch (Exception e) {
            handleUnresolved(payment, requestedCount, "NAVER_QUERY_ERROR");
            return;
        }

        if (payload == null || !hasText(payload.getCode()) || !"Success".equalsIgnoreCase(payload.getCode())) {
            handleUnresolved(payment, requestedCount, "NAVER_QUERY_EMPTY");
            return;
        }

        NaverHistoryResponse.HistoryItem cancel = findSuccessfulHistory(payload, "03", "04");
        if (cancel != null) {
            if (matchesNaverTransaction(payment, lookupId, cancel)) {
                settleCanceled(payment);
            } else {
                rejectMismatch(payment, "NAVER_CANCEL_MISMATCH");
            }
            return;
        }

        NaverHistoryResponse.HistoryItem approval = findSuccessfulHistory(payload, "01");
        if (approval != null) {
            if (!matchesNaverTransaction(payment, lookupId, approval)) {
                markDisputed(payment, "NAVER_APPROVE_MISMATCH");
                paymentAttemptService.recordAttemptSt(payment.getPaymentId(), PaymentAttempt.AttemptSt.failed);
                return;
            }

            settleApproved(payment, lookupId, payment.getTotalPrice());
            return;
        }

        handleUnresolved(payment, requestedCount, "NAVER_STATUS_UNRESOLVED");
    }

    private void reconcileKakao(Payment payment, int requestedCount) {
        String tid = providerReference(payment);
        if (!hasText(tid)) {
            handleUnresolved(payment, requestedCount, "KAKAO_TID_EMPTY");
            return;
        }

        KakaoOrderResponse payload;
        try {
            payload = kakaoPayClient.order(
                KakaoOrderRequest.builder()
                    .cid(kakaoPayProperties.getCid())
                    .cid_secret(kakaoPayProperties.getCid_secret())
                    .tid(tid)
                    .build()
            );
        } catch (Exception e) {
            handleUnresolved(payment, requestedCount, "KAKAO_QUERY_ERROR");
            return;
        }

        if (payload == null || !hasText(payload.getStatus())) {
            handleUnresolved(payment, requestedCount, "KAKAO_STATUS_EMPTY");
            return;
        }

        String normalized = payload.getStatus().trim().toUpperCase(Locale.ROOT);
        if (isPartialCancellation(normalized)) {
            markDisputed(payment, "PARTIAL_REFUND_MISMATCH");
            paymentAttemptService.recordAttemptSt(payment.getPaymentId(), PaymentAttempt.AttemptSt.failed);
            return;
        }
        boolean approved = isKakaoApprovedStatus(normalized);
        if (approved || isCanceledStatus(normalized)) {
            if (!matchesKakaoTransaction(payment, payload, tid, approved, normalized)) {
                rejectMismatch(payment, approved ? "KAKAO_APPROVE_MISMATCH" : "KAKAO_CANCEL_MISMATCH");
            } else if (approved) {
                settleApproved(payment, tid, payment.getTotalPrice());
            } else {
                settleCanceled(payment);
            }
            return;
        }

        handleUnresolved(payment, requestedCount, "KAKAO_STATUS_" + normalized);
    }

    private void rejectMismatch(Payment payment, String reason) {
        markDisputed(payment, reason);
        paymentAttemptService.recordAttemptSt(payment.getPaymentId(), PaymentAttempt.AttemptSt.failed);
    }

    private void settleCanceled(Payment payment) {
        payment.markCanceled();
        paymentRepository.save(payment);
        paymentOrders.cancel(payment);
        paymentAttemptService.recordAttemptSt(payment.getPaymentId(), PaymentAttempt.AttemptSt.failed);
    }

    private void handleUnresolved(Payment payment, int requestedCount, String reason) {
        paymentAttemptService.recordAttemptSt(payment.getPaymentId(), PaymentAttempt.AttemptSt.failed);
        if (requestedCount >= maxAttempts) {
            markDisputed(payment, reason);
            return;
        }
        payment.markPending();
        paymentRepository.save(payment);
    }

    private void settleApproved(Payment payment, String providerId, BigDecimal captured) {
        PaymentTargets.Settlement settlement;
        try {
            settlement = paymentTargets.lockForRecovery(payment);
        } catch (BusinessException e) {
            markDisputed(payment, "SETTLEMENT_TARGET_MISMATCH");
            paymentAttemptService.recordAttemptSt(payment.getPaymentId(), PaymentAttempt.AttemptSt.failed);
            return;
        }

        var existing = paymentRepository.findByProviderAndProviderPaymentId(payment.getProvider(), providerId);
        if (existing.isPresent() && !existing.get().getPaymentId().equals(payment.getPaymentId())) {
            markDisputed(payment, "PROVIDER_PAYMENT_ID_MISMATCH");
            paymentAttemptService.recordAttemptSt(payment.getPaymentId(), PaymentAttempt.AttemptSt.failed);
            return;
        }
        payment.updateProviderPaymentId(providerId);
        payment.markPaid(LocalDateTime.now(), captured);
        paymentRepository.save(payment);
        settlement.markPaid(payment.getPaymentId());
        paymentIntentRepository.findTopByPaymentIdOrderByPaymentIntentIdDesc(payment.getPaymentId())
            .ifPresent(intent -> intent.markApproveOk(intent.getPgApproveJson()));
        paymentAttemptService.recordAttemptSt(payment.getPaymentId(), PaymentAttempt.AttemptSt.approved);
    }

    private void markDisputed(Payment payment, String reason) {
        payment.markDisputed();
        paymentRepository.save(payment);
        log.warn("[ALERT][PAYMENT_RECONCILE] disputed paymentId={} provider={} reason={}",
            payment.getPaymentId(), payment.getProvider(), reason);
        if (hasText(reason) && reason.contains("MISMATCH")) {
            notifyAdmins(
                NotificationType.PAY_STATUS_MISMATCH.name(),
                "결제 상태 불일치가 감지되어 분쟁 상태로 전환되었습니다. paymentId=" + payment.getPaymentId()
                    + ", provider=" + payment.getProvider()
                    + ", reason=" + reason,
                payment.getUserId(),
                payment.getPaymentId(),
                "/admin/payments/" + payment.getPaymentId()
            );
        } else {
            notifyAdmins(NotificationType.PAY_BATCH_FAIL.name(),
                "결제사 상태를 확인할 수 없어 대사를 중단했습니다. paymentId=" + payment.getPaymentId(),
                payment.getUserId(), payment.getPaymentId(), "/admin/payments/" + payment.getPaymentId());
        }
    }

    private boolean isBackoffElapsed(Payment payment, int requestedCount) {
        if (requestedCount <= 0) {
            return true;
        }

        PaymentAttempt last = paymentAttemptRepository.findTopByPaymentIdOrderByAttemptIdDesc(payment.getPaymentId());
        if (last == null || last.getFinishedAt() == null) {
            return true;
        }

        long delaySeconds = resolveBackoffSeconds(requestedCount);
        return last.getFinishedAt().plusSeconds(delaySeconds).isBefore(LocalDateTime.now());
    }

    private long resolveBackoffSeconds(int requestedCount) {
        List<Long> backoff = parseBackoffSeconds();
        if (backoff.isEmpty() || requestedCount <= 0) {
            return 0L;
        }
        int index = Math.min(backoff.size() - 1, Math.max(0, requestedCount - 1));
        return backoff.get(index);
    }

    private List<Long> parseBackoffSeconds() {
        List<Long> result = new ArrayList<>();
        if (!hasText(backoffSecondsSpec)) {
            return result;
        }

        String[] tokens = backoffSecondsSpec.split(",");
        for (String token : tokens) {
            try {
                long value = Long.parseLong(token.trim());
                if (value >= 0) {
                    result.add(value);
                }
            } catch (NumberFormatException ignored) {
                // skip invalid token
            }
        }
        return result;
    }

    private static boolean isApprovedStatus(String normalizedStatus) {
        return "PAY_COMPLETE".equals(normalizedStatus)
            || "DONE".equals(normalizedStatus)
            || "PAID".equals(normalizedStatus)
            || "APPROVED".equals(normalizedStatus)
            || "SUCCESS".equals(normalizedStatus);
    }

    private static boolean isKakaoApprovedStatus(String normalizedStatus) {
        return isApprovedStatus(normalizedStatus)
            || "ACTIVE".equals(normalizedStatus)
            || "SUCCESS_PAYMENT".equals(normalizedStatus);
    }

    private static boolean isPartialCancellation(String status) {
        return "PARTIAL_CANCELED".equals(status) || "PART_CANCEL".equals(status) || "PART_CANCEL_PAYMENT".equals(status);
    }

    private static boolean isCanceledStatus(String normalizedStatus) {
        return "PAY_CANCEL".equals(normalizedStatus)
            || "REFUND_SUCCESS".equals(normalizedStatus)
            || "CANCELED".equals(normalizedStatus)
            || "CANCELLED".equals(normalizedStatus)
            || "ABORTED".equals(normalizedStatus)
            || "EXPIRED".equals(normalizedStatus)
            // 카카오페이 취소 상태
            || "CANCEL".equals(normalizedStatus)
            || "USER_CANCEL".equals(normalizedStatus)
            || "QUIT_PAYMENT".equals(normalizedStatus)
            || "FAIL_PAYMENT".equals(normalizedStatus)
            || "CANCEL_PAYMENT".equals(normalizedStatus);
    }

    private static NaverHistoryResponse.HistoryItem findSuccessfulHistory(NaverHistoryResponse payload, String... typeCodes) {
        if (payload == null || payload.getBody() == null || payload.getBody().getList() == null) {
            return null;
        }
        for (NaverHistoryResponse.HistoryItem item : payload.getBody().getList()) {
            if (item == null || !"SUCCESS".equalsIgnoreCase(item.getAdmissionState())) {
                continue;
            }
            for (String typeCode : typeCodes) {
                if (typeCode.equals(item.getAdmissionTypeCode())) {
                    return item;
                }
            }
        }
        return null;
    }

    private static boolean matchesNaverTransaction(Payment payment, String lookupId, NaverHistoryResponse.HistoryItem item) {
        if (payment == null || item == null) {
            return false;
        }
        if (!hasText(item.getPaymentId()) || !item.getPaymentId().equals(lookupId)) {
            return false;
        }
        if (!hasText(item.getMerchantPayKey()) || !item.getMerchantPayKey().equals(payment.getMerchantUid())) {
            return false;
        }
        if (item.getTotalPayAmount() == null || payment.getTotalPrice() == null) {
            return false;
        }
        return payment.getTotalPrice().compareTo(BigDecimal.valueOf(item.getTotalPayAmount())) == 0;
    }

    private String providerReference(Payment payment) {
        String lookup = firstNonBlank(payment.getProviderPaymentId(), payment.getApprovalLookupRef());
        if (hasText(lookup)) {
            return lookup;
        }
        PaymentIntent intent = paymentIntentRepository
            .findTopByPaymentIdOrderByPaymentIntentIdDesc(payment.getPaymentId())
            .orElse(null);
        if (intent == null || !hasText(intent.getProviderRefId())) {
            return null;
        }
        return intent.getProviderRefId();
    }

    private boolean matchesTossTransaction(Payment payment, JsonNode payload, String key, boolean approved, String status) {
        String merchant = payment.getMerchantUid();
        String expectedKey = providerReference(payment);
        // Toss ready can store the merchant order number until the payment key is issued.
        boolean placeholder = !hasText(payment.getProviderPaymentId()) && merchant.equals(expectedKey);
        if (!merchant.equals(firstNonBlank(text(payload, "orderNo"), text(payload, "orderId")))
                || (payload.hasNonNull("orderId") && !merchant.equals(text(payload, "orderId")))
                || (payload.hasNonNull("paymentKey") && !java.util.Objects.equals(key, text(payload, "paymentKey")))
                || (hasText(expectedKey) && !placeholder && !expectedKey.equals(key))
                || (!isUncapturedFailure(status) && !hasText(key))) {
            return false;
        }
        String currency = text(payload, "currency");
        BigDecimal total = payment.getTotalPrice();
        return (!hasText(currency) || payment.getCurrency().equalsIgnoreCase(currency))
            && (!approved || payload.hasNonNull("amount") || payload.hasNonNull("totalAmount"))
            && matchesAmount(payload, "amount", total) && matchesAmount(payload, "totalAmount", total)
            && (isUncapturedFailure(status) || matchesAmount(payload, "balanceAmount", approved ? total : BigDecimal.ZERO));
    }

    private static boolean matchesAmount(JsonNode payload, String field, BigDecimal expected) {
        if (!payload.hasNonNull(field)) return true;
        BigDecimal actual = decimal(payload, field);
        return actual != null && expected.compareTo(actual) == 0;
    }

    private static boolean matchesKakaoTransaction(Payment payment, KakaoOrderResponse payload, String tid,
                                                     boolean approved, String status) {
        BigDecimal total = payment.getTotalPrice();
        return tid.equals(payload.getTid()) && payment.getMerchantUid().equals(payload.getPartnerOrderId())
            && (!approved || payload.getAmount() != null)
            && matchesAmount(payload.getAmount(), total)
            && (isUncapturedFailure(status) || (matchesAmount(payload.getCancelAvailableAmount(), approved ? total : BigDecimal.ZERO)
                && matchesAmount(payload.getCanceledAmount(), approved ? BigDecimal.ZERO : total)));
    }

    private static boolean matchesAmount(KakaoOrderResponse.Amount amount, BigDecimal expected) {
        return amount == null || (amount.getTotal() != null && expected.compareTo(BigDecimal.valueOf(amount.getTotal())) == 0);
    }

    // No funds were captured in an abandoned checkout. Its balance need not be a refund balance.
    private static boolean isUncapturedFailure(String status) {
        return switch (status) {
            case "ABORTED", "EXPIRED", "USER_CANCEL", "QUIT_PAYMENT", "FAIL_PAYMENT" -> true;
            default -> false;
        };
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (value.isMissingNode() || value.isNull()) {
            return null;
        }
        String text = value.asText();
        return hasText(text) ? text : null;
    }

    private static BigDecimal decimal(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (value.isMissingNode() || value.isNull()) {
            return null;
        }
        try {
            if (value.isNumber()) {
                return value.decimalValue();
            }
            if (value.isTextual() && hasText(value.asText())) {
                return new BigDecimal(value.asText());
            }
        } catch (Exception ignored) {
            return null;
        }
        return null;
    }

    private static int toInt(long value) {
        if (value > Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        if (value < Integer.MIN_VALUE) {
            return Integer.MIN_VALUE;
        }
        return (int) value;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (hasText(value)) {
                return value;
            }
        }
        return null;
    }

    private void notifyAdmins(String code, String message, String senderId, Integer paymentId, String urlPath) {
        try {
            notificationService.notifyAdmins(
                code,
                message,
                senderId,
                TargetType.payment,
                paymentId,
                urlPath
            );
        } catch (Exception e) {
            log.warn("[PAYMENT][NOTIFY][ADMIN] reconcile notify failed code={} paymentId={} reason={}",
                code, paymentId, e.getClass().getSimpleName());
        }
    }
}
