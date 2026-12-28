package com.inloe.poc.app;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.auth.PilotUserPrincipal;
import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 对话式应用工坊：应用草稿、版本、访问策略、K8s 部署生命周期与绑定关系都收敛在这里。
 * 工具通道只传租户/用户/任务标识，不信任模型提供的身份字段。
 */
@Service
public class AppService {

    private static final Logger log = LoggerFactory.getLogger(AppService.class);
    private static final Pattern SLUG = Pattern.compile("^[a-z0-9][a-z0-9-]{2,40}$");
    private static final Pattern USER_ID = Pattern.compile("^[A-Za-z0-9_.@-]{1,64}$");
    private static final Pattern AGENT_PROFILE = Pattern.compile("^[a-z0-9][a-z0-9-]{2,63}$");
    private static final Set<String> ROLES = Set.of("ADMIN", "APPROVER", "ANALYST", "SUBMITTER");
    private static final Set<String> ACCESS_MODES = Set.of("PUBLIC", "AUTH");
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String SELECT = "SELECT id, tenant_id, owner_user_id, slug, name, description, status, "
            + "access_mode, access_roles, access_users, current_version, deployed_version, dsh_agent_profile, "
            + "dsh_session_id, dsh_task_id, manifest_json, last_error, created_at, updated_at FROM inloe_app_project ";

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final AppFileValidator fileValidator;
    private final AppTemplateGenerator templateGenerator;
    private final KubernetesAppDeployer deployer;

