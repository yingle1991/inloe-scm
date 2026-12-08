package com.inloe.poc.org;

import java.util.Set;

/**
 * 数据可见范围：all=true 表示管理员可看整个租户；否则只允许 orgIds 内的组织数据。
 */
public record OrgScope(String tenantId, boolean all, Set<String> orgIds) {

    public static OrgScope allOf(String tenantId) {
        return new OrgScope(tenantId, true, Set.of());
    }

    public boolean canSee(String orgId) {
        if (all) {
            return true;
        }
        return orgId != null && !orgId.isBlank() && orgIds.contains(orgId);
    }

    /** null 表示不加组织过滤；空集合表示范围内没有任何组织。 */
    public Set<String> filter() {
        return all ? null : Set.copyOf(orgIds);
    }
}
