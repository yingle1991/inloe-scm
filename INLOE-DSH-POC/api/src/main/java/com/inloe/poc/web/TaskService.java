package com.inloe.poc.web;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.auth.TaskAccessGuard;
import com.inloe.poc.files.DocumentBridge;
import com.inloe.poc.gateway.AgentGatewayClient;
import com.inloe.poc.persistence.TaskEventStreamer;
import com.inloe.poc.persistence.TaskPersistence;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

/**
 * 任务业务编排：授权、网关调用、落库、审计与事件投影只在这里做一次。
 */
@Service
public class TaskService {

    private static final Logger log = LoggerFactory.getLogger(TaskService.class);

    private final AgentGatewayClient gateway;
    private final TaskPersistence persistence;
    private final TaskEventStreamer eventStreamer;
    private final TaskAccessGuard accessGuard;
    private final ObjectProvider<DocumentBridge> documentBridge;

    public TaskService(
            AgentGatewayClient gateway,
            TaskPersistence persistence,
            TaskEventStreamer eventStreamer,
            TaskAccessGuard accessGuard,
            ObjectProvider<DocumentBridge> documentBridge) {
        this.gateway = gateway;
        this.persistence = persistence;
        this.eventStreamer = eventStreamer;
        this.accessGuard = accessGuard;
        this.documentBridge = documentBridge;
    }

    public Map<String, Object> create(ApiDtos.CreateTaskRequest request, PilotUserPrincipal user) {
        accessGuard.requireCreate(user, request.tenantId(), request.projectId());
        DocumentBridge bridge = documentBridge.getIfAvailable();
        DocumentBridge.Resolved resolved = bridge == null
                ? new DocumentBridge.Resolved(request, Map.of())
                : bridge.resolve(request, user);
        ApiDtos.CreateTaskRequest effective = resolved.request();

        Map<String, Object> response = gateway.createTask(effective, user.tenantId());
        String taskId = String.valueOf(response.get("taskId"));
        boolean replayed = Boolean.TRUE.equals(response.get("replayed"));
        try {
            persistence.recordTask(effective, response, user.userId());
            if (!replayed) {
                persistence.recordAudit(user.tenantId(), user.userId(), "HUMAN", "TASK_CREATED", taskId,
                        details("taskType", effective.taskType(), "agentProfile", effective.agentProfile()));
            }
            eventStreamer.start(taskId, user.tenantId());
            if (bridge != null && !resolved.links().isEmpty()) {
                bridge.link(taskId, resolved.links());
            }
        } catch (RuntimeException e) {
            log.warn("persist create of task {} failed: {}", taskId, e.getMessage());
        }
        return response;
    }

    public Map<String, Object> get(String taskId, PilotUserPrincipal user) {
        accessGuard.requireView(taskId, user);
        Map<String, Object> snapshot = gateway.getTask(taskId, user.tenantId());
        try {
            persistence.syncSnapshot(taskId, snapshot);
            eventStreamer.start(taskId, user.tenantId());
        } catch (RuntimeException e) {
            log.warn("sync snapshot of task {} failed: {}", taskId, e.getMessage());
        }
        return snapshot;
    }

    public Map<String, Object> approve(
            String taskId, ApiDtos.ApprovalRequest approval, PilotUserPrincipal user) {
        accessGuard.requireApprove(taskId, user);
        ApiDtos.ApprovalRequest effective = new ApiDtos.ApprovalRequest(
                approval.approvalId(), approval.decision(), user.userId(), approval.reason());
        Map<String, Object> response = gateway.approve(taskId, effective, user.tenantId());
        boolean replayed = Boolean.TRUE.equals(response.get("replayed"));
        try {
            persistence.recordApproval(user.tenantId(), taskId, effective, response);
            if (!replayed) {
                persistence.recordAudit(user.tenantId(), user.userId(), "HUMAN", "TASK_APPROVED", taskId,
                        details("approvalId", approval.approvalId(), "decision", approval.decision()));
            }
            eventStreamer.start(taskId, user.tenantId());
        } catch (RuntimeException e) {
            log.warn("persist approval of task {} failed: {}", taskId, e.getMessage());
        }
        return response;
    }

    public Map<String, Object> cancel(String taskId, PilotUserPrincipal user) {
        accessGuard.requireCancel(taskId, user);
        Map<String, Object> response = gateway.cancel(taskId, user.tenantId());
        try {
            persistence.recordCancel(user.tenantId(), taskId, response);
            persistence.recordAudit(user.tenantId(), user.userId(), "HUMAN", "TASK_CANCELLED", taskId, Map.of());
            eventStreamer.start(taskId, user.tenantId());
        } catch (RuntimeException e) {
            log.warn("persist cancel of task {} failed: {}", taskId, e.getMessage());
        }
        return response;
    }

    public Map<String, Object> uploadFile(String filename, String content, PilotUserPrincipal user) {
        if (!"SUBMITTER".equals(user.role()) && !"ADMIN".equals(user.role())) {
            throw new AccessDeniedException("当前角色不能上传文件");
        }
        return gateway.uploadFile(filename, content, user.tenantId());
    }

    private static Map<String, Object> details(String k1, Object v1, String k2, Object v2) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put(k1, v1 == null ? "" : v1);
        map.put(k2, v2 == null ? "" : v2);
        return map;
    }
}
