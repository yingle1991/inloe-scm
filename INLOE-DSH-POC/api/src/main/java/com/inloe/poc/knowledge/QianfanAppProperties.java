package com.inloe.poc.knowledge;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 千帆应用对话（数据库问答下钻）参数。
 * appId / apiKey 只从环境变量或 Secret 注入，不入库、不写日志；baseUrl 复用千帆 OpenAPI 网关地址。
 */
@ConfigurationProperties(prefix = "inloe.qianfan-app")
public record QianfanAppProperties(
        String appId,
        String apiKey,
        Integer timeoutSeconds) {

    public QianfanAppProperties {
        appId = trim(appId);
        apiKey = trim(apiKey);
        timeoutSeconds = timeoutSeconds == null || timeoutSeconds <= 0 ? 45 : timeoutSeconds;
    }

    public boolean configured() {
        return !appId.isEmpty() && !apiKey.isEmpty();
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }
}
