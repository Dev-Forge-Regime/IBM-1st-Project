package org.myweb.uniplace.domain.payment.api;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.domain.commerce.domain.entity.Order;
import org.myweb.uniplace.domain.commerce.repository.OrderRepository;
import org.myweb.uniplace.domain.payment.api.dto.response.MyPaymentResponse;
import org.myweb.uniplace.domain.payment.api.dto.response.MyPaymentPage;
import org.myweb.uniplace.domain.payment.domain.entity.Payment;
import org.myweb.uniplace.domain.payment.application.query.PaymentAmountReader;
import org.myweb.uniplace.domain.payment.repository.PaymentRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.response.ApiResponse;
import org.myweb.uniplace.global.security.AuthUser;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.transaction.annotation.Transactional;

@Transactional(readOnly = true)
@RestController
@RequestMapping("/payments/my")
@RequiredArgsConstructor
public class MyPaymentController {

    private final PaymentAmountReader amountReader;
    private final PaymentRepository paymentRepository;
    private final OrderRepository   orderRepository;

    /**
     * 내 결제 내역 목록
     * GET /payments/my?targetType=monthly_charge&year=2026&month=3&page=1&size=10
     */
    @GetMapping
    public ApiResponse<MyPaymentPage> getMyPayments(
            @AuthenticationPrincipal AuthUser authUser,
            @RequestParam(name = "targetType", required = false) String targetType,
            @RequestParam(name = "year",       required = false) Integer year,
            @RequestParam(name = "month",      required = false) Integer month,
            @RequestParam(name = "page",       defaultValue = "1")  int page,
            @RequestParam(name = "size",       defaultValue = "10") int size
    ) {
        if (authUser == null) throw new BusinessException(ErrorCode.UNAUTHORIZED);
        if (page < 1 || size < 1) throw new BusinessException(ErrorCode.BAD_REQUEST);
        LocalDateTime from = null;
        LocalDateTime until = null;
        if (year != null) {
            try {
                LocalDate firstDay = LocalDate.of(year, month != null ? month : 1, 1);
                from = firstDay.atStartOfDay();
                until = (month != null ? firstDay.plusMonths(1) : firstDay.plusYears(1)).atStartOfDay();
            } catch (DateTimeException e) {
                throw new BusinessException(ErrorCode.BAD_REQUEST);
            }
        }

        Pageable pageable = PageRequest.of(page - 1, size);
        String type = targetType != null && !targetType.isBlank() ? targetType : null;
        var payments = paymentRepository.findOwnedHistory(authUser.getUserId(), null, type, from, until, pageable);
        var amounts = amountReader.forPayments(payments.getContent());
        var orders = ownedOrders(authUser.getUserId(), payments.getContent());
        Page<MyPaymentResponse> result = payments.map(p -> MyPaymentResponse.from(p,
                isOrder(p) ? orders.get(p.getTargetId()) : null, amounts.get(p.getPaymentId())));

        var totals = year != null && month != null
            ? paymentRepository.sumOwnedMonth(authUser.getUserId(), type, from, until) : null;
        return ApiResponse.ok(MyPaymentPage.of(result, totals));
    }

    /**
     * 결제 상세 — targetType = "order" 이면 주문 상품 목록도 포함
     */
    @GetMapping("/{paymentId}")
    public ApiResponse<MyPaymentResponse> getMyPaymentDetail(
            @AuthenticationPrincipal AuthUser authUser,
            @PathVariable(name = "paymentId") Integer paymentId
    ) {
        if (authUser == null) throw new BusinessException(ErrorCode.UNAUTHORIZED);

        Payment p = paymentRepository.findById(paymentId)
                .orElseThrow(() -> new BusinessException(ErrorCode.PAYMENT_NOT_FOUND));

        if (!p.getUserId().equals(authUser.getUserId())) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }

        var orders = ownedOrders(authUser.getUserId(), List.of(p));
        return ApiResponse.ok(MyPaymentResponse.from(p,
                isOrder(p) ? orders.get(p.getTargetId()) : null, amountReader.forPayment(p)));
    }

    private static boolean isOrder(Payment payment) {
        return "order".equals(payment.getTargetType()) && payment.getTargetId() != null;
    }

    private Map<Integer, Order> ownedOrders(String userId, List<Payment> payments) {
        var ids = payments.stream().filter(MyPaymentController::isOrder).map(Payment::getTargetId).distinct().toList();
        if (ids.isEmpty()) return Map.of();
        return orderRepository.findOwnedWithItems(userId, ids).stream()
                .collect(Collectors.toMap(Order::getOrderId, Function.identity()));
    }
}
