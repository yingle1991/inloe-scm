package com.inloe.poc.ledger;

import com.inloe.poc.bid.tools.BidTool;
import com.inloe.poc.bid.tools.BidToolContext;
import com.inloe.poc.bid.tools.BidToolException;
import com.inloe.poc.bid.tools.BidToolLevel;
import com.inloe.poc.bid.tools.BidToolParam;
import com.inloe.poc.bid.tools.BidToolSpec;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 自有只读履约台账查询工具：兼容别名，内部委托数据中台 ledger_contract 数据集。 */
@Component
public class LedgerQueryTool implements BidTool {

    public static final String NAME = "inloe_ledger_query";
    public static final String UNAVAILABLE = "LEDGER_UNAVAILABLE";

    private final BidToolSpec spec;
    private final LedgerQueryService service;

    public LedgerQueryTool(LedgerQueryService service) {
        this.service = service;
        this.spec = new BidToolSpec(NAME, "履约台账只读查询", BidToolLevel.T1,
                "查询绑定知识库对应的自有只读履约台账（信息公司/数科）。仅当绑定知识库的汇总、口径不足以回答"
                        + "具体合同/项目/客户明细、逐条清单、精确筛选或排名时使用；返回总数、汇总指标与明细行。只读。",
                List.of(
                        BidToolParam.enumOf("company", true, "公司：信息公司 或 数科", LedgerQuery.COMPANIES),
                        BidToolParam.string("status", false,
                                "合同状态，可用逗号分隔多值：履约中、履约完成、履约延期、履约延期完成、履约未开始、已签署、已解除"),
                        BidToolParam.string("keyword", false,
                                "在合同编号/合同名称/相对方名称/相对方编码/标的物名称中字面包含匹配"),
                        BidToolParam.string("handler", false, "经办人姓名（精确匹配）"),
                        BidToolParam.string("counterparty", false, "相对方名称字面包含匹配"),
                        BidToolParam.string("category", false, "合同一/二/三级分类字面包含匹配"),
                        BidToolParam.enumOf("signingType", false, "签约类型", LedgerQuery.SIGNING_TYPES),
                        BidToolParam.enumOf("incomeExpenseType", false, "收支类型", LedgerQuery.INCOME_EXPENSE_TYPES),
                        BidToolParam.enumOf("openClosedType", false, "开闭类型", LedgerQuery.OPEN_CLOSED_TYPES),
                        BidToolParam.bool("relatedTransaction", false, "是否关联交易：true 是 / false 否"),
                        BidToolParam.number("minTotalAmount", false, "合同总金额下限（元，含）"),
                        BidToolParam.number("maxTotalAmount", false, "合同总金额上限（元，含）"),
                        BidToolParam.string("startDateFrom", false, "合同执行开始日期下限 YYYY-MM-DD（含）"),
                        BidToolParam.string("startDateTo", false, "合同执行开始日期上限 YYYY-MM-DD（含）"),
                        BidToolParam.string("endDateFrom", false, "合同执行结束日期下限 YYYY-MM-DD（含）"),
                        BidToolParam.string("endDateTo", false, "合同执行结束日期上限 YYYY-MM-DD（含）"),
                        BidToolParam.enumOf("sortBy", false,
                                "排序字段：contractNo（默认）、totalAmount、executionStartDate、executionEndDate、createdDate、contractStatus",
                                LedgerQuery.SORT_FIELDS),
                        BidToolParam.enumOf("sortOrder", false, "排序方向：asc（默认）或 desc", LedgerQuery.SORT_ORDERS),
                        BidToolParam.integer("limit", false, "每页条数 1..100，默认 20"),
                        BidToolParam.integer("offset", false,
                                "偏移量 0..10000，默认 0；total 大于 returned 时可分页或收窄筛选")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        if (context.kbScopeIds().isEmpty()) {
            throw BidToolException.forbidden(NAME + " 仅限绑定知识库的行业方案任务调用");
        }
        LedgerQuery query = LedgerQuery.from(params == null ? Map.of() : params);
        return service.query(context.tenantId(), context.taskId(), context.kbScopeIds(), query);
    }
}
