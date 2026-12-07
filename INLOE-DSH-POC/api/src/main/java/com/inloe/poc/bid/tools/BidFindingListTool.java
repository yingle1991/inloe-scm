package com.inloe.poc.bid.tools;

import com.inloe.poc.bid.BidConstants;
import com.inloe.poc.bid.BidReviewService;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 结论列表（T1）：按检查项/条款/主体/档位/状态过滤，回填条款出处与项目汇总。 */
@Component
public class BidFindingListTool implements BidTool {

    private final BidReviewService review;
    private final BidToolSpec spec;

    public BidFindingListTool(BidReviewService review) {
        this.review = review;
        this.spec = new BidToolSpec("inloe_bid_finding_list", "结论列表", BidToolLevel.T1,
                "读取结论（按检查项/条款/主体/档位/证据链/状态过滤），每条回填条款编号、标题与正文摘录，"
                        + "并附项目五档与复核状态汇总。",
                List.of(
                        BidToolParam.string("checkCode", false, "按检查项过滤，如 A05"),
                        BidToolParam.string("clauseId", false, "按条款过滤"),
                        BidToolParam.enumOf("verdict", false, "按档位过滤", BidConstants.VERDICTS),
                        BidToolParam.string("chainId", false, "按证据链过滤"),
                        BidToolParam.enumOf("status", false, "按人工处理状态过滤", BidConstants.FINDING_STATUS),
                        BidToolParam.string("subject", false, "按投标人过滤"),
                        BidToolParam.string("documentId", false, "按证据所在文件过滤"),
                        BidToolParam.integer("limit", false, "返回条数，默认 100，上限 500")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        return review.listFindings(context.tenantId(), BidDocumentListTool.requireProject(context),
                BidDocumentListTool.str(params.get("checkCode")),
                BidDocumentListTool.str(params.get("clauseId")),
                BidDocumentListTool.str(params.get("verdict")),
                BidDocumentListTool.str(params.get("chainId")),
                BidDocumentListTool.str(params.get("status")),
                BidDocumentListTool.str(params.get("subject")),
                BidDocumentListTool.str(params.get("documentId")),
                BidDocumentListTool.clamp(params.get("limit"), 100, 1, 500));
    }
}
