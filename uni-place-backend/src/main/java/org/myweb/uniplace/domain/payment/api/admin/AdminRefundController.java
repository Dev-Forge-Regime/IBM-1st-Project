package org.myweb.uniplace.domain.payment.api.admin;

import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.domain.commerce.domain.entity.Order;
import org.myweb.uniplace.domain.commerce.domain.entity.OrderItem;
import org.myweb.uniplace.domain.commerce.repository.OrderRepository;
import org.myweb.uniplace.domain.payment.api.dto.request.AdminOrderRefundRequest;
import org.myweb.uniplace.domain.payment.api.dto.request.PaymentRefundRequest;
import org.myweb.uniplace.domain.payment.api.dto.response.PaymentRefundResponse;
import org.myweb.uniplace.domain.payment.application.RefundService;
import org.myweb.uniplace.domain.payment.domain.entity.Payment;
import org.myweb.uniplace.domain.payment.domain.entity.PaymentRefund;
import org.myweb.uniplace.domain.payment.repository.PaymentRefundRepository;
import org.myweb.uniplace.domain.payment.repository.PaymentRepository;
import org.myweb.uniplace.domain.commerce.application.ProductService;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.response.ApiResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/admin/refunds")
@RequiredArgsConstructor
public class AdminRefundController {

    private static final Logger log = LoggerFactory.getLogger(AdminRefundController.class);
    private static final String TARGET_ORDER          = "order";

    private final PaymentRefundRepository       paymentRefundRepository;
    private final PaymentRepository             paymentRepository;
    private final OrderRepository               orderRepository;
    private final ProductService                productService;
    private final RefundService                 refundService;

    // ── 환불 목록 조회 ──────────────────────────────────────────
    @GetMapping
    @PreAuthorize("hasRole('ADMIN')")
    public List<PaymentRefund> findAll() {
        return paymentRefundRepository.findAll();
    }

    // ── 주문 상품 목록 조회 (환불 모달에서 상품 선택용) ──────────
    @GetMapping("/{paymentId}/order-items")
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional(readOnly = true)
    public ApiResponse<List<Map<String, Object>>> getOrderItems(
            @PathVariable("paymentId") Integer paymentId
    ) {
        Payment payment = paymentRepository.findById(paymentId)
                .orElseThrow(() -> new BusinessException(ErrorCode.PAYMENT_NOT_FOUND));

        if (!TARGET_ORDER.equals(payment.getTargetType()) || payment.getTargetId() == null) {
            return ApiResponse.ok(List.of());
        }

        Order order = orderRepository.findByIdWithItems(payment.getTargetId())
                .orElseThrow(() -> new BusinessException(ErrorCode.ORDER_NOT_FOUND));

        List<Map<String, Object>> items = order.getOrderItems().stream()
                .map(item -> Map.<String, Object>of(
                        "orderItemId",    item.getOrderItemId(),
                        "prodId",         item.getProduct().getProdId(),
                        "prodNm",         item.getProduct().getProdNm(),
                        "buildingId",     item.getBuildingId() != null ? item.getBuildingId() : "",
                        "orderQuantity",  item.getOrderQuantity(),
                        "orderPrice",     item.getOrderPrice()
                ))
                .collect(Collectors.toList());

        return ApiResponse.ok(items);
    }

    /**
     * 어드민 환불 (전체/일반 부분환불)
     * POST /admin/refunds/{paymentId}
     * Body: { "refundPrice": 10000, "refundReason": "관리자 환불" }
     * - refundPrice 생략 → 남은 금액 전액 환불
     */
    @PostMapping("/{paymentId}")
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public ApiResponse<PaymentRefundResponse> adminRefund(
            @PathVariable("paymentId") Integer paymentId,
            @RequestBody(required = false) PaymentRefundRequest request
    ) {
        Payment payment = paymentRepository.findForUpdateById(paymentId)
                .orElseThrow(() -> new BusinessException(ErrorCode.PAYMENT_NOT_FOUND));

        String refundReason = (request != null && hasText(request.getRefundReason()))
                ? request.getRefundReason() : "관리자 환불 처리";
        BigDecimal refundPrice = request != null ? request.getRefundPrice() : null;
        return ApiResponse.ok(refundService.refundLockedPayment(payment, refundPrice, refundReason));
    }

