package com.inloe.poc.bid.tools;

/**
 * 工具执行上下文：由内部令牌解出，租户/项目隔离以此为准，不信任请求体中的同名字段。
 */
public record BidToolContext(String tenantId, String projectId, String taskId, String role) {
}
