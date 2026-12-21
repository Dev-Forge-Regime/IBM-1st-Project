package org.myweb.uniplace.global.security;

import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.domain.user.domain.entity.User;
import org.myweb.uniplace.domain.user.domain.enums.UserRole;
import org.myweb.uniplace.domain.user.repository.UserRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class CurrentAdministrator {
    private final UserRepository users;

    public boolean matches(Object principal) {
        return principal instanceof AuthUser user && "admin".equalsIgnoreCase(user.getRole())
                && users.findById(user.getUserId()).filter(User::canLogin)
                        .filter(account -> account.getUserRole() == UserRole.admin).isPresent();
    }

    public void require(AuthUser principal) {
        if (principal == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        if (!matches(principal)) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
    }
}
