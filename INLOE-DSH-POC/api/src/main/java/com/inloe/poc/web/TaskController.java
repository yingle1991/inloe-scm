package com.inloe.poc.web;

import com.inloe.poc.config.GatewayProperties;
import com.inloe.poc.gateway.AgentGatewayClient;
import com.inloe.poc.persistence.TaskEventStreamer;
import com.inloe.poc.persistence.TaskPersistence;
import jakarta.validation.Valid;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 业务侧任务 API。
 * 网关负责运行事实，本层负责权限、任务落库、审批审计与事件投影。
 */
@RestController
@RequestMapping("/api/tasks")
public class TaskController {

    private static final Logger log = LoggerFactory.getLogger(TaskController.class);

    private final AgentGatewayClient gateway;
    private final TaskPersistence persistence;
    private final TaskEventStreamer eventStreamer;
    private final GatewayProperties props;

    public TaskController(
            AgentGatewayClient gateway,
            TaskPersistence persistence,
            TaskEventStreamer eventStreamer,
            GatewayProperties props) {
        this.gateway = gateway;
        this.persistence = persistence;
        this.eventStreamer = eventStreamer;
        this.props = props;
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(
            @Valid @RequestBody ApiDtos.CreateTaskRequest request,
            @RequestHeader(value = "x-inloe-actor", defaultValue = "api-user") String actor) {
        Map<String, Object> response = gateway.createTask(request);
        String taskId = String.valueOf(response.get("taskId"));
        boolean replayed = Boolean.TRUE.equals(response.get("replayed"));
        try {
            persistence.recordTask(request, response);
            if (!replayed) {
                persistence.recordAudit(tenantOf(request.tenantId()), actor, "HUMAN", "TASK_CREATED", taskId,
                        details("taskType", request.taskType(), "agentProfile", request.agentProfile()));
            }
            eventStreamer.start(taskId);
        } catch (RuntimeException e) {
            log.warn("persist create of task {} failed: {}", taskId, e.getMessage());
        }
        return ResponseEntity.accepted().body(response);
    }

    @GetMapping("/{taskId}")
    public Map<String, Object> get(@PathVariable String taskId) {
        Map<String, Object> snapshot = gateway.getTask(taskId);
        try {
            persistence.syncSnapshot(taskId, snapshot);
            eventStreamer.start(taskId);
        } catch (RuntimeException e) {
            log.warn("sync snapshot of task {} failed: {}", taskId, e.getMessage());
        }
        return snapshot;
    }

    @PostMapping("/{taskId}/approve")
    public Map<String, Object> approve(
            @PathVariable String taskId,
            @RequestBody ApiDtos.ApprovalRequest approval,
            @RequestHeader(value = "x-inloe-actor", defaultValue = "reviewer") String actor) {
        Map<String, Object> response = gateway.approve(taskId, approval);
        boolean replayed = Boolean.TRUE.equals(response.get("replayed"));
        String reviewer = approval.reviewerId() == null || approval.reviewerId().isBlank()
                ? actor : approval.reviewerId();
        try {
            persistence.recordApproval(tenantOf(null), taskId, approval, response);
            if (!replayed) {
                persistence.recordAudit(tenantOf(null), reviewer, "HUMAN", "TASK_APPROVED", taskId,
                        details("approvalId", approval.approvalId(), "decision", approval.decision()));
            }
            eventStreamer.start(taskId);
        } catch (RuntimeException e) {
            log.warn("persist approval of task {} failed: {}", taskId, e.getMessage());
        }
        return response;
    }

    @PostMapping("/{taskId}/cancel")
    public Map<String, Object> cancel(
            @PathVariable String taskId,
            @RequestHeader(value = "x-inloe-actor", defaultValue = "api-user") String actor) {
        Map<String, Object> response = gateway.cancel(taskId);
        try {
            persistence.recordCancel(tenantOf(null), taskId, response);
            persistence.recordAudit(tenantOf(null), actor, "HUMAN", "TASK_CANCELLED", taskId, Map.of());
            eventStreamer.start(taskId);
        } catch (RuntimeException e) {
            log.warn("persist cancel of task {} failed: {}", taskId, e.getMessage());
        }
        return response;
    }

    private String tenantOf(String requested) {
        return requested != null && !requested.isBlank() ? requested : props.tenantId();
    }

    private static Map<String, Object> details(String k1, Object v1, String k2, Object v2) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put(k1, v1 == null ? "" : v1);
        map.put(k2, v2 == null ? "" : v2);
        return map;
    }
}
