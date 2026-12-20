package com.inloe.poc.knowledge;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.CreatedChunk;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.DocumentListResponse;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.DocumentView;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.KnowledgeBaseListResponse;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.KnowledgeBaseView;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.KnowledgeChunk;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.QueryResponse;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 千帆知识库 OpenAPI 客户端：POST /openapi/v1/knowledgeBase?Action=...
 * 鉴权按《千帆平台/API参考/调用说明/鉴权说明》：Token = SHA256(body + SK + requestId + signTime)。
 * 请求体签名使用实际发送的 JSON 字符串，避免序列化差异导致签名不一致。
 */
@Component
public class QianfanKnowledgeClient {

    private static final String KNOWLEDGE_BASE_PATH = "/openapi/v1/knowledgeBase?Action=";
    private static final String ACTION_LIST = "DescribeKnowledgeBases";
    private static final String ACTION_QUERY = "QueryKnowledge";
    private static final String ACTION_DOCUMENTS = "DescribeDocuments";
    private static final String ACTION_CREATE_CHUNK = "CreateChunk";
    private static final String ACTION_DELETE_CHUNK = "DeleteChunk";
    private static final DateTimeFormatter SIGN_TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final int MAX_SNIPPET = 300;
    private static final int READ_ATTEMPTS = 3;
    private static final long[] RETRY_BACKOFF_MS = {200, 500};
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() { };

    private final QianfanKnowledgeProperties props;
    private final ObjectMapper json;
    private final Transport transport;

    @Autowired
    public QianfanKnowledgeClient(QianfanKnowledgeProperties props, ObjectMapper json) {
        this(props, json, httpTransport(props));
    }

    QianfanKnowledgeClient(QianfanKnowledgeProperties props, ObjectMapper json, Transport transport) {
        this.props = props;
        this.json = json;
        this.transport = transport;
    }

    public boolean configured() {
        return props.transportConfigured();
    }

    public KnowledgeBaseListResponse describeKnowledgeBases(String projectId, int pageNo, int pageSize) {
        requireConfigured();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("projectId", projectId);
        body.put("pageNo", pageNo);
        body.put("pageSize", pageSize);
        JsonNode root = post(ACTION_LIST, body, READ_ATTEMPTS);
        JsonNode data = root.path("data");
        List<KnowledgeBaseView> items = new ArrayList<>();
        if (data.isArray()) {
            for (JsonNode item : data) {
                items.add(new KnowledgeBaseView(
                        text(item, "id"),
                        text(item, "name"),
                        text(item, "description"),
                        text(item, "createdAt")));
            }
        } else {
            throw QianfanKnowledgeException.error(
                    "千帆知识库列表响应缺少 data 数组：" + snippet(root.toString()));
        }
        int total = root.path("total").isNumber() ? root.path("total").asInt() : items.size();
        return new KnowledgeBaseListResponse(projectId, pageNo, pageSize, total, items);
    }

    public QueryResponse queryKnowledge(Map<String, Object> requestBody) {
        requireConfigured();
        JsonNode root = post(ACTION_QUERY, requestBody, READ_ATTEMPTS);
        JsonNode chunksNode = root.path("chunks");
        if (!chunksNode.isArray()) {
            throw QianfanKnowledgeException.error(
                    "千帆知识库检索响应缺少 chunks 数组：" + snippet(root.toString()));
        }
        List<KnowledgeChunk> chunks = new ArrayList<>();
        for (JsonNode node : chunksNode) {
            chunks.add(toChunk(node));
        }
        int totalCount = root.path("total_count").isNumber()
                ? root.path("total_count").asInt()
                : chunks.size();
        return new QueryResponse(
                asString(requestBody.get("projectId")),
                asString(requestBody.get("type")),
                stringList(requestBody.get("knowledgebase_ids")),
                asString(requestBody.get("rerankModelName")),
                totalCount,
                chunks);
    }

