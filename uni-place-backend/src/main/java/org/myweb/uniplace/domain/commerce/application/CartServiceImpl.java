package org.myweb.uniplace.domain.commerce.application;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.domain.commerce.api.dto.request.CartAddRequest;
import org.myweb.uniplace.domain.commerce.api.dto.request.CartBatchRequest;
import org.myweb.uniplace.domain.commerce.api.dto.request.CartQuantityUpdateRequest;
import org.myweb.uniplace.domain.commerce.api.dto.response.CartItemResponse;
import org.myweb.uniplace.domain.commerce.api.dto.response.CartResponse;
import org.myweb.uniplace.domain.commerce.domain.entity.Cart;
import org.myweb.uniplace.domain.commerce.domain.entity.CartItem;
import org.myweb.uniplace.domain.commerce.domain.entity.Product;
import org.myweb.uniplace.domain.commerce.domain.entity.ProductBuildingStock;
import org.myweb.uniplace.domain.commerce.domain.enums.ProductStatus;
import org.myweb.uniplace.domain.commerce.repository.CartFileQueryRepository;
import org.myweb.uniplace.domain.commerce.repository.CartItemRepository;
import org.myweb.uniplace.domain.commerce.repository.CartRepository;
import org.myweb.uniplace.domain.commerce.repository.ProductBuildingStockRepository;
import org.myweb.uniplace.domain.commerce.repository.ProductRepository;
import org.myweb.uniplace.domain.user.repository.UserRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(isolation = Isolation.READ_COMMITTED)
public class CartServiceImpl implements CartService {

    private static final String NEW_CART = "new";
    private static final BigDecimal MAX_AMOUNT = BigDecimal.valueOf(Integer.MAX_VALUE);
    private final CartRepository cartRepository;
    private final CartItemRepository cartItemRepository;
    private final ProductRepository productRepository;
    private final CartFileQueryRepository cartFileQueryRepository;
    private final ProductBuildingStockRepository stockRepository;
    private final UserRepository userRepository;

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public CartResponse getMyCart(String userId) {
        Cart cart = currentCart(userId);
        if (cart == null) {
            return CartResponse.builder().userId(userId).cartRevision(NEW_CART)
                .items(List.of()).totalAmount(BigDecimal.ZERO).totalQuantity(0).build();
        }
        return buildResponse(cart);
    }

    @Override
    public CartResponse addItem(String userId, CartAddRequest request) {
        if (request == null) throw new BusinessException(ErrorCode.BAD_REQUEST);
        var line = new CartBatchRequest.Item(request.getProdId(), request.getQuantity() == null ? 1 : request.getQuantity());
        return add(userId, new CartBatchRequest(request.getBuildingId(), List.of(line), request.getExpectedRevision(), false));
    }

