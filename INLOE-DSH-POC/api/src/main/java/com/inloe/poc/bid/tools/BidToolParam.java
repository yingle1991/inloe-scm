package com.inloe.poc.bid.tools;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 工具参数声明：支持基础类型与结构化对象/数组，嵌套字段由具体工具按元数据校验。 */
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

    public static BidToolParam object(String name, boolean required, String description) {
        return new BidToolParam(name, "object", required, description, null);
    }

    public static BidToolParam array(String name, boolean required, String description) {
        return new BidToolParam(name, "array", required, description, null);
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
