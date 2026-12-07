package com.inloe.poc.bid.tools;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 工具参数声明：类型仅 string/integer/number/boolean/enum，足以覆盖参数白名单校验。 */
public record BidToolParam(String name, String type, boolean required, String description,
        List<String> enumValues) {

    public static BidToolParam string(String name, boolean required, String description) {
        return new BidToolParam(name, "string", required, description, null);
    }

    public static BidToolParam integer(String name, boolean required, String description) {
        return new BidToolParam(name, "integer", required, description, null);
    }

    public static BidToolParam number(String name, boolean required, String description) {
        return new BidToolParam(name, "number", required, description, null);
    }

    public static BidToolParam bool(String name, boolean required, String description) {
        return new BidToolParam(name, "boolean", required, description, null);
    }

    public static BidToolParam enumOf(String name, boolean required, String description, List<String> values) {
        return new BidToolParam(name, "enum", required, description, List.copyOf(values));
    }

    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("name", name);
        map.put("type", type);
        map.put("required", required);
        map.put("description", description);
        if (enumValues != null) {
            map.put("enum", enumValues);
        }
        return map;
    }
}
