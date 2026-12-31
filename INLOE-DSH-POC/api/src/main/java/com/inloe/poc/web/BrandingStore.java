package com.inloe.poc.web;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 系统品牌文案读写；表固定单行 id=1，缺记录时回退默认文案。 */
@Repository
public class BrandingStore {

    public static final String DEFAULT_BRAND_NAME = "INLOE";
    public static final String DEFAULT_LOGO_TEXT = "IN";
    public static final String DEFAULT_BRAND_SUBTITLE = "招投标管理端";
    public static final String DEFAULT_LOGIN_TITLE = "登录管理端";
    public static final String DEFAULT_LOGIN_SUBTITLE = "AI 招投标数字员工平台 · 管理端";
    public static final String DEFAULT_DOCUMENT_TITLE = "INLOE 招投标管理端";

    private static final String COLUMNS =
            "brand_name, logo_text, brand_subtitle, login_title, login_subtitle, document_title,"
                    + " updated_by, updated_at";

    private final JdbcTemplate jdbc;

    public BrandingStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Branding(
            String brandName,
            String logoText,
            String brandSubtitle,
            String loginTitle,
            String loginSubtitle,
            String documentTitle,
            String updatedBy,
            LocalDateTime updatedAt) {
    }

    public static Branding defaults() {
        return new Branding(
                DEFAULT_BRAND_NAME,
                DEFAULT_LOGO_TEXT,
                DEFAULT_BRAND_SUBTITLE,
                DEFAULT_LOGIN_TITLE,
                DEFAULT_LOGIN_SUBTITLE,
                DEFAULT_DOCUMENT_TITLE,
                null,
                null);
    }

    public Branding get() {
        List<Branding> rows = jdbc.query(
                "SELECT " + COLUMNS + " FROM inloe_system_branding WHERE id = 1",
                (rs, rowNum) -> map(rs));
        return rows.isEmpty() ? defaults() : rows.get(0);
    }

    public Branding save(
            String brandName,
            String logoText,
            String brandSubtitle,
            String loginTitle,
            String loginSubtitle,
            String documentTitle,
            String updatedBy) {
        jdbc.update("""
                INSERT INTO inloe_system_branding
                  (id, brand_name, logo_text, brand_subtitle, login_title, login_subtitle, document_title, updated_by)
                VALUES (1, ?, ?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE
                  brand_name = VALUES(brand_name),
                  logo_text = VALUES(logo_text),
                  brand_subtitle = VALUES(brand_subtitle),
                  login_title = VALUES(login_title),
                  login_subtitle = VALUES(login_subtitle),
                  document_title = VALUES(document_title),
                  updated_by = VALUES(updated_by)
                """,
                brandName, logoText, brandSubtitle, loginTitle, loginSubtitle, documentTitle, updatedBy);
        return get();
    }

    private static Branding map(java.sql.ResultSet rs) throws java.sql.SQLException {
        Timestamp updatedAt = rs.getTimestamp("updated_at");
        return new Branding(
                rs.getString("brand_name"),
                rs.getString("logo_text"),
                rs.getString("brand_subtitle"),
                rs.getString("login_title"),
                rs.getString("login_subtitle"),
                rs.getString("document_title"),
                rs.getString("updated_by"),
                updatedAt == null ? null : updatedAt.toLocalDateTime());
    }
}
