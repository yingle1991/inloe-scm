package com.inloe.poc.bid.response;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BidResponseJudgeTest {

    @Test
    void clauseAnchorsExtractThemeTermsAndQuantDirection() {
        Map<String, Object> clause = clause("投标保证金", "投标保证金不少于80万元。", "qualification");

        BidResponseJudge.ClauseAnchors anchors = BidResponseJudge.clauseAnchors(clause);

        assertThat(anchors.theme()).isEqualTo("bond");
        assertThat(anchors.terms()).contains("投标保证金").doesNotContain("要求", "投标人");
        assertThat(anchors.quants()).hasSize(1);
        BidResponseJudge.Quant q = anchors.quants().get(0);
        assertThat(q.family()).isEqualTo("money");
        assertThat(q.value()).isEqualTo(800_000d);
        assertThat(q.direction()).isEqualTo("min");
        assertThat(q.shown()).isEqualTo("80万元");
    }

    @Test
    void noRelatedBlockFallsToInsufficientNotSupported() {
        Map<String, Object> row = judgeOne("营业执照", "投标人须提供营业执照。", "qualification",
                List.of(block("d1", 1, "第三章 技术方案\n本系统采用微服务架构。")));

        assertThat(row).containsEntry("verdict", "insufficient").containsEntry("confidence", 0.2);
        assertThat((String) row.get("evidence")).contains("未检出");
    }

    @Test
    void firstPersonResponseIsSupported() {
        Map<String, Object> row = judgeOne("营业执照", "投标人须提供营业执照。", "qualification",
                List.of(block("d1", 1, "我方已提供营业执照复印件，详见附件一。")));

        assertThat(row).containsEntry("verdict", "supported").containsEntry("confidence", 0.55);
        assertThat(row).containsEntry("documentId", "d1");
    }

    @Test
    void restatingTenderRequirementIsNotAResponse() {
        Map<String, Object> row = judgeOne("营业执照", "投标人须提供营业执照。", "qualification",
                List.of(block("d1", 1, "投标人须提供营业执照（复印件加盖公章）。")));

        assertThat(row).containsEntry("verdict", "insufficient").containsEntry("confidence", 0.3);
    }

    @Test
    void quantMeetsThresholdWithUnitNormalization() {
        Map<String, Object> row = judgeOne("投标保证金", "投标保证金不少于80万元。", "qualification",
                List.of(block("d1", 1, "投标保证金 800000 元，已于投标截止前缴纳。")));

        assertThat(row).containsEntry("verdict", "supported").containsEntry("confidence", 0.8);
        assertThat((String) row.get("evidence")).contains("不少于80万元").contains("800000元");
    }

    @Test
    void quantBelowThresholdIsViolated() {
        Map<String, Object> row = judgeOne("投标保证金", "投标保证金不少于80万元。", "qualification",
                List.of(block("d1", 1, "投标保证金 50万元整。")));

        assertThat(row).containsEntry("verdict", "violated");
    }

    @Test
    void crossUnitQuantCannotBeCompared() {
        Map<String, Object> row = judgeOne("投标保证金", "投标保证金不少于80万元。", "qualification",
                List.of(block("d1", 1, "投标保证金有效期为 3 个月。")));

        assertThat(row).containsEntry("verdict", "insufficient").containsEntry("confidence", 0.25);
        assertThat((String) row.get("evidence")).contains("无法比对门槛");
    }

    @Test
    void conflictingValuesInSameBundleAreSuspect() {
        Map<String, Object> row = judgeOne("投标保证金", "投标保证金不少于80万元。", "qualification",
                List.of(block("d1", 1, "投标保证金80万元；另册投标保证金50万元。")));

        assertThat(row).containsEntry("verdict", "suspect").containsEntry("confidence", 0.45);
        assertThat((String) row.get("evidence")).contains("不一致数值");
    }

    @Test
    void disabledAndExcludedAreNotApplicable() {
        Map<String, Object> disabled = clause("营业执照", "投标人须提供营业执照。", "qualification");
        disabled.put("enabled", false);
        Map<String, Object> excluded = clause("合同条款", "合同条款。", "excluded");

        assertThat(BidResponseJudge.judge(disabled, BidResponseJudge.clauseAnchors(disabled),
                List.of(), Map.of(), "某公司")).containsEntry("verdict", "not_applicable");
        assertThat(BidResponseJudge.judge(excluded, BidResponseJudge.clauseAnchors(excluded),
                List.of(), Map.of(), "某公司")).containsEntry("confidence", 0.9);
    }

    @Test
    void evidenceMustHitAClauseAnchor() {
        Map<String, Object> clause = clause("营业执照", "投标人须提供营业执照。", "qualification");
        BidResponseJudge.ClauseAnchors anchors = BidResponseJudge.clauseAnchors(clause);
        BidEvidenceBlock unrelated = block("d1", 1, "投标保证金 80 万元。");

        assertThat(BidResponseJudge.collectEvidence(anchors, List.of(unrelated))).isEmpty();
    }

    private static Map<String, Object> judgeOne(String title, String body, String category,
            List<BidEvidenceBlock> blocks) {
        Map<String, Object> clause = clause(title, body, category);
        return BidResponseJudge.judge(clause, BidResponseJudge.clauseAnchors(clause),
                BidResponseJudge.collectEvidence(BidResponseJudge.clauseAnchors(clause), blocks),
                Map.of("d1", "技术标.docx"), "北京示例科技有限公司");
    }

    private static Map<String, Object> clause(String title, String body, String category) {
        Map<String, Object> clause = new LinkedHashMap<>();
        clause.put("clauseId", "clc_1");
        clause.put("title", title);
        clause.put("body", body);
        clause.put("category", category);
        clause.put("enabled", true);
        return clause;
    }

    private static BidEvidenceBlock block(String documentId, int seq, String text) {
        return new BidEvidenceBlock(seq, documentId, "para", text, "第一章", "1.1", 12,
                "技术标.docx｜1.1 · 块#1", "hash1");
    }
}
