package com.inloe.poc.bid.tools;

import com.inloe.poc.bid.BidConstants;
import com.inloe.poc.bid.BidReviewService;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 写一条审查/核查结论（T2）：五档 verdict + 证据四要素，evidence 原文不落审计日志。 */
@Component
public class BidFindingAddTool implements BidTool {

    private final BidReviewService review;
    private final BidToolSpec spec;

    public BidFindingAddTool(BidReviewService review) {
        this.review = review;
        this.spec = new BidToolSpec("inloe_bid_finding_add", "写审查结论", BidToolLevel.T2,
                "写入一条审查/核查结论（五档 verdict + 出处/方法/规则/局限）。"
                        + "落库硬校验：supported/violated 必须带 evidence 且绑定 clauseId，否则改用 insufficient；"
                        + "AI 只登记疑点与建议，法定定性证据须有权主体认定。",
                List.of(
                        BidToolParam.string("checkCode", true, "检查项编号，如 A05/B01/D01"),
                        BidToolParam.enumOf("verdict", true, "五档结论", BidConstants.VERDICTS),
                        BidToolParam.string("clauseId", false, "关联条款 id"),
                        BidToolParam.string("documentId", false, "关联文档 id"),
                        BidToolParam.string("subject", false, "涉及主体（评标侧填投标人全称）"),
                        BidToolParam.enumOf("level", false, "围串标证据等级", BidConstants.EVIDENCE_LEVELS),
                        BidToolParam.number("confidence", false, "置信度 0..1"),
                        BidToolParam.string("evidence", false, "异常事实与原始出处（审计只记长度不落原文）"),
                        BidToolParam.string("method", false, "检测方法"),
                        BidToolParam.string("ruleRef", false, "对应条款/规则依据"),
                        BidToolParam.string("limitation", false, "证据局限"),
                        BidToolParam.string("chainId", false, "组合证据链 id（同链疑点共用）")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        return review.addFinding(context.tenantId(), BidDocumentListTool.requireProject(context), params);
    }
}
