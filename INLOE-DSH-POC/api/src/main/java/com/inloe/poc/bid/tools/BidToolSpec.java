package com.inloe.poc.bid.tools;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 工具声明：名称、层级、说明与参数白名单，供 /schema 导出与调用前校验。 */
public record BidToolSpec(String name, String title, BidToolLevel level, String description,
        List<BidToolParam> params) {

    public BidToolSpec {
        params = params == null ? List.of() : List.copyOf(params);
    }

    public BidToolParam param(String name) {
        return params.stream().filter(p -> p.name().equals(name)).findFirst().orElse(null);
    }

    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("name", name);
        map.put("title", title);
        map.put("description", description);
        map.put("level", level.name());
        map.put("levelLabel", level.label());
        map.put("minRole", level.minRole());
        map.put("params", params.stream().map(BidToolParam::toMap).toList());
        return map;
    }
}
