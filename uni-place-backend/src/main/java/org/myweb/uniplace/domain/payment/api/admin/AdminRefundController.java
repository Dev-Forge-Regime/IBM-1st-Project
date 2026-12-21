package org.myweb.uniplace.domain.payment.api.admin;

import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.domain.commerce.domain.entity.Order;
import org.myweb.uniplace.domain.commerce.repository.OrderRepository;
import org.myweb.uniplace.domain.payment.api.dto.request.AdminOrderRefundRequest;
import org.myweb.uniplace.domain.payment.api.dto.request.PaymentRefundRequest;
import org.myweb.uniplace.domain.payment.api.dto.response.PaymentRefundResponse;
import org.myweb.uniplace.domain.payment.application.RefundService;
import org.myweb.uniplace.domain.payment.domain.entity.Payment;
import org.myweb.uniplace.domain.payment.domain.entity.PaymentRefund;
import org.myweb.uniplace.domain.payment.repository.PaymentRefundRepository;
import org.myweb.uniplace.domain.payment.repository.PaymentRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.response.ApiResponse;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/admin/refunds")
@RequiredArgsConstructor
public class AdminRefundController {

    private static final String TARGET_ORDER          = "order";

    private final PaymentRefundRepository       paymentRefundRepository;
    private final PaymentRepository             paymentRepository;
    private final OrderRepository               orderRepository;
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

        var refunded = paymentRefundRepository.confirmedItemQuantities(payment.getPaymentId());
        boolean refundable = "paid".equalsIgnoreCase(payment.getPaymentSt());
        List<Map<String, Object>> items = order.getOrderItems().stream()
                .map(item -> Map.<String, Object>of(
                        "orderItemId",    item.getOrderItemId(),
                        "prodId",         item.getProduct().getProdId(),
                        "prodNm",         item.getProduct().getProdNm(),
                        "buildingId",     item.getBuildingId() != null ? item.getBuildingId() : "",
                        "orderQuantity",  item.getOrderQuantity(),
                        "refundableQuantity", refundable ? Math.max(0, item.getOrderQuantity()
                                - refunded.getOrDefault(item.getOrderItemId(), 0L)) : 0L,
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
    public ApiResponse<PaymentRefundResponse> adminRefund(
            @PathVariable("paymentId") Integer paymentId,
            @RequestBody(required = false) PaymentRefundRequest request
    ) {
        String refundReason = (request != null && hasText(request.getRefundReason()))
                ? request.getRefundReason() : "관리자 환불 처리";
        BigDecimal refundPrice = request != null ? request.getRefundPrice() : null;
        return ApiResponse.ok(refundService.refundAsAdmin(paymentId, refundPrice, refundReason));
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
    public ApiResponse<PaymentRefundResponse> adminOrderRefund(
            @PathVariable("paymentId") Integer paymentId,
            @RequestBody AdminOrderRefundRequest request
    ) {
        return ApiResponse.ok(refundService.refundOrderAsAdmin(paymentId, request));
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
