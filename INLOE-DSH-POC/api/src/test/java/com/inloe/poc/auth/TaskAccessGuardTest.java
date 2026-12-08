package com.inloe.poc.auth;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.inloe.poc.org.OrgScopeService;
import com.inloe.poc.persistence.TaskAccess;
import com.inloe.poc.persistence.TaskPersistence;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

class TaskAccessGuardTest {

    private TaskPersistence persistence;
    private OrgScopeService orgScope;
    private TaskAccessGuard guard;

    @BeforeEach
    void setUp() {
        persistence = mock(TaskPersistence.class);
        orgScope = mock(OrgScopeService.class);
        guard = new TaskAccessGuard(persistence, orgScope);
        when(persistence.findTaskAccess("task_1"))
                .thenReturn(Optional.of(new TaskAccess("tenant_001", "project_001", "usr_submitter")));
        when(orgScope.canSeeData(any(), any())).thenAnswer(invocation -> {
            PilotUserPrincipal user = invocation.getArgument(0);
            return "tenant_001".equals(user.tenantId());
        });
        when(orgScope.primaryOrgId(any())).thenAnswer(invocation -> {
            PilotUserPrincipal user = invocation.getArgument(0);
            return user.orgId() == null ? "org_root" : user.orgId();
        });
    }

    @Test
    void approverFromSameTenantCanApprove() {
        PilotUserPrincipal approver = user("usr_approver", "APPROVER", "project_001", "tenant_001");
        assertDoesNotThrow(() -> guard.requireApprove("task_1", approver));
    }

    @Test
    void approverFromOtherProjectStillSeesTaskInSameTenant() {
        PilotUserPrincipal approver = user("usr_approver", "APPROVER", "project_002", "tenant_001");
        assertDoesNotThrow(() -> guard.requireView("task_1", approver));
        assertDoesNotThrow(() -> guard.requireApprove("task_1", approver));
    }

    @Test
    void userWithoutOrgFallsBackToRoot() {
        PilotUserPrincipal approver = user("usr_approver", "APPROVER", null, "tenant_001");
        assertDoesNotThrow(() -> guard.requireView("task_1", approver));
    }

    @Test
    void otherTenantCannotView() {
        PilotUserPrincipal approver = user("usr_approver", "APPROVER", "project_001", "tenant_002");
        assertThrows(AccessDeniedException.class, () -> guard.requireView("task_1", approver));
    }

    @Test
    void creatorCannotApproveOwnTask() {
        PilotUserPrincipal creator = user("usr_submitter", "APPROVER", "project_001", "tenant_001");
        assertThrows(AccessDeniedException.class, () -> guard.requireApprove("task_1", creator));
    }

    @Test
    void submitterCannotApprove() {
        PilotUserPrincipal submitter = user("usr_other", "SUBMITTER", "project_001", "tenant_001");
        assertThrows(AccessDeniedException.class, () -> guard.requireApprove("task_1", submitter));
    }

    @Test
    void adminCanCancelAcrossProjectsInTenant() {
        PilotUserPrincipal admin = user("usr_admin", "ADMIN", null, "tenant_001");
        assertDoesNotThrow(() -> guard.requireCancel("task_1", admin));
    }

    @Test
    void otherSubmitterCannotCancel() {
        PilotUserPrincipal submitter = user("usr_other", "SUBMITTER", "project_001", "tenant_001");
        assertThrows(AccessDeniedException.class, () -> guard.requireCancel("task_1", submitter));
    }

    @Test
    void createRequiresRoleSameTenantAndOrg() {
        PilotUserPrincipal submitter = user("usr_submitter", "SUBMITTER", "project_001", "tenant_001");
        assertThrows(AccessDeniedException.class,
                () -> guard.requireCreate(submitter, "tenant_002", "project_001"));
        assertThrows(AccessDeniedException.class,
                () -> guard.requireCreate(user("usr_approver", "APPROVER", "project_001", "tenant_001"),
                        "tenant_001", "project_001"));
        assertDoesNotThrow(() -> guard.requireCreate(submitter, "tenant_001", "project_001"));
        assertDoesNotThrow(() -> guard.requireCreate(submitter, "tenant_001", "project_999"));
    }

    private static PilotUserPrincipal user(String userId, String role, String projectId, String tenantId) {
        return new PilotUserPrincipal(
                userId, userId, "{noop}", userId, tenantId, projectId, role, true, null);
    }
}
