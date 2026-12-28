package com.inloe.poc.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

class AuthTokenServiceTest {

    private AuthenticationManager authenticationManager;
    private AuthRepository users;
    private AuthSessionRepository sessions;
    private LoginAuditService audit;
    private AuthTokenService service;

    @BeforeEach
    void setUp() {
        authenticationManager = mock(AuthenticationManager.class);
        users = mock(AuthRepository.class);
        sessions = mock(AuthSessionRepository.class);
        audit = mock(LoginAuditService.class);
        service = new AuthTokenService(
                authenticationManager,
                new AuthPermissions(),
                users,
                sessions,
                audit,
                new PilotAuthProperties(5, 15, 8, null));
    }

    @Test
    void successfulLoginIssuesHashedTokenAndAuditsSuccess() {
        PilotUserPrincipal user = principal("ADMIN", "研发部");
        Authentication authenticated = UsernamePasswordAuthenticationToken.authenticated(
                user, null, user.getAuthorities());
        when(authenticationManager.authenticate(any())).thenReturn(authenticated);
        Instant before = Instant.now();

        AuthTokenService.LoginResult result = service.login(" admin1 ", "secret", null);

        ArgumentCaptor<Authentication> authRequest = ArgumentCaptor.forClass(Authentication.class);
        verify(authenticationManager).authenticate(authRequest.capture());
        assertThat(authRequest.getValue().getName()).isEqualTo("admin1");
        assertThat(authRequest.getValue().getDetails()).isEqualTo(LoginSource.API_TOKEN);

        assertThat(result.token()).isNotBlank().hasSize(43);
        assertThat(result.expiresIn()).isEqualTo(Duration.ofHours(8).toSeconds());
        assertThat(result.permissions()).containsExactly("admin");
        assertThat(result.identity())
                .containsEntry("username", "admin1")
                .containsEntry("user_id", "usr_1")
                .containsEntry("name", "管理员")
                .containsEntry("dept", "研发部")
                .containsEntry("role", "ADMIN")
                .containsEntry("tenant_id", "tenant_001")
                .containsEntry("project_id", "project_001");

        ArgumentCaptor<String> sessionId = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> tokenHash = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Instant> expiresAt = ArgumentCaptor.forClass(Instant.class);
        verify(sessions).insert(
                sessionId.capture(),
                tokenHash.capture(),
                eq("usr_1"),
                eq("tenant_001"),
                eq("admin1"),
                eq("ADMIN"),
                eq("inloe"),
                expiresAt.capture());
        assertThat(sessionId.getValue()).startsWith("ses_").hasSize(26);
        assertThat(tokenHash.getValue()).isEqualTo(AuthTokenService.hashToken(result.token()));
        assertThat(tokenHash.getValue()).hasSize(64).isNotEqualTo(result.token());
        assertThat(expiresAt.getValue())
                .isBetween(before.plus(Duration.ofHours(8)).minusSeconds(2),
                        Instant.now().plus(Duration.ofHours(8)).plusSeconds(2));
        verify(audit).recordSuccess("admin1", LoginSource.API_TOKEN);
        verify(audit, never()).recordFailure(anyString(), any());
    }

    @Test
    void nonAdminRolesReceiveViewerPermission() {
        for (String role : List.of("SUBMITTER", "APPROVER", "ANALYST", "SUPPLIER")) {
            PilotUserPrincipal user = principal(role, null);
            Authentication authenticated = UsernamePasswordAuthenticationToken.authenticated(
                    user, null, user.getAuthorities());
            when(authenticationManager.authenticate(any())).thenReturn(authenticated);

            AuthTokenService.LoginResult result = service.login("admin1", "secret", "inloe");

            assertThat(result.permissions()).containsExactly("viewer");
        }
    }

