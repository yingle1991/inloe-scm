package com.inloe.poc.issuer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.issuer.IssuerDtos.CheckpointView;
import com.inloe.poc.issuer.IssuerDtos.CreateReleaseRequest;
import com.inloe.poc.issuer.IssuerDtos.Page;
import com.inloe.poc.issuer.IssuerDtos.RuleReleaseView;
import com.inloe.poc.issuer.IssuerDtos.RuleView;
import com.inloe.poc.issuer.IssuerDtos.ToggleRuleRequest;
import com.inloe.poc.issuer.IssuerDtos.UpdateRuleRequest;
import com.inloe.poc.issuer.IssuerDtos.UpdateThresholdRequest;
import com.inloe.poc.issuer.rule.RuleReleaseService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 规则库服务（W3）：113 条规则查询/启停/阈值配置/版本发布与回滚。
 * 草稿改动不影响已发布快照；发布走 {@link RuleReleaseService} 冻结快照。
 */
@Service
public class IssuerRuleService {

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final RuleReleaseService releases;

    public IssuerRuleService(JdbcTemplate jdbc, ObjectMapper mapper, RuleReleaseService releases) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.releases = releases;
    }

    public Page<RuleView> listRules(PilotUserPrincipal user, String judgeType, String riskLevel,
            String keyword, Integer page, Integer size) {
        IssuerSupport.requireWorkbench(user);
        int p = IssuerSupport.page(page);
        int s = IssuerSupport.size(size);
        StringBuilder where = new StringBuilder(" WHERE tenant_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(user.tenantId());
        if (judgeType != null && !judgeType.isBlank()) {
            where.append(" AND judge_type = ?");
            args.add(judgeType.trim());
        }
        if (riskLevel != null && !riskLevel.isBlank()) {
            where.append(" AND risk_level = ?");
            args.add(riskLevel.trim());
        }
        if (keyword != null && !keyword.isBlank()) {
            where.append(" AND (rule_id LIKE ? OR name LIKE ? OR dimension LIKE ?)");
            String like = "%" + keyword.trim() + "%";
            args.add(like);
            args.add(like);
            args.add(like);
        }
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM issuer_rule" + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(s);
        pageArgs.add((p - 1) * s);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM issuer_rule" + where + " ORDER BY rule_id LIMIT ? OFFSET ?", pageArgs.toArray());
        List<RuleView> items = rows.stream().map(r -> toRuleView(user.tenantId(), r, false)).toList();
        return new Page<>(items, p, s, total == null ? 0 : total);
    }

    public RuleView getRule(PilotUserPrincipal user, String ruleId) {
        IssuerSupport.requireWorkbench(user);
        return toRuleView(user.tenantId(), ruleRow(user.tenantId(), ruleId), true);
    }

    @Transactional
    public RuleView updateRule(PilotUserPrincipal user, String ruleId, UpdateRuleRequest request) {
        IssuerSupport.requireRuleAdmin(user);
        ruleRow(user.tenantId(), ruleId);
        jdbc.update("""
                UPDATE issuer_rule SET
                  name = COALESCE(?, name),
                  risk_level = COALESCE(?, risk_level),
                  judge_type = COALESCE(?, judge_type),
                  suggestion_template = COALESCE(?, suggestion_template),
                  updated_by = ?
                WHERE tenant_id = ? AND rule_id = ?
                """,
                blankToNull(request.name()), blankToNull(request.riskLevel()),
                blankToNull(request.judgeType()), request.suggestionTemplate(),
                user.userId(), user.tenantId(), ruleId);
        return getRule(user, ruleId);
    }

    @Transactional
    public RuleView toggleRule(PilotUserPrincipal user, String ruleId, ToggleRuleRequest request) {
        IssuerSupport.requireRuleAdmin(user);
        if (request.reason() == null || request.reason().isBlank()) {
            throw IssuerApiException.reasonRequired("规则启停必须填写理由");
        }
        ruleRow(user.tenantId(), ruleId);
        jdbc.update("""
                UPDATE issuer_rule SET enabled = ?, toggle_reason = ?, updated_by = ?
                WHERE tenant_id = ? AND rule_id = ?
                """,
                request.enabled() ? 1 : 0, request.reason().trim(), user.userId(),
                user.tenantId(), ruleId);
        return getRule(user, ruleId);
    }

    @Transactional
    public RuleView updateThreshold(PilotUserPrincipal user, String checkpointId,
            UpdateThresholdRequest request) {
        IssuerSupport.requireRuleAdmin(user);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM issuer_rule_checkpoint WHERE tenant_id = ? AND checkpoint_id = ?",
                user.tenantId(), checkpointId);
        if (rows.isEmpty()) {
            throw IssuerApiException.notFound("判定点 " + checkpointId);
        }
        Map<String, Object> cp = rows.get(0);
        if ("legal".equals(IssuerSupport.str(cp.get("threshold_kind")))
                && (request.basis() == null || request.basis().isBlank())) {
            throw IssuerApiException.reasonRequired("法规红线阈值变更必须填写依据（basis）");
        }
        if (request.params() == null || request.params().isEmpty()) {
            throw IssuerApiException.validation("阈值参数 params 不能为空");
        }
        // 合并旧参数，避免把 desc/fields 等标注信息冲掉；新值覆盖同名键。
        Map<String, Object> merged = new java.util.LinkedHashMap<>(
                IssuerSupport.jsonMap(mapper, cp.get("params_json")));
        merged.putAll(request.params());
        if (request.basis() != null && !request.basis().isBlank()) {
            merged.put("basis", request.basis().trim());
        }
        if (request.reason() != null && !request.reason().isBlank()) {
            merged.put("changeReason", request.reason().trim());
        }
        jdbc.update("UPDATE issuer_rule_checkpoint SET params_json = ? WHERE tenant_id = ? AND checkpoint_id = ?",
                IssuerSupport.toJson(mapper, merged), user.tenantId(), checkpointId);
        return getRule(user, IssuerSupport.str(cp.get("rule_id")));
    }

    @Transactional
    public RuleReleaseView createRelease(PilotUserPrincipal user, CreateReleaseRequest request) {
        IssuerSupport.requireRuleAdmin(user);
        Long dup = jdbc.queryForObject(
                "SELECT COUNT(*) FROM issuer_rule_release WHERE tenant_id = ? AND version_no = ?",
                Long.class, user.tenantId(), request.versionNo().trim());
        if (dup != null && dup > 0) {
            throw IssuerApiException.conflict("规则库版本 " + request.versionNo() + " 已存在，换个版本号");
        }
        String releaseId;
        try {
            releaseId = releases.publish(user.tenantId(), request.versionNo().trim(),
                    request.changeNote(), user.userId(), null, null);
        } catch (IllegalStateException e) {
            throw IssuerApiException.validation(e.getMessage());
        }
        return releaseView(user.tenantId(), releaseId);
    }

    public List<RuleReleaseView> listReleases(PilotUserPrincipal user) {
        IssuerSupport.requireWorkbench(user);
        return jdbc.queryForList("""
                SELECT release_id, version_no, change_note, submitted_by, reviewed_by,
                       published_at, effective_from, effective_to
                FROM issuer_rule_release WHERE tenant_id = ?
                ORDER BY published_at DESC, created_at DESC
                """, user.tenantId()).stream().map(IssuerRuleService::toReleaseView).toList();
    }

    /** 回滚 = 以旧快照发新版（不抹历史）：恢复草稿为快照内容后发布新版本。 */
    @Transactional
    public RuleReleaseView rollbackRelease(PilotUserPrincipal user, String releaseId) {
        IssuerSupport.requireRuleAdmin(user);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM issuer_rule_release WHERE tenant_id = ? AND release_id = ?",
                user.tenantId(), releaseId);
        if (rows.isEmpty()) {
            throw IssuerApiException.notFound("规则库版本 " + releaseId);
        }
        Map<String, Object> snapshot = IssuerSupport.jsonMap(mapper, rows.get(0).get("snapshot_json"));
        restoreSnapshot(user.tenantId(), snapshot);
        String versionNo = "rollback-" + System.currentTimeMillis() / 1000;
        String newId = releases.publish(user.tenantId(), versionNo,
                "回滚自版本 " + IssuerSupport.str(rows.get(0).get("version_no")),
                user.userId(), null, null);
        return releaseView(user.tenantId(), newId);
    }

    // ------------------------------------------------------------------ 内部

    private void restoreSnapshot(String tenantId, Map<String, Object> snapshot) {
        Object rulesObj = snapshot.get("rules");
        if (rulesObj instanceof List<?> rules) {
            for (Object item : rules) {
                if (item instanceof Map<?, ?> r) {
                    jdbc.update("""
                            UPDATE issuer_rule SET name = ?, risk_level = ?, judge_type = ?,
                              enabled = ?, suggestion_template = ?
                            WHERE tenant_id = ? AND rule_id = ?
                            """,
                            IssuerSupport.str(r.get("name")), IssuerSupport.str(r.get("risk_level")),
                            IssuerSupport.str(r.get("judge_type")),
                            IssuerSupport.boolVal(r.get("enabled")) ? 1 : 0,
                            IssuerSupport.str(r.get("suggestion_template")),
                            tenantId, IssuerSupport.str(r.get("rule_id")));
                }
            }
        }
        Object cpsObj = snapshot.get("checkpoints");
        if (cpsObj instanceof List<?> cps) {
            for (Object item : cps) {
                if (item instanceof Map<?, ?> c) {
                    Object params = c.get("params_json");
                    jdbc.update("""
                            UPDATE issuer_rule_checkpoint SET executor_type = ?, threshold_kind = ?,
                              params_json = ?, enabled = ?
                            WHERE tenant_id = ? AND checkpoint_id = ?
                            """,
                            IssuerSupport.str(c.get("executor_type")),
                            IssuerSupport.str(c.get("threshold_kind")),
                            params == null ? null : params.toString(),
                            IssuerSupport.boolVal(c.get("enabled")) ? 1 : 0,
                            tenantId, IssuerSupport.str(c.get("checkpoint_id")));
                }
            }
        }
    }

    private Map<String, Object> ruleRow(String tenantId, String ruleId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM issuer_rule WHERE tenant_id = ? AND rule_id = ?", tenantId, ruleId);
        if (rows.isEmpty()) {
            throw IssuerApiException.notFound("规则 " + ruleId);
        }
        return rows.get(0);
    }

    private RuleReleaseView releaseView(String tenantId, String releaseId) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT release_id, version_no, change_note, submitted_by, reviewed_by,
                       published_at, effective_from, effective_to
                FROM issuer_rule_release WHERE tenant_id = ? AND release_id = ?
                """, tenantId, releaseId);
        if (rows.isEmpty()) {
            throw IssuerApiException.notFound("规则库版本 " + releaseId);
        }
        return toReleaseView(rows.get(0));
    }

    private static RuleReleaseView toReleaseView(Map<String, Object> r) {
        return new RuleReleaseView(
                IssuerSupport.str(r.get("release_id")),
                IssuerSupport.str(r.get("version_no")),
                IssuerSupport.str(r.get("change_note")),
                IssuerSupport.str(r.get("submitted_by")),
                IssuerSupport.str(r.get("reviewed_by")),
                IssuerSupport.toInstant(r.get("published_at")),
                IssuerSupport.toInstant(r.get("effective_from")),
                IssuerSupport.toInstant(r.get("effective_to")));
    }

    private RuleView toRuleView(String tenantId, Map<String, Object> r, boolean withCheckpoints) {
        String ruleId = IssuerSupport.str(r.get("rule_id"));
        List<CheckpointView> checkpoints = List.of();
        if (withCheckpoints) {
            checkpoints = jdbc.queryForList("""
                    SELECT * FROM issuer_rule_checkpoint
                    WHERE tenant_id = ? AND rule_id = ? ORDER BY sort_no, checkpoint_id
                    """, tenantId, ruleId).stream().map(c -> new CheckpointView(
                    IssuerSupport.str(c.get("checkpoint_id")),
                    IssuerSupport.str(c.get("rule_id")),
                    IssuerSupport.str(c.get("executor_type")),
                    IssuerSupport.str(c.get("threshold_kind")),
                    IssuerSupport.jsonMap(mapper, c.get("params_json")),
                    IssuerSupport.boolVal(c.get("enabled")))).toList();
        }
        return new RuleView(
                ruleId,
                IssuerSupport.str(r.get("name")),
                IssuerSupport.str(r.get("part")),
                IssuerSupport.str(r.get("dimension")),
                IssuerSupport.str(r.get("risk_level")),
                IssuerSupport.str(r.get("judge_type")),
                IssuerSupport.jsonStringList(mapper, r.get("applicable_methods")),
                IssuerSupport.jsonStringList(mapper, r.get("applicable_categories")),
                IssuerSupport.jsonStringList(mapper, r.get("legal_basis")),
                IssuerSupport.jsonStringList(mapper, r.get("enterprise_basis")),
                IssuerSupport.str(r.get("violation_example")),
                IssuerSupport.str(r.get("suggestion_template")),
                IssuerSupport.str(r.get("source")),
                IssuerSupport.boolVal(r.get("enabled")),
                OntologyLayers.layerOf(ruleId, IssuerSupport.str(r.get("part")),
                        IssuerSupport.str(r.get("dimension")),
                        IssuerSupport.str(r.get("judge_type"))),
                OntologyLayers.layerName(OntologyLayers.layerOf(ruleId,
                        IssuerSupport.str(r.get("part")),
                        IssuerSupport.str(r.get("dimension")),
                        IssuerSupport.str(r.get("judge_type")))),
                judgeStatusLabel(ruleId, IssuerSupport.str(r.get("judge_type")),
                        IssuerSupport.str(r.get("name"))),
                checkpoints);
    }

    /** #70：页面明示判定接线状态，5.12 已接语义、C 类只预警不定性。 */
    private static String judgeStatusLabel(String ruleId, String judgeType, String name) {
        return switch (judgeType == null ? "" : judgeType) {
            case "B" -> {
                var semantic = com.inloe.poc.issuer.semantic.SemanticRule.byCode(ruleId);
                yield semantic != null && semantic.isPrimary()
                        ? "已接语义判定（疑似+证据+置信，双模型复核）"
                        : semantic != null && semantic.isMapped()
                                ? "映射主规则判定（不单独报）"
                                : semantic != null ? "汇总派生（不单独判定）" : "语义判定未接线";
            }
            case "C" -> ExternalDataWarnings.reason(ruleId, name);
            default -> "硬规则判定";
        };
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
