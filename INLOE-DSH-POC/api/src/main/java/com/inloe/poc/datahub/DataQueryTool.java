package com.inloe.poc.datahub;

import com.inloe.poc.bid.tools.BidTool;
import com.inloe.poc.bid.tools.BidToolContext;
import com.inloe.poc.bid.tools.BidToolLevel;
import com.inloe.poc.bid.tools.BidToolParam;
import com.inloe.poc.bid.tools.BidToolSpec;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 数据中台结构化只读查询工具：只接受 DSL，不接受 SQL、表名、物理列名或表达式。 */
@Component
public class DataQueryTool implements BidTool {

    public static final String NAME = "inloe_data_query";

    private final BidToolSpec spec;
    private final DatahubQueryService service;

    public DataQueryTool(DatahubQueryService service) {
        this.service = service;
        this.spec = new BidToolSpec(NAME, "数据集结构化只读查询", BidToolLevel.T1,
                "按数据集元数据执行结构化只读查询：filters 为 {字段:{op,value}}，op 仅支持 "
                        + "eq/in/contains/gte/lte/between；可选 groupBy、metrics、sort、limit(1..100)、"
                        + "offset(0..10000)。不支持 SQL、物理表名/列名或表达式；返回总数、汇总指标、分组/明细行。",
                List.of(
                        BidToolParam.string("dataset", true, "数据集编码，例如 ledger_contract"),
                        BidToolParam.object("filters", false,
                                "筛选条件：{逻辑字段:{op:'eq|in|contains|gte|lte|between',value:标量或数组}}"),
                        BidToolParam.array("groupBy", false, "分组字段数组，最多 3 个"),
                        BidToolParam.array("metrics", false, "指标编码数组，来自 inloe_data_describe 返回的 metrics"),
                        BidToolParam.array("sort", false,
                                "排序数组：[{field:'逻辑字段或指标编码',order:'asc|desc'}]，最多 3 项"),
                        BidToolParam.integer("limit", false, "每页条数 1..100，默认 20"),
                        BidToolParam.integer("offset", false, "偏移量 0..10000，默认 0")));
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
        return service.query(context.tenantId(), context.taskId(), context.kbScopeIds(),
                params == null ? Map.of() : params);
    }
}
