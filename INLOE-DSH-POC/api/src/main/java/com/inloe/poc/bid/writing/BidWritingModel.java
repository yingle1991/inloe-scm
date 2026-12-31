package com.inloe.poc.bid.writing;

import com.inloe.poc.bid.tools.BidToolException;
import com.inloe.poc.model.ModelProviderStore;
import com.inloe.poc.token.ModelUsage;
import com.inloe.poc.token.TokenUsageService;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * 标书写作模型通道：复用平台默认模型服务商（OpenAI 兼容 /chat/completions），
 * 密钥只在内存解密使用，不写日志、不入库、不回显。
 */
@Component
public class BidWritingModel {

    private static final Logger log = LoggerFactory.getLogger(BidWritingModel.class);

    public record Result(String content, String providerId, String model) {
    }

    interface ChatClient {
        String complete(Call call);
    }

    record Call(String baseUrl, String apiKey, String model, String system, String user,
            int maxTokens, int timeoutSeconds, boolean disableThinking, Consumer<ModelUsage> usageListener) {
    }

    private final ModelProviderStore providers;
    private final BidWritingProperties props;
    private final ChatClient client;
    private final TokenUsageService tokenUsage;

    @Autowired
    public BidWritingModel(ModelProviderStore providers, BidWritingProperties props, TokenUsageService tokenUsage) {
        this(providers, props, httpClient(), tokenUsage);
    }

    BidWritingModel(ModelProviderStore providers, BidWritingProperties props, ChatClient client) {
        this(providers, props, client, null);
    }

    BidWritingModel(ModelProviderStore providers, BidWritingProperties props, ChatClient client,
            TokenUsageService tokenUsage) {
        this.providers = providers;
        this.props = props;
        this.client = client;
        this.tokenUsage = tokenUsage;
    }

    public Result complete(String tenantId, String system, String user) {
        if (!props.enabled()) {
            throw BidToolException.failed("标书写作模型通道未启用（inloe.bid-writing.enabled=false）");
        }
        Optional<ModelProviderStore.Provider> found = providers.activeDefault(tenantId);
        if (found.isEmpty()) {
            throw BidToolException.failed("平台未配置默认模型服务商：请先在管理端模型设置中配置并启用");
        }
        ModelProviderStore.Provider provider = found.get();
        String baseUrl = baseUrl(provider);
        if (baseUrl == null) {
            throw BidToolException.failed("默认模型服务商未配置 Base URL");
        }
        String apiKey;
        try {
            apiKey = providers.decryptKey(provider);
        } catch (RuntimeException e) {
            throw BidToolException.failed("默认模型服务商 API Key 不可用：" + safeMessage(e));
        }
        if (apiKey == null || apiKey.isBlank()) {
            throw BidToolException.failed("默认模型服务商未配置 API Key");
        }
        String model = provider.defaultModel() == null || provider.defaultModel().isBlank()
                ? provider.models().stream().findFirst().orElse(null)
                : provider.defaultModel();
        if (model == null || model.isBlank()) {
            throw BidToolException.failed("默认模型服务商未配置模型名");
        }
        try {
            ModelUsage[] captured = {ModelUsage.EMPTY};
            Consumer<ModelUsage> listener = usage -> captured[0] = usage == null ? ModelUsage.EMPTY : usage;
            String content = client.complete(new Call(baseUrl, apiKey, model, system, user,
                    props.maxTokens(), props.timeoutSeconds(), Boolean.TRUE.equals(props.disableThinking()), listener));
            if (content == null || content.isBlank()) {
                throw new IllegalStateException("模型返回空内容");
            }
            recordUsage(tenantId, provider.providerId(), model, captured[0]);
            return new Result(content, provider.providerId(), model);
        } catch (RuntimeException e) {
            throw BidToolException.failed("模型调用失败：" + safeMessage(e));
        }
    }

    private void recordUsage(String tenantId, String providerId, String model, ModelUsage usage) {
        if (tokenUsage == null || usage == null || !usage.hasTokens()) {
            return;
        }
        try {
            tokenUsage.recordBackendUsage(tenantId, null, providerId, model,
                    usage.inputTokens(), usage.outputTokens(),
                    usage.cacheReadTokens(), usage.cacheWriteTokens(), usage.reasoningTokens(),
                    UUID.randomUUID().toString());
        } catch (RuntimeException e) {
            log.warn("记录标书模型 token 用量失败：{}", safeMessage(e));
        }
    }

    private static ChatClient httpClient() {
        return call -> {
            Duration timeout = Duration.ofSeconds(call.timeoutSeconds());
            HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
            JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
            factory.setReadTimeout(timeout);
            RestClient rest = RestClient.builder().requestFactory(factory).build();
            Map<String, Object> body = new java.util.LinkedHashMap<>();
            body.put("model", call.model());
            body.put("temperature", 0.4);
            body.put("max_tokens", call.maxTokens());
            body.put("messages", List.of(
                    Map.of("role", "system", "content", call.system()),
                    Map.of("role", "user", "content", call.user())));
            if (call.disableThinking()) {
                body.put("enable_thinking", false);
            }
            try {
                Map<?, ?> response = rest.post()
                        .uri(stripTrailingSlash(call.baseUrl()) + "/chat/completions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + call.apiKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
                        .body(body)
                        .retrieve()
                        .body(Map.class);
                if (response == null || !(response.get("choices") instanceof List<?> choices)
                        || choices.isEmpty()
                        || !(choices.get(0) instanceof Map<?, ?> first)
                        || !(first.get("message") instanceof Map<?, ?> message)
                        || message.get("content") == null) {
                    throw new IllegalStateException("模型响应缺少 choices[0].message.content");
                }
                String content = String.valueOf(message.get("content"));
                if (content.isBlank() && "length".equals(String.valueOf(first.get("finish_reason")))) {
                    throw new IllegalStateException("模型返回空内容（finish_reason=length，思考过程可能占满 max_tokens）");
                }
                if (call.usageListener() != null) {
                    call.usageListener().accept(ModelUsage.fromResponse(response));
                }
                return content;
            } catch (RestClientResponseException e) {
                throw new IllegalStateException("上游返回 HTTP " + e.getStatusCode().value(), e);
            }
        };
    }

    private static String baseUrl(ModelProviderStore.Provider provider) {
        String baseUrl = provider.baseUrl() == null ? "" : provider.baseUrl().trim();
        if (baseUrl.isEmpty() && ModelProviderStore.PROTOCOL_DEEPSEEK.equals(provider.apiProtocol())) {
            return "https://api.deepseek.com";
        }
        return baseUrl.isEmpty() ? null : baseUrl;
    }

    private static String safeMessage(Throwable e) {
        Throwable cursor = e;
        while (cursor.getCause() != null && cursor.getCause() != cursor) {
            cursor = cursor.getCause();
        }
        String message = cursor.getMessage();
        if (message == null || message.isBlank()) {
            message = cursor.getClass().getSimpleName();
        }
        return message.length() > 200 ? message.substring(0, 200) : message;
    }

    private static String stripTrailingSlash(String baseUrl) {
        return baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }
}
