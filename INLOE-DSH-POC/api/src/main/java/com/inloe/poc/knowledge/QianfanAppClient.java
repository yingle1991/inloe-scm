package com.inloe.poc.knowledge;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.knowledge.QianfanAppDtos.AppRunResponse;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 千帆应用对话 API 客户端：用于经营分析助手在知识库汇总不足时下钻只读数据库问答应用。
 * 新建会话 POST /api/ai_apaas/v1/app/conversation；对话 POST /api/ai_apaas/v1/app/conversation/runs。
 * 鉴权为 Authorization: Bearer &lt;应用 APIKey&gt;；APIKey 只从环境变量/Secret 注入，不写日志、不回传。
 */
@Component
public class QianfanAppClient {

    private static final String CONVERSATION_PATH = "/api/ai_apaas/v1/app/conversation";
    private static final String RUNS_PATH = "/api/ai_apaas/v1/app/conversation/runs";
    private static final int MAX_ANSWER_CHARS = 12_000;
    private static final int MAX_EVENTS = 16;
    private static final int MAX_REFERENCES = 12;
    private static final int MAX_SNIPPET = 300;
    private static final int MAX_EVENT_TEXT = 4_000;
    private static final int MAX_EVENT_CODE = 2_000;
    private static final int MAX_REFERENCE_TEXT = 2_000;
    private static final Set<String> HIDDEN_EVENT_TYPES = Set.of("thought", "chat_reasoning");
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() { };

    private final QianfanKnowledgeProperties knowledgeProps;
    private final QianfanAppProperties props;
    private final ObjectMapper json;
    private final Transport transport;

    @Autowired
    public QianfanAppClient(QianfanKnowledgeProperties knowledgeProps, QianfanAppProperties props,
            ObjectMapper json) {
        this(knowledgeProps, props, json, httpTransport(knowledgeProps, props));
    }

    QianfanAppClient(QianfanKnowledgeProperties knowledgeProps, QianfanAppProperties props,
            ObjectMapper json, Transport transport) {
        this.knowledgeProps = knowledgeProps;
        this.props = props;
        this.json = json;
        this.transport = transport;
    }

    public boolean configured() {
        return !knowledgeProps.baseUrl().isEmpty() && props.configured();
    }

    /** 新建会话并完成一轮数据库问答。 */
    public AppRunResponse ask(String query) {
        requireConfigured();
        String conversationId = createConversation();
        return run(conversationId, query);
    }

    public String createConversation() {
        requireConfigured();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("app_id", props.appId());
        JsonNode root = post(CONVERSATION_PATH, body);
        JsonNode payload = unwrap(root);
        String conversationId = firstNonBlank(text(payload, "conversation_id"),
                text(root, "conversation_id"));
        if (conversationId.isEmpty()) {
            throw QianfanAppException.error(
                    "千帆应用新建会话响应缺少 conversation_id：" + snippet(root.toString()));
        }
        return conversationId;
    }

    public AppRunResponse run(String conversationId, String query) {
        requireConfigured();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("app_id", props.appId());
        body.put("query", query);
        body.put("stream", false);
        if (conversationId != null && !conversationId.isBlank()) {
            body.put("conversation_id", conversationId.trim());
        }
        JsonNode root = post(RUNS_PATH, body);
        JsonNode payload = unwrap(root);
        String requestId = firstNonBlank(text(payload, "request_id"), text(root, "request_id"));
        String resolvedConversationId = firstNonBlank(
                text(payload, "conversation_id"), text(root, "conversation_id"));
        String messageId = firstNonBlank(text(payload, "message_id"), text(root, "message_id"));
        String answer = truncate(firstNonBlank(text(payload, "answer"), text(root, "answer")),
                MAX_ANSWER_CHARS);

        List<Map<String, Object>> events = new ArrayList<>();
        List<Map<String, Object>> references = new ArrayList<>();
        JsonNode content = payload.path("content");
        if (!content.isArray()) {
            content = root.path("content");
        }
        List<String> eventTexts = new ArrayList<>();
        if (content.isArray()) {
            for (JsonNode event : content) {
                if (events.size() >= MAX_EVENTS) {
                    break;
                }
                String eventType = text(event, "event_type");
                String contentType = text(event, "content_type");
                if (HIDDEN_EVENT_TYPES.contains(eventType.toLowerCase(Locale.ROOT))
                        || "chat_reasoning".equalsIgnoreCase(contentType)) {
                    continue;
                }
                Map<String, Object> mapped = toEvent(event, references);
                if (mapped == null) {
                    continue;
                }
                events.add(mapped);
                Object eventText = mapped.get("text");
                if (eventText instanceof String value && !value.isBlank()) {
                    eventTexts.add(value);
                }
            }
        }
        if (answer.isEmpty() && !eventTexts.isEmpty()) {
            Set<String> distinct = new LinkedHashSet<>(eventTexts);
            answer = truncate(String.join("\n", distinct), MAX_ANSWER_CHARS);
        }
        return new AppRunResponse(requestId, resolvedConversationId, messageId, answer, events,
                references);
    }

