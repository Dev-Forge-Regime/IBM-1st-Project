package org.myweb.uniplace.domain.payment.application;

import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.myweb.uniplace.domain.billing.domain.entity.MonthlyCharge;
import org.myweb.uniplace.domain.billing.repository.MonthlyChargeRepository;
import org.myweb.uniplace.domain.commerce.application.ProductService;
import org.myweb.uniplace.domain.commerce.domain.entity.Order;
import org.myweb.uniplace.domain.commerce.domain.entity.OrderItem;
import org.myweb.uniplace.domain.commerce.repository.OrderRepository;
import org.myweb.uniplace.domain.notification.application.NotificationService;
import org.myweb.uniplace.domain.notification.domain.enums.NotificationType;
import org.myweb.uniplace.domain.notification.domain.enums.TargetType;
import org.myweb.uniplace.domain.payment.api.dto.request.AdminOrderRefundRequest;
import org.myweb.uniplace.domain.payment.api.dto.request.PaymentRefundRequest;
import org.myweb.uniplace.domain.payment.api.dto.response.PaymentRefundResponse;
import org.myweb.uniplace.domain.payment.application.gateway.PaymentGatewayFactory;
import org.myweb.uniplace.domain.payment.application.gateway.dto.PaymentGatewayRefundRequest;
import org.myweb.uniplace.domain.payment.application.gateway.dto.PaymentGatewayRefundResponse;
import org.myweb.uniplace.domain.payment.domain.entity.Payment;
import org.myweb.uniplace.domain.payment.domain.entity.PaymentRefund;
import org.myweb.uniplace.domain.payment.repository.PaymentRefundRepository;
import org.myweb.uniplace.domain.payment.repository.PaymentRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class RefundServiceImpl implements RefundService {
    private static final Logger log = LoggerFactory.getLogger(RefundServiceImpl.class);

    private static final String ST_PAID = "paid";
    private static final String TARGET_TYPE_ORDER = "order";
    private static final String TARGET_TYPE_MONTHLY_CHARGE = "monthly_charge";

    private final PaymentRepository paymentRepository;
    private final PaymentRefundRepository paymentRefundRepository;
    private final PaymentGatewayFactory paymentGatewayFactory;
    private final OrderRepository orderRepository;
    private final MonthlyChargeRepository monthlyChargeRepository;
    private final NotificationService notificationService;
    private final ProductService productService;
    private final TransactionTemplate transactions;
    private final EntityManager entityManager;

    public RefundServiceImpl(PaymentRepository paymentRepository, PaymentRefundRepository paymentRefundRepository,
                             PaymentGatewayFactory paymentGatewayFactory, OrderRepository orderRepository,
                             MonthlyChargeRepository monthlyChargeRepository, NotificationService notificationService,
                             ProductService productService, PlatformTransactionManager manager, EntityManager entityManager) {
        this.paymentRepository = paymentRepository;
        this.paymentRefundRepository = paymentRefundRepository;
        this.paymentGatewayFactory = paymentGatewayFactory;
        this.orderRepository = orderRepository;
        this.monthlyChargeRepository = monthlyChargeRepository;
        this.notificationService = notificationService;
        this.productService = productService;
        this.entityManager = entityManager;
        this.transactions = new TransactionTemplate(manager);
        transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Override
    public PaymentRefundResponse refund(String userId, PaymentRefundRequest request) {
        if (userId == null || userId.isBlank()) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        if (request == null || request.getPaymentId() == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }

        return refund(new RefundCommand(request.getPaymentId(), userId, request.getRefundPrice(),
            request.getRefundReason(), null));
    }

    @Override
    public PaymentRefundResponse refundAsAdmin(Integer paymentId, BigDecimal requestedPrice, String reason) {
        return refund(new RefundCommand(paymentId, null, requestedPrice, reason, null));
    }

    @Override
    public PaymentRefundResponse refundOrderAsAdmin(Integer paymentId, AdminOrderRefundRequest request) {
        if (request == null || !hasText(request.getRefundReason())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
        return refund(new RefundCommand(paymentId, null, null, request.getRefundReason(), request));
    }

    private PaymentRefundResponse refund(RefundCommand command) {
        RefundStart start = inTransaction(() -> startRefund(command));
        RefundResult result = start.result();
        if (start.receiptId() != null) {
            if (start.dispatch()) {
                // The first commit reserves the refund. A lost response leaves the reservation in place.
                inTransaction(() -> {
                    confirmKakaoRefund(command, start.receiptId());
                    return null;
                });
            }
            result = inTransaction(() -> settleKakaoRefund(command, start.receiptId()));
        }
        if (result.newlySettled() != null) {
            notifyRefundDone(result.newlySettled(), result.amount());
        }
        return result.response();
    }

    private <T> T inTransaction(Supplier<T> phase) {
        return transactions.execute(status -> {
            // Each phase must read its own committed receipt even with OpenEntityManagerInView.
            entityManager.clear();
            return phase.get();
        });
    }

    private RefundStart startRefund(RefundCommand command) {
        Payment payment = lockPayment(command);
        if ("KAKAO".equalsIgnoreCase(payment.getProvider())) {
            var existing = paymentRefundRepository.findByPaymentIdAndRefundStAndRequestFingerprintIsNotNull(
                payment.getPaymentId(), PaymentRefund.RefundSt.requested);
            if (existing.isPresent()) {
                PaymentRefund receipt = existing.get();
                var plan = prepare(payment, command);
                matchReceipt(receipt, command, plan);
                if (receipt.getGatewayConfirmedAt() == null) {
                    confirmFromHistory(payment, plan, receipt);
                }
                return new RefundStart(receipt.getRefundId(), false, null);
            }
            var plan = prepare(payment, command);
            PaymentRefund receipt = paymentRefundRepository.save(PaymentRefund.builder()
                .paymentId(payment.getPaymentId())
                .refundPrice(plan.amount())
                .refundSt(PaymentRefund.RefundSt.requested)
                .refundReason(command.reason())
                .requestFingerprint(fingerprint(command, plan))
                .build());
            return new RefundStart(receipt.getRefundId(), true, null);
        }
        var plan = prepare(payment, command);
        var request = gatewayRequest(payment, plan, command.reason(), null);
        confirmRefund(payment, request);
        return new RefundStart(null, false, settle(payment, plan, PaymentRefund.builder()
            .paymentId(payment.getPaymentId()).refundPrice(plan.amount()).refundReason(command.reason()).build()));
    }

    private void confirmKakaoRefund(RefundCommand command, Integer receiptId) {
        Payment payment = lockPayment(command);
        PaymentRefund receipt = paymentRefundRepository.findById(receiptId).orElseThrow();
        var plan = prepare(payment, command);
        matchReceipt(receipt, command, plan);
        confirmRefund(payment, gatewayRequest(payment, plan, receipt.getRefundReason(), receipt));
        receipt.markGatewayConfirmed(LocalDateTime.now());
    }

    private void confirmFromHistory(Payment payment, RefundPlan plan, PaymentRefund receipt) {
        var request = gatewayRequest(payment, plan, receipt.getRefundReason(), receipt);
        boolean confirmed;
        try {
            confirmed = paymentGatewayFactory.get(payment.getProvider()).hasConfirmedRefund(request);
        } catch (RuntimeException e) {
            log.warn("[PAYMENT] refund lookup failed paymentId={} type={}", payment.getPaymentId(), e.getClass().getSimpleName());
            throw new BusinessException(ErrorCode.PAYMENT_REVIEW_REQUIRED);
        }
        if (!confirmed) {
            throw new BusinessException(ErrorCode.PAYMENT_REVIEW_REQUIRED);
        }
        receipt.markGatewayConfirmed(LocalDateTime.now());
    }

    private RefundResult settleKakaoRefund(RefundCommand command, Integer receiptId) {
        Payment payment = lockPayment(command);
        PaymentRefund receipt = paymentRefundRepository.findById(receiptId).orElseThrow();
        if (receipt.getRefundSt() == PaymentRefund.RefundSt.done) {
            return new RefundResult(refundResponse(payment, receipt), null, null);
        }
        if (receipt.getGatewayConfirmedAt() == null) {
            throw new BusinessException(ErrorCode.PAYMENT_REVIEW_REQUIRED);
        }
        var plan = prepare(payment, command);
        matchReceipt(receipt, command, plan);
        return settle(payment, plan, receipt);
    }

    private Payment lockPayment(RefundCommand command) {
        Payment payment = paymentRepository.findForUpdateById(command.paymentId())
            .orElseThrow(() -> new BusinessException(ErrorCode.PAYMENT_NOT_FOUND));
        if (command.ownerId() != null && !command.ownerId().equals(payment.getUserId())) {
            throw new BusinessException(ErrorCode.PAYMENT_ACCESS_DENIED);
        }
        return payment;
    }

    private RefundPlan prepare(Payment payment, RefundCommand command) {
        if (!ST_PAID.equalsIgnoreCase(payment.getPaymentSt())) {
            throw new BusinessException(ErrorCode.PAYMENT_REFUND_NOT_ALLOWED);
        }
        if (command.reason() != null && command.reason().codePointCount(0, command.reason().length()) > 255) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
        if (!hasText(payment.getProvider()) || !hasText(payment.getProviderPaymentId())) {
            throw new BusinessException(ErrorCode.PAYMENT_GATEWAY_ERROR);
        }

        BigDecimal captured = payment.getCapturedPrice() != null ? payment.getCapturedPrice() : payment.getTotalPrice();
        BigDecimal outstanding = outstandingAmount(payment, captured);
        var selection = command.orderRequest() == null ? null : orderRefundSelection(payment, command.orderRequest());
        BigDecimal requestedPrice = selection == null ? command.requestedPrice() : selection.amount();
        BigDecimal refundPrice = requestedPrice == null ? outstanding : requestedPrice;
        if (refundPrice.signum() <= 0 || refundPrice.stripTrailingZeros().scale() > 0
                || refundPrice.compareTo(outstanding) > 0) {
            throw new BusinessException(ErrorCode.PAYMENT_REFUND_INVALID_AMOUNT);
        }
        if (refundPrice.compareTo(outstanding) == 0 && TARGET_TYPE_ORDER.equals(payment.getTargetType())) {
            orderRepository.findForPaymentUpdate(payment.getTargetId())
                .orElseThrow(() -> new BusinessException(ErrorCode.ORDER_NOT_FOUND));
        }
        return new RefundPlan(captured, outstanding, refundPrice,
            selection == null ? List.of() : selection.items(),
            selection != null && command.orderRequest().isRestoreStock());
    }

    private OrderSelection orderRefundSelection(Payment payment, AdminOrderRefundRequest request) {
        if (!TARGET_TYPE_ORDER.equals(payment.getTargetType()) || payment.getTargetId() == null) {
            throw new BusinessException(ErrorCode.ORDER_NOT_FOUND);
        }
        Order order = orderRepository.findByIdWithItems(payment.getTargetId())
            .orElseThrow(() -> new BusinessException(ErrorCode.ORDER_NOT_FOUND));
        List<OrderItem> allItems = order.getOrderItems();
        var requestedItems = request.getRefundItems();
        boolean fullOrder = requestedItems == null || requestedItems.isEmpty();
        if (fullOrder && request.isRestoreStock() && paymentRefundRepository.hasRefundWithoutItems(
                payment.getPaymentId(), PaymentRefund.RefundSt.done)) {
            // Earlier monetary refunds do not identify the quantities already restored.
            throw new BusinessException(ErrorCode.PAYMENT_REFUND_INVALID_AMOUNT);
        }

        var refunded = paymentRefundRepository.confirmedItemQuantities(payment.getPaymentId());
        var available = allItems.stream().collect(Collectors.toMap(OrderItem::getOrderItemId, item ->
            (int) Math.max(0, item.getOrderQuantity() - refunded.getOrDefault(item.getOrderItemId(), 0L))));
        var quantities = new HashMap<Integer, Integer>();
        if (fullOrder) {
            available.forEach((itemId, remaining) -> {
                if (remaining > 0) quantities.put(itemId, remaining);
            });
        } else {
            for (var selected : requestedItems) {
                if (selected == null) continue;
                Integer itemId = selected.getOrderItemId();
                Integer remaining = available.get(itemId);
                if (remaining == null || quantities.containsKey(itemId)) continue;
                int quantity = selected.getQuantity() == null ? remaining : selected.getQuantity();
                if (quantity <= 0 || quantity > remaining) {
                    throw new BusinessException(ErrorCode.PAYMENT_REFUND_INVALID_AMOUNT);
                }
                quantities.put(itemId, quantity);
            }
        }
        var items = allItems.stream()
            .filter(item -> quantities.containsKey(item.getOrderItemId()))
            .sorted(Comparator.comparing(OrderItem::getOrderItemId))
            .map(item -> new RefundItem(item.getOrderItemId(), item.getProduct().getProdId(), item.getBuildingId(),
                quantities.get(item.getOrderItemId()), fullOrder ? BigDecimal.ZERO : item.getOrderPrice()
                    .divide(BigDecimal.valueOf(item.getOrderQuantity()), 0, RoundingMode.DOWN)))
            .toList();
        BigDecimal amount = fullOrder ? null : items.stream()
            .map(item -> item.unitPrice().multiply(BigDecimal.valueOf(item.quantity())))
            .reduce(BigDecimal.ZERO, BigDecimal::add);
        return new OrderSelection(amount, items);
    }

    private RefundResult settle(Payment payment, RefundPlan plan, PaymentRefund refund) {
        boolean fullyRefunded = plan.amount().compareTo(plan.outstanding()) == 0;
        Order order = null;
        if (fullyRefunded && TARGET_TYPE_ORDER.equals(payment.getTargetType())) {
            order = orderRepository.findForPaymentUpdate(payment.getTargetId())
                .orElseThrow(() -> new BusinessException(ErrorCode.ORDER_NOT_FOUND));
        }
        List<MonthlyCharge> charges = fullyRefunded && TARGET_TYPE_MONTHLY_CHARGE.equals(payment.getTargetType())
            ? monthlyChargeRepository.findByPaymentIdOrderByChargeIdAsc(payment.getPaymentId()) : List.of();

        refund.markDone(LocalDateTime.now());
        refund.recordItemQuantities(plan.items().stream()
            .collect(Collectors.toMap(RefundItem::orderItemId, RefundItem::quantity)));
        paymentRefundRepository.save(refund);

        if (fullyRefunded) {
            payment.markCanceled();
            if (order != null && (order.getPaymentId() == null || Objects.equals(order.getPaymentId(), payment.getPaymentId()))) {
                order.markRefunded(payment.getPaymentId());
            }
            charges.forEach(MonthlyCharge::markUnpaid);
        }
        if (plan.restoreStock()) {
            plan.items().stream().filter(item -> item.buildingId() != null)
                .sorted(Comparator.comparing(RefundItem::productId).thenComparing(RefundItem::buildingId))
                .forEach(item -> productService.restoreBuildingStock(item.productId(), item.buildingId(), item.quantity()));
        }
        return new RefundResult(refundResponse(payment, refund), payment, plan.amount());
    }

    private PaymentRefundResponse refundResponse(Payment payment, PaymentRefund refund) {
        return PaymentRefundResponse.builder()
            .paymentId(payment.getPaymentId())
            .refundId(refund.getRefundId())
            .paymentSt(payment.getPaymentSt())
            .build();
    }

    private void matchReceipt(PaymentRefund receipt, RefundCommand command, RefundPlan plan) {
        if (!fingerprint(command, plan).equals(receipt.getRequestFingerprint())) {
            throw new BusinessException(ErrorCode.PAYMENT_REVIEW_REQUIRED);
        }
    }

    private String fingerprint(RefundCommand command, RefundPlan plan) {
        var order = command.orderRequest();
        String kind = order != null ? "order:" + order.isRestoreStock()
            : command.ownerId() == null ? "admin" : "owner";
        StringBuilder key = new StringBuilder(kind).append('|').append(plan.amount().toBigIntegerExact())
            .append('|').append(plan.outstanding().toBigIntegerExact());
        for (var item : plan.items()) {
            key.append('|').append(item.orderItemId()).append(':').append(item.productId())
                .append(':').append(item.buildingId()).append(':').append(item.quantity());
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(key.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private PaymentGatewayRefundRequest gatewayRequest(Payment payment, RefundPlan plan, String reason, PaymentRefund receipt) {
        String key = receipt != null ? "uniplace-refund-" + receipt.getRefundId() + "-" + receipt.getRequestFingerprint()
            : "refund-" + payment.getPaymentId() + "-" + plan.outstanding().toBigIntegerExact()
                + "-" + plan.amount().toBigIntegerExact();
        return PaymentGatewayRefundRequest.builder()
            .paymentId(payment.getPaymentId())
            .userId(payment.getUserId())
            .providerPaymentId(payment.getProviderPaymentId())
            .orderNo(payment.getMerchantUid())
            .refundPrice(plan.amount())
            .refundReason(reason)
            .refundablePrice(plan.outstanding())
            .idempotencyKey(key)
            .originalTotalPrice(plan.captured())
            .originalTaxScopePrice(payment.getTaxScopePrice())
            .originalTaxExScopePrice(payment.getTaxExScopePrice())
            .originalEnvironmentDepositAmount(BigDecimal.ZERO)
            .build();
    }

    private void confirmRefund(Payment payment, PaymentGatewayRefundRequest request) {
        PaymentGatewayRefundResponse result;
        try {
            result = paymentGatewayFactory.get(payment.getProvider()).refund(request);
        } catch (RuntimeException e) {
            log.warn("[PAYMENT] refund gateway failed paymentId={} type={}", payment.getPaymentId(), e.getClass().getSimpleName());
            throw new BusinessException(ErrorCode.PAYMENT_GATEWAY_ERROR);
        }
        if (result == null || !result.isSuccess() || result.getConfirmedRefundPrice() == null
                || result.getConfirmedRefundPrice().compareTo(request.getRefundPrice()) != 0) {
            throw new BusinessException(ErrorCode.PAYMENT_GATEWAY_ERROR);
        }
    }

    private BigDecimal outstandingAmount(Payment payment, BigDecimal captured) {
        var totals = paymentRefundRepository.findTotals(List.of(payment.getPaymentId()), PaymentRefund.RefundSt.done);
        BigDecimal refunded = totals.isEmpty() ? BigDecimal.ZERO : totals.getFirst().getAmount();
        if (captured == null || refunded == null || refunded.signum() < 0) {
            throw new BusinessException(ErrorCode.PAYMENT_REFUND_INVALID_AMOUNT);
        }
        return captured.subtract(refunded);
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private void notifyRefundDone(Payment payment, BigDecimal refundPrice) {
        if (payment == null || !hasText(payment.getUserId())) {
            return;
        }
        try {
            notificationService.notifyUser(
                payment.getUserId(),
                NotificationType.PAY_REFUND.name(),
                "환불이 완료되었습니다. (paymentId=" + payment.getPaymentId()
                    + ", 환불금액=" + refundPrice + "원)",
                null,
                TargetType.payment,
                payment.getPaymentId(),
                "/payments/" + payment.getPaymentId()
            );
        } catch (Exception e) {
            log.warn("[PAYMENT][NOTIFY] refund notify failed paymentId={} reason={}",
                payment.getPaymentId(), e.getClass().getSimpleName());
        }
    }

    private record RefundCommand(Integer paymentId, String ownerId, BigDecimal requestedPrice, String reason,
                                 AdminOrderRefundRequest orderRequest) {}

    private record OrderSelection(BigDecimal amount, List<RefundItem> items) {}

    private record RefundItem(Integer orderItemId, Integer productId, Integer buildingId, int quantity,
                              BigDecimal unitPrice) {}

    private record RefundPlan(BigDecimal captured, BigDecimal outstanding, BigDecimal amount,
                              List<RefundItem> items, boolean restoreStock) {}

    private record RefundStart(Integer receiptId, boolean dispatch, RefundResult result) {}

    private record RefundResult(PaymentRefundResponse response, Payment newlySettled, BigDecimal amount) {}
}
