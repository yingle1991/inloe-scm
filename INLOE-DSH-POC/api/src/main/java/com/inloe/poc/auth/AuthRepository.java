package com.inloe.poc.auth;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 试点账号的持久化。登录失败计数与锁定只在这里改，避免多处并发写覆盖。
 */
@Repository
public class AuthRepository {

    private final JdbcTemplate jdbc;

    public AuthRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<PilotUserPrincipal> findByUsername(String username) {
        List<PilotUserPrincipal> users = jdbc.query(
                """
                SELECT u.user_id, u.username, u.password_hash, u.display_name, u.tenant_id, u.project_id,
                       u.org_id, o.name AS org_name, u.role, u.status, u.locked_until, u.supplier_subject
                FROM sys_user u
                LEFT JOIN sys_org o ON o.org_id = u.org_id
                WHERE u.username = ?
                """,
                (rs, rowNum) -> mapUser(rs),
                username);
        return users.stream().findFirst();
    }

    public Optional<PilotUserPrincipal> findById(String tenantId, String userId) {
        List<PilotUserPrincipal> users = jdbc.query(
                """
                SELECT u.user_id, u.username, u.password_hash, u.display_name, u.tenant_id, u.project_id,
                       u.org_id, o.name AS org_name, u.role, u.status, u.locked_until, u.supplier_subject
                FROM sys_user u
                LEFT JOIN sys_org o ON o.org_id = u.org_id
                WHERE u.tenant_id = ? AND u.user_id = ?
                """,
                (rs, rowNum) -> mapUser(rs),
                tenantId, userId);
        return users.stream().findFirst();
    }

    public boolean recordFailure(String username, int maxFailedAttempts, int lockMinutes) {
        Timestamp lockedUntil = Timestamp.from(Instant.now().plus(lockMinutes, ChronoUnit.MINUTES));
        jdbc.update(
                """
                UPDATE sys_user
                SET failed_attempts = failed_attempts + 1,
                    locked_until = CASE WHEN failed_attempts + 1 >= ? THEN ? ELSE locked_until END
                WHERE username = ?
                """,
                maxFailedAttempts,
                lockedUntil,
                username);
        return jdbc.query(
                        "SELECT locked_until IS NOT NULL AND locked_until > CURRENT_TIMESTAMP(3) FROM sys_user WHERE username = ?",
                        (rs, rowNum) -> rs.getBoolean(1),
                        username)
                .stream()
                .findFirst()
                .orElse(false);
    }

    public void recordSuccess(String username) {
        jdbc.update(
                """
                UPDATE sys_user
                SET failed_attempts = 0,
                    locked_until = NULL,
                    last_login_at = CURRENT_TIMESTAMP(3)
                WHERE username = ?
                """,
                username);
    }

    public void upsertAccount(
            String userId,
            String username,
            String passwordHash,
            String displayName,
            String tenantId,
            String projectId,
            String role) {
        upsertAccount(userId, username, passwordHash, displayName, tenantId, projectId, role, null);
    }

    public void upsertAccount(
            String userId,
            String username,
            String passwordHash,
            String displayName,
            String tenantId,
            String projectId,
            String role,
            String orgId) {
        jdbc.update(
                """
                INSERT INTO sys_user
                  (user_id, username, password_hash, display_name, tenant_id, project_id, org_id, role, status)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE')
                ON DUPLICATE KEY UPDATE
                  password_hash = VALUES(password_hash),
                  display_name = VALUES(display_name),
                  tenant_id = VALUES(tenant_id),
                  project_id = COALESCE(VALUES(project_id), project_id),
                  org_id = COALESCE(VALUES(org_id), org_id),
                  role = VALUES(role),
                  status = 'ACTIVE'
                """,
                userId,
                username,
                passwordHash,
                displayName,
                tenantId,
                projectId,
                orgId,
                role);
    }

    public record UserRow(
            String userId,
            String username,
            String displayName,
            String projectId,
            String orgId,
            String role,
            String status,
            Instant lastLoginAt,
            Instant lockedUntil) {
    }

