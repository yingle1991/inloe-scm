package com.inloe.poc.model;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

    private final ModelProviderStore store;

    public ModelProviderTester(ModelProviderStore store) {
        this.store = store;
    }

    public Map<String, Object> test(String tenantId, ModelProviderDtos.TestRequest request) {
        String baseUrl = request.baseUrl() == null ? null : request.baseUrl().trim();
        String apiKey = request.apiKey() == null ? null : request.apiKey().trim();
        if (request.providerId() != null && !request.providerId().isBlank()) {
            ModelProviderStore.Provider provider = store.find(tenantId, request.providerId().trim())
                    .orElseThrow(() -> ModelProviderException.notFound(request.providerId()));
            if (baseUrl == null || baseUrl.isEmpty()) {
                baseUrl = provider.baseUrl();
            }
            if (apiKey == null || apiKey.isEmpty()) {
                apiKey = store.decryptKey(provider);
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
            throw new ModelProviderException("MODEL_TEST_FAILED", HttpStatus.BAD_GATEWAY,
                    "连接失败：上游返回 HTTP " + e.getStatusCode().value()
                            + (e.getStatusCode().value() == 401 ? "（API Key 无效）" : ""));
        } catch (RestClientException e) {
            throw new ModelProviderException("MODEL_TEST_FAILED", HttpStatus.BAD_GATEWAY,
                    "连接失败：" + rootMessage(e));
        }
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
        HttpClient httpClient = HttpClient.newBuilder().connectTimeout(timeout).build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(timeout);
        return RestClient.builder().requestFactory(factory).build();
    }
}
