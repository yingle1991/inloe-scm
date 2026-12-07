package com.inloe.poc.bid;

import java.util.LinkedHashMap;
import java.util.Map;

/** 项目列表行：基础信息 + 文档/条款/结论计数。 */
public record BidProjectSummary(
        BidProject project,
        long documentCount,
        long clauseCount,
        long findingCount) {

    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>(project.toMap());
        map.put("documentCount", documentCount);
        map.put("clauseCount", clauseCount);
        map.put("findingCount", findingCount);
        return map;
    }
}
