package com.inloe.poc.data;

import java.util.Optional;

/** 按租户解析数仓凭证；找不到时由调用方回退到全局配置。 */
@FunctionalInterface
public interface DataCredentialResolver {

    Optional<DataCredential> find(String tenantId);
}
