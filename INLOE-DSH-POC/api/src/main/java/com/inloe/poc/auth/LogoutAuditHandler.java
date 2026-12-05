package com.inloe.poc.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.logout.LogoutHandler;
import org.springframework.stereotype.Component;

@Component
public class LogoutAuditHandler implements LogoutHandler {

    private static final Logger log = LoggerFactory.getLogger(LogoutAuditHandler.class);

    private final AuthRepository repository;

    public LogoutAuditHandler(AuthRepository repository) {
        this.repository = repository;
    }

    @Override
    public void logout(HttpServletRequest request, HttpServletResponse response, Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof PilotUserPrincipal user)) {
            return;
        }
        try {
            repository.auditLogin(user.username(), "LOGOUT",
                    "{\"source\":\"form-logout\",\"result\":\"SUCCESS\"}");
        } catch (RuntimeException e) {
            log.warn("logout audit failed for {}: {}", user.username(), e.getMessage());
        }
    }
}
