package com.inloe.poc.hr;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** 主机侧 HR 只读桥接服务参数：EvoOntology 语义层 + hr-talent + hr-db-reader。 */
@ConfigurationProperties(prefix = "inloe.hr-bridge")
public record HrBridgeProperties(String url, String token, Integer timeoutSeconds) {

    public HrBridgeProperties {
        url = url == null ? "" : url.trim();
        token = token == null ? "" : token.trim();
        timeoutSeconds = timeoutSeconds == null || timeoutSeconds <= 0 ? 55 : timeoutSeconds;
    }

    public boolean configured() {
        return !url.isEmpty() && !token.isEmpty();
    }
}
