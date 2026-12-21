package org.myweb.uniplace.domain.payment.application;

import jakarta.persistence.EntityManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.domain.billing.domain.entity.MonthlyCharge;
import org.myweb.uniplace.domain.billing.repository.MonthlyChargeRepository;
import org.myweb.uniplace.domain.commerce.application.RoomServiceOrderService;
import org.myweb.uniplace.domain.commerce.domain.entity.Order;
import org.myweb.uniplace.domain.commerce.repository.RoomServiceOrderRepository;
import org.myweb.uniplace.domain.commerce.domain.enums.OrderStatus;
import org.myweb.uniplace.domain.commerce.repository.OrderRepository;
import org.myweb.uniplace.domain.contract.domain.entity.Contract;
import org.myweb.uniplace.domain.contract.domain.enums.ContractStatus;
import org.myweb.uniplace.domain.contract.repository.ContractRepository;
import org.myweb.uniplace.domain.notification.application.NotificationService;
import org.myweb.uniplace.domain.notification.domain.enums.NotificationType;
import org.myweb.uniplace.domain.notification.domain.enums.TargetType;
import org.myweb.uniplace.domain.payment.api.dto.request.PaymentApproveRequest;
import org.myweb.uniplace.domain.payment.api.dto.request.PaymentPrepareMonthlyBatchRequest;
import org.myweb.uniplace.domain.payment.api.dto.request.PaymentPrepareRequest;
import org.myweb.uniplace.domain.payment.api.dto.response.PaymentPrepareResponse;
import org.myweb.uniplace.domain.payment.api.dto.response.PaymentResponse;
import org.myweb.uniplace.domain.payment.application.gateway.PaymentGateway;
import org.myweb.uniplace.domain.payment.application.gateway.PaymentGatewayFactory;
import org.myweb.uniplace.domain.payment.application.gateway.dto.PaymentGatewayApproveRequest;
import org.myweb.uniplace.domain.payment.application.gateway.dto.PaymentGatewayApproveResponse;
import org.myweb.uniplace.domain.payment.application.gateway.dto.PaymentGatewayReadyRequest;
import org.myweb.uniplace.domain.payment.application.gateway.dto.PaymentGatewayReadyResponse;
import org.myweb.uniplace.domain.payment.domain.entity.Payment;
import org.myweb.uniplace.domain.payment.domain.entity.PaymentAttempt;
import org.myweb.uniplace.domain.payment.domain.entity.PaymentIntent;
import org.myweb.uniplace.domain.payment.domain.entity.PaymentIntentStatus;
import org.myweb.uniplace.domain.payment.domain.entity.PaymentRefund;
import org.myweb.uniplace.domain.payment.domain.entity.ServiceGoods;
import org.myweb.uniplace.domain.payment.repository.PaymentIntentRepository;
import org.myweb.uniplace.domain.payment.repository.PaymentRefundRepository;
import org.myweb.uniplace.domain.payment.repository.PaymentRepository;
import org.myweb.uniplace.domain.payment.repository.ServiceGoodsRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.util.IdGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.support.TransactionTemplate;

import static org.myweb.uniplace.domain.payment.application.PaymentTargets.MONTHLY_BATCH_IDEMPOTENCY_PREFIX;
import static org.myweb.uniplace.domain.payment.application.PaymentTargets.isMonthlyBatchPayment;
import static org.myweb.uniplace.domain.payment.application.PaymentTargets.parseMonthlyBatchChargeIds;

import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Supplier;

@Service
@RequiredArgsConstructor
@Transactional
public class PaymentServiceImpl implements PaymentService {
    private static final Logger log = LoggerFactory.getLogger(PaymentServiceImpl.class);

    private static final String ST_READY = "ready";
    private static final String ST_PAID = "paid";
    private static final String ST_CANCELLED = "cancelled";

    private static final String TARGET_TYPE_ORDER = "order";
    private static final String TARGET_TYPE_MONTHLY_CHARGE = "monthly_charge";
    // All three checkout adapters convert KRW to an int, while the billing ledger stores 12 digits.
    private static final BigDecimal MAX_GATEWAY_AMOUNT = BigDecimal.valueOf(Integer.MAX_VALUE);

    private final PaymentRepository paymentRepository;
    private final PaymentIntentRepository paymentIntentRepository;
    private final PaymentRefundRepository paymentRefundRepository;
    private final PaymentGatewayFactory paymentGatewayFactory;
    private final PaymentAttemptService paymentAttemptService;
    private final OrderRepository orderRepository;
    private final MonthlyChargeRepository monthlyChargeRepository;
    private final ContractRepository contractRepository;
    private final ServiceGoodsRepository serviceGoodsRepository;
    private final NotificationService notificationService;
    private final ObjectMapper objectMapper;
    private final RoomServiceOrderService roomServiceOrderService;
    private final RoomServiceOrderRepository roomServiceOrderRepository;
    private final PaymentOrderService paymentOrders;
    private final PaymentTargets paymentTargets;
    private final TransactionTemplate transactions;
    private final EntityManager entityManager;

