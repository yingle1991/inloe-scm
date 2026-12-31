package com.inloe.poc.notice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;

class NoticeMcpServiceTest {

    private NoticeSiteRepository repository;
    private NoticeMcpService service;

    @BeforeEach
    void setUp() {
        repository = mock(NoticeSiteRepository.class);
        service = new NoticeMcpService(repository,
                new NoticeMcpProperties("", 10, 50, 2000, 6000, 20000));
    }

    @Test
    void searchPassesFiltersAndCanonicalTagsToRepository() {
        NoticeSiteRepository.ArticleSummary summary = new NoticeSiteRepository.ArticleSummary(
                101L, 7L, "某市发改委", "河北", "关于新能源项目的公告", "https://example.test/101",
                LocalDate.of(2026, 12, 20), "市发改委", "新能源,建筑",
                LocalDateTime.of(2026, 12, 21, 9, 0), "摘要", 500, false,
                LocalDateTime.of(2026, 12, 21, 10, 0), LocalDateTime.of(2026, 12, 27, 8, 0));
        when(repository.searchArticles(any()))
                .thenReturn(new NoticeSiteRepository.ArticlePage(2, List.of(summary)));
        when(repository.findArticle(101L)).thenReturn(Optional.of(detail(101L, "正文内容")));

        Map<String, Object> args = new LinkedHashMap<>();
        args.put("keyword", "光伏");
        args.put("tags", List.of("energy", "建筑", "fagai"));
        args.put("tag_match", "all");
        args.put("publish_date_from", "2026-12-01");
        args.put("publish_date_to", "2026-12-27");
        args.put("crawled_at_from", "2026-12-01T08:00:00+08:00");
        args.put("crawled_at_to", "2026-12-27");
        args.put("region", "河北");
        args.put("source", "发改");
        args.put("site_id", 7);
        args.put("limit", 20);
        args.put("offset", 5);
        args.put("include_content", true);

        Map<String, Object> result = service.search(args);

        ArgumentCaptor<NoticeSiteRepository.ArticleQuery> captor =
                ArgumentCaptor.forClass(NoticeSiteRepository.ArticleQuery.class);
        verify(repository).searchArticles(captor.capture());
        NoticeSiteRepository.ArticleQuery query = captor.getValue();
        assertThat(query.siteId()).isEqualTo(7L);
        assertThat(query.keyword()).isEqualTo("光伏");
        assertThat(query.source()).isEqualTo("发改");
        assertThat(query.publishDateFrom()).isEqualTo(LocalDate.of(2026, 12, 1));
        assertThat(query.publishDateTo()).isEqualTo(LocalDate.of(2026, 12, 27));
        assertThat(query.crawledAtFrom()).isEqualTo(LocalDateTime.of(2026, 12, 1, 8, 0));
        assertThat(query.crawledAtTo()).isEqualTo(LocalDateTime.of(2026, 12, 27, 23, 59, 59, 999_000_000));
        assertThat(query.region()).isEqualTo("河北");
        assertThat(query.aiCategories()).containsExactly("新能源", "AI建筑", "发改部门");
        assertThat(query.matchAllAiCategories()).isTrue();
        assertThat(query.limit()).isEqualTo(20);
        assertThat(query.offset()).isEqualTo(5);

        assertThat(result).containsEntry("status", "ok")
                .containsEntry("total", 2L)
                .containsEntry("returned", 1)
                .containsEntry("timezone", "Asia/Shanghai");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) result.get("items");
        assertThat(items).hasSize(1);
        Map<String, Object> item = items.get(0);
        assertThat(item).containsEntry("id", 101L)
                .containsEntry("region", "河北")
                .containsEntry("publish_date", "2026-12-20")
                .containsEntry("content", "正文内容")
                .containsEntry("content_truncated", false)
                .containsEntry("last_crawled_at", "2026-12-27T08:00:00+08:00");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> tags = (List<Map<String, Object>>) item.get("tags");
        assertThat(tags).extracting(t -> t.get("key")).containsExactly("AS", "AP");
        assertThat(tags).extracting(t -> t.get("value")).containsExactly("新能源", "AI建筑");
        @SuppressWarnings("unchecked")
        Map<String, Object> filters = (Map<String, Object>) result.get("filters");
        assertThat(filters).containsEntry("tag_match", "all");
    }

    @Test
    void searchWithoutIncludeContentSkipsDetailLookupAndDefaultsPaging() {
        when(repository.searchArticles(any()))
                .thenReturn(new NoticeSiteRepository.ArticlePage(12, List.of()));

        Map<String, Object> result = service.search(Map.of("tags", "other"));

        ArgumentCaptor<NoticeSiteRepository.ArticleQuery> captor =
                ArgumentCaptor.forClass(NoticeSiteRepository.ArticleQuery.class);
        verify(repository).searchArticles(captor.capture());
        assertThat(captor.getValue().aiCategories()).containsExactly("其它");
        assertThat(captor.getValue().matchAllAiCategories()).isFalse();
        assertThat(captor.getValue().limit()).isEqualTo(10);
        assertThat(captor.getValue().offset()).isZero();
        verify(repository, never()).findArticle(any(Long.class));
        assertThat(result).containsEntry("returned", 0)
                .containsEntry("limit", 10)
                .containsEntry("offset", 0);
        assertThat((String) result.get("note")).contains("共命中 12 条");
    }

    @Test
    void searchZeroResultRelaxesSourceFilterAndReturnsFallbackItems() {
        NoticeSiteRepository.ArticleSummary summary = new NoticeSiteRepository.ArticleSummary(
                101L, 7L, "山东省工业和信息化厅", "山东", "关于公布2026年山东省先进级智能工厂（第二批）名单的通知",
                "https://example.test/101", LocalDate.of(2026, 12, 22), "山东省工业和信息化厅", "其它",
                LocalDateTime.of(2026, 12, 23, 9, 0), "摘要", 500, false,
                LocalDateTime.of(2026, 12, 23, 10, 0), LocalDateTime.of(2026, 12, 27, 8, 0));
        when(repository.searchArticles(any())).thenAnswer(invocation -> {
            NoticeSiteRepository.ArticleQuery query = invocation.getArgument(0);
            if (query.source() != null) {
                return new NoticeSiteRepository.ArticlePage(0, List.of());
            }
            return new NoticeSiteRepository.ArticlePage(3, List.of(summary));
        });

        Map<String, Object> result = service.search(Map.of(
                "keyword", "智能工厂 梯度培育",
                "source", "工业和信息化部",
                "include_content", true,
                "limit", 20));

        assertThat(result).containsEntry("strict_total", 0L)
                .containsEntry("total", 3L)
                .containsEntry("returned", 1)
                .containsEntry("stop_retry", true)
                .containsEntry("filters_relaxed", List.of("source"));
        assertThat((String) result.get("note"))
                .contains("严格按当前筛选条件（含 source=工业和信息化部）命中 0 条")
                .contains("已自动放宽 source 过滤后共命中 3 条")
                .contains("请直接据此回复用户，不要重复调用");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) result.get("items");
        assertThat(items).hasSize(1);
        assertThat(items.get(0)).containsEntry("id", 101L)
                .containsEntry("source", "山东省工业和信息化厅")
                .containsEntry("publish_date", "2026-12-22")
                .containsEntry("content", "");
        @SuppressWarnings("unchecked")
        Map<String, Object> filters = (Map<String, Object>) result.get("filters");
        assertThat(filters).containsEntry("source", "工业和信息化部");

        ArgumentCaptor<NoticeSiteRepository.ArticleQuery> captor =
                ArgumentCaptor.forClass(NoticeSiteRepository.ArticleQuery.class);
        verify(repository, times(2)).searchArticles(captor.capture());
        assertThat(captor.getAllValues().get(0).source()).isEqualTo("工业和信息化部");
        assertThat(captor.getAllValues().get(1).source()).isNull();
        assertThat(captor.getAllValues().get(1).limit()).isEqualTo(20);
        assertThat(captor.getAllValues().get(1).offset()).isZero();
    }

    @Test
    void searchRejectsUnknownArgumentsAndInvalidRanges() {
        assertInvalid(() -> service.search(Map.of("query", "光伏")), "未知参数: query");
        assertInvalid(() -> service.search(Map.of("publish_date_from", "2026-12-28",
                "publish_date_to", "2026-12-27")), "publish_date_from 不能晚于 publish_date_to");
        assertInvalid(() -> service.search(Map.of("crawled_at_from", "2026-12-28T00:00:00",
                "crawled_at_to", "2026-12-27T00:00:00")), "crawled_at_from 不能晚于 crawled_at_to");
        assertInvalid(() -> service.search(Map.of("tags", List.of("不存在的标签"))), "无法识别的标签");
        assertInvalid(() -> service.search(Map.of("tag_match", "xor")), "tag_match 仅支持 any 或 all");
        assertInvalid(() -> service.search(Map.of("limit", 51)), "limit 超出允许范围");
        assertInvalid(() -> service.search(Map.of("offset", -1)), "offset 超出允许范围");
        assertInvalid(() -> service.search(Map.of("site_id", 0)), "site_id 超出允许范围");
        assertInvalid(() -> service.search(Map.of("publish_date_from", "2026/12/01")),
                "publish_date_from 日期格式应为 YYYY-MM-DD");
    }

    @Test
    void listTagsReturnsTaxonomyOrderAndCounts() {
        Map<String, Long> counts = new LinkedHashMap<>();
        counts.put("发改部门", 8L);
        counts.put("新能源", 30L);
        counts.put("AI建筑", 12L);
        counts.put("其它", 581L);
        when(repository.articleTagStats())
                .thenReturn(new NoticeSiteRepository.ArticleTagStats(1386L, counts));

        Map<String, Object> result = service.listTags(Map.of());

        assertThat(result).containsEntry("status", "ok")
                .containsEntry("total_articles", 1386L);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> tags = (List<Map<String, Object>>) result.get("tags");
        assertThat(tags).hasSize(NoticeArticleAiClassifier.taxonomy().size());
        assertThat(tags.get(0)).containsEntry("key", "NDRC").containsEntry("value", "发改部门")
                .containsEntry("article_count", 8L);
        Map<String, Object> energy = tags.stream()
                .filter(t -> "新能源".equals(t.get("value"))).findFirst().orElseThrow();
        assertThat(energy).containsEntry("key", "AS").containsEntry("article_count", 30L);
        Map<String, Object> building = tags.stream()
                .filter(t -> "AI建筑".equals(t.get("value"))).findFirst().orElseThrow();
        assertThat(building).containsEntry("key", "AP").containsEntry("article_count", 12L);
        Map<String, Object> materials = tags.stream()
                .filter(t -> "新材料".equals(t.get("value"))).findFirst().orElseThrow();
        assertThat(materials).containsEntry("key", "BA");
        Map<String, Object> other = tags.stream()
                .filter(t -> "其它".equals(t.get("value"))).findFirst().orElseThrow();
        assertThat(other).containsEntry("key", "ZZ").containsEntry("article_count", 581L);
        assertThatThrownBy(() -> service.listTags(Map.of("extra", 1)))
                .isInstanceOf(NoticeMcpService.NoticeMcpException.class)
                .hasMessageContaining("不接受参数");
    }

    @Test
    void getArticleReturnsFullContentAndTruncatesWhenLimited() {
        String content = "第一段正文。".repeat(100);
        when(repository.findArticle(9L))
                .thenReturn(Optional.of(detail(9L, content)));

        Map<String, Object> full = service.getArticle(Map.of("id", 9));
        @SuppressWarnings("unchecked")
        Map<String, Object> item = (Map<String, Object>) full.get("item");
        assertThat(item).containsEntry("id", 9L)
                .containsEntry("title", "测试公告")
                .containsEntry("content", content)
                .containsEntry("content_truncated", false);

        Map<String, Object> limited = service.getArticle(Map.of("id", "9", "max_content_chars", 200));
        @SuppressWarnings("unchecked")
        Map<String, Object> limitedItem = (Map<String, Object>) limited.get("item");
        assertThat((String) limitedItem.get("content")).hasSize(200);
        assertThat(limitedItem).containsEntry("content_truncated", true)
                .containsEntry("returned_content_chars", 200);
        assertThat((String) limited.get("note")).contains("正文已截断至 200 字");
    }

    @Test
    void getArticleRejectsMissingInvalidOrUnknown() {
        when(repository.findArticle(404L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getArticle(Map.of()))
                .isInstanceOf(NoticeMcpService.NoticeMcpException.class)
                .hasMessageContaining("id 必填");
        assertThatThrownBy(() -> service.getArticle(Map.of("id", 404)))
                .isInstanceOf(NoticeMcpService.NoticeMcpException.class)
                .satisfies(e -> assertThat(((NoticeMcpService.NoticeMcpException) e).code())
                        .isEqualTo("NOTICE_ARTICLE_NOT_FOUND"));
        assertInvalid(() -> service.getArticle(Map.of("id", 9, "max_content_chars", 199)),
                "max_content_chars 超出允许范围");
        assertInvalid(() -> service.getArticle(Map.of("id", 9, "max_content_chars", 20001)),
                "max_content_chars 超出允许范围");
    }

    @Test
    void repositoryFailuresBecomeUnavailableError() {
        when(repository.searchArticles(any()))
                .thenThrow(new DataAccessResourceFailureException("db down"));
        when(repository.findArticle(1L))
                .thenThrow(new DataAccessResourceFailureException("db down"));
        when(repository.articleTagStats())
                .thenThrow(new DataAccessResourceFailureException("db down"));

        assertUnavailable(() -> service.search(Map.of()));
        assertUnavailable(() -> service.getArticle(Map.of("id", 1)));
        assertUnavailable(() -> service.listTags(Map.of()));
    }

    @Test
    void toolSchemasAdvertiseConfiguredLimits() {
        NoticeMcpService custom = new NoticeMcpService(repository,
                new NoticeMcpProperties("", 15, 30, 1200, 4000, 8000));
        List<Map<String, Object>> tools = custom.tools();
        assertThat(tools).extracting(t -> t.get("name"))
                .containsExactly("search_notice_articles", "get_notice_article", "list_notice_tags");
        @SuppressWarnings("unchecked")
        Map<String, Object> searchSchema = (Map<String, Object>) tools.get(0).get("inputSchema");
        @SuppressWarnings("unchecked")
        Map<String, Object> properties = (Map<String, Object>) searchSchema.get("properties");
        @SuppressWarnings("unchecked")
        Map<String, Object> limit = (Map<String, Object>) properties.get("limit");
        assertThat(limit).containsEntry("default", 15).containsEntry("maximum", 30);
        @SuppressWarnings("unchecked")
        Map<String, Object> getSchema = (Map<String, Object>) tools.get(1).get("inputSchema");
        @SuppressWarnings("unchecked")
        Map<String, Object> getProperties = (Map<String, Object>) getSchema.get("properties");
        @SuppressWarnings("unchecked")
        Map<String, Object> maxChars = (Map<String, Object>) getProperties.get("max_content_chars");
        assertThat(maxChars).containsEntry("default", 4000).containsEntry("maximum", 8000);
    }

    private static NoticeSiteRepository.ArticleDetail detail(long id, String content) {
        return new NoticeSiteRepository.ArticleDetail(
                id, 7L, "某市发改委", "某市发展和改革委员会", "河北", "新能源",
                LocalDateTime.of(2026, 12, 21, 9, 0), "通知公告",
                "https://example.test/crawl", "https://example.test",
                "测试公告", "https://example.test/" + id,
                LocalDate.of(2026, 12, 20), "市发改委", content, content.length(), false,
                LocalDateTime.of(2026, 12, 21, 10, 0), LocalDateTime.of(2026, 12, 27, 8, 0));
    }

    private static void assertInvalid(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String message) {
        assertThatThrownBy(call)
                .isInstanceOf(NoticeMcpService.NoticeMcpException.class)
                .hasMessageContaining(message)
                .satisfies(e -> assertThat(((NoticeMcpService.NoticeMcpException) e).code())
                        .isEqualTo("INVALID_ARGUMENT"));
    }

    private static void assertUnavailable(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call)
                .isInstanceOf(NoticeMcpService.NoticeMcpException.class)
                .satisfies(e -> assertThat(((NoticeMcpService.NoticeMcpException) e).code())
                        .isEqualTo("NOTICE_MCP_UNAVAILABLE"));
    }
}
