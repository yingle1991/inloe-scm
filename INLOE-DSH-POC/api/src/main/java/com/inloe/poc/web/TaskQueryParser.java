package com.inloe.poc.web;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** 任务列表查询参数的解析与校验；非法输入统一 400，不进入仓储层。 */
final class TaskQueryParser {

    static final Set<String> STATES = Set.of(
            "CREATED", "AUTHORIZED", "QUEUED", "RUNNING", "WAITING_APPROVAL",
            "COMPLETED", "FAILED", "CANCELLED", "TIMEOUT");

    private static final Pattern TASK_ID_PREFIX = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Pattern PROJECT_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private TaskQueryParser() {
    }

    static TaskListRequest parse(
            Integer page,
            Integer size,
            List<String> stateParams,
            String projectId,
            String from,
            String to,
            String keyword) {
        int pageNo = page == null ? 1 : page;
        if (pageNo < 1) {
            throw new InvalidQueryException("page 必须从 1 开始");
        }
        int pageSize = size == null ? 20 : size;
        if (pageSize < 1 || pageSize > 100) {
            throw new InvalidQueryException("size 必须在 1 到 100 之间");
        }
        LocalDate fromDate = date(from, "from");
        LocalDate toDate = date(to, "to");
        if (fromDate != null && toDate != null && fromDate.isAfter(toDate)) {
            throw new InvalidQueryException("from 不能晚于 to");
        }
        return new TaskListRequest(
                project(projectId),
                states(stateParams),
                fromDate,
                toDate,
                keyword(keyword),
                pageNo,
                pageSize);
    }

    private static List<String> states(List<String> params) {
        if (params == null || params.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> parsed = new LinkedHashSet<>();
        for (String param : params) {
            if (param == null) {
                continue;
            }
            for (String token : param.split(",")) {
                String value = token.trim();
                if (value.isEmpty()) {
                    continue;
                }
                String upper = value.toUpperCase();
                if (!STATES.contains(upper)) {
                    throw new InvalidQueryException("未知任务状态：" + value);
                }
                parsed.add(upper);
            }
        }
        return new ArrayList<>(parsed);
    }

    private static String project(String projectId) {
        if (projectId == null || projectId.isBlank()) {
            return null;
        }
        String value = projectId.trim();
        if (!PROJECT_ID.matcher(value).matches()) {
            throw new InvalidQueryException("projectId 只允许字母、数字、下划线和短横线");
        }
        return value;
    }

    private static LocalDate date(String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException e) {
            throw new InvalidQueryException(field + " 日期格式应为 yyyy-MM-dd");
        }
    }

    private static String keyword(String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return null;
        }
        String value = keyword.trim();
        if (!TASK_ID_PREFIX.matcher(value).matches()) {
            throw new InvalidQueryException("keyword 只允许任务 ID 前缀（字母、数字、下划线、短横线）");
        }
        return value;
    }

    static final class InvalidQueryException extends RuntimeException {
        InvalidQueryException(String message) {
            super(message);
        }
    }
}