    @Test
    void badCredentialsCountsFailureAndReturns401() {
        when(authenticationManager.authenticate(any()))
                .thenThrow(new BadCredentialsException("bad"));

        assertThatThrownBy(() -> service.login("admin1", "wrong", "inloe"))
                .isInstanceOfSatisfying(TokenLoginException.class, error -> {
                    assertThat(error.status()).isEqualTo(401);
                    assertThat(error.code()).isEqualTo("BAD_CREDENTIALS");
                });

        verify(audit).recordFailure("admin1", LoginSource.API_TOKEN);
        verify(audit, never()).recordSuccess(anyString(), any());
        verifyNoInteractions(sessions);
    }

    @Test
    void lockedAccountIsRejectedWithoutIncrementingFailures() {
        when(authenticationManager.authenticate(any())).thenThrow(new LockedException("locked"));

        assertThatThrownBy(() -> service.login("admin1", "secret", "inloe"))
                .isInstanceOfSatisfying(TokenLoginException.class, error -> {
                    assertThat(error.status()).isEqualTo(401);
                    assertThat(error.code()).isEqualTo("ACCOUNT_LOCKED");
                });

        verify(audit).recordRejected("admin1", "ACCOUNT_LOCKED", LoginSource.API_TOKEN);
        verify(audit, never()).recordFailure(anyString(), any());
        verifyNoInteractions(sessions);
    }

    @Test
    void disabledAccountIsRejected() {
        when(authenticationManager.authenticate(any())).thenThrow(new DisabledException("disabled"));

        assertThatThrownBy(() -> service.login("admin1", "secret", "inloe"))
                .isInstanceOfSatisfying(TokenLoginException.class, error -> {
                    assertThat(error.status()).isEqualTo(401);
                    assertThat(error.code()).isEqualTo("ACCOUNT_DISABLED");
                });

        verify(audit).recordRejected("admin1", "ACCOUNT_DISABLED", LoginSource.API_TOKEN);
        verify(audit, never()).recordFailure(anyString(), any());
        verifyNoInteractions(sessions);
    }

    @Test
    void roleWithoutPermissionGets403AndNoToken() {
        PilotUserPrincipal user = principal("GUEST", null);
        Authentication authenticated = UsernamePasswordAuthenticationToken.authenticated(
                user, null, user.getAuthorities());
        when(authenticationManager.authenticate(any())).thenReturn(authenticated);

        assertThatThrownBy(() -> service.login("admin1", "secret", "inloe"))
                .isInstanceOfSatisfying(TokenLoginException.class, error -> {
                    assertThat(error.status()).isEqualTo(403);
                    assertThat(error.code()).isEqualTo("NO_APP_PERMISSION");
                });

        verify(audit).recordRejected("admin1", "NO_APP_PERMISSION", LoginSource.API_TOKEN);
        verify(audit, never()).recordSuccess(anyString(), any());
        verifyNoInteractions(sessions);
    }

    @Test
    void unknownAppGets403AndNoToken() {
        PilotUserPrincipal user = principal("ADMIN", null);
        Authentication authenticated = UsernamePasswordAuthenticationToken.authenticated(
                user, null, user.getAuthorities());
        when(authenticationManager.authenticate(any())).thenReturn(authenticated);

        assertThatThrownBy(() -> service.login("admin1", "secret", "other"))
                .isInstanceOfSatisfying(TokenLoginException.class, error -> {
                    assertThat(error.status()).isEqualTo(403);
                    assertThat(error.code()).isEqualTo("NO_APP_PERMISSION");
                });

        verify(audit).recordRejected("admin1", "NO_APP_PERMISSION", LoginSource.API_TOKEN);
        verifyNoInteractions(sessions);
    }

    @Test
    void tokenPersistFailureReturns503WithoutSuccessAudit() {
        PilotUserPrincipal user = principal("ADMIN", null);
        Authentication authenticated = UsernamePasswordAuthenticationToken.authenticated(
                user, null, user.getAuthorities());
        when(authenticationManager.authenticate(any())).thenReturn(authenticated);
        doThrow(new IllegalStateException("db down")).when(sessions)
                .insert(anyString(), anyString(), anyString(), anyString(), anyString(), anyString(),
                        anyString(), any(Instant.class));

        assertThatThrownBy(() -> service.login("admin1", "secret", "inloe"))
                .isInstanceOfSatisfying(TokenLoginException.class, error -> {
                    assertThat(error.status()).isEqualTo(503);
                    assertThat(error.code()).isEqualTo("AUTH_UNAVAILABLE");
                });

        verify(audit).recordRejected("admin1", "TOKEN_ISSUE_FAILED", LoginSource.API_TOKEN);
        verify(audit, never()).recordSuccess(anyString(), any());
    }

