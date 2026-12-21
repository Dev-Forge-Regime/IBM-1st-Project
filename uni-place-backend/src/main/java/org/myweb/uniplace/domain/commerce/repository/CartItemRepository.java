package org.myweb.uniplace.domain.commerce.repository;

import java.util.List;

import org.myweb.uniplace.domain.commerce.domain.entity.CartItem;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CartItemRepository extends JpaRepository<CartItem, Integer> {

    List<CartItem> findByCartIdOrderByCartItemId(Integer cartId);

    void deleteByCartId(Integer cartId);
}
