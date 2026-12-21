package org.myweb.uniplace.domain.payment.application;

import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.domain.commerce.application.OrderService;
import org.myweb.uniplace.domain.commerce.domain.entity.Order;
import org.myweb.uniplace.domain.commerce.domain.enums.OrderStatus;
import org.myweb.uniplace.domain.commerce.repository.OrderRepository;
import org.myweb.uniplace.domain.payment.domain.entity.Payment;
import org.myweb.uniplace.domain.payment.repository.PaymentRepository;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
class PaymentOrderService {
    private final OrderRepository orders;
    private final PaymentRepository payments;
    private final OrderService orderService;

    void cancel(Payment payment) {
        openOrder(payment).ifPresent(order -> orderService.cancelOrder(payment.getUserId(), order.getOrderId()));
    }

    void fail(Payment payment) {
        openOrder(payment).ifPresent(order -> orderService.failOrder(payment.getUserId(), order.getOrderId()));
    }

    private Optional<Order> openOrder(Payment payment) {
        if (!"order".equals(payment.getTargetType()) || payment.getTargetId() == null) {
            return Optional.empty();
        }
        return orders.findForPaymentUpdate(payment.getTargetId())
            .filter(order -> order.getOrderSt() == OrderStatus.ordered)
            .filter(order -> Objects.equals(order.getUser().getUserId(), payment.getUserId()))
            .filter(order -> order.getPaymentId() == null || Objects.equals(order.getPaymentId(), payment.getPaymentId()))
            .filter(order -> !payments.hasOtherPaymentForOrder(order.getOrderId(), payment.getPaymentId()));
    }
}
