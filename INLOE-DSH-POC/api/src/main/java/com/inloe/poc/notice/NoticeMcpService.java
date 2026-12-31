package com.inloe.poc.notice;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

/**
 * 公开公示资讯只读 MCP 工具实现：按发布时间/抓取时间、关键词、关键标签、地区、站点检索
 * inloe_notice_article，并按 id 读取正文全文。
 */
@Service
public class NoticeMcpService {

    public static final String DATASET = "inloe_notice_article";
    public static final String TOOL_SEARCH = "search_notice_articles";
    public static final String TOOL_GET = "get_notice_article";
    public static final String TOOL_TAGS = "list_notice_tags";
    public static final List<String> TOOL_NAMES = List.of(TOOL_SEARCH, TOOL_GET, TOOL_TAGS);
    public static final String INSTRUCTIONS = """
            公开公示资讯（公开公示网站爬虫抓取内容）只读检索服务。
            先调用 search_notice_articles，可按发布时间范围、最近抓取时间范围、关键词（可用空格分隔多个核心词，需同时命中）、关键标签（AI 分类 key 或中文标签）、地区/站点筛选，返回摘要与命中总数；
            需要阅读某条资讯正文时，用返回的 id 调用 get_notice_article 获取全文；
            不确定标签名称时先调用 list_notice_tags 查看全部标签 key/value 与文章数量。
            关键词请传核心词（如：智能工厂、梯度培育、工信部），不要传整句或带标点的问句。
            若返回 total=0，说明当前筛选条件下库内暂无匹配资讯：不要用相同或相近参数重复调用 search_notice_articles，应直接告知用户暂无相关资讯；可参考返回的 suggestions 最多调整一次筛选条件再查。
            短时间重复提交完全相同参数的调用会被服务端熔断并返回 REPEATED_CALL_BLOCKED 错误；收到该错误时必须立即停止调用工具并直接回复用户。
            所有工具均为只读，不修改数据、不触发爬取或推送。
            """;

    private static final Logger log = LoggerFactory.getLogger(NoticeMcpService.class);
    private static final ZoneId ZONE = MostNoticeCron.ZONE;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ISO_LOCAL_DATE;
    private static final Set<String> SEARCH_ARGS = Set.of(
            "keyword", "tags", "tag_match", "publish_date_from", "publish_date_to",
            "crawled_at_from", "crawled_at_to", "region", "source", "site_id",
            "limit", "offset", "include_content");
    private static final Set<String> GET_ARGS = Set.of("id", "max_content_chars");

    private final NoticeSiteRepository repository;
    private final NoticeMcpProperties props;
    private final List<Map<String, Object>> tools;

    public NoticeMcpService(NoticeSiteRepository repository, NoticeMcpProperties props) {
        this.repository = repository;
        this.props = props;
        this.tools = buildTools(props);
    }

    public static class NoticeMcpException extends RuntimeException {
        private final String code;

