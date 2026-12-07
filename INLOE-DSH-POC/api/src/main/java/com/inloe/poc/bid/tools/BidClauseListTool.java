package com.inloe.poc.bid.tools;

import com.inloe.poc.bid.BidClauseService;
import com.inloe.poc.bid.BidConstants;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 条款清单（T1）：按类别/主题/文档筛选，正文截断 600 字并带定位坐标。 */
@Component
public class BidClauseListTool implements BidTool {

    private final BidClauseService clauseService;
    private final BidToolSpec spec;

    public BidClauseListTool(BidClauseService clauseService) {
        this.clauseService = clauseService;
        this.spec = new BidToolSpec("inloe_bid_clause_list", "条款清单", BidToolLevel.T1,
                "按十类归口读取条款，附原文定位（chapter/section/page/locator）与 source_hash；"
                        + "可再按内容主题筛选（需先跑索引），正文超过 600 字会截断并标 bodyTruncated。",
                List.of(
                        BidToolParam.enumOf("category", false, "十类之一", BidConstants.CATEGORY_CODES),
                        BidToolParam.enumOf("theme", false, "内容主题之一", BidConstants.THEME_CODES),
                        BidToolParam.string("documentId", false, "限定某文档版本"),
                        BidToolParam.bool("includeDisabled", false, "是否连带返回低信号/已停用条目（默认否）"),
                        BidToolParam.integer("limit", false, "返回条数，默认 50，上限 500")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        String projectId = BidDocumentListTool.requireProject(context);
        return clauseService.list(context.tenantId(), projectId,
                BidDocumentListTool.str(params.get("category")),
                BidDocumentListTool.str(params.get("theme")),
                BidDocumentListTool.str(params.get("documentId")),
                Boolean.TRUE.equals(params.get("includeDisabled")),
                BidDocumentListTool.clamp(params.get("limit"), 50, 1, 500), 0);
    }
}
