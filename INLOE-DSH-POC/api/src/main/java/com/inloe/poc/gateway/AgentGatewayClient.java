package com.inloe.poc.gateway;

import com.inloe.poc.config.GatewayProperties;
import com.inloe.poc.web.ApiDtos;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * 网关客户端：Java 只通过内部 HTTP API 与 DSH 运行时交互。
 * 不使用 SDK 直连、不启动子进程——进程与协议管理统一收敛在 Gateway。
 */
@Component
public class AgentGatewayClient {

    private final RestClient client;
    private final RestClient detailClient;

    public AgentGatewayClient(GatewayProperties props) {
        this.client = build(props.baseUrl(), Duration.ofSeconds(props.timeoutSeconds()));
        this.detailClient = build(props.baseUrl(), Duration.ofSeconds(props.detailTimeoutSeconds()));
    }

    private static RestClient build(String baseUrl, Duration timeout) {
        HttpClient httpClient = HttpClient.newBuilder().connectTimeout(timeout).build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(timeout);
        return RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(factory)
                .defaultHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .build();
    }

    public Map<String, Object> uploadFile(String filename, String content, String tenantId) {
        return client.post()
                .uri("/internal/files")
                .header("x-inloe-tenant", tenantId)
                .body(Map.of("filename", filename, "content", content))
                .retrieve()
                .body(Map.class);
    }

    public Map<String, Object> listProfiles(String tenantId) {
        return client.get()
                .uri("/internal/agent/profiles")
                .header("x-inloe-tenant", tenantId)
                .retrieve()
                .body(Map.class);
    }

    public Map<String, Object> listSolutionSkills(String agentProfile, String tenantId) {
        return client.get()
                .uri("/internal/agent/profiles/{agentProfile}/skills", agentProfile)
                .header("x-inloe-tenant", tenantId)
                .retrieve()
                .body(Map.class);
    }

    public Map<String, Object> createSolutionSkill(
            String agentProfile, String tenantId, String actorId, Map<String, Object> body) {
        return client.post()
                .uri("/internal/agent/profiles/{agentProfile}/skills", agentProfile)
                .header("x-inloe-tenant", tenantId)
                .header("x-inloe-creator", actorId)
                .body(body)
                .retrieve()
                .body(Map.class);
    }

    public Map<String, Object> updateSolutionSkill(
            String agentProfile, String skillId, String tenantId, String actorId, Map<String, Object> body) {
        return client.put()
                .uri("/internal/agent/profiles/{agentProfile}/skills/{skillId}", agentProfile, skillId)
                .header("x-inloe-tenant", tenantId)
                .header("x-inloe-creator", actorId)
                .body(body)
                .retrieve()
                .body(Map.class);
    }

    public Map<String, Object> resetSolutionSkill(
            String agentProfile, String skillId, String tenantId, String actorId) {
        return client.post()
                .uri("/internal/agent/profiles/{agentProfile}/skills/{skillId}/reset", agentProfile, skillId)
                .header("x-inloe-tenant", tenantId)
                .header("x-inloe-creator", actorId)
                .body(Map.of())
                .retrieve()
                .body(Map.class);
    }

    public Map<String, Object> deleteSolutionSkill(
            String agentProfile, String skillId, String tenantId, String actorId) {
        return client.delete()
                .uri("/internal/agent/profiles/{agentProfile}/skills/{skillId}", agentProfile, skillId)
                .header("x-inloe-tenant", tenantId)
                .header("x-inloe-creator", actorId)
                .retrieve()
                .body(Map.class);
    }

    public Map<String, Object> exportSolutionSkills(String agentProfile, String tenantId) {
        return detailClient.get()
                .uri("/internal/agent/profiles/{agentProfile}/skills/export", agentProfile)
                .header("x-inloe-tenant", tenantId)
                .retrieve()
                .body(Map.class);
    }

    public Map<String, Object> importSolutionSkills(
            String agentProfile, String tenantId, String actorId, Map<String, Object> body) {
        return detailClient.post()
                .uri("/internal/agent/profiles/{agentProfile}/skills/import", agentProfile)
                .header("x-inloe-tenant", tenantId)
                .header("x-inloe-creator", actorId)
                .body(body)
                .retrieve()
                .body(Map.class);
    }

