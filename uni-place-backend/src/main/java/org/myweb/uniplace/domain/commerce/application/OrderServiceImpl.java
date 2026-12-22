package org.myweb.uniplace.domain.commerce.application;

import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.domain.commerce.api.dto.request.OrderCreateRequest;
import org.myweb.uniplace.domain.commerce.api.dto.response.OrderResponse;
import org.myweb.uniplace.domain.commerce.domain.entity.Cart;
import org.myweb.uniplace.domain.commerce.domain.entity.CartItem;
import org.myweb.uniplace.domain.commerce.domain.entity.Order;
import org.myweb.uniplace.domain.commerce.domain.entity.OrderItem;
import org.myweb.uniplace.domain.commerce.domain.entity.Product;
import org.myweb.uniplace.domain.commerce.domain.entity.RoomServiceOrder;
import org.myweb.uniplace.domain.commerce.domain.enums.OrderStatus;
import org.myweb.uniplace.domain.commerce.domain.enums.ProductStatus;
import org.myweb.uniplace.domain.commerce.domain.enums.RoomServiceOrderStatus;
import org.myweb.uniplace.domain.commerce.repository.CartItemRepository;
import org.myweb.uniplace.domain.commerce.repository.CartRepository;
import org.myweb.uniplace.domain.commerce.repository.OrderRepository;
import org.myweb.uniplace.domain.commerce.repository.ProductRepository;
import org.myweb.uniplace.domain.contract.domain.entity.Contract;
import org.myweb.uniplace.domain.contract.domain.enums.ContractStatus;
import org.myweb.uniplace.domain.contract.repository.ContractRepository;
import org.myweb.uniplace.domain.user.domain.entity.User;
import org.myweb.uniplace.domain.user.repository.UserRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.domain.payment.repository.PaymentRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Transactional
public class OrderServiceImpl implements OrderService {

    private final OrderRepository orderRepository;
    private final CartRepository cartRepository;
    private final CartItemRepository cartItemRepository;
    private final PaymentRepository payments;
    private final OrderPayments orderPayments;
    private final ProductRepository productRepository;
    private final UserRepository userRepository;
    private final ProductService productService;
    private final ContractRepository contractRepository;
    private final Clock bookingClock;

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public OrderResponse createOrder(String userId, OrderCreateRequest request) {
        if (request == null || request.getItems() == null || request.getItems().isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }

        String key = request.getIdempotencyKey();
        String revision = request.getExpectedCartRevision();
        String description = trimToNull(request.getRoomServiceDesc());
        var expected = request.getExpectedTotalPrice();
        if ((key != null && !key.matches("[A-Za-z0-9_-]{16,64}"))
                || (revision != null && (key == null || expected == null || !revision.matches("[0-9]{1,10}-[0-9]{1,19}")))
                || (description != null && description.length() > 200)
                || (expected != null && (expected.signum() <= 0 || expected.stripTrailingZeros().scale() > 0))) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
        for (var item : request.getItems()) {
            if (item == null || item.getProdId() == null || item.getProdId() <= 0
                    || item.getOrderQuantity() == null || item.getOrderQuantity() <= 0) {
                throw new BusinessException(ErrorCode.BAD_REQUEST);
            }
        }
        // Take product and stock locks in the same order for overlapping baskets.
        var lines = request.getItems().stream().sorted(Comparator
            .comparing(OrderCreateRequest.OrderItemDto::getProdId)
            .thenComparing(OrderCreateRequest.OrderItemDto::getOrderQuantity)).toList();
        String fingerprint = key == null ? null : fingerprint(request, lines, description);

        // Serialize keyed submissions before looking up a receipt. A replay must not
        // reprice the order, reserve stock again or require a still-active lease.
        User user = (key == null ? userRepository.findById(userId) : userRepository.findForCheckoutByUserId(userId))
            .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
        if (key != null) {
            var prior = orderRepository.findByUser_UserIdAndCheckoutKey(userId, key);
            if (prior.isPresent()) {
                if (!fingerprint.equals(prior.get().getCheckoutFingerprint())) {
                    throw new BusinessException(ErrorCode.ORDER_REQUEST_CONFLICT);
                }
                return OrderResponse.from(prior.get(), orderPayments.find(prior.get()));
            }
        }

        Contract contract = resolveTenantContract(userId, request.getBuildingId(), request.getRoomId());
        Integer buildingId = contract.getRoom().getBuilding().getBuildingId();
        Cart cart = revision == null ? null : checkCart(userId, revision, buildingId, lines);
        Order order = Order.builder().user(user).orderSt(OrderStatus.ordered)
            .checkoutKey(key).checkoutFingerprint(fingerprint).build();

        List<OrderItem> items = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (var line : lines) {
            Product product = productRepository.findByIdWithLock(line.getProdId())
                .orElseThrow(() -> new BusinessException(ErrorCode.PRODUCT_NOT_FOUND));
            if (product.getProdSt() != ProductStatus.on_sale) {
                throw new BusinessException(ErrorCode.PRODUCT_OUT_OF_STOCK);
            }
            if (product.getProdPrice() == null || product.getProdPrice().signum() < 0) {
                throw new BusinessException(ErrorCode.PAYMENT_INVALID_TARGET);
            }
            var item = OrderItem.of(order, product, buildingId, line.getOrderQuantity());
            total = total.add(item.getOrderPrice());
            items.add(item);
        }
        if (total.signum() <= 0) throw new BusinessException(ErrorCode.PAYMENT_INVALID_TARGET);
        if (total.compareTo(BigDecimal.valueOf(Integer.MAX_VALUE)) > 0) {
            throw new BusinessException(ErrorCode.PAYMENT_AMOUNT_TOO_LARGE);
        }
        if (expected != null && expected.compareTo(total) != 0) {
            throw new BusinessException(ErrorCode.ORDER_SELECTION_CHANGED);
        }
        for (var line : lines) {
            productService.decreaseBuildingStock(line.getProdId(), buildingId, line.getOrderQuantity());
        }
        order.updateTotalPrice(total);
        order.getOrderItems().addAll(items);
        order.getRoomServiceOrders().add(RoomServiceOrder.builder()
            .parentOrder(order).user(user).room(contract.getRoom())
            .totalPrice(total).roomServiceDesc(description).build());
        Order saved = orderRepository.save(order);
        if (cart != null) cart.recordCheckout(saved.getOrderId());
        return OrderResponse.from(saved);
    }

