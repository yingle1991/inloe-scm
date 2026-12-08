package com.inloe.poc.data;

import java.util.Optional;

/** 按组织优先、租户次之解析数仓凭证；都没有时由调用方回退到全局配置。 */
@FunctionalInterface
public interface DataCredentialResolver {

    Optional<DataCredential> find(String tenantId);

    default Optional<DataCredential> findOrg(String orgId) {
        return Optional.empty();
    }
}
