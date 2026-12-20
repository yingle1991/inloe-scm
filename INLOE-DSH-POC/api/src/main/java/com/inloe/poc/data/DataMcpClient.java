package com.inloe.poc.data;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.bid.tools.BidToolException;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 招采数仓 MCP 客户端（Streamable HTTP，JSON-RPC tools/call）。
 * 只透传网关返回的 meta/rows/profile/summary；脱敏、配额与审计由网关侧强制。
 */
@Component
public class DataMcpClient {

    public static final String UNAVAILABLE = "DATA_MCP_UNAVAILABLE";
    public static final String UNAUTHORIZED = "DATA_MCP_UNAUTHORIZED";
    public static final String FORBIDDEN = "DATA_MCP_FORBIDDEN";
    public static final String QUOTA_EXCEEDED = "DATA_MCP_QUOTA_EXCEEDED";
    public static final String REJECTED = "DATA_MCP_REJECTED";
    public static final String TIMEOUT = "DATA_MCP_TIMEOUT";
    public static final String ERROR = "DATA_MCP_ERROR";

    private static final int MAX_SNIPPET = 300;

    private final DataMcpProperties props;
    private final ObjectMapper json;
    private final DataCredentialResolver credentials;
    private final Transport transport;

    @Autowired
    public DataMcpClient(DataMcpProperties props, ObjectMapper json, DataCredentialResolver credentials) {
        this(props, json, credentials, httpTransport(props));
    }

    DataMcpClient(DataMcpProperties props, ObjectMapper json, Transport transport) {
        this(props, json, null, transport);
    }

    DataMcpClient(DataMcpProperties props, ObjectMapper json, DataCredentialResolver credentials,
            Transport transport) {
        this.props = props;
        this.json = json;
        this.credentials = credentials;
        this.transport = transport;
    }

    public Map<String, Object> callTool(String toolName, Map<String, Object> arguments) {
        return callTool(null, null, toolName, arguments);
    }

    public Map<String, Object> callTool(String tenantId, String toolName, Map<String, Object> arguments) {
        return callTool(tenantId, null, toolName, arguments);
    }

    /** 按组织优先取企业令牌，组织未配置时回退到租户令牌，再回退到全局令牌。 */
    public Map<String, Object> callTool(String tenantId, String orgId, String toolName,
            Map<String, Object> arguments) {
        Endpoint endpoint = resolveEndpoint(tenantId, orgId);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("name", toolName);
        params.put("arguments", arguments == null ? Map.of() : arguments);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("jsonrpc", "2.0");
        body.put("id", 1);
        body.put("method", "tools/call");
        body.put("params", params);
        Raw raw = transport.post(endpoint.url(), endpoint.token(), endpoint.scopeHeaders(), write(body));
        if (raw.status() == 401) {
            throw new BidToolException(401, UNAUTHORIZED, "数仓网关拒绝令牌（可能已吊销），请联系管理员重铸");
        }
        if (raw.status() == 403) {
            throw new BidToolException(403, FORBIDDEN, "数仓网关拒绝访问：" + snippet(raw.body()));
        }
        if (raw.status() == 429) {
            throw new BidToolException(429, QUOTA_EXCEEDED, "数仓网关配额已满，请稍后重试");
        }
        if (raw.status() < 200 || raw.status() >= 300) {
            throw new BidToolException(502, ERROR, "数仓网关异常（HTTP " + raw.status() + "）：" + snippet(raw.body()));
        }
        return parseResult(toolName, raw.body());
    }

