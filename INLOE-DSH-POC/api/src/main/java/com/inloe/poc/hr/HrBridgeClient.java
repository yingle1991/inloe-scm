package com.inloe.poc.hr;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.bid.tools.BidToolException;
import java.io.IOException;
import java.net.URI;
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
 * 主机侧 HR 只读桥接客户端：Java 不直连 Oracle、不加载 Python，只通过回环 HTTP 调用 hr-bridge。
 * 凭证只存在主机桥接配置中；响应仅透传语义/只读数据结果。
 */
@Component
public class HrBridgeClient {

    public static final String UNAVAILABLE = "HR_BRIDGE_UNAVAILABLE";
    public static final String UNAUTHORIZED = "HR_BRIDGE_UNAUTHORIZED";
    public static final String TIMEOUT = "HR_BRIDGE_TIMEOUT";
    public static final String REJECTED = "HR_BRIDGE_REJECTED";
    public static final String ERROR = "HR_BRIDGE_ERROR";

    private static final int MAX_SNIPPET = 300;

    private final HrBridgeProperties props;
    private final ObjectMapper json;
    private final Transport transport;

    @Autowired
    public HrBridgeClient(HrBridgeProperties props, ObjectMapper json) {
        this(props, json, httpTransport(props));
    }

    HrBridgeClient(HrBridgeProperties props, ObjectMapper json, Transport transport) {
        this.props = props;
        this.json = json;
        this.transport = transport;
    }

    public Map<String, Object> post(String path, Map<String, Object> body) {
        if (!props.configured()) {
            throw new BidToolException(503, UNAVAILABLE,
                    "HR 桥接通道未配置（INLOE_HR_BRIDGE_URL / INLOE_HR_BRIDGE_TOKEN）");
        }
        String base = props.url().endsWith("/") ? props.url().substring(0, props.url().length() - 1) : props.url();
        String url = base + (path.startsWith("/") ? path : "/" + path);
        Raw raw = transport.post(url, props.token(), write(body));
        if (raw.status() == 401) {
            throw new BidToolException(502, UNAUTHORIZED, "HR 桥接令牌被拒绝，请联系管理员检查桥接配置");
        }
        if (raw.status() == 504) {
            throw new BidToolException(504, TIMEOUT, errorMessage(raw.body(), "HR 桥接执行超时，请缩小查询范围后重试"));
        }
        if (raw.status() == 400) {
            JsonNode error = errorNode(raw.body());
            String code = error.path("code").asText(REJECTED);
            String message = error.path("message").asText(snippet(raw.body()));
            throw new BidToolException(400, code.isBlank() ? REJECTED : code, message);
        }
        if (raw.status() < 200 || raw.status() >= 300) {
            throw new BidToolException(502, ERROR,
                    "HR 桥接服务异常（HTTP " + raw.status() + "）：" + errorMessage(raw.body(), snippet(raw.body())));
        }
        JsonNode root;
        try {
            root = json.readTree(raw.body());
        } catch (IOException e) {
            throw new BidToolException(502, ERROR, "HR 桥接响应不是合法 JSON：" + snippet(raw.body()));
        }
        if (root == null || !root.isObject()) {
            throw new BidToolException(502, ERROR, "HR 桥接响应不是 JSON 对象");
        }
        Map<String, Object> map = json.convertValue(root, new TypeReference<Map<String, Object>>() { });
        return map == null ? Map.of() : map;
    }

    private String write(Object body) {
        try {
            return json.writeValueAsString(body == null ? Map.of() : body);
        } catch (IOException e) {
            throw new BidToolException(500, ERROR, "HR 桥接请求序列化失败");
        }
    }

    private JsonNode errorNode(String body) {
        try {
            JsonNode root = json.readTree(body);
            if (root != null && root.path("error").isObject()) {
                return root.path("error");
            }
        } catch (IOException ignored) {
            // 非 JSON 错误体按原文截断
        }
        return json.createObjectNode();
    }

    private String errorMessage(String body, String fallback) {
        JsonNode error = errorNode(body);
        String message = error.path("message").asText("");
        return message.isBlank() ? fallback : message;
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
        Raw post(String url, String token, String body);
    }

    private static Transport httpTransport(HrBridgeProperties props) {
        HttpClient http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(Math.min(5, props.timeoutSeconds())))
                .build();
        Duration timeout = Duration.ofSeconds(props.timeoutSeconds());
        return (url, token, body) -> {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(timeout)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .header("Authorization", "Bearer " + token)
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            try {
                HttpResponse<String> response = http.send(request,
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                return new Raw(response.statusCode(), response.body());
            } catch (HttpTimeoutException e) {
                throw new BidToolException(504, TIMEOUT,
                        "HR 桥接请求超时（" + props.timeoutSeconds() + "s），请缩小范围或减少 top/pool 后重试");
            } catch (IOException e) {
                throw new BidToolException(503, UNAVAILABLE, "HR 桥接服务不可达：" + snippet(e.getMessage()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new BidToolException(502, ERROR, "HR 桥接请求被中断");
            }
        };
    }

    static Map<String, Object> body(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            if (keyValues[i + 1] != null) {
                map.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
            }
        }
        return map;
    }
}
