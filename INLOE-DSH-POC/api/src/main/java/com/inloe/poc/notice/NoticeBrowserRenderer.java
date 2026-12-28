package com.inloe.poc.notice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 浏览器渲染兜底客户端：后端 HTTP/TLS 被拦截或页面为空时，调用宿主机 Playwright 渲染服务
 * （tools/notice-browser-renderer/renderer.py）拿渲染后的 HTML。未配置地址时保持纯 HTTP 行为。
 */
public class NoticeBrowserRenderer {

    private static final Logger log = LoggerFactory.getLogger(NoticeBrowserRenderer.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    private final String endpoint;
    private final String token;
    private final int timeoutSeconds;
    private final HttpClient http;

    public NoticeBrowserRenderer(NoticeSiteProperties props) {
        String raw = props.browserRendererUrl() == null ? "" : props.browserRendererUrl().trim();
        if (raw.isEmpty()) {
            this.endpoint = "";
        } else {
            String base = raw.endsWith("/") ? raw.substring(0, raw.length() - 1) : raw;
            this.endpoint = base.endsWith("/render") ? base : base + "/render";
        }
        this.token = props.browserRendererToken() == null ? "" : props.browserRendererToken().trim();
        this.timeoutSeconds = Math.max(5, props.browserTimeoutSeconds());
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    public boolean isEnabled() {
        return !endpoint.isEmpty();
    }

    public record Rendered(String finalUrl, String html, int status, boolean challengePassed) {
    }

    public Rendered render(String url) {
        if (!isEnabled()) {
            throw new IllegalStateException("浏览器渲染服务未配置");
        }
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("渲染地址为空");
        }
        try {
            String payload = JSON.writeValueAsString(java.util.Map.of(
                    "url", url,
                    "timeoutMs", timeoutSeconds * 1000,
                    "waitMs", Math.min(timeoutSeconds * 1000, 8000)));
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(endpoint))
                    .timeout(Duration.ofSeconds(timeoutSeconds + 30L))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8));
            if (!token.isEmpty()) {
                builder.header("X-Render-Token", token);
            }
            HttpResponse<byte[]> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
            String body = new String(response.body(), StandardCharsets.UTF_8);
            if (response.statusCode() != 200) {
                throw new IOException("渲染服务 HTTP " + response.statusCode() + ": " + truncate(body, 200));
            }
            JsonNode root = JSON.readTree(body);
            if (root.has("error") && !root.path("error").asText("").isBlank()) {
                throw new IOException(root.path("error").asText());
            }
            int status = root.path("status").asInt(0);
            String html = root.path("html").asText("");
            if (status >= 400 || status == 0) {
                throw new IOException("页面仍返回 HTTP " + status);
            }
            if (html.isBlank()) {
                throw new IOException("渲染结果为空");
            }
            String finalUrl = root.path("finalUrl").asText(url);
            boolean challengePassed = root.path("challengePassed").asBoolean(false);
            log.info("浏览器渲染成功 url={} status={} final={} bytes={} challengePassed={}",
                    url, status, finalUrl, html.length(), challengePassed);
            return new Rendered(finalUrl.isBlank() ? url : finalUrl, html, status, challengePassed);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("浏览器渲染被中断: " + url, e);
        } catch (Exception e) {
            String message = e.getMessage() == null || e.getMessage().isBlank()
                    ? e.getClass().getSimpleName() : e.getMessage();
            throw new IllegalStateException("浏览器渲染失败: " + message, e);
        }
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return "";
        }
        String oneLine = text.replaceAll("\\s+", " ").trim();
        return oneLine.length() <= max ? oneLine : oneLine.substring(0, max);
    }
}
