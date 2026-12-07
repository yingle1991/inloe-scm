package com.inloe.poc.bid.parse;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class BidTextTest {

    @Test
    void chapterAndAttachmentAreLevelOne() {
        assertThat(BidText.headingLevel("第一章 招标公告", "").level()).isEqualTo(1);
        assertThat(BidText.headingLevel("附件一 投标函格式", "").level()).isEqualTo(1);
    }

    @Test
    void numberedSectionsInferDepthFromDots() {
        assertThat(BidText.headingLevel("1.4 投标人资格要求", "").level()).isEqualTo(3);
        assertThat(BidText.headingLevel("1.4.2 资格证明文件", "").level()).isEqualTo(4);
    }

    @Test
    void itemNumberIsLevelTwo() {
        assertThat(BidText.headingLevel("一、投标人须知", "").level()).isEqualTo(2);
        assertThat(BidText.headingLevel("3、评审办法", "").level()).isEqualTo(2);
    }

    @Test
    void styleBeatsRegexAndSentenceEndStopsHeading() {
        assertThat(BidText.headingLevel("总则", "Heading 2").level()).isEqualTo(2);
        assertThat(BidText.headingLevel("第一章 招标公告。", "").level()).isZero();
    }

    @Test
    void overlongTextIsNotHeading() {
        String longLine = "第一条 " + "很长的正文".repeat(20);
        assertThat(BidText.headingLevel(longLine, "").level()).isZero();
    }

    @Test
    void tocEntrySplitsTitleAndPrintedPage() {
        BidText.TocEntry entry = BidText.tocEntry("第四章 合同条款 12");
        assertThat(entry.title()).isEqualTo("第四章 合同条款");
        assertThat(entry.page()).isEqualTo(12);
        assertThat(BidText.tocEntry("第四章 合同条款 2026").page()).isNull();
    }

    @Test
    void matchTocBackfillsFullChapterTitle() {
        List<BidText.TocEntry> toc = List.of(
                new BidText.TocEntry("第四章 合同条款", 12),
                new BidText.TocEntry("第五章 投标文件格式", 30));
        BidText.TocEntry hit = BidText.matchToc(toc, "合同条款");
        assertThat(hit).isNotNull();
        assertThat(hit.title()).isEqualTo("第四章 合同条款");
        assertThat(hit.page()).isEqualTo(12);
    }

    @Test
    void normalizeCollapsesAllWhitespace() {
        assertThat(BidText.normalize("  第一章\u3000 招标\u00A0公告 \t")).isEqualTo("第一章 招标 公告");
    }

    @Test
    void fingerprintIgnoresWhitespace() {
        assertThat(BidText.fingerprint("第一章 招标公告")).isEqualTo(BidText.fingerprint("第一章招标公告"));
        assertThat(BidText.fingerprint("甲")).isNotEqualTo(BidText.fingerprint("乙"));
    }

    @Test
    void locatorCarriesChapterSectionAndTableCoordinates() {
        String locator = BidText.buildLocator("招标文件.docx", "第一章 总则", "1.1 项目概况",
                7, 3, 1, 4);
        assertThat(locator).isEqualTo("招标文件.docx § 第一章 总则 § 1.1 项目概况 · 表T1行4 · 块#7 · 第3页");
    }

    @Test
    void trackerPrefersSubsectionThenSection() {
        BidText.Tracker tracker = new BidText.Tracker();
        tracker.feed(1, "第一章 总则");
        tracker.feed(2, "1.1 项目概况");
        assertThat(tracker.chapter()).isEqualTo("第一章 总则");
        assertThat(tracker.section()).isEqualTo("1.1 项目概况");
        tracker.feed(3, "1.1.1 项目名称");
        assertThat(tracker.section()).isEqualTo("1.1.1 项目名称");
        assertThat(tracker.tree()).hasSize(3);
    }
}
