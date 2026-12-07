package com.inloe.poc.bid.tools;

import com.inloe.poc.bid.BidClauseService;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 十类归口（T3）：规则引擎把已解析文档写成条款清单，重跑整篇替换。 */
@Component
public class BidClauseExtractTool implements BidTool {

    private final BidClauseService clauseService;
    private final BidToolSpec spec;

    public BidClauseExtractTool(BidClauseService clauseService) {
        this.clauseService = clauseService;
        this.spec = new BidToolSpec("inloe_bid_clause_extract", "十类归口", BidToolLevel.T3,
                "对已解析文档跑十类要求归口（资格/废标/硬性/格式/评分/编制/技术/其他），"
                        + "靠锚点与章节上下文判定；招标方留空、口径并存或保留解释权的落待人工复核，不猜结论。"
                        + "低信号条目保留但默认停用。",
                List.of(
                        BidToolParam.string("documentId", true, "文档主键（须先完成解析）"),
                        BidToolParam.enumOf("assist", false,
                                "规则未命中的块是否走模型消歧（默认 auto；通道失败自动退回纯规则）",
                                List.of("off", "auto")),
                        BidToolParam.integer("limit", false, "返回条数，默认 400，上限 2000")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        String projectId = BidDocumentListTool.requireProject(context);
        String documentId = BidDocumentListTool.str(params.get("documentId"));
        if (documentId == null) {
            throw BidToolException.badParam("缺少必填参数：documentId");
        }
        String assist = BidDocumentListTool.str(params.get("assist"));
        return clauseService.extract(context.tenantId(), projectId, documentId,
                assist == null ? "auto" : assist);
    }
}
