package org.myweb.uniplace.domain.community.application;

import org.myweb.uniplace.global.security.AuthUser;
import org.myweb.uniplace.global.security.CurrentAdministrator;
import org.springframework.security.core.context.SecurityContextHolder;

record CommunityViewer(String userId, boolean administrator) {
    static CommunityViewer current(CurrentAdministrator administrators) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof AuthUser user)
                || "guest".equalsIgnoreCase(user.getRole())) {
            return new CommunityViewer(null, false);
        }
        return new CommunityViewer(user.getUserId(), administrators.matches(user));
    }

    boolean owns(String authorId) {
        return userId != null && userId.equals(authorId);
    }
}
