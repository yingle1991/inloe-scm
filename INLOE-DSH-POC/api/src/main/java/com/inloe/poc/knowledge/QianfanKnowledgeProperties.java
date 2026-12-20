package com.inloe.poc.knowledge;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 千帆知识库 OpenAPI 连接参数。
 * AK/SK 只从环境变量或 Secret 注入，不入库、不写日志；baseUrl 指向千帆平台 OpenAPI 网关。
 */
@ConfigurationProperties(prefix = "inloe.qianfan-kb")
public record QianfanKnowledgeProperties(
        String baseUrl,
        String accessKey,
        String secretKey,
        String projectId,
        String rerankModelName,
        List<String> knowledgebaseIds,
        Integer timeoutSeconds) {

    public QianfanKnowledgeProperties {
        baseUrl = normalizeUrl(baseUrl);
        accessKey = trim(accessKey);
        secretKey = trim(secretKey);
        projectId = trim(projectId);
        rerankModelName = trim(rerankModelName);
        knowledgebaseIds = knowledgebaseIds == null
                ? List.of()
                : knowledgebaseIds.stream()
                        .filter(item -> item != null)
                        .map(String::trim)
                        .filter(item -> !item.isEmpty())
                        .distinct()
                        .toList();
        timeoutSeconds = timeoutSeconds == null || timeoutSeconds <= 0 ? 20 : timeoutSeconds;
    }

    public boolean transportConfigured() {
        return !baseUrl.isEmpty() && !accessKey.isEmpty() && !secretKey.isEmpty();
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    private static String normalizeUrl(String value) {
        String url = trim(value);
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return url;
    }
}