    @Value("${app.baseUrl:}")
    private String appBaseUrl;

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED, noRollbackFor = CheckoutPreparationFailure.class)
    public PaymentPrepareResponse prepare(String userId, PaymentPrepareRequest request) {
        validatePrepareRequest(request);
        String requestedProvider = normalizeProvider(request.getProvider());
        request.setProvider(requestedProvider);
        // Approval locks the payment before the order. Keep the same order here.
        Integer orderId = request.getOrderId();
        Payment existingByTarget = orderId == null ? null : paymentRepository
            .findOpenForPreparation(userId, TARGET_TYPE_ORDER, orderId).orElse(null);
        PreparedTarget target = resolveTarget(userId, request);
        validateServiceGoodsMapping(request.getServiceGoodsId(), target.targetType());
        BigDecimal taxExScopeAmount = resolveTaxExScopeAmount(request.getTaxExScopeAmount(), target.totalPrice());
        BigDecimal taxScopeAmount = target.totalPrice().subtract(taxExScopeAmount);
        String idempotencyKey = blankToNull(request.getIdempotencyKey());
        if (idempotencyKey != null && (idempotencyKey.length() > 100
                || idempotencyKey.strip().toUpperCase(Locale.ROOT).startsWith(MONTHLY_BATCH_IDEMPOTENCY_PREFIX))) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }

        if (orderId == null) {
            existingByTarget = paymentRepository
                .findOpenForPreparation(userId, target.targetType(), target.targetId()).orElse(null);
        } else {
            if (paymentRepository.hasUnresolvedApprovalForOrder(orderId)) {
                throw new BusinessException(ErrorCode.PAYMENT_REVIEW_REQUIRED);
            }
            if (existingByTarget == null) {
                // A first preparation can commit while we wait for the order lock.
                // Only replay its receipt here, without taking a second payment lock.
                var concurrent = paymentRepository.findOrderPayment(userId, orderId)
                    .filter(payment -> ST_READY.equalsIgnoreCase(payment.getPaymentSt())).orElse(null);
                if (concurrent != null) {
                    validateSingleSelection(concurrent, target, requestedProvider);
                    var receipt = recentCheckout(concurrent);
                    if (receipt == null) throw new BusinessException(ErrorCode.PAYMENT_REVIEW_REQUIRED);
                    return receipt;
                }
            }
        }
        if (existingByTarget != null) {
            checkCanReissue(existingByTarget);
            if (sameProvider(existingByTarget.getProvider(), requestedProvider)) {
                validateSingleSelection(existingByTarget, target, requestedProvider);
                if (orderId != null) {
                    var recent = recentCheckout(existingByTarget);
                    if (recent != null) return recent;
                }
                return reissueReadyForExisting(existingByTarget, target.itemName());
            }
        }

        if (idempotencyKey != null) {
            Payment existing = paymentRepository
                .findTopByUserIdAndIdempotencyKeyOrderByPaymentIdDesc(userId, idempotencyKey)
                .orElse(null);
            if (existing != null) {
                validateSingleSelection(existing, target, requestedProvider);
                if (ST_PAID.equalsIgnoreCase(existing.getPaymentSt())) {
                    return buildPrepareResponse(existing);
                }
                return reissueReadyForExisting(existing, target.itemName());
            }
        }

        Payment payment = Payment.builder()
            .userId(userId)
            .serviceGoodsId(request.getServiceGoodsId())
            .currency("KRW")
            .totalPrice(target.totalPrice())
            .taxScopePrice(taxScopeAmount)
            .taxExScopePrice(taxExScopeAmount)
            .taxFreePrice(taxExScopeAmount)
            .capturedPrice(BigDecimal.ZERO)
            .paymentMethodId(request.getPaymentMethodId())
            .provider(request.getProvider())
            .merchantUid(IdGenerator.generate("PAY"))
            .idempotencyKey(idempotencyKey)
            .targetId(target.targetId())
            .targetType(target.targetType())
            .paymentSt(ST_READY)
            .build();

        try {
            paymentRepository.save(payment);
        } catch (DataIntegrityViolationException e) {
            if (idempotencyKey != null) {
                Payment existing = paymentRepository
                    .findTopByUserIdAndIdempotencyKeyOrderByPaymentIdDesc(userId, idempotencyKey)
                    .orElse(null);
                if (existing != null) {
                    validateSingleSelection(existing, target, requestedProvider);
                    return buildPrepareResponse(existing);
                }
            }
            throw e;
        }

        return readyPayment(payment, target.itemName(), TARGET_TYPE_ORDER.equals(target.targetType()));
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PaymentPrepareResponse prepareMonthlyChargeBatch(String userId, PaymentPrepareMonthlyBatchRequest request) {
        if (request == null || request.getServiceGoodsId() == null || !hasText(request.getProvider())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
        String requestedProvider = normalizeProvider(request.getProvider());
        request.setProvider(requestedProvider);

        List<Integer> chargeIds = normalizeChargeIds(request.getChargeIds());
        BigDecimal expected = request.getExpectedTotalPrice();
        if (chargeIds.isEmpty() || (expected != null && (chargeIds.size() != request.getChargeIds().size()
                || expected.signum() < 0 || expected.stripTrailingZeros().scale() > 0))) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }

        // Approval and refund both lock payments first, then charges in ID order.
        var history = paymentRepository.lockMonthlyBatches(userId, requestedProvider, chargeIds);
        List<Integer> payableChargeIds = new ArrayList<>();
        boolean hasZeroCharge = false;
        BigDecimal totalPrice = BigDecimal.ZERO;

        for (Integer chargeId : chargeIds) {
            MonthlyCharge charge = monthlyChargeRepository.findForPaymentUpdate(chargeId)
                .orElseThrow(() -> new BusinessException(expected == null
                    ? ErrorCode.BILLING_CHARGE_NOT_FOUND : ErrorCode.PAYMENT_SELECTION_CHANGED));

            if (!contractRepository.existsByContractIdAndUser_UserId(charge.getContractId(), userId)) {
                throw new BusinessException(ErrorCode.PAYMENT_ACCESS_DENIED);
            }
            validateMonthlyChargeContractStatus(charge.getContractId());

            String st = String.valueOf(charge.getChargeSt()).toLowerCase();
            boolean payableStatus = MonthlyCharge.ST_UNPAID.equalsIgnoreCase(st);
            if (!payableStatus) {
                // 이미 납부된 청구는 제외하고 남은 미납분만 결제 준비
                continue;
            }

            if (charge.getPrice() == null || charge.getPrice().signum() < 0 || charge.getPaymentId() != null) {
                throw new BusinessException(ErrorCode.PAYMENT_INVALID_TARGET);
            }
            if (charge.getPrice().signum() == 0) {
                hasZeroCharge = true;
                continue;
            }
            totalPrice = totalPrice.add(charge.getPrice());
            payableChargeIds.add(chargeId);
        }

        if (expected != null && (payableChargeIds.size() != chargeIds.size() || expected.compareTo(totalPrice) != 0)) {
            throw new BusinessException(ErrorCode.PAYMENT_SELECTION_CHANGED);
        }
        if (payableChargeIds.isEmpty()) {
            throw new BusinessException(hasZeroCharge
                    ? ErrorCode.PAYMENT_INVALID_TARGET : ErrorCode.BILLING_CHARGE_ALREADY_PAID);
        }

        checkGatewayAmount(totalPrice);
        checkChargesUnderReview(userId, payableChargeIds);
        validateServiceGoodsMapping(request.getServiceGoodsId(), TARGET_TYPE_MONTHLY_CHARGE);
        BigDecimal taxExScopeAmount = resolveTaxExScopeAmount(request.getTaxExScopeAmount(), totalPrice);
        BigDecimal taxScopeAmount = totalPrice.subtract(taxExScopeAmount);
        var previous = history.stream()
            .filter(p -> normalizeChargeIds(parseMonthlyBatchChargeIds(p.getIdempotencyKey())).equals(payableChargeIds))
            .findFirst().orElse(null);
        String scope = requestedProvider;
        if (previous != null) {
            if (ST_CANCELLED.equalsIgnoreCase(previous.getPaymentSt()) && previous.getPaidAt() != null) {
                requireFullRefund(previous);
                // Keep the original key on the receipt. Only the immediately preceding payment identifies this cycle.
                scope += "~" + previous.getPaymentId();
            } else {
                checkCanReissue(previous);
                if (ST_PAID.equalsIgnoreCase(previous.getPaymentSt()) || previous.getTotalPrice().compareTo(totalPrice) != 0) {
                    throw new BusinessException(ErrorCode.PAYMENT_REVIEW_REQUIRED);
                }
                PaymentPrepareResponse recent = recentCheckout(previous);
                return recent != null ? recent : reissueReadyForExisting(previous, "monthly-rent-batch");
            }
        }
        String idempotencyKey = MONTHLY_BATCH_IDEMPOTENCY_PREFIX + scope + ":" + joinChargeIds(payableChargeIds);
        if (idempotencyKey.length() > 100) throw new BusinessException(ErrorCode.PAYMENT_BATCH_TOO_LARGE);

        // Another request may have committed while we waited on the first charge. Never lock
        // a newly discovered payment here, as its approval can already be waiting on that charge.
        Payment concurrent = paymentRepository.findByUserIdAndIdempotencyKey(userId, idempotencyKey).orElse(null);
        if (concurrent != null) {
            if (isMonthlyBatchPayment(concurrent) && sameProvider(concurrent.getProvider(), requestedProvider)
                    && concurrent.getTotalPrice().compareTo(totalPrice) == 0) {
                PaymentPrepareResponse recent = recentCheckout(concurrent);
                if (recent != null) return recent;
            }
            throw new BusinessException(ErrorCode.PAYMENT_REVIEW_REQUIRED);
        }

        Payment payment = Payment.builder()
            .userId(userId)
            .serviceGoodsId(request.getServiceGoodsId())
            .currency("KRW")
            .totalPrice(totalPrice)
            .taxScopePrice(taxScopeAmount)
            .taxExScopePrice(taxExScopeAmount)
            .taxFreePrice(taxExScopeAmount)
            .capturedPrice(BigDecimal.ZERO)
            .paymentMethodId(request.getPaymentMethodId())
            .provider(request.getProvider())
            .merchantUid(IdGenerator.generate("PAY"))
            .idempotencyKey(idempotencyKey)
            .targetId(payableChargeIds.getFirst())
            .targetType(TARGET_TYPE_MONTHLY_CHARGE)
            .paymentSt(ST_READY)
            .build();

        paymentRepository.save(payment);
        return readyPayment(payment, "monthly-rent-batch", false);
    }

    private static void validateSingleSelection(Payment existing, PreparedTarget target, String provider) {
        if (isMonthlyBatchPayment(existing) || !sameProvider(existing.getProvider(), provider)
                || !target.targetType().equals(existing.getTargetType()) || !target.targetId().equals(existing.getTargetId())
                || existing.getTotalPrice().compareTo(target.totalPrice()) != 0) {
            throw new BusinessException(ErrorCode.PAYMENT_INVALID_TARGET);
        }
    }

    private void requireFullRefund(Payment payment) {
        var totals = paymentRefundRepository.findTotals(List.of(payment.getPaymentId()), PaymentRefund.RefundSt.done);
        if (totals.size() != 1 || totals.getFirst().getAmount() == null || payment.getCapturedPrice().signum() <= 0
                || totals.getFirst().getAmount().compareTo(payment.getCapturedPrice()) != 0) {
            throw new BusinessException(ErrorCode.PAYMENT_REVIEW_REQUIRED);
        }
    }

    private PaymentPrepareResponse recentCheckout(Payment payment) {
        if (!ST_READY.equalsIgnoreCase(payment.getPaymentSt()) || payment.hasUnresolvedApproval()) return null;
        var intent = paymentIntentRepository.findRecentCheckout(payment.getPaymentId()).orElse(null);
        if (intent == null || intent.getIntentSt() != PaymentIntentStatus.READY_OK) return null;
        var response = buildPrepareResponse(payment, intent);
        return hasText(response.getRedirectPcUrl()) || hasText(response.getRedirectMobileUrl())
            || hasText(response.getRedirectAppUrl()) ? response : null;
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public PaymentResponse approve(String userId, PaymentApproveRequest request) {
        return approveInternal(userId, request);
    }

    private PaymentPrepareResponse readyPayment(Payment payment, String itemName, boolean closeOnFailure) {
        String providerSlug = payment.getProvider() == null ? "kakao" : payment.getProvider().toLowerCase();
        String callbackQuery = "?pid=" + payment.getPaymentId()
            + "&mu=" + URLEncoder.encode(payment.getMerchantUid(), StandardCharsets.UTF_8);
        String callbackBase = resolveAppBaseUrl();
        String approvalUrl = callbackBase + "/api/payments/callback/" + providerSlug + "/approval" + callbackQuery;
        String cancelUrl = callbackBase + "/api/payments/callback/" + providerSlug + "/cancel" + callbackQuery;
        String failUrl = callbackBase + "/api/payments/callback/" + providerSlug + "/fail" + callbackQuery;

        PaymentGatewayReadyResponse gwRes;
        try {
            PaymentGateway gateway = paymentGatewayFactory.get(payment.getProvider());
            gwRes = gateway.ready(
                PaymentGatewayReadyRequest.builder()
                    .paymentId(payment.getPaymentId())
                    .userId(payment.getUserId())
                    .orderId(payment.getMerchantUid())
                    .itemName(itemName)
                    .quantity(1)
                    .totalPrice(payment.getTotalPrice())
                    .taxFreePrice(payment.getTaxExScopePrice() == null ? BigDecimal.ZERO : payment.getTaxExScopePrice())
                    .approvalUrl(approvalUrl)
                    .cancelUrl(cancelUrl)
                    .failUrl(failUrl)
                    .build()
            );
            if (gwRes == null || (!hasText(gwRes.getRedirectPcUrl()) && !hasText(gwRes.getRedirectMobileUrl())
                    && !hasText(gwRes.getRedirectAppUrl()))) {
                throw new BusinessException(ErrorCode.PAYMENT_GATEWAY_ERROR);
            }
        } catch (RuntimeException failure) {
            if (!closeOnFailure) {
                throw failure;
            }
            payment.markCanceled();
            paymentOrders.cancel(payment);
            throw new CheckoutPreparationFailure(failure);
        }

        PaymentIntent intent = PaymentIntent.builder()
            .paymentId(payment.getPaymentId())
            .provider(payment.getProvider())
            .intentSt(PaymentIntentStatus.READY_OK)
            .providerRefId(gwRes.getProviderRefId())
            .appSchemeUrl(firstNonBlank(
                gwRes.getRedirectAppUrl(),
                gwRes.getRedirectMobileUrl(),
                gwRes.getRedirectPcUrl()
            ))
            .returnUrl(approvalUrl)
            .pgReadyJson(gwRes.getPgReadyJson())
            .build();
        recordReadyCheckout(intent);

        return PaymentPrepareResponse.builder()
            .paymentId(payment.getPaymentId())
            .merchantUid(payment.getMerchantUid())
            .paymentSt(ST_READY)
            .providerRefId(gwRes.getProviderRefId())
            .redirectPcUrl(gwRes.getRedirectPcUrl())
            .redirectMobileUrl(gwRes.getRedirectMobileUrl())
            .redirectAppUrl(gwRes.getRedirectAppUrl())
            .build();
    }

    private void recordReadyCheckout(PaymentIntent receipt) {
        String reference = receipt.getProviderRefId();
        Integer owner = hasText(reference) ? paymentIntentRepository
            .findPaymentIdByProviderReference(receipt.getProvider(), reference).orElse(null) : null;
        if (owner == null) {
            paymentIntentRepository.save(receipt);
            return;
        }
        // References are unique per gateway. Only the current, unreturned
        // checkout of this locked payment may be renewed under the same reference.
        if (!owner.equals(receipt.getPaymentId())) throw new BusinessException(ErrorCode.PAYMENT_REVIEW_REQUIRED);
        PaymentIntent current = latestIntent(owner);
        if (current.getIntentSt() != PaymentIntentStatus.READY_OK
                || !Objects.equals(receipt.getProvider(), current.getProvider())
                || !Objects.equals(reference, current.getProviderRefId())
                || paymentIntentRepository.refreshReadyCheckout(current.getPaymentIntentId(), receipt.getAppSchemeUrl(),
                    receipt.getReturnUrl(), receipt.getPgReadyJson()) != 1) {
            throw new BusinessException(ErrorCode.PAYMENT_REVIEW_REQUIRED);
        }
    }

    private static class CheckoutPreparationFailure extends BusinessException {
        CheckoutPreparationFailure(RuntimeException cause) {
            super(ErrorCode.PAYMENT_GATEWAY_ERROR);
            initCause(cause);
        }
    }

    private PaymentPrepareResponse reissueReadyForExisting(Payment payment, String itemName) {
        checkCanReissue(payment);
        if (!payment.isAwaitingApproval()) {
            payment.markReady();
            paymentRepository.save(payment);
        }
        return readyPayment(payment, itemName, false);
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public PaymentResponse approveFromCallback(PaymentApproveRequest request) {
        return approveInternal(null, request);
    }

    @Override
    public void recordReturnedParams(Integer paymentId, String merchantUid, String returnedParamsJson) {
        if (paymentId == null || !hasText(returnedParamsJson)) {
            return;
        }
        getPaymentForCallback(paymentId, merchantUid);
        paymentIntentRepository
            .findTopByPaymentIdOrderByPaymentIntentIdDesc(paymentId)
            .ifPresent(intent -> intent.markReturned(returnedParamsJson));
    }

    @Override
    public void cancelFromCallback(Integer paymentId, String merchantUid) {
        Payment payment = getPaymentForCallback(paymentId, merchantUid);

        if (!payment.isAwaitingApproval() || payment.hasUnresolvedApproval()) {
            return;
        }

        paymentIntentRepository
            .findTopByPaymentIdOrderByPaymentIntentIdDesc(payment.getPaymentId())
            .ifPresent(intent -> intent.markCanceled());

        payment.markCanceled();
        paymentRepository.save(payment);

        // 연결된 Order/RoomServiceOrder도 취소 처리
        paymentOrders.cancel(payment);
    }

    @Override
    public void failFromCallback(Integer paymentId, String merchantUid, String failCode, String failMessage) {
        Payment payment = getPaymentForCallback(paymentId, merchantUid);

        if (!payment.isAwaitingApproval() || payment.hasUnresolvedApproval()) {
            return;
        }

        paymentIntentRepository
            .findTopByPaymentIdOrderByPaymentIntentIdDesc(payment.getPaymentId())
            .ifPresent(intent -> intent.markApproveFail(
                blankToNull(failCode),
                trimMessage(failMessage),
                null
            ));

        payment.markFailed();
        paymentRepository.save(payment);
        paymentAttemptService.recordAttemptSt(payment.getPaymentId(), PaymentAttempt.AttemptSt.failed);
        notifyPaymentFailKor(payment, trimMessage(failMessage));

        // 연결된 Order/RoomServiceOrder도 실패 처리
        paymentOrders.fail(payment);
    }

    private PaymentResponse approveInternal(String requesterUserId, PaymentApproveRequest request) {
        if (request == null || request.getPaymentId() == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }

        // Commit the attempt before contacting the provider. Any later retry can safely read status.
        ApprovalPlan plan = freshApprovalTransaction(() -> startApproval(requesterUserId, request));
        if (plan.intentId() == null) {
            return plan.current();
        }
        CapturedPayment result = freshApprovalTransaction(() -> submitApproval(request, plan.intentId()));
        if (result.newlyCaptured() != null) {
            notifyCapturedPayment(result.newlyCaptured());
        }
        return result.response();
    }

    private <T> T freshApprovalTransaction(Supplier<T> phase) {
        return transactions.execute(status -> {
            // OpenEntityManagerInView can keep a payment from the preceding callback phase.
            entityManager.clear();
            return phase.get();
        });
    }

    private ApprovalPlan startApproval(String requesterUserId, PaymentApproveRequest request) {
        Payment payment = lockedPayment(request.getPaymentId());
        if (!hasText(requesterUserId)) {
            validateCallbackRequest(payment, request.getMerchantUid());
        }
        assertOwnership(requesterUserId, payment);

        if (ST_PAID.equalsIgnoreCase(payment.getPaymentSt()) || payment.hasUnresolvedApproval()) {
            return new ApprovalPlan(null, paymentResponse(payment));
        }
        if (ST_CANCELLED.equalsIgnoreCase(payment.getPaymentSt())) {
            throw new BusinessException(ErrorCode.PAYMENT_ALREADY_CANCELED);
        }
        if (!payment.isAwaitingApproval()) {
            throw new BusinessException(ErrorCode.PAYMENT_INVALID_TARGET);
        }

        paymentTargets.lockForSettlement(payment);
        PaymentIntent intent = latestIntent(payment.getPaymentId());
        String lookup = null;
        if ("NAVER".equalsIgnoreCase(payment.getProvider())) {
            lookup = request.getPgToken();
        } else if ("KAKAO".equalsIgnoreCase(payment.getProvider())) {
            lookup = intent.getProviderRefId();
        }
        if (("NAVER".equalsIgnoreCase(payment.getProvider()) || "KAKAO".equalsIgnoreCase(payment.getProvider()))
            && (!hasText(lookup) || lookup.length() > 100)) {
            throw new BusinessException(ErrorCode.PAYMENT_INVALID_TARGET);
        }
        payment.requestApproval(LocalDateTime.now(), lookup);
        paymentAttemptService.recordAttemptSt(payment.getPaymentId(), PaymentAttempt.AttemptSt.requested);
        return new ApprovalPlan(intent.getPaymentIntentId(), null);
    }

    private CapturedPayment submitApproval(PaymentApproveRequest request, Long claimedIntentId) {
        Payment payment = lockedPayment(request.getPaymentId());
        if (!payment.hasUnresolvedApproval()) {
            return new CapturedPayment(paymentResponse(payment), null);
        }
        PaymentIntent intent = latestIntent(payment.getPaymentId());
        if (!Objects.equals(intent.getPaymentIntentId(), claimedIntentId)) {
            return new CapturedPayment(paymentResponse(payment), null);
        }

        var targets = paymentTargets.lockForSettlement(payment);
        PaymentGateway gateway = paymentGatewayFactory.get(payment.getProvider());
        PaymentGatewayApproveResponse approval = gateway.approve(PaymentGatewayApproveRequest.builder()
            .paymentId(payment.getPaymentId())
            .userId(payment.getUserId())
            .providerRefId(intent.getProviderRefId())
            .pgToken(request.getPgToken())
            .paymentKey(request.getPaymentKey())
            .payToken(request.getPayToken())
            .orderId(payment.getMerchantUid())
            .amount(payment.getTotalPrice())
            .build());
        verifyApproveResultKor(payment, approval);

        String providerPaymentId = hasText(approval.getProviderPaymentId())
            ? approval.getProviderPaymentId() : intent.getProviderRefId();
        validateProviderPaymentIdKor(payment, providerPaymentId);
        intent.markApproveOk(approval.getPgApproveJson());
        paymentIntentRepository.save(intent);

        payment.updateProviderPaymentId(providerPaymentId);
        payment.markPaid(LocalDateTime.now(),
            approval.getCapturedPrice() == null ? payment.getTotalPrice() : approval.getCapturedPrice());
        paymentRepository.save(payment);
        targets.markPaid(payment.getPaymentId());
        paymentAttemptService.recordAttemptSt(payment.getPaymentId(), PaymentAttempt.AttemptSt.approved);
        return new CapturedPayment(paymentResponse(payment), payment);
    }

    private Payment lockedPayment(Integer paymentId) {
        return paymentRepository.findForUpdateById(paymentId)
            .orElseThrow(() -> new BusinessException(ErrorCode.PAYMENT_NOT_FOUND));
    }

    private PaymentIntent latestIntent(Integer paymentId) {
        return paymentIntentRepository.findTopByPaymentIdOrderByPaymentIntentIdDesc(paymentId)
            .orElseThrow(() -> new BusinessException(ErrorCode.PAYMENT_INVALID_TARGET));
    }

    private PaymentResponse paymentResponse(Payment payment) {
        return PaymentResponse.builder().paymentId(payment.getPaymentId()).paymentSt(payment.getPaymentSt())
            .paidAt(payment.getPaidAt()).build();
    }

    private void notifyCapturedPayment(Payment payment) {
        notifyPaymentSuccessKor(payment);
        if (!TARGET_TYPE_ORDER.equals(payment.getTargetType()) || payment.getTargetId() == null) {
            return;
        }
        try {
            for (var order : roomServiceOrderRepository.findByParentOrderId(payment.getTargetId())) {
                try {
                    roomServiceOrderService.notifyOrderPaid(order.getOrderId());
                } catch (Exception ex) {
                    log.warn("[ORDER][NOTIFY] orderId={} reason={}", order.getOrderId(), ex.getMessage());
                }
            }
        } catch (Exception ex) {
            log.warn("[ORDER][NOTIFY] paymentId={} reason={}", payment.getPaymentId(), ex.getMessage());
        }
    }

    private record ApprovalPlan(Long intentId, PaymentResponse current) {}
    private record CapturedPayment(PaymentResponse response, Payment newlyCaptured) {}

    @Override
    public void abandonByUser(String userId, Integer paymentId) {
        Payment payment = paymentRepository.findForUpdateById(paymentId)
            .orElseThrow(() -> new BusinessException(ErrorCode.PAYMENT_NOT_FOUND));

        assertOwnership(userId, payment);

        if (!payment.isAwaitingApproval() || payment.hasUnresolvedApproval()) {
            return;
        }

        paymentIntentRepository
            .findTopByPaymentIdOrderByPaymentIntentIdDesc(payment.getPaymentId())
            .ifPresent(intent -> intent.markCanceled());

        payment.markFailed();
        paymentRepository.save(payment);
        paymentAttemptService.recordAttemptSt(payment.getPaymentId(), PaymentAttempt.AttemptSt.failed);

        paymentOrders.fail(payment);
    }

    @Override
    public PaymentResponse retry(String userId, Integer paymentId) {
        if (paymentId == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }

        Payment payment = paymentRepository.findForUpdateById(paymentId)
            .orElseThrow(() -> new BusinessException(ErrorCode.PAYMENT_NOT_FOUND));

        assertOwnership(userId, payment);

        if (ST_PAID.equalsIgnoreCase(payment.getPaymentSt())) {
            throw new BusinessException(ErrorCode.PAYMENT_ALREADY_PAID);
        }

        checkCanReissue(payment);
        if (TARGET_TYPE_ORDER.equals(payment.getTargetType())) {
            // A terminal checkout has already released its inventory.
            paymentTargets.lockForSettlement(payment);
        }
        payment.markReady();
        paymentRepository.save(payment);
        notifyPaymentRetryKor(payment);

        return PaymentResponse.builder()
            .paymentId(payment.getPaymentId())
            .paymentSt(payment.getPaymentSt())
            .build();
    }

    private void checkChargesUnderReview(String userId, List<Integer> chargeIds) {
        paymentTargets.checkRentMonths(chargeIds);
        for (Payment payment : paymentRepository.findUnderReview(userId, TARGET_TYPE_MONTHLY_CHARGE)) {
            if (chargeIds.contains(payment.getTargetId()) || (isMonthlyBatchPayment(payment)
                && !java.util.Collections.disjoint(chargeIds, parseMonthlyBatchChargeIds(payment.getIdempotencyKey())))) {
                throw new BusinessException(ErrorCode.PAYMENT_REVIEW_REQUIRED);
            }
        }
    }

    private void checkCanReissue(Payment payment) {
        if (payment.hasUnresolvedApproval() || "disputed".equalsIgnoreCase(payment.getPaymentSt())) {
            throw new BusinessException(ErrorCode.PAYMENT_REVIEW_REQUIRED);
        }
        if (ST_CANCELLED.equalsIgnoreCase(payment.getPaymentSt()) && payment.getPaidAt() != null) {
            throw new BusinessException(ErrorCode.PAYMENT_ALREADY_CANCELED);
        }
    }

    private void validatePrepareRequest(PaymentPrepareRequest request) {
        if (request == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }

        if (request.getServiceGoodsId() == null || !hasText(request.getProvider())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }

        boolean hasOrder = request.getOrderId() != null;
        boolean hasCharge = request.getChargeId() != null;
        if (hasOrder == hasCharge) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
    }

    private PreparedTarget resolveTarget(String userId, PaymentPrepareRequest request) {
        if (request.getOrderId() != null) {
            Order order = orderRepository.findForPaymentUpdate(request.getOrderId())
                .orElseThrow(() -> new BusinessException(ErrorCode.ORDER_NOT_FOUND));

            if (!order.getUser().getUserId().equals(userId)) {
                throw new BusinessException(ErrorCode.ORDER_ACCESS_DENIED);
            }

            if (order.getOrderSt() != OrderStatus.ordered) {
                throw new BusinessException(ErrorCode.PAYMENT_ALREADY_PAID);
            }
            if (order.getTotalPrice() == null || order.getTotalPrice().signum() <= 0) {
                throw new BusinessException(ErrorCode.PAYMENT_INVALID_TARGET);
            }
            checkGatewayAmount(order.getTotalPrice());

            return new PreparedTarget(
                TARGET_TYPE_ORDER,
                order.getOrderId(),
                order.getTotalPrice(),
                "room-service"
            );
        }

        MonthlyCharge charge = monthlyChargeRepository.findById(request.getChargeId())
            .orElseThrow(() -> new BusinessException(ErrorCode.BILLING_CHARGE_NOT_FOUND));

        if (!contractRepository.existsByContractIdAndUser_UserId(charge.getContractId(), userId)) {
            throw new BusinessException(ErrorCode.PAYMENT_ACCESS_DENIED);
        }
        validateMonthlyChargeContractStatus(charge.getContractId());

        if (!MonthlyCharge.ST_UNPAID.equalsIgnoreCase(charge.getChargeSt())) {
            throw new BusinessException(ErrorCode.BILLING_CHARGE_ALREADY_PAID);
        }
        if (charge.getPaymentId() != null || charge.getPrice() == null || charge.getPrice().signum() <= 0) {
            throw new BusinessException(ErrorCode.PAYMENT_INVALID_TARGET);
        }

        checkGatewayAmount(charge.getPrice());
        checkChargesUnderReview(userId, List.of(charge.getChargeId()));
        return new PreparedTarget(
            TARGET_TYPE_MONTHLY_CHARGE,
            charge.getChargeId(),
            charge.getPrice(),
            "monthly-rent"
        );
    }

    private static void checkGatewayAmount(BigDecimal total) {
        if (total.compareTo(MAX_GATEWAY_AMOUNT) > 0) {
            throw new BusinessException(ErrorCode.PAYMENT_AMOUNT_TOO_LARGE);
        }
    }

    private void validateMonthlyChargeContractStatus(Integer contractId) {
        Contract contract = contractRepository.findById(contractId)
            .orElseThrow(() -> new BusinessException(ErrorCode.CONTRACT_NOT_FOUND));
        ContractStatus status = contract.getContractSt();
        if (status == null || status == ContractStatus.requested || status == ContractStatus.cancelled) {
            throw new BusinessException(ErrorCode.PAYMENT_INVALID_TARGET);
        }
    }

    private static String trimMessage(String message) {
        if (message == null || message.isBlank()) {
            return "결제 승인 실패";
        }
        return message.length() > 255 ? message.substring(0, 255) : message;
    }

    private static String blankToNull(String value) {
        return hasText(value) ? value : null;
    }

    private static String normalizeProvider(String provider) {
        if (!hasText(provider)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
        return provider.trim().toUpperCase(Locale.ROOT);
    }

    private static boolean sameProvider(String actualProvider, String expectedProvider) {
        if (!hasText(actualProvider) || !hasText(expectedProvider)) {
            return false;
        }
        return actualProvider.equalsIgnoreCase(expectedProvider);
    }

    private static BigDecimal resolveTaxExScopeAmount(BigDecimal requestedTaxEx, BigDecimal totalPrice) {
        if (totalPrice == null || totalPrice.signum() < 0) {
            throw new BusinessException(ErrorCode.PAYMENT_INVALID_TARGET);
        }
        if (requestedTaxEx == null) {
            return BigDecimal.ZERO;
        }
        if (requestedTaxEx.signum() < 0 || requestedTaxEx.compareTo(totalPrice) > 0
                || requestedTaxEx.stripTrailingZeros().scale() > 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
        return requestedTaxEx.setScale(0);
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (hasText(value)) {
                return value;
            }
        }
        return null;
    }

    private static List<Integer> normalizeChargeIds(List<Integer> ids) {
        if (ids == null || ids.isEmpty()) return List.of();
        return ids.stream().filter(id -> id != null && id > 0).distinct().sorted().toList();
    }

    private static String joinChargeIds(List<Integer> ids) {
        return String.join(",", ids.stream().map(String::valueOf).toList());
    }

    private PaymentPrepareResponse buildPrepareResponse(Payment payment) {
        PaymentIntent intent = paymentIntentRepository
            .findTopByPaymentIdOrderByPaymentIntentIdDesc(payment.getPaymentId())
            .orElse(null);

        return buildPrepareResponse(payment, intent);
    }

    private PaymentPrepareResponse buildPrepareResponse(Payment payment, PaymentIntent intent) {
        RedirectUrls redirectUrls = parseRedirectUrls(intent);

        return PaymentPrepareResponse.builder()
            .paymentId(payment.getPaymentId())
            .merchantUid(payment.getMerchantUid())
            .paymentSt(payment.getPaymentSt())
            .providerRefId(intent != null ? intent.getProviderRefId() : null)
            .redirectPcUrl(redirectUrls.redirectPcUrl())
            .redirectMobileUrl(redirectUrls.redirectMobileUrl())
            .redirectAppUrl(redirectUrls.redirectAppUrl())
            .build();
    }

    private Payment getPaymentForCallback(Integer paymentId, String merchantUid) {
        if (paymentId == null || !hasText(merchantUid)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }

        Payment payment = paymentRepository.findForUpdateById(paymentId)
            .orElseThrow(() -> new BusinessException(ErrorCode.PAYMENT_NOT_FOUND));
        validateCallbackRequest(payment, merchantUid);
        return payment;
    }

    private void validateCallbackRequest(Payment payment, String merchantUid) {
        if (!hasText(merchantUid) || !merchantUid.equals(payment.getMerchantUid())) {
            throw new BusinessException(ErrorCode.PAYMENT_ACCESS_DENIED);
        }
    }

    private void assertOwnership(String requesterUserId, Payment payment) {
        if (!hasText(requesterUserId)) {
            return;
        }
        if (!requesterUserId.equals(payment.getUserId())) {
            throw new BusinessException(ErrorCode.PAYMENT_ACCESS_DENIED);
        }
    }

    private void validateServiceGoodsMapping(Integer serviceGoodsId, String targetType) {
        ServiceGoods serviceGoods = serviceGoodsRepository.findById(serviceGoodsId)
            .orElseThrow(() -> new BusinessException(ErrorCode.PAYMENT_INVALID_TARGET));

        if (serviceGoods.getIsActive() != null && serviceGoods.getIsActive() == 0) {
            throw new BusinessException(ErrorCode.PAYMENT_INVALID_TARGET);
        }

        String goodsCd = blankToNull(serviceGoods.getServiceGoodsCd());
        if (!hasText(goodsCd)) {
            return;
        }

        String normalizedCd = goodsCd.toLowerCase();
        if (TARGET_TYPE_ORDER.equals(targetType) && TARGET_TYPE_MONTHLY_CHARGE.equals(normalizedCd)) {
            throw new BusinessException(ErrorCode.PAYMENT_INVALID_TARGET);
        }
        if (TARGET_TYPE_MONTHLY_CHARGE.equals(targetType) && TARGET_TYPE_ORDER.equals(normalizedCd)) {
            throw new BusinessException(ErrorCode.PAYMENT_INVALID_TARGET);
        }
    }

    private void verifyApproveResult(Payment payment, PaymentGatewayApproveResponse gwRes) {
        if (gwRes == null || !isApprovedStatus(gwRes.getGatewayStatus())) {
            throw new BusinessException(ErrorCode.PAYMENT_GATEWAY_ERROR);
        }
        if (!hasText(gwRes.getProviderPaymentId())) {
            throw new BusinessException(ErrorCode.PAYMENT_GATEWAY_ERROR);
        }
        if (hasText(gwRes.getMerchantUid()) && !payment.getMerchantUid().equals(gwRes.getMerchantUid())) {
            safeNotifyAdmins(
                NotificationType.PAY_STATUS_MISMATCH.name(),
                "결제 상태 불일치(merchantUid). paymentId=" + payment.getPaymentId()
                    + ", expected=" + payment.getMerchantUid()
                    + ", actual=" + gwRes.getMerchantUid(),
                payment.getUserId(),
                payment.getPaymentId(),
                "/admin/payments/" + payment.getPaymentId()
            );
            throw new BusinessException(ErrorCode.PAYMENT_INVALID_TARGET);
        }
        if (gwRes.getCapturedPrice() != null
            && payment.getTotalPrice() != null
            && payment.getTotalPrice().compareTo(gwRes.getCapturedPrice()) != 0) {
            safeNotifyAdmins(
                NotificationType.PAY_STATUS_MISMATCH.name(),
                "결제 상태 불일치(amount). paymentId=" + payment.getPaymentId()
                    + ", expected=" + payment.getTotalPrice()
                    + ", actual=" + gwRes.getCapturedPrice(),
                payment.getUserId(),
                payment.getPaymentId(),
                "/admin/payments/" + payment.getPaymentId()
            );
            throw new BusinessException(ErrorCode.PAYMENT_INVALID_TARGET);
        }
        if (hasText(gwRes.getCurrency())
            && hasText(payment.getCurrency())
            && !payment.getCurrency().equalsIgnoreCase(gwRes.getCurrency())) {
            safeNotifyAdmins(
                NotificationType.PAY_STATUS_MISMATCH.name(),
                "결제 상태 불일치(currency). paymentId=" + payment.getPaymentId()
                    + ", expected=" + payment.getCurrency()
                    + ", actual=" + gwRes.getCurrency(),
                payment.getUserId(),
                payment.getPaymentId(),
                "/admin/payments/" + payment.getPaymentId()
            );
            throw new BusinessException(ErrorCode.PAYMENT_INVALID_TARGET);
        }
    }

    private void validateProviderPaymentId(Payment payment, String providerPaymentId) {
        if (!hasText(providerPaymentId)) {
            throw new BusinessException(ErrorCode.PAYMENT_GATEWAY_ERROR);
        }
        if (hasText(payment.getProviderPaymentId()) && !payment.getProviderPaymentId().equals(providerPaymentId)) {
            safeNotifyAdmins(
                NotificationType.PAY_DUPLICATE.name(),
                "결제 거래번호 충돌 감지. paymentId=" + payment.getPaymentId()
                    + ", provider=" + payment.getProvider()
                    + ", existingProviderPaymentId=" + payment.getProviderPaymentId()
                    + ", requestedProviderPaymentId=" + providerPaymentId,
                payment.getUserId(),
                payment.getPaymentId(),
                "/admin/payments/" + payment.getPaymentId()
            );
            throw new BusinessException(ErrorCode.PAYMENT_GATEWAY_ERROR);
        }

        Payment existing = paymentRepository
            .findByProviderAndProviderPaymentId(payment.getProvider(), providerPaymentId)
            .orElse(null);

        if (existing != null && !Objects.equals(existing.getPaymentId(), payment.getPaymentId())) {
            safeNotifyAdmins(
                NotificationType.PAY_DUPLICATE.name(),
                "중복 결제 감지. paymentId=" + payment.getPaymentId()
                    + ", duplicatePaymentId=" + existing.getPaymentId()
                    + ", provider=" + payment.getProvider()
                    + ", providerPaymentId=" + providerPaymentId,
                payment.getUserId(),
                payment.getPaymentId(),
                "/admin/payments/" + payment.getPaymentId()
            );
            throw new BusinessException(ErrorCode.PAYMENT_GATEWAY_ERROR);
        }
    }

    private static boolean isApprovedStatus(String status) {
        if (!hasText(status)) {
            return false;
        }
        String normalized = status.trim().toUpperCase();
        return "APPROVED".equals(normalized)
            || "DONE".equals(normalized)
            || "PAID".equals(normalized)
            || "SUCCESS".equals(normalized)
            || "COMPLETED".equals(normalized);
    }

    private RedirectUrls parseRedirectUrls(PaymentIntent intent) {
        if (intent == null) {
            return new RedirectUrls(null, null, null);
        }

        String fallbackApp = intent.getAppSchemeUrl();
        String redirectPcUrl = null;
        String redirectMobileUrl = null;
        String redirectAppUrl = fallbackApp;

        if (hasText(intent.getPgReadyJson())) {
            try {
                JsonNode json = objectMapper.readTree(intent.getPgReadyJson());
                redirectPcUrl = firstText(json,
                    "redirectPcUrl",
                    "next_redirect_pc_url",
                    "nextRedirectPcUrl",
                    "paymentPageUrl");
                redirectMobileUrl = firstText(json,
                    "redirectMobileUrl",
                    "next_redirect_mobile_url",
                    "nextRedirectMobileUrl",
                    "mobileAppUrl");
                String parsedApp = firstText(json,
                    "redirectAppUrl",
                    "next_redirect_app_url",
                    "nextRedirectAppUrl",
                    "appSchemeUrl",
                    "android_app_scheme",
                    "ios_app_scheme");
                if (hasText(parsedApp)) {
                    redirectAppUrl = parsedApp;
                }
            } catch (Exception ignored) {
                // fallback to app_scheme_url only
            }
        }

        if (!hasText(redirectPcUrl) && hasText(redirectAppUrl)) {
            redirectPcUrl = redirectAppUrl;
        }
        if (!hasText(redirectMobileUrl) && hasText(redirectAppUrl)) {
            redirectMobileUrl = redirectAppUrl;
        }

        return new RedirectUrls(redirectPcUrl, redirectMobileUrl, redirectAppUrl);
    }

    private static String firstText(JsonNode node, String... candidates) {
        for (String candidate : candidates) {
            JsonNode value = node.get(candidate);
            if (value != null && value.isTextual() && hasText(value.asText())) {
                return value.asText();
            }
        }
        return null;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private String resolveAppBaseUrl() {
        if (!hasText(appBaseUrl)) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR);
        }
        String trimmed = appBaseUrl.trim();
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }

    private void verifyApproveResultKor(Payment payment, PaymentGatewayApproveResponse gwRes) {
        if (gwRes == null || !isApprovedStatus(gwRes.getGatewayStatus())) {
            throw new BusinessException(ErrorCode.PAYMENT_GATEWAY_ERROR);
        }
        if (!hasText(gwRes.getProviderPaymentId())) {
            throw new BusinessException(ErrorCode.PAYMENT_GATEWAY_ERROR);
        }
        if (hasText(gwRes.getMerchantUid()) && !payment.getMerchantUid().equals(gwRes.getMerchantUid())) {
            safeNotifyAdmins(
                NotificationType.PAY_STATUS_MISMATCH.name(),
                "결제 상태 불일치 감지(merchantUid). paymentId=" + payment.getPaymentId()
                    + ", 예상값=" + payment.getMerchantUid()
                    + ", 실제값=" + gwRes.getMerchantUid(),
                payment.getUserId(),
                payment.getPaymentId(),
                "/admin/payments/" + payment.getPaymentId()
            );
            throw new BusinessException(ErrorCode.PAYMENT_INVALID_TARGET);
        }
        if (gwRes.getCapturedPrice() != null
            && payment.getTotalPrice() != null
            && payment.getTotalPrice().compareTo(gwRes.getCapturedPrice()) != 0) {
            safeNotifyAdmins(
                NotificationType.PAY_STATUS_MISMATCH.name(),
                "결제 상태 불일치 감지(amount). paymentId=" + payment.getPaymentId()
                    + ", 예상값=" + payment.getTotalPrice()
                    + ", 실제값=" + gwRes.getCapturedPrice(),
                payment.getUserId(),
                payment.getPaymentId(),
                "/admin/payments/" + payment.getPaymentId()
            );
            throw new BusinessException(ErrorCode.PAYMENT_INVALID_TARGET);
        }
        if (hasText(gwRes.getCurrency())
            && hasText(payment.getCurrency())
            && !payment.getCurrency().equalsIgnoreCase(gwRes.getCurrency())) {
            safeNotifyAdmins(
                NotificationType.PAY_STATUS_MISMATCH.name(),
                "결제 상태 불일치 감지(currency). paymentId=" + payment.getPaymentId()
                    + ", 예상값=" + payment.getCurrency()
                    + ", 실제값=" + gwRes.getCurrency(),
                payment.getUserId(),
                payment.getPaymentId(),
                "/admin/payments/" + payment.getPaymentId()
            );
            throw new BusinessException(ErrorCode.PAYMENT_INVALID_TARGET);
        }
    }

    private void validateProviderPaymentIdKor(Payment payment, String providerPaymentId) {
        if (!hasText(providerPaymentId)) {
            throw new BusinessException(ErrorCode.PAYMENT_GATEWAY_ERROR);
        }
        if (hasText(payment.getProviderPaymentId()) && !payment.getProviderPaymentId().equals(providerPaymentId)) {
            safeNotifyAdmins(
                NotificationType.PAY_DUPLICATE.name(),
                "결제 거래번호 충돌 감지. paymentId=" + payment.getPaymentId()
                    + ", provider=" + payment.getProvider()
                    + ", existingProviderPaymentId=" + payment.getProviderPaymentId()
                    + ", requestedProviderPaymentId=" + providerPaymentId,
                payment.getUserId(),
                payment.getPaymentId(),
                "/admin/payments/" + payment.getPaymentId()
            );
            throw new BusinessException(ErrorCode.PAYMENT_GATEWAY_ERROR);
        }

        Payment existing = paymentRepository
            .findByProviderAndProviderPaymentId(payment.getProvider(), providerPaymentId)
            .orElse(null);

        if (existing != null && !Objects.equals(existing.getPaymentId(), payment.getPaymentId())) {
            safeNotifyAdmins(
                NotificationType.PAY_DUPLICATE.name(),
                "중복 결제가 감지되었습니다. paymentId=" + payment.getPaymentId()
                    + ", duplicatePaymentId=" + existing.getPaymentId()
                    + ", provider=" + payment.getProvider()
                    + ", providerPaymentId=" + providerPaymentId,
                payment.getUserId(),
                payment.getPaymentId(),
                "/admin/payments/" + payment.getPaymentId()
            );
            throw new BusinessException(ErrorCode.PAYMENT_GATEWAY_ERROR);
        }
    }

    private void notifyPaymentSuccessKor(Payment payment) {
        if (payment == null || !hasText(payment.getUserId())) {
            return;
        }
        String msg = "결제가 완료되었습니다. (paymentId=" + payment.getPaymentId()
            + ", 결제금액=" + payment.getCapturedPrice() + "원)";
        safeNotifyUser(payment.getUserId(), NotificationType.PAY_OK.name(), msg, payment.getPaymentId());
    }

    private void notifyPaymentFailKor(Payment payment, String reason) {
        if (payment == null || !hasText(payment.getUserId())) {
            return;
        }
        String failReason = hasText(reason) ? " 사유: " + reason : "";
        String msg = "결제에 실패했습니다. 다시 시도해 주세요. (paymentId=" + payment.getPaymentId() + ")" + failReason;
        safeNotifyUser(payment.getUserId(), NotificationType.PAY_FAIL.name(), msg, payment.getPaymentId());
    }

    private void notifyPaymentRetryKor(Payment payment) {
        if (payment == null || !hasText(payment.getUserId())) {
            return;
        }
        String msg = "결제를 다시 시도합니다. (paymentId=" + payment.getPaymentId() + ")";
        safeNotifyUser(payment.getUserId(), NotificationType.PAY_RETRY.name(), msg, payment.getPaymentId());
    }

    private void notifyPaymentSuccess(Payment payment) {
        if (payment == null || !hasText(payment.getUserId())) {
            return;
        }
        String msg = "결제가 완료되었습니다. (paymentId=" + payment.getPaymentId()
            + ", 금액=" + payment.getCapturedPrice() + "원)";
        safeNotifyUser(payment.getUserId(), NotificationType.PAY_OK.name(), msg, payment.getPaymentId());
    }

    private void notifyPaymentFail(Payment payment, String reason) {
        if (payment == null || !hasText(payment.getUserId())) {
            return;
        }
        String failReason = hasText(reason) ? " 사유: " + reason : "";
        String msg = "결제에 실패했습니다. 다시 시도해주세요. (paymentId=" + payment.getPaymentId() + ")" + failReason;
        safeNotifyUser(payment.getUserId(), NotificationType.PAY_FAIL.name(), msg, payment.getPaymentId());
    }

    private void notifyPaymentRetry(Payment payment) {
        if (payment == null || !hasText(payment.getUserId())) {
            return;
        }
        String msg = "결제를 다시 시도합니다. (paymentId=" + payment.getPaymentId() + ")";
        safeNotifyUser(payment.getUserId(), NotificationType.PAY_RETRY.name(), msg, payment.getPaymentId());
    }

    private void safeNotifyUser(String receiverId, String code, String message, Integer paymentId) {
        try {
            notificationService.notifyUser(
                receiverId,
                code,
                message,
                null,
                TargetType.payment,
                paymentId,
                "/payments/" + paymentId
            );
        } catch (Exception e) {
            log.warn("[PAYMENT][NOTIFY] failed code={} paymentId={} reason={}",
                code, paymentId, trimMessage(e.getMessage()));
        }
    }

    private void safeNotifyAdmins(
        String code,
        String message,
        String senderId,
        Integer paymentId,
        String urlPath
    ) {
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
            log.warn("[PAYMENT][NOTIFY][ADMIN] failed code={} paymentId={} reason={}",
                code, paymentId, trimMessage(e.getMessage()));
        }
    }

    private record PreparedTarget(
        String targetType,
        Integer targetId,
        BigDecimal totalPrice,
        String itemName
    ) {
    }

    private record RedirectUrls(
        String redirectPcUrl,
        String redirectMobileUrl,
        String redirectAppUrl
    ) {
    }
}
