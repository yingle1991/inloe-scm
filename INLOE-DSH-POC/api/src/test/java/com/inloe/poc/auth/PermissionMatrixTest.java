package com.inloe.poc.auth;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.inloe.poc.org.OrgScopeService;
import com.inloe.poc.persistence.TaskAccess;
import com.inloe.poc.persistence.TaskPersistence;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

/**
 * 权限矩阵：任务动作 × 角色 × 租户边界 × 所属组织可见性。
 * 租户是企业边界；租户内部按组织子树 + 例外授权判定，项目不再是访问边界。
 */
class PermissionMatrixTest {

    private static final String TENANT = "tenant_001";
    private static final String PROJECT = "project_001";
    private static final String CREATOR = "usr_submitter";

    private TaskPersistence persistence;
    private OrgScopeService orgScope;
    private TaskAccessGuard guard;

    @BeforeEach
    void setUp() {
        persistence = mock(TaskPersistence.class);
        orgScope = mock(OrgScopeService.class);
        guard = new TaskAccessGuard(persistence, orgScope);
        when(persistence.findTaskAccess("task_1"))
                .thenReturn(Optional.of(new TaskAccess(TENANT, PROJECT, CREATOR)));
        when(orgScope.canSeeData(any(), any())).thenAnswer(invocation -> {
            PilotUserPrincipal user = invocation.getArgument(0);
            return user != null && TENANT.equals(user.tenantId());
        });
        when(orgScope.primaryOrgId(any())).thenAnswer(invocation -> {
            PilotUserPrincipal user = invocation.getArgument(0);
            return user == null || user.orgId() == null ? "org_root" : user.orgId();
        });
    }

    @Test
    void viewAllowedForSameTenantMembersAndAdmin() {
        assertDoesNotThrow(() -> guard.requireView("task_1", user("usr_approver", "APPROVER", PROJECT)));
        assertDoesNotThrow(() -> guard.requireView("task_1", user("usr_other", "SUBMITTER", PROJECT)));
        assertDoesNotThrow(() -> guard.requireView("task_1", user("usr_approver", "APPROVER", "project_002")));
        assertDoesNotThrow(() -> guard.requireView("task_1", user("usr_approver", "APPROVER", null)));
        assertDoesNotThrow(() -> guard.requireView("task_1", user("usr_admin", "ADMIN", null)));
    }

    @Test
    void viewDeniedForOtherTenant() {
        assertThrows(AccessDeniedException.class,
                () -> guard.requireView("task_1", user("usr_admin", "ADMIN", null, "tenant_002")));
        assertThrows(AccessDeniedException.class,
                () -> guard.requireView("task_1", user("usr_approver", "APPROVER", PROJECT, "tenant_002")));
    }

    @Test
    void viewDeniedByOrgScope() {
        doReturn(false).when(orgScope).canSeeData(any(), any());
        assertThrows(AccessDeniedException.class,
                () -> guard.requireView("task_1", user("usr_approver", "APPROVER", PROJECT)));
        assertDoesNotThrow(() -> guard.requireView("task_1", user("usr_admin", "ADMIN", null)));
    }

    @Test
    void viewDeniedWhenTaskNotProjected() {
        assertThrows(AccessDeniedException.class,
                () -> guard.requireView("task_missing", user("usr_admin", "ADMIN", null)));
    }

    @Test
    void approveAllowedForApproverAndAdmin() {
        assertDoesNotThrow(() -> guard.requireApprove("task_1", user("usr_approver", "APPROVER", PROJECT)));
        assertDoesNotThrow(() -> guard.requireApprove("task_1", user("usr_approver", "APPROVER", "project_002")));
        assertDoesNotThrow(() -> guard.requireApprove("task_1", user("usr_admin", "ADMIN", null)));
    }

    @Test
    void approveDeniedForSelfRoleAndBoundaryViolations() {
        assertThrows(AccessDeniedException.class,
                () -> guard.requireApprove("task_1", user(CREATOR, "APPROVER", PROJECT)));
        assertThrows(AccessDeniedException.class,
                () -> guard.requireApprove("task_1", user(CREATOR, "ADMIN", null)));
        assertThrows(AccessDeniedException.class,
                () -> guard.requireApprove("task_1", user("usr_approver", "SUBMITTER", PROJECT)));
        assertThrows(AccessDeniedException.class,
                () -> guard.requireApprove("task_1", user("usr_approver", "APPROVER", PROJECT, "tenant_002")));
    }

