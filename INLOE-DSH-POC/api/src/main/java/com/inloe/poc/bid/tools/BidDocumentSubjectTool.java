package com.inloe.poc.bid.tools;

import com.inloe.poc.bid.BidReviewService;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 补标投标人（T2）：只允许投标/报价清单文件，同一公司每册必须同一个全称。 */
@Component
public class BidDocumentSubjectTool implements BidTool {

    private final BidReviewService review;
    private final BidToolSpec spec;

    public BidDocumentSubjectTool(BidReviewService review) {
        this.review = review;
        this.spec = new BidToolSpec("inloe_bid_document_subject", "补标投标人", BidToolLevel.T2,
                "给已登记的投标文件补标投标人全称（subject），与营业执照一致；"
                        + "同一公司每册填同一个全称，标完才能把多册合成一个证据池评判。",
                List.of(
                        BidToolParam.string("documentId", true, "文档 id"),
                        BidToolParam.string("subject", true, "投标人全称，与营业执照一致")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        String documentId = BidDocumentListTool.str(params.get("documentId"));
        if (documentId == null) {
            throw BidToolException.badParam("缺少必填参数：documentId");
        }
        return review.setSubject(context.tenantId(), BidDocumentListTool.requireProject(context),
                documentId, BidDocumentListTool.str(params.get("subject")));
    }
}
