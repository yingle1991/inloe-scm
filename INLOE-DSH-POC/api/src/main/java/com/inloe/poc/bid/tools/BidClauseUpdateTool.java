package com.inloe.poc.bid.tools;

import com.inloe.poc.bid.BidClauseService;
import com.inloe.poc.bid.BidConstants;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 人工改判（T2）：改归口/主题、启停单条要求；改后 method=manual，重跑归口不覆盖人工主题。 */
@Component
public class BidClauseUpdateTool implements BidTool {

    private final BidClauseService clauseService;
    private final BidToolSpec spec;

    public BidClauseUpdateTool(BidClauseService clauseService) {
        this.clauseService = clauseService;
        this.spec = new BidToolSpec("inloe_bid_clause_update", "条款改判", BidToolLevel.T2,
                "人工确认节点：改判条款归口或内容主题、启用/停用单条要求（项目级启停）。"
                        + "只动 category/theme/enabled，原文与 source_hash 不变；note 仅作调用说明进审计。",
                List.of(
                        BidToolParam.string("clauseId", true, "条款主键"),
                        BidToolParam.enumOf("category", false, "改判到的类别", BidConstants.CATEGORY_CODES),
                        BidToolParam.enumOf("theme", false, "改判到的内容主题", BidConstants.THEME_CODES),
                        BidToolParam.bool("enabled", false, "是否纳入后续审查与导出"),
                        BidToolParam.string("note", false, "改判说明（仅写审计，不落库）")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        String clauseId = BidDocumentListTool.str(params.get("clauseId"));
        if (clauseId == null) {
            throw BidToolException.badParam("缺少必填参数：clauseId");
        }
        Object enabled = params.get("enabled");
        return clauseService.update(context.tenantId(), clauseId,
                BidDocumentListTool.str(params.get("category")),
                BidDocumentListTool.str(params.get("theme")),
                enabled instanceof Boolean b ? b : null,
                BidDocumentListTool.str(params.get("note")));
    }
}
