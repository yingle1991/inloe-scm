package com.inloe.poc.bid.flow;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.gateway.AgentGatewayClient;
import com.inloe.poc.persistence.TaskPersistence;
import com.inloe.poc.persistence.TaskProjection;
import com.inloe.poc.web.ApiDtos;
import com.inloe.poc.web.TaskService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * 调用网关 BBMG 九个数字员工：组装 bbmg-dsh-workflow/v1 载荷 → 建任务 → 轮询终态 → 解析信封。
 * 网关 PROJECT_ACL 只放行少量项目，真实项目 ID 不在白名单时改用配置的传输项目并把真实项目写进载荷。
 */
@Component
public class BbmgEmployeeClient {

    private static final Logger log = LoggerFactory.getLogger(BbmgEmployeeClient.class);
    private static final Pattern GATEWAY_PROJECT = Pattern.compile("^project_\\d+$");
    private static final int REQUIREMENTS_LIMIT = 19500;
    private static final Set<String> TERMINAL = Set.of("COMPLETED", "FAILED", "CANCELLED", "TIMEOUT");

    public record Invocation(
            String taskId,
            String state,
            Map<String, Object> data,
            Map<String, Object> envelope,
            long elapsedMs,
            String gatewayProjectId) {
    }

    private final TaskService tasks;
    private final AgentGatewayClient gateway;
    private final TaskPersistence persistence;
    private final BidEvalFlowStore store;
    private final BidEvalFlowProperties props;
    private final ObjectMapper mapper;

    public BbmgEmployeeClient(TaskService tasks, AgentGatewayClient gateway, TaskPersistence persistence,
            BidEvalFlowStore store, BidEvalFlowProperties props, ObjectMapper mapper) {
        this.tasks = tasks;
        this.gateway = gateway;
        this.persistence = persistence;
        this.store = store;
        this.props = props;
        this.mapper = mapper;
    }

    public Invocation invoke(PilotUserPrincipal actor, String flowId, String realProjectId,
            String profile, Map<String, Object> parameters) {
        return invoke(actor, flowId, realProjectId, profile, parameters, props.stepTimeoutSeconds());
    }

