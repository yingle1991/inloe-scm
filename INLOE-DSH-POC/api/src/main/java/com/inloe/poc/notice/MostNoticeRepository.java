package com.inloe.poc.notice;

import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/** 科技部通知公告数据表（inloe_most_notice / _schedule / _run）读写。时间字段均为 DB 本地时间（Asia/Shanghai）。 */
@Repository
public class MostNoticeRepository {

    private static final String SUMMARY_COLUMNS = """
            id, title, url, publish_date, source, LEFT(content, 240) AS excerpt, content_length,
            external, first_crawled_at, last_crawled_at
            """;
    // 业务层使用 Asia/Shanghai 本地时间；JVM 默认时区可能为 UTC，必须显式转换，避免经 JDBC 读写偏移 8 小时。
    private static final ZoneId DB_ZONE = ZoneId.of("Asia/Shanghai");
    private static final String DETAIL_COLUMNS = """
            id, title, url, publish_date, source, content, content_length,
            external, first_crawled_at, last_crawled_at
            """;
    private static final String RUN_COLUMNS = """
            id, trigger_type, mode, status, pages_total, list_total, inserted_count, updated_count,
            detail_failed, external_count, error_message, operator, started_at, finished_at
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

    public record Run(
            long id,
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
            LocalDateTime finishedAt) {
    }

    public boolean existsByUrl(String url) {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM inloe_most_notice WHERE url = ?", Integer.class, url);
        return n != null && n > 0;
    }

    /** 写入完整记录（含正文）；已存在则刷新全部字段并保留 first_crawled_at。 */
    public void upsertFull(String url, String title, LocalDate publishDate, String source,
            String content, boolean external) {
        String text = content == null ? "" : content;
        jdbc.update("""
                INSERT INTO inloe_most_notice
                  (url, title, publish_date, source, content, content_length, external,
                   first_crawled_at, last_crawled_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, NOW(3), NOW(3))
                ON DUPLICATE KEY UPDATE
                  title = VALUES(title),
                  publish_date = VALUES(publish_date),
                  source = VALUES(source),
                  content = VALUES(content),
                  content_length = VALUES(content_length),
                  external = VALUES(external),
                  last_crawled_at = NOW(3)
                """, url, title == null ? "" : title, publishDate == null ? null : Date.valueOf(publishDate),
                source == null ? "" : source, text, text.length(), external ? 1 : 0);
    }

    /** 已知记录只刷新列表元信息（增量模式与外链条目使用），空值不覆盖旧值。 */
    public void refreshMetadata(String url, String title, LocalDate publishDate, String source) {
        jdbc.update("""
                UPDATE inloe_most_notice
                SET title = COALESCE(NULLIF(?, ''), title),
                    publish_date = COALESCE(?, publish_date),
                    source = COALESCE(NULLIF(?, ''), source),
                    last_crawled_at = NOW(3)
                WHERE url = ?
                """, title == null ? "" : title, publishDate == null ? null : Date.valueOf(publishDate),
                source == null ? "" : source, url);
    }

    public SearchResult search(String keyword, String source, LocalDate dateFrom, LocalDate dateTo,
            int limit, int offset) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        if (keyword != null && !keyword.isBlank()) {
            String like = "%" + escapeLike(keyword.trim()) + "%";
            where.append(" AND (title LIKE ? OR source LIKE ? OR content LIKE ?)");
            args.add(like);
            args.add(like);
            args.add(like);
        }
        if (source != null && !source.isBlank()) {
            where.append(" AND source LIKE ?");
            args.add("%" + escapeLike(source.trim()) + "%");
        }
        if (dateFrom != null) {
            where.append(" AND publish_date >= ?");
            args.add(Date.valueOf(dateFrom));
        }
        if (dateTo != null) {
            where.append(" AND publish_date <= ?");
            args.add(Date.valueOf(dateTo));
        }
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM inloe_most_notice" + where, Long.class,
                args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(limit);
        pageArgs.add(offset);
        List<NoticeSummary> items = jdbc.query(
                "SELECT " + SUMMARY_COLUMNS + " FROM inloe_most_notice" + where
                        + " ORDER BY publish_date DESC, id DESC LIMIT ? OFFSET ?",
                (rs, i) -> mapSummary(rs), pageArgs.toArray());
        return new SearchResult(total == null ? 0 : total, items);
    }

    public Optional<NoticeDetail> findById(long id) {
        List<NoticeDetail> rows = jdbc.query(
                "SELECT " + DETAIL_COLUMNS + " FROM inloe_most_notice WHERE id = ?",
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
                id);
        return rows.stream().findFirst();
    }

    public Stats stats() {
        return jdbc.queryForObject("""
                SELECT COUNT(*) AS total,
                       COALESCE(SUM(external = 1), 0) AS external_count,
                       MIN(publish_date) AS earliest_publish_date,
                       MAX(publish_date) AS latest_publish_date,
                       MAX(last_crawled_at) AS last_crawled_at
                FROM inloe_most_notice
                """, (rs, i) -> new Stats(
                rs.getLong("total"),
                rs.getLong("external_count"),
                toLocalDate(rs.getDate("earliest_publish_date")),
                toLocalDate(rs.getDate("latest_publish_date")),
                toLocalTime(rs.getTimestamp("last_crawled_at"))));
    }

    public Optional<Schedule> findSchedule() {
        List<Schedule> rows = jdbc.query("""
                SELECT enabled, cron_expression, next_run_at, updated_by, updated_at
                FROM inloe_most_notice_schedule WHERE id = 1
                """, (rs, i) -> new Schedule(
                rs.getBoolean("enabled"),
                rs.getString("cron_expression"),
                toLocalTime(rs.getTimestamp("next_run_at")),
                rs.getString("updated_by"),
                toLocalTime(rs.getTimestamp("updated_at"))));
        return rows.stream().findFirst();
    }

    public void updateSchedule(boolean enabled, String cronExpression, LocalDateTime nextRunAt,
            String updatedBy) {
        jdbc.update("""
                INSERT INTO inloe_most_notice_schedule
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
        jdbc.update("UPDATE inloe_most_notice_schedule SET next_run_at = ? WHERE id = 1",
                toTimestamp(nextRunAt));
    }

    /** 以数据库条件更新抢占一次定时触发，避免多副本重复执行。 */
    public boolean claimSchedule(LocalDateTime expectedNextRunAt, LocalDateTime followingRunAt) {
        int rows = jdbc.update("""
                UPDATE inloe_most_notice_schedule
                SET next_run_at = ?
                WHERE id = 1 AND enabled = 1 AND next_run_at <=> ?
                """, toTimestamp(followingRunAt), toTimestamp(expectedNextRunAt));
        return rows > 0;
    }

    public long createRun(String triggerType, String mode, String operator) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("""
                    INSERT INTO inloe_most_notice_run (trigger_type, mode, status, operator, started_at)
                    VALUES (?, ?, 'RUNNING', ?, NOW(3))
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, triggerType);
            ps.setString(2, mode);
            ps.setString(3, operator);
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("创建爬取运行记录失败：未返回主键");
        }
        return key.longValue();
    }

    public void finishRun(long id, String status, int pagesTotal, int listTotal, int insertedCount,
            int updatedCount, int detailFailed, int externalCount, String errorMessage) {
        jdbc.update("""
                UPDATE inloe_most_notice_run
                SET status = ?, pages_total = ?, list_total = ?, inserted_count = ?, updated_count = ?,
                    detail_failed = ?, external_count = ?, error_message = ?, finished_at = NOW(3)
                WHERE id = ?
                """, status, pagesTotal, listTotal, insertedCount, updatedCount, detailFailed,
                externalCount, errorMessage, id);
    }

    public int failStaleRuns() {
        return jdbc.update("""
                UPDATE inloe_most_notice_run
                SET status = 'FAILED', error_message = '服务重启，运行中的任务被标记为失败', finished_at = NOW(3)
                WHERE status = 'RUNNING'
                """);
    }

    public List<Run> listRuns(int limit) {
        return jdbc.query("SELECT " + RUN_COLUMNS + " FROM inloe_most_notice_run ORDER BY id DESC LIMIT ?",
                (rs, i) -> mapRun(rs), limit);
    }

    public Optional<Run> latestRun() {
        return jdbc.query("SELECT " + RUN_COLUMNS + " FROM inloe_most_notice_run ORDER BY id DESC LIMIT 1",
                (rs, i) -> mapRun(rs)).stream().findFirst();
    }

    public Optional<Run> latestRunByStatus(String status) {
        return jdbc.query("SELECT " + RUN_COLUMNS + " FROM inloe_most_notice_run WHERE status = ? "
                + "ORDER BY id DESC LIMIT 1", (rs, i) -> mapRun(rs), status).stream().findFirst();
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

    private static Run mapRun(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Run(
                rs.getLong("id"),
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
                toLocalTime(rs.getTimestamp("finished_at")));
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

    private static String escapeLike(String raw) {
        return raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
