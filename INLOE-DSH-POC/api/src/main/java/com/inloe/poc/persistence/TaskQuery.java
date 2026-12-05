package com.inloe.poc.persistence;

import java.time.LocalDate;
import java.util.List;

/**
 * 任务列表查询条件：tenantId 与 createdBy 由服务层按登录主体填充，控制器只能提交过滤条件。
 */
public record TaskQuery(
        String tenantId,
        String projectId,
        String createdBy,
        List<String> states,
        LocalDate from,
        LocalDate to,
        String taskIdPrefix,
        int page,
        int size) {

    public int offset() {
        return (page - 1) * size;
    }
}
