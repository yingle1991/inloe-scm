package com.inloe.poc.data;

/** 单个租户的招采数仓访问凭证；token 只在内存中解密后短暂使用。 */
public record DataCredential(
        String tenantId,
        String companyName,
        String companyCode,
        String token,
        String baseUrl,
        boolean enabled) {
}
