package com.inloe.poc.org;

import java.time.LocalDateTime;

/** 组织节点：path 为物化路径（/org_a/org_b/），子树查询按前缀匹配。 */
public record Org(
        String orgId,
        String tenantId,
        String parentId,
        String code,
        String name,
        String path,
        int depth,
        int sortNo,
        String status,
        LocalDateTime createdAt) {

    public boolean active() {
        return "ACTIVE".equalsIgnoreCase(status);
    }
}
