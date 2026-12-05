package com.inloe.poc.web;

import java.time.LocalDate;
import java.util.List;

/** 控制器解析后的列表过滤条件；租户与创建人范围在 TaskService 中按登录主体补齐。 */
record TaskListRequest(
        String projectId,
        List<String> states,
        LocalDate from,
        LocalDate to,
        String taskIdPrefix,
        int page,
        int size) {
}
