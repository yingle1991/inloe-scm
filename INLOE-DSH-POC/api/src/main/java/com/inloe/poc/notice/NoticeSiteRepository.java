package com.inloe.poc.notice;

import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/** 公开公示网站/栏目、抓取内容、执行记录与定时配置读写。时间统一为 Asia/Shanghai 本地时间。 */
@Repository
public class NoticeSiteRepository {

    private static final ZoneId DB_ZONE = ZoneId.of("Asia/Shanghai");
    private static final Pattern KEYWORD_SEPARATOR = Pattern.compile("[\\s,，、;；/|]+");

    private static final String SITE_COLUMNS = """
            s.id, s.site_key, s.level, s.region, s.category, s.institution, s.site_name,
            s.homepage_url, s.crawl_url, s.focus_areas, s.remark, s.channel_type, s.enabled,
            s.max_items, s.publish_since, s.last_status, s.last_error, s.last_crawl_at, s.last_new_count, s.updated_at,
            (SELECT COUNT(*) FROM inloe_notice_article a WHERE a.site_id = s.id) AS article_count
            """;

    private final JdbcTemplate jdbc;

    public NoticeSiteRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Site(
            long id,
            String siteKey,
            String level,
            String region,
            String category,
            String institution,
            String siteName,
            String homepageUrl,
            String crawlUrl,
            String focusAreas,
            String remark,
            String channelType,
            boolean enabled,
            int maxItems,
            LocalDate publishSince,
            String lastStatus,
            String lastError,
            LocalDateTime lastCrawlAt,
            int lastNewCount,
            long articleCount,
            LocalDateTime updatedAt) {
    }

    public record SiteFilter(
            String level,
            String region,
            String category,
            String keyword,
            Boolean enabled,
            String status) {
    }

    public record SitePage(long total, List<Site> items) {
    }

    public record SiteStats(
            long totalSites,
            long enabledSites,
            long crawledSites,
            long failedSites,
            long totalArticles,
            LocalDate latestPublishDate,
            LocalDateTime lastCrawledAt) {
    }

    public record ArticleSummary(
            long id,
            long siteId,
            String siteName,
            String region,
            String title,
            String url,
            LocalDate publishDate,
            String source,
            String aiCategory,
            LocalDateTime aiClassifiedAt,
            String excerpt,
            int contentLength,
            boolean external,
            LocalDateTime firstCrawledAt,
            LocalDateTime lastCrawledAt) {
    }

    public record ArticleDetail(
            long id,
            long siteId,
            String siteName,
            String institution,
            String region,
            String aiCategory,
            LocalDateTime aiClassifiedAt,
            String category,
            String crawlUrl,
            String homepageUrl,
            String title,
            String url,
            LocalDate publishDate,
            String source,
            String content,
            int contentLength,
            boolean external,
            LocalDateTime firstCrawledAt,
            LocalDateTime lastCrawledAt) {
    }

    public record ArticleClassifyRow(
            long id,
            long siteId,
            String title,
            String excerpt,
            String siteCategory,
            String institution,
            String source) {

        public ArticleClassifyRow(long id, long siteId, String title, String excerpt) {
            this(id, siteId, title, excerpt, null, null, null);
        }
    }

    public record ArticleClassifyStats(long total, long classified, long unclassified) {
    }

    public record ArticlePage(long total, List<ArticleSummary> items) {
    }

    public record ArticleQuery(
            Long siteId,
            String keyword,
            String source,
            LocalDate publishDateFrom,
            LocalDate publishDateTo,
            LocalDateTime crawledAtFrom,
            LocalDateTime crawledAtTo,
            String region,
            List<String> aiCategories,
            boolean matchAllAiCategories,
            int limit,
            int offset) {
    }

    public record ArticleTagStats(long totalArticles, Map<String, Long> countsByLabel) {
    }

    public record PushCandidate(
            long id,
            String url,
            String title,
            String content,
            String region,
            LocalDate publishDate,
            String aiCategory,
            LocalDateTime lastCrawledAt) {
    }

    public record PushRecord(
            long targetId,
            long articleId,
            String labelKey,
            String contentHash,
            String status,
            LocalDateTime pushedAt) {
    }

    public record PushStats(
            long eligibleArticles,
            long pushedArticles,
            long totalDocuments,
            long pushedDocuments,
            long failedDocuments,
            LocalDateTime lastPushedAt) {
    }

    public record PushTarget(
            long id,
            String name,
            String endpointUrl,
            boolean enabled,
            String createdBy,
            String updatedBy,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {
    }

    public record Run(
            long id,
            String batchId,
            long siteId,
            String siteName,
            String region,
            String category,
            String crawlUrl,
            String triggerType,
            String mode,
            String status,
            int pagesTotal,
            int listTotal,
            int insertedCount,
            int updatedCount,
            int detailFailed,
            int externalCount,
            String errorMessage,
            String operator,
            LocalDateTime startedAt,
            LocalDateTime finishedAt,
            LocalDateTime createdAt) {
    }

    public record BatchStats(
            String batchId,
            long total,
            long queued,
            long running,
            long succeeded,
            long failed,
            LocalDateTime startedAt,
            LocalDateTime finishedAt) {
    }

    public record Schedule(
            boolean enabled,
            String cronExpression,
            LocalDateTime nextRunAt,
            String updatedBy,
            LocalDateTime updatedAt) {
    }

    public SitePage searchSites(SiteFilter filter, int limit, int offset) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        if (filter != null) {
            if (notBlank(filter.level())) {
                where.append(" AND s.level = ?");
                args.add(filter.level().trim());
            }
            if (notBlank(filter.region())) {
                where.append(" AND s.region = ?");
                args.add(NoticeRegionResolver.normalizeRegion(filter.region()));
            }
            if (notBlank(filter.category())) {
                where.append(" AND s.category = ?");
                args.add(filter.category().trim());
            }
            if (notBlank(filter.keyword())) {
                String like = "%" + escapeLike(filter.keyword().trim()) + "%";
                where.append(" AND (s.site_name LIKE ? OR s.institution LIKE ? OR s.region LIKE ?"
                        + " OR s.category LIKE ? OR s.crawl_url LIKE ? OR s.focus_areas LIKE ? OR s.remark LIKE ?)");
                for (int i = 0; i < 7; i++) {
                    args.add(like);
                }
            }
            if (filter.enabled() != null) {
                where.append(" AND s.enabled = ?");
                args.add(filter.enabled() ? 1 : 0);
            }
            if (notBlank(filter.status())) {
                where.append(" AND s.last_status = ?");
                args.add(filter.status().trim());
            }
        }
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM inloe_notice_site s" + where, Long.class,
                args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(limit);
        pageArgs.add(offset);
        List<Site> items = jdbc.query(
                "SELECT " + SITE_COLUMNS + " FROM inloe_notice_site s" + where
                        + " ORDER BY CASE s.level WHEN '国家级' THEN 1 WHEN '省级' THEN 2"
                        + " WHEN '地市级' THEN 3 ELSE 4 END, s.id LIMIT ? OFFSET ?",
                (rs, i) -> mapSite(rs), pageArgs.toArray());
        return new SitePage(total == null ? 0 : total, items);
    }

