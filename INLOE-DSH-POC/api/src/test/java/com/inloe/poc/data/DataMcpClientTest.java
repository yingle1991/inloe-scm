package com.inloe.poc.data;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.bid.tools.BidToolException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class DataMcpClientTest {

    private final ObjectMapper json = new ObjectMapper();

    private DataMcpClient client(String url, String token, DataMcpClient.Transport transport) {
        return new DataMcpClient(new DataMcpProperties(url, token, 5, null), json, transport);
    }

    private DataMcpClient client(String url, String token, DataCredentialResolver resolver,
            DataMcpClient.Transport transport) {
        return new DataMcpClient(new DataMcpProperties(url, token, 5, null), json, resolver, transport);
    }

    private static String rpcOk(String payloadText) {
        try {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("content", java.util.List.of(Map.of("type", "text", "text", payloadText)));
            result.put("isError", false);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("jsonrpc", "2.0");
            body.put("id", 1);
            body.put("result", result);
            return new ObjectMapper().writeValueAsString(body);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void rejectsWhenChannelNotConfigured() {
        DataMcpClient client = client("", "", (url, token, body) -> {
            throw new AssertionError("不应发起请求");
        });

        assertThatThrownBy(() -> client.callTool("supplier_search", Map.of("keyword", "盾石")))
                .isInstanceOf(BidToolException.class)
                .satisfies(e -> {
                    BidToolException ex = (BidToolException) e;
                    assertThat(ex.code()).isEqualTo(DataMcpClient.UNAVAILABLE);
                    assertThat(ex.status()).isEqualTo(503);
                });
    }

    @Test
    void sendsToolsCallAndReturnsPayload() {
        AtomicReference<String> sent = new AtomicReference<>();
        DataMcpClient client = client("http://gw/mcp", "tok",
                (url, token, body) -> {
                    assertThat(url).isEqualTo("http://gw/mcp");
                    assertThat(token).isEqualTo("tok");
                    sent.set(body);
                    return new DataMcpClient.Raw(200, rpcOk(
                            "{\"meta\":{\"data_as_of\":\"2026-12-01\",\"mask_level\":\"L2\",\"trace_id\":\"tr_1\"},"
                                    + "\"columns\":[\"name\"],\"rows\":[[\"盾石\"]]}"));
                });

        Map<String, Object> result = client.callTool("supplier_search", Map.of("keyword", "盾石", "limit", 5));

        assertThat(sent.get()).contains("\"method\":\"tools/call\"")
                .contains("\"name\":\"supplier_search\"")
                .contains("\"keyword\":\"盾石\"");
        assertThat(result).containsKey("meta");
        assertThat(result.get("rows")).asList().hasSize(1);
        assertThat(((Map<?, ?>) result.get("meta")).get("trace_id")).isEqualTo("tr_1");
    }

    @Test
    void mapsUnauthorizedAndQuota() {
        BidToolException unauthorized = (BidToolException) catchToolException(
                client("http://gw/mcp", "tok", (u, t, b) -> new DataMcpClient.Raw(401, "{}")));
        assertThat(unauthorized.code()).isEqualTo(DataMcpClient.UNAUTHORIZED);
        assertThat(unauthorized.status()).isEqualTo(401);

        BidToolException quota = (BidToolException) catchToolException(
                client("http://gw/mcp", "tok", (u, t, b) -> new DataMcpClient.Raw(429, "{}")));
        assertThat(quota.code()).isEqualTo(DataMcpClient.QUOTA_EXCEEDED);
        assertThat(quota.status()).isEqualTo(429);
    }

    @Test
    void mapsGatewayRejectionAndRpcError() {
        String rejectedBody;
        try {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("content", java.util.List.of(Map.of("text", "limit 超出范围 1..200")));
            result.put("isError", true);
            rejectedBody = json.writeValueAsString(Map.of("jsonrpc", "2.0", "id", 1, "result", result));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        BidToolException rejected = (BidToolException) catchToolException(
                client("http://gw/mcp", "tok", (u, t, b) -> new DataMcpClient.Raw(200, rejectedBody)));
        assertThat(rejected.code()).isEqualTo(DataMcpClient.REJECTED);
        assertThat(rejected.getMessage()).contains("limit 超出范围");

        String rpcError = "{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":-32602,\"message\":\"bad args\"}}";
        BidToolException failed = (BidToolException) catchToolException(
                client("http://gw/mcp", "tok", (u, t, b) -> new DataMcpClient.Raw(200, rpcError)));
        assertThat(failed.code()).isEqualTo(DataMcpClient.ERROR);
    }

    @Test
    void mapsTransportFailureAndHttp5xx() {
        BidToolException down = (BidToolException) catchToolException(client("http://gw/mcp", "tok",
                (u, t, b) -> {
                    throw new BidToolException(504, DataMcpClient.TIMEOUT, "超时");
                }));
        assertThat(down.code()).isEqualTo(DataMcpClient.TIMEOUT);

        BidToolException serverError = (BidToolException) catchToolException(
                client("http://gw/mcp", "tok", (u, t, b) -> new DataMcpClient.Raw(502, "bad gateway")));
        assertThat(serverError.code()).isEqualTo(DataMcpClient.ERROR);
        assertThat(serverError.status()).isEqualTo(502);
    }

    @Test
    void usesTenantCredentialAndNeverLeaksGlobalTokenWhenTenantHasNoToken() {
        AtomicReference<String> seenToken = new AtomicReference<>();
        AtomicReference<String> seenUrl = new AtomicReference<>();
        DataCredentialResolver resolver = tenant -> tenant.equals("tenant_b")
                ? java.util.Optional.of(new DataCredential("tenant_b", "乙公司", null, "tok-b",
                        "http://zc-b/mcp", true))
                : tenant.equals("tenant_blank")
                        ? java.util.Optional.of(new DataCredential("tenant_blank", "丙公司", null, "",
                                null, true))
                        : java.util.Optional.empty();
        DataMcpClient client = client("http://gw/mcp", "tok-global", resolver, (url, token, body) -> {
            seenUrl.set(url);
            seenToken.set(token);
            return new DataMcpClient.Raw(200, rpcOk("{\"meta\":{},\"rows\":[]}"));
        });

        client.callTool("tenant_b", "supplier_search", Map.of());
        assertThat(seenUrl.get()).isEqualTo("http://zc-b/mcp");
        assertThat(seenToken.get()).isEqualTo("tok-b");

        // 未配置行的租户沿用全局令牌（POC 默认租户）
        client.callTool("tenant_a", "supplier_search", Map.of());
        assertThat(seenUrl.get()).isEqualTo("http://gw/mcp");
        assertThat(seenToken.get()).isEqualTo("tok-global");

        // 有配置但令牌为空时不得回退全局令牌，避免串用其他企业权限
        assertThatThrownBy(() -> client.callTool("tenant_blank", "supplier_search", Map.of()))
                .isInstanceOf(BidToolException.class)
                .satisfies(e -> assertThat(((BidToolException) e).code())
                        .isEqualTo(DataMcpClient.UNAVAILABLE));
        assertThat(seenToken.get()).isEqualTo("tok-global");
    }

    @Test
    void rejectsDisabledTenantWithoutCallingGateway() {
        DataCredentialResolver resolver = tenant -> java.util.Optional.of(
                new DataCredential(tenant, "丁公司", null, "tok-d", null, false));
        DataMcpClient client = client("http://gw/mcp", "tok-global", resolver, (u, t, b) -> {
            throw new AssertionError("停用租户不应发起请求");
        });

        assertThatThrownBy(() -> client.callTool("tenant_d", "supplier_search", Map.of()))
                .isInstanceOf(BidToolException.class)
                .satisfies(e -> {
                    BidToolException ex = (BidToolException) e;
                    assertThat(ex.code()).isEqualTo(DataMcpClient.FORBIDDEN);
                    assertThat(ex.status()).isEqualTo(403);
                });
    }

    private static Throwable catchToolException(DataMcpClient client) {
        try {
            client.callTool("deal_query", Map.of());
            throw new AssertionError("应当抛出异常");
        } catch (BidToolException e) {
            return e;
        }
    }
}