    // The account lock covers both the cart revision and the first order created for it.
    // Check this only after looking up the original key, which survives cart cleanup.
    private Cart checkCart(String userId, String revision, Integer buildingId,
                           List<OrderCreateRequest.OrderItemDto> lines) {
        Cart cart = cartRepository.findFirstByUserIdOrderByCartCreatedAtDescCartIdDesc(userId)
            .filter(current -> revision.equals(current.revision()))
            .orElseThrow(() -> new BusinessException(ErrorCode.CART_CHANGED));
        var items = cartItemRepository.findByCartIdOrderByCartItemId(cart.getCartId()).stream()
            .sorted(Comparator.comparing(CartItem::getProdId).thenComparing(CartItem::getOrderQuantity)).toList();
        if (items.size() != lines.size()) throw new BusinessException(ErrorCode.CART_CHANGED);
        for (int i = 0; i < lines.size(); i++) {
            CartItem item = items.get(i);
            var line = lines.get(i);
            if ((item.getBuildingId() != null && !buildingId.equals(item.getBuildingId()))
                    || !item.getProdId().equals(line.getProdId())
                    || !item.getOrderQuantity().equals(line.getOrderQuantity())) {
                throw new BusinessException(ErrorCode.CART_CHANGED);
            }
        }
        if (cart.getCheckoutOrderId() != null) {
            Order prior = orderRepository.findById(cart.getCheckoutOrderId())
                .orElseThrow(() -> new BusinessException(ErrorCode.ORDER_REQUEST_CONFLICT));
            if (!userId.equals(prior.getUser().getUserId())
                    || (prior.getOrderSt() != OrderStatus.cancelled && prior.getOrderSt() != OrderStatus.failed)) {
                throw new BusinessException(ErrorCode.ORDER_REQUEST_CONFLICT);
            }
        }
        return cart;
    }

