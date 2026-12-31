package com.inloe.poc.video;

import com.inloe.poc.model.ModelProviderStore;
import com.inloe.poc.token.ModelUsage;
import com.inloe.poc.token.TokenUsageService;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.LinkedHashMap;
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
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * 视频解析模型通道：复用平台默认模型服务商（OpenAI 兼容 /chat/completions），
 * API Key 只在内存解密使用，不写日志、不入库、不回显；失败时由调用方降级为确定性规则解析。
 */
@Component
public class VideoModelClient {

    private static final Logger log = LoggerFactory.getLogger(VideoModelClient.class);

    public record Result(String content, String providerId, String model) {
    }

    record Extracted(String content, ModelUsage usage) {
    }

    interface ChatClient {
        String complete(Call call);
    }

    record Call(String baseUrl, String apiKey, String model, String system, String user,
            int maxTokens, int timeoutSeconds, boolean disableThinking, Consumer<ModelUsage> usageListener) {
    }

    private final ModelProviderStore providers;
    private final VideoProperties props;
    private final ChatClient client;
    private final TokenUsageService tokenUsage;

    @Autowired
    public VideoModelClient(ModelProviderStore providers, VideoProperties props, TokenUsageService tokenUsage) {
        this(providers, props, httpClient(), tokenUsage);
    }

    VideoModelClient(ModelProviderStore providers, VideoProperties props, ChatClient client) {
        this(providers, props, client, null);
    }

    VideoModelClient(ModelProviderStore providers, VideoProperties props, ChatClient client,
            TokenUsageService tokenUsage) {
        this.providers = providers;
        this.props = props;
        this.client = client;
        this.tokenUsage = tokenUsage;
    }

