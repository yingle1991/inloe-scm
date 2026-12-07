package com.inloe.poc.bid.tools;

import com.inloe.poc.bid.BidConstants;
import com.inloe.poc.bid.BidReviewService;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 对照评判（T3）：招标启用条款 × 投标人成套证据，落五档 finding。 */
@Component
public class BidResponseCheckTool implements BidTool {

    private final BidReviewService review;
    private final BidToolSpec spec;

    public BidResponseCheckTool(BidReviewService review) {
        this.review = review;
        this.spec = new BidToolSpec("inloe_bid_response_check", "投标对照评判", BidToolLevel.T3,
                "拿项目里已归口启用的招标条款作基准，逐条比对该投标人成套投标文件，落库为五档结论"
                        + "（含出处、方法、规则依据、证据局限）。投标文件本身不再跑归口；"
                        + "量化门槛只做同量纲比较，查不到证据一律「证据不足待确认」。",
                List.of(
                        BidToolParam.string("subject", true, "投标人全称：多册资信/技术/商务标合成一个证据池"),
                        BidToolParam.enumOf("category", false, "只评判某一类招标要求",
                                BidConstants.CATEGORY_CODES),
                        BidToolParam.bool("keepReviewed", false, "保留人工复核过的结论，默认 true"),
                        BidToolParam.integer("limit", false, "基准条款条数上限，默认 1000，上限 3000")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        Object keep = params.get("keepReviewed");
        boolean keepReviewed = !(keep instanceof Boolean b) || b;
        return review.responseCheck(context.tenantId(), BidDocumentListTool.requireProject(context),
                BidDocumentListTool.str(params.get("subject")),
                BidDocumentListTool.str(params.get("category")),
                keepReviewed,
                BidDocumentListTool.clamp(params.get("limit"), 1000, 1, 3000));
    }
}
