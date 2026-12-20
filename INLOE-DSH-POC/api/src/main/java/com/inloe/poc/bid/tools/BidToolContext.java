package com.inloe.poc.bid.tools;

import java.util.List;

/**
 * 工具执行上下文：由内部令牌解出，租户/组织/项目隔离以此为准，不信任请求体中的同名字段。
 * kbScopeIds 非空表示任务绑定指定知识库（仅允许访问这些知识库）。
 */
public record BidToolContext(String tenantId, String orgId, String projectId, String taskId, String role,
        List<String> kbScopeIds, String userId) {

    public BidToolContext {
        kbScopeIds = kbScopeIds == null ? List.of() : List.copyOf(kbScopeIds);
    }

    public BidToolContext(String tenantId, String orgId, String projectId, String taskId, String role,
            List<String> kbScopeIds) {
        this(tenantId, orgId, projectId, taskId, role, kbScopeIds, null);
    }

    public BidToolContext(String tenantId, String orgId, String projectId, String taskId, String role) {
        this(tenantId, orgId, projectId, taskId, role, List.of(), null);
    }

    public BidToolContext(String tenantId, String projectId, String taskId, String role) {
        this(tenantId, null, projectId, taskId, role, List.of(), null);
    }
}
