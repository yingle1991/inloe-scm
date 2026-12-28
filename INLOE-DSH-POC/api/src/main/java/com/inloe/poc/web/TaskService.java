package com.inloe.poc.web;

import com.inloe.poc.annotation.AnnotationStore;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.auth.TaskAccessGuard;
import com.inloe.poc.files.DocumentBridge;
import com.inloe.poc.gateway.AgentGatewayClient;
import com.inloe.poc.metrics.TaskMetrics;
import com.inloe.poc.persistence.EventDescriptions;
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
import java.util.UUID;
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
    private final TaskMetrics metrics;
    private final AnnotationStore annotations;
    private final com.inloe.poc.org.OrgScopeService orgScope;

    public TaskService(
            AgentGatewayClient gateway,
            TaskPersistence persistence,
            TaskEventStreamer eventStreamer,
            TaskAccessGuard accessGuard,
            ObjectProvider<DocumentBridge> documentBridge,
            TaskMetrics metrics,
            AnnotationStore annotations) {
        this(gateway, persistence, eventStreamer, accessGuard, documentBridge, metrics, annotations, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public TaskService(
            AgentGatewayClient gateway,
            TaskPersistence persistence,
            TaskEventStreamer eventStreamer,
            TaskAccessGuard accessGuard,
            ObjectProvider<DocumentBridge> documentBridge,
            TaskMetrics metrics,
            AnnotationStore annotations,
            com.inloe.poc.org.OrgScopeService orgScope) {
        this.gateway = gateway;
        this.persistence = persistence;
        this.eventStreamer = eventStreamer;
        this.accessGuard = accessGuard;
        this.documentBridge = documentBridge;
        this.metrics = metrics;
        this.annotations = annotations;
        this.orgScope = orgScope;
    }

    public Map<String, Object> create(ApiDtos.CreateTaskRequest request, PilotUserPrincipal user) {
        ApiDtos.CreateTaskRequest scoped = withProjectScope(request);
        accessGuard.requireCreate(user, scoped.tenantId(), scoped.projectId());
        DocumentBridge bridge = documentBridge.getIfAvailable();
        DocumentBridge.Resolved resolved = bridge == null
                ? new DocumentBridge.Resolved(scoped, Map.of())
                : bridge.resolve(scoped, user);
        ApiDtos.CreateTaskRequest effective = withChecklist(resolved.request(), user);
        String orgId = orgScope == null ? user.orgId() : orgScope.primaryOrgId(user);

        Map<String, Object> response = gateway.createTask(effective, user.tenantId(), user.userId(), orgId);
        String taskId = String.valueOf(response.get("taskId"));
        boolean replayed = Boolean.TRUE.equals(response.get("replayed"));
        try {
            persistence.recordTask(effective, response, user.userId(), orgId);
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
        if (!replayed) {
            metrics.taskCreated(effective.taskType());
        }
        return response;
    }

    /** 通用域任务不绑定招采项目，统一落到内部哨兵项目；招采域仍要求 projectId。 */
    private static ApiDtos.CreateTaskRequest withProjectScope(ApiDtos.CreateTaskRequest request) {
        String projectId = TaskDomains.normalizeProjectId(request.projectId(), request.agentProfile());
        if (projectId.equals(request.projectId())) {
            return request;
        }
        return new ApiDtos.CreateTaskRequest(request.tenantId(), projectId,
                request.taskType(), request.agentProfile(), request.clientRequestId(),
                request.input(), request.context());
    }

    /** 清单快照以服务端解析为准，客户端字段不参与判定，避免伪造检查项；通用域不解析招采清单。 */
    private ApiDtos.CreateTaskRequest withChecklist(ApiDtos.CreateTaskRequest request,
            PilotUserPrincipal user) {
        ApiDtos.CreateTaskRequest.Context ctx = request.context();
        String requestedProfile = ctx == null ? null : ctx.checklistProfileId();
        Integer requestedVersion = ctx == null ? null : ctx.checklistVersion();
        Map<String, Object> snapshot = annotations == null || TaskDomains.isGeneralProfile(request.agentProfile())
                ? null
                : annotations.resolveForTask(user.tenantId(), request.projectId(),
                        requestedProfile, requestedVersion, taskAmount(ctx));
        ApiDtos.CreateTaskRequest.Checklist checklist = toChecklist(snapshot);
        ApiDtos.CreateTaskRequest.Context enriched = new ApiDtos.CreateTaskRequest.Context(
                ctx == null ? null : ctx.knowledgeScope(),
                ctx == null ? null : ctx.approvalRequired(),
                ctx == null ? null : ctx.toolAllowlist(),
                ctx == null ? null : ctx.deadlineAt(),
                checklist == null ? null : checklist.profileId(),
                checklist == null ? null : checklist.version(),
                checklist,
                ctx == null ? null : ctx.modelProviderId(),
                ctx == null ? null : ctx.model(),
                ctx == null ? null : ctx.budgetAmount(),
                ctx == null ? null : ctx.controlPrice(),
                ctx == null ? null : ctx.quoteAmount());
        return new ApiDtos.CreateTaskRequest(request.tenantId(), request.projectId(),
                request.taskType(), request.agentProfile(), request.clientRequestId(),
                request.input(), enriched);
    }

    /** 清单适用金额（元，不含税）：最高限价优先，其次预算，最后报价合计。 */
    static java.math.BigDecimal taskAmount(ApiDtos.CreateTaskRequest.Context ctx) {
        if (ctx == null) {
            return null;
        }
        if (ctx.controlPrice() != null) {
            return ctx.controlPrice();
        }
        if (ctx.budgetAmount() != null) {
            return ctx.budgetAmount();
        }
        return ctx.quoteAmount();
    }

    private static ApiDtos.CreateTaskRequest.Checklist toChecklist(Map<String, Object> snapshot) {
        if (snapshot == null || !(snapshot.get("items") instanceof List<?> list) || list.isEmpty()) {
            return null;
        }
        List<ApiDtos.CreateTaskRequest.ChecklistItem> items = new ArrayList<>(list.size());
        for (Object entry : list) {
            if (!(entry instanceof Map<?, ?> map)) {
                continue;
            }
            String itemId = str(map.get("itemId"));
            String content = str(map.get("content"));
            if (itemId == null || content == null) {
                continue;
            }
            items.add(new ApiDtos.CreateTaskRequest.ChecklistItem(itemId,
                    str(map.get("group")), str(map.get("clause")), content,
                    str(map.get("consequence")), str(map.get("keywords"))));
        }
        if (items.isEmpty()) {
            return null;
        }
        Integer version = snapshot.get("version") instanceof Number n ? n.intValue() : null;
        return new ApiDtos.CreateTaskRequest.Checklist(str(snapshot.get("profileId")), version, items);
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    /**
     * 失败/超时任务按原请求快照克隆新任务：状态机终态不可迁出，重试即新建。
     */
    public Map<String, Object> retry(String taskId, PilotUserPrincipal user) {
        TaskAccess access = accessGuard.requireView(taskId, user);
        if (!"ADMIN".equals(user.role()) && !user.userId().equals(access.createdBy())) {
            throw new AccessDeniedException("只有任务创建人可以重试");
        }
        TaskProjection task = persistence.findTask(taskId).orElseThrow(() -> new TaskNotFoundException(taskId));
        if (!"FAILED".equals(task.state()) && !"TIMEOUT".equals(task.state())) {
            throw new IllegalStateException("只有失败或超时的任务可以重试");
        }
        ApiDtos.CreateTaskRequest original = persistence.findTaskRequest(taskId)
                .orElseThrow(() -> new IllegalStateException("原任务未留存请求快照，无法重试，请重新提交"));
        ApiDtos.CreateTaskRequest request = new ApiDtos.CreateTaskRequest(
                original.tenantId(),
                original.projectId(),
                original.taskType(),
                original.agentProfile(),
                "retry-" + UUID.randomUUID().toString().replace("-", "").substring(0, 20),
                original.input(),
                original.context());
        Map<String, Object> response = create(request, user);
        try {
            persistence.recordAudit(user.tenantId(), user.userId(), "HUMAN", "TASK_RETRIED",
                    String.valueOf(response.get("taskId")),
                    withResult(details("retryOf", taskId, "taskType", request.taskType())));
        } catch (RuntimeException e) {
            log.warn("audit retry of task {} failed: {}", taskId, e.getMessage());
        }
        return response;
    }

    public TaskPage list(TaskListRequest request, PilotUserPrincipal user) {
        java.util.Set<String> orgIds = orgScope == null
                ? java.util.Set.of(user.orgId() == null ? "" : user.orgId())
                : orgScope.scopeFor(user).filter();
        return persistence.queryTasks(new TaskQuery(
                user.tenantId(),
                request.projectId(),
                null,
                orgIds,
                request.states(),
                request.from(),
                request.to(),
                request.taskIdPrefix(),
                request.page(),
                request.size()));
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

    /** 思考全文由网关落任务目录，这里按任务鉴权后透传；事件表只存元信息。 */
    public Map<String, Object> thinking(String taskId, PilotUserPrincipal user) {
        TaskAccess access = persistence.findTaskAccess(taskId)
                .orElseThrow(() -> new TaskNotFoundException(taskId));
        accessGuard.requireView(access, user);
        return gateway.getThinking(taskId, user.tenantId());
    }

    /**
     * 导出已投影结果：仅 COMPLETED 且有结果时返回；未终态 409，终态无结果 404。
     */
    public ResultExport exportResult(String taskId, PilotUserPrincipal user) {
        TaskAccess access = persistence.findTaskAccess(taskId)
                .orElseThrow(() -> new TaskNotFoundException(taskId));
        accessGuard.requireView(access, user);
        TaskProjection local = persistence.findTask(taskId)
                .orElseThrow(() -> new TaskNotFoundException(taskId));
        if (!TERMINAL.contains(local.state())) {
            throw new ResultNotReadyException(taskId);
        }
        if (!"COMPLETED".equals(local.state()) || local.result() == null || local.result().isEmpty()) {
            throw new ResultNotFoundException(taskId);
        }
        try {
            persistence.recordAudit(user.tenantId(), user.userId(), "HUMAN", "TASK_RESULT_EXPORTED", taskId,
                    withResult(details("state", local.state(), "schemaVersion", local.resultSchemaVersion())));
        } catch (RuntimeException e) {
            log.warn("audit result export of task {} failed: {}", taskId, e.getMessage());
        }
        metrics.resultExported();
        return new ResultExport(taskId, local.resultSchemaVersion(), local.result());
    }

    /** 覆盖率 CSV 与结果导出同权限，审计只记行数与格式，不含清单正文。 */
    public CoverageExport exportCoverage(String taskId, PilotUserPrincipal user) {
        TaskAccess access = persistence.findTaskAccess(taskId)
                .orElseThrow(() -> new TaskNotFoundException(taskId));
        accessGuard.requireView(access, user);
        TaskProjection local = persistence.findTask(taskId)
                .orElseThrow(() -> new TaskNotFoundException(taskId));
        if (!TERMINAL.contains(local.state())) {
            throw new ResultNotReadyException(taskId);
        }
        if (!"COMPLETED".equals(local.state()) || local.result() == null || local.result().isEmpty()) {
            throw new ResultNotFoundException(taskId);
        }
        CoverageCsvExporter.Result csv = CoverageCsvExporter.toCsv(taskId, local.result());
        if (csv == null) {
            throw new CoverageNotFoundException(taskId);
        }
        try {
            Map<String, Object> detail = details("state", local.state(), "format", "COVERAGE_CSV");
            detail.put("rows", csv.rows());
            persistence.recordAudit(user.tenantId(), user.userId(), "HUMAN", "TASK_RESULT_EXPORTED", taskId,
                    withResult(detail));
        } catch (RuntimeException e) {
            log.warn("audit coverage export of task {} failed: {}", taskId, e.getMessage());
        }
        metrics.resultExported();
        return new CoverageExport(taskId, csv.rows(), csv.body());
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
            Map<String, Object> described = EventDescriptions.view(event);
            view.put("seq", event.seq());
            view.put("type", event.type());
            view.put("label", described.get("label"));
            view.put("detail", described.get("detail"));
            if (described.containsKey("turn")) {
                view.put("turn", described.get("turn"));
            }
            if (described.containsKey("step")) {
                view.put("step", described.get("step"));
            }
            view.put("payload", event.payload());
            view.put("at", event.at() == null ? null : event.at().toString());
            eventViews.add(view);
            lastEventId = event.eventId();
        }

        boolean general = TaskDomains.isGeneralTask(local.projectId(), local.agentProfile())
                || TaskDomains.isGeneralTask(local.projectId(), local.taskType());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("taskId", local.taskId());
        body.put("projectId", general ? null : local.projectId());
        body.put("domain", general ? TaskDomains.GENERAL : TaskDomains.PROCUREMENT);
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
        boolean appWorkshop = persistence.findTask(taskId)
                .map(task -> "inloe-app-builder".equals(task.agentProfile())
                        || "inloe-app-builder".equals(task.taskType()))
                .orElse(false);
        accessGuard.requireApprove(taskId, user, appWorkshop);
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
        metrics.approvalResolved(effective.decision());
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