    @Test
    void hashTokenIsStableSha256Hex() {
        String hash = AuthTokenService.hashToken("abc");

        assertThat(hash).isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }

    @Test
    void verifyReturnsLiveIdentityPermissionsAndRemainingTtl() {
        Instant expiresAt = Instant.now().plusSeconds(3600);
        stubActiveSession("raw-token", expiresAt);
        when(users.findById("tenant_001", "usr_1"))
                .thenReturn(Optional.of(principal("ANALYST", "研发部")));

        AuthTokenService.VerifyResult result = service.verify("raw-token");

        assertThat(result.identity())
                .containsEntry("username", "admin1")
                .containsEntry("user_id", "usr_1")
                .containsEntry("dept", "研发部")
                .containsEntry("role", "ANALYST");
        assertThat(result.permissions()).containsExactly("viewer");
        assertThat(result.expiresIn()).isBetween(3598L, 3600L);
        assertThat(result.expiresAt()).isEqualTo(expiresAt);
        verify(sessions).touch(eq("ses_1"), any(Instant.class));
        verifyNoInteractions(audit);
    }

    @Test
    void verifyUsesLiveRoleInsteadOfSessionSnapshot() {
        stubActiveSession("raw-token", Instant.now().plusSeconds(3600));
        when(users.findById("tenant_001", "usr_1"))
                .thenReturn(Optional.of(principal("GUEST", null)));

        assertThatThrownBy(() -> service.verify("raw-token"))
                .isInstanceOfSatisfying(TokenLoginException.class, error -> {
                    assertThat(error.status()).isEqualTo(403);
                    assertThat(error.code()).isEqualTo("NO_APP_PERMISSION");
                });

        verify(audit).recordRejected("admin1", "NO_APP_PERMISSION", LoginSource.API_TOKEN);
        verify(sessions, never()).touch(anyString(), any(Instant.class));
    }

    @Test
    void verifyRejectsUnknownExpiredOrRevokedToken() {
        when(sessions.findActive(anyString(), any(Instant.class))).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.verify("unknown-token"))
                .isInstanceOfSatisfying(TokenLoginException.class, error -> {
                    assertThat(error.status()).isEqualTo(401);
                    assertThat(error.code()).isEqualTo("TOKEN_INVALID");
                });

