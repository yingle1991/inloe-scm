package com.inloe.poc.model;

import com.inloe.poc.token.ModelUsage;
import com.inloe.poc.token.TokenUsageService;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/** 连接测试：用已保存（或临时填写）的端点与 Key 请求 /models，验证配置可用。 */
@Component
public class ModelProviderTester {

    private static final Logger log = LoggerFactory.getLogger(ModelProviderTester.class);

    private final ModelProviderStore store;
    private final TokenUsageService tokenUsage;

    public ModelProviderTester(ModelProviderStore store) {
        this(store, null);
    }

    @Autowired
    public ModelProviderTester(ModelProviderStore store, TokenUsageService tokenUsage) {
        this.store = store;
        this.tokenUsage = tokenUsage;
    }

    public Map<String, Object> test(String tenantId, ModelProviderDtos.TestRequest request) {
        String baseUrl = request.baseUrl() == null ? null : request.baseUrl().trim();
        String apiKey = request.apiKey() == null ? null : request.apiKey().trim();
        String model = request.model() == null ? null : request.model().trim();
        if (request.providerId() != null && !request.providerId().isBlank()) {
            ModelProviderStore.Provider provider = store.find(tenantId, request.providerId().trim())
                    .orElseThrow(() -> ModelProviderException.notFound(request.providerId()));
            if (baseUrl == null || baseUrl.isEmpty()) {
                baseUrl = provider.baseUrl();
            }
            if (apiKey == null || apiKey.isEmpty()) {
                apiKey = store.decryptKey(provider);
            }
            if (model == null || model.isEmpty()) {
                model = provider.defaultModel();
            }
            if (baseUrl == null && ModelProviderStore.PROTOCOL_DEEPSEEK.equals(provider.apiProtocol())) {
                baseUrl = "https://api.deepseek.com";
            }
        }
        if (baseUrl == null || baseUrl.isEmpty()) {
            throw ModelProviderException.badRequest("请先保存 Base URL 或直接填写");
        }
        if (apiKey == null || apiKey.isEmpty()) {
            throw ModelProviderException.badRequest("请先保存 API Key 或直接填写");
        }
        long started = System.currentTimeMillis();
        try {
            Map<?, ?> body = client().get()
                    .uri(stripTrailingSlash(baseUrl) + "/models")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(Map.class);
            List<?> models = body != null && body.get("data") instanceof List<?> list ? list : List.of();
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("ok", true);
            result.put("latencyMs", System.currentTimeMillis() - started);
            result.put("modelCount", models.size());
            result.put("models", models.stream().limit(10).map(ModelProviderTester::modelId).toList());
            return result;
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            // 部分 OpenAI 兼容网关不实现 /models，仅提供 /chat/completions
            if ((status == 404 || status == 405) && model != null && !model.isEmpty()) {
                return probeChat(tenantId, request.providerId(), baseUrl, apiKey, model, started);
            }
            throw new ModelProviderException("MODEL_TEST_FAILED", HttpStatus.BAD_GATEWAY,
                    "连接失败：上游返回 HTTP " + status
                            + (status == 401 ? "（API Key 无效）" : ""));
        } catch (RestClientException e) {
            throw new ModelProviderException("MODEL_TEST_FAILED", HttpStatus.BAD_GATEWAY,
                    "连接失败：" + rootMessage(e));
        }
    }

    private Map<String, Object> probeChat(String tenantId, String providerId, String baseUrl, String apiKey,
            String model, long started) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", model);
        payload.put("messages", List.of(Map.of("role", "user", "content", "ping")));
        payload.put("max_tokens", 1);
        payload.put("stream", false);
        try {
            Map<?, ?> response = client().post()
                    .uri(stripTrailingSlash(baseUrl) + "/chat/completions")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .retrieve()
                    .body(Map.class);
            recordUsage(tenantId, providerId, model, ModelUsage.fromResponse(response));
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("ok", true);
            result.put("latencyMs", System.currentTimeMillis() - started);
            result.put("modelCount", 1);
            result.put("models", List.of(model));
            result.put("note", "上游未提供 /models，已通过 /chat/completions 验证");
            return result;
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            String detail = snippet(e.getResponseBodyAsString());
            throw new ModelProviderException("MODEL_TEST_FAILED", HttpStatus.BAD_GATEWAY,
                    "连接失败：上游对话接口返回 HTTP " + status
                            + (status == 401 || status == 403 ? "（API Key 无效或无权限）" : "")
                            + (detail.isEmpty() ? "" : "：" + detail));
        } catch (RestClientException e) {
            throw new ModelProviderException("MODEL_TEST_FAILED", HttpStatus.BAD_GATEWAY,
                    "连接失败：" + rootMessage(e));
        }
    }

    private void recordUsage(String tenantId, String providerId, String model, ModelUsage usage) {
        if (tokenUsage == null || usage == null || !usage.hasTokens()) {
            return;
        }
        try {
            tokenUsage.recordTestUsage(tenantId, providerId == null || providerId.isBlank() ? "custom" : providerId,
                    model, usage.inputTokens(), usage.outputTokens(), usage.cacheReadTokens(),
                    usage.cacheWriteTokens(), usage.reasoningTokens(), UUID.randomUUID().toString());
        } catch (RuntimeException e) {
            log.warn("记录模型测试 token 用量失败：{}", rootMessage(e));
        }
    }

    private static String snippet(String body) {
        if (body == null) {
            return "";
        }
        String text = body.strip();
        return text.length() > 180 ? text.substring(0, 180) + "…" : text;
    }

    private static Object modelId(Object item) {
        return item instanceof Map<?, ?> map && map.get("id") != null ? map.get("id") : item;
    }

    private static String rootMessage(Throwable e) {
        Throwable cursor = e;
        while (cursor.getCause() != null && cursor.getCause() != cursor) {
            cursor = cursor.getCause();
        }
        String message = cursor.getMessage();
        return message == null ? cursor.getClass().getSimpleName() : message;
    }

    private static String stripTrailingSlash(String baseUrl) {
        return baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    private static RestClient client() {
        Duration timeout = Duration.ofSeconds(10);
        HttpClient httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(timeout)
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(timeout);
        return RestClient.builder().requestFactory(factory).build();
    }
}
