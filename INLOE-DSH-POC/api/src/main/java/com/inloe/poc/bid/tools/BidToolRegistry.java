package com.inloe.poc.bid.tools;

import com.inloe.poc.bid.BidConstants;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 工具注册表：启动时收集所有 BidTool 并按名索引，名称与参数名重复直接启动失败。
 */
@Component
public class BidToolRegistry {

    private static final Pattern NAME = Pattern.compile("^[a-z][a-z0-9_]{2,63}$");

    private final Map<String, BidTool> tools;

    public BidToolRegistry(List<BidTool> discovered) {
        Map<String, BidTool> map = new LinkedHashMap<>();
        for (BidTool tool : discovered) {
            BidToolSpec spec = tool.spec();
            if (!NAME.matcher(spec.name()).matches()) {
                throw new IllegalStateException("工具名不合法：" + spec.name());
            }
            if (map.putIfAbsent(spec.name(), tool) != null) {
                throw new IllegalStateException("工具名重复：" + spec.name());
            }
            for (BidToolParam param : spec.params()) {
                if (spec.params().stream().filter(p -> p.name().equals(param.name())).count() > 1) {
                    throw new IllegalStateException("工具参数名重复：" + spec.name() + "." + param.name());
                }
            }
        }
        this.tools = Collections.unmodifiableMap(map);
    }

    public BidTool require(String name) {
        BidTool tool = tools.get(name);
        if (tool == null) {
            throw BidToolException.notFound(name);
        }
        return tool;
    }

    public Map<String, Object> schema() {
        List<Map<String, Object>> list = tools.values().stream().map(t -> t.spec().toMap()).toList();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", BidConstants.SCHEMA_VERSION);
        result.put("toolCount", list.size());
        result.put("tools", list);
        return result;
    }
}