        public NoticeMcpException(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    public List<Map<String, Object>> tools() {
        return tools;
    }

    public Map<String, Object> search(Map<String, Object> arguments) {
        Map<String, Object> input = arguments == null ? Map.of() : arguments;
        rejectUnknown(input, SEARCH_ARGS, "search_notice_articles");
        String keyword = stringArg(input, "keyword");
        String source = stringArg(input, "source");
        String region = stringArg(input, "region");
        Long siteId = longArg(input, "site_id", 1L, Long.MAX_VALUE);
        LocalDate publishFrom = dateArg(input.get("publish_date_from"), "publish_date_from");
        LocalDate publishTo = dateArg(input.get("publish_date_to"), "publish_date_to");
        if (publishFrom != null && publishTo != null && publishFrom.isAfter(publishTo)) {
            throw invalid("publish_date_from 不能晚于 publish_date_to");
        }
        LocalDateTime crawledFrom = dateTimeArg(input.get("crawled_at_from"), "crawled_at_from", false);
        LocalDateTime crawledTo = dateTimeArg(input.get("crawled_at_to"), "crawled_at_to", true);
        if (crawledFrom != null && crawledTo != null && crawledFrom.isAfter(crawledTo)) {
            throw invalid("crawled_at_from 不能晚于 crawled_at_to");
        }
        String tagMatch = stringArg(input, "tag_match");
        if (tagMatch == null) {
            tagMatch = "any";
        }
        tagMatch = tagMatch.toLowerCase(Locale.ROOT);
        if (!tagMatch.equals("any") && !tagMatch.equals("all")) {
            throw invalid("tag_match 仅支持 any 或 all");
        }
        List<String> canonicalTags = canonicalTags(input.get("tags"));
        int limit = intArg(input, "limit", props.defaultPageSize(), 1, props.maxPageSize());
        int offset = intArg(input, "offset", 0, 0, 10_000);
        boolean includeContent = boolArg(input, "include_content", false);

        NoticeSiteRepository.ArticleQuery query = new NoticeSiteRepository.ArticleQuery(
                siteId, keyword, source, publishFrom, publishTo, crawledFrom, crawledTo,
                region, canonicalTags, tagMatch.equals("all"), limit, offset);
        NoticeSiteRepository.ArticlePage page;
        try {
            page = repository.searchArticles(query);
        } catch (DataAccessException e) {
            log.warn("公开公示资讯 MCP 检索失败: {}", e.getMessage());
            throw unavailable();
        }

        List<Map<String, Object>> items = new ArrayList<>();
        for (NoticeSiteRepository.ArticleSummary summary : page.items()) {
            items.add(summaryMap(summary, includeContent));
        }

        Map<String, Object> applied = new LinkedHashMap<>();
        if (keyword != null) {
            applied.put("keyword", keyword);
        }
        applied.put("tags", tagPairs(canonicalTags));
        applied.put("tag_match", tagMatch);
        if (publishFrom != null) {
            applied.put("publish_date_from", publishFrom.toString());
        }
        if (publishTo != null) {
            applied.put("publish_date_to", publishTo.toString());
        }
        if (crawledFrom != null) {
            applied.put("crawled_at_from", isoTime(crawledFrom));
        }
        if (crawledTo != null) {
            applied.put("crawled_at_to", isoTime(crawledTo));
        }
        if (region != null) {
            applied.put("region", region);
        }
        if (source != null) {
            applied.put("source", source);
        }
        if (siteId != null) {
            applied.put("site_id", siteId);
        }
        applied.put("include_content", includeContent);

        Map<String, Object> result = baseResult();
        result.put("total", page.total());
        result.put("returned", items.size());
        result.put("limit", limit);
        result.put("offset", offset);
        result.put("filters", applied);
        result.put("items", items);
        if (page.total() == 0) {
            boolean offsetBeyond = offset > 0;
            StringBuilder note = new StringBuilder(offsetBeyond
                    ? "offset=" + offset + " 已超出命中范围，没有更多记录。请勿使用相同参数重复调用。"
                    : "未找到符合当前筛选条件的资讯。请勿使用相同或相近参数重复调用 search_notice_articles；"
                            + "请直接告知用户资讯库中暂无相关资讯。");
            if (!offsetBeyond && source != null) {
                try {
                    NoticeSiteRepository.ArticleQuery relaxed = new NoticeSiteRepository.ArticleQuery(
                            siteId, keyword, null, publishFrom, publishTo, crawledFrom, crawledTo,
                            region, canonicalTags, tagMatch.equals("all"), limit, 0);
                    NoticeSiteRepository.ArticlePage broader = repository.searchArticles(relaxed);
                    if (broader.total() > 0) {
                        List<Map<String, Object>> relaxedItems = new ArrayList<>();
                        for (NoticeSiteRepository.ArticleSummary summary : broader.items()) {
                            relaxedItems.add(summaryMap(summary, includeContent));
                        }
                        result.put("strict_total", 0L);
                        result.put("total", broader.total());
                        result.put("returned", relaxedItems.size());
                        result.put("items", relaxedItems);
                        result.put("filters_relaxed", List.of("source"));
                        note.setLength(0);
                        note.append("严格按当前筛选条件（含 source=").append(source)
                                .append("）命中 0 条；已自动放宽 source 过滤后共命中 ")
                                .append(broader.total()).append(" 条，本次返回 ")
                                .append(relaxedItems.size()).append(" 条其他来源的相关资讯供参考，")
                                .append("并非指定来源结果。请直接据此回复用户，不要重复调用 search_notice_articles。");
                    }
                } catch (DataAccessException e) {
                    log.warn("公开公示资讯 MCP 空结果兜底查询失败: {}", e.getMessage());
                }
            }
            result.put("stop_retry", true);
            result.put("note", note.toString());
        } else if (page.total() > items.size()) {
            result.put("note", "共命中 " + page.total() + " 条，本次返回 " + items.size()
                    + " 条；可调大 limit（当前上限 " + props.maxPageSize() + "）或调整 offset 翻页。");
        } else if (items.isEmpty()) {
            result.put("note", "未找到更多记录（offset=" + offset + "）；可减小 offset 后重试一次。");
        } else {
            result.put("note", "以上为符合条件的最新记录（按发布日期倒序）。");
        }
        return result;
    }

    public Map<String, Object> getArticle(Map<String, Object> arguments) {
        Map<String, Object> input = arguments == null ? Map.of() : arguments;
        rejectUnknown(input, GET_ARGS, TOOL_GET);
        Long id = longArg(input, "id", 1L, Long.MAX_VALUE);
        if (id == null) {
            throw invalid("id 必填（正整数）");
        }
        int maxContentChars = intArg(input, "max_content_chars", props.detailContentChars(),
                200, props.maxDetailContentChars());

        Optional<NoticeSiteRepository.ArticleDetail> found;
        try {
            found = repository.findArticle(id);
        } catch (DataAccessException e) {
            log.warn("公开公示资讯 MCP 详情查询失败: {}", e.getMessage());
            throw unavailable();
        }
        if (found.isEmpty()) {
            throw new NoticeMcpException("NOTICE_ARTICLE_NOT_FOUND", "抓取内容不存在：id=" + id);
        }
        NoticeSiteRepository.ArticleDetail article = found.get();
        String content = article.content() == null ? "" : article.content();
        boolean truncated = content.length() > maxContentChars;
        String returnedContent = truncate(content, maxContentChars);

        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", article.id());
        item.put("site_id", article.siteId());
        item.put("site_name", article.siteName());
        item.put("institution", article.institution());
        item.put("region", article.region());
        item.put("title", article.title());
        item.put("url", article.url());
        item.put("publish_date", article.publishDate() == null ? null : article.publishDate().toString());
        item.put("source", article.source());
        item.put("category", article.category());
        item.put("crawl_url", article.crawlUrl());
        item.put("homepage_url", article.homepageUrl());
        item.put("ai_category", article.aiCategory());
        item.put("tags", tagPairs(splitLabels(article.aiCategory())));
        item.put("ai_classified_at", isoTime(article.aiClassifiedAt()));
        item.put("content", returnedContent);
        item.put("content_length", article.contentLength());
        item.put("returned_content_chars", returnedContent.length());
        item.put("content_truncated", truncated);
        item.put("external", article.external());
        item.put("first_crawled_at", isoTime(article.firstCrawledAt()));
        item.put("last_crawled_at", isoTime(article.lastCrawledAt()));

        Map<String, Object> result = baseResult();
        result.put("item", item);
        String note;
        if (content.isEmpty()) {
            note = "该条暂无正文（可能为外链公告或正文未抓取），请查看原文链接。";
        } else if (truncated) {
            note = "正文已截断至 " + returnedContent.length() + " 字（原文 " + content.length()
                    + " 字），可调大 max_content_chars（当前上限 " + props.maxDetailContentChars() + "）。";
        } else {
            note = "以上为资讯正文全文。";
        }
        result.put("note", note);
        return result;
    }

    public Map<String, Object> listTags(Map<String, Object> arguments) {
        if (arguments != null && !arguments.isEmpty()) {
            throw invalid("list_notice_tags 不接受参数");
        }
        NoticeSiteRepository.ArticleTagStats stats;
        try {
            stats = repository.articleTagStats();
        } catch (DataAccessException e) {
            log.warn("公开公示资讯 MCP 标签统计失败: {}", e.getMessage());
            throw unavailable();
        }
        List<Map<String, Object>> tags = new ArrayList<>();
        for (String label : NoticeArticleAiClassifier.taxonomy()) {
            Map<String, Object> tag = new LinkedHashMap<>();
            tag.put("key", NoticeArticleAiClassifier.categoryKey(label));
            tag.put("value", label);
            tag.put("article_count", stats.countsByLabel().getOrDefault(label, 0L));
            tags.add(tag);
        }
        Map<String, Object> result = baseResult();
        result.put("total_articles", stats.totalArticles());
        result.put("tags", tags);
        result.put("note", "search_notice_articles 的 tags 参数可传上述 key 或中文 value。");
        return result;
    }

    private Map<String, Object> summaryMap(NoticeSiteRepository.ArticleSummary summary, boolean includeContent) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", summary.id());
        map.put("site_id", summary.siteId());
        map.put("site_name", summary.siteName());
        map.put("region", summary.region());
        map.put("title", summary.title());
        map.put("url", summary.url());
        map.put("publish_date", summary.publishDate() == null ? null : summary.publishDate().toString());
        map.put("source", summary.source());
        map.put("ai_category", summary.aiCategory());
        map.put("tags", tagPairs(splitLabels(summary.aiCategory())));
        map.put("excerpt", summary.excerpt());
        map.put("content_length", summary.contentLength());
        map.put("external", summary.external());
        map.put("first_crawled_at", isoTime(summary.firstCrawledAt()));
        map.put("last_crawled_at", isoTime(summary.lastCrawledAt()));
        if (includeContent) {
            try {
                String content = repository.findArticle(summary.id())
                        .map(NoticeSiteRepository.ArticleDetail::content)
                        .orElse("");
                boolean truncated = content.length() > props.searchContentChars();
                map.put("content", truncate(content, props.searchContentChars()));
                map.put("content_truncated", truncated);
            } catch (DataAccessException e) {
                log.warn("公开公示资讯 MCP 附带正文查询失败: {}", e.getMessage());
                throw unavailable();
            }
        }
        return map;
    }

