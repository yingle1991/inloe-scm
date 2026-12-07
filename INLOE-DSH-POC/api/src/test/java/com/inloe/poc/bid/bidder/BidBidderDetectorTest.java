package com.inloe.poc.bid.bidder;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class BidBidderDetectorTest {

    private static final String COMPANY = "北京金隅数字科技有限公司";

    @Test
    void orgNamesTrimsSentencePrefixAndSkipsAgents() {
        assertThat(BidBidderDetector.orgNames("本项目由" + COMPANY + "实施")).contains(COMPANY);
        assertThat(BidBidderDetector.orgNames("北京招标代理有限公司")).isEmpty();
        assertThat(BidBidderDetector.orgNames("股份有限公司")).isEmpty();
    }

    @Test
    void labelDeclarationGetsHighestScore() {
        Map<String, Object> result = detect("技术标.docx",
                List.of(new BidBidderDetector.Block(1, "para", "投标人名称：" + COMPANY + "（盖章）",
                        "封面", 1, "技术标.docx｜封面 · 块#1")),
                Set.of());

        assertThat(result).containsEntry("suggested", COMPANY).containsEntry("confidence", "medium");
        assertThat(result).containsEntry("noTextLayer", false);
        assertThat(candidates(result).get(0)).containsEntry("name", COMPANY);
        assertThat(candidates(result).get(0).get("sources")).asList().contains("label", "text");
    }

    @Test
    void labelPlusAnchorReachesHighConfidence() {
        Map<String, Object> result = detect("技术标.docx",
                List.of(
                        new BidBidderDetector.Block(1, "para", "投标人名称：" + COMPANY, "封面", 1, "loc1"),
                        new BidBidderDetector.Block(2, "para", "统一社会信用代码：" + COMPANY, "资格声明", 2, "loc2"),
                        new BidBidderDetector.Block(3, "para", COMPANY + " 营业执照复印件", "附件", 20, "loc3")),
                Set.of());

        assertThat(result).containsEntry("suggested", COMPANY).containsEntry("confidence", "high");
    }

    @Test
    void tenderNamesPenaltySuppressesTenderOwner() {
        Map<String, Object> result = detect(COMPANY + "投标文件.docx", List.of(), Set.of(COMPANY));

        assertThat(result).containsEntry("suggested", null).containsEntry("confidence", "none");
    }

    @Test
    void shortWritingMergesIntoLongWriting() {
        Map<String, Object> result = detect("技术标.docx",
                List.of(
                        new BidBidderDetector.Block(1, "para", "投标人名称：" + COMPANY, "封面", 1, "loc1"),
                        new BidBidderDetector.Block(2, "para", "金隅数字科技有限公司（盖章）", "落款", 9, "loc2")),
                Set.of());

        assertThat(candidates(result)).hasSize(1);
        assertThat(candidates(result).get(0)).containsEntry("name", COMPANY).containsEntry("freq", 2);
    }

    @Test
    void scannedDocumentFallsBackToFilenameWithLowConfidence() {
        Map<String, Object> result = detect(COMPANY + "投标文件.pdf", List.of(), Set.of());

        assertThat(result).containsEntry("suggested", COMPANY).containsEntry("confidence", "low")
                .containsEntry("noTextLayer", true);
        assertThat(result.get("note")).asString().contains("扫描件");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> candidates(Map<String, Object> result) {
        return (List<Map<String, Object>>) result.get("candidates");
    }

    private static Map<String, Object> detect(String name, List<BidBidderDetector.Block> blocks,
            Set<String> tenderNames) {
        return BidBidderDetector.detect(
                new BidBidderDetector.Document("doc_1", name, "bid", null), blocks, tenderNames, null);
    }
}
