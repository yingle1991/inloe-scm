package com.inloe.poc.bid.clause;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class BidClauseClassifierTest {

    @Test
    void disqualifyOutranksBond() {
        List<BidClauseDraft> clauses = BidClauseClassifier.categorize(List.of(
                block(0, "para", "未按期缴纳投标保证金的，其投标将被否决", "", "", List.of())));

        assertThat(clauses).hasSize(1);
        BidClauseDraft clause = clauses.get(0);
        assertThat(clause.category()).isEqualTo("disqualify");
        assertThat(clause.ruleRef()).startsWith("disqualify:").contains("mandatory:投标保证金");
        assertThat(clause.keywords()).contains("否决", "投标保证金").isSorted();
    }

    @Test
    void numberedObligationIsEnabledAndCoded() {
        List<BidClauseDraft> clauses = BidClauseClassifier.categorize(List.of(
                block(0, "para", "5.2 投标人应当提供营业执照复印件", "", "", List.of())));

        BidClauseDraft clause = clauses.get(0);
        assertThat(clause.category()).isEqualTo("qualification");
        assertThat(clause.enabled()).isTrue();
        assertThat(clause.ruleRef()).contains("qualification:").contains("营业执照");
    }

    @Test
    void chapterHintFallsBackWhenAnchorsMiss() {
        List<BidClauseDraft> clauses = BidClauseClassifier.categorize(List.of(
                block(0, "para", "投标文件应使用A4纸", "第五章 投标文件（格式）", "", List.of())));

        BidClauseDraft clause = clauses.get(0);
        assertThat(clause.category()).isEqualTo("format");
        assertThat(clause.ruleRef()).contains("chapter:format");
    }

    @Test
    void excludedChapterWinsOverAnchors() {
        List<BidClauseDraft> clauses = BidClauseClassifier.categorize(List.of(
                block(0, "para", "乙方未按期履约的，甲方有权否决其投标", "合同样本", "", List.of())));

        BidClauseDraft clause = clauses.get(0);
        assertThat(clause.category()).isEqualTo("excluded");
        assertThat(clause.ruleRef()).contains("章节判定为中标后/非投标范围");
    }

    @Test
    void ambiguousWordingGoesToManualReview() {
        List<BidClauseDraft> clauses = BidClauseClassifier.categorize(List.of(
                block(0, "para", "投标人资格要求以招标人最终解释为准", "", "", List.of())));

        BidClauseDraft clause = clauses.get(0);
        assertThat(clause.category()).isEqualTo("manual_review");
        assertThat(clause.ruleRef()).contains("解释权/口径保留");
    }

    @Test
    void blankFillCellMarksManualReviewAndKeepsEmptyBody() {
        List<BidClauseDraft> clauses = BidClauseClassifier.categorize(List.of(
                block(0, "table_row", "1.4.1 | 投标保证金 |", "", "",
                        List.of("1.4.1", "投标保证金", ""))));

        BidClauseDraft clause = clauses.get(0);
        assertThat(clause.category()).isEqualTo("manual_review");
        assertThat(clause.code()).isEqualTo("1.4.1");
        assertThat(clause.title()).isEqualTo("投标保证金");
        assertThat(clause.body()).isEmpty();
        assertThat(clause.ruleRef()).contains("招标方未填列");
        assertThat(clause.enabled()).isTrue();
    }

    @Test
    void tableRowSplitsCodeTitleAndBody() {
        List<BidClauseDraft> clauses = BidClauseClassifier.categorize(List.of(
                block(0, "table_row", "1.2 | 资格要求 | 具有独立法人资格", "", "",
                        List.of("1.2", "资格要求", "具有独立法人资格"))));

        BidClauseDraft clause = clauses.get(0);
        assertThat(clause.code()).isEqualTo("1.2");
        assertThat(clause.title()).isEqualTo("资格要求");
        assertThat(clause.body()).isEqualTo("具有独立法人资格");
        assertThat(clause.category()).isEqualTo("qualification");
    }

    @Test
    void lowSignalStaysInTableButDisabled() {
        List<BidClauseDraft> clauses = BidClauseClassifier.categorize(List.of(
                block(0, "para", "投标文件包含目录", "", "", List.of())));

        BidClauseDraft clause = clauses.get(0);
        assertThat(clause.category()).isEqualTo("drafting");
        assertThat(clause.enabled()).isFalse();
        assertThat(clause.ruleRef()).contains("低信号");
    }

    @Test
    void headingWithoutObligationIsSkippedButRedlineLeadKept() {
        List<BidClauseDraft> clauses = BidClauseClassifier.categorize(List.of(
                block(0, "heading", "第一章 招标公告", "", "", List.of()),
                block(1, "heading", "3.1.1.2 投标人有以下情形之一的，评标委员会应当否决其投标：", "", "", List.of())));

        assertThat(clauses).hasSize(1);
        assertThat(clauses.get(0).category()).isEqualTo("disqualify");
        assertThat(clauses.get(0).ruleRef()).contains("编号标题带义务词");
        assertThat(clauses.get(0).seq()).isZero();
    }

    @Test
    void bodyAndTitleAreTruncatedByCodePoints() {
        String longBody = "投".repeat(1300);
        List<BidClauseDraft> clauses = BidClauseClassifier.categorize(List.of(
                block(0, "para", "5.2 投标人应当提供营业执照 " + longBody, "", "", List.of())));

        BidClauseDraft clause = clauses.get(0);
        assertThat(clause.body().codePointCount(0, clause.body().length())).isEqualTo(1200);
        assertThat(clause.title().codePointCount(0, clause.title().length())).isLessThanOrEqualTo(120);
    }

    @Test
    void keywordsAreSortedUniqueAndCapped() {
        List<BidClauseDraft> clauses = BidClauseClassifier.categorize(List.of(
                block(0, "para", "5.2 投标人应当提交营业执照、资质证书、资质等级、许可证、"
                        + "登记证书、法人证书、开户许可、授权书、授权委托、资格证明", "", "", List.of())));

        List<String> keywords = clauses.get(0).keywords();
        assertThat(keywords).isSorted().contains("应当", "营业执照", "资质证书");
        assertThat(keywords).hasSize(4);
    }

    @Test
    void assistCandidatesOnlyTakeUnmatchedObligationBlocksInReviewChapters() {
        List<BidClauseBlock> candidates = BidClauseClassifier.assistCandidates(List.of(
                block(0, "para", "投标人需在开标前完成现场踏勘并签到", "第二章 投标人须知", "", List.of()),
                block(1, "para", "投标人应当提供营业执照", "第二章 投标人须知", "", List.of()),
                block(2, "para", "投标人需在开标前完成现场踏勘并签到", "第一章 招标公告", "", List.of()),
                block(3, "heading", "投标人需在开标前完成现场踏勘并签到", "第二章 投标人须知", "", List.of())));

        assertThat(candidates).hasSize(1);
        assertThat(candidates.get(0).seq()).isZero();
    }

    private static BidClauseBlock block(int seq, String kind, String text, String chapter,
            String section, List<String> cells) {
        return new BidClauseBlock(seq, kind, text, chapter, section, 1, "locator", "hash", cells);
    }
}
