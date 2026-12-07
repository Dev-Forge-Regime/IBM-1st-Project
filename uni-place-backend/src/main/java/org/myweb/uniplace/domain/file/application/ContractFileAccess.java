package org.myweb.uniplace.domain.file.application;

import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.domain.contract.repository.ContractRepository;
import org.myweb.uniplace.domain.user.domain.entity.User;
import org.myweb.uniplace.domain.user.domain.enums.UserRole;
import org.myweb.uniplace.domain.user.repository.UserRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.security.AuthUser;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
class ContractFileAccess {
    private final ContractRepository contracts;
    private final UserRepository users;

    void authorizeRead(Integer contractId, AuthUser principal, boolean adminRoute) {
        User account = requireAccount(principal);
        if (account.getUserRole() == UserRole.admin) {
            return;
        }
        if (adminRoute || !contracts.existsByContractIdAndUser_UserId(contractId, account.getUserId())) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
    }

    void authorizeDelete(AuthUser principal) {
        if (requireAccount(principal).getUserRole() != UserRole.admin) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
    }

    private User requireAccount(AuthUser principal) {
        if (principal == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        if ("guest".equalsIgnoreCase(principal.getRole())) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        return users.findById(principal.getUserId()).filter(User::canLogin)
                .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED));
    }
}
