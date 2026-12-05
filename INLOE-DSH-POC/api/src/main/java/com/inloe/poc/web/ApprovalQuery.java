package com.inloe.poc.web;

/**
 * 审批待办查询（已按登录主体收敛范围，直接转发网关）。
 */
record ApprovalQuery(
        String tenantId,
        String projectId,
        String cursor,
        int limit,
        String excludeCreator) {
}
