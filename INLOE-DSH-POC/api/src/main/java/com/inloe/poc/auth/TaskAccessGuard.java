package com.inloe.poc.auth;

import com.inloe.poc.persistence.TaskAccess;
import com.inloe.poc.persistence.TaskPersistence;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

/**
 * 任务级授权：租户/项目边界在 Java 侧收紧，提交人与审批人职责分离。
 */
@Component
public class TaskAccessGuard {

    private final TaskPersistence persistence;

    public TaskAccessGuard(TaskPersistence persistence) {
        this.persistence = persistence;
    }

    public TaskAccess requireView(String taskId, PilotUserPrincipal user) {
        return requireView(access(taskId), user);
    }

    public TaskAccess requireView(TaskAccess access, PilotUserPrincipal user) {
        if (!user.tenantId().equals(access.tenantId())) {
            deny();
        }
        if (!isAdmin(user) && (user.projectId() == null || !user.projectId().equals(access.projectId()))) {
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
        if (!isAdmin(user) && (user.projectId() == null || !user.projectId().equals(projectId))) {
            deny();
        }
    }

    public void requireApprove(String taskId, PilotUserPrincipal user) {
        if (!"APPROVER".equals(user.role()) && !isAdmin(user)) {
            deny();
        }
        TaskAccess access = requireView(taskId, user);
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