    public Result complete(String tenantId, String system, String user) {
        if (!props.llmEnabled()) {
            throw new IllegalStateException("视频解析模型通道未启用（inloe.video.llm-enabled=false）");
        }
        Optional<ModelProviderStore.Provider> found = providers.activeDefault(tenantId);
        if (found.isEmpty()) {
            throw new IllegalStateException("平台未配置默认模型服务商：请先在管理端模型设置中配置并启用");
        }
        ModelProviderStore.Provider provider = found.get();
        String baseUrl = baseUrl(provider);
        if (baseUrl == null) {
            throw new IllegalStateException("默认模型服务商未配置 Base URL");
        }
        String apiKey;
        try {
            apiKey = providers.decryptKey(provider);
        } catch (RuntimeException e) {
            throw new IllegalStateException("默认模型服务商 API Key 不可用：" + safeMessage(e));
        }
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException("默认模型服务商未配置 API Key");
        }
        String model = provider.defaultModel() == null || provider.defaultModel().isBlank()
                ? provider.models().stream().findFirst().orElse(null)
                : provider.defaultModel();
        if (model == null || model.isBlank()) {
            throw new IllegalStateException("默认模型服务商未配置模型名");
        }
        ModelUsage[] captured = {ModelUsage.EMPTY};
        Consumer<ModelUsage> listener = usage -> captured[0] = usage == null ? ModelUsage.EMPTY : usage;
        String content;
        try {
            content = client.complete(new Call(baseUrl, apiKey, model, system, user,
                    props.llmMaxTokens(), props.llmTimeoutSeconds(), props.disableThinking(), listener));
        } catch (ResourceAccessException first) {
            // 网关偶发在建连阶段直接断开（header parser received no bytes），重试一次
            captured[0] = ModelUsage.EMPTY;
            content = client.complete(new Call(baseUrl, apiKey, model, system, user,
                    props.llmMaxTokens(), props.llmTimeoutSeconds(), props.disableThinking(), listener));
        }
        if (content == null || content.isBlank()) {
            throw new IllegalStateException("模型返回空内容");
        }
        recordUsage(tenantId, provider.providerId(), model, captured[0]);
        return new Result(content, provider.providerId(), model);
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
            log.warn("记录视频模型 token 用量失败：{}", safeMessage(e));
        }
    }

    private static ChatClient httpClient() {
        return call -> {
            Duration timeout = Duration.ofSeconds(call.timeoutSeconds());
            HttpClient httpClient = HttpClient.newBuilder()
                    .version(HttpClient.Version.HTTP_1_1)
                    .connectTimeout(Duration.ofSeconds(5)).build();
            JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
            factory.setReadTimeout(timeout);
            RestClient rest = RestClient.builder().requestFactory(factory).build();
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", call.model());
            body.put("temperature", 0.2);
            body.put("max_tokens", call.maxTokens());
            body.put("stream", true);
            body.put("stream_options", Map.of("include_usage", true));
            body.put("messages", List.of(
                    Map.of("role", "system", "content", call.system()),
                    Map.of("role", "user", "content", call.user())));
            if (call.disableThinking()) {
                body.put("enable_thinking", false);
                body.put("chat_template_kwargs", Map.of("enable_thinking", false));
            }
            try {
                // 流式请求：部分网关对非流式长响应有 10s 超时，流式可立即返回并在读取超时内持续接收
                String raw = rest.post()
                        .uri(stripTrailingSlash(call.baseUrl()) + "/chat/completions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + call.apiKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM, MediaType.APPLICATION_JSON)
                        .body(body)
                        .retrieve()
                        .body(String.class);
                Extracted extracted = extract(raw);
                if (call.usageListener() != null) {
                    call.usageListener().accept(extracted.usage());
                }
                return extracted.content();
            } catch (RestClientResponseException e) {
                String detail = e.getResponseBodyAsString();
                if (detail != null) {
                    detail = detail.strip();
                    if (detail.length() > 400) {
                        detail = detail.substring(0, 400) + "…";
                    }
                }
                throw new IllegalStateException("上游返回 HTTP " + e.getStatusCode().value()
                        + (detail == null || detail.isEmpty() ? "" : "：" + detail));
            }
        };
    }

    static String extractContent(String raw) {
        return extract(raw).content();
    }

    static Extracted extract(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalStateException("模型响应为空");
        }
        String trimmed = raw.stripLeading();
        if (trimmed.startsWith("{")) {
            Map<String, Object> response = VideoJson.object(trimmed);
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
            return new Extracted(content, ModelUsage.fromResponse(response));
        }
        StringBuilder content = new StringBuilder();
        String finishReason = null;
        ModelUsage usage = ModelUsage.EMPTY;
        for (String line : raw.split("\\r?\\n")) {
            String t = line.strip();
            if (!t.startsWith("data:")) {
                continue;
            }
            String payload = t.substring(5).strip();
            if ("[DONE]".equals(payload)) {
                break;
            }
            Map<String, Object> chunk = VideoJson.object(payload);
            if (chunk == null) {
                continue;
            }
            ModelUsage chunkUsage = ModelUsage.fromResponse(chunk);
            if (chunkUsage.hasTokens()) {
                usage = chunkUsage;
            }
            if (!(chunk.get("choices") instanceof List<?> choices) || choices.isEmpty()
                    || !(choices.get(0) instanceof Map<?, ?> rawChoice)) {
                continue;
            }
            Map<String, Object> choice = new LinkedHashMap<>();
            rawChoice.forEach((k, v) -> choice.put(String.valueOf(k), v));
            if (choice.get("delta") instanceof Map<?, ?> delta && delta.get("content") != null) {
                content.append(delta.get("content"));
            }
            if (choice.get("finish_reason") != null) {
                finishReason = String.valueOf(choice.get("finish_reason"));
            }
        }
        String out = content.toString();
        if (out.isBlank()) {
            if ("length".equals(finishReason)) {
                throw new IllegalStateException("模型返回空内容（finish_reason=length，思考过程可能占满 max_tokens）");
            }
            throw new IllegalStateException("模型流式响应未包含内容");
        }
        return new Extracted(out, usage);
    }

    private static String baseUrl(ModelProviderStore.Provider provider) {
        String baseUrl = provider.baseUrl() == null ? "" : provider.baseUrl().trim();
        if (baseUrl.isEmpty() && ModelProviderStore.PROTOCOL_DEEPSEEK.equals(provider.apiProtocol())) {
            return "https://api.deepseek.com";
        }
        return baseUrl.isEmpty() ? null : baseUrl;
    }

    static String safeMessage(Throwable e) {
        Throwable cursor = e;
        while (cursor.getCause() != null && cursor.getCause() != cursor) {
            cursor = cursor.getCause();
        }
        String message = cursor.getMessage();
        if (message == null || message.isBlank()) {
            message = cursor.getClass().getSimpleName();
        }
        return message.length() > 420 ? message.substring(0, 420) + "…" : message;
    }

    private static String stripTrailingSlash(String baseUrl) {
        return baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }
}
