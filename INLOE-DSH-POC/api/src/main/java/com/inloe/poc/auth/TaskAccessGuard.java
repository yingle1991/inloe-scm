package com.inloe.poc.auth;

import com.inloe.poc.org.OrgScopeService;
import com.inloe.poc.persistence.TaskAccess;
import com.inloe.poc.persistence.TaskPersistence;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

/**
 * 任务级授权：租户作为企业边界，内部按所属组织（子树 + 例外授权）判定可见性；
 * 提交人与审批人职责分离保持不变。
 */
@Component
public class TaskAccessGuard {

    private final TaskPersistence persistence;
    private final OrgScopeService orgScope;

    public TaskAccessGuard(TaskPersistence persistence, OrgScopeService orgScope) {
        this.persistence = persistence;
        this.orgScope = orgScope;
    }

    public TaskAccess requireView(String taskId, PilotUserPrincipal user) {
        return requireView(access(taskId), user);
    }

    public TaskAccess requireView(TaskAccess access, PilotUserPrincipal user) {
        if (!user.tenantId().equals(access.tenantId())) {
            deny();
        }
        if (!isAdmin(user) && !orgScope.canSeeData(user, access.orgId())) {
            deny();
        }
        return access;
    }

    public void requireCreate(PilotUserPrincipal user, String tenantId, String projectId) {
        if (!"SUBMITTER".equals(user.role()) && !isAdmin(user)) {
            deny();
        }
        if (!user.tenantId().equals(tenantId)) {
            deny();
        }
        if (!isAdmin(user) && orgScope.primaryOrgId(user) == null) {
            deny();
        }
    }

    public void requireApprove(String taskId, PilotUserPrincipal user) {
        requireApprove(taskId, user, false);
    }

    /**
     * 应用工坊任务由创建人本人确认自己的部署/访问/删除操作，避免要求额外审批人；
     * 招采任务仍保持提交人与审批人职责分离。
     */
    public void requireApprove(String taskId, PilotUserPrincipal user, boolean allowCreator) {
        TaskAccess access = requireView(taskId, user);
        if (allowCreator && user.userId().equals(access.createdBy())) {
            return;
        }
        if (!"APPROVER".equals(user.role()) && !isAdmin(user)) {
            deny();
        }
        if (user.userId().equals(access.createdBy())) {
            deny();
        }
    }

    public void requireCancel(String taskId, PilotUserPrincipal user) {
        TaskAccess access = requireView(taskId, user);
        if (!isAdmin(user) && !user.userId().equals(access.createdBy())) {
            deny();
        }
    }

    private TaskAccess access(String taskId) {
        return persistence.findTaskAccess(taskId)
                .orElseThrow(() -> new AccessDeniedException("任务尚未投影到业务库，禁止访问"));
    }

    private static boolean isAdmin(PilotUserPrincipal user) {
        return "ADMIN".equals(user.role());
    }

    private static void deny() {
        throw new AccessDeniedException("无权访问该任务");
    }
}
