package com.inloe.poc.notice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class NoticeArticleAiClassifierTest {

    @Test
    void parsesJsonObjectAndValidatesTaxonomy() {
        String content = """
                ```json
                {"items":[
                  {"id":101,"categories":["新能源","建筑","不存在的标签"]},
                  {"id":"102","categories":"固废、循环经济"},
                  {"id":103,"categories":[]}
                ]}
                ```
                """;
        Map<Long, List<String>> parsed = NoticeArticleAiClassifier.parseClassifications(content);
        assertEquals(List.of("新能源", "建筑", "不存在的标签"), parsed.get(101L));
        assertEquals(List.of("循环经济", "固废"), parsed.get(102L));
        assertEquals(List.of(), parsed.get(103L));
    }

    @Test
    void parsesThinkingPrefixAndSingleCategoryField() {
        String content = "先分析一下：该公告涉及光伏储能。\n"
                + "```json\n"
                + "{\"results\":[{\"articleId\":7,\"category\":\"新能源产业\"},"
                + "{\"id\":8,\"label\":\"建筑业\"}]}\n"
                + "```";
        Map<Long, List<String>> parsed = NoticeArticleAiClassifier.parseClassifications(content);
        assertEquals(List.of("新能源"), parsed.get(7L));
        assertEquals(List.of("建筑"), parsed.get(8L));
    }

    @Test
    void parsesSingleObjectAndWrapperAndIdKeyedOutputs() {
        Map<Long, List<String>> single = NoticeArticleAiClassifier.parseClassifications(
                "{\"id\":55,\"categories\":[\"核工业\"]}");
        assertEquals(List.of("核工业"), single.get(55L));

        Map<Long, List<String>> wrapped = NoticeArticleAiClassifier.parseClassifications(
                "{\"data\":{\"id\":56,\"tags\":\"新能源、储能\"}}");
        assertEquals(List.of("新能源"), wrapped.get(56L));

        Map<Long, List<String>> keyed = NoticeArticleAiClassifier.parseClassifications(
                "{\"57\":[\"固废\"],\"58\":{\"categories\":\"建筑\"}}");
        assertEquals(List.of("固废"), keyed.get(57L));
        assertEquals(List.of("建筑"), keyed.get(58L));
    }

    @Test
    void rejectsNonJsonOutput() {
        assertThrows(IllegalStateException.class,
                () -> NoticeArticleAiClassifier.parseClassifications("这篇文章属于新能源领域"));
    }

    @Test
    void canonicalLabelsHandleCommonVariants() {
        assertEquals("固废", NoticeArticleAiClassifier.canonicalLabel("固废处理"));
        assertEquals("石油化工", NoticeArticleAiClassifier.canonicalLabel("石化"));
        assertEquals("好房子", NoticeArticleAiClassifier.canonicalLabel("绿色建筑"));
        assertEquals("科技管理", NoticeArticleAiClassifier.canonicalLabel("科技管理"));
        assertNull(NoticeArticleAiClassifier.canonicalLabel("其他"));
        assertNull(NoticeArticleAiClassifier.canonicalLabel("未分类"));
        assertTrue(NoticeArticleAiClassifier.TAXONOMY.contains("六张网"));
    }

    @Test
    void promptContainsLabelsAndArticleIds() {
        String prompt = NoticeArticleAiClassifier.buildUserPrompt(List.of(
                new NoticeSiteRepository.ArticleClassifyRow(11, 1, "关于组织申报光伏储能项目的通知", "内容摘要")));
        assertTrue(prompt.contains("[11] 标题：关于组织申报光伏储能项目的通知"));
        assertTrue(prompt.contains("新能源"));
        assertTrue(prompt.contains("建筑"));
    }

    @Test
    void promptContainsSiteCategoriesExistingLabelsAndOpenRule() {
        String prompt = NoticeArticleAiClassifier.buildUserPrompt(List.of(
                new NoticeSiteRepository.ArticleClassifyRow(12, 1, "关于组织申报人工智能项目的通知", "内容摘要")),
                List.of("科学技术", "发展改革"), List.of("人工智能"));
        assertTrue(prompt.contains("站点清单分类（可选用）：科学技术、发展改革"));
        assertTrue(prompt.contains("已新增分类（可复用）：人工智能"));
        assertTrue(prompt.contains("如果所有已有标签都不匹配，请新增 1-2 个简洁的分类名"));
    }
}