    public Optional<Site> findSite(long id) {
        return jdbc.query("SELECT " + SITE_COLUMNS + " FROM inloe_notice_site s WHERE s.id = ?",
                (rs, i) -> mapSite(rs), id).stream().findFirst();
    }

    public List<Site> listEnabledSites() {
        return jdbc.query("SELECT " + SITE_COLUMNS + " FROM inloe_notice_site s WHERE s.enabled = 1"
                + " ORDER BY CASE s.level WHEN '国家级' THEN 1 WHEN '省级' THEN 2"
                + " WHEN '地市级' THEN 3 ELSE 4 END, s.id",
                (rs, i) -> mapSite(rs));
    }

    public List<Site> findSitesByIds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        String placeholders = String.join(",", ids.stream().map(x -> "?").toList());
        List<Site> found = jdbc.query("SELECT " + SITE_COLUMNS + " FROM inloe_notice_site s WHERE s.id IN ("
                + placeholders + ")", (rs, i) -> mapSite(rs), ids.toArray());
        Map<Long, Site> byId = new HashMap<>();
        for (Site site : found) {
            byId.put(site.id(), site);
        }
        List<Site> ordered = new ArrayList<>();
        for (Long id : ids) {
            Site site = byId.get(id);
            if (site != null) {
                ordered.add(site);
            }
        }
        return ordered;
    }

    public int updateSite(long id, String siteName, String crawlUrl, boolean enabled, int maxItems,
            String channelType, LocalDate publishSince) {
        return jdbc.update("""
                UPDATE inloe_notice_site
                SET site_name = ?, crawl_url = ?, enabled = ?, max_items = ?, channel_type = ?,
                    publish_since = ?
                WHERE id = ?
                """, siteName, crawlUrl, enabled ? 1 : 0, maxItems, channelType,
                publishSince == null ? null : Date.valueOf(publishSince), id);
    }

    public int pruneArticlesBefore(long siteId, LocalDate cutoff) {
        if (siteId <= 0 || cutoff == null) {
            return 0;
        }
        return jdbc.update("""
                DELETE FROM inloe_notice_article
                WHERE site_id = ? AND publish_date IS NOT NULL AND publish_date < ?
                """, siteId, Date.valueOf(cutoff));
    }

    public void markSiteRunning(long siteId) {
        jdbc.update("UPDATE inloe_notice_site SET last_status = 'RUNNING', last_error = NULL WHERE id = ?", siteId);
    }

    public void updateSiteRuntime(long siteId, String status, String error, int newCount) {
        jdbc.update("""
                UPDATE inloe_notice_site
                SET last_status = ?, last_error = ?, last_crawl_at = NOW(3), last_new_count = ?
                WHERE id = ?
                """, status, error, newCount, siteId);
    }

    public SiteStats siteStats() {
        return jdbc.queryForObject("""
                SELECT COUNT(*) AS total_sites,
                       COALESCE(SUM(enabled = 1), 0) AS enabled_sites,
                       COALESCE(SUM(last_crawl_at IS NOT NULL), 0) AS crawled_sites,
                       COALESCE(SUM(last_status = 'FAILED'), 0) AS failed_sites,
                       (SELECT COUNT(*) FROM inloe_notice_article) AS total_articles,
                       (SELECT MAX(publish_date) FROM inloe_notice_article) AS latest_publish_date,
                       (SELECT MAX(last_crawled_at) FROM inloe_notice_article) AS last_crawled_at
                FROM inloe_notice_site
                """, (rs, i) -> new SiteStats(
                rs.getLong("total_sites"),
                rs.getLong("enabled_sites"),
                rs.getLong("crawled_sites"),
                rs.getLong("failed_sites"),
                rs.getLong("total_articles"),
                toLocalDate(rs.getDate("latest_publish_date")),
                toLocalTime(rs.getTimestamp("last_crawled_at"))));
    }

    public List<String> distinctLevels() {
        return jdbc.queryForList("""
                SELECT level FROM inloe_notice_site WHERE level <> ''
                GROUP BY level ORDER BY MIN(id)
                """, String.class);
    }

    public List<String> distinctRegions() {
        return jdbc.queryForList("""
                SELECT region FROM inloe_notice_site WHERE region <> ''
                GROUP BY region ORDER BY MIN(id)
                """, String.class);
    }

    public List<String> distinctCategories() {
        return jdbc.queryForList("""
                SELECT category FROM inloe_notice_site WHERE category <> ''
                GROUP BY category ORDER BY MIN(id)
                """, String.class);
    }

    public boolean existsArticle(long siteId, String url) {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM inloe_notice_article WHERE site_id = ? AND url = ?",
                Integer.class, siteId, url);
        return n != null && n > 0;
    }

    static String normalizeDuplicateUrl(String url) {
        if (url == null) {
            return "";
        }
        String normalized = url.trim().toLowerCase();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        if (normalized.startsWith("http://")) {
            normalized = "https://" + normalized.substring("http://".length());
        }
        return normalized;
    }

    static String normalizeDuplicateTitle(String title) {
        if (title == null) {
            return "";
        }
        return title.replaceAll("[\\s\\u3000]+", "");
    }

    public boolean existsArticleInOtherEnabledSite(long siteId, String url, String title) {
        String normalizedUrl = normalizeDuplicateUrl(url);
        String normalizedTitle = normalizeDuplicateTitle(title);
        if (normalizedUrl.isEmpty() || normalizedTitle.isEmpty()) {
            return false;
        }
        Integer n = jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM inloe_notice_article a
                JOIN inloe_notice_site s ON s.id = a.site_id
                WHERE s.enabled = 1
                  AND a.site_id <> ?
                  AND REPLACE(LOWER(TRIM(TRAILING '/' FROM TRIM(a.url))), 'http://', 'https://') = ?
                  AND REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(a.title, ' ', ''), '　', ''),
                      CHAR(9), ''), CHAR(10), ''), CHAR(13), '') = ?
                """, Integer.class, siteId, normalizedUrl, normalizedTitle);
        return n != null && n > 0;
    }

    /** 同一站点内按 (site_id, url) 更新；其他启用站点已存在相同链接且相同标题时不再新增。 */
    public synchronized boolean insertArticleIfNotDuplicate(long siteId, String url, String title,
            LocalDate publishDate, String source, String content, boolean external, String region) {
        if (!existsArticle(siteId, url) && existsArticleInOtherEnabledSite(siteId, url, title)) {
            return false;
        }
        upsertArticle(siteId, url, title, publishDate, source, content, external, region);
        return true;
    }

    public void upsertArticle(long siteId, String url, String title, LocalDate publishDate, String source,
            String content, boolean external, String region) {
        String text = content == null ? "" : content;
        String normalizedRegion = NoticeRegionResolver.normalizeRegion(region);
        jdbc.update("""
                INSERT INTO inloe_notice_article
                  (site_id, url, title, publish_date, source, region, content, content_length, external,
                   first_crawled_at, last_crawled_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NOW(3), NOW(3))
                ON DUPLICATE KEY UPDATE
                  title = COALESCE(NULLIF(VALUES(title), ''), title),
                  publish_date = COALESCE(VALUES(publish_date), publish_date),
                  source = COALESCE(NULLIF(VALUES(source), ''), source),
                  region = COALESCE(NULLIF(VALUES(region), ''), region),
                  content = IF(VALUES(content) = '', content, VALUES(content)),
                  content_length = IF(VALUES(content) = '', content_length, VALUES(content_length)),
                  external = VALUES(external),
                  last_crawled_at = NOW(3)
                """, siteId, url, title == null ? "" : title,
                publishDate == null ? null : Date.valueOf(publishDate),
                source == null ? "" : source, normalizedRegion, text, text.length(), external ? 1 : 0);
    }

    public void updateArticleMeta(long siteId, String url, String title, LocalDate publishDate, String source,
            String region) {
        String normalizedRegion = NoticeRegionResolver.normalizeRegion(region);
        jdbc.update("""
                UPDATE inloe_notice_article
                SET title = COALESCE(NULLIF(?, ''), title),
                    publish_date = COALESCE(?, publish_date),
                    source = COALESCE(NULLIF(?, ''), source),
                    region = COALESCE(NULLIF(?, ''), region),
                    last_crawled_at = NOW(3)
                WHERE site_id = ? AND url = ?
                """, title == null ? "" : title, publishDate == null ? null : Date.valueOf(publishDate),
                source == null ? "" : source, normalizedRegion, siteId, url);
    }

    public List<ArticleClassifyRow> listArticlesForClassify(boolean force, Long siteId) {
        StringBuilder sql = new StringBuilder("""
                SELECT a.id, a.site_id, a.title, LEFT(a.content, 240) AS excerpt,
                       s.category AS site_category, s.institution AS institution, a.source AS source
                FROM inloe_notice_article a
                LEFT JOIN inloe_notice_site s ON s.id = a.site_id
                WHERE 1 = 1
                """);
        List<Object> args = new ArrayList<>();
        if (siteId != null) {
            sql.append(" AND a.site_id = ?");
            args.add(siteId);
        }
        if (!force) {
            sql.append(" AND a.ai_classified_at IS NULL");
        }
        sql.append(" ORDER BY a.id");
        return jdbc.query(sql.toString(), (rs, i) -> new ArticleClassifyRow(
                rs.getLong("id"),
                rs.getLong("site_id"),
                rs.getString("title") == null ? "" : rs.getString("title"),
                rs.getString("excerpt") == null ? "" : rs.getString("excerpt"),
                rs.getString("site_category"),
                rs.getString("institution"),
                rs.getString("source")), args.toArray());
    }

    public void updateArticleClassification(long id, String aiCategory) {
        jdbc.update("""
                UPDATE inloe_notice_article
                SET ai_category = ?, ai_classified_at = NOW(3)
                WHERE id = ?
                """, aiCategory == null ? "" : aiCategory, id);
    }

    public void deleteStalePushRecords(long targetId, long articleId, String currentLabelKey) {
        jdbc.update("""
                DELETE FROM inloe_notice_article_push
                WHERE target_id = ? AND article_id = ? AND label_key <> ?
                """, targetId, articleId,
                currentLabelKey == null ? NoticeArticleAiClassifier.categoryKey(null) : currentLabelKey);
    }

    public ArticleClassifyStats articleClassifyStats() {
        return jdbc.queryForObject("""
                SELECT COUNT(*) AS total,
                       COALESCE(SUM(ai_classified_at IS NOT NULL), 0) AS classified,
                       COALESCE(SUM(ai_classified_at IS NULL), 0) AS unclassified
                FROM inloe_notice_article
                """, (rs, i) -> new ArticleClassifyStats(
                rs.getLong("total"),
                rs.getLong("classified"),
                rs.getLong("unclassified")));
    }

    public List<String> distinctArticleRegions() {
        return jdbc.queryForList("""
                SELECT region FROM (
                  SELECT COALESCE(NULLIF(a.region, ''), s.region) AS region
                  FROM inloe_notice_article a
                  JOIN inloe_notice_site s ON s.id = a.site_id
                ) t WHERE region <> ''
                GROUP BY region ORDER BY MIN(region)
                """, String.class);
    }

    public List<String> distinctSiteCategories() {
        return jdbc.queryForList("""
                SELECT DISTINCT category FROM inloe_notice_site
                WHERE category <> '' ORDER BY category
                """, String.class);
    }

    public List<String> distinctAiCategories() {
        List<String> rows = jdbc.queryForList("""
                SELECT DISTINCT ai_category FROM inloe_notice_article
                WHERE ai_category <> '' ORDER BY ai_category
                """, String.class);
        java.util.LinkedHashSet<String> labels = new java.util.LinkedHashSet<>();
        for (String row : rows) {
            if (row == null) {
                continue;
            }
            for (String part : row.split(",")) {
                String label = part.trim();
                if (!label.isEmpty()) {
                    labels.add(label);
                }
            }
        }
        return new ArrayList<>(labels);
    }

    public ArticlePage searchArticles(Long siteId, String keyword, String source, LocalDate dateFrom,
            LocalDate dateTo, String region, String aiCategory, int limit, int offset) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        if (siteId != null) {
            where.append(" AND a.site_id = ?");
            args.add(siteId);
        }
        if (notBlank(keyword)) {
            String like = "%" + escapeLike(keyword.trim()) + "%";
            where.append(" AND (a.title LIKE ? OR a.source LIKE ? OR a.content LIKE ?"
                    + " OR a.ai_category LIKE ? OR a.region LIKE ?)");
            for (int i = 0; i < 5; i++) {
                args.add(like);
            }
        }
        if (notBlank(source)) {
            where.append(" AND a.source LIKE ?");
            args.add("%" + escapeLike(source.trim()) + "%");
        }
        if (notBlank(region)) {
            where.append(" AND COALESCE(NULLIF(a.region, ''), s.region) = ?");
            args.add(NoticeRegionResolver.normalizeRegion(region));
        }
        if (notBlank(aiCategory)) {
            String category = aiCategory.trim();
            if ("__PENDING__".equals(category)) {
                where.append(" AND a.ai_classified_at IS NULL");
            } else if ("__NONE__".equals(category)) {
                where.append(" AND a.ai_classified_at IS NOT NULL AND a.ai_category = ''");
            } else {
                where.append(" AND FIND_IN_SET(?, a.ai_category) > 0");
                args.add(category);
            }
        }
        if (dateFrom != null) {
            where.append(" AND a.publish_date >= ?");
            args.add(Date.valueOf(dateFrom));
        }
        if (dateTo != null) {
            where.append(" AND a.publish_date <= ?");
            args.add(Date.valueOf(dateTo));
        }
        Long total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM inloe_notice_article a JOIN inloe_notice_site s ON s.id = a.site_id" + where,
                Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(limit);
        pageArgs.add(offset);
        List<ArticleSummary> items = jdbc.query("""
                SELECT a.id, a.site_id, s.site_name,
                       COALESCE(NULLIF(a.region, ''), s.region) AS region,
                       a.title, a.url, a.publish_date, a.source, a.ai_category, a.ai_classified_at,
                       LEFT(a.content, 240) AS excerpt, a.content_length, a.external,
                       a.first_crawled_at, a.last_crawled_at
                FROM inloe_notice_article a
                JOIN inloe_notice_site s ON s.id = a.site_id
                """ + where + " ORDER BY a.publish_date DESC, a.id DESC LIMIT ? OFFSET ?",
                (rs, i) -> mapArticleSummary(rs), pageArgs.toArray());
        return new ArticlePage(total == null ? 0 : total, items);
    }

    public ArticlePage searchArticles(ArticleQuery query) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        if (query.siteId() != null) {
            where.append(" AND a.site_id = ?");
            args.add(query.siteId());
        }
        List<String> keywords = keywordTerms(query.keyword());
        if (!keywords.isEmpty()) {
            where.append(" AND (");
            for (int t = 0; t < keywords.size(); t++) {
                if (t > 0) {
                    where.append(" AND ");
                }
                String like = "%" + escapeLike(keywords.get(t)) + "%";
                where.append("(a.title LIKE ? OR a.source LIKE ? OR a.content LIKE ?"
                        + " OR a.ai_category LIKE ? OR COALESCE(NULLIF(a.region, ''), s.region) LIKE ?"
                        + " OR s.site_name LIKE ? OR s.institution LIKE ?)");
                for (int i = 0; i < 7; i++) {
                    args.add(like);
                }
            }
            where.append(")");
        }
        if (notBlank(query.source())) {
            where.append(" AND a.source LIKE ?");
            args.add("%" + escapeLike(query.source().trim()) + "%");
        }
        if (notBlank(query.region())) {
            where.append(" AND COALESCE(NULLIF(a.region, ''), s.region) LIKE ?");
            args.add("%" + escapeLike(NoticeRegionResolver.normalizeRegion(query.region())) + "%");
        }
        if (query.publishDateFrom() != null) {
            where.append(" AND a.publish_date >= ?");
            args.add(Date.valueOf(query.publishDateFrom()));
        }
        if (query.publishDateTo() != null) {
            where.append(" AND a.publish_date <= ?");
            args.add(Date.valueOf(query.publishDateTo()));
        }
        if (query.crawledAtFrom() != null) {
            where.append(" AND a.last_crawled_at >= ?");
            args.add(toTimestamp(query.crawledAtFrom()));
        }
        if (query.crawledAtTo() != null) {
            where.append(" AND a.last_crawled_at <= ?");
            args.add(toTimestamp(query.crawledAtTo()));
        }
        if (query.aiCategories() != null && !query.aiCategories().isEmpty()) {
            List<String> clauses = new ArrayList<>();
            for (String label : query.aiCategories()) {
                if (notBlank(label)) {
                    clauses.add("FIND_IN_SET(?, a.ai_category) > 0");
                    args.add(label.trim());
                }
            }
            if (!clauses.isEmpty()) {
                where.append(" AND (").append(String.join(
                        query.matchAllAiCategories() ? " AND " : " OR ", clauses)).append(")");
            }
        }
        Long total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM inloe_notice_article a JOIN inloe_notice_site s ON s.id = a.site_id" + where,
                Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(query.limit());
        pageArgs.add(query.offset());
        List<ArticleSummary> items = jdbc.query("""
                SELECT a.id, a.site_id, s.site_name,
                       COALESCE(NULLIF(a.region, ''), s.region) AS region,
                       a.title, a.url, a.publish_date, a.source, a.ai_category, a.ai_classified_at,
                       LEFT(a.content, 240) AS excerpt, a.content_length, a.external,
                       a.first_crawled_at, a.last_crawled_at
                FROM inloe_notice_article a
                JOIN inloe_notice_site s ON s.id = a.site_id
                """ + where + " ORDER BY a.publish_date DESC, a.id DESC LIMIT ? OFFSET ?",
                (rs, i) -> mapArticleSummary(rs), pageArgs.toArray());
        return new ArticlePage(total == null ? 0 : total, items);
    }

    public ArticleTagStats articleTagStats() {
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM inloe_notice_article", Long.class);
        List<String> rows = jdbc.queryForList("SELECT ai_category FROM inloe_notice_article", String.class);
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String label : NoticeArticleAiClassifier.taxonomy()) {
            counts.put(label, 0L);
        }
        for (String row : rows) {
            LinkedHashSet<String> labels = new LinkedHashSet<>();
            if (row != null) {
                for (String part : row.split("[,，、;；]")) {
                    String label = NoticeArticleAiClassifier.canonicalLabel(part);
                    if (label != null) {
                        labels.add(label);
                    }
                }
            }
            if (labels.isEmpty()) {
                labels.add(NoticeArticleAiClassifier.canonicalOrOther(null));
            }
            for (String label : labels) {
                counts.merge(label, 1L, Long::sum);
            }
        }
        return new ArticleTagStats(total == null ? 0 : total, counts);
    }

    public Optional<ArticleDetail> findArticle(long id) {
        return jdbc.query("""
                SELECT a.id, a.site_id, s.site_name, s.institution,
                       COALESCE(NULLIF(a.region, ''), s.region) AS region,
                       a.ai_category, a.ai_classified_at, s.category,
                       s.crawl_url, s.homepage_url, a.title, a.url, a.publish_date, a.source, a.content,
                       a.content_length, a.external, a.first_crawled_at, a.last_crawled_at
                FROM inloe_notice_article a
                JOIN inloe_notice_site s ON s.id = a.site_id
                WHERE a.id = ?
                """, (rs, i) -> new ArticleDetail(
                rs.getLong("id"),
                rs.getLong("site_id"),
                rs.getString("site_name"),
                rs.getString("institution"),
                rs.getString("region"),
                rs.getString("ai_category") == null ? "" : rs.getString("ai_category"),
                toLocalTime(rs.getTimestamp("ai_classified_at")),
                rs.getString("category"),
                rs.getString("crawl_url"),
                rs.getString("homepage_url"),
                rs.getString("title"),
                rs.getString("url"),
                toLocalDate(rs.getDate("publish_date")),
                rs.getString("source"),
                rs.getString("content") == null ? "" : rs.getString("content"),
                rs.getInt("content_length"),
                rs.getBoolean("external"),
                toLocalTime(rs.getTimestamp("first_crawled_at")),
                toLocalTime(rs.getTimestamp("last_crawled_at"))),
                id).stream().findFirst();
    }

    public List<PushCandidate> listPushCandidates() {
        return jdbc.query("""
                SELECT a.id, a.url, a.title, a.content,
                       COALESCE(NULLIF(a.region, ''), s.region) AS region,
                       a.publish_date, a.ai_category, a.last_crawled_at
                FROM inloe_notice_article a
                JOIN inloe_notice_site s ON s.id = a.site_id
                WHERE a.content IS NOT NULL AND TRIM(a.content) <> ''
                ORDER BY a.id
                """, (rs, i) -> new PushCandidate(
                rs.getLong("id"),
                rs.getString("url") == null ? "" : rs.getString("url"),
                rs.getString("title") == null ? "" : rs.getString("title"),
                rs.getString("content") == null ? "" : rs.getString("content"),
                rs.getString("region") == null ? "" : rs.getString("region"),
                toLocalDate(rs.getDate("publish_date")),
                rs.getString("ai_category") == null ? "" : rs.getString("ai_category"),
                toLocalTime(rs.getTimestamp("last_crawled_at"))));
    }

    public List<PushRecord> listPushRecords(long targetId) {
        return jdbc.query("""
                SELECT target_id, article_id, label_key, content_hash, status, pushed_at
                FROM inloe_notice_article_push
                WHERE target_id = ?
                """, (rs, i) -> new PushRecord(
                rs.getLong("target_id"),
                rs.getLong("article_id"),
                rs.getString("label_key"),
                rs.getString("content_hash"),
                rs.getString("status"),
                toLocalTime(rs.getTimestamp("pushed_at"))), targetId);
    }

    public PushStats pushStats(long targetId) {
        return jdbc.queryForObject("""
                SELECT
                  (SELECT COUNT(*) FROM inloe_notice_article
                    WHERE content IS NOT NULL AND TRIM(content) <> '') AS eligible_articles,
                  (SELECT COUNT(DISTINCT article_id) FROM inloe_notice_article_push
                    WHERE target_id = ? AND status = 'SUCCEEDED') AS pushed_articles,
                  (SELECT COUNT(*) FROM inloe_notice_article_push
                    WHERE target_id = ?) AS total_documents,
                  (SELECT COUNT(*) FROM inloe_notice_article_push
                    WHERE target_id = ? AND status = 'SUCCEEDED') AS pushed_documents,
                  (SELECT COUNT(*) FROM inloe_notice_article_push
                    WHERE target_id = ? AND status = 'FAILED') AS failed_documents,
                  (SELECT MAX(pushed_at) FROM inloe_notice_article_push
                    WHERE target_id = ?) AS last_pushed_at
                """, (rs, i) -> new PushStats(
                rs.getLong("eligible_articles"),
                rs.getLong("pushed_articles"),
                rs.getLong("total_documents"),
                rs.getLong("pushed_documents"),
                rs.getLong("failed_documents"),
                toLocalTime(rs.getTimestamp("last_pushed_at"))),
                targetId, targetId, targetId, targetId, targetId);
    }

    public void upsertPushRecord(long targetId, long articleId, String labelKey, String labelValue,
            String contentHash, boolean succeeded, String error) {
        String status = succeeded ? "SUCCEEDED" : "FAILED";
        String message = error == null ? "" : (error.length() > 500 ? error.substring(0, 500) : error);
        jdbc.update("""
                INSERT INTO inloe_notice_article_push
                  (target_id, article_id, label_key, label_value, content_hash, status, last_error,
                   last_attempt_at, pushed_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, NOW(3), IF(? = 'SUCCEEDED', NOW(3), NULL))
                ON DUPLICATE KEY UPDATE
                  label_value = VALUES(label_value),
                  content_hash = VALUES(content_hash),
                  status = VALUES(status),
                  last_error = VALUES(last_error),
                  last_attempt_at = NOW(3),
                  pushed_at = IF(VALUES(status) = 'SUCCEEDED', NOW(3), pushed_at)
                """, targetId, articleId,
                labelKey == null ? NoticeArticleAiClassifier.categoryKey(null) : labelKey,
                labelValue == null ? "" : labelValue, contentHash == null ? "" : contentHash,
                status, message, status);
    }

    public long createRun(String batchId, long siteId, String triggerType, String mode, String operator,
            boolean startNow) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        String sql = startNow
                ? """
                  INSERT INTO inloe_notice_site_run
                    (batch_id, site_id, trigger_type, mode, status, operator, started_at)
                  VALUES (?, ?, ?, ?, 'RUNNING', ?, NOW(3))
                  """
                : """
                  INSERT INTO inloe_notice_site_run
                    (batch_id, site_id, trigger_type, mode, status, operator)
                  VALUES (?, ?, ?, ?, 'QUEUED', ?)
                  """;
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, batchId);
            ps.setLong(2, siteId);
            ps.setString(3, triggerType);
            ps.setString(4, mode);
            ps.setString(5, operator);
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("创建爬取运行记录失败：未返回主键");
        }
        return key.longValue();
    }

    public void markRunStarted(long runId) {
        jdbc.update("UPDATE inloe_notice_site_run SET status = 'RUNNING', started_at = COALESCE(started_at, NOW(3))"
                + " WHERE id = ?", runId);
    }

    public void finishRun(long runId, String status, int pagesTotal, int listTotal, int insertedCount,
            int updatedCount, int detailFailed, int externalCount, String errorMessage) {
        jdbc.update("""
                UPDATE inloe_notice_site_run
                SET status = ?, pages_total = ?, list_total = ?, inserted_count = ?, updated_count = ?,
                    detail_failed = ?, external_count = ?, error_message = ?, finished_at = NOW(3)
                WHERE id = ?
                """, status, pagesTotal, listTotal, insertedCount, updatedCount, detailFailed,
                externalCount, errorMessage, runId);
    }

    public int recoverStaleRuns() {
        int n = jdbc.update("""
                UPDATE inloe_notice_site_run
                SET status = 'FAILED', error_message = '服务重启，任务被标记为失败', finished_at = NOW(3)
                WHERE status IN ('QUEUED', 'RUNNING')
                """);
        jdbc.update("""
                UPDATE inloe_notice_site
                SET last_status = 'FAILED', last_error = '服务重启，运行中的任务被标记为失败'
                WHERE last_status = 'RUNNING'
                """);
        return n;
    }

    public Optional<Long> findActiveRunId(long siteId) {
        return jdbc.queryForList("""
                SELECT id FROM inloe_notice_site_run
                WHERE site_id = ? AND status IN ('QUEUED', 'RUNNING')
                ORDER BY id DESC LIMIT 1
                """, Long.class, siteId).stream().findFirst();
    }

    public List<Run> listRuns(Long siteId, String batchId, String status, int limit) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        if (siteId != null) {
            where.append(" AND r.site_id = ?");
            args.add(siteId);
        }
        if (notBlank(batchId)) {
            where.append(" AND r.batch_id = ?");
            args.add(batchId.trim());
        }
        if (notBlank(status)) {
            where.append(" AND r.status = ?");
            args.add(status.trim());
        }
        args.add(limit);
        return jdbc.query("""
                SELECT r.id, r.batch_id, r.site_id, s.site_name, s.region, s.category, s.crawl_url,
                       r.trigger_type, r.mode, r.status, r.pages_total, r.list_total, r.inserted_count,
                       r.updated_count, r.detail_failed, r.external_count, r.error_message, r.operator,
                       r.started_at, r.finished_at, r.created_at
                FROM inloe_notice_site_run r
                JOIN inloe_notice_site s ON s.id = r.site_id
                """ + where + " ORDER BY r.id DESC LIMIT ?", (rs, i) -> mapRun(rs), args.toArray());
    }

    public Optional<Run> findRun(long runId) {
        return jdbc.query("""
                SELECT r.id, r.batch_id, r.site_id, s.site_name, s.region, s.category, s.crawl_url,
                       r.trigger_type, r.mode, r.status, r.pages_total, r.list_total, r.inserted_count,
                       r.updated_count, r.detail_failed, r.external_count, r.error_message, r.operator,
                       r.started_at, r.finished_at, r.created_at
                FROM inloe_notice_site_run r
                JOIN inloe_notice_site s ON s.id = r.site_id
                WHERE r.id = ?
                """, (rs, i) -> mapRun(rs), runId).stream().findFirst();
    }

    public Optional<BatchStats> batchStats(String batchId) {
        if (!notBlank(batchId)) {
            return Optional.empty();
        }
        return jdbc.query("""
                SELECT batch_id, COUNT(*) AS total,
                       COALESCE(SUM(status = 'QUEUED'), 0) AS queued,
                       COALESCE(SUM(status = 'RUNNING'), 0) AS running,
                       COALESCE(SUM(status = 'SUCCEEDED'), 0) AS succeeded,
                       COALESCE(SUM(status = 'FAILED'), 0) AS failed,
                       MIN(created_at) AS started_at,
                       MAX(finished_at) AS finished_at
                FROM inloe_notice_site_run
                WHERE batch_id = ?
                GROUP BY batch_id
                """, (rs, i) -> new BatchStats(
                rs.getString("batch_id"),
                rs.getLong("total"),
                rs.getLong("queued"),
                rs.getLong("running"),
                rs.getLong("succeeded"),
                rs.getLong("failed"),
                toLocalTime(rs.getTimestamp("started_at")),
                toLocalTime(rs.getTimestamp("finished_at"))),
                batchId.trim()).stream().findFirst();
    }

    public Optional<BatchStats> latestBatchStats() {
        List<String> ids = jdbc.queryForList("""
                SELECT batch_id FROM inloe_notice_site_run
                WHERE batch_id IS NOT NULL
                ORDER BY id DESC LIMIT 1
                """, String.class);
        return ids.isEmpty() ? Optional.empty() : batchStats(ids.get(0));
    }

    public List<PushTarget> listPushTargets() {
        return jdbc.query("""
                SELECT id, name, endpoint_url, enabled, created_by, updated_by, created_at, updated_at
                FROM inloe_notice_push_target
                ORDER BY id
                """, (rs, i) -> mapPushTarget(rs));
    }

    public Optional<PushTarget> findPushTarget(long id) {
        return jdbc.query("""
                SELECT id, name, endpoint_url, enabled, created_by, updated_by, created_at, updated_at
                FROM inloe_notice_push_target
                WHERE id = ?
                """, (rs, i) -> mapPushTarget(rs), id).stream().findFirst();
    }

    public boolean existsPushTargetEndpoint(String endpointUrl, Long excludeId) {
        Long count;
        if (excludeId == null) {
            count = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM inloe_notice_push_target WHERE endpoint_url = ?
                    """, Long.class, endpointUrl);
        } else {
            count = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM inloe_notice_push_target
                    WHERE endpoint_url = ? AND id <> ?
                    """, Long.class, endpointUrl, excludeId);
        }
        return count != null && count > 0;
    }

    public long createPushTarget(String name, String endpointUrl, boolean enabled, String actor) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("""
                    INSERT INTO inloe_notice_push_target
                      (name, endpoint_url, enabled, created_by, updated_by)
                    VALUES (?, ?, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, name);
            ps.setString(2, endpointUrl);
            ps.setInt(3, enabled ? 1 : 0);
            ps.setString(4, actor == null ? "" : actor);
            ps.setString(5, actor == null ? "" : actor);
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("创建推送目标失败：未返回主键");
        }
        return key.longValue();
    }

    public boolean updatePushTarget(long id, String name, String endpointUrl, boolean enabled, String actor) {
        return jdbc.update("""
                UPDATE inloe_notice_push_target
                SET name = ?, endpoint_url = ?, enabled = ?, updated_by = ?, updated_at = NOW(3)
                WHERE id = ?
                """, name, endpointUrl, enabled ? 1 : 0, actor == null ? "" : actor, id) > 0;
    }

    public boolean deletePushTarget(long id) {
        return jdbc.update("DELETE FROM inloe_notice_push_target WHERE id = ?", id) > 0;
    }

    public void upsertDefaultPushTarget(String name, String endpointUrl, boolean enabled, String actor) {
        jdbc.update("""
                INSERT INTO inloe_notice_push_target
                  (id, name, endpoint_url, enabled, created_by, updated_by, updated_at)
                VALUES (1, ?, ?, ?, ?, ?, NOW(3))
                ON DUPLICATE KEY UPDATE
                  name = VALUES(name),
                  endpoint_url = VALUES(endpoint_url),
                  enabled = VALUES(enabled),
                  updated_by = VALUES(updated_by),
                  updated_at = NOW(3)
                """, name, endpointUrl, enabled ? 1 : 0, actor == null ? "" : actor,
                actor == null ? "" : actor);
    }

    private static PushTarget mapPushTarget(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new PushTarget(
                rs.getLong("id"),
                rs.getString("name"),
                rs.getString("endpoint_url"),
                rs.getBoolean("enabled"),
                rs.getString("created_by"),
                rs.getString("updated_by"),
                toLocalTime(rs.getTimestamp("created_at")),
                toLocalTime(rs.getTimestamp("updated_at")));
    }

    public Optional<Schedule> findSchedule() {
        return jdbc.query("""
                SELECT enabled, cron_expression, next_run_at, updated_by, updated_at
                FROM inloe_notice_site_schedule WHERE id = 1
                """, (rs, i) -> new Schedule(
                rs.getBoolean("enabled"),
                rs.getString("cron_expression"),
                toLocalTime(rs.getTimestamp("next_run_at")),
                rs.getString("updated_by"),
                toLocalTime(rs.getTimestamp("updated_at")))).stream().findFirst();
    }

    public void updateSchedule(boolean enabled, String cronExpression, LocalDateTime nextRunAt,
            String updatedBy) {
        jdbc.update("""
                INSERT INTO inloe_notice_site_schedule
                  (id, enabled, cron_expression, next_run_at, updated_by, updated_at)
                VALUES (1, ?, ?, ?, ?, NOW(3))
                ON DUPLICATE KEY UPDATE
                  enabled = VALUES(enabled),
                  cron_expression = VALUES(cron_expression),
                  next_run_at = VALUES(next_run_at),
                  updated_by = VALUES(updated_by),
                  updated_at = NOW(3)
                """, enabled ? 1 : 0, cronExpression, toTimestamp(nextRunAt), updatedBy);
    }

    public void updateNextRun(LocalDateTime nextRunAt) {
        jdbc.update("UPDATE inloe_notice_site_schedule SET next_run_at = ? WHERE id = 1",
                toTimestamp(nextRunAt));
    }

    /** 以数据库条件更新抢占一次定时触发，避免多副本重复执行。 */
    public boolean claimSchedule(LocalDateTime expectedNextRunAt, LocalDateTime followingRunAt) {
        int rows = jdbc.update("""
                UPDATE inloe_notice_site_schedule
                SET next_run_at = ?
                WHERE id = 1 AND enabled = 1 AND next_run_at <=> ?
                """, toTimestamp(followingRunAt), toTimestamp(expectedNextRunAt));
        return rows > 0;
    }

    private static Site mapSite(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Site(
                rs.getLong("id"),
                rs.getString("site_key"),
                rs.getString("level"),
                rs.getString("region"),
                rs.getString("category"),
                rs.getString("institution"),
                rs.getString("site_name"),
                rs.getString("homepage_url"),
                rs.getString("crawl_url"),
                rs.getString("focus_areas"),
                rs.getString("remark"),
                rs.getString("channel_type"),
                rs.getBoolean("enabled"),
                rs.getInt("max_items"),
                toLocalDate(rs.getDate("publish_since")),
                rs.getString("last_status"),
                rs.getString("last_error"),
                toLocalTime(rs.getTimestamp("last_crawl_at")),
                rs.getInt("last_new_count"),
                rs.getLong("article_count"),
                toLocalTime(rs.getTimestamp("updated_at")));
    }

    private static ArticleSummary mapArticleSummary(java.sql.ResultSet rs) throws java.sql.SQLException {
        String excerpt = rs.getString("excerpt");
        return new ArticleSummary(
                rs.getLong("id"),
                rs.getLong("site_id"),
                rs.getString("site_name"),
                rs.getString("region") == null ? "" : rs.getString("region"),
                rs.getString("title"),
                rs.getString("url"),
                toLocalDate(rs.getDate("publish_date")),
                rs.getString("source"),
                rs.getString("ai_category") == null ? "" : rs.getString("ai_category"),
                toLocalTime(rs.getTimestamp("ai_classified_at")),
                excerpt == null ? "" : excerpt,
                rs.getInt("content_length"),
                rs.getBoolean("external"),
                toLocalTime(rs.getTimestamp("first_crawled_at")),
                toLocalTime(rs.getTimestamp("last_crawled_at")));
    }

    private static Run mapRun(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Run(
                rs.getLong("id"),
                rs.getString("batch_id"),
                rs.getLong("site_id"),
                rs.getString("site_name"),
                rs.getString("region"),
                rs.getString("category"),
                rs.getString("crawl_url"),
                rs.getString("trigger_type"),
                rs.getString("mode"),
                rs.getString("status"),
                rs.getInt("pages_total"),
                rs.getInt("list_total"),
                rs.getInt("inserted_count"),
                rs.getInt("updated_count"),
                rs.getInt("detail_failed"),
                rs.getInt("external_count"),
                rs.getString("error_message"),
                rs.getString("operator"),
                toLocalTime(rs.getTimestamp("started_at")),
                toLocalTime(rs.getTimestamp("finished_at")),
                toLocalTime(rs.getTimestamp("created_at")));
    }

    private static LocalDate toLocalDate(Date date) {
        return date == null ? null : date.toLocalDate();
    }

    private static LocalDateTime toLocalTime(Timestamp ts) {
        return ts == null ? null : LocalDateTime.ofInstant(ts.toInstant(), DB_ZONE);
    }

    private static Timestamp toTimestamp(LocalDateTime time) {
        return time == null ? null : Timestamp.from(time.atZone(DB_ZONE).toInstant());
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    static List<String> keywordTerms(String keyword) {
        if (!notBlank(keyword)) {
            return List.of();
        }
        LinkedHashSet<String> terms = new LinkedHashSet<>();
        for (String part : KEYWORD_SEPARATOR.split(keyword.trim())) {
            String term = part.trim();
            if (!term.isEmpty()) {
                terms.add(term);
            }
        }
        return new ArrayList<>(terms);
    }

    private static String escapeLike(String raw) {
        return raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
