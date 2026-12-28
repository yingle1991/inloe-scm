package com.inloe.poc.auth;

import org.springframework.context.event.EventListener;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.event.AbstractAuthenticationFailureEvent;
import org.springframework.security.authentication.event.AuthenticationSuccessEvent;
import org.springframework.stereotype.Component;

/**
 * 浏览器/表单登录成功或失败的事件旁路。
 * 令牌登录由 AuthTokenService 在签发成功后统一记账，这里跳过其认证事件。
 */
@Component
public class LoginAuditListener {

    private final LoginAuditService audit;

    public LoginAuditListener(LoginAuditService audit) {
        this.audit = audit;
    }

    @EventListener
    public void onSuccess(AuthenticationSuccessEvent event) {
        if (!(event.getAuthentication().getPrincipal() instanceof PilotUserPrincipal user)) {
            return;
        }
        LoginSource source = LoginSource.of(event.getAuthentication());
        if (source == LoginSource.API_TOKEN) {
            return;
        }
        audit.recordSuccess(user.username(), source);
    }

    @EventListener
    public void onFailure(AbstractAuthenticationFailureEvent event) {
        LoginSource source = LoginSource.of(event.getAuthentication());
        if (source == LoginSource.API_TOKEN) {
            return;
        }
        String username = event.getAuthentication() == null ? "unknown" : event.getAuthentication().getName();
        if (event.getException() instanceof BadCredentialsException) {
            audit.recordFailure(username, source);
        } else {
            audit.recordRejected(username, event.getException().getClass().getSimpleName(), source);
        }
    }
}
