package org.myweb.uniplace.global.security;

import org.springframework.security.core.context.SecurityContextHolder;

public record CurrentViewer(String userId, boolean administrator) {
    public static CurrentViewer current(CurrentAdministrator administrators) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof AuthUser user)
                || "guest".equalsIgnoreCase(user.getRole())) {
            return new CurrentViewer(null, false);
        }
        return new CurrentViewer(user.getUserId(), administrators.matches(user));
    }

    public boolean owns(String authorId) {
        return userId != null && userId.equals(authorId);
    }
}
