package org.myweb.uniplace.domain.file.application;

import java.util.function.Predicate;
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

    Predicate<Integer> readableAttachments(Integer contractId, AuthUser principal, boolean adminRoute) {
        User account = requireAccount(principal);
        boolean admin = "admin".equalsIgnoreCase(principal.getRole()) && account.getUserRole() == UserRole.admin;
        var contract = contracts.findById(contractId)
                .orElseThrow(() -> new BusinessException(ErrorCode.FORBIDDEN));
        if (!admin && (adminRoute || !account.getUserId().equals(contract.getUser().getUserId()))) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        // Replaced attachments may still have active file rows.
        return id -> id != null && (id.equals(contract.getContractPdfFileId())
                || id.equals(contract.getLessorSignFileId()));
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
