package org.myweb.uniplace.domain.commerce.application;

import java.util.HashMap;
import java.util.List;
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
        return findAll(List.of(order)).get(order.getOrderId());
    }

    Map<Integer, Payment> findAll(List<Order> orders) {
        if (orders.isEmpty()) return Map.of();
        Map<Integer, Order> byId = new HashMap<>();
        for (Order order : orders) byId.put(order.getOrderId(), order);
        Map<Integer, Payment> result = new HashMap<>();
        for (Payment payment : payments.findOrderPayments(List.copyOf(byId.keySet()))) {
            Order order = byId.get(payment.getTargetId());
            if (order != null && Objects.equals(order.getUser().getUserId(), payment.getUserId())) {
                result.putIfAbsent(order.getOrderId(), payment);
            }
        }
        return result;
    }
}