    @Override
    public CartResponse addItems(String userId, CartBatchRequest request) {
        if (request == null || request.buildingId() == null || request.expectedRevision() == null
                || request.expectedRevision().isBlank() || request.items() == null || request.items().isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
        return add(userId, request);
    }

    private CartResponse add(String userId, CartBatchRequest request) {
        Integer building = request.buildingId();
        if (building != null && building <= 0) throw new BusinessException(ErrorCode.BAD_REQUEST);
        Map<Integer, Long> quantities = new HashMap<>();
        for (var line : request.items()) {
            if (line == null || line.prodId() == null || line.prodId() <= 0
                    || line.quantity() == null || line.quantity() <= 0
                    || quantities.put(line.prodId(), line.quantity().longValue()) != null) {
                throw new BusinessException(ErrorCode.BAD_REQUEST);
            }
        }

        Cart cart = lockCart(userId, request.expectedRevision());
        Map<Integer, CartItem> existing = new HashMap<>();
        if (cart != null && !request.replaceExisting()) {
            for (CartItem item : items(cart)) {
                if (!Objects.equals(item.getBuildingId(), building)) throw new BusinessException(ErrorCode.CART_CHANGED);
                existing.put(item.getProdId(), item);
                quantities.computeIfPresent(item.getProdId(), (id, qty) -> qty + item.getOrderQuantity());
            }
        }

        var products = validateStock(building, quantities);
        if (cart == null) {
            cart = cartRepository.save(Cart.builder().userId(userId).build());
        } else if (request.replaceExisting()) {
            cartItemRepository.deleteByCartId(cart.getCartId());
            // Flush deletes before inserting a replacement with the same unique key.
            cartItemRepository.flush();
        }
        for (var line : request.items()) {
            int productId = line.prodId();
            int quantity = quantities.get(productId).intValue();
            CartItem item = existing.get(productId);
            if (item == null) {
                cartItemRepository.save(CartItem.builder().cartId(cart.getCartId()).prodId(productId)
                    .buildingId(building).orderQuantity(quantity).orderPrice(products.get(productId).getProdPrice()).build());
            } else {
                item.changeQuantity(quantity);
            }
        }
        cart.contentsChanged();
        return checkedResponse(cart);
    }

    @Override
    public CartResponse updateQuantity(String userId, Integer cartItemId, CartQuantityUpdateRequest request) {
        if (request == null || request.getQuantity() == null || request.getQuantity() <= 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
        Cart cart = lockCart(userId, request.getExpectedRevision());
        CartItem item = ownedItem(cart, cartItemId);
        int quantity = request.getQuantity();
        validateStock(item.getBuildingId(), Map.of(item.getProdId(), (long) quantity));
        if (quantity == item.getOrderQuantity()) return buildResponse(cart);
        item.changeQuantity(quantity);
        cart.contentsChanged();
        return checkedResponse(cart);
    }

    @Override
    public CartResponse removeItem(String userId, Integer cartItemId, String expectedRevision) {
        Cart cart = lockCart(userId, expectedRevision);
        cartItemRepository.delete(ownedItem(cart, cartItemId));
        cart.contentsChanged();
        return buildResponse(cart);
    }

    @Override
    public void clear(String userId, String expectedRevision) {
        Cart cart = lockCart(userId, expectedRevision);
        if (cart == null) return;
        cartItemRepository.deleteByCartId(cart.getCartId());
        cart.contentsChanged();
    }

    private Cart currentCart(String userId) {
        if (userId == null || userId.isBlank()) throw new BusinessException(ErrorCode.UNAUTHORIZED);
        return cartRepository.findFirstByUserIdOrderByCartCreatedAtDescCartIdDesc(userId).orElse(null);
    }

    private Cart lockCart(String userId, String expectedRevision) {
        // Checkout uses the same account lock. It also exists before the first cart is created.
        if (userId == null || userId.isBlank()) throw new BusinessException(ErrorCode.UNAUTHORIZED);
        userRepository.findForCheckoutByUserId(userId).orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
        Cart cart = currentCart(userId);
        if (expectedRevision != null && !expectedRevision.equals(cart == null ? NEW_CART : cart.revision())) {
            throw new BusinessException(ErrorCode.CART_CHANGED);
        }
        return cart;
    }

    private CartItem ownedItem(Cart cart, Integer cartItemId) {
        if (cart == null) throw new BusinessException(ErrorCode.CART_NOT_FOUND);
        CartItem item = cartItemRepository.findById(cartItemId)
            .orElseThrow(() -> new BusinessException(ErrorCode.CART_ITEM_NOT_FOUND));
        if (!item.getCartId().equals(cart.getCartId())) throw new BusinessException(ErrorCode.FORBIDDEN);
        return item;
    }

    private List<CartItem> items(Cart cart) {
        return cartItemRepository.findByCartIdOrderByCartItemId(cart.getCartId());
    }

    private Map<Integer, Product> products(List<Integer> ids) {
        return productRepository.findByProdIdIn(ids).stream().collect(Collectors.toMap(Product::getProdId, p -> p));
    }

    private Map<Integer, Product> validateStock(Integer building, Map<Integer, Long> quantities) {
        List<Integer> ids = List.copyOf(quantities.keySet());
        var products = products(ids);
        Map<Integer, Integer> stock = building == null ? Map.of() :
            stockRepository.findByBuildingIdAndProdIdIn(building, ids).stream()
                .collect(Collectors.toMap(ProductBuildingStock::getProdId, ProductBuildingStock::getStock));
        for (Integer id : ids) {
            Product product = products.get(id);
            if (product == null) throw new BusinessException(ErrorCode.PRODUCT_NOT_FOUND);
            if (product.getProdSt() != ProductStatus.on_sale) throw new BusinessException(ErrorCode.PRODUCT_SOLD_OUT);
            if (product.getProdPrice().signum() < 0) throw new BusinessException(ErrorCode.PAYMENT_INVALID_TARGET);
            if (product.getProdPrice().compareTo(MAX_AMOUNT) > 0) throw new BusinessException(ErrorCode.PAYMENT_AMOUNT_TOO_LARGE);
            // Only legacy single-item clients can omit a building.
            int available = building == null ? product.getProdStock() : stock.getOrDefault(id, 0);
            if (quantities.get(id) > available) throw new BusinessException(ErrorCode.PRODUCT_OUT_OF_STOCK);
        }
        return products;
    }

    private CartResponse checkedResponse(Cart cart) {
        var response = buildResponse(cart);
        if (response.getTotalAmount().compareTo(MAX_AMOUNT) > 0) {
            throw new BusinessException(ErrorCode.PAYMENT_AMOUNT_TOO_LARGE);
        }
        return response;
    }

    private CartResponse buildResponse(Cart cart) {
        var items = items(cart);
        List<Integer> ids = items.stream().map(CartItem::getProdId).distinct().toList();
        Map<Integer, Product> products = ids.isEmpty() ? Map.of() : products(ids);
        Map<Integer, String> thumbnails = ids.isEmpty() ? Map.of() : cartFileQueryRepository.findProductThumbs(ids)
            .stream().collect(Collectors.toMap(CartFileQueryRepository.ProductThumbRow::getFileParentId,
                CartFileQueryRepository.ProductThumbRow::getFilePath));

        BigDecimal total = BigDecimal.ZERO;
        long quantity = 0;
        List<CartItemResponse> lines = new ArrayList<>();
        for (CartItem item : items) {
            Product product = products.get(item.getProdId());
            if (product == null) throw new BusinessException(ErrorCode.PRODUCT_NOT_FOUND);
            // Quote the current catalog price, as checkout does.
            BigDecimal amount = product.getProdPrice().multiply(BigDecimal.valueOf(item.getOrderQuantity()));
            total = total.add(amount);
            quantity += item.getOrderQuantity();
            lines.add(CartItemResponse.builder()
                .cartItemId(item.getCartItemId()).prodId(product.getProdId()).prodNm(product.getProdNm())
                .buildingId(item.getBuildingId()).orderPrice(product.getProdPrice())
                .orderQuantity(item.getOrderQuantity()).lineTotal(amount)
                .thumbnailPath(thumbnails.get(product.getProdId())).build());
        }
        if (quantity > Integer.MAX_VALUE) throw new BusinessException(ErrorCode.BAD_REQUEST);
        return CartResponse.builder().cartId(cart.getCartId()).userId(cart.getUserId()).cartRevision(cart.revision())
            .items(lines).totalAmount(total).totalQuantity((int) quantity).build();
    }
}
