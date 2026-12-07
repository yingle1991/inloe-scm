package com.inloe.poc.bid.clause;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class BidThemeIndexerTest {

    @Test
    void mostAnchorHitsWinsAcrossThemes() {
        BidThemeIndexer.Assignment assignment = BidThemeIndexer.assign(
                "拟派项目经理须具备PMP证书", "", "", "");

        assertThat(assignment.theme()).isEqualTo("personnel");
        assertThat(assignment.themeLabel()).isEqualTo("人员与团队");
        assertThat(assignment.themeRule()).startsWith("personnel:").contains("license:");
    }

    @Test
    void tieBreaksByDeclarationOrder() {
        BidThemeIndexer.Assignment assignment = BidThemeIndexer.assign("营业执照和审计报告", "", "", "");

        assertThat(assignment.theme()).isEqualTo("license");
        assertThat(assignment.themeRule()).contains("finance:审计报告");
    }

    @Test
    void weakWordsOnlyUsedWhenNothingStrong() {
        BidThemeIndexer.Assignment assignment = BidThemeIndexer.assign("系统说明", "", "", "");

        assertThat(assignment.theme()).isEqualTo("evaluation");
        assertThat(assignment.themeRule()).isEqualTo("evaluation:说明");
    }

    @Test
    void humanResourcesMaskedBeforeMatching() {
        assertThat(BidThemeIndexer.assign("人力资源部", "", "", "").theme())
                .isEqualTo(BidThemeIndexer.UNCLASSIFIED);
    }

    @Test
    void chapterUsedWhenTitleBodySectionEmpty() {
        BidThemeIndexer.Assignment assignment =
                BidThemeIndexer.assign("", "", "", "投标保证金缴纳说明");

        assertThat(assignment.theme()).isEqualTo("bond");
    }

    @Test
    void textTruncatedBeforeMatching() {
        assertThat(BidThemeIndexer.assign("", "保证金" + "项".repeat(1300), "", "").theme())
                .isEqualTo("bond");
        assertThat(BidThemeIndexer.assign("", "项".repeat(1300) + "保证金", "", "").theme())
                .isEqualTo(BidThemeIndexer.UNCLASSIFIED);
    }

    @Test
    void themeRuleKeepsAtMostFourEntries() {
        BidThemeIndexer.Assignment assignment = BidThemeIndexer.assign(
                "营业执照 业绩 保证金 报价 工期 评分 技术参数 专利", "", "", "");

        assertThat(assignment.themeRule().split(",")).hasSize(4);
    }
}