    public AppService(JdbcTemplate jdbc, ObjectMapper mapper, AppFileValidator fileValidator,
            AppTemplateGenerator templateGenerator, KubernetesAppDeployer deployer) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.fileValidator = fileValidator;
        this.templateGenerator = templateGenerator;
        this.deployer = deployer;
    }

    public record Actor(String tenantId, String userId, boolean admin, String taskId) {
        public static Actor of(PilotUserPrincipal user, String taskId) {
            return new Actor(user.tenantId(), user.userId(), "ADMIN".equals(user.role()), taskId);
        }

        public static Actor ofTool(com.inloe.poc.bid.tools.BidToolContext ctx) {
            return new Actor(ctx.tenantId(), ctx.userId(), false, ctx.taskId());
        }
    }

    public record AppProject(long id, String tenantId, String ownerUserId, String slug, String name,
            String description, String status, String accessMode, List<String> accessRoles,
            List<String> accessUsers, int currentVersion, Integer deployedVersion, String dshAgentProfile,
            String dshSessionId, String dshTaskId, String manifestJson, String lastError,
            Timestamp createdAt, Timestamp updatedAt) {
    }

    public record AppVersion(int versionNo, Map<String, String> files, String manifestJson, String note,
            int fileCount, int totalBytes, String createdBy, Timestamp createdAt) {
    }

    public record AppBinding(long id, long appId, String agentProfile, List<String> permissions,
            String createdBy, Timestamp createdAt) {
    }

    public record ProxyDecision(boolean allowed, int status, String code, String message, String targetHost,
            String accessMode, Long appId, String slug) {
        static ProxyDecision deny(int status, String code, String message) {
            return new ProxyDecision(false, status, code, message, null, null, null, null);
        }
    }

    // ---------- 查询 ----------

    public List<Map<String, Object>> listApps(Actor actor, String keyword, boolean ownerOnly) {
        String kw = keyword == null ? "" : keyword.trim();
        StringBuilder sql = new StringBuilder(SELECT).append("WHERE tenant_id = ? ");
        List<Object> args = new ArrayList<>();
        args.add(actor.tenantId());
        if (ownerOnly) {
            sql.append("AND owner_user_id = ? ");
            args.add(actor.userId());
        }
        if (!kw.isEmpty()) {
            sql.append("AND (name LIKE ? OR slug LIKE ? OR description LIKE ?) ");
            String like = "%" + kw + "%";
            args.add(like);
            args.add(like);
            args.add(like);
        }
        sql.append("ORDER BY updated_at DESC, id DESC LIMIT 200");
        List<AppProject> apps = jdbc.query(sql.toString(), this::mapProject, args.toArray());
        List<Map<String, Object>> result = new ArrayList<>(apps.size());
        for (AppProject app : apps) {
            result.add(toSummary(app, actor));
        }
        return result;
    }

    public AppProject findVisible(long appId, Actor actor) {
        AppProject app = findById(appId);
        if (app == null || !app.tenantId().equals(actor.tenantId())) {
            throw AppException.notFound(appId);
        }
        return app;
    }

    public AppProject findById(long appId) {
        List<AppProject> rows = jdbc.query(SELECT + "WHERE id = ?", this::mapProject, appId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public AppProject findBySlug(String slug) {
        List<AppProject> rows = jdbc.query(SELECT + "WHERE slug = ?", this::mapProject, slug);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public Map<String, Object> detail(long appId, Actor actor) {
        AppProject app = findVisible(appId, actor);
        return toDetail(app, actor);
    }

    public Map<String, Object> status(long appId, Actor actor, boolean ownerOnly) {
        AppProject app = findVisible(appId, actor);
        if (ownerOnly) {
            requireOwner(app, actor);
        }
        Map<String, Object> detail = toDetail(app, actor);
        if (app.currentVersion() > 0 && (actor.admin() || app.ownerUserId().equals(actor.userId()))) {
            detail.put("currentFiles", getVersion(app.id(), app.currentVersion()).files());
        }
        return detail;
    }

    // ---------- 草稿与版本 ----------

    public Map<String, Object> saveSpec(Actor actor, Long appId, String name, String description, String slug,
            String accessMode, List<String> accessRoles, List<String> accessUsers) {
        requireUser(actor);
        AppProject current = null;
        if (appId != null) {
            current = findVisible(appId, actor);
            requireOwner(current, actor);
        }
        String effectiveName = name == null || name.isBlank() ? (current == null ? null : current.name()) : name.trim();
        if (effectiveName == null || effectiveName.isBlank()) {
            throw AppException.badRequest("应用名称不能为空");
        }
        if (effectiveName.length() > 120) {
            throw AppException.badRequest("应用名称不能超过 120 个字符");
        }
        String effectiveDesc = description != null ? description.trim() : (current == null ? "" : current.description());
        if (effectiveDesc.length() > 1000) {
            throw AppException.badRequest("应用描述不能超过 1000 个字符");
        }
        String effectiveMode = accessMode != null && !accessMode.isBlank()
                ? normalizeAccessMode(accessMode)
                : (current == null ? "AUTH" : current.accessMode());
        List<String> effectiveRoles = accessRoles != null ? normalizeRoles(accessRoles)
                : (current == null ? List.of() : current.accessRoles());
        List<String> effectiveUsers = accessUsers != null ? normalizeUsers(accessUsers)
                : (current == null ? List.of() : current.accessUsers());

        if (current == null) {
            String effectiveSlug = slug == null || slug.isBlank() ? generateSlug(effectiveName) : validateSlug(slug);
            if (slugExists(effectiveSlug, null)) {
                if (slug != null && !slug.isBlank()) {
                    throw AppException.conflict("APP_SLUG_TAKEN", "应用访问标识已被占用：" + effectiveSlug);
                }
                effectiveSlug = generateSlug(effectiveName);
            }
            String taskId = blankToNull(actor.taskId());
            jdbc.update("INSERT INTO inloe_app_project (tenant_id, owner_user_id, slug, name, description, status, "
                            + "access_mode, access_roles, access_users, dsh_agent_profile, dsh_session_id, dsh_task_id) "
                            + "VALUES (?, ?, ?, ?, ?, 'DRAFT', ?, ?, ?, 'inloe-app-builder', ?, ?)",
                    actor.tenantId(), actor.userId(), effectiveSlug, effectiveName, effectiveDesc, effectiveMode,
                    joinCsv(effectiveRoles), joinCsv(effectiveUsers), taskId == null ? null : "sess_" + taskId, taskId);
            AppProject created = requireBySlug(effectiveSlug);
            audit(actor.tenantId(), created.id(), actor.userId(), "APP_CREATED",
                    details("name", effectiveName, "slug", effectiveSlug, "accessMode", effectiveMode));
            return toDetail(created, actor);
        }

        String effectiveSlug = current.slug();
        if (slug != null && !slug.isBlank() && !slug.trim().equals(current.slug())) {
            if (current.deployedVersion() != null) {
                throw AppException.badRequest("应用已部署，不能修改访问标识（slug）");
            }
            effectiveSlug = validateSlug(slug);
            if (slugExists(effectiveSlug, current.id())) {
                throw AppException.conflict("APP_SLUG_TAKEN", "应用访问标识已被占用：" + effectiveSlug);
            }
        }
        String taskId = blankToNull(actor.taskId());
        jdbc.update("UPDATE inloe_app_project SET name = ?, description = ?, slug = ?, access_mode = ?, "
                        + "access_roles = ?, access_users = ?, dsh_task_id = COALESCE(?, dsh_task_id), "
                        + "dsh_session_id = COALESCE(?, dsh_session_id) WHERE id = ?",
                effectiveName, effectiveDesc, effectiveSlug, effectiveMode, joinCsv(effectiveRoles),
                joinCsv(effectiveUsers), taskId, taskId == null ? null : "sess_" + taskId, current.id());
        AppProject updated = findById(current.id());
        audit(actor.tenantId(), current.id(), actor.userId(), "APP_SPEC_SAVED",
                details("name", effectiveName, "slug", effectiveSlug, "accessMode", effectiveMode));
        return toDetail(updated, actor);
    }

    public Map<String, Object> saveFiles(Actor actor, long appId, List<?> rawFiles, Object blueprint, String note) {
        requireUser(actor);
        AppProject app = findVisible(appId, actor);
        requireOwner(app, actor);
        boolean hasFiles = rawFiles != null && !rawFiles.isEmpty();
        boolean hasBlueprint = blueprint != null && (!(blueprint instanceof String text) || !text.isBlank());
        if (!hasFiles && !hasBlueprint) {
            throw AppException.badRequest("files 或 blueprint 至少提供一个");
        }
        AppFileValidator.FileSet validated;
        Object manifestBlueprint = null;
        if (!hasFiles) {
            AppTemplateGenerator.Generated generated =
                    templateGenerator.generate(app.name(), app.description(), blueprint);
            List<Map<String, String>> generatedFiles = new ArrayList<>();
            for (Map.Entry<String, String> entry : generated.files().entrySet()) {
                Map<String, String> file = new LinkedHashMap<>();
                file.put("path", entry.getKey());
                file.put("content", entry.getValue());
                generatedFiles.add(file);
            }
            validated = fileValidator.validate(generatedFiles);
            manifestBlueprint = generated.blueprint();
        } else {
            validated = fileValidator.validate(rawFiles);
        }
        int versionNo = app.currentVersion() + 1;
        Map<String, Object> manifest = buildManifest(app, versionNo, validated.files().size(),
                validated.totalBytes(), app.accessMode(), app.accessRoles(), app.accessUsers(), manifestBlueprint);
        Map<String, String> stored = new LinkedHashMap<>(validated.files());
        try {
            stored.put("inloe-app.json", mapper.writeValueAsString(manifest));
            String filesJson = mapper.writeValueAsString(stored);
            String manifestJson = mapper.writeValueAsString(manifest);
            String effectiveNote = note == null ? "" : (note.length() > 500 ? note.substring(0, 500) : note);
            jdbc.update("INSERT INTO inloe_app_version (app_id, version_no, files_json, manifest_json, note, "
                            + "file_count, total_bytes, created_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    appId, versionNo, filesJson, manifestJson, effectiveNote, stored.size(),
                    validated.totalBytes(), actor.userId());
            String taskId = blankToNull(actor.taskId());
            jdbc.update("UPDATE inloe_app_project SET current_version = ?, manifest_json = ?, "
                            + "dsh_task_id = COALESCE(?, dsh_task_id), dsh_session_id = COALESCE(?, dsh_session_id) "
                            + "WHERE id = ?",
                    versionNo, manifestJson, taskId, taskId == null ? null : "sess_" + taskId, appId);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw AppException.badRequest("应用文件序列化失败");
        }
        audit(actor.tenantId(), appId, actor.userId(), "APP_VERSION_SAVED",
                details("version", versionNo, "files", stored.size(), "bytes", validated.totalBytes()));
        return toDetail(findById(appId), actor);
    }

    public Map<String, Object> preview(Actor actor, long appId) {
        AppProject app = findVisible(appId, actor);
        if (app.currentVersion() <= 0) {
            throw AppException.badRequest("应用尚未生成文件版本，无法预览");
        }
        AppVersion version = getVersion(appId, app.currentVersion());
        String html = version.files().get("index.html");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("appId", app.id());
        result.put("slug", app.slug());
        result.put("name", app.name());
        result.put("version", version.versionNo());
        result.put("entryUrl", "/apps/" + app.slug() + "/");
        result.put("previewPath", "/api/apps/" + app.id() + "/preview");
        result.put("liveStatus", liveStatus(app).get("liveStatus"));
        result.put("deployed", app.deployedVersion() != null);
        result.put("accessMode", app.accessMode());
        result.put("htmlBytes", html == null ? 0 : html.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
        result.put("manifest", parseJson(app.manifestJson() == null ? version.manifestJson() : app.manifestJson()));
        result.put("note", "已生成可预览版本；部署需要用户审批，审批通过后可通过 entryUrl 访问。");
        return result;
    }

    public String previewHtml(long appId, Actor actor) {
        return previewFile(appId, actor, "index.html").content();
    }

    public record PreviewFile(String fileName, String contentType, String content) {
    }

    public PreviewFile previewFile(long appId, Actor actor, String fileName) {
        AppProject app = findVisible(appId, actor);
        if (app.currentVersion() <= 0) {
            throw AppException.badRequest("应用尚未生成文件版本，无法预览");
        }
        String name = fileName == null ? "index.html" : fileName.trim();
        if (name.isEmpty() || name.contains("/") || name.contains("\\") || name.contains("..")) {
            throw AppException.badRequest("预览文件路径非法");
        }
        AppVersion version = getVersion(appId, app.currentVersion());
        String content = version.files().get(name);
        if (content == null) {
            throw AppException.notFound(appId);
        }
        String type = switch (name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT)) {
            case "html" -> "text/html; charset=UTF-8";
            case "css" -> "text/css; charset=UTF-8";
            case "js", "mjs" -> "text/javascript; charset=UTF-8";
            case "json" -> "application/json; charset=UTF-8";
            case "svg" -> "image/svg+xml";
            case "png" -> "image/png";
            case "jpg", "jpeg" -> "image/jpeg";
            case "ico" -> "image/x-icon";
            case "txt" -> "text/plain; charset=UTF-8";
            default -> "text/plain; charset=UTF-8";
        };
        return new PreviewFile(name, type, content);
    }

    // ---------- 部署生命周期 ----------

    public Map<String, Object> deploy(Actor actor, long appId, Integer versionNo, String accessMode,
            List<String> accessRoles, List<String> accessUsers) {
        requireUser(actor);
        AppProject app = findVisible(appId, actor);
        requireOwner(app, actor);
        int targetVersion = versionNo != null ? versionNo : app.currentVersion();
        if (targetVersion <= 0) {
            throw AppException.badRequest("应用尚未生成文件版本，无法部署");
        }
        AppVersion version = getVersion(appId, targetVersion);
        String effectiveMode = accessMode == null || accessMode.isBlank()
                ? app.accessMode() : normalizeAccessMode(accessMode);
        List<String> effectiveRoles = accessRoles != null ? normalizeRoles(accessRoles) : app.accessRoles();
        List<String> effectiveUsers = accessUsers != null ? normalizeUsers(accessUsers) : app.accessUsers();
        String taskId = blankToNull(actor.taskId());
        Map<String, Object> manifest = buildManifest(app, targetVersion, version.fileCount(), version.totalBytes(),
                effectiveMode, effectiveRoles, effectiveUsers, blueprintFrom(version.manifestJson()));
        String manifestJson = writeJson(manifest);
        Map<String, String> files = new LinkedHashMap<>(version.files());
        files.put("inloe-app.json", manifestJson);
        try {
            deployer.deploy(app.slug(), app.name(), targetVersion, files);
            jdbc.update("UPDATE inloe_app_project SET status = 'RUNNING', deployed_version = ?, manifest_json = ?, "
                            + "access_mode = ?, access_roles = ?, access_users = ?, last_error = NULL, "
                            + "dsh_task_id = COALESCE(?, dsh_task_id), "
                            + "dsh_session_id = COALESCE(?, dsh_session_id) WHERE id = ?",
                    targetVersion, manifestJson, effectiveMode, joinCsv(effectiveRoles),
                    joinCsv(effectiveUsers), taskId, taskId == null ? null : "sess_" + taskId, appId);
        } catch (RuntimeException e) {
            String message = e.getMessage() == null ? "部署失败" : e.getMessage();
            if (message.length() > 900) {
                message = message.substring(0, 900);
            }
            jdbc.update("UPDATE inloe_app_project SET status = 'FAILED', last_error = ? WHERE id = ?", message, appId);
            audit(actor.tenantId(), appId, actor.userId(), "APP_DEPLOY_FAILED",
                    details("version", targetVersion, "error", message));
            if (e instanceof AppException appException) {
                throw appException;
            }
            throw AppException.deployFailed(message);
        }
        audit(actor.tenantId(), appId, actor.userId(), "APP_DEPLOYED",
                details("version", targetVersion, "accessMode", effectiveMode, "slug", app.slug()));
        return toDetail(findById(appId), actor);
    }

    public Map<String, Object> rollback(Actor actor, long appId, int versionNo) {
        requireUser(actor);
        AppProject app = findVisible(appId, actor);
        requireOwner(app, actor);
        if (app.deployedVersion() == null) {
            throw AppException.badRequest("应用尚未部署，无法回滚");
        }
        AppVersion version = getVersion(appId, versionNo);
        Map<String, Object> manifest = buildManifest(app, versionNo, version.fileCount(), version.totalBytes(),
                app.accessMode(), app.accessRoles(), app.accessUsers(), blueprintFrom(version.manifestJson()));
        String manifestJson = writeJson(manifest);
        Map<String, String> files = new LinkedHashMap<>(version.files());
        files.put("inloe-app.json", manifestJson);
        try {
            deployer.rollback(app.slug(), app.name(), versionNo);
            deployer.deploy(app.slug(), app.name(), versionNo, files);
        } catch (RuntimeException e) {
            audit(actor.tenantId(), appId, actor.userId(), "APP_ROLLBACK_FAILED",
                    details("version", versionNo, "error", e.getMessage()));
            if (e instanceof AppException appException) {
                throw appException;
            }
            throw AppException.deployFailed(e.getMessage());
        }
        jdbc.update("UPDATE inloe_app_project SET deployed_version = ?, manifest_json = ?, status = 'RUNNING', "
                + "last_error = NULL WHERE id = ?", versionNo, manifestJson, appId);
        audit(actor.tenantId(), appId, actor.userId(), "APP_ROLLED_BACK", details("version", versionNo, "slug", app.slug()));
        return toDetail(findById(appId), actor);
    }

    public Map<String, Object> setAccess(Actor actor, long appId, String accessMode, List<String> accessRoles,
            List<String> accessUsers) {
        requireUser(actor);
        AppProject app = findVisible(appId, actor);
        requireOwner(app, actor);
        String effectiveMode = accessMode == null || accessMode.isBlank()
                ? app.accessMode() : normalizeAccessMode(accessMode);
        List<String> effectiveRoles = accessRoles != null ? normalizeRoles(accessRoles) : app.accessRoles();
        List<String> effectiveUsers = accessUsers != null ? normalizeUsers(accessUsers) : app.accessUsers();
        int manifestVersion = app.deployedVersion() != null ? app.deployedVersion() : app.currentVersion();
        String manifestJson = null;
        if (manifestVersion > 0) {
            AppVersion version = getVersion(appId, manifestVersion);
            manifestJson = writeJson(buildManifest(app, manifestVersion, version.fileCount(), version.totalBytes(),
                    effectiveMode, effectiveRoles, effectiveUsers, blueprintFrom(version.manifestJson())));
            if (app.deployedVersion() != null) {
                Map<String, String> files = new LinkedHashMap<>(version.files());
                files.put("inloe-app.json", manifestJson);
                try {
                    deployer.deploy(app.slug(), app.name(), manifestVersion, files);
                } catch (RuntimeException e) {
                    throw AppException.deployFailed("更新应用访问策略运行时失败：" + e.getMessage());
                }
            }
        }
        jdbc.update("UPDATE inloe_app_project SET access_mode = ?, access_roles = ?, access_users = ?, "
                        + "manifest_json = COALESCE(?, manifest_json) WHERE id = ?",
                effectiveMode, joinCsv(effectiveRoles), joinCsv(effectiveUsers), manifestJson, appId);
        audit(actor.tenantId(), appId, actor.userId(), "APP_ACCESS_CHANGED",
                details("accessMode", effectiveMode, "roles", joinCsv(effectiveRoles), "users", joinCsv(effectiveUsers)));
        return toDetail(findById(appId), actor);
    }

    public Map<String, Object> stop(Actor actor, long appId) {
        requireUser(actor);
        AppProject app = findVisible(appId, actor);
        requireOwner(app, actor);
        if (app.deployedVersion() == null) {
            throw AppException.badRequest("应用尚未部署，无法停止");
        }
        deployer.scale(app.slug(), 0);
        jdbc.update("UPDATE inloe_app_project SET status = 'STOPPED', last_error = NULL WHERE id = ?", appId);
        audit(actor.tenantId(), appId, actor.userId(), "APP_STOPPED", details("slug", app.slug(), "version", app.deployedVersion()));
        return toDetail(findById(appId), actor);
    }

    public Map<String, Object> restart(Actor actor, long appId) {
        requireUser(actor);
        AppProject app = findVisible(appId, actor);
        requireOwner(app, actor);
        if (app.deployedVersion() == null) {
            throw AppException.badRequest("应用尚未部署，无法启动");
        }
        deployer.scale(app.slug(), 1);
        jdbc.update("UPDATE inloe_app_project SET status = 'RUNNING', last_error = NULL WHERE id = ?", appId);
        audit(actor.tenantId(), appId, actor.userId(), "APP_RESTARTED", details("slug", app.slug(), "version", app.deployedVersion()));
        return toDetail(findById(appId), actor);
    }

    public Map<String, Object> delete(Actor actor, long appId) {
        requireUser(actor);
        AppProject app = findVisible(appId, actor);
        requireOwner(app, actor);
        try {
            deployer.delete(app.slug());
        } catch (RuntimeException e) {
            audit(actor.tenantId(), appId, actor.userId(), "APP_DELETE_FAILED",
                    details("slug", app.slug(), "error", e.getMessage()));
            if (e instanceof AppException appException) {
                throw appException;
            }
            throw AppException.deployFailed("删除应用运行时失败：" + e.getMessage());
        }
        jdbc.update("DELETE FROM inloe_app_version WHERE app_id = ?", appId);
        jdbc.update("DELETE FROM inloe_app_binding WHERE app_id = ?", appId);
        jdbc.update("DELETE FROM inloe_app_project WHERE id = ?", appId);
        audit(actor.tenantId(), appId, actor.userId(), "APP_DELETED", details("name", app.name(), "slug", app.slug()));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("deleted", true);
        result.put("appId", appId);
        result.put("slug", app.slug());
        return result;
    }

    public List<Map<String, Object>> logs(long appId, Actor actor, int tailLines) {
        AppProject app = findVisible(appId, actor);
        requireOwner(app, actor);
        String logs = deployer.logs(app.slug(), tailLines);
        List<Map<String, Object>> lines = new ArrayList<>();
        for (String line : logs.split("\\r?\\n")) {
            if (!line.isBlank()) {
                lines.add(Map.of("line", line));
            }
        }
        return lines;
    }

    // ---------- 数字员工绑定 ----------

    public List<AppBinding> bindings(long appId) {
        return jdbc.query("SELECT id, app_id, agent_profile, permissions_json, created_by, created_at "
                        + "FROM inloe_app_binding WHERE app_id = ? ORDER BY id",
                (rs, rowNum) -> new AppBinding(rs.getLong("id"), rs.getLong("app_id"),
                        rs.getString("agent_profile"), parseStringList(rs.getString("permissions_json")),
                        rs.getString("created_by"), rs.getTimestamp("created_at")), appId);
    }

    public Map<String, Object> setBindings(Actor actor, long appId, List<String> agentProfiles) {
        requireUser(actor);
        AppProject app = findVisible(appId, actor);
        requireOwner(app, actor);
        Set<String> unique = new LinkedHashSet<>();
        for (String raw : agentProfiles == null ? List.<String>of() : agentProfiles) {
            String profile = raw == null ? "" : raw.trim();
            if (!AGENT_PROFILE.matcher(profile).matches()) {
                throw AppException.badRequest("数字员工标识非法：" + raw);
            }
            unique.add(profile);
        }
        jdbc.update("DELETE FROM inloe_app_binding WHERE app_id = ?", appId);
        for (String profile : unique) {
            jdbc.update("INSERT INTO inloe_app_binding (app_id, tenant_id, agent_profile, permissions_json, created_by) "
                    + "VALUES (?, ?, ?, ?, ?)", appId, actor.tenantId(), profile, "[\"read\",\"launch\"]", actor.userId());
        }
        audit(actor.tenantId(), appId, actor.userId(), "APP_BINDINGS_CHANGED", details("agents", joinCsv(unique), "slug", app.slug()));
        return toDetail(app, actor);
    }

    // ---------- 运行时访问判定 ----------

    public ProxyDecision proxyTarget(String slug, PilotUserPrincipal user) {
        if (slug == null || !SLUG.matcher(slug).matches()) {
            return ProxyDecision.deny(404, "APP_NOT_FOUND", "应用不存在");
        }
        AppProject app = findBySlug(slug);
        if (app == null || app.deployedVersion() == null) {
            return ProxyDecision.deny(404, "APP_NOT_FOUND", "应用不存在或尚未部署");
        }
        if ("STOPPED".equals(app.status())) {
            return ProxyDecision.deny(503, "APP_STOPPED", "应用已停止访问");
        }
        if ("PUBLIC".equals(app.accessMode())) {
            return new ProxyDecision(true, 200, null, null, deployer.serviceHost(slug), app.accessMode(), app.id(), slug);
        }
        if (user == null) {
            return ProxyDecision.deny(401, "AUTH_REQUIRED", "该应用需要登录后访问");
        }
        if (!app.tenantId().equals(user.tenantId())) {
            return ProxyDecision.deny(403, "APP_FORBIDDEN", "无权访问该应用");
        }
        if (!app.accessRoles().isEmpty() && !app.accessRoles().contains(user.role())) {
            return ProxyDecision.deny(403, "APP_FORBIDDEN", "当前角色无权访问该应用");
        }
        if (!app.accessUsers().isEmpty() && !app.accessUsers().contains(user.userId())) {
            return ProxyDecision.deny(403, "APP_FORBIDDEN", "当前账号不在应用授权名单内");
        }
        return new ProxyDecision(true, 200, null, null, deployer.serviceHost(slug), app.accessMode(), app.id(), slug);
    }

    // ---------- 内部辅助 ----------

    public AppVersion getVersion(long appId, int versionNo) {
        List<AppVersion> rows = jdbc.query("SELECT version_no, files_json, manifest_json, note, file_count, "
                        + "total_bytes, created_by, created_at FROM inloe_app_version WHERE app_id = ? AND version_no = ?",
                (rs, rowNum) -> new AppVersion(rs.getInt("version_no"),
                        parseFiles(rs.getString("files_json")), rs.getString("manifest_json"),
                        rs.getString("note"), rs.getInt("file_count"), rs.getInt("total_bytes"),
                        rs.getString("created_by"), rs.getTimestamp("created_at")), appId, versionNo);
        if (rows.isEmpty()) {
            throw new AppException(404, "APP_VERSION_NOT_FOUND", "应用版本不存在：" + versionNo);
        }
        return rows.get(0);
    }

    private Map<String, Object> liveStatus(AppProject app) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (app.deployedVersion() == null) {
            result.put("liveStatus", app.status());
            result.put("runtime", null);
            return result;
        }
        KubernetesAppDeployer.DeploymentStatus status = deployer.status(app.slug());
        String live;
        if (!status.exists()) {
            live = "MISSING";
        } else if (status.replicas() == 0) {
            live = "STOPPED";
        } else if (status.availableReplicas() > 0) {
            live = "RUNNING";
        } else {
            live = "DEPLOYING";
        }
        Map<String, Object> runtime = new LinkedHashMap<>();
        runtime.put("exists", status.exists());
        runtime.put("replicas", status.replicas());
        runtime.put("readyReplicas", status.readyReplicas());
        runtime.put("availableReplicas", status.availableReplicas());
        result.put("liveStatus", live);
        result.put("runtime", runtime);
        return result;
    }

    private Map<String, Object> toSummary(AppProject app, Actor actor) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", app.id());
        item.put("slug", app.slug());
        item.put("name", app.name());
        item.put("description", app.description());
        item.put("status", app.status());
        item.put("accessMode", app.accessMode());
        item.put("accessRoles", app.accessRoles());
        item.put("accessUsers", app.accessUsers());
        item.put("currentVersion", app.currentVersion());
        item.put("deployedVersion", app.deployedVersion());
        item.put("url", "/apps/" + app.slug() + "/");
        item.put("ownerUserId", app.ownerUserId());
        item.put("canManage", app.ownerUserId().equals(actor.userId()) || actor.admin());
        item.put("createdAt", iso(app.createdAt()));
        item.put("updatedAt", iso(app.updatedAt()));
        return item;
    }

    private Map<String, Object> toDetail(AppProject app, Actor actor) {
        Map<String, Object> detail = toSummary(app, actor);
        detail.put("dshAgentProfile", app.dshAgentProfile());
        detail.put("dshSessionId", app.dshSessionId());
        detail.put("dshTaskId", app.dshTaskId());
        detail.put("lastError", app.lastError());
        detail.put("manifest", parseJson(app.manifestJson()));
        detail.putAll(liveStatus(app));
        List<Map<String, Object>> versions = new ArrayList<>();
        jdbc.query("SELECT version_no, files_json, note, file_count, total_bytes, created_by, created_at "
                        + "FROM inloe_app_version WHERE app_id = ? ORDER BY version_no DESC", rs -> {
                            Map<String, Object> v = new LinkedHashMap<>();
                            v.put("version", rs.getInt("version_no"));
                            v.put("files", new ArrayList<>(parseFiles(rs.getString("files_json")).keySet()));
                            v.put("note", rs.getString("note"));
                            v.put("fileCount", rs.getInt("file_count"));
                            v.put("totalBytes", rs.getInt("total_bytes"));
                            v.put("createdBy", rs.getString("created_by"));
                            v.put("createdAt", iso(rs.getTimestamp("created_at")));
                            v.put("deployed", app.deployedVersion() != null && rs.getInt("version_no") == app.deployedVersion());
                            versions.add(v);
                        }, app.id());
        detail.put("versions", versions);
        List<Map<String, Object>> bindingViews = new ArrayList<>();
        for (AppBinding binding : bindings(app.id())) {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("agentProfile", binding.agentProfile());
            view.put("permissions", binding.permissions());
            view.put("createdBy", binding.createdBy());
            view.put("createdAt", iso(binding.createdAt()));
            bindingViews.add(view);
        }
        detail.put("bindings", bindingViews);
        return detail;
    }

    private Map<String, Object> buildManifest(AppProject app, int versionNo, int fileCount, int totalBytes) {
        return buildManifest(app, versionNo, fileCount, totalBytes, app.accessMode(), app.accessRoles(),
                app.accessUsers(), blueprintFrom(app.manifestJson()));
    }

    private Map<String, Object> buildManifest(AppProject app, int versionNo, int fileCount, int totalBytes,
            String accessMode, List<String> accessRoles, List<String> accessUsers) {
        return buildManifest(app, versionNo, fileCount, totalBytes, accessMode, accessRoles, accessUsers,
                blueprintFrom(app.manifestJson()));
    }

    private Map<String, Object> buildManifest(AppProject app, int versionNo, int fileCount, int totalBytes,
            String accessMode, List<String> accessRoles, List<String> accessUsers, Object blueprint) {
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("schemaVersion", "inloe-app/v1");
        manifest.put("name", app.name());
        manifest.put("slug", app.slug());
        manifest.put("url", "/apps/" + app.slug() + "/");
        manifest.put("version", versionNo);
        manifest.put("entry", "index.html");
        manifest.put("accessMode", accessMode);
        manifest.put("accessRoles", accessRoles);
        manifest.put("accessUsers", accessUsers);
        manifest.put("fileCount", fileCount + 1);
        manifest.put("totalBytes", totalBytes);
        manifest.put("capabilities", List.of("static-frontend", "localStorage", "json-export"));
        manifest.put("agentProfile", "inloe-app-builder");
        manifest.put("taskId", blankToNull(app.dshTaskId()));
        if (blueprint != null) manifest.put("blueprint", blueprint);
        manifest.put("generatedAt", Instant.now().toString());
        return manifest;
    }

    private Object blueprintFrom(String manifestJson) {
        Object manifest = parseJson(manifestJson);
        if (manifest instanceof Map<?, ?> map) {
            return map.get("blueprint");
        }
        return null;
    }

    private String writeJson(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw AppException.badRequest("应用清单序列化失败");
        }
    }

    private void requireUser(Actor actor) {
        if (actor == null || actor.tenantId() == null || actor.tenantId().isBlank()
                || actor.userId() == null || actor.userId().isBlank()) {
            throw AppException.forbidden("缺少可信用户身份，无法操作应用");
        }
    }

    private void requireOwner(AppProject app, Actor actor) {
        if (actor.admin() || app.ownerUserId().equals(actor.userId())) {
            return;
        }
        throw AppException.forbidden("只有应用创建人或管理员可以执行该操作");
    }

    private String normalizeAccessMode(String raw) {
        String mode = raw.trim().toUpperCase(Locale.ROOT);
        if (!ACCESS_MODES.contains(mode)) {
            throw AppException.badRequest("访问方式只能是 PUBLIC（免登录公开访问）或 AUTH（授权登录访问）");
        }
        return mode;
    }

    private List<String> normalizeRoles(List<String> raw) {
        Set<String> roles = new LinkedHashSet<>();
        for (String entry : raw == null ? List.<String>of() : raw) {
            String role = entry == null ? "" : entry.trim().toUpperCase(Locale.ROOT);
            if (!role.isEmpty()) {
                if (!ROLES.contains(role)) {
                    throw AppException.badRequest("访问角色仅支持 ADMIN、APPROVER、ANALYST、SUBMITTER：" + entry);
                }
                roles.add(role);
            }
        }
        return new ArrayList<>(roles);
    }

    private List<String> normalizeUsers(List<String> raw) {
        Set<String> users = new LinkedHashSet<>();
        for (String entry : raw == null ? List.<String>of() : raw) {
            String userId = entry == null ? "" : entry.trim();
            if (!userId.isEmpty()) {
                if (!USER_ID.matcher(userId).matches()) {
                    throw AppException.badRequest("授权用户标识非法：" + entry);
                }
                users.add(userId);
            }
        }
        if (users.size() > 100) {
            throw AppException.badRequest("授权用户不能超过 100 个");
        }
        return new ArrayList<>(users);
    }

    private String validateSlug(String raw) {
        String slug = raw.trim().toLowerCase(Locale.ROOT);
        if (!SLUG.matcher(slug).matches()) {
            throw AppException.badRequest("访问标识 slug 需为 3-41 位小写字母、数字或连字符，且以字母或数字开头");
        }
        return slug;
    }

    private String generateSlug(String name) {
        String base = name == null ? "" : name.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (base.length() > 24) {
            base = base.substring(0, 24).replaceAll("-+$", "");
        }
        if (base.length() < 3) {
            base = "app";
        }
        String candidate = base;
        for (int i = 0; i < 8 && slugExists(candidate, null); i++) {
            candidate = base + "-" + randomSuffix();
        }
        return candidate;
    }

    private static String randomSuffix() {
        return Integer.toString(0x1000 + RANDOM.nextInt(0xefff), 36);
    }

    private boolean slugExists(String slug, Long excludeId) {
        Integer count = excludeId == null
                ? jdbc.queryForObject("SELECT COUNT(*) FROM inloe_app_project WHERE slug = ?", Integer.class, slug)
                : jdbc.queryForObject("SELECT COUNT(*) FROM inloe_app_project WHERE slug = ? AND id <> ?",
                        Integer.class, slug, excludeId);
        return count != null && count > 0;
    }

    private AppProject requireBySlug(String slug) {
        AppProject app = findBySlug(slug);
        if (app == null) {
            throw new AppException(500, "APP_PERSIST_FAILED", "应用创建后未能读取，请重试");
        }
        return app;
    }

    private AppProject mapProject(ResultSet rs, int rowNum) throws SQLException {
        Object deployed = rs.getObject("deployed_version");
        return new AppProject(
                rs.getLong("id"), rs.getString("tenant_id"), rs.getString("owner_user_id"),
                rs.getString("slug"), rs.getString("name"), rs.getString("description"),
                rs.getString("status"), rs.getString("access_mode"),
                parseCsv(rs.getString("access_roles")), parseCsv(rs.getString("access_users")),
                rs.getInt("current_version"), deployed == null ? null : ((Number) deployed).intValue(),
                rs.getString("dsh_agent_profile"), rs.getString("dsh_session_id"), rs.getString("dsh_task_id"),
                rs.getString("manifest_json"), rs.getString("last_error"),
                rs.getTimestamp("created_at"), rs.getTimestamp("updated_at"));
    }

    private Map<String, String> parseFiles(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return mapper.readValue(json, new TypeReference<LinkedHashMap<String, String>>() {
            });
        } catch (Exception e) {
            log.warn("应用版本文件 JSON 解析失败：{}", e.getMessage());
            return new LinkedHashMap<>();
        }
    }

    private List<String> parseStringList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return mapper.readValue(json, new TypeReference<List<String>>() {
            });
        } catch (Exception e) {
            return List.of();
        }
    }

    private Object parseJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return mapper.readValue(json, new TypeReference<Map<String, Object>>() {
            });
        } catch (Exception e) {
            return null;
        }
    }

    private static List<String> parseCsv(String csv) {
        if (csv == null || csv.isBlank()) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (String part : csv.split(",")) {
            if (!part.isBlank()) {
                result.add(part.trim());
            }
        }
        return result;
    }

    private static String joinCsv(Iterable<String> values) {
        StringBuilder sb = new StringBuilder();
        for (String value : values) {
            if (value == null || value.isBlank()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(value.trim());
        }
        return sb.toString();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String iso(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant().toString();
    }

    private static Map<String, Object> details(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            map.put(String.valueOf(pairs[i]), pairs[i + 1] == null ? "" : String.valueOf(pairs[i + 1]));
        }
        return map;
    }

    private void audit(String tenantId, Long appId, String userId, String action, Map<String, Object> detail) {
        try {
            jdbc.update("INSERT INTO inloe_app_audit (tenant_id, app_id, user_id, action, detail_json) VALUES (?, ?, ?, ?, ?)",
                    tenantId, appId, userId == null ? "system" : userId, action, mapper.writeValueAsString(detail));
        } catch (Exception e) {
            log.warn("应用工坊审计写入失败 action={} error={}", action, e.getMessage());
        }
    }
}
