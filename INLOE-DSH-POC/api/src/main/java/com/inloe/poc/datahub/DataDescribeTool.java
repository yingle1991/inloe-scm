package com.inloe.poc.datahub;

import com.inloe.poc.bid.tools.BidTool;
import com.inloe.poc.bid.tools.BidToolContext;
import com.inloe.poc.bid.tools.BidToolLevel;
import com.inloe.poc.bid.tools.BidToolParam;
import com.inloe.poc.bid.tools.BidToolSpec;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 数据中台元数据查询工具：返回数据集逻辑字段（不含物理表名/物理列名）与指标说明。 */
@Component
public class DataDescribeTool implements BidTool {

    public static final String NAME = "inloe_data_describe";

    private final BidToolSpec spec;
    private final DatahubQueryService service;

    public DataDescribeTool(DatahubQueryService service) {
        this.service = service;
        this.spec = new BidToolSpec(NAME, "数据集语义说明", BidToolLevel.T1,
                "查询已登记数据集的字段、类型、枚举、可筛选/排序/分组能力、指标口径与数据新鲜度；"
                        + "查询明细前若不确定字段名，应先调用本工具。只读。",
                List.of(BidToolParam.string("dataset", true,
                        "数据集编码，例如 ledger_contract")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        if (context.kbScopeIds().isEmpty()) {
            throw DatahubErrors.forbidden(NAME + " 仅限绑定知识库的行业方案任务调用");
        }
        Object dataset = params == null ? null : params.get("dataset");
        return service.describe(context.tenantId(), context.taskId(), context.kbScopeIds(),
                dataset instanceof String text ? text : null);
    }
}
