package com.inloe.poc.bid;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/** bid_project 的招采视图。 */
public record BidProject(
        String projectId,
        String tenantId,
        String name,
        String code,
        String buyer,
        String bidderRole,
        LocalDateTime deadline,
        String stage,
        String note,
        LocalDateTime createdAt,
        String orgId) {

    public BidProject(String projectId, String tenantId, String name, String code, String buyer,
            String bidderRole, LocalDateTime deadline, String stage, String note, LocalDateTime createdAt) {
        this(projectId, tenantId, name, code, buyer, bidderRole, deadline, stage, note, createdAt, null);
    }

    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("projectId", projectId);
        map.put("tenantId", tenantId);
        map.put("name", name);
        map.put("code", code);
        map.put("buyer", buyer);
        map.put("bidderRole", bidderRole);
        map.put("deadline", deadline == null ? null : deadline.toString());
        map.put("stage", stage);
        map.put("stageLabel", BidConstants.PROJECT_STAGE_LABELS.getOrDefault(stage, stage));
        map.put("note", note);
        map.put("createdAt", createdAt == null ? null : createdAt.toString());
        return map;
    }
}
