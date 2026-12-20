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

/** HR 数据表结构（T1）：查看指定表的列名/类型/长度/可空，只读。 */
@Component
public class HrDbDescribeTool implements BidTool {

    private static final Pattern TABLE = Pattern.compile("^[A-Za-z][A-Za-z0-9_$#]{0,63}$");

    private final HrBridgeClient bridge;
    private final BidToolSpec spec;

    public HrDbDescribeTool(HrBridgeClient bridge) {
        this.bridge = bridge;
        this.spec = new BidToolSpec("inloe_hr_db_describe", "HR数据表结构", BidToolLevel.T1,
                "查看 HR92GP6 指定表的列结构（列名、类型、长度、是否可空）。用于核对本体映射字段后再写只读 SQL。只读。",
                List.of(
                        BidToolParam.string("table", true, "表名（字母开头，仅字母/数字/_/$/#），如 PS_DC_INT_AI_PER_Z")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        String table = HrToolSupport.requiredText(params, "table", 64);
        if (!TABLE.matcher(table).matches()) {
            throw BidToolException.badParam("table 名称不合法");
        }
        return bridge.post("/hr/db/describe", HrBridgeClient.body("table", table.toUpperCase()));
    }
}
