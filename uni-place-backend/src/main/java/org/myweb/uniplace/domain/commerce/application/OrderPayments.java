package org.myweb.uniplace.domain.commerce.application;

import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.domain.commerce.domain.entity.Order;
import org.myweb.uniplace.domain.payment.domain.entity.Payment;
import org.myweb.uniplace.domain.payment.repository.PaymentRepository;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
class OrderPayments {
    private final PaymentRepository payments;

    Payment find(Order order) {
        return find(order, Map.of());
    }

    Payment find(Order order, Map<Integer, Payment> loaded) {
        String userId = order.getUser().getUserId();
        Integer paymentId = order.getPaymentId();
        if (paymentId == null) {
            // Pending attempts and legacy orders may not have a direct link.
            return payments.findOrderPayment(userId, order.getOrderId()).orElse(null);
        }
        Payment payment = loaded.get(paymentId);
        if (payment == null) payment = payments.findById(paymentId).orElse(null);
        if (payment == null || !Objects.equals(payment.getUserId(), userId)
                || !"order".equalsIgnoreCase(payment.getTargetType())
                || !Objects.equals(payment.getTargetId(), order.getOrderId())) return null;
        return payment;
    }
}
