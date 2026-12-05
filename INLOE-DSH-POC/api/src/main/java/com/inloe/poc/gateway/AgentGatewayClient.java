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

    public AgentGatewayClient(GatewayProperties props) {
        Duration timeout = Duration.ofSeconds(props.timeoutSeconds());
        HttpClient httpClient = HttpClient.newBuilder().connectTimeout(timeout).build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(timeout);
        this.client = RestClient.builder()
                .baseUrl(props.baseUrl())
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

    public Map<String, Object> createTask(ApiDtos.CreateTaskRequest request, String tenantId) {
        return client.post()
                .uri("/internal/agent/tasks")
                .header("x-inloe-tenant", tenantId)
                .body(request)
                .retrieve()
                .body(Map.class);
    }

    public Map<String, Object> getTask(String taskId, String tenantId) {
        return client.get()
                .uri("/internal/agent/tasks/{id}", taskId)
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