    public DocumentListResponse describeDocuments(String knowledgebaseId, int pageNumber, int pageSize) {
        requireConfigured();
        String kbId = asString(knowledgebaseId);
        if (kbId.isEmpty()) {
            throw QianfanKnowledgeException.invalid("knowledgebaseId 不能为空");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("KnowledgeBaseID", kbId);
        body.put("PageNumber", pageNumber);
        body.put("PageSize", pageSize);
        JsonNode root = post(ACTION_DOCUMENTS, body, READ_ATTEMPTS);
        JsonNode data = root.path("data");
        if (!data.isArray()) {
            throw QianfanKnowledgeException.error(
                    "千帆知识库文档列表响应缺少 data 数组：" + snippet(root.toString()));
        }
        List<DocumentView> items = new ArrayList<>();
        for (JsonNode item : data) {
            items.add(new DocumentView(
                    text(item, "id"),
                    text(item, "name"),
                    text(item, "data_file_type"),
                    text(item, "status")));
        }
        int totalCount = root.path("totalCount").isNumber()
                ? root.path("totalCount").asInt()
                : root.path("total_count").isNumber() ? root.path("total_count").asInt() : items.size();
        return new DocumentListResponse(kbId, totalCount, items);
    }

    public CreatedChunk createChunk(String knowledgebaseId, String documentId, String content) {
        requireConfigured();
        String kbId = asString(knowledgebaseId);
        String docId = asString(documentId);
        if (kbId.isEmpty()) {
            throw QianfanKnowledgeException.invalid("knowledgebaseId 不能为空");
        }
        if (docId.isEmpty()) {
            throw QianfanKnowledgeException.invalid("documentId 不能为空");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("KnowledgeBaseID", kbId);
        body.put("DocumentID", docId);
        body.put("content", content == null ? "" : content);
        JsonNode root = post(ACTION_CREATE_CHUNK, body, 1);
        String chunkId = text(root, "id");
        if (chunkId.isBlank()) {
            chunkId = text(root, "chunkId");
        }
        if (chunkId.isBlank()) {
            chunkId = text(root.path("data"), "id");
        }
        if (chunkId.isBlank()) {
            throw QianfanKnowledgeException.error(
                    "千帆新增切片响应缺少切片 ID：" + snippet(root.toString()));
        }
        return new CreatedChunk(chunkId, text(root, "requestId"));
    }

    public void deleteChunk(String knowledgebaseId, String chunkId) {
        requireConfigured();
        String kbId = asString(knowledgebaseId);
        String targetChunkId = asString(chunkId);
        if (kbId.isEmpty()) {
            throw QianfanKnowledgeException.invalid("knowledgebaseId 不能为空");
        }
        if (targetChunkId.isEmpty()) {
            throw QianfanKnowledgeException.invalid("chunkId 不能为空");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("KnowledgeBaseID", kbId);
        body.put("ChunkID", targetChunkId);
        post(ACTION_DELETE_CHUNK, body, 1);
    }

    static String sign(String body, String secretKey, String requestId, String signTime) {
        String payload = (body == null ? "" : body) + secretKey + requestId + signTime;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(payload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JVM 不支持 SHA-256", e);
        }
    }

    private JsonNode post(String action, Map<String, Object> body, int maxAttempts) {
        String serialized;
        try {
            serialized = json.writeValueAsString(body);
        } catch (JsonProcessingException e) {
            throw QianfanKnowledgeException.error("千帆知识库请求序列化失败");
        }
        QianfanKnowledgeException last = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                return postOnce(action, serialized);
            } catch (QianfanKnowledgeException e) {
                last = e;
                if (attempt >= maxAttempts || !retryable(e)) {
                    throw e;
                }
                sleepBeforeRetry(attempt);
            }
        }
        throw last;
    }

    private JsonNode postOnce(String action, String body) {
        requireConfigured();
        String requestId = UUID.randomUUID().toString();
        String signTime = LocalDateTime.now().format(SIGN_TIME_FORMAT);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json");
        headers.put("X-Bce-Request-ID", requestId);
        headers.put("Sign-Time", signTime);
        headers.put("Access-Key", props.accessKey());
        headers.put("Token", sign(body, props.secretKey(), requestId, signTime));

        String url = props.baseUrl() + KNOWLEDGE_BASE_PATH + action;
        Raw raw;
        try {
            raw = transport.post(url, headers, body);
        } catch (IllegalArgumentException e) {
            throw QianfanKnowledgeException.unavailable(
                    "千帆知识库地址配置非法（INLOE_QIANFAN_KB_BASE_URL）");
        }
        if (raw.status() == 401 || raw.status() == 403) {
            throw QianfanKnowledgeException.authFailed(
                    "千帆平台拒绝鉴权（HTTP " + raw.status() + "）：" + snippet(raw.body()));
        }
        if (raw.status() == 429) {
            throw new QianfanKnowledgeException(QianfanKnowledgeException.REJECTED,
                    org.springframework.http.HttpStatus.TOO_MANY_REQUESTS,
                    "千帆知识库请求过于频繁，请稍后重试");
        }
        if (raw.status() >= 400 && raw.status() < 500) {
            throw QianfanKnowledgeException.rejected(
                    "千帆知识库拒绝请求（HTTP " + raw.status() + "）：" + snippet(raw.body()));
        }
        if (raw.status() < 200 || raw.status() >= 300) {
            throw QianfanKnowledgeException.error(
                    "千帆知识库服务异常（HTTP " + raw.status() + "）：" + snippet(raw.body()));
        }
        JsonNode root;
        try {
            root = json.readTree(raw.body());
        } catch (IOException e) {
            throw QianfanKnowledgeException.error("千帆知识库响应不是合法 JSON：" + snippet(raw.body()));
        }
        if (root == null || !root.isObject()) {
            throw QianfanKnowledgeException.error("千帆知识库响应为空或不是 JSON 对象");
        }
        rejectIfError(root);
        return root;
    }

    /** 千帆读接口稳定幂等，可对上游 5xx/KBCE08 网络层瞬断做有限重试；写切片不重试以免重复写入。 */
    private static boolean retryable(QianfanKnowledgeException e) {
        String message = e.getMessage() == null ? "" : e.getMessage();
        if (QianfanKnowledgeException.ERROR.equals(e.code())) {
            return message.contains("HTTP 5") || message.contains("不可达");
        }
        if (QianfanKnowledgeException.REJECTED.equals(e.code())) {
            return message.contains("KBCE08")
                    || message.contains("Internal Server Error")
                    || message.matches("(?s).*HTTP status code 5\\d\\d.*");
        }
        return false;
    }

    private static void sleepBeforeRetry(int attempt) {
        int index = Math.min(attempt - 1, RETRY_BACKOFF_MS.length - 1);
        try {
            Thread.sleep(RETRY_BACKOFF_MS[index]);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw QianfanKnowledgeException.error("千帆知识库重试等待被中断");
        }
    }

    private void rejectIfError(JsonNode root) {
        String code = text(root, "code");
        String message = errorMessage(root);
        boolean failed = root.path("success").isBoolean() && !root.path("success").asBoolean();
        boolean okCode = code.isBlank() || "OK".equalsIgnoreCase(code)
                || "0".equals(code) || "200".equals(code);
        if (!failed && okCode) {
            return;
        }
        String detail = message.isBlank() ? code : (code.isBlank() ? message : code + "：" + message);
        String lowerCode = code.toLowerCase(Locale.ROOT);
        String lowerMessage = message.toLowerCase(Locale.ROOT);
        if (lowerCode.contains("auth") || lowerCode.contains("token") || lowerCode.contains("signature")
                || "401".equals(code) || "403".equals(code)
                || lowerMessage.contains("鉴权") || lowerMessage.contains("认证")
                || lowerMessage.contains("签名") || lowerMessage.contains("token")
                || lowerMessage.contains("authorization") || lowerMessage.contains("permission")
                || lowerMessage.contains("forbidden")
                || lowerMessage.contains("权限")) {
            throw QianfanKnowledgeException.authFailed("千帆平台鉴权失败：" + snippet(detail));
        }
        throw QianfanKnowledgeException.rejected("千帆知识库返回错误：" + snippet(detail));
    }

    private static String errorMessage(JsonNode root) {
        JsonNode message = root.path("message");
        if (message.isTextual()) {
            return message.asText("").trim();
        }
        if (message.isObject()) {
            List<String> parts = new ArrayList<>();
            message.fields().forEachRemaining(entry -> {
                String value = entry.getValue().asText("").trim();
                if (!value.isEmpty()) {
                    parts.add(value);
                }
            });
            return String.join("；", parts);
        }
        return "";
    }

    private KnowledgeChunk toChunk(JsonNode node) {
        String chunkId = text(node, "chunk_id");
        if (chunkId.length() > 36) {
            // 文档约定：历史数据 chunk_id 超过 36 位时截取最后 36 位
            chunkId = chunkId.substring(chunkId.length() - 36);
        }
        return new KnowledgeChunk(
                chunkId,
                text(node, "knowledgebase_id"),
                text(node, "document_id"),
                text(node, "document_name"),
                text(node, "chunk_type"),
                text(node, "content"),
                number(node, "retrieval_score"),
                number(node, "rank_score"),
                node.path("position").isNumber() ? node.path("position").asInt() : null,
                map(node.path("meta")),
                map(node.path("locations")),
                childMaps(node.path("children")),
                text(node, "create_time"),
                text(node, "update_time"));
    }

    private void requireConfigured() {
        if (!props.transportConfigured()) {
            throw QianfanKnowledgeException.unavailable(
                    "千帆知识库通道未配置（INLOE_QIANFAN_KB_BASE_URL / INLOE_QIANFAN_ACCESS_KEY / "
                            + "INLOE_QIANFAN_SECRET_KEY）");
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() ? "" : value.asText("");
    }

    private static Double number(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isNumber() ? value.asDouble() : null;
    }

    private Map<String, Object> map(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        return json.convertValue(node, MAP_TYPE);
    }

    private List<Map<String, Object>> childMaps(JsonNode node) {
        if (node == null || !node.isArray()) {
            return List.of();
        }
        List<Map<String, Object>> children = new ArrayList<>();
        for (JsonNode child : node) {
            Map<String, Object> value = map(child);
            if (value != null) {
                children.add(value);
            }
        }
        return children;
    }

    private static String asString(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static List<String> stringList(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (Object item : list) {
            if (item != null && !String.valueOf(item).isBlank()) {
                result.add(String.valueOf(item).trim());
            }
        }
        return result;
    }

    static String snippet(String value) {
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

    private static Transport httpTransport(QianfanKnowledgeProperties props) {
        // 明确使用 HTTP/1.1：默认 h2c 升级头会被千帆 OpenAPI 网关误判为 WebSocket 请求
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
                throw QianfanKnowledgeException.timeout(
                        "千帆知识库请求超时（" + props.timeoutSeconds() + "s）");
            } catch (IOException e) {
                throw QianfanKnowledgeException.error("千帆知识库不可达：" + e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw QianfanKnowledgeException.error("千帆知识库请求被中断");
            }
        };
    }
}
