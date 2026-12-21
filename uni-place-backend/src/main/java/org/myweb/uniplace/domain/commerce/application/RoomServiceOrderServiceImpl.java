package org.myweb.uniplace.domain.commerce.application;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.myweb.uniplace.domain.commerce.api.dto.request.RoomServiceOrderCreateRequest;
import org.myweb.uniplace.domain.commerce.api.dto.request.RoomServiceOrderStatusRequest;
import org.myweb.uniplace.domain.commerce.api.dto.response.RoomServiceOrderResponse;
import org.myweb.uniplace.domain.commerce.domain.entity.Order;
import org.myweb.uniplace.domain.commerce.domain.entity.RoomServiceOrder;
import org.myweb.uniplace.domain.commerce.domain.enums.OrderStatus;
import org.myweb.uniplace.domain.commerce.domain.enums.RoomServiceOrderStatus;
import org.myweb.uniplace.domain.commerce.repository.OrderRepository;
import org.myweb.uniplace.domain.commerce.repository.RoomServiceOrderRepository;
import org.myweb.uniplace.domain.contract.domain.entity.Contract;
import org.myweb.uniplace.domain.contract.domain.enums.ContractStatus;
import org.myweb.uniplace.domain.contract.repository.ContractRepository;
import org.myweb.uniplace.domain.notification.application.NotificationService;
import org.myweb.uniplace.domain.notification.domain.enums.NotificationType;
import org.myweb.uniplace.domain.notification.domain.enums.TargetType;
import org.myweb.uniplace.domain.payment.domain.entity.Payment;
import org.myweb.uniplace.domain.payment.repository.PaymentRepository;
import org.myweb.uniplace.domain.property.domain.entity.Room;
import org.myweb.uniplace.domain.user.domain.entity.User;
import org.myweb.uniplace.domain.user.repository.UserRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.slack.SlackNotificationService;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional
public class RoomServiceOrderServiceImpl implements RoomServiceOrderService {
    private final RoomServiceOrderRepository roomServiceOrderRepository;
    private final OrderRepository orderRepository;
    private final OrderService orderService;
    private final Clock bookingClock;
    private final UserRepository userRepository;
    private final ContractRepository contractRepository;
    private final PaymentRepository paymentRepository;
    private final OrderPayments orderPayments;
    private final NotificationService notificationService;
    private final SlackNotificationService slackNotificationService;