        verify(sessions).findActive(eq(AuthTokenService.hashToken("unknown-token")), any(Instant.class));
        verifyNoInteractions(users, audit);
    }

    @Test
    void verifyRejectsDeletedUser() {
        stubActiveSession("raw-token", Instant.now().plusSeconds(3600));
        when(users.findById("tenant_001", "usr_1")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.verify("raw-token"))
                .isInstanceOfSatisfying(TokenLoginException.class, error -> {
                    assertThat(error.status()).isEqualTo(401);
                    assertThat(error.code()).isEqualTo("TOKEN_INVALID");
                });

        verifyNoInteractions(audit);
    }

    @Test
    void verifyKeepsWorkingWhileAccountIsLockedForPasswordLogin() {
        stubActiveSession("raw-token", Instant.now().plusSeconds(3600));
        when(users.findById("tenant_001", "usr_1"))
                .thenReturn(Optional.of(lockedPrincipal()));

        AuthTokenService.VerifyResult result = service.verify("raw-token");

        assertThat(result.identity()).containsEntry("username", "admin1");
        assertThat(result.permissions()).containsExactly("admin");
        verify(sessions).touch(eq("ses_1"), any(Instant.class));
        verifyNoInteractions(audit);
    }

    @Test
    void verifyRejectsDisabledAccount() {
        stubActiveSession("raw-token", Instant.now().plusSeconds(3600));
        when(users.findById("tenant_001", "usr_1"))
                .thenReturn(Optional.of(new PilotUserPrincipal(
                        "usr_1", "admin1", "hash", "管理员", "tenant_001", "project_001", "ADMIN",
                        false, null)));

        assertThatThrownBy(() -> service.verify("raw-token"))
                .isInstanceOfSatisfying(TokenLoginException.class, error -> {
                    assertThat(error.status()).isEqualTo(401);
                    assertThat(error.code()).isEqualTo("ACCOUNT_DISABLED");
                });

        verify(audit).recordRejected("admin1", "ACCOUNT_DISABLED", LoginSource.API_TOKEN);
        verify(sessions, never()).touch(anyString(), any(Instant.class));
    }

    @Test
    void verifyStorageFailureReturns503() {
        when(sessions.findActive(anyString(), any(Instant.class)))
                .thenThrow(new IllegalStateException("db down"));

        assertThatThrownBy(() -> service.verify("raw-token"))
                .isInstanceOfSatisfying(TokenLoginException.class, error -> {
                    assertThat(error.status()).isEqualTo(503);
                    assertThat(error.code()).isEqualTo("AUTH_UNAVAILABLE");
                });

        verifyNoInteractions(audit);
    }

    @Test
    void logoutRevokesActiveTokenAndAudits() {
        stubActiveSession("raw-token", Instant.now().plusSeconds(3600));
        when(sessions.revoke(anyString(), any(Instant.class))).thenReturn(true);

        service.logout("raw-token");

        verify(sessions).revoke(eq(AuthTokenService.hashToken("raw-token")), any(Instant.class));
        verify(audit).recordLogout("admin1", LoginSource.API_TOKEN);
        verifyNoInteractions(users);
    }

    @Test
    void logoutIsIdempotentForUnknownToken() {
        when(sessions.findActive(anyString(), any(Instant.class))).thenReturn(Optional.empty());

        service.logout("unknown-token");

        verify(sessions, never()).revoke(anyString(), any(Instant.class));
        verifyNoInteractions(audit);
    }

    @Test
    void logoutSkipsAuditWhenTokenAlreadyRevoked() {
        stubActiveSession("raw-token", Instant.now().plusSeconds(3600));
        when(sessions.revoke(anyString(), any(Instant.class))).thenReturn(false);

        service.logout("raw-token");

        verify(sessions).revoke(anyString(), any(Instant.class));
        verifyNoInteractions(audit);
    }

    @Test
    void logoutStorageFailureReturns503() {
        when(sessions.findActive(anyString(), any(Instant.class)))
                .thenThrow(new IllegalStateException("db down"));

        assertThatThrownBy(() -> service.logout("raw-token"))
                .isInstanceOfSatisfying(TokenLoginException.class, error -> {
                    assertThat(error.status()).isEqualTo(503);
                    assertThat(error.code()).isEqualTo("AUTH_UNAVAILABLE");
                });
    }

    private void stubActiveSession(String token, Instant expiresAt) {
        when(sessions.findActive(eq(AuthTokenService.hashToken(token)), any(Instant.class)))
                .thenReturn(Optional.of(new AuthSessionRepository.SessionRow(
                        "ses_1", "usr_1", "tenant_001", "admin1", "inloe", expiresAt)));
    }

    private static PilotUserPrincipal lockedPrincipal() {
        return new PilotUserPrincipal(
                "usr_1", "admin1", "hash", "管理员", "tenant_001", "project_001", "ADMIN",
                true, Instant.now().plusSeconds(600), null, null, null);
    }

    private static PilotUserPrincipal principal(String role, String orgName) {
        return new PilotUserPrincipal(
                "usr_1", "admin1", "hash", "管理员", "tenant_001", "project_001", role,
                true, null, "org_1", orgName, null);
    }
}