    private Map<String, Object> toEvent(JsonNode event, List<Map<String, Object>> references) {
        Map<String, Object> mapped = new LinkedHashMap<>();
        putIfNotBlank(mapped, "eventType", text(event, "event_type"));
        putIfNotBlank(mapped, "eventStatus", text(event, "event_status"));
        putIfNotBlank(mapped, "contentType", text(event, "content_type"));
        putIfNotBlank(mapped, "resultType", text(event, "result_type"));
        JsonNode eventCode = event.path("event_code");
        if (eventCode.isNumber()) {
            mapped.put("eventCode", eventCode.asInt());
        } else if (eventCode.isTextual() && !eventCode.asText("").isBlank()) {
            mapped.put("eventCode", eventCode.asText("").trim());
        }
        putIfNotBlank(mapped, "eventMessage", text(event, "event_message"));
        JsonNode outputs = event.path("outputs");
        if (outputs.isObject()) {
            String outputText = boundedValue(outputs.get("text"), MAX_EVENT_TEXT);
            putIfNotBlank(mapped, "text", outputText);
            String code = boundedValue(outputs.get("code"), MAX_EVENT_CODE);
            putIfNotBlank(mapped, "code", code);
            collectReferences(outputs.get("references"), references);
        }
        collectReferences(event.path("references"), references);
        return mapped.isEmpty() ? null : mapped;
    }

    private void collectReferences(JsonNode node, List<Map<String, Object>> references) {
        if (node == null || !node.isArray()) {
            return;
        }
        for (JsonNode item : node) {
            if (references.size() >= MAX_REFERENCES) {
                return;
            }
            Map<String, Object> reference = toReference(item);
            if (reference != null && !reference.isEmpty()) {
                references.add(reference);
            }
        }
    }

    private Map<String, Object> toReference(JsonNode node) {
        if (node == null || !node.isObject()) {
            return null;
        }
        Map<String, Object> map = new LinkedHashMap<>();
        node.fields().forEachRemaining(entry -> {
            JsonNode value = entry.getValue();
            if (value == null || value.isNull()) {
                return;
            }
            if (value.isTextual()) {
                map.put(entry.getKey(), truncate(value.asText(""), MAX_REFERENCE_TEXT));
            } else if (value.isNumber() || value.isBoolean()) {
                map.put(entry.getKey(), value.asText());
            } else {
                try {
                    map.put(entry.getKey(),
                            truncate(json.writeValueAsString(value), MAX_REFERENCE_TEXT));
                } catch (JsonProcessingException e) {
                    map.put(entry.getKey(), truncate(value.toString(), MAX_REFERENCE_TEXT));
                }
            }
        });
        return map;
    }

    private String boundedValue(JsonNode value, int limit) {
        if (value == null || value.isMissingNode() || value.isNull()) {
            return "";
        }
        String raw;
        if (value.isTextual()) {
            raw = value.asText("");
        } else if (value.isContainerNode()) {
            try {
                raw = json.writeValueAsString(value);
            } catch (JsonProcessingException e) {
                raw = value.toString();
            }
        } else {
            raw = value.asText("");
        }
        return truncate(raw.trim(), limit);
    }

    private JsonNode post(String path, Map<String, Object> body) {
        String payload;
        try {
            payload = json.writeValueAsString(body);
        } catch (JsonProcessingException e) {
            throw QianfanAppException.error("千帆数据库问答应用请求序列化失败");
        }
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json");
        headers.put("Accept", "application/json");
        headers.put("Authorization", "Bearer " + props.apiKey());
        String url = knowledgeProps.baseUrl() + path;
        Raw raw;
        try {
            raw = transport.post(url, headers, payload);
        } catch (IllegalArgumentException e) {
            throw QianfanAppException.unavailable(
                    "千帆应用地址配置非法（INLOE_QIANFAN_KB_BASE_URL）");
        }
        if (raw.status() == 401 || raw.status() == 403) {
            throw QianfanAppException.authFailed(
                    "千帆数据库问答应用拒绝鉴权（HTTP " + raw.status() + "）：" + snippet(raw.body()));
        }
        if (raw.status() == 429) {
            throw new QianfanAppException(QianfanAppException.REJECTED,
                    org.springframework.http.HttpStatus.TOO_MANY_REQUESTS,
                    "千帆数据库问答应用请求过于频繁，请稍后重试");
        }
        if (raw.status() >= 400 && raw.status() < 500) {
            throw QianfanAppException.rejected(
                    "千帆数据库问答应用拒绝请求（HTTP " + raw.status() + "）：" + snippet(raw.body()));
        }
        if (raw.status() < 200 || raw.status() >= 300) {
            throw QianfanAppException.error(
                    "千帆数据库问答应用服务异常（HTTP " + raw.status() + "）：" + snippet(raw.body()));
        }
        JsonNode root;
        try {
            root = json.readTree(raw.body());
        } catch (IOException e) {
            throw QianfanAppException.error(
                    "千帆数据库问答应用响应不是合法 JSON：" + snippet(raw.body()));
        }
        if (root == null || !root.isObject()) {
            throw QianfanAppException.error("千帆数据库问答应用响应为空或不是 JSON 对象");
        }
        rejectIfError(root);
        return root;
    }

