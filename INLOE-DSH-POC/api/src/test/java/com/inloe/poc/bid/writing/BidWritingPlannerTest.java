package com.inloe.poc.bid.writing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BidWritingPlannerTest {

    @Test
    void plansFormatChaptersAndTableComposition() {
        List<Map<String, Object>> blocks = new ArrayList<>();
        blocks.add(block("heading", "第二部分 投标单位须知", "第二部分", "第二部分", "L1"));
        blocks.add(block("heading", "2.3 投标文件组成", "第二部分", "第二部分", "L2"));
        blocks.add(block("table_row", "报价文件分类|文件内容描述|备注", "第二部分", "第二部分", "L3"));
        blocks.add(block("table_row", "资格审查部分|《资格审查文件编制要求》详见附件|按格式提供",
                "第二部分", "第二部分", "L4"));
        blocks.add(block("table_row", "技术部分|《技术标书编制要求》详见附件", "第二部分", "第二部分", "L5"));
        blocks.add(block("table_row",
                "投标函|致：招标人 我方投标总价为人民币____元（大写）____，签字盖章。", "第二部分",
                "第二部分", "L6"));
        blocks.add(block("heading", "第九部分 投标文件附件", "第九部分", "第九部分", "L7"));
        blocks.add(block("table_row", "附件1|服务承诺函|签字盖章", "第九部分", "第九部分", "L8"));

        BidWritingPlanner.Outline outline = BidWritingPlanner.plan(blocks, 100, 10);

        assertEquals("tender_format", outline.source());
        assertFalse(outline.needsReview());
        List<BidWritingPlanner.OutlineChapter> chapters = outline.chapters();
        assertEquals(3, chapters.size());
        assertEquals("资格审查部分", chapters.get(0).title());
        assertEquals("locked_outline", chapters.get(0).chapterType());
        assertEquals(100, chapters.get(0).targetWords());
        assertTrue(chapters.get(0).brief().contains("扩写"));
        assertTrue(chapters.get(0).templateSource().isEmpty());
        assertEquals("技术部分", chapters.get(1).title());
        assertEquals("locked_outline", chapters.get(1).chapterType());
        assertEquals("投标函", chapters.get(2).title());
        assertEquals("locked_template", chapters.get(2).chapterType());
        assertEquals(0, chapters.get(2).targetWords());
        assertTrue(chapters.get(2).templateSource().contains("招标文件要求：致：招标人"));
        assertTrue(chapters.get(2).templateSource().contains("签字盖章"));
        assertFalse(chapters.get(2).needsReview());
        assertEquals("L6", chapters.get(2).templateLocator());
        assertTrue(outline.notes().contains("模板章 1 个"));
        assertTrue(outline.notes().contains("扩写章 2 个"));
        assertTrue(chapters.stream().noneMatch(c -> c.title().startsWith("附件1")));
    }

    @Test
    void templateChapterWithoutBodyNeedsReview() {
        List<Map<String, Object>> blocks = new ArrayList<>();
        blocks.add(block("heading", "第七章 投标文件格式", "第七章", "第七章", "L1"));
        blocks.add(block("heading", "投标函", "第七章", "第七章", "L2"));
        blocks.add(block("heading", "技术方案", "第七章", "第七章", "L3"));

        BidWritingPlanner.Outline outline = BidWritingPlanner.plan(blocks, 120, 10);

        assertEquals("tender_format", outline.source());
        assertTrue(outline.needsReview());
        assertEquals(2, outline.chapters().size());
        BidWritingPlanner.OutlineChapter letter = outline.chapters().get(0);
        assertEquals("投标函", letter.title());
        assertEquals("locked_template", letter.chapterType());
        assertTrue(letter.needsReview());
        assertTrue(letter.brief().contains("未识别到完整模板正文"));
        BidWritingPlanner.OutlineChapter tech = outline.chapters().get(1);
        assertEquals("技术方案", tech.title());
        assertEquals("locked_outline", tech.chapterType());
        assertFalse(tech.needsReview());
        assertEquals(120, tech.targetWords());
        assertTrue(outline.notes().contains("请人工确认"));
    }

    @Test
    void fallsBackWhenNoFormatSection() {
        List<Map<String, Object>> blocks = List.of(
                block("heading", "第一章 招标公告", "第一章", "第一章", "L1"),
                block("para", "本项目采用公开招标方式。", "第一章", "第一章", "L2"));

        BidWritingPlanner.Outline outline = BidWritingPlanner.plan(blocks, 100, 10);

        assertEquals("fallback", outline.source());
        assertTrue(outline.needsReview());
        assertEquals(5, outline.chapters().size());
        assertEquals("投标函及投标承诺", outline.chapters().get(0).title());
        assertTrue(outline.chapters().stream().allMatch(c -> "locked_outline".equals(c.chapterType())
                && c.needsReview() && "通用目录".equals(c.templateLocator())));
        assertTrue(outline.notes().contains("未在招标文件中识别到明确的投标文件格式"));
    }

    @Test
    void fallsBackWhenFormatSectionHasNoChapters() {
        List<Map<String, Object>> blocks = List.of(
                block("heading", "投标文件格式", "第七章", "第七章", "L1"),
                block("para", "以下空白，无目录。", "第七章", "第七章", "L2"));

        BidWritingPlanner.Outline outline = BidWritingPlanner.plan(blocks, 100, 10);

        assertEquals("fallback", outline.source());
        assertTrue(outline.needsReview());
        assertTrue(outline.notes().contains("未能拆分出明确目录"));
    }

    @Test
    void attachmentRowCombinesTitleAndSkipsHeaderRows() {
        List<Map<String, Object>> blocks = new ArrayList<>();
        blocks.add(block("heading", "第九章 响应文件格式", "第九章", "第九章", "L1"));
        blocks.add(block("table_row", "序号|附件|备注", "第九章", "第九章", "L2"));
        blocks.add(block("table_row", "附件1|投标函（格式）|致：招标人 我方报价人民币____元 签字盖章",
                "第九章", "第九章", "L3"));
        blocks.add(block("table_row", "附件2|技术方案|提供详细实施方案", "第九章", "第九章", "L4"));

        BidWritingPlanner.Outline outline = BidWritingPlanner.plan(blocks, 100, 10);

        assertEquals(2, outline.chapters().size());
        assertEquals("附件1 投标函（格式）", outline.chapters().get(0).title());
        assertEquals("locked_template", outline.chapters().get(0).chapterType());
        assertFalse(outline.chapters().get(0).needsReview());
        assertEquals("附件2 技术方案", outline.chapters().get(1).title());
        assertEquals("locked_outline", outline.chapters().get(1).chapterType());
        assertTrue(outline.chapters().get(1).brief().contains("招标文件目录"));
    }

    @Test
    void classifyPrefersOutlineKeywordsAndCapsChapterCount() {
        assertEquals("locked_outline", BidWritingPlanner.classify("技术方案与投标函"));
        assertEquals("locked_template", BidWritingPlanner.classify("法定代表人授权委托书"));
        assertEquals("locked_outline", BidWritingPlanner.classify("商务部分"));
        assertEquals("locked_template", BidWritingPlanner.classify("报价表"));
        assertTrue(BidWritingPlanner.validTemplateText("致：招标人\n我方投标总价为人民币____元"));
        assertFalse(BidWritingPlanner.validTemplateText("格式"));

        List<Map<String, Object>> blocks = new ArrayList<>();
        blocks.add(block("heading", "投标文件格式", "第七章", "第七章", "L0"));
        for (int i = 1; i <= 5; i++) {
            blocks.add(block("heading", "第" + i + "项响应方案", "第七章", "第七章", "L" + i));
        }
        BidWritingPlanner.Outline outline = BidWritingPlanner.plan(blocks, 100, 3);
        assertEquals(3, outline.chapters().size());
    }

    @Test
    void stopsAtNextSameLevelSectionWhenLevelIsAvailable() {
        List<Map<String, Object>> blocks = new ArrayList<>();
        blocks.add(blockWithLevel("heading", "2.3投标文件组成", "2.3投标文件组成", "第二部分", "L1", 3));
        blocks.add(blockWithLevel("table_row", "资格审查部分|《资格审查文件编制要求》详见附件", "2.3投标文件组成",
                "第二部分", "L2", null));
        blocks.add(blockWithLevel("table_row", "技术部分|《技术标书编制要求》详见附件", "2.3投标文件组成",
                "第二部分", "L3", null));
        blocks.add(blockWithLevel("table_row", "其他内容|对招标文件异议、特殊说明等（需盖章扫描件）", "2.3投标文件组成",
                "第二部分", "L4", null));
        blocks.add(blockWithLevel("heading", "2.4答疑方式、回标方式", "2.4答疑方式", "第二部分", "L5", 3));
        blocks.add(blockWithLevel("heading", "2.5评标办法", "2.5评标办法", "第二部分", "L6", 3));

        BidWritingPlanner.Outline outline = BidWritingPlanner.plan(blocks, 100, 24);

        assertEquals("tender_format", outline.source());
        assertEquals(3, outline.chapters().size());
        assertEquals("资格审查部分", outline.chapters().get(0).title());
        assertEquals("技术部分", outline.chapters().get(1).title());
        assertEquals("其他内容", outline.chapters().get(2).title());
    }

    private static Map<String, Object> blockWithLevel(String kind, String text, String section, String chapter,
            String locator, Integer level) {
        Map<String, Object> map = block(kind, text, section, chapter, locator);
        if (level != null) {
            map.put("level", level);
        }
        return map;
    }

    private static Map<String, Object> block(String kind, String text, String section, String chapter,
            String locator) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("kind", kind);
        map.put("text", text);
        map.put("section", section);
        map.put("chapter", chapter);
        map.put("locator", locator);
        return map;
    }
}
