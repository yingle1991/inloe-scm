package com.inloe.poc.storage;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;

/**
 * S3 兼容对象存储配置（W2-D2 PoC）。密钥只从环境变量注入，不落库、不入仓库。
 */
@ConfigurationProperties(prefix = "inloe.object-storage")
public record ObjectStorageProperties(
        boolean enabled,
        String endpoint,
        // 浏览器/外部直传使用的地址；为空时与 endpoint 相同。容器内 endpoint 用服务名，
        // 预签名 URL 必须换成外部可达地址，否则浏览器无法访问。
        String publicEndpoint,
        String region,
        String bucket,
        String accessKey,
        String secretKey,
        boolean pathStyle,
        int presignTtlSeconds,
        long maxObjectBytes) {

    public ObjectStorageProperties {
        if (!StringUtils.hasText(endpoint)) {
            endpoint = "http://127.0.0.1:9000";
        }
        if (!StringUtils.hasText(region)) {
            region = "us-east-1";
        }
        if (!StringUtils.hasText(bucket)) {
            bucket = "inloe-staging";
        }
        if (presignTtlSeconds <= 0) {
            presignTtlSeconds = 600;
        }
        if (maxObjectBytes <= 0) {
            maxObjectBytes = 100L * 1024 * 1024;
        }
    }

    public void requireCredentials() {
        if (!StringUtils.hasText(accessKey) || !StringUtils.hasText(secretKey)) {
            throw new IllegalStateException(
                    "对象存储已启用但缺少凭据：请设置 INLOE_OBJECT_STORAGE_ACCESS_KEY / INLOE_OBJECT_STORAGE_SECRET_KEY");
        }
    }
}
