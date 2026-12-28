package com.inloe.poc.notice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
        assertEquals(List.of("AI建筑", "新能源"), parsed.get(101L));
        assertEquals(List.of("固废", "循环经济"), parsed.get(102L));
        assertEquals(List.of("其它"), parsed.get(103L));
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
        assertEquals(List.of("AI建筑"), parsed.get(8L));
    }

    @Test
    void parsesSingleObjectAndWrapperAndIdKeyedOutputs() {
        Map<Long, List<String>> single = NoticeArticleAiClassifier.parseClassifications(
                "{\"id\":55,\"categories\":[\"科技项目\"]}");
        assertEquals(List.of("科技项目"), single.get(55L));

        Map<Long, List<String>> wrapped = NoticeArticleAiClassifier.parseClassifications(
                "{\"data\":{\"id\":56,\"tags\":\"新能源、储能\"}}");
        assertEquals(List.of("新能源"), wrapped.get(56L));

        Map<Long, List<String>> keyed = NoticeArticleAiClassifier.parseClassifications(
                "{\"57\":[\"固废\"],\"58\":{\"categories\":\"建筑\"}}");
        assertEquals(List.of("固废"), keyed.get(57L));
        assertEquals(List.of("AI建筑"), keyed.get(58L));
    }

    @Test
    void rejectsNonJsonOutput() {
        assertThrows(IllegalStateException.class,
                () -> NoticeArticleAiClassifier.parseClassifications("这篇文章属于新能源领域"));
    }

    @Test
    void canonicalLabelsHandleCommonVariants() {
        assertEquals("固废", NoticeArticleAiClassifier.canonicalLabel("固废处理"));
        assertEquals("好房子", NoticeArticleAiClassifier.canonicalLabel("绿色建筑"));
        assertEquals("科技管理", NoticeArticleAiClassifier.canonicalLabel("科技管理"));
        assertEquals("其它", NoticeArticleAiClassifier.canonicalLabel("其它"));
        assertEquals("其它", NoticeArticleAiClassifier.canonicalLabel("其他"));
        assertEquals("其它", NoticeArticleAiClassifier.canonicalLabel("未分类"));
        assertEquals("其它", NoticeArticleAiClassifier.canonicalLabel("other"));
        assertEquals("人工智能", NoticeArticleAiClassifier.canonicalLabel("ai"));
        assertEquals("科技管理", NoticeArticleAiClassifier.canonicalLabel("tech_admin"));
        assertEquals("科技项目", NoticeArticleAiClassifier.canonicalLabel("tech-project"));
        assertEquals("AI建筑", NoticeArticleAiClassifier.canonicalLabel("aibuilding"));
        assertEquals("AI建筑", NoticeArticleAiClassifier.canonicalLabel("建筑"));
        assertEquals("AI建筑", NoticeArticleAiClassifier.canonicalLabel("AI建筑"));
        assertEquals("AI建筑", NoticeArticleAiClassifier.canonicalLabel("ai建筑"));
        assertEquals("发改", NoticeArticleAiClassifier.canonicalLabel("fagai"));
        assertEquals("工信", NoticeArticleAiClassifier.canonicalLabel("gongxin"));
        assertEquals("科技", NoticeArticleAiClassifier.canonicalLabel("keji"));
        assertEquals("数智化转型", NoticeArticleAiClassifier.canonicalLabel("DigitalIntelligence"));
        assertEquals("数智化转型", NoticeArticleAiClassifier.canonicalLabel("数字化转型"));
        assertEquals("六张网（水网）", NoticeArticleAiClassifier.canonicalLabel("sixnetworksA"));
        assertEquals("六张网（水网）", NoticeArticleAiClassifier.canonicalLabel("水网"));
        assertEquals("六张网（新型电网）", NoticeArticleAiClassifier.canonicalLabel("sixnetworksB"));
        assertEquals("六张网（算力网）", NoticeArticleAiClassifier.canonicalLabel("算力网"));
        assertEquals("六张网（新一代通信网）", NoticeArticleAiClassifier.canonicalLabel("新一代通信网"));
        assertEquals("六张网（城市地下管网）", NoticeArticleAiClassifier.canonicalLabel("地下管网"));
        assertEquals("六张网（物流网）", NoticeArticleAiClassifier.canonicalLabel("sixnetworksF"));
        assertNull(NoticeArticleAiClassifier.canonicalLabel("六张网"));
        assertNull(NoticeArticleAiClassifier.canonicalLabel("sixnetworks"));
        assertNull(NoticeArticleAiClassifier.canonicalLabel("不存在的标签"));
        assertNull(NoticeArticleAiClassifier.canonicalLabel("石油化工"));
        assertNull(NoticeArticleAiClassifier.canonicalLabel("核工业"));
        assertNull(NoticeArticleAiClassifier.canonicalLabel("通知公告"));
        assertEquals("其它", NoticeArticleAiClassifier.canonicalOrOther("航空航天"));
        assertTrue(NoticeArticleAiClassifier.TAXONOMY.contains("发改"));
        assertTrue(NoticeArticleAiClassifier.TAXONOMY.contains("工信"));
        assertTrue(NoticeArticleAiClassifier.TAXONOMY.contains("科技"));
        assertTrue(NoticeArticleAiClassifier.TAXONOMY.contains("数智化转型"));
        assertTrue(NoticeArticleAiClassifier.TAXONOMY.contains("六张网（水网）"));
        assertTrue(NoticeArticleAiClassifier.TAXONOMY.contains("六张网（新型电网）"));
        assertTrue(NoticeArticleAiClassifier.TAXONOMY.contains("六张网（算力网）"));
        assertTrue(NoticeArticleAiClassifier.TAXONOMY.contains("六张网（新一代通信网）"));
        assertTrue(NoticeArticleAiClassifier.TAXONOMY.contains("六张网（城市地下管网）"));
        assertTrue(NoticeArticleAiClassifier.TAXONOMY.contains("六张网（物流网）"));
        assertTrue(NoticeArticleAiClassifier.TAXONOMY.contains("AI建筑"));
        assertTrue(NoticeArticleAiClassifier.TAXONOMY.contains("其它"));
        assertFalse(NoticeArticleAiClassifier.TAXONOMY.contains("六张网"));
        assertFalse(NoticeArticleAiClassifier.TAXONOMY.contains("建筑"));
        assertFalse(NoticeArticleAiClassifier.TAXONOMY.contains("其他"));
        assertFalse(NoticeArticleAiClassifier.TAXONOMY.contains("石油化工"));
        assertFalse(NoticeArticleAiClassifier.TAXONOMY.contains("通知公告"));
        assertEquals(30, NoticeArticleAiClassifier.TAXONOMY.size());
    }

    @Test
    void categoryKeysUseNoHyphenAndRenameBuilding() {
        assertEquals("aibuilding", NoticeArticleAiClassifier.categoryKey("AI建筑"));
        assertEquals("aibuilding", NoticeArticleAiClassifier.categoryKey("建筑"));
        assertEquals("other", NoticeArticleAiClassifier.categoryKey("其它"));
        assertEquals("fagai", NoticeArticleAiClassifier.categoryKey("发改"));
        assertEquals("gongxin", NoticeArticleAiClassifier.categoryKey("工信"));
        assertEquals("keji", NoticeArticleAiClassifier.categoryKey("科技"));
        assertEquals("techproject", NoticeArticleAiClassifier.categoryKey("科技项目"));
        assertEquals("techadmin", NoticeArticleAiClassifier.categoryKey("科技管理"));
        assertEquals("basicscience", NoticeArticleAiClassifier.categoryKey("基础科学"));
        assertEquals("DigitalIntelligence", NoticeArticleAiClassifier.categoryKey("数智化转型"));
        assertEquals("sixnetworksA", NoticeArticleAiClassifier.categoryKey("六张网（水网）"));
        assertEquals("sixnetworksB", NoticeArticleAiClassifier.categoryKey("六张网（新型电网）"));
        assertEquals("sixnetworksC", NoticeArticleAiClassifier.categoryKey("六张网（算力网）"));
        assertEquals("sixnetworksD", NoticeArticleAiClassifier.categoryKey("六张网（新一代通信网）"));
        assertEquals("sixnetworksE", NoticeArticleAiClassifier.categoryKey("六张网（城市地下管网）"));
        assertEquals("sixnetworksF", NoticeArticleAiClassifier.categoryKey("六张网（物流网）"));
        assertEquals("other", NoticeArticleAiClassifier.categoryKey("六张网"));
        for (String label : NoticeArticleAiClassifier.TAXONOMY) {
            assertFalse(NoticeArticleAiClassifier.categoryKey(label).contains("-"), "key 不应包含 '-'：" + label);
        }
    }

    @Test
    void promptContainsLabelsAndArticleIds() {
        String prompt = NoticeArticleAiClassifier.buildUserPrompt(List.of(
                new NoticeSiteRepository.ArticleClassifyRow(11, 1, "关于组织申报光伏储能项目的通知", "内容摘要")));
        assertTrue(prompt.contains("[11] 标题：关于组织申报光伏储能项目的通知"));
        assertTrue(prompt.contains("新能源"));
        assertTrue(prompt.contains("AI建筑"));
        assertTrue(prompt.contains("发改"));
        assertTrue(prompt.contains("工信"));
        assertTrue(prompt.contains("科技"));
        assertTrue(prompt.contains("数智化转型"));
        assertTrue(prompt.contains("六张网（水网）"));
        assertTrue(prompt.contains("六张网（物流网）"));
        assertFalse(prompt.contains("- 六张网："));
    }

    @Test
    void promptRestrictsToFileTaxonomyAndFallsBackToOther() {
        String prompt = NoticeArticleAiClassifier.buildUserPrompt(List.of(
                new NoticeSiteRepository.ArticleClassifyRow(12, 1, "关于组织申报人工智能项目的通知", "内容摘要")));
        for (String label : NoticeArticleAiClassifier.TAXONOMY) {
            assertTrue(prompt.contains("- " + label), "缺少分类标签：" + label);
        }
        assertTrue(prompt.contains("只能从上面列出的分类标签中选择"));
        assertTrue(prompt.contains("请使用“其它”"));
        assertFalse(prompt.contains("新增 1-2 个简洁的分类名"));
    }

    @Test
    void unknownOrEmptyLabelsFallbackToOther() {
        Map<Long, List<String>> parsed = NoticeArticleAiClassifier.parseClassifications(
                "{\"items\":[{\"id\":201,\"categories\":[\"不存在的标签\"]},"
                        + "{\"id\":202,\"categories\":[\"other\"]},"
                        + "{\"id\":203,\"categories\":[]}]}");
        assertEquals(List.of("其它"), parsed.get(201L));
        assertEquals(List.of("其它"), parsed.get(202L));
        assertEquals(List.of("其它"), parsed.get(203L));
    }

    @Test
    void priorityLabelMapsInstitutionCategoryAndName() {
        assertEquals("发改", NoticeArticleAiClassifier.priorityLabel(
                new NoticeSiteRepository.ArticleClassifyRow(1, 1, "标题", "摘要", "发展改革", null, null)));
        assertEquals("工信", NoticeArticleAiClassifier.priorityLabel(
                new NoticeSiteRepository.ArticleClassifyRow(2, 1, "标题", "摘要", "工业和信息化", null, null)));
        assertEquals("科技", NoticeArticleAiClassifier.priorityLabel(
                new NoticeSiteRepository.ArticleClassifyRow(3, 1, "标题", "摘要", "科学技术", null, null)));
        assertEquals("发改", NoticeArticleAiClassifier.priorityLabel(
                new NoticeSiteRepository.ArticleClassifyRow(4, 1, "标题", "摘要", "双碳",
                        "国家发展和改革委员会", null)));
        assertEquals("工信", NoticeArticleAiClassifier.priorityLabel(
                new NoticeSiteRepository.ArticleClassifyRow(5, 1, "标题", "摘要", "通知公告",
                        "河北省工业和信息化厅", null)));
        assertEquals("科技", NoticeArticleAiClassifier.priorityLabel(
                new NoticeSiteRepository.ArticleClassifyRow(6, 1, "标题", "摘要", "通知公告",
                        "科学技术部", "科学技术部办公厅")));
        assertEquals("科技", NoticeArticleAiClassifier.priorityLabel(
                new NoticeSiteRepository.ArticleClassifyRow(61, 1, "标题", "摘要", "科学技术",
                        "科学技术部", "工业和信息化部")));
        assertEquals("发改", NoticeArticleAiClassifier.priorityLabel(
                new NoticeSiteRepository.ArticleClassifyRow(7, 1, "标题", "摘要", null,
                        null, "北京市发展和改革委员会")));
        assertNull(NoticeArticleAiClassifier.priorityLabel(
                new NoticeSiteRepository.ArticleClassifyRow(8, 1, "标题", "摘要",
                        "通知公告", "某市人民政府", "某日报")));
    }

    @Test
    void mergeWithPriorityAlwaysKeepsPriorityFirstAndCapsAtThree() {
        assertEquals(List.of("发改", "其它"), NoticeArticleAiClassifier.mergeWithPriority("发改", List.of("其它")));
        assertEquals(List.of("发改", "新能源"),
                NoticeArticleAiClassifier.mergeWithPriority("发改", List.of("新能源")));
        assertEquals(List.of("工信", "双碳", "人工智能"),
                NoticeArticleAiClassifier.mergeWithPriority("工信", List.of("双碳", "人工智能", "新能源")));
        assertEquals(List.of("科技", "科技项目"),
                NoticeArticleAiClassifier.mergeWithPriority("科技", List.of("科技", "科技项目")));
        assertEquals(List.of("科技", "新能源"),
                NoticeArticleAiClassifier.mergeWithPriority("科技", List.of("工信", "新能源")));
        assertEquals(List.of("科技", "其它"),
                NoticeArticleAiClassifier.mergeWithPriority("科技", List.of("工信", "其它")));
        assertEquals(List.of("其它"), NoticeArticleAiClassifier.mergeWithPriority(null, List.of("其它")));
    }

    @Test
    void promptIncludesInstitutionPriorityTag() {
        NoticeSiteRepository.ArticleClassifyRow row = new NoticeSiteRepository.ArticleClassifyRow(
                31, 1, "关于组织申报项目的通知", "摘要",
                "发展改革", "北京市发展和改革委员会", "市发改委");
        String prompt = NoticeArticleAiClassifier.buildUserPrompt(List.of(row));
        assertTrue(prompt.contains("机构重点标签：发改"));
        assertTrue(prompt.contains("机构必选标签"));
        assertTrue(prompt.contains("总标签数最多 3 个"));
        assertTrue(NoticeArticleAiClassifier.buildSingleUserPrompt(row)
                .contains("必选并排在第一位，再从其余分类中补选 1-2 个"));
    }

    @Test
    void classifiesWithPriorityTagBeforeModelCategories() {
        NoticeSiteRepository repository = mock(NoticeSiteRepository.class);
        NoticeSiteRepository.ArticleClassifyRow row = new NoticeSiteRepository.ArticleClassifyRow(
                501, 4, "关于光伏项目的通知", "摘要",
                "发展改革", "北京市发展和改革委员会", "市发改委");
        when(repository.listArticlesForClassify(false, 4L)).thenReturn(List.of(row));
        NoticeArticleAiClassifier classifier = new NoticeArticleAiClassifier(repository,
                (tenant, system, user) -> new NoticeArticleAiClassifier.ModelReply(
                        "{\"items\":[{\"id\":501,\"categories\":[\"新能源\"]}]}",
                        "test-provider", "test-model"),
                "tenant_001");
        try {
            assertEquals(1, classifier.classifyPendingForSite(4L));
            verify(repository).updateArticleClassification(501L, "发改,新能源");
        } finally {
            classifier.shutdown();
        }
    }

    @Test
    void priorityTagKeepsOtherFallbackWhenModelMatchesNothing() {
        NoticeSiteRepository repository = mock(NoticeSiteRepository.class);
        NoticeSiteRepository.ArticleClassifyRow row = new NoticeSiteRepository.ArticleClassifyRow(
                502, 5, "关于组织申报项目的通知", "摘要",
                "工业和信息化", "北京市经济和信息化局", "市经信局");
        when(repository.listArticlesForClassify(false, 5L)).thenReturn(List.of(row));
        NoticeArticleAiClassifier classifier = new NoticeArticleAiClassifier(repository,
                (tenant, system, user) -> new NoticeArticleAiClassifier.ModelReply(
                        "{\"items\":[{\"id\":502,\"categories\":[\"其它\"]}]}",
                        "test-provider", "test-model"),
                "tenant_001");
        try {
            assertEquals(1, classifier.classifyPendingForSite(5L));
            verify(repository).updateArticleClassification(502L, "工信,其它");
        } finally {
            classifier.shutdown();
        }
    }
}