    public Map<String, Object> listSolutionSkillVersions(String agentProfile, String tenantId) {
        return detailClient.get()
                .uri("/internal/agent/profiles/{agentProfile}/skills/versions", agentProfile)
                .header("x-inloe-tenant", tenantId)
                .retrieve()
                .body(Map.class);
    }

    public Map<String, Object> restoreSolutionSkillVersion(
            String agentProfile, long versionId, String tenantId, String actorId) {
        return detailClient.post()
                .uri("/internal/agent/profiles/{agentProfile}/skills/versions/{versionId}/restore",
                        agentProfile, versionId)
                .header("x-inloe-tenant", tenantId)
                .header("x-inloe-creator", actorId)
                .body(Map.of())
                .retrieve()
                .body(Map.class);
    }

    public Map<String, Object> solutionSkillUsage(String agentProfile, String tenantId) {
        return detailClient.get()
                .uri("/internal/agent/profiles/{agentProfile}/skills/usage", agentProfile)
                .header("x-inloe-tenant", tenantId)
                .retrieve()
                .body(Map.class);
    }

    public Map<String, Object> createTask(ApiDtos.CreateTaskRequest request, String tenantId, String createdBy) {
        return createTask(request, tenantId, createdBy, null);
    }

    /** orgId 进入网关任务与内部令牌，供数据工具按组织解析数仓凭证。 */
    public Map<String, Object> createTask(ApiDtos.CreateTaskRequest request, String tenantId,
            String createdBy, String orgId) {
        RestClient.RequestBodySpec spec = client.post()
                .uri("/internal/agent/tasks")
                .header("x-inloe-tenant", tenantId);
        if (createdBy != null) {
            spec = spec.header("x-inloe-creator", createdBy);
        }
        if (orgId != null && !orgId.isBlank()) {
            spec = spec.header("x-inloe-org", orgId);
        }
        return spec.body(request).retrieve().body(Map.class);
    }

    public Map<String, Object> listApprovals(
            String tenantId, String projectId, String cursor, int limit, String excludeCreator) {
        return client.get()
                .uri(builder -> {
                    builder.path("/internal/agent/approvals")
                            .queryParam("tenantId", tenantId)
                            .queryParam("limit", limit);
                    if (projectId != null) {
                        builder.queryParam("projectId", projectId);
                    }
                    if (excludeCreator != null) {
                        builder.queryParam("excludeCreator", excludeCreator);
                    }
                    if (cursor != null) {
                        builder.queryParam("cursor", cursor);
                    }
                    return builder.build();
                })
                .header("x-inloe-tenant", tenantId)
                .retrieve()
                .body(Map.class);
    }

    public Map<String, Object> getTask(String taskId, String tenantId) {
        return detailClient.get()
                .uri("/internal/agent/tasks/{id}", taskId)
                .header("x-inloe-tenant", tenantId)
                .retrieve()
                .body(Map.class);
    }

    public Map<String, Object> getThinking(String taskId, String tenantId) {
        return detailClient.get()
                .uri("/internal/agent/tasks/{id}/thinking", taskId)
                .header("x-inloe-tenant", tenantId)
                .retrieve()
                .body(Map.class);
    }

    public Map<String, Object> listTaskApprovals(String tenantId, String taskId) {
        return detailClient.get()
                .uri(builder -> builder.path("/internal/agent/approvals")
                        .queryParam("tenantId", tenantId)
                        .queryParam("taskId", taskId)
                        .queryParam("limit", 50)
                        .build())
                .header("x-inloe-tenant", tenantId)
                .retrieve()
                .body(Map.class);
    }

    public Map<String, Object> approve(String taskId, ApiDtos.ApprovalRequest approval, String tenantId) {
        return client.post()
                .uri("/internal/agent/tasks/{id}/approve", taskId)
                .header("x-inloe-tenant", tenantId)
                .body(approval)
                .retrieve()
                .body(Map.class);
    }

    public Map<String, Object> cancel(String taskId, String tenantId) {
        return client.post()
                .uri("/internal/agent/tasks/{id}/cancel", taskId)
                .header("x-inloe-tenant", tenantId)
                .retrieve()
                .body(Map.class);
    }
}