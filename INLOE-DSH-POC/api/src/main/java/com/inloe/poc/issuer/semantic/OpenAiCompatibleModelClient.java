package com.inloe.poc.issuer.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * OpenAI 兼容 chat completions 调用（JDK HttpClient，无新依赖）。
 * 端点/模型/密钥全部来自环境变量（见 SemanticJudgeConfig.fromEnv），
 * 代码中不写死端点地址与密钥；密钥仅在发请求时按 apiKeyRef
 * （{@code env:变量名}）从环境读取，不落配置对象、不打日志。
 */
public final class OpenAiCompatibleModelClient implements SemanticModelClient {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Duration TIMEOUT = Duration.ofSeconds(120);

    private final SemanticJudgeConfig config;
    private final HttpClient http;

    public OpenAiCompatibleModelClient(SemanticJudgeConfig config) {
        this.config = config;
        this.http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(15)).build();
    }

    @Override
    public String complete(String prompt) throws Exception {
        return completeWithUsage(prompt).content();
    }

    @Override
    public Completion completeWithUsage(String prompt) throws Exception {
        String apiKey = resolveApiKey(config.apiKeyRef()); // 可空：自建端点无密钥
        ObjectNode body = MAPPER.createObjectNode();
        body.put("model", config.model());
        body.put("temperature", 0);
        ArrayNode messages = body.putArray("messages");
        messages.addObject().put("role", "user").put("content", prompt);

        String base = config.baseUrl().replaceAll("/+$", "");
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(base + "/chat/completions"))
                .timeout(TIMEOUT)
                .header("Content-Type", "application/json");
        if (apiKey != null && !apiKey.isBlank()) {
            builder.header("Authorization", "Bearer " + apiKey);
        }
        HttpRequest request = builder
                .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body)))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() / 100 != 2) {
            // 只报状态码，不回显响应体（防密钥/敏感信息进日志与结果）
            throw new IllegalStateException("模型端点返回 HTTP " + response.statusCode());
        }
        JsonNode root = MAPPER.readTree(response.body());
        JsonNode content = root.path("choices").path(0).path("message").path("content");
        if (!content.isTextual()) {
            throw new IllegalStateException("模型响应缺少 choices[0].message.content");
        }
        JsonNode usage = root.path("usage");
        return new Completion(content.asText(),
                usage.path("prompt_tokens").isNumber() ? usage.path("prompt_tokens").asInt() : null,
                usage.path("completion_tokens").isNumber()
                        ? usage.path("completion_tokens").asInt() : null,
                usage.path("total_tokens").isNumber() ? usage.path("total_tokens").asInt() : null);
    }

    /** apiKeyRef 只接受 env:变量名 形式，拒绝明文密钥进配置。 */
    static String resolveApiKey(String apiKeyRef) {
        if (apiKeyRef == null || !apiKeyRef.startsWith("env:")) {
            return null;
        }
        return System.getenv(apiKeyRef.substring("env:".length()).trim());
    }
}