    @Test
    void cancelAllowedForCreator() {
        assertDoesNotThrow(() -> guard.requireCancel("task_1", user(CREATOR, "SUBMITTER", PROJECT)));
    }

    @Test
    void cancelDeniedForNonCreatorAndOtherTenant() {
        assertThrows(AccessDeniedException.class,
                () -> guard.requireCancel("task_1", user("usr_approver", "APPROVER", PROJECT)));
        assertThrows(AccessDeniedException.class,
                () -> guard.requireCancel("task_1", user("usr_admin", "ADMIN", null, "tenant_002")));
    }

    @Test
    void createAllowedForSubmitterAndAdminInTenant() {
        assertDoesNotThrow(() -> guard.requireCreate(
                user(CREATOR, "SUBMITTER", PROJECT), TENANT, PROJECT));
        assertDoesNotThrow(() -> guard.requireCreate(
                user(CREATOR, "SUBMITTER", PROJECT), TENANT, "project_999"));
        assertDoesNotThrow(() -> guard.requireCreate(
                user("usr_admin", "ADMIN", null), TENANT, "project_999"));
    }

    @Test
    void createDeniedForApproverAndCrossTenantOrOrg() {
        assertThrows(AccessDeniedException.class,
                () -> guard.requireCreate(user("usr_approver", "APPROVER", PROJECT), TENANT, PROJECT));
        assertThrows(AccessDeniedException.class,
                () -> guard.requireCreate(user(CREATOR, "SUBMITTER", PROJECT), "tenant_002", PROJECT));
        assertThrows(AccessDeniedException.class,
                () -> guard.requireCreate(user("usr_admin", "ADMIN", null), "tenant_002", PROJECT));

        doReturn(null).when(orgScope).primaryOrgId(any());
        assertThrows(AccessDeniedException.class,
                () -> guard.requireCreate(user(CREATOR, "SUBMITTER", PROJECT), TENANT, PROJECT));
    }

    @Test
    void approveAndCancelDeniedWhenTaskNotProjected() {
        assertThrows(AccessDeniedException.class,
                () -> guard.requireApprove("task_missing", user("usr_approver", "APPROVER", PROJECT)));
        assertThrows(AccessDeniedException.class,
                () -> guard.requireApprove("task_missing", user("usr_admin", "ADMIN", null)));
        assertThrows(AccessDeniedException.class,
                () -> guard.requireCancel("task_missing", user(CREATOR, "SUBMITTER", PROJECT)));
        assertThrows(AccessDeniedException.class,
                () -> guard.requireCancel("task_missing", user("usr_admin", "ADMIN", null)));
    }

    @Test
    void nonCreatorSubmitterCanViewButCrossTenantDenied() {
        assertDoesNotThrow(() -> guard.requireView("task_1", user("usr_other", "SUBMITTER", PROJECT)));
        assertThrows(AccessDeniedException.class,
                () -> guard.requireView("task_1", user("usr_other", "SUBMITTER", PROJECT, "tenant_002")));
    }

    @Test
    void adminAsCreatorCannotApproveOwnTask() {
        assertThrows(AccessDeniedException.class,
                () -> guard.requireApprove("task_1", user(CREATOR, "ADMIN", null)));
        assertDoesNotThrow(() -> guard.requireApprove("task_1", user("usr_admin", "ADMIN", null)));
    }

    @Test
    void cancelAllowedForCreatorAcrossProjects() {
        assertDoesNotThrow(() -> guard.requireCancel("task_1", user(CREATOR, "SUBMITTER", "project_002")));
    }

    @Test
    void cancelDeniedForOtherUsers() {
        assertThrows(AccessDeniedException.class,
                () -> guard.requireCancel("task_1", user("usr_other", "SUBMITTER", "project_002")));
        assertThrows(AccessDeniedException.class,
                () -> guard.requireCancel("task_1", user("usr_approver", "APPROVER", PROJECT)));
    }

    private static PilotUserPrincipal user(String userId, String role, String projectId) {
        return user(userId, role, projectId, TENANT);
    }

    private static PilotUserPrincipal user(String userId, String role, String projectId, String tenantId) {
        return new PilotUserPrincipal(
                userId, userId, "hash", userId, tenantId, projectId, role, true, (Instant) null);
    }
}