    @Override
    public RoomServiceOrderResponse createOrder(String userId, RoomServiceOrderCreateRequest request) {
        if (request == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }

        User user = userRepository.findById(userId)
            .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));

        Contract tenantContract = resolveTenantContract(userId, request.getRoomId());
        Room tenantRoom = tenantContract.getRoom();
        if (tenantRoom == null || tenantRoom.getRoomId() == null) {
            throw new BusinessException(ErrorCode.ROOM_NOT_FOUND);
        }

        if (request.getRoomId() != null && !tenantRoom.getRoomId().equals(request.getRoomId())) {
            throw new BusinessException(ErrorCode.ORDER_ACCESS_DENIED);
        }

        Order parentOrder = resolveParentOrder(user, request);

        BigDecimal parentTotal = parentOrder.getTotalPrice() == null
            ? BigDecimal.ZERO
            : parentOrder.getTotalPrice();

        RoomServiceOrder roomServiceOrder = RoomServiceOrder.builder()
            .parentOrder(parentOrder)
            .user(user)
            .room(tenantRoom)
            .totalPrice(parentTotal)
            .roomServiceDesc(trimToNull(request.getRoomServiceDesc()))
            .build();

        return toResponse(roomServiceOrderRepository.save(roomServiceOrder));
    }

    /**
     * 결제 완료 후 호출 - Slack 및 어드민 알림 발송
     */
    @Override
    public void notifyOrderPaid(Integer orderId) {
        RoomServiceOrder roomServiceOrder = roomServiceOrderRepository.findById(orderId)
            .orElse(null);
        if (roomServiceOrder == null || roomServiceOrder.getOrderSt() != RoomServiceOrderStatus.paid) return;

        User user = roomServiceOrder.getUser();
        Room tenantRoom = roomServiceOrder.getRoom();
        String userId = user != null ? user.getUserId() : "unknown";
        Integer roomId = tenantRoom != null ? tenantRoom.getRoomId() : null;
        Integer roomNo = tenantRoom != null ? tenantRoom.getRoomNo() : null;
        String adminUrlPath = "/admin/roomservice/room_orders?orderId=" + orderId;

        try {
            notificationService.notifyAdmins(
                NotificationType.ORDER_NEW.name(),
                "룸서비스 주문이 결제 완료되었습니다. userId=" + userId + ", roomId=" + roomId,
                userId, TargetType.order, orderId, adminUrlPath
            );
        } catch (Exception e) {
            log.warn("[ORDER][NOTIFY][ADMIN] reason={}", e.getMessage());
        }

        try {
            slackNotificationService.sendRoomServiceOrderAlert(
                userId,
                roomNo,
                roomId,
                roomServiceOrder.getRoomServiceDesc(),
                orderId
            );
        } catch (Exception e) {
            log.warn("[ORDER][SLACK] reason={}", e.getMessage());
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<RoomServiceOrderResponse> getMyOrders(String userId) {
        List<RoomServiceOrder> orders = roomServiceOrderRepository.findAllByUserIdWithRoom(userId);
        Map<Integer, Payment> paymentById = loadPaymentById(orders);
        return orders.stream()
            .map(order -> toResponse(order, paymentById))
            .collect(Collectors.toList());
    }

    @Override
    @Transactional(readOnly = true)
    public Page<RoomServiceOrderResponse> getAllOrders(Pageable pageable) {
        Page<RoomServiceOrder> page = roomServiceOrderRepository.findAllWithDetails(pageable);
        Map<Integer, Payment> paymentById = loadPaymentById(page.getContent());
        return page.map(order -> toResponse(order, paymentById));
    }

    @Override
    @Transactional(readOnly = true)
    public RoomServiceOrderResponse getOrder(Integer orderId) {
        return toResponse(roomServiceOrderRepository.findById(orderId)
            .orElseThrow(() -> new BusinessException(ErrorCode.ROOM_SERVICE_ORDER_NOT_FOUND)));
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RoomServiceOrderResponse updateStatus(Integer orderId, RoomServiceOrderStatusRequest request) {
        if (request == null || request.getOrderSt() == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }

        RoomServiceOrder order = lockService(orderId);
        if (request.getOrderSt() == order.getOrderSt()) return toResponse(order);
        if (request.getOrderSt() == RoomServiceOrderStatus.cancelled) {
            cancelUnpaidService(order);
        } else if (request.getOrderSt() == RoomServiceOrderStatus.delivered && canDeliver(order)) {
            order.updateStatus(RoomServiceOrderStatus.delivered);
        } else {
            throw new BusinessException(ErrorCode.ROOM_SERVICE_TRANSITION_INVALID);
        }

        // 상태 변경 → 유저 알림
        try {
            notificationService.notifyUser(
                order.getUser().getUserId(),
                NotificationType.ORDER_STATUS.name(),
                "룸서비스 주문 상태가 변경되었습니다. 상태: " + request.getOrderSt().name(),
                null, TargetType.order, null, "/mypage/orders"
            );
        } catch (Exception e) {
            log.warn("[ORDER][NOTIFY] status orderId={} reason={}", orderId, e.getMessage());
        }

        return toResponse(order);
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RoomServiceOrderResponse cancelOrder(String userId, Integer orderId) {
        RoomServiceOrder order = lockService(orderId);
        if (!order.getUser().getUserId().equals(userId)) {
            throw new BusinessException(ErrorCode.ORDER_ACCESS_DENIED);
        }
        cancelUnpaidService(order);
        return toResponse(order);
    }

    // Serialize all sibling deliveries with approval, cancellation and final refund.
    private RoomServiceOrder lockService(Integer id) {
        Order parent = orderRepository.lockParentForRoomService(id)
            .orElseThrow(() -> new BusinessException(ErrorCode.ROOM_SERVICE_ORDER_NOT_FOUND));
        return parent.getRoomServiceOrders().stream()
            .filter(service -> Objects.equals(service.getOrderId(), id))
            .filter(service -> Objects.equals(service.getUser().getUserId(), parent.getUser().getUserId()))
            .findFirst().orElseThrow(() -> new BusinessException(ErrorCode.ROOM_SERVICE_ORDER_NOT_FOUND));
    }

    private boolean canDeliver(RoomServiceOrder order) {
        var parent = order.getParentOrder();
        if (parent.getOrderSt() != OrderStatus.paid
                || (order.getOrderSt() != RoomServiceOrderStatus.requested
                    && order.getOrderSt() != RoomServiceOrderStatus.paid)) {
            return false;
        }
        Payment payment = orderPayments.find(order.getParentOrder());
        return payment != null && "paid".equalsIgnoreCase(payment.getPaymentSt());
    }

    private void cancelUnpaidService(RoomServiceOrder order) {
        Order parent = order.getParentOrder();
        if (order.getOrderSt() == RoomServiceOrderStatus.cancelled) return;
        if (order.getOrderSt() != RoomServiceOrderStatus.requested || parent.getOrderSt() != OrderStatus.ordered) {
            throw new BusinessException(ErrorCode.ORDER_CANNOT_CANCEL);
        }
        if (paymentRepository.hasUnresolvedApprovalForOrder(parent.getOrderId())) {
            throw new BusinessException(ErrorCode.PAYMENT_REVIEW_REQUIRED);
        }
        boolean hasSibling = parent.getRoomServiceOrders().stream()
            .anyMatch(other -> !other.getOrderId().equals(order.getOrderId())
                && other.getOrderSt() != RoomServiceOrderStatus.cancelled);
        if (hasSibling) {
            order.updateStatus(RoomServiceOrderStatus.cancelled);
        } else {
            orderService.cancelOrder(parent.getUser().getUserId(), parent.getOrderId());
        }
    }

    private Order resolveParentOrder(User user, RoomServiceOrderCreateRequest request) {
        if (request.getOrderId() != null) {
            Order existing = orderRepository.findForPaymentUpdate(request.getOrderId())
                .orElseThrow(() -> new BusinessException(ErrorCode.ORDER_NOT_FOUND));

            if (!existing.getUser().getUserId().equals(user.getUserId())) {
                throw new BusinessException(ErrorCode.ORDER_ACCESS_DENIED);
            }

            if (existing.getOrderSt() != OrderStatus.ordered) {
                throw new BusinessException(ErrorCode.ORDER_INVALID_STATUS);
            }

            return existing;
        }

        Order created = Order.builder()
            .user(user)
            .orderSt(OrderStatus.ordered)
            .totalPrice(BigDecimal.ZERO)
            .build();

        return orderRepository.save(created);
    }

    private Contract resolveTenantContract(String userId, Integer requestedRoomId) {
        List<Contract> contracts = contractRepository.findActiveContractsWithRoomAndBuilding(
            userId,
            ContractStatus.active,
            LocalDate.now(bookingClock)
        );

        if (contracts.isEmpty()) {
            throw new BusinessException(ErrorCode.ROOM_SERVICE_TENANT_ONLY);
        }

        List<Contract> candidates = contracts.stream()
            .filter(c -> c.getRoom() != null && c.getRoom().getRoomId() != null)
            .filter(c -> requestedRoomId == null || Objects.equals(c.getRoom().getRoomId(), requestedRoomId))
            .sorted(Comparator.comparing(Contract::getContractStart).reversed()
                .thenComparing(Contract::getContractId, Comparator.reverseOrder()))
            .collect(Collectors.toList());

        if (candidates.isEmpty()) {
            throw new BusinessException(ErrorCode.ORDER_ACCESS_DENIED);
        }

        return candidates.get(0);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private RoomServiceOrderResponse toResponse(RoomServiceOrder order) {
        return toResponse(order, Collections.emptyMap());
    }

    private RoomServiceOrderResponse toResponse(RoomServiceOrder order, Map<Integer, Payment> paymentById) {
        Payment payment = Objects.equals(order.getUser().getUserId(), order.getParentOrder().getUser().getUserId())
            ? orderPayments.find(order.getParentOrder(), paymentById) : null;
        return RoomServiceOrderResponse.from(order, payment);
    }

    private Map<Integer, Payment> loadPaymentById(List<RoomServiceOrder> orders) {
        if (orders == null || orders.isEmpty()) {
            return Collections.emptyMap();
        }

        Set<Integer> paymentIds = orders.stream()
            .map(RoomServiceOrder::getParentOrder)
            .filter(Objects::nonNull)
            .map(Order::getPaymentId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());

        if (paymentIds.isEmpty()) {
            return Collections.emptyMap();
        }

        Map<Integer, Payment> paymentById = new HashMap<>();
        paymentRepository.findAllById(paymentIds)
            .forEach(payment -> paymentById.put(payment.getPaymentId(), payment));
        return paymentById;
    }
}
