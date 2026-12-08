package com.inloe.poc.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ModelProviderTesterTest {

    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void fallsBackToChatWhenModelsEndpointMissing() throws IOException {
        start(exchange -> {
            if (exchange.getRequestURI().getPath().endsWith("/models")) {
                send(exchange, 404, "{\"error\":\"not found\"}");
            } else {
                send(exchange, 200, "{\"id\":\"chatcmpl-1\",\"choices\":[]}");
            }
        });

        Map<String, Object> result = new ModelProviderTester(null)
                .test("tenant_001", request("qwen38-27b"));

        assertEquals(true, result.get("ok"));
        assertEquals(1, result.get("modelCount"));
        assertTrue(String.valueOf(result.get("note")).contains("/chat/completions"));
        assertEquals(java.util.List.of("qwen38-27b"), result.get("models"));
    }

    @Test
    void invalidKeyReportedFromModelsEndpoint() throws IOException {
        start(exchange -> send(exchange, 401, "{\"error\":\"unauthorized\"}"));

        ModelProviderException e = assertThrows(ModelProviderException.class,
                () -> new ModelProviderTester(null).test("tenant_001", request("qwen38-27b")));

        assertEquals("MODEL_TEST_FAILED", e.code());
        assertTrue(e.getMessage().contains("401"));
    }

    @Test
    void invalidKeyReportedFromChatFallback() throws IOException {
        start(exchange -> {
            if (exchange.getRequestURI().getPath().endsWith("/models")) {
                send(exchange, 404, "{\"error\":\"not found\"}");
            } else {
                send(exchange, 403, "{\"error\":\"forbidden\"}");
            }
        });

        ModelProviderException e = assertThrows(ModelProviderException.class,
                () -> new ModelProviderTester(null).test("tenant_001", request("qwen38-27b")));

        assertEquals("MODEL_TEST_FAILED", e.code());
        assertTrue(e.getMessage().contains("403"));
    }

    private ModelProviderDtos.TestRequest request(String model) {
        return new ModelProviderDtos.TestRequest(null,
                "http://127.0.0.1:" + server.getAddress().getPort() + "/apis/v1", "sk-test", model);
    }

    private void start(Handler handler) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> handler.handle(exchange));
        server.start();
    }

    private static void send(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    @FunctionalInterface
    private interface Handler {
        void handle(HttpExchange exchange) throws IOException;
    }
}
