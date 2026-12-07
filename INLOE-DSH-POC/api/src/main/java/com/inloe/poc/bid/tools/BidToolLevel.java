package com.inloe.poc.bid.tools;

import java.util.List;
import java.util.Map;

/** 工具分级：决定调用所需的最小角色。 */
public enum BidToolLevel {

    T1("只读查询", "viewer"),
    T2("本地写入", "analyst"),
    T3("解析与检测", "analyst"),
    T4("导出产物", "admin");

    private static final List<String> ROLE_ORDER = List.of("viewer", "analyst", "admin");

    private final String label;
    private final String minRole;

    BidToolLevel(String label, String minRole) {
        this.label = label;
        this.minRole = minRole;
    }

    public String label() {
        return label;
    }

    public String minRole() {
        return minRole;
    }

    public boolean allows(String role) {
        int actual = ROLE_ORDER.indexOf(role == null ? "" : role);
        int required = ROLE_ORDER.indexOf(minRole);
        return actual >= required && actual >= 0;
    }

    public Map<String, Object> toMap() {
        return Map.of("name", name(), "label", label, "minRole", minRole);
    }
}
