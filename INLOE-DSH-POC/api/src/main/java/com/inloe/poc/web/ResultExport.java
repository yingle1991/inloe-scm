package com.inloe.poc.web;

import java.util.Map;

/**
 * 结果导出视图：业务库里已投影的结果原文与结果 schema 主版本。
 */
public record ResultExport(String taskId, int schemaVersion, Map<String, Object> body) {
}
