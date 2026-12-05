package com.inloe.poc.persistence;

import com.inloe.poc.web.ApiDtos;
import java.util.Map;

/**
 * 业务侧落库边界：网关是运行事实来源，Java 负责投影成业务数据。
 */
public interface TaskPersistence {

    void recordTask(ApiDtos.CreateTaskRequest request, Map<String, Object> gatewayResponse);

    void syncSnapshot(String taskId, Map<String, Object> snapshot);

    void recordApproval(String tenantId, String taskId, ApiDtos.ApprovalRequest approval, Map<String, Object> snapshot);

    void recordCancel(String tenantId, String taskId, Map<String, Object> snapshot);

    void recordEvent(String taskId, Map<String, Object> event);

    void recordAudit(String tenantId, String actor, String actorType, String action, String object, Map<String, Object> detail);
}
