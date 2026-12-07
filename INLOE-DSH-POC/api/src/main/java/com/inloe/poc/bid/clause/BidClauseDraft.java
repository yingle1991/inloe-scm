package com.inloe.poc.bid.clause;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 一条归口结果（尚未落库）：类别 + 原文坐标 + 命中锚点 + 启停信号。 */
public record BidClauseDraft(
        String category,
        String code,
        String title,
        String body,
        String chapter,
        String section,
        Integer page,
        String locator,
        String sourceHash,
        List<String> keywords,
        boolean enabled,
        int seq,
        String method,
        String ruleRef) {

    public Map<String, Object> toSample() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("category", category);
        map.put("code", code);
        map.put("title", title);
        map.put("locator", locator);
        map.put("enabled", enabled);
        map.put("ruleRef", ruleRef);
        return map;
    }
}