    public List<UserRow> listUsers(String tenantId) {
        return jdbc.query(
                """
                SELECT user_id, username, display_name, project_id, org_id, role, status,
                       last_login_at, locked_until
                FROM sys_user WHERE tenant_id = ? ORDER BY username ASC
                """,
                (rs, rowNum) -> {
                    Timestamp login = rs.getTimestamp("last_login_at");
                    Timestamp locked = rs.getTimestamp("locked_until");
                    return new UserRow(
                            rs.getString("user_id"),
                            rs.getString("username"),
                            rs.getString("display_name"),
                            rs.getString("project_id"),
                            rs.getString("org_id"),
                            rs.getString("role"),
                            rs.getString("status"),
                            login == null ? null : login.toInstant(),
                            locked == null ? null : locked.toInstant());
                },
                tenantId);
    }

    public void insertUser(String userId, String username, String passwordHash, String displayName,
            String tenantId, String orgId, String role) {
        jdbc.update(
                """
                INSERT INTO sys_user
                  (user_id, username, password_hash, display_name, tenant_id, org_id, role, status)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'ACTIVE')
                """,
                userId, username, passwordHash, displayName, tenantId, orgId, role);
    }

    public int updateUser(String tenantId, String userId, String displayName, String orgId,
            String role, String status) {
        return jdbc.update(
                "UPDATE sys_user SET display_name = ?, org_id = ?, role = ?, status = ?"
                        + " WHERE tenant_id = ? AND user_id = ?",
                displayName, orgId, role, status, tenantId, userId);
    }

    public int setProjectId(String tenantId, String userId, String projectId) {
        return jdbc.update(
                "UPDATE sys_user SET project_id = ? WHERE tenant_id = ? AND user_id = ?",
                projectId, tenantId, userId);
    }

    public int resetPassword(String tenantId, String userId, String passwordHash) {
        return jdbc.update(
                "UPDATE sys_user SET password_hash = ?, failed_attempts = 0, locked_until = NULL"
                        + " WHERE tenant_id = ? AND user_id = ?",
                passwordHash, tenantId, userId);
    }

    public boolean usernameExists(String username) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM sys_user WHERE username = ?", Long.class, username);
        return count != null && count > 0;
    }

    public Optional<String> orgOf(String tenantId, String userId) {
        return jdbc.query("SELECT org_id FROM sys_user WHERE tenant_id = ? AND user_id = ?",
                (rs, rowNum) -> rs.getString(1), tenantId, userId).stream().findFirst();
    }

    public void auditLogin(String username, String action, String detail) {
        String tenantId = jdbc.query(
                "SELECT tenant_id FROM sys_user WHERE username = ?",
                (rs, rowNum) -> rs.getString(1),
                username).stream().findFirst().orElse("unknown");
        jdbc.update(
                """
                INSERT INTO sys_audit_log
                  (audit_id, tenant_id, actor, actor_type, action, object, detail, at)
                VALUES (?, ?, ?, 'HUMAN', ?, 'AUTH', ?, CURRENT_TIMESTAMP(3))
                """,
                newId(),
                tenantId,
                username,
                action,
                detail);
    }

    private static PilotUserPrincipal mapUser(ResultSet rs) throws SQLException {
        Timestamp lockedUntil = rs.getTimestamp("locked_until");
        return new PilotUserPrincipal(
                rs.getString("user_id"),
                rs.getString("username"),
                rs.getString("password_hash"),
                rs.getString("display_name"),
                rs.getString("tenant_id"),
                rs.getString("project_id"),
                rs.getString("role"),
                "ACTIVE".equalsIgnoreCase(rs.getString("status")),
                lockedUntil == null ? null : lockedUntil.toInstant(),
                rs.getString("org_id"),
                rs.getString("org_name"),
                rs.getString("supplier_subject"));
    }

    private static String newId() {
        String hex = java.util.UUID.randomUUID().toString().replace("-", "");
        return "aud_" + hex.substring(0, 22);
    }
}
