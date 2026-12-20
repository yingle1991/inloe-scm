package com.inloe.poc.hr;

import com.inloe.poc.bid.tools.BidTool;
import com.inloe.poc.bid.tools.BidToolContext;
import com.inloe.poc.bid.tools.BidToolException;
import com.inloe.poc.bid.tools.BidToolLevel;
import com.inloe.poc.bid.tools.BidToolParam;
import com.inloe.poc.bid.tools.BidToolSpec;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** HR 数据库只读查询（T1）：仅允许单条 SELECT/WITH，拒绝写操作/FETCH/多语句，最多 200 行。 */
@Component
public class HrDbQueryTool implements BidTool {

    private final HrBridgeClient bridge;
    private final BidToolSpec spec;

    public HrDbQueryTool(HrBridgeClient bridge) {
        this.bridge = bridge;
        this.spec = new BidToolSpec("inloe_hr_db_query", "HR数据库只读查询", BidToolLevel.T1,
                "对 HR92GP6 只读库执行单条只读 SQL（仅 SELECT/WITH；禁止写操作、多语句、FETCH/OPEN/CLOSE），"
                        + "默认最多 200 行。必须先经本体语义解析确定表列口径；个人敏感信息按需脱敏，不要整表导出。",
                List.of(
                        BidToolParam.string("sql", true,
                                "单条只读 SQL（SELECT/WITH），可含 ROWNUM 限行；最长 4000 字符"),
                        BidToolParam.integer("maxRows", false, "返回行数上限 1..200，默认 200")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        String sql = HrToolSupport.requiredText(params, "sql", 4000);
        Integer maxRows = HrToolSupport.asInt(params, "maxRows");
        HrToolSupport.checkRange("maxRows", maxRows, 1, 200);
        return bridge.post("/hr/db/query", HrBridgeClient.body(
                "sql", sql,
                "maxRows", maxRows));
    }
}
