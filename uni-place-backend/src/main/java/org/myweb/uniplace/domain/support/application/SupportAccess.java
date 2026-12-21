package org.myweb.uniplace.domain.support.application;

import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.domain.file.domain.enums.FileRefType;
import org.myweb.uniplace.domain.support.domain.entity.Qna;
import org.myweb.uniplace.domain.support.repository.ComplainRepository;
import org.myweb.uniplace.domain.support.repository.QnaRepository;
import org.myweb.uniplace.domain.user.domain.entity.User;
import org.myweb.uniplace.domain.user.repository.UserRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.security.AuthUser;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class SupportAccess {
    private final UserRepository users;
    private final ComplainRepository complaints;
    private final QnaRepository questions;

    public boolean currentMember(Object principal) {
        return principal instanceof AuthUser user && !"guest".equalsIgnoreCase(user.getRole())
                && users.findById(user.getUserId()).filter(User::canLogin)
                        .filter(account -> account.getUserRole().name().equalsIgnoreCase(user.getRole())).isPresent();
    }

    public boolean canWrite(Object principal) {
        return principal instanceof AuthUser user && currentMember(user)
                && ("tenant".equalsIgnoreCase(user.getRole()) || "admin".equalsIgnoreCase(user.getRole()));
    }

    public void authorizeAttachment(String type, Integer id, AuthUser principal, boolean adminRoute, boolean write) {
        if (principal == null) throw new BusinessException(ErrorCode.UNAUTHORIZED);
        if (!currentMember(principal)) throw new BusinessException(ErrorCode.FORBIDDEN);
        boolean admin = "admin".equalsIgnoreCase(principal.getRole());
        if (!admin && (adminRoute || (write && !"tenant".equalsIgnoreCase(principal.getRole())))) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        if (id == null) throw new BusinessException(ErrorCode.BAD_REQUEST);

        String owner;
        if (FileRefType.COMPLAIN.matches(type)) {
            owner = complaints.findById(id).orElseThrow(() -> new BusinessException(ErrorCode.FILE_NOT_FOUND)).getUserId();
        } else if (FileRefType.QNA.matches(type)) {
            Qna item = questions.findById(id).orElseThrow(() -> new BusinessException(ErrorCode.FILE_NOT_FOUND));
            // An answer belongs to the question's reader, but only a moderator may attach or remove its files.
            if (write && !admin && !item.isQuestion()) throw new BusinessException(ErrorCode.FORBIDDEN);
            owner = questionFor(item).getUserId();
        } else {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        if (!admin && !principal.getUserId().equals(owner)) throw new BusinessException(ErrorCode.FORBIDDEN);
    }

    Qna questionFor(Qna item) {
        if (item.isQuestion()) return item;
        if (item.getParentId() == null || !Integer.valueOf(1).equals(item.getQnaLev())) {
            throw new BusinessException(ErrorCode.QNA_NOT_FOUND);
        }
        return questions.findById(item.getParentId()).filter(Qna::isQuestion)
                .orElseThrow(() -> new BusinessException(ErrorCode.QNA_NOT_FOUND));
    }
}
