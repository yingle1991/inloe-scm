package com.inloe.poc.persistence;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

/**
 * 任务列表查询条件：tenantId 与 orgIds 由服务层按登录主体填充，控制器只能提交过滤条件。
 * orgIds 为 null 表示管理员不加组织过滤；空集合表示范围内无组织，应返回空页。
 */
public record TaskQuery(
        String tenantId,
        String projectId,
        String createdBy,
        Set<String> orgIds,
        List<String> states,
        LocalDate from,
        LocalDate to,
        String taskIdPrefix,
        int page,
        int size) {

    public TaskQuery(String tenantId, String projectId, String createdBy, List<String> states,
            LocalDate from, LocalDate to, String taskIdPrefix, int page, int size) {
        this(tenantId, projectId, createdBy, null, states, from, to, taskIdPrefix, page, size);
    }

    public int offset() {
        return (page - 1) * size;
    }
}