    private Map<String, Object> parseResult(String toolName, String body) {
        JsonNode root;
        try {
            root = json.readTree(body);
        } catch (IOException e) {
            throw new BidToolException(502, ERROR, "数仓网关响应不是合法 JSON：" + snippet(body));
        }
        if (root == null || root.isMissingNode()) {
            throw new BidToolException(502, ERROR, "数仓网关响应为空");
        }
        JsonNode error = root.path("error");
        if (!error.isMissingNode() && !error.isNull()) {
            throw new BidToolException(502, ERROR,
                    "数仓网关返回 RPC 错误：" + snippet(error.path("message").asText("未知错误")));
        }
        JsonNode result = root.path("result");
        if (result.isMissingNode() || result.isNull()) {
            throw new BidToolException(502, ERROR, "数仓网关响应缺少 result");
        }
        String text = "";
        JsonNode content = result.path("content");
        if (content.isArray() && !content.isEmpty()) {
            text = content.get(0).path("text").asText("");
        }
        if (result.path("isError").asBoolean(false)) {
            throw new BidToolException(400, REJECTED,
                    "数仓网关拦截 " + toolName + "：" + snippet(text.isBlank() ? "请求被拒绝" : text));
        }
        if (text.isBlank()) {
            throw new BidToolException(502, ERROR, "数仓网关返回空结果：" + toolName);
        }
        JsonNode payload;
        try {
            payload = json.readTree(text);
        } catch (IOException e) {
            Map<String, Object> fallback = new LinkedHashMap<>();
            fallback.put("text", snippet(text));
            return fallback;
        }
        if (payload == null || !payload.isObject()) {
            throw new BidToolException(502, ERROR, "数仓网关结果不是 JSON 对象：" + toolName);
        }
        Map<String, Object> map = json.convertValue(payload, new TypeReference<Map<String, Object>>() { });
        return map == null ? Map.of() : map;
    }

    private Endpoint resolveEndpoint(String tenantId, String orgId) {
        if (credentials != null) {
            Endpoint orgEndpoint = resolveOrg(tenantId, orgId);
            if (orgEndpoint != null) {
                return orgEndpoint;
            }
        }
        if (tenantId != null && !tenantId.isBlank() && credentials != null) {
            var credential = credentials.find(tenantId);
            if (credential.isPresent()) {
                DataCredential found = credential.get();
                if (!found.enabled()) {
                    throw new BidToolException(403, FORBIDDEN,
                            "该租户的企业数据访问已停用，请联系管理员");
                }
                if (found.token() == null || found.token().isBlank()) {
                    // 有租户配置但令牌为空时绝不回退到全局令牌，避免串用其他企业的数据权限
                    throw new BidToolException(503, UNAVAILABLE,
                            "该租户尚未配置数仓企业令牌，请联系管理员在模型设置中补充");
                }
                String url = found.baseUrl() == null || found.baseUrl().isBlank()
                        ? props.url() : found.baseUrl();
                if (url == null || url.isBlank()) {
                    throw new BidToolException(503, UNAVAILABLE, "该租户尚未配置数仓地址");
                }
                String effectiveTenant = firstNonBlank(found.tenantId(), tenantId);
                return new Endpoint(url, found.token(), null, effectiveTenant,
                        trimToNull(found.companyName()), trimToNull(found.companyCode()));
            }
        }
        if (!props.configured()) {
            throw new BidToolException(503, UNAVAILABLE,
                    "招采数仓通道未配置（INLOE_DATA_MCP_URL / INLOE_DATA_MCP_TOKEN）");
        }
        return new Endpoint(props.url(), props.token(), null, null, null, null);
    }

