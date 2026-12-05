package com.inloe.poc.auth;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.inloe.poc.persistence.TaskAccess;
import com.inloe.poc.persistence.TaskPersistence;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

class TaskAccessGuardTest {

    private TaskPersistence persistence;
    private TaskAccessGuard guard;

    @BeforeEach
    void setUp() {
        persistence = mock(TaskPersistence.class);
        guard = new TaskAccessGuard(persistence);
        when(persistence.findTaskAccess("task_1"))
                .thenReturn(Optional.of(new TaskAccess("tenant_001", "project_001", "usr_submitter")));
    }

    @Test
    void approverFromSameProjectCanApprove() {
        PilotUserPrincipal approver = user("usr_approver", "APPROVER", "project_001");
        assertDoesNotThrow(() -> guard.requireApprove("task_1", approver));
    }

    @Test
    void creatorCannotApproveOwnTask() {
        PilotUserPrincipal creator = user("usr_submitter", "APPROVER", "project_001");
        assertThrows(AccessDeniedException.class, () -> guard.requireApprove("task_1", creator));
    }

    @Test
    void submitterCannotApprove() {
        PilotUserPrincipal submitter = user("usr_other", "SUBMITTER", "project_001");
        assertThrows(AccessDeniedException.class, () -> guard.requireApprove("task_1", submitter));
    }

    @Test
    void otherProjectCannotView() {
        PilotUserPrincipal approver = user("usr_approver", "APPROVER", "project_002");
        assertThrows(AccessDeniedException.class, () -> guard.requireView("task_1", approver));
    }

    @Test
    void nonAdminWithoutProjectCannotView() {
        PilotUserPrincipal approver = user("usr_approver", "APPROVER", null);
        assertThrows(AccessDeniedException.class, () -> guard.requireView("task_1", approver));
    }

    @Test
    void adminCanCancelAcrossProjectsInTenant() {
        PilotUserPrincipal admin = user("usr_admin", "ADMIN", null);
        assertDoesNotThrow(() -> guard.requireCancel("task_1", admin));
    }

    @Test
    void otherSubmitterCannotCancel() {
        PilotUserPrincipal submitter = user("usr_other", "SUBMITTER", "project_001");
        assertThrows(AccessDeniedException.class, () -> guard.requireCancel("task_1", submitter));
    }

    @Test
    void createRequiresMatchingTenantAndProject() {
        PilotUserPrincipal submitter = user("usr_submitter", "SUBMITTER", "project_001");
        assertThrows(AccessDeniedException.class,
                () -> guard.requireCreate(submitter, "tenant_002", "project_001"));
        assertThrows(AccessDeniedException.class,
                () -> guard.requireCreate(submitter, "tenant_001", "project_002"));
        assertDoesNotThrow(() -> guard.requireCreate(submitter, "tenant_001", "project_001"));
    }

    private static PilotUserPrincipal user(String userId, String role, String projectId) {
        return new PilotUserPrincipal(
                userId, userId, "{noop}", userId, "tenant_001", projectId, role, true, null);
    }
}
