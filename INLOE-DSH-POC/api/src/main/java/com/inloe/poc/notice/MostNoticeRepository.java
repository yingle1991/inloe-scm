package com.inloe.poc.notice;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 公开公示中科技部通知公告通道（site_key=most_kjjh）的只读查询。时间字段均为 DB 本地时间（Asia/Shanghai）。 */
@Repository
public class MostNoticeRepository {

    private static final String MOST_SITE_KEY = "most_kjjh";
    private static final String FROM_ARTICLES = """
            FROM inloe_notice_article a
            JOIN inloe_notice_site s ON s.id = a.site_id
            WHERE s.site_key = ?
            """;
    private static final String SUMMARY_COLUMNS = """
            a.id, a.title, a.url, a.publish_date, a.source, LEFT(a.content, 240) AS excerpt,
            a.content_length, a.external, a.first_crawled_at, a.last_crawled_at
            """;
    // 业务层使用 Asia/Shanghai 本地时间；JVM 默认时区可能为 UTC，必须显式转换，避免经 JDBC 读写偏移 8 小时。
    private static final ZoneId DB_ZONE = ZoneId.of("Asia/Shanghai");
    private static final String DETAIL_COLUMNS = """
            a.id, a.title, a.url, a.publish_date, a.source, a.content, a.content_length,
            a.external, a.first_crawled_at, a.last_crawled_at
            """;

    private final JdbcTemplate jdbc;

    public MostNoticeRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record NoticeSummary(
            long id,
            String title,
            String url,
            LocalDate publishDate,
            String source,
            String excerpt,
            int contentLength,
            boolean external,
            LocalDateTime firstCrawledAt,
            LocalDateTime lastCrawledAt) {
    }

    public record NoticeDetail(
            long id,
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

    public record SearchResult(long total, List<NoticeSummary> items) {
    }

    public record Stats(
            long total,
            long externalCount,
            LocalDate earliestPublishDate,
            LocalDate latestPublishDate,
            LocalDateTime lastCrawledAt) {
    }

    public record Schedule(
            boolean enabled,
            String cronExpression,
            LocalDateTime nextRunAt,
            String updatedBy,
            LocalDateTime updatedAt) {
    }

    public SearchResult search(String keyword, String source, LocalDate dateFrom, LocalDate dateTo,
            int limit, int offset) {
        StringBuilder where = new StringBuilder();
        List<Object> args = new ArrayList<>();
        args.add(MOST_SITE_KEY);
        if (keyword != null && !keyword.isBlank()) {
            String like = "%" + escapeLike(keyword.trim()) + "%";
            where.append(" AND (a.title LIKE ? OR a.source LIKE ? OR a.content LIKE ?)");
            args.add(like);
            args.add(like);
            args.add(like);
        }
        if (source != null && !source.isBlank()) {
            where.append(" AND a.source LIKE ?");
            args.add("%" + escapeLike(source.trim()) + "%");
        }
        if (dateFrom != null) {
            where.append(" AND a.publish_date >= ?");
            args.add(Date.valueOf(dateFrom));
        }
        if (dateTo != null) {
            where.append(" AND a.publish_date <= ?");
            args.add(Date.valueOf(dateTo));
        }
        Long total = jdbc.queryForObject("SELECT COUNT(*) " + FROM_ARTICLES + where, Long.class,
                args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(limit);
        pageArgs.add(offset);
        List<NoticeSummary> items = jdbc.query(
                "SELECT " + SUMMARY_COLUMNS + " " + FROM_ARTICLES + where
                        + " ORDER BY a.publish_date DESC, a.id DESC LIMIT ? OFFSET ?",
                (rs, i) -> mapSummary(rs), pageArgs.toArray());
        return new SearchResult(total == null ? 0 : total, items);
    }

    public Optional<NoticeDetail> findById(long id) {
        List<NoticeDetail> rows = jdbc.query(
                "SELECT " + DETAIL_COLUMNS + " " + FROM_ARTICLES + " AND a.id = ?",
                (rs, i) -> new NoticeDetail(
                        rs.getLong("id"),
                        rs.getString("title"),
                        rs.getString("url"),
                        toLocalDate(rs.getDate("publish_date")),
                        rs.getString("source"),
                        rs.getString("content") == null ? "" : rs.getString("content"),
                        rs.getInt("content_length"),
                        rs.getBoolean("external"),
                        toLocalTime(rs.getTimestamp("first_crawled_at")),
                        toLocalTime(rs.getTimestamp("last_crawled_at"))),
                MOST_SITE_KEY, id);
        return rows.stream().findFirst();
    }

    public Stats stats() {
        return jdbc.queryForObject("""
                SELECT COUNT(*) AS total,
                       COALESCE(SUM(a.external = 1), 0) AS external_count,
                       MIN(a.publish_date) AS earliest_publish_date,
                       MAX(a.publish_date) AS latest_publish_date,
                       MAX(a.last_crawled_at) AS last_crawled_at
                """ + FROM_ARTICLES, (rs, i) -> new Stats(
                rs.getLong("total"),
                rs.getLong("external_count"),
                toLocalDate(rs.getDate("earliest_publish_date")),
                toLocalDate(rs.getDate("latest_publish_date")),
                toLocalTime(rs.getTimestamp("last_crawled_at"))), MOST_SITE_KEY);
    }

    public Optional<Schedule> findSchedule() {
        List<Schedule> rows = jdbc.query("""
                SELECT enabled, cron_expression, next_run_at, updated_by, updated_at
                FROM inloe_notice_site_schedule WHERE id = 1
                """, (rs, i) -> new Schedule(
                rs.getBoolean("enabled"),
                rs.getString("cron_expression"),
                toLocalTime(rs.getTimestamp("next_run_at")),
                rs.getString("updated_by"),
                toLocalTime(rs.getTimestamp("updated_at"))));
        return rows.stream().findFirst();
    }

    private static NoticeSummary mapSummary(java.sql.ResultSet rs) throws java.sql.SQLException {
        String excerpt = rs.getString("excerpt");
        return new NoticeSummary(
                rs.getLong("id"),
                rs.getString("title"),
                rs.getString("url"),
                toLocalDate(rs.getDate("publish_date")),
                rs.getString("source"),
                excerpt == null ? "" : excerpt,
                rs.getInt("content_length"),
                rs.getBoolean("external"),
                toLocalTime(rs.getTimestamp("first_crawled_at")),
                toLocalTime(rs.getTimestamp("last_crawled_at")));
    }

    private static LocalDate toLocalDate(Date date) {
        return date == null ? null : date.toLocalDate();
    }

    private static LocalDateTime toLocalTime(Timestamp ts) {
        return ts == null ? null : LocalDateTime.ofInstant(ts.toInstant(), DB_ZONE);
    }

    private static String escapeLike(String raw) {
        return raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