    /** 组织级凭证优先；组织配置存在但不可用时失败关闭，不静默串用其他企业令牌。 */
    private Endpoint resolveOrg(String tenantId, String orgId) {
        if (orgId == null || orgId.isBlank()) {
            return null;
        }
        String requestedOrg = trimToNull(orgId);
        var credential = credentials.findOrg(requestedOrg);
        if (credential.isEmpty()) {
            return null;
        }
        DataCredential found = credential.get();
        if (!found.enabled()) {
            throw new BidToolException(403, FORBIDDEN, "该组织的数据访问已停用，请联系管理员");
        }
        if (found.token() == null || found.token().isBlank()) {
            throw new BidToolException(503, UNAVAILABLE,
                    "该组织尚未配置数仓企业令牌，请联系管理员在组织设置中补充");
        }
        String boundTenant = trimToNull(found.tenantId());
        String requestedTenant = trimToNull(tenantId);
        if (boundTenant != null && requestedTenant != null && !boundTenant.equals(requestedTenant)) {
            throw new BidToolException(403, FORBIDDEN, "组织数据凭证与当前租户不匹配，请联系管理员");
        }
        String url = found.baseUrl() == null || found.baseUrl().isBlank() ? props.url() : found.baseUrl();
        if (url == null || url.isBlank()) {
            throw new BidToolException(503, UNAVAILABLE, "该组织尚未配置数仓地址");
        }
        return new Endpoint(url, found.token(), requestedOrg, firstNonBlank(boundTenant, requestedTenant),
                trimToNull(found.companyName()), trimToNull(found.companyCode()));
    }

    private String write(Object body) {
        try {
            return json.writeValueAsString(body);
        } catch (IOException e) {
            throw new BidToolException(500, ERROR, "数仓请求序列化失败");
        }
    }

    static String snippet(String value) {
        if (value == null) {
            return "";
        }
        String flat = value.replaceAll("\\s+", " ").trim();
        return flat.length() <= MAX_SNIPPET ? flat : flat.substring(0, MAX_SNIPPET) + "…";
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String text = value.trim();
        return text.isEmpty() ? null : text;
    }

    private static String firstNonBlank(String preferred, String fallback) {
        String first = trimToNull(preferred);
        return first != null ? first : trimToNull(fallback);
    }

    private static String encodeHeaderValue(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    record Raw(int status, String body) {
    }

    record Endpoint(String url, String token, String orgId, String tenantId, String companyName,
            String companyCode) {

        /** 组织/租户/公司范围请求头（UTF-8 百分号编码），交由数仓网关强制行级过滤。 */
        Map<String, String> scopeHeaders() {
            Map<String, String> headers = new LinkedHashMap<>();
            putScopeHeader(headers, "X-Inloe-Org-Id", orgId);
            putScopeHeader(headers, "X-Inloe-Tenant-Id", tenantId);
            putScopeHeader(headers, "X-Inloe-Company-Name", companyName);
            putScopeHeader(headers, "X-Inloe-Company-Code", companyCode);
            return headers;
        }

        private static void putScopeHeader(Map<String, String> headers, String name, String value) {
            if (value != null && !value.isBlank()) {
                headers.put(name, encodeHeaderValue(value.trim()));
            }
        }
    }

    interface Transport {
        Raw post(String url, String token, String body);

        default Raw post(String url, String token, Map<String, String> headers, String body) {
            return post(url, token, body);
        }
    }

    private static Transport httpTransport(DataMcpProperties props) {
        HttpClient http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(Math.min(5, props.timeoutSeconds())))
                .build();
        Duration timeout = Duration.ofSeconds(props.timeoutSeconds());
        return new Transport() {
            @Override
            public Raw post(String url, String token, String body) {
                return post(url, token, Map.of(), body);
            }

            @Override
            public Raw post(String url, String token, Map<String, String> headers, String body) {
                HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                        .timeout(timeout)
                        .header("Content-Type", "application/json")
                        .header("Accept", "application/json, text/event-stream")
                        .header("Authorization", "Bearer " + token);
                if (headers != null) {
                    headers.forEach(builder::header);
                }
                HttpRequest request = builder
                        .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                        .build();
                try {
                    HttpResponse<String> response = http.send(request,
                            HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                    return new Raw(response.statusCode(), response.body());
                } catch (HttpTimeoutException e) {
                    throw new BidToolException(504, TIMEOUT,
                            "数仓查询超时（" + props.timeoutSeconds() + "s），请缩小时间范围或减少 limit 后重试");
                } catch (IOException e) {
                    throw new BidToolException(502, ERROR, "数仓网关不可达：" + e.getMessage());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new BidToolException(502, ERROR, "数仓查询被中断");
                }
            }
        };
    }
}
