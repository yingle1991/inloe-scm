package com.inloe.poc.web;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.notice.NoticeMcpCallGuard;
import com.inloe.poc.notice.NoticeMcpProperties;
import com.inloe.poc.notice.NoticeMcpService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 公开公示资讯只读 MCP（Streamable HTTP，无状态单端点 /mcp）。
 * 认证：Authorization: Bearer <INLOE_NOTICE_MCP_TOKEN>，由本控制器独立校验，不复用浏览器会话。
 */
@RestController
@RequestMapping("/mcp")
public class NoticeMcpController {

    static final String SERVER_NAME = "inloe-notice";
    static final String SERVER_VERSION = "1.0.0";
    static final String PROTOCOL_DEFAULT = "2025-06-18";
    static final int MAX_BODY_BYTES = 1024 * 1024;
    private static final Logger log = LoggerFactory.getLogger(NoticeMcpController.class);

    private final NoticeMcpService service;
    private final NoticeMcpProperties props;
    private final ObjectMapper json;
    private final NoticeMcpCallGuard callGuard = new NoticeMcpCallGuard(4, 30_000L, 60_000L);

    public NoticeMcpController(NoticeMcpService service, NoticeMcpProperties props, ObjectMapper json) {
        this.service = service;
        this.props = props;
        this.json = json;
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "ok");
        body.put("service", SERVER_NAME);
        body.put("transport", "streamable-http");
        body.put("configured", props.configured());
        body.put("tools", NoticeMcpService.TOOL_NAMES);
        return body;
    }

    @GetMapping
    public ResponseEntity<Map<String, Object>> methodNotAllowed() {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .header(HttpHeaders.ALLOW, "POST")
                .body(Map.of("error", Map.of("code", "METHOD_NOT_ALLOWED",
                        "message", "MCP 端点仅支持 POST（Streamable HTTP）")));
    }

    @PostMapping(consumes = MediaType.ALL_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> rpc(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestBody(required = false) String body) {
        if (!props.configured()) {
            return httpError(HttpStatus.SERVICE_UNAVAILABLE, "NOTICE_MCP_UNCONFIGURED",
                    "资讯 MCP 未配置令牌（INLOE_NOTICE_MCP_TOKEN）");
        }
        String token = bearerToken(authorization);
        if (token == null || !constantTimeEquals(token, props.token())) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .header(HttpHeaders.WWW_AUTHENTICATE, "Bearer realm=\"" + SERVER_NAME + "\"")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("error", Map.of("code", "NOTICE_MCP_UNAUTHORIZED",
                            "message", "缺少或无效的 Bearer 令牌")));
        }
        if (body == null || body.isBlank()) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(rpcError(null, -32700, "Parse error: 请求体为空"));
        }
        if (body.getBytes(StandardCharsets.UTF_8).length > MAX_BODY_BYTES) {
            return httpError(HttpStatus.PAYLOAD_TOO_LARGE, "REQUEST_TOO_LARGE",
                    "MCP 请求体不能超过 1 MiB");
        }
        JsonNode message;
        try {
            message = json.readTree(body);
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(rpcError(null, -32700, "Parse error: 请求体不是合法 JSON"));
        }
        if (message == null || !message.isObject()) {
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                    .body(rpcError(null, -32600, "Invalid Request: 仅支持单条 JSON-RPC 对象"));
        }
        JsonNode idNode = message.get("id");
        boolean hasId = idNode != null && !idNode.isNull();
        JsonNode methodNode = message.get("method");
        if (methodNode == null || !methodNode.isTextual()) {
            if (!hasId) {
                return ResponseEntity.accepted().build();
            }
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                    .body(rpcError(idNode, -32600, "Invalid Request: 缺少 method"));
        }
        String method = methodNode.asText();
        if (method.startsWith("notifications/")) {
            return ResponseEntity.accepted().build();
        }
        if (!hasId) {
            return ResponseEntity.accepted().build();
        }
        JsonNode params = message.get("params");

        switch (method) {
            case "initialize":
                return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                        .body(rpcOk(idNode, initializeResult(params)));
            case "ping":
                return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                        .body(rpcOk(idNode, Map.of()));
            case "tools/list":
                return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                        .body(rpcOk(idNode, Map.of("tools", service.tools())));
            case "tools/call":
                return toolsCall(idNode, params);
            default:
                return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                        .body(rpcError(idNode, -32601, "Method not found: " + method));
        }
    }

    private ResponseEntity<?> toolsCall(JsonNode idNode, JsonNode params) {
        if (params == null || !params.isObject()) {
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                    .body(rpcError(idNode, -32602, "Invalid params: params 必须是对象"));
        }
        JsonNode nameNode = params.get("name");
        if (nameNode == null || !nameNode.isTextual() || nameNode.asText().isBlank()) {
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                    .body(rpcError(idNode, -32602, "Invalid params: 缺少 params.name"));
        }
        String toolName = nameNode.asText().trim();
        if (!NoticeMcpService.TOOL_NAMES.contains(toolName)) {
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                    .body(rpcError(idNode, -32602, "Unknown tool: " + toolName));
        }
        JsonNode argsNode = params.get("arguments");
        Map<String, Object> arguments;
        if (argsNode == null || argsNode.isNull()) {
            arguments = Map.of();
        } else if (!argsNode.isObject()) {
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                    .body(rpcError(idNode, -32602, "Invalid params: arguments 必须是对象"));
        } else {
            try {
                arguments = json.convertValue(argsNode,
                        new TypeReference<LinkedHashMap<String, Object>>() { });
            } catch (IllegalArgumentException e) {
                return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                        .body(rpcError(idNode, -32602, "Invalid params: arguments 无法解析"));
            }
        }

        String argumentsJson;
        try {
            argumentsJson = json.writeValueAsString(arguments);
        } catch (Exception e) {
            argumentsJson = arguments.toString();
        }
        NoticeMcpCallGuard.Decision guardDecision = callGuard.check(toolName, argumentsJson);
        if (!guardDecision.allowed()) {
            log.warn("公开公示资讯 MCP 重复调用已熔断: tool={} repeated={} retryAfterSeconds={}",
                    toolName, guardDecision.repeatedCount(), guardDecision.retryAfterSeconds());
            Map<String, Object> blocked = new LinkedHashMap<>();
            blocked.put("status", "error");
            blocked.put("code", "REPEATED_CALL_BLOCKED");
            blocked.put("same_arguments_repeated", guardDecision.repeatedCount());
            blocked.put("retry_after_seconds", guardDecision.retryAfterSeconds());
            blocked.put("message", "相同参数的 " + toolName + " 已在短时间内重复调用 "
                    + guardDecision.repeatedCount() + " 次，服务端已熔断本次请求。"
                    + "请立即停止调用任何工具，不要再次调用 " + toolName
                    + "；直接向用户说明公开公示资讯库中暂无相关资讯（或基于已返回的结果），然后结束回答。");
            return toolResponse(idNode, blocked, true);
        }

        Map<String, Object> payload;
        boolean isError = false;
        try {
            payload = switch (toolName) {
                case NoticeMcpService.TOOL_SEARCH -> service.search(arguments);
                case NoticeMcpService.TOOL_GET -> service.getArticle(arguments);
                case NoticeMcpService.TOOL_TAGS -> service.listTags(arguments);
                default -> throw new IllegalStateException("unreachable");
            };
        } catch (NoticeMcpService.NoticeMcpException e) {
            isError = true;
            payload = toolError(e.code(), e.getMessage());
        } catch (RuntimeException e) {
            log.warn("公开公示资讯 MCP 工具 {} 执行异常: {}", toolName, e.getMessage());
            isError = true;
            payload = toolError("INTERNAL_ERROR", "工具执行失败");
        }
        return toolResponse(idNode, payload, isError);
    }

    private ResponseEntity<?> toolResponse(JsonNode idNode, Map<String, Object> payload, boolean isError) {
        String text;
        try {
            text = json.writeValueAsString(payload);
        } catch (Exception e) {
            isError = true;
            text = "{\"status\":\"error\",\"code\":\"SERIALIZATION_ERROR\",\"message\":\"结果序列化失败\"}";
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("content", List.of(Map.of("type", "text", "text", text)));
        result.put("isError", isError);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                .body(rpcOk(idNode, result));
    }

    private static Map<String, Object> initializeResult(JsonNode params) {
        String requested = params != null && params.path("protocolVersion").isTextual()
                ? params.path("protocolVersion").asText("").trim() : "";
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("protocolVersion", requested.isEmpty() ? PROTOCOL_DEFAULT : requested);
        result.put("capabilities", Map.of("tools", Map.of("listChanged", false)));
        result.put("serverInfo", Map.of("name", SERVER_NAME, "version", SERVER_VERSION));
        result.put("instructions", NoticeMcpService.INSTRUCTIONS);
        return result;
    }

    private static Map<String, Object> toolError(String code, String message) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("status", "error");
        error.put("code", code);
        error.put("message", message == null ? "工具执行失败" : message);
        return error;
    }

    private static Map<String, Object> rpcOk(JsonNode idNode, Object result) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("jsonrpc", "2.0");
        body.put("id", idNode == null || idNode.isNull() ? null : idNode);
        body.put("result", result);
        return body;
    }

    private static Map<String, Object> rpcError(JsonNode idNode, int code, String message) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put("message", message);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("jsonrpc", "2.0");
        body.put("id", idNode == null || idNode.isNull() ? null : idNode);
        body.put("error", error);
        return body;
    }

    private static ResponseEntity<Map<String, Object>> httpError(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("error", Map.of("code", code, "message", message)));
    }

    private static String bearerToken(String authorization) {
        if (authorization == null || authorization.length() <= 7
                || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return null;
        }
        String token = authorization.substring(7).trim();
        return token.isEmpty() ? null : token;
    }

    private static boolean constantTimeEquals(String provided, String expected) {
        return MessageDigest.isEqual(provided.getBytes(StandardCharsets.UTF_8),
                expected.getBytes(StandardCharsets.UTF_8));
    }
}
