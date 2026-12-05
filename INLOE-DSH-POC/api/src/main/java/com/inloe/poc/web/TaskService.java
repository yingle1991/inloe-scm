package com.inloe.poc.web;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.auth.TaskAccessGuard;
import com.inloe.poc.files.DocumentBridge;
import com.inloe.poc.gateway.AgentGatewayClient;
import com.inloe.poc.persistence.ReviewRecord;
import com.inloe.poc.persistence.TaskAccess;
import com.inloe.poc.persistence.TaskEventRecord;
import com.inloe.poc.persistence.TaskEventStreamer;
import com.inloe.poc.persistence.TaskPage;
import com.inloe.poc.persistence.TaskPersistence;
import com.inloe.poc.persistence.TaskProjection;
import com.inloe.poc.persistence.TaskQuery;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;

/**
 * 任务业务编排：授权、网关调用、落库、审计与事件投影只在这里做一次。
 */
@Service
public class TaskService {

    private static final Logger log = LoggerFactory.getLogger(TaskService.class);
    private static final Set<String> TERMINAL = Set.of("COMPLETED", "FAILED", "CANCELLED", "TIMEOUT");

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

        Map<String, Object> response = gateway.createTask(effective, user.tenantId(), user.userId());
        String taskId = String.valueOf(response.get("taskId"));
        boolean replayed = Boolean.TRUE.equals(response.get("replayed"));
        try {
            persistence.recordTask(effective, response, user.userId());
            if (!replayed) {
                persistence.recordAudit(user.tenantId(), user.userId(), "HUMAN", "TASK_CREATED", taskId,
                        withResult(details("taskType", effective.taskType(), "agentProfile", effective.agentProfile())));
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

    public TaskPage list(TaskListRequest request, PilotUserPrincipal user) {
        String projectId = scopedProject(user, request.projectId());
        String createdBy = "SUBMITTER".equals(user.role()) ? user.userId() : null;
        return persistence.queryTasks(new TaskQuery(
                user.tenantId(),
                projectId,
                createdBy,
                request.states(),
                request.from(),
                request.to(),
                request.taskIdPrefix(),
                request.page(),
                request.size()));
    }

    private static String scopedProject(PilotUserPrincipal user, String requested) {
        if ("ADMIN".equals(user.role())) {
            return requested;
        }
        String project = user.projectId();
        if (project == null) {
            throw new AccessDeniedException("账号未绑定项目，不能查询任务列表");
        }
        if (requested != null && !requested.equals(project)) {
            throw new AccessDeniedException("不能查询其他项目的任务");
        }
        return project;
    }

    public Map<String, Object> get(String taskId, PilotUserPrincipal user) {
        TaskAccess access = persistence.findTaskAccess(taskId)
                .orElseThrow(() -> new TaskNotFoundException(taskId));
        accessGuard.requireView(access, user);
        TaskProjection local = persistence.findTask(taskId)
                .orElseThrow(() -> new TaskNotFoundException(taskId));

        if (TERMINAL.contains(local.state())) {
            return detailResponse(local, false, null, true, resolvedViews(taskId));
        }

        Map<String, Object> snapshot;
        try {
            snapshot = gateway.getTask(taskId, user.tenantId());
        } catch (RestClientException e) {
            log.warn("gateway detail of task {} unavailable, serving projection: {}", taskId, e.getMessage());
            return detailResponse(local, true, "GATEWAY_UNREACHABLE", false, resolvedViews(taskId));
        }

        local = applySnapshot(taskId, local, snapshot);
        try {
            eventStreamer.start(taskId, user.tenantId());
        } catch (RuntimeException e) {
            log.warn("resume event stream of task {} failed: {}", taskId, e.getMessage());
        }

        boolean approvalsAvailable = true;
        List<Map<String, Object>> approvals = new ArrayList<>();
        try {
            approvals.addAll(pendingViews(gateway.listTaskApprovals(user.tenantId(), taskId)));
        } catch (RestClientException e) {
            approvalsAvailable = false;
            log.warn("pending approvals of task {} unavailable: {}", taskId, e.getMessage());
        }
        approvals.addAll(resolvedViews(taskId));
        return detailResponse(local, false, null, approvalsAvailable, approvals);
    }

    private TaskProjection applySnapshot(String taskId, TaskProjection local, Map<String, Object> snapshot) {
        Instant gatewayAt = instant(snapshot.get("stateChangedAt"));
        if (gatewayAt == null) {
            log.warn("gateway snapshot of task {} lacks stateChangedAt, keeping local projection", taskId);
            return local;
        }
        if (local.stateChangedAt() != null && gatewayAt.isBefore(local.stateChangedAt())) {
            log.warn("state conflict on task {}: local projection at {} is newer than gateway at {}, keeping local",
                    taskId, local.stateChangedAt(), gatewayAt);
            return local;
        }
        try {
            persistence.syncSnapshot(taskId, snapshot);
            return persistence.findTask(taskId).orElse(local);
        } catch (RuntimeException e) {
            log.warn("sync snapshot of task {} failed: {}", taskId, e.getMessage());
            return local;
        }
    }

    private Map<String, Object> detailResponse(
            TaskProjection local, boolean degraded, String degradedReason,
            boolean approvalsAvailable, List<Map<String, Object>> approvals) {
        List<TaskEventRecord> events = persistence.recentEvents(local.taskId(), 50);
        List<Map<String, Object>> eventViews = new ArrayList<>(events.size());
        String lastEventId = null;
        for (TaskEventRecord event : events) {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("taskId", local.taskId());
            view.put("eventId", event.eventId());
            view.put("seq", event.seq());
            view.put("type", event.type());
            view.put("payload", event.payload());
            view.put("at", event.at() == null ? null : event.at().toString());
            eventViews.add(view);
            lastEventId = event.eventId();
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("taskId", local.taskId());
        body.put("projectId", local.projectId());
        body.put("taskType", local.taskType());
        body.put("agentProfile", local.agentProfile());
        body.put("state", local.state());
        body.put("stateChangedAt", local.stateChangedAt() == null ? null : local.stateChangedAt().toString());
        body.put("approvalRequired", local.approvalRequired());
        body.put("toolCallCount", local.toolCallCount());
        body.put("lastEventId", lastEventId);
        body.put("errorCode", local.errorCode());
        body.put("result", local.result());
        body.put("events", eventViews);
        body.put("approvals", approvals);
        body.put("degraded", degraded);
        body.put("degradedReason", degradedReason);
        body.put("approvalsAvailable", approvalsAvailable);
        return body;
    }

    private List<Map<String, Object>> pendingViews(Map<String, Object> response) {
        List<Map<String, Object>> views = new ArrayList<>();
        if (response == null || !(response.get("items") instanceof List<?> items)) {
            return views;
        }
        for (Object item : items) {
            if (!(item instanceof Map<?, ?> approval)) {
                continue;
            }
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("approvalId", approval.get("approvalId"));
            view.put("tool", approval.get("tool"));
            view.put("level", approval.get("level"));
            view.put("reason", approval.get("reason"));
            view.put("requestedAt", approval.get("requestedAt"));
            view.put("resolved", false);
            views.add(view);
        }
        return views;
    }

    private List<Map<String, Object>> resolvedViews(String taskId) {
        List<ReviewRecord> reviews = persistence.resolvedReviews(taskId);
        List<Map<String, Object>> views = new ArrayList<>(reviews.size());
        for (ReviewRecord review : reviews) {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("approvalId", review.reviewId());
            view.put("tool", "");
            view.put("level", "");
            view.put("reason", review.reason());
            view.put("requestedAt", null);
            view.put("resolved", true);
            view.put("decision", "APPROVE".equals(review.decision()) ? "approve" : "reject");
            view.put("reviewerId", review.reviewerId());
            view.put("resolvedAt", review.at() == null ? null : review.at().toString());
            views.add(view);
        }
        return views;
    }

    private static Instant instant(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return Instant.parse(String.valueOf(value));
        } catch (DateTimeParseException e) {
            return null;
        }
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
                        withResult(details("approvalId", approval.approvalId(), "decision", approval.decision())));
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
            persistence.recordAudit(user.tenantId(), user.userId(), "HUMAN", "TASK_CANCELLED", taskId, withResult(Map.of()));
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

    private static Map<String, Object> withResult(Map<String, Object> detail) {
        Map<String, Object> copy = new LinkedHashMap<>(detail);
        copy.put("result", "SUCCESS");
        return copy;
    }

    private static Map<String, Object> details(String k1, Object v1, String k2, Object v2) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put(k1, v1 == null ? "" : v1);
        map.put(k2, v2 == null ? "" : v2);
        return map;
    }
}
