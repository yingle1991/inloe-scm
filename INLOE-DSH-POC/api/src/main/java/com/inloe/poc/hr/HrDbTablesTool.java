package com.inloe.poc.hr;

import com.inloe.poc.bid.tools.BidTool;
import com.inloe.poc.bid.tools.BidToolContext;
import com.inloe.poc.bid.tools.BidToolException;
import com.inloe.poc.bid.tools.BidToolLevel;
import com.inloe.poc.bid.tools.BidToolParam;
import com.inloe.poc.bid.tools.BidToolSpec;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** HR 数据库表清单（T1）：按表名模式列出 HR92GP6 可读表，只读。 */
@Component
public class HrDbTablesTool implements BidTool {

    private static final Pattern PATTERN = Pattern.compile("^[A-Za-z0-9_%]{1,64}$");

    private final HrBridgeClient bridge;
    private final BidToolSpec spec;

    public HrDbTablesTool(HrBridgeClient bridge) {
        this.bridge = bridge;
        this.spec = new BidToolSpec("inloe_hr_db_tables", "HR数据库表清单", BidToolLevel.T1,
                "列出 HR92GP6 只读库中匹配表名模式的表（默认 PS_DC_INT_AI% HR 推送表，最多 200 张）。只读。",
                List.of(
                        BidToolParam.string("pattern", false,
                                "表名 LIKE 模式，仅允许字母/数字/下划线/%，如 PS_DC_INT_AI% 或 PS_DC_POSN%；默认 PS_DC_INT_AI%")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        String pattern = HrToolSupport.text(params, "pattern");
        if (pattern != null && !pattern.isEmpty() && !PATTERN.matcher(pattern).matches()) {
            throw BidToolException.badParam("pattern 仅允许字母/数字/下划线/% 且不超过 64 字符");
        }
        return bridge.post("/hr/db/tables", HrBridgeClient.body(
                "pattern", pattern == null || pattern.isEmpty() ? null : pattern));
    }
}
