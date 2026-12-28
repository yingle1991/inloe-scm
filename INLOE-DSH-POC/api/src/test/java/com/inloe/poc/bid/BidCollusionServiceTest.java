package com.inloe.poc.bid;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BidCollusionServiceTest {

    private static final String TENANT = "tenant_001";
    private static final String PROJECT = "project_001";

    private final BidDocumentRepository documents = mock(BidDocumentRepository.class);
    private final BidBlockStore blocks = mock(BidBlockStore.class);
    private final BidFindingStore findings = mock(BidFindingStore.class);
    private final BidCollusionService service = new BidCollusionService(documents, blocks, findings);

    @Test
    void returnsNoBiddersWhenProjectHasNoBidDocuments() {
        when(documents.list(TENANT, PROJECT, null, null, 300)).thenReturn(List.of());

        Map<String, Object> view = service.scan(TENANT, PROJECT);

        assertThat(view.get("state")).isEqualTo("NO_BIDDERS");
        assertThat(view.get("signalCount")).isEqualTo(0);
        assertThat(view.get("limitations").toString()).contains("仅基于已解析文本层");
    }

    @Test
    void needsMoreBiddersWhenOnlyOneParsedBidder() {
        when(documents.list(TENANT, PROJECT, null, null, 300))
                .thenReturn(List.of(doc("d1", "bid", "甲建设集团有限公司", "PARSED", "h1")));

        Map<String, Object> view = service.scan(TENANT, PROJECT);

        assertThat(view.get("state")).isEqualTo("NEED_MORE_BIDDERS");
        assertThat(view.get("bidderCount")).isEqualTo(1);
        assertThat(view.get("parsedBidders")).isEqualTo(1);
        assertThat(view.get("stateMessage").toString()).contains("至少需要 2 家投标人");
    }

    @Test
    void detectsContactPersonDuplicateFileMentionAndOverlapSignals() {
        String bidderA = "甲建设集团有限公司";
        String bidderB = "乙工程有限公司";
        when(documents.list(TENANT, PROJECT, null, null, 300)).thenReturn(List.of(
                doc("d1", "bid", bidderA, "PARSED", "same_hash"),
                doc("d2", "bid", bidderB, "PARSED", "same_hash")));
        stubTenderBlocks(Map.of("document_id", "td1", "page", 1,
                "text", "招标人联系电话：13800138000，邮箱 tender@example.com"));
        stubBidBlocks(
                block("d1", 1, "投标人联系电话：13800138000，商务联系：13900139000。法定代表人：张三。"),
                block("d1", 2, overlapSentence("一")),
                block("d1", 3, overlapSentence("二")),
                block("d1", 4, overlapSentence("三")),
                block("d2", 1, "联系电话：13900139000。法定代表人：张三。本项目由甲建设集团有限公司控股。"),
                block("d2", 2, overlapSentence("一")),
                block("d2", 3, overlapSentence("二")),
                block("d2", 4, overlapSentence("三")));
        when(findings.list(TENANT, PROJECT, null, null, null, null, null, null, null, 5000))
                .thenReturn(List.of(
                        finding("fnd_d", "D02", "suspect", "HIGH", "人员交叉"),
                        finding("fnd_a", "A05", "violated", "HIGH", "非围串标")));

        Map<String, Object> view = service.scan(TENANT, PROJECT);

        assertThat(view.get("state")).isEqualTo("READY");
        assertThat(view.get("riskLevel")).isEqualTo("HIGH");
        assertThat(view.get("tone")).isEqualTo("bad");
        List<Map<String, Object>> signals = mapList(view.get("signals"));
        assertThat(signals).extracting(s -> s.get("code"))
                .contains("D01", "D02", "D03", "D04", "D05");
        assertThat(signals.stream().filter(s -> "D01".equals(s.get("code"))).count()).isEqualTo(1);
        Map<String, Object> contact = signals.stream()
                .filter(s -> "D01".equals(s.get("code"))).findFirst().orElseThrow();
        assertThat(contact.get("summary").toString()).contains("139****9000");
        assertThat(contact.get("summary").toString()).doesNotContain("13900139000");
        assertThat(contact.get("evidence").toString()).doesNotContain("13800138000", "13900139000");
        assertThat(view.get("aiFindingCount")).isEqualTo(1);
        assertThat(mapList(view.get("aiFindings"))).extracting(f -> f.get("checkCode"))
                .containsExactly("D02");
        assertThat(view.get("summary").toString()).contains("1 条 D 类 AI 结论");
    }

    @Test
    void reportsNoSignalsWhenBiddersShareNothing() {
        when(documents.list(TENANT, PROJECT, null, null, 300)).thenReturn(List.of(
                doc("d1", "bid", "甲建设集团有限公司", "PARSED", "h1"),
                doc("d2", "bid", "乙工程有限公司", "PARSED", "h2")));
        stubTenderBlocks();
        stubBidBlocks(
                block("d1", 1, "甲建设集团有限公司 投标报价明细表 项目负责人 李四 联系电话 13700137001"),
                block("d2", 1, "乙工程有限公司 施工组织设计方案 项目负责人 王五 联系电话 13600136002"));
        when(findings.list(TENANT, PROJECT, null, null, null, null, null, null, null, 5000))
                .thenReturn(List.of());

        Map<String, Object> view = service.scan(TENANT, PROJECT);

        assertThat(view.get("state")).isEqualTo("READY");
        assertThat(view.get("signalCount")).isEqualTo(0);
        assertThat(view.get("riskLevel")).isEqualTo("NONE");
        assertThat(view.get("tone")).isEqualTo("ok");
        assertThat(view.get("stateLabel")).isEqualTo("未发现明显线索");
    }

    private void stubTenderBlocks(Map<String, Object>... rows) {
        when(blocks.textsForKinds(eq(TENANT), eq(PROJECT), eq(List.of("tender", "addendum", "clarify")),
                eq(1500))).thenReturn(List.of(rows));
    }

    private void stubBidBlocks(Map<String, Object>... rows) {
        when(blocks.textsForKinds(eq(TENANT), eq(PROJECT), eq(List.of("bid", "boq")), eq(6000)))
                .thenReturn(List.of(rows));
    }

    private static Map<String, Object> block(String docId, int page, String text) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("document_id", docId);
        row.put("page", page);
        row.put("locator", "");
        row.put("text", text);
        return row;
    }

    private static String overlapSentence(String tag) {
        return "本章节为共同编制的技术方案" + tag + "，详细说明施工组织设计、质量保证体系、安全文明施工措施、"
                + "进度计划安排、人员设备配置以及售后服务承诺等完整内容，供评标委员会审查。";
    }

    private static Map<String, Object> finding(String id, String code, String verdict, String severity,
            String evidence) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("findingId", id);
        row.put("checkCode", code);
        row.put("subject", "甲建设集团有限公司");
        row.put("verdict", verdict);
        row.put("level", "Level-2");
        row.put("severity", severity);
        row.put("evidence", evidence);
        row.put("suggestion", "人工复核");
        row.put("status", "open");
        return row;
    }

    private static BidDocumentView doc(String id, String kind, String subject, String parseStatus, String hash) {
        return new BidDocumentView(id, TENANT, PROJECT, id + ".pdf", kind, subject, "v1",
                "application/pdf", 1024L, hash, "key/" + id, "READY", parseStatus,
                10, "rt_" + id, LocalDateTime.of(2026, 12, 19, 9, 0));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> mapList(Object value) {
        return value instanceof List<?> list ? (List<Map<String, Object>>) list : List.of();
    }
}