    /**
     * 룸서비스 주문 상품별 환불
     * POST /admin/refunds/{paymentId}/order
     * Body: {
     *   "refundReason": "상품 불량",
     *   "restoreStock": true,
     *   "refundItems": [
     *     { "orderItemId": 1, "quantity": null },   // null = 전체 수량
     *     { "orderItemId": 2, "quantity": 1 }
     *   ]
     * }
     * - refundItems 생략/빈 리스트 → 남은 금액 전액 환불
     */
    @PostMapping("/{paymentId}/order")
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public ApiResponse<PaymentRefundResponse> adminOrderRefund(
            @PathVariable("paymentId") Integer paymentId,
            @RequestBody AdminOrderRefundRequest request
    ) {
        if (request == null || !hasText(request.getRefundReason())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }

        Payment payment = paymentRepository.findForUpdateById(paymentId)
                .orElseThrow(() -> new BusinessException(ErrorCode.PAYMENT_NOT_FOUND));

        if (!"paid".equalsIgnoreCase(payment.getPaymentSt())) {
            throw new BusinessException(ErrorCode.PAYMENT_REFUND_NOT_ALLOWED);
        }

        if (!TARGET_ORDER.equals(payment.getTargetType()) || payment.getTargetId() == null) {
            throw new BusinessException(ErrorCode.ORDER_NOT_FOUND);
        }

        Order order = orderRepository.findByIdWithItems(payment.getTargetId())
                .orElseThrow(() -> new BusinessException(ErrorCode.ORDER_NOT_FOUND));

        List<OrderItem> allItems = order.getOrderItems();

        // ── 환불 대상 항목 결정 ────────────────────────────────
        List<AdminOrderRefundRequest.RefundItem> targetItems = request.getRefundItems();
        boolean isFullRefund = (targetItems == null || targetItems.isEmpty());

        // 환불 금액 계산
        BigDecimal refundPrice;
        Map<Integer, Integer> refundQtyByItemId; // orderItemId → 환불수량

        if (isFullRefund) {
            // 이전 부분 환불의 재고 복원 내역을 알 수 없으면 복원할 상품을 명시해야 한다.
            if (request.isRestoreStock() && !paymentRefundRepository.findByPaymentIdAndRefundSt(
                    paymentId, PaymentRefund.RefundSt.done).isEmpty()) {
                throw new BusinessException(ErrorCode.PAYMENT_REFUND_INVALID_AMOUNT);
            }
            refundPrice = null;
            refundQtyByItemId = allItems.stream()
                    .collect(Collectors.toMap(OrderItem::getOrderItemId, OrderItem::getOrderQuantity));
        } else {
            // 상품별 부분 환불: 선택한 항목 가격 합산
            Map<Integer, OrderItem> itemMap = allItems.stream()
                    .collect(Collectors.toMap(OrderItem::getOrderItemId, i -> i));

            refundPrice = BigDecimal.ZERO;
            refundQtyByItemId = new HashMap<>();

            for (AdminOrderRefundRequest.RefundItem ri : targetItems) {
                OrderItem item = itemMap.get(ri.getOrderItemId());
                if (item == null || refundQtyByItemId.containsKey(item.getOrderItemId())) continue;

                int qty = (ri.getQuantity() != null && ri.getQuantity() > 0)
                        ? Math.min(ri.getQuantity(), item.getOrderQuantity())
                        : item.getOrderQuantity();

                BigDecimal unitPrice = item.getOrderPrice()
                        .divide(BigDecimal.valueOf(item.getOrderQuantity()), 0, RoundingMode.DOWN);
                refundPrice = refundPrice.add(unitPrice.multiply(BigDecimal.valueOf(qty)));
                refundQtyByItemId.put(item.getOrderItemId(), qty);
            }

            if (refundPrice.signum() <= 0) {
                throw new BusinessException(ErrorCode.PAYMENT_REFUND_INVALID_AMOUNT);
            }
        }

        PaymentRefundResponse result = refundService.refundLockedPayment(payment, refundPrice, request.getRefundReason());

        // ── 재고 복원 (선택한 경우만) ─────────────────────────
        if (request.isRestoreStock()) {
            for (OrderItem item : allItems) {
                Integer qty = refundQtyByItemId.get(item.getOrderItemId());
                if (qty == null || qty <= 0) continue;
                if (item.getBuildingId() != null) {
                    try {
                        productService.restoreBuildingStock(
                                item.getProduct().getProdId(),
                                item.getBuildingId(),
                                qty
                        );
                        log.info("[AdminRefund] 재고 복원 prodId={} buildingId={} qty={}",
                                item.getProduct().getProdId(), item.getBuildingId(), qty);
                    } catch (Exception e) {
                        log.warn("[AdminRefund] 재고 복원 실패 prodId={} reason={}",
                                item.getProduct().getProdId(), e.getMessage());
                    }
                }
            }
        }

        return ApiResponse.ok(result);
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
