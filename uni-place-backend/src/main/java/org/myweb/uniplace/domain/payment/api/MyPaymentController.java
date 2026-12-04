package org.myweb.uniplace.domain.payment.api;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.domain.commerce.domain.entity.Order;
import org.myweb.uniplace.domain.commerce.repository.OrderRepository;
import org.myweb.uniplace.domain.payment.api.dto.response.MyPaymentResponse;
import org.myweb.uniplace.domain.payment.domain.entity.Payment;
import org.myweb.uniplace.domain.payment.repository.PaymentRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.response.ApiResponse;
import org.myweb.uniplace.global.response.PageResponse;
import org.myweb.uniplace.global.security.AuthUser;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/payments/my")
@RequiredArgsConstructor
public class MyPaymentController {

    private final PaymentRepository paymentRepository;
    private final OrderRepository   orderRepository;

    /**
     * 내 결제 내역 목록
     * GET /payments/my?targetType=monthly_charge&year=2026&month=3&page=1&size=10
     */
    @GetMapping
    public ApiResponse<PageResponse<MyPaymentResponse>> getMyPayments(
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
        Page<MyPaymentResponse> result = paymentRepository
                .findOwnedHistory(authUser.getUserId(), null, type, from, until, pageable)
                .map(p -> {
                    if ("order".equals(p.getTargetType()) && p.getTargetId() != null) {
                        Order order = orderRepository.findById(p.getTargetId()).orElse(null);
                        return MyPaymentResponse.from(p, order);
                    }
                    return MyPaymentResponse.from(p);
                });

        return ApiResponse.ok(PageResponse.of(result));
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

        // 룸서비스(order)면 주문 상세 함께 조회
        if ("order".equals(p.getTargetType()) && p.getTargetId() != null) {
            Order order = orderRepository.findById(p.getTargetId()).orElse(null);
            return ApiResponse.ok(MyPaymentResponse.from(p, order));
        }

        return ApiResponse.ok(MyPaymentResponse.from(p));
    }
}
