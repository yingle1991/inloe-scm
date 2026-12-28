package com.inloe.poc.auth;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authentication.event.AuthenticationFailureBadCredentialsEvent;
import org.springframework.security.authentication.event.AuthenticationFailureDisabledEvent;
import org.springframework.security.authentication.event.AuthenticationSuccessEvent;
import org.springframework.security.core.Authentication;

class LoginAuditListenerTest {

    private LoginAuditService audit;
    private LoginAuditListener listener;

    @BeforeEach
    void setUp() {
        audit = mock(LoginAuditService.class);
        listener = new LoginAuditListener(audit);
    }

    @Test
    void formLoginSuccessIsAuditedAsFormLogin() {
        PilotUserPrincipal user = principal("ADMIN");
        Authentication authentication = UsernamePasswordAuthenticationToken.authenticated(
                user, "n/a", user.getAuthorities());

        listener.onSuccess(new AuthenticationSuccessEvent(authentication));

        verify(audit).recordSuccess("admin1", LoginSource.FORM_LOGIN);
    }

    @Test
    void apiTokenSuccessIsDeferredToTokenService() {
        PilotUserPrincipal user = principal("ADMIN");
        UsernamePasswordAuthenticationToken authentication = UsernamePasswordAuthenticationToken.authenticated(
                user, "n/a", user.getAuthorities());
        authentication.setDetails(LoginSource.API_TOKEN);

        listener.onSuccess(new AuthenticationSuccessEvent(authentication));

        verifyNoInteractions(audit);
    }

    @Test
    void badCredentialsEventIsRecorded() {
        listener.onFailure(new AuthenticationFailureBadCredentialsEvent(
                UsernamePasswordAuthenticationToken.unauthenticated("admin1", "wrong"),
                new BadCredentialsException("bad")));

        verify(audit).recordFailure("admin1", LoginSource.FORM_LOGIN);
    }

    @Test
    void nonCredentialFailureIsRecordedAsRejected() {
        listener.onFailure(new AuthenticationFailureDisabledEvent(
                UsernamePasswordAuthenticationToken.unauthenticated("admin1", "secret"),
                new DisabledException("disabled")));

        verify(audit).recordRejected("admin1", "DisabledException", LoginSource.FORM_LOGIN);
    }

    @Test
    void apiTokenFailureIsDeferredToTokenService() {
        Authentication request = tokenRequest();

        listener.onFailure(new AuthenticationFailureBadCredentialsEvent(
                request, new BadCredentialsException("bad")));

        verifyNoInteractions(audit);
    }

    private static Authentication tokenRequest() {
        UsernamePasswordAuthenticationToken request =
                UsernamePasswordAuthenticationToken.unauthenticated("admin1", "wrong");
        request.setDetails(LoginSource.API_TOKEN);
        return request;
    }

    private static PilotUserPrincipal principal(String role) {
        return new PilotUserPrincipal(
                "usr_test", "admin1", "hash", "测试管理员", "tenant_001", "project_001", role,
                true, null);
    }
}