    private static Map<String, Object> baseResult() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "ok");
        result.put("dataset", DATASET);
        result.put("timezone", "Asia/Shanghai");
        return result;
    }

    private static void rejectUnknown(Map<String, Object> input, Set<String> allowed, String tool) {
        for (String key : input.keySet()) {
            if (!allowed.contains(key)) {
                throw invalid("未知参数: " + key + "；" + tool + " 可用参数: " + String.join(", ", allowed));
            }
        }
    }

    private static String stringArg(Map<String, Object> input, String name) {
        Object value = input.get(name);
        if (value == null) {
            return null;
        }
        if (value instanceof String text) {
            String trimmed = text.trim();
            return trimmed.isEmpty() ? null : trimmed;
        }
        if (value instanceof Number || value instanceof Boolean) {
            return String.valueOf(value);
        }
        throw invalid(name + " 应为字符串");
    }

    private static Long longArg(Map<String, Object> input, String name, long min, long max) {
        Object value = input.get(name);
        if (value == null) {
            return null;
        }
        long parsed;
        if (value instanceof Number number) {
            if (number.doubleValue() != Math.rint(number.doubleValue())) {
                throw invalid(name + " 应为整数");
            }
            parsed = number.longValue();
        } else if (value instanceof String text && !text.isBlank()) {
            try {
                parsed = Long.parseLong(text.trim());
            } catch (NumberFormatException e) {
                throw invalid(name + " 应为整数：" + value);
            }
        } else {
            throw invalid(name + " 应为整数");
        }
        if (parsed < min || parsed > max) {
            throw invalid(name + " 超出允许范围");
        }
        return parsed;
    }

    private static int intArg(Map<String, Object> input, String name, int defaultValue, int min, int max) {
        Long value = longArg(input, name, min, max);
        return value == null ? defaultValue : (int) Math.min(Integer.MAX_VALUE, value);
    }

    private static boolean boolArg(Map<String, Object> input, String name, boolean defaultValue) {
        Object value = input.get(name);
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof String text) {
            String v = text.trim().toLowerCase(Locale.ROOT);
            if (v.equals("true") || v.equals("1")) {
                return true;
            }
            if (v.equals("false") || v.equals("0")) {
                return false;
            }
        }
        throw invalid(name + " 应为布尔值 true/false");
    }

    private static List<String> canonicalTags(Object raw) {
        if (raw == null) {
            return List.of();
        }
        List<String> tokens = new ArrayList<>();
        if (raw instanceof String text) {
            for (String part : text.split("[,，、;；]")) {
                if (!part.isBlank()) {
                    tokens.add(part.trim());
                }
            }
        } else if (raw instanceof Collection<?> collection) {
            for (Object item : collection) {
                if (item == null) {
                    continue;
                }
                if (!(item instanceof String text)) {
                    throw invalid("tags 应为字符串数组");
                }
                for (String part : text.split("[,，、;；]")) {
                    if (!part.isBlank()) {
                        tokens.add(part.trim());
                    }
                }
            }
        } else {
            throw invalid("tags 应为字符串数组");
        }
        LinkedHashSet<String> canonical = new LinkedHashSet<>();
        for (String token : tokens) {
            String label = NoticeArticleAiClassifier.canonicalLabel(token);
            if (label == null) {
                throw invalid("无法识别的标签: " + token + "；可用标签: "
                        + String.join("、", NoticeArticleAiClassifier.taxonomy()));
            }
            canonical.add(label);
        }
        return new ArrayList<>(canonical);
    }

    private static LocalDate dateArg(Object raw, String field) {
        String text = stringArg(Map.of(field, raw == null ? "" : raw), field);
        if (raw == null) {
            return null;
        }
        if (!(raw instanceof String) || text == null) {
            throw invalid(field + " 应为 YYYY-MM-DD 或 ISO-8601 日期时间字符串");
        }
        if (text.length() == 10) {
            try {
                return LocalDate.parse(text, DATE);
            } catch (DateTimeParseException e) {
                throw invalid(field + " 日期格式应为 YYYY-MM-DD：" + text);
            }
        }
        try {
            return OffsetDateTime.parse(text).atZoneSameInstant(ZONE).toLocalDate();
        } catch (DateTimeParseException ignored) {
            // 尝试不带时区的本地日期时间
        }
        try {
            return LocalDateTime.parse(text).toLocalDate();
        } catch (DateTimeParseException e) {
            throw invalid(field + " 时间格式应为 YYYY-MM-DD 或 ISO-8601（如 2026-12-27T00:00:00+08:00）：" + text);
        }
    }

    private static LocalDateTime dateTimeArg(Object raw, String field, boolean endOfDayForDateOnly) {
        if (raw == null) {
            return null;
        }
        if (!(raw instanceof String textRaw)) {
            throw invalid(field + " 应为 ISO-8601 日期时间字符串");
        }
        String text = textRaw.trim();
        if (text.isEmpty()) {
            return null;
        }
        if (text.length() == 10) {
            try {
                LocalDate date = LocalDate.parse(text, DATE);
                return endOfDayForDateOnly
                        ? LocalDateTime.of(date, LocalTime.of(23, 59, 59, 999_000_000))
                        : date.atStartOfDay();
            } catch (DateTimeParseException e) {
                throw invalid(field + " 日期格式应为 YYYY-MM-DD：" + text);
            }
        }
        try {
            OffsetDateTime offset = OffsetDateTime.parse(text);
            return offset.atZoneSameInstant(ZONE).toLocalDateTime();
        } catch (DateTimeParseException ignored) {
            // 尝试本地时间（按 Asia/Shanghai）
        }
        try {
            return LocalDateTime.parse(text);
        } catch (DateTimeParseException e) {
            throw invalid(field + " 时间格式应为 YYYY-MM-DD 或 ISO-8601（如 2026-12-27T00:00:00+08:00）：" + text);
        }
    }

    private static List<String> splitLabels(String aiCategory) {
        LinkedHashSet<String> labels = new LinkedHashSet<>();
        if (aiCategory != null) {
            for (String part : aiCategory.split("[,，、;；]")) {
                String label = NoticeArticleAiClassifier.canonicalLabel(part);
                if (label != null && !label.isBlank()) {
                    labels.add(label);
                }
            }
        }
        if (labels.isEmpty()) {
            labels.add(NoticeArticleAiClassifier.canonicalOrOther(null));
        }
        return new ArrayList<>(labels);
    }

    private static List<Map<String, Object>> tagPairs(List<String> labels) {
        List<Map<String, Object>> pairs = new ArrayList<>();
        for (String label : labels) {
            Map<String, Object> pair = new LinkedHashMap<>();
            pair.put("key", NoticeArticleAiClassifier.categoryKey(label));
            pair.put("value", label);
            pairs.add(pair);
        }
        return pairs;
    }

    private static String isoTime(LocalDateTime time) {
        if (time == null) {
            return null;
        }
        return OffsetDateTime.of(time, ZONE.getRules().getOffset(time))
                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }

    private static String truncate(String text, int maxChars) {
        if (text == null || text.length() <= maxChars) {
            return text == null ? "" : text;
        }
        int end = Math.max(0, maxChars);
        if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end);
    }

    private static NoticeMcpException invalid(String message) {
        return new NoticeMcpException("INVALID_ARGUMENT", message);
    }

    private static NoticeMcpException unavailable() {
        return new NoticeMcpException("NOTICE_MCP_UNAVAILABLE",
                "公开公示资讯数据暂不可用，请确认数据表已初始化或数据库连接正常");
    }

    private static List<Map<String, Object>> buildTools(NoticeMcpProperties props) {
        List<Map<String, Object>> tools = new ArrayList<>();

        Map<String, Object> searchProps = new LinkedHashMap<>();
        searchProps.put("keyword", field("string",
                "关键词，模糊匹配标题、正文、来源、站点名称/机构、AI 标签、地区。"
                        + "可用空格分隔多个核心词（需同时命中）；请传核心词，不要传整句或带标点的问句"));
        searchProps.put("tags", field("array",
                "关键标签列表，可传映射 key（如 NDRC、AS、AV、BA、ZZ）或中文标签（如 发改部门、新能源、科技项目、新材料、其它）；"
                        + "可用 list_notice_tags 查看全部标签。也兼容逗号分隔字符串"));
        Map<String, Object> tagItems = new LinkedHashMap<>();
        tagItems.put("type", "string");
        ((Map<String, Object>) searchProps.get("tags")).put("items", tagItems);
        Map<String, Object> tagMatch = field("string", "多个标签的匹配方式：any=任一命中（默认），all=必须全部命中");
        tagMatch.put("enum", List.of("any", "all"));
        tagMatch.put("default", "any");
        searchProps.put("tag_match", tagMatch);
        searchProps.put("publish_date_from", field("string",
                "发布日期下限（含），YYYY-MM-DD 或 ISO-8601 日期时间"));
        searchProps.put("publish_date_to", field("string",
                "发布日期上限（含），YYYY-MM-DD 或 ISO-8601 日期时间"));
        searchProps.put("crawled_at_from", field("string",
                "最近抓取时间下限（含），YYYY-MM-DD 或 ISO-8601 日期时间；不带时区按 Asia/Shanghai"));
        searchProps.put("crawled_at_to", field("string",
                "最近抓取时间上限（含），YYYY-MM-DD 或 ISO-8601 日期时间；不带时区按 Asia/Shanghai"));
        searchProps.put("region", field("string", "地区/省市关键词（模糊匹配，如 北京、河北）"));
        searchProps.put("source", field("string", "来源单位关键词（模糊匹配）"));
        searchProps.put("site_id", numberField("integer", 1, null, null, "站点 ID，可选"));
        searchProps.put("limit", numberField("integer", 1, props.maxPageSize(), props.defaultPageSize(),
                "返回条数，默认 " + props.defaultPageSize() + "，上限 " + props.maxPageSize()));
        searchProps.put("offset", numberField("integer", 0, 10_000, 0, "翻页偏移量，默认 0"));
        searchProps.put("include_content", numberField("boolean", null, null, false,
                "是否在结果中附带正文（默认 false 仅返回 240 字摘要；附带时单条最大截取 "
                        + props.searchContentChars() + " 字）"));
        Map<String, Object> searchSchema = new LinkedHashMap<>();
        searchSchema.put("type", "object");
        searchSchema.put("properties", searchProps);
        searchSchema.put("additionalProperties", false);
        tools.add(tool(TOOL_SEARCH,
                "检索爬虫抓取入库的公开公示资讯。支持按发布时间范围、最近抓取时间范围、关键词"
                        + "（标题/正文/来源/站点/机构/AI 标签/地区，空格分隔多个核心词需同时命中）、关键标签（映射 key 或中文标签）、地区、站点筛选；"
                        + "按发布日期倒序返回摘要与命中总数。无命中（total=0）时请直接告知用户暂无相关资讯，不要重复调用。只读。",
                searchSchema));

        Map<String, Object> getProps = new LinkedHashMap<>();
        getProps.put("id", numberField("integer", 1, null, null, "资讯文章 ID（从 search_notice_articles 结果获取）"));
        getProps.put("max_content_chars", numberField("integer", 200, props.maxDetailContentChars(),
                props.detailContentChars(), "正文最多返回字符数，默认 " + props.detailContentChars()
                        + "，上限 " + props.maxDetailContentChars()));
        Map<String, Object> getSchema = new LinkedHashMap<>();
        getSchema.put("type", "object");
        getSchema.put("properties", getProps);
        getSchema.put("required", List.of("id"));
        getSchema.put("additionalProperties", false);
        tools.add(tool(TOOL_GET,
                "按 id 获取单条公开公示资讯的完整元信息与正文全文（可限制最大字符数，默认 6000 字）。只读。",
                getSchema));

        Map<String, Object> tagSchema = new LinkedHashMap<>();
        tagSchema.put("type", "object");
        tagSchema.put("properties", new LinkedHashMap<>());
        tagSchema.put("additionalProperties", false);
        tools.add(tool(TOOL_TAGS,
                "列出公开公示资讯的全部关键标签映射（key/value）及入库文章数量，用于选择检索标签。只读。",
                tagSchema));

        return List.copyOf(tools);
    }

    private static Map<String, Object> tool(String name, String description, Map<String, Object> inputSchema) {
        Map<String, Object> tool = new LinkedHashMap<>();
        tool.put("name", name);
        tool.put("description", description);
        tool.put("inputSchema", inputSchema);
        return tool;
    }

    private static Map<String, Object> field(String type, String description) {
        Map<String, Object> field = new LinkedHashMap<>();
        field.put("type", type);
        field.put("description", description);
        return field;
    }

    private static Map<String, Object> numberField(String type, Integer minimum, Integer maximum,
            Object defaultValue, String description) {
        Map<String, Object> field = field(type, description);
        if (!"boolean".equals(type)) {
            if (minimum != null) {
                field.put("minimum", minimum);
            }
            if (maximum != null) {
                field.put("maximum", maximum);
            }
        }
        if (defaultValue != null) {
            field.put("default", defaultValue);
        }
        return field;
    }
}
