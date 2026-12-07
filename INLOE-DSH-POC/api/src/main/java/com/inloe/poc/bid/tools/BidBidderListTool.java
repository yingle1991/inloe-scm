package com.inloe.poc.bid.tools;

import com.inloe.poc.bid.BidReviewService;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 投标人成套汇总（T1）：每家几份、解析到什么程度、共有多少文本块。 */
@Component
public class BidBidderListTool implements BidTool {

    private final BidReviewService review;
    private final BidToolSpec spec;

    public BidBidderListTool(BidReviewService review) {
        this.review = review;
        this.spec = new BidToolSpec("inloe_bid_bidder_list", "投标人成套汇总", BidToolLevel.T1,
                "按投标人汇总已登记的投标文件：每家公司几份、各自解析状态与文本块数、document_id 列表。"
                        + "只统计 kind=bid/boq 且填了 subject 的文件；未填 subject 的需先识别再补标。",
                List.of());
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        return review.bidderList(context.tenantId(), BidDocumentListTool.requireProject(context));
    }
}
