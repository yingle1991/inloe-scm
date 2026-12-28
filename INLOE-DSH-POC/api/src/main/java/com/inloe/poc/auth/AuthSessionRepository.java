package com.inloe.poc.auth;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** API 令牌会话：只保存令牌 SHA-256 摘要，明文令牌仅在登录响应返回一次。 */
@Repository
public class AuthSessionRepository {

    private final JdbcTemplate jdbc;

    public AuthSessionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(
            String sessionId,
            String tokenHash,
            String userId,
            String tenantId,
            String username,
            String role,
            String app,
            Instant expiresAt) {
        jdbc.update(
                """
                INSERT INTO sys_auth_session
                  (session_id, token_hash, user_id, tenant_id, username, role, app, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """,
                sessionId,
                tokenHash,
                userId,
                tenantId,
                username,
                role,
                app,
                Timestamp.from(expiresAt));
    }

    public record SessionRow(
            String sessionId,
            String userId,
            String tenantId,
            String username,
            String app,
            Instant expiresAt) {
    }

    /** 有效会话：未吊销且未过期；过期判断与签发使用同一 JVM 时钟。 */
    public Optional<SessionRow> findActive(String tokenHash, Instant now) {
        return jdbc.query(
                """
                SELECT session_id, user_id, tenant_id, username, app, expires_at
                FROM sys_auth_session
                WHERE token_hash = ? AND revoked_at IS NULL AND expires_at > ?
                """,
                (rs, rowNum) -> new SessionRow(
                        rs.getString("session_id"),
                        rs.getString("user_id"),
                        rs.getString("tenant_id"),
                        rs.getString("username"),
                        rs.getString("app"),
                        rs.getTimestamp("expires_at").toInstant()),
                tokenHash,
                Timestamp.from(now)).stream().findFirst();
    }

    public void touch(String sessionId, Instant now) {
        jdbc.update(
                "UPDATE sys_auth_session SET last_used_at = ? WHERE session_id = ?",
                Timestamp.from(now),
                sessionId);
    }

    /** 吊销仍有效的会话；返回 false 表示令牌未知、已过期或已吊销。 */
    public boolean revoke(String tokenHash, Instant now) {
        return jdbc.update(
                """
                UPDATE sys_auth_session
                SET revoked_at = ?
                WHERE token_hash = ? AND revoked_at IS NULL AND expires_at > ?
                """,
                Timestamp.from(now),
                tokenHash,
                Timestamp.from(now)) > 0;
    }
}
