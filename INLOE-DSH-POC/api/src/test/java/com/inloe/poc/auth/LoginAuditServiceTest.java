package com.inloe.poc.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LoginAuditServiceTest {

    private AuthRepository repository;
    private LoginAuditService audit;

    @BeforeEach
    void setUp() {
        repository = mock(AuthRepository.class);
        audit = new LoginAuditService(repository, new PilotAuthProperties(5, 15, 8, null));
    }

    @Test
    void successResetsFailuresAndAuditsSource() {
        audit.recordSuccess("admin1", LoginSource.API_TOKEN);

        verify(repository).recordSuccess("admin1");
        verify(repository).auditLogin("admin1", "LOGIN_SUCCEEDED",
                "{\"source\":\"api-token\",\"result\":\"SUCCESS\"}");
    }

    @Test
    void failureIncrementsAndWritesLockedWhenThresholdReached() {
        when(repository.recordFailure("admin1", 5, 15)).thenReturn(true);

        assertThat(audit.recordFailure("admin1", LoginSource.API_TOKEN)).isTrue();

        verify(repository).recordFailure("admin1", 5, 15);
        verify(repository).auditLogin("admin1", "LOGIN_FAILED",
                "{\"source\":\"api-token\",\"result\":\"FAILED\",\"reason\":\"BAD_CREDENTIALS\"}");
        verify(repository).auditLogin("admin1", "LOGIN_LOCKED",
                "{\"source\":\"api-token\",\"result\":\"FAILED\",\"reason\":\"LOCKED\",\"lockMinutes\":15}");
    }

    @Test
    void failureBelowThresholdDoesNotWriteLocked() {
        when(repository.recordFailure("admin1", 5, 15)).thenReturn(false);

        assertThat(audit.recordFailure("admin1", LoginSource.FORM_LOGIN)).isFalse();

        verify(repository).auditLogin("admin1", "LOGIN_FAILED",
                "{\"source\":\"form-login\",\"result\":\"FAILED\",\"reason\":\"BAD_CREDENTIALS\"}");
        verify(repository, never()).auditLogin("admin1", "LOGIN_LOCKED",
                "{\"source\":\"form-login\",\"result\":\"FAILED\",\"reason\":\"LOCKED\",\"lockMinutes\":15}");
    }

    @Test
    void rejectionAuditsReason() {
        audit.recordRejected("admin1", "ACCOUNT_LOCKED", LoginSource.API_TOKEN);

        verify(repository).auditLogin("admin1", "LOGIN_REJECTED",
                "{\"source\":\"api-token\",\"result\":\"FAILED\",\"reason\":\"ACCOUNT_LOCKED\"}");
    }

    @Test
    void logoutAuditsSource() {
        audit.recordLogout("admin1", LoginSource.API_TOKEN);

        verify(repository).auditLogin("admin1", "LOGOUT",
                "{\"source\":\"api-token\",\"result\":\"SUCCESS\"}");
        verify(repository, never()).recordSuccess("admin1");
    }

    @Test
    void bookkeepingFailuresDoNotBreakLoginFlow() {
        when(repository.recordFailure("admin1", 5, 15)).thenThrow(new IllegalStateException("db down"));

        assertThatCode(() -> audit.recordFailure("admin1", LoginSource.API_TOKEN)).doesNotThrowAnyException();
        assertThat(audit.recordFailure("admin1", LoginSource.API_TOKEN)).isFalse();
    }
}
