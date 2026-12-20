package com.inloe.poc.datahub;

import com.inloe.poc.persistence.TaskPersistence;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** 数据中台审计：只记录结构（字段名、分组、指标、排序、分页、耗时），不记录筛选值、结果行或敏感原文。 */
@Service
public class DatahubAuditService {

    private static final Logger log = LoggerFactory.getLogger(DatahubAuditService.class);

    private final TaskPersistence persistence;

    public DatahubAuditService(TaskPersistence persistence) {
        this.persistence = persistence;
    }

    public void record(String tenantId, String taskId, String datasetId, String mode, String result,
            List<String> filterKeys, List<String> groupBy, List<String> metrics,
            List<String> sort, Integer limit, Integer offset,
            long total, int returned, long elapsedMs, String errorCode) {
        String actor = taskId == null || taskId.isBlank() ? "gateway" : taskId;
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("mode", mode);
        detail.put("result", result);
        detail.put("filterKeys", String.join(",", filterKeys == null ? List.of() : filterKeys));
        detail.put("groupBy", String.join(",", groupBy == null ? List.of() : groupBy));
        detail.put("metrics", String.join(",", metrics == null ? List.of() : metrics));
        detail.put("sort", String.join(",", sort == null ? List.of() : sort));
        if (limit != null) detail.put("limit", limit);
        if (offset != null) detail.put("offset", offset);
        detail.put("total", total);
        detail.put("returned", returned);
        detail.put("elapsedMs", elapsedMs);
        if (errorCode != null) detail.put("errorCode", errorCode);
        try {
            persistence.recordAudit(tenantId, actor, "AGENT",
                    "DATAHUB_QUERY", datasetId, detail);
        } catch (RuntimeException e) {
            log.warn("数据中台审计写入失败：{}", e.getMessage());
        }
    }
}