    private void rejectIfError(JsonNode root) {
        String errorCode = firstNonBlank(text(root, "error_code"), text(root, "err_code"));
        if (!errorCode.isBlank() && !"0".equals(errorCode) && !"OK".equalsIgnoreCase(errorCode)) {
            String message = errorMessage(root);
            fail(message.isBlank() ? errorCode : errorCode + "：" + message);
        }
        String code = text(root, "code");
        if (!code.isBlank() && !"OK".equalsIgnoreCase(code)
                && !"0".equals(code) && !"200".equals(code)) {
            String message = errorMessage(root);
            fail(message.isBlank() ? code : code + "：" + message);
        }
        if (root.path("success").isBoolean() && !root.path("success").asBoolean()) {
            String message = errorMessage(root);
            fail(message.isBlank() ? "success=false" : message);
        }
    }

    private void fail(String detail) {
        String lower = detail.toLowerCase(Locale.ROOT);
        if (lower.contains("auth") || lower.contains("token") || lower.contains("signature")
                || lower.contains("unauthorized") || lower.contains("forbidden")
                || lower.contains("api key") || lower.contains("apikey")
                || lower.contains("鉴权") || lower.contains("认证") || lower.contains("签名")
                || lower.contains("权限")) {
            throw QianfanAppException.authFailed(
                    "千帆数据库问答应用鉴权失败：" + snippet(detail));
        }
        throw QianfanAppException.rejected(
                "千帆数据库问答应用返回错误：" + snippet(detail));
    }

    private static String errorMessage(JsonNode root) {
        for (String field : List.of("error_message", "message", "error")) {
            JsonNode node = root.path(field);
            if (node.isTextual() && !node.asText("").isBlank()) {
                return node.asText("").trim();
            }
            if (node.isObject()) {
                String nested = firstNonBlank(text(node, "message"), text(node, "error_message"));
                if (!nested.isBlank()) {
                    return nested;
                }
            }
        }
        return "";
    }

    private static JsonNode unwrap(JsonNode root) {
        if (root.has("result") && root.path("result").isObject()) {
            return root.path("result");
        }
        if (root.has("data") && root.path("data").isObject()) {
            return root.path("data");
        }
        return root;
    }

    private void requireConfigured() {
        if (!configured()) {
            throw QianfanAppException.unavailable(
                    "千帆数据库问答应用未配置（INLOE_QIANFAN_KB_BASE_URL / INLOE_QIANFAN_APP_ID / "
                            + "INLOE_QIANFAN_APP_KEY）");
        }
    }

    private static void putIfNotBlank(Map<String, Object> map, String key, String value) {
        if (value != null && !value.isBlank()) {
            map.put(key, value.trim());
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.path(field);
        return value == null || value.isMissingNode() || value.isNull() ? "" : value.asText("");
    }

    private static String firstNonBlank(String first, String second) {
        if (first != null && !first.isBlank()) {
            return first.trim();
        }
        return second == null ? "" : second.trim();
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max) + "…";
    }

    private static String snippet(String value) {
        if (value == null) {
            return "";
        }
        String flat = value.replaceAll("\\s+", " ").trim();
        return flat.length() <= MAX_SNIPPET ? flat : flat.substring(0, MAX_SNIPPET) + "…";
    }

    record Raw(int status, String body) {
    }

    interface Transport {
        Raw post(String url, Map<String, String> headers, String body);
    }

    private static Transport httpTransport(QianfanKnowledgeProperties knowledgeProps,
            QianfanAppProperties props) {
        HttpClient http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(Math.min(5, props.timeoutSeconds())))
                .build();
        Duration timeout = Duration.ofSeconds(props.timeoutSeconds());
        return (url, headers, body) -> {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                    .timeout(timeout)
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
            headers.forEach(builder::header);
            try {
                HttpResponse<String> response = http.send(builder.build(),
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                return new Raw(response.statusCode(), response.body());
            } catch (HttpTimeoutException e) {
                throw QianfanAppException.timeout(
                        "千帆数据库问答请求超时（" + props.timeoutSeconds() + "s）");
            } catch (IOException e) {
                throw QianfanAppException.error("千帆数据库问答应用不可达：" + e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw QianfanAppException.error("千帆数据库问答请求被中断");
            }
        };
    }
}
