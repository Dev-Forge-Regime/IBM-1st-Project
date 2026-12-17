package org.myweb.uniplace.domain.user.repository;

import jakarta.persistence.LockModeType;
import org.myweb.uniplace.domain.user.domain.entity.User;
import org.myweb.uniplace.domain.user.domain.enums.UserRole;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.Optional;

public interface UserRepository extends JpaRepository<User, String> {

    @Lock(LockModeType.PESSIMISTIC_READ)
    Optional<User> findLockedByUserId(String userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<User> findForCheckoutByUserId(String userId);

    Optional<User> findByUserEmail(String userEmail);

    boolean existsByUserEmail(String userEmail);

    boolean existsByUserTel(String userTel);

    boolean existsByUserNickname(String userNickname);

    List<User> findAllByUserRole(UserRole userRole);

    Page<User> findByUserRole(UserRole userRole, Pageable pageable);

    boolean existsByUserIdAndUserRole(String userId, UserRole userRole);

    // 아이디 찾기: 이름 + 전화번호 일치
    Optional<User> findByUserNmAndUserTel(String userNm, String userTel);
}
