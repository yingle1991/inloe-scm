package com.inloe.poc.bid.tools;

import com.inloe.poc.bid.BidClauseService;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 双维矩阵（T1）：主题×类别计数，供分派清单分组与工作台导航。 */
@Component
public class BidIndexMatrixTool implements BidTool {

    private final BidClauseService clauseService;
    private final BidToolSpec spec;

    public BidIndexMatrixTool(BidClauseService clauseService) {
        this.clauseService = clauseService;
        this.spec = new BidToolSpec("inloe_bid_index_matrix", "双维矩阵", BidToolLevel.T1,
                "读取双维矩阵与主题汇总（主题 × 类别计数）；themes[].cells 的键是类别 code，缺项为 0。"
                        + "未跑索引时 themes 只返回未归类。",
                List.of(BidToolParam.bool("enabledOnly", false, "只统计纳入审查的条款（默认是）")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        String projectId = BidDocumentListTool.requireProject(context);
        boolean enabledOnly = !Boolean.FALSE.equals(params.get("enabledOnly"));
        return clauseService.indexMatrix(context.tenantId(), projectId, enabledOnly);
    }
}