    /** 按流程模板快照中的单步超时执行；timeoutSeconds <= 0 时回退全局默认超时。 */
    public Invocation invoke(PilotUserPrincipal actor, String flowId, String realProjectId,
            String profile, Map<String, Object> parameters, int timeoutSeconds) {
        int effectiveTimeout = timeoutSeconds > 0 ? timeoutSeconds : props.stepTimeoutSeconds();
        long t0 = System.currentTimeMillis();
        String gatewayProject = realProjectId != null && GATEWAY_PROJECT.matcher(realProjectId).matches()
                ? realProjectId
                : props.gatewayProjectId();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("contract", BidEvalFlowDefinition.CONTRACT);
        payload.put("workflow", profile);
        payload.put("projectId", realProjectId);
        payload.put("parameters", parameters == null ? Map.of() : parameters);
        Map<String, Object> outputContract = new LinkedHashMap<>();
        outputContract.put("profile", profile);
        outputContract.put("envelope", "status + data + issues");
        outputContract.put("submitTool", "inloe_result_submit");
        payload.put("outputContract", outputContract);
        String requirements = fitPayload(payload, profile, realProjectId);

        ApiDtos.CreateTaskRequest request = request(actor, flowId, gatewayProject, profile, requirements);
        String taskId;
        Map<String, Object> created;
        try {
            created = tasks.create(request, actor);
        } catch (RestClientResponseException e) {
            String body = e.getResponseBodyAsString();
            boolean forbidden = e.getStatusCode().value() == 403
                    && !gatewayProject.equals(props.gatewayProjectId())
                    && (body.contains("GW_PROJECT_FORBIDDEN") || body.contains("无权访问项目"));
            if (!forbidden) {
                throw BidEvalFlowException.stepFailed("FLOW_GATEWAY_ERROR",
                        "创建数字员工任务失败：" + gatewayMessage(e));
            }
            gatewayProject = props.gatewayProjectId();
            request = request(actor, flowId, gatewayProject, profile, requirements);
            try {
                created = tasks.create(request, actor);
            } catch (RestClientResponseException retryError) {
                throw BidEvalFlowException.stepFailed("FLOW_GATEWAY_ERROR",
                        "创建数字员工任务失败：" + gatewayMessage(retryError));
            }
        } catch (RestClientException e) {
            throw BidEvalFlowException.stepFailed("FLOW_GATEWAY_ERROR", "网关不可达：" + e.getMessage());
        }
        taskId = String.valueOf(created.get("taskId"));
        long deadline = System.currentTimeMillis() + effectiveTimeout * 1000L;
        String tenantId = actor.tenantId();

        while (true) {
            if (BidEvalFlow.CANCELLED.equals(store.status(tenantId, flowId))) {
                safeCancel(taskId, tenantId);
                throw BidEvalFlowException.cancelled("评标流程已取消");
            }
            Map<String, Object> snapshot = null;
            try {
                snapshot = gateway.getTask(taskId, tenantId);
            } catch (RestClientException e) {
                log.debug("查询网关任务 {} 暂不可用：{}", taskId, e.getMessage());
            }
            if (snapshot != null) {
                try {
                    persistence.syncSnapshot(taskId, snapshot);
                } catch (RuntimeException e) {
                    log.warn("同步任务 {} 快照失败：{}", taskId, e.getMessage());
                }
                String state = str(snapshot.get("state"));
                if ("COMPLETED".equals(state)) {
                    long elapsed = System.currentTimeMillis() - t0;
                    return complete(taskId, state, snapshot, profile, gatewayProject, elapsed);
                }
                if (TERMINAL.contains(state)) {
                    if (BidEvalFlow.CANCELLED.equals(store.status(tenantId, flowId))
                            || "CANCELLED".equals(state)) {
                        throw BidEvalFlowException.cancelled("评标流程已取消");
                    }
                    String errorCode = str(snapshot.get("errorCode"));
                    throw BidEvalFlowException.stepFailed("FLOW_STEP_FAILED",
                            BidEvalFlowDefinition.profileLabel(profile) + " 任务未完成（" + state
                                    + (errorCode == null || errorCode.isBlank() ? "" : "：" + errorCode) + "）");
                }
            }
            if (System.currentTimeMillis() >= deadline) {
                safeCancel(taskId, tenantId);
                throw BidEvalFlowException.stepFailed("FLOW_STEP_TIMEOUT",
                        BidEvalFlowDefinition.profileLabel(profile) + " 执行超时（" + effectiveTimeout + " 秒）");
            }
            try {
                Thread.sleep(Math.max(20, props.pollIntervalMs()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                safeCancel(taskId, tenantId);
                throw BidEvalFlowException.stepFailed("FLOW_STEP_INTERRUPTED", "等待数字员工任务时被中断");
            }
        }
    }

    private Invocation complete(String taskId, String state, Map<String, Object> snapshot,
            String profile, String gatewayProject, long elapsed) {
        Map<String, Object> result = snapshot.get("result") instanceof Map<?, ?> map ? cast(map) : null;
        if (result == null) {
            result = persistence.findTask(taskId).map(TaskProjection::result).orElse(null);
        }
        if (result == null) {
            throw BidEvalFlowException.stepFailed("FLOW_STEP_RESULT_MISSING",
                    BidEvalFlowDefinition.profileLabel(profile) + " 任务已完成但未返回结果");
        }
        String envStatus = str(result.get("status"));
        if ("error".equalsIgnoreCase(envStatus)) {
            throw BidEvalFlowException.stepFailed("FLOW_STEP_ERROR",
                    BidEvalFlowDefinition.profileLabel(profile) + " 返回错误：" + issuesMessage(result));
        }
        Map<String, Object> data = result.get("data") instanceof Map<?, ?> dataMap
                ? cast(dataMap)
                : new LinkedHashMap<>();
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("status", envStatus == null || envStatus.isBlank() ? "ok" : envStatus);
        envelope.put("issues", result.get("issues"));
        return new Invocation(taskId, state, data, envelope, elapsed, gatewayProject);
    }

    private ApiDtos.CreateTaskRequest request(PilotUserPrincipal actor, String flowId, String gatewayProject,
            String profile, String requirements) {
        String suffix = flowId != null && flowId.length() > 4 ? flowId.substring(4) : UUID.randomUUID().toString();
        String rand = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String clientRequestId = cut("flw-" + suffix + "-" + rand, 64);
        ApiDtos.CreateTaskRequest.Input input =
                new ApiDtos.CreateTaskRequest.Input(null, requirements, null, null);
        ApiDtos.CreateTaskRequest.Context context = new ApiDtos.CreateTaskRequest.Context(
                null, false, List.of("inloe_result_submit"), null, null, null, null, null, null,
                null, null, null);
        return new ApiDtos.CreateTaskRequest(actor.tenantId(), gatewayProject, profile, profile,
                clientRequestId, input, context);
    }

    private String fitPayload(Map<String, Object> payload, String profile, String realProjectId) {
        String json = json(payload);
        if (json.length() <= REQUIREMENTS_LIMIT) {
            return json;
        }
        int[] strLimits = {600, 360, 240, 160, 100, 60, 40, 24};
        int[] listLimits = {24, 16, 12, 8, 6, 4, 2, 1};
        for (int i = 0; i < strLimits.length; i++) {
            Object shrunk = shrink(payload, strLimits[i], listLimits[i]);
            String candidate = json(shrunk);
            if (candidate.length() <= REQUIREMENTS_LIMIT) {
                return candidate;
            }
        }
        Map<String, Object> minimal = new LinkedHashMap<>();
        minimal.put("contract", BidEvalFlowDefinition.CONTRACT);
        minimal.put("workflow", profile);
        minimal.put("projectId", realProjectId);
        minimal.put("parameters", Map.of("note", "参数体积超限已压缩，请按项目资料保守输出"));
        return json(minimal);
    }

    private static Object shrink(Object value, int strMax, int listMax) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                out.put(String.valueOf(entry.getKey()), shrink(entry.getValue(), strMax, listMax));
            }
            return out;
        }
        if (value instanceof List<?> list) {
            List<Object> out = new ArrayList<>();
            for (int i = 0; i < list.size() && i < listMax; i++) {
                out.add(shrink(list.get(i), strMax, listMax));
            }
            return out;
        }
        if (value instanceof String text) {
            return text.length() <= strMax ? text : text.substring(0, strMax) + "…";
        }
        return value;
    }

    private void safeCancel(String taskId, String tenantId) {
        try {
            gateway.cancel(taskId, tenantId);
        } catch (RuntimeException e) {
            log.debug("取消网关任务 {} 失败：{}", taskId, e.getMessage());
        }
    }

    private String gatewayMessage(RestClientResponseException e) {
        String body = e.getResponseBodyAsString();
        try {
            Map<?, ?> parsed = mapper.readValue(body, Map.class);
            if (parsed.get("error") instanceof Map<?, ?> detail && detail.get("message") != null) {
                return String.valueOf(detail.get("message"));
            }
        } catch (Exception ignored) {
            // 非标准错误体，退回状态码
        }
        return body == null || body.isBlank() ? ("HTTP " + e.getStatusCode().value()) : cut(body, 200);
    }

    private static String issuesMessage(Map<String, Object> result) {
        Object issues = result.get("issues");
        if (issues instanceof List<?> list) {
            List<String> parts = new ArrayList<>();
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    String message = str(map.get("message"));
                    String code = str(map.get("code"));
                    if (message != null && !message.isBlank()) {
                        parts.add(message);
                    } else if (code != null && !code.isBlank()) {
                        parts.add(code);
                    }
                } else if (item != null) {
                    parts.add(String.valueOf(item));
                }
            }
            if (!parts.isEmpty()) {
                return cut(String.join("；", parts), 300);
            }
        }
        return "未提供错误说明";
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("评标流程载荷序列化失败", e);
        }
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String cut(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Map<?, ?> map) {
        return (Map<String, Object>) map;
    }
}
