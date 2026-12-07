package com.inloe.poc.bid.tools;

import com.inloe.poc.bid.BidReviewService;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 投标人识别（T1，只读）：给候选全称、原文依据与置信度，确认后再补标 subject。 */
@Component
public class BidBidderDetectTool implements BidTool {

    private final BidReviewService review;
    private final BidToolSpec spec;

    public BidBidderDetectTool(BidReviewService review) {
        this.review = review;
        this.spec = new BidToolSpec("inloe_bid_bidder_detect", "投标人识别", BidToolLevel.T1,
                "从投标文件封面/落款/资格声明与文件名识别投标人全称，给候选、原文依据与置信度；"
                        + "招标文件里出现过的机构名反向扣分。只读不写库，确认后走 subject 补标。",
                List.of(
                        BidToolParam.string("documentId", false, "只识别某一份投标文件；不传则扫项目全部投标/清单文件"),
                        BidToolParam.integer("limit", false, "每份文档参与识别的文本块上限，默认 1500，上限 4000")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        return review.bidderDetect(context.tenantId(), BidDocumentListTool.requireProject(context),
                BidDocumentListTool.str(params.get("documentId")),
                BidDocumentListTool.clamp(params.get("limit"), 1500, 1, 4000));
    }
}