    private static String fingerprint(OrderCreateRequest request, List<OrderCreateRequest.OrderItemDto> lines,
                                      String description) {
        StringBuilder data = new StringBuilder().append(request.getBuildingId()).append('/')
            .append(request.getRoomId()).append('/');
        if (request.getExpectedTotalPrice() != null) data.append(request.getExpectedTotalPrice().stripTrailingZeros());
        if (request.getExpectedCartRevision() != null) data.append('@').append(request.getExpectedCartRevision());
        for (var line : lines) data.append('/').append(line.getProdId()).append(':').append(line.getOrderQuantity());
        data.append('|').append(Objects.toString(description, ""));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(data.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<OrderResponse> getMyOrders(String userId) {
        List<Order> orders = orderRepository.findAllByUserIdWithItems(userId);
        orderRepository.findAllByUserIdWithRoomServices(userId);
        var byOrder = orderPayments.findAll(orders);
        return orders.stream()
            .map(order -> OrderResponse.from(order, byOrder.get(order.getOrderId())))
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public OrderResponse getOrder(String userId, Integer orderId) {
        Order order = orderRepository.findByIdWithItems(orderId)
            .orElseThrow(() -> new BusinessException(ErrorCode.ORDER_NOT_FOUND));
        orderRepository.findByIdWithRoomServices(orderId);

        if (!order.getUser().getUserId().equals(userId)) {
            throw new BusinessException(ErrorCode.ORDER_ACCESS_DENIED);
        }
        return OrderResponse.from(order, orderPayments.find(order));
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public OrderResponse cancelOrder(String userId, Integer orderId) {
        Order order = closeUnpaidOrder(userId, orderId, OrderStatus.cancelled);
        return OrderResponse.from(order);
    }

    @Override
    public void failOrder(String userId, Integer orderId) {
        closeUnpaidOrder(userId, orderId, OrderStatus.failed);
    }

    private Order closeUnpaidOrder(String userId, Integer orderId, OrderStatus outcome) {
        Order order = orderRepository.findForPaymentUpdate(orderId)
            .orElseThrow(() -> new BusinessException(ErrorCode.ORDER_NOT_FOUND));
        if (!order.getUser().getUserId().equals(userId)) {
            throw new BusinessException(ErrorCode.ORDER_ACCESS_DENIED);
        }
        if (order.getOrderSt() == outcome) return order;
        if (order.getOrderSt() != OrderStatus.ordered || order.getRoomServiceOrders().stream()
                .anyMatch(s -> s.getOrderSt() == RoomServiceOrderStatus.delivered
                        || s.getOrderSt() == RoomServiceOrderStatus.paid)) {
            throw new BusinessException(ErrorCode.ORDER_CANNOT_CANCEL);
        }
        if (payments.hasUnresolvedApprovalForOrder(orderId)) {
            throw new BusinessException(ErrorCode.PAYMENT_REVIEW_REQUIRED);
        }

        order.getOrderItems().stream().filter(item -> item.getBuildingId() != null)
            .sorted(Comparator.comparing((OrderItem item) -> item.getProduct().getProdId())
                .thenComparing(OrderItem::getBuildingId))
            .forEach(item -> productService.restoreBuildingStock(item.getProduct().getProdId(),
                item.getBuildingId(), item.getOrderQuantity()));
        boolean failed = outcome == OrderStatus.failed;
        order.getRoomServiceOrders().stream()
            .filter(service -> service.getOrderSt() == RoomServiceOrderStatus.requested)
            .forEach(service -> service.updateStatus(failed ? RoomServiceOrderStatus.failed : RoomServiceOrderStatus.cancelled));
        if (failed) order.markFailed();
        else order.cancel();
        return order;
    }

    @Override
    @Transactional(readOnly = true)
    public Page<OrderResponse> getAllOrders(Pageable pageable) {
        Page<Order> orderPage = orderRepository.findAllWithItems(pageable);
        List<Integer> orderIds = orderPage.getContent().stream()
            .map(Order::getOrderId)
            .collect(Collectors.toList());
        if (!orderIds.isEmpty()) {
            orderRepository.findAllWithRoomServicesByIds(orderIds);
        }
        var byOrder = orderPayments.findAll(orderPage.getContent());
        return orderPage.map(order -> OrderResponse.from(order, byOrder.get(order.getOrderId())));
    }

    private Contract resolveTenantContract(
        String userId,
        Integer requestedBuildingId,
        Integer requestedRoomId
    ) {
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
            .filter(c -> c.getRoom().getBuilding() != null && c.getRoom().getBuilding().getBuildingId() != null)
            .filter(c -> requestedBuildingId == null
                || Objects.equals(c.getRoom().getBuilding().getBuildingId(), requestedBuildingId))
            .filter(c -> requestedRoomId == null
                || Objects.equals(c.getRoom().getRoomId(), requestedRoomId))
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
}
