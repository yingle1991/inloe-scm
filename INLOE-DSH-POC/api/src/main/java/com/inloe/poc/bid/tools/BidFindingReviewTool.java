package com.inloe.poc.bid.tools;

import com.inloe.poc.bid.BidConstants;
import com.inloe.poc.bid.BidReviewService;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 人工评审回填（T2）：确认/驳回/已澄清，记录保留可追溯，驳回不等于删除。 */
@Component
public class BidFindingReviewTool implements BidTool {

    private final BidReviewService review;
    private final BidToolSpec spec;

    public BidFindingReviewTool(BidReviewService review) {
        this.review = review;
        this.spec = new BidToolSpec("inloe_bid_finding_review", "结论复核", BidToolLevel.T2,
                "人工评审回填：确认/驳回/已澄清并留存处理人与说明；结论记录不删除，审计与报告仍可追溯。",
                List.of(
                        BidToolParam.string("findingId", true, "结论 id"),
                        BidToolParam.enumOf("status", true, "处理结论", BidConstants.FINDING_STATUS),
                        BidToolParam.string("reviewer", false, "评审人"),
                        BidToolParam.string("reviewNote", false, "处理说明")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        String findingId = BidDocumentListTool.str(params.get("findingId"));
        if (findingId == null) {
            throw BidToolException.badParam("缺少必填参数：findingId");
        }
        return review.reviewFinding(context.tenantId(), findingId,
                BidDocumentListTool.str(params.get("status")),
                BidDocumentListTool.str(params.get("reviewer")),
                BidDocumentListTool.str(params.get("reviewNote")));
    }
}
