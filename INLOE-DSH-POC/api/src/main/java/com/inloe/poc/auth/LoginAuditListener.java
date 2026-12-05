package com.inloe.poc.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.event.AbstractAuthenticationFailureEvent;
import org.springframework.security.authentication.event.AuthenticationSuccessEvent;
import org.springframework.stereotype.Component;

/**
 * 登录成功/失败旁路：只影响计数、锁定与审计，不阻断认证结果。
 */
@Component
public class LoginAuditListener {

    private static final Logger log = LoggerFactory.getLogger(LoginAuditListener.class);

    private final AuthRepository repository;
    private final PilotAuthProperties props;

    public LoginAuditListener(AuthRepository repository, PilotAuthProperties props) {
        this.repository = repository;
        this.props = props;
    }

    @EventListener
    public void onSuccess(AuthenticationSuccessEvent event) {
        if (!(event.getAuthentication().getPrincipal() instanceof PilotUserPrincipal user)) {
            return;
        }
        try {
            repository.recordSuccess(user.username());
            repository.auditLogin(user.username(), "LOGIN_SUCCEEDED",
                    "{\"source\":\"form-login\",\"result\":\"SUCCESS\"}");
        } catch (RuntimeException e) {
            log.warn("login success bookkeeping failed for {}: {}", user.username(), e.getMessage());
        }
    }

    @EventListener
    public void onFailure(AbstractAuthenticationFailureEvent event) {
        String username = event.getAuthentication() == null ? "unknown" : event.getAuthentication().getName();
        try {
            if (event.getException() instanceof BadCredentialsException) {
                boolean locked = repository.recordFailure(username, props.maxFailedAttempts(), props.lockMinutes());
                repository.auditLogin(username, "LOGIN_FAILED",
                        "{\"source\":\"form-login\",\"result\":\"FAILED\",\"reason\":\"BAD_CREDENTIALS\"}");
                if (locked) {
                    repository.auditLogin(username, "LOGIN_LOCKED",
                            "{\"result\":\"FAILED\",\"reason\":\"LOCKED\",\"lockMinutes\":" + props.lockMinutes() + "}");
                }
            } else {
                repository.auditLogin(username, "LOGIN_REJECTED",
                        "{\"result\":\"FAILED\",\"reason\":\"" + event.getException().getClass().getSimpleName() + "\"}");
            }
        } catch (RuntimeException e) {
            log.warn("login failure bookkeeping failed for {}: {}", username, e.getMessage());
        }
    }
}
