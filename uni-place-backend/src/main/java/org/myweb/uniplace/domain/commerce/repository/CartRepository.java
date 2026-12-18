// org/myweb/uniplace/domain/commerce/repository/CartRepository.java
package org.myweb.uniplace.domain.commerce.repository;

import java.util.Optional;

import org.myweb.uniplace.domain.commerce.domain.entity.Cart;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CartRepository extends JpaRepository<Cart, Integer> {

    Optional<Cart> findFirstByUserIdOrderByCartCreatedAtDescCartIdDesc(String userId);
}
