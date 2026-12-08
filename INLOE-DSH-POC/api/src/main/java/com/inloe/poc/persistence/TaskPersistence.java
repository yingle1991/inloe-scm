package com.inloe.poc.persistence;

import com.inloe.poc.web.ApiDtos;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 业务侧落库边界：网关是运行事实来源，Java 负责投影成业务数据。
 */
public interface TaskPersistence {

    default void recordTask(ApiDtos.CreateTaskRequest request, Map<String, Object> gatewayResponse,
            String createdBy) {
        recordTask(request, gatewayResponse, createdBy, null);
    }

    void recordTask(ApiDtos.CreateTaskRequest request, Map<String, Object> gatewayResponse,
            String createdBy, String orgId);

    /** 审批待办只带任务 ID，需回查组织做数据范围过滤。 */
    Map<String, String> taskOrgIds(java.util.Collection<String> taskIds);

    Optional<TaskAccess> findTaskAccess(String taskId);

    Optional<TaskProjection> findTask(String taskId);

    Optional<ApiDtos.CreateTaskRequest> findTaskRequest(String taskId);

    List<TaskEventRecord> recentEvents(String taskId, int limit);

    List<ReviewRecord> resolvedReviews(String taskId);

    List<TaskSummary> listTasks(String tenantId, String projectId, String createdBy, int limit);

    TaskPage queryTasks(TaskQuery query);

    void syncSnapshot(String taskId, Map<String, Object> snapshot);

    void recordApproval(String tenantId, String taskId, ApiDtos.ApprovalRequest approval, Map<String, Object> snapshot);

    void recordCancel(String tenantId, String taskId, Map<String, Object> snapshot);

    void recordEvent(String taskId, Map<String, Object> event);

    void recordAudit(String tenantId, String actor, String actorType, String action, String object, Map<String, Object> detail);

    AuditPage queryAudit(AuditQuery query);
}
