package com.inloe.poc.issuer.rule;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 规则库版本发布：草稿（issuer_rule/checkpoint）冻结为不可变快照（issuer_rule_release）。
 * 审查 run 绑定 release_id，报告锁定版本，升级不回溯旧报告。
 * 状态流转：无草稿态表，发布即冻结；新版发布时回填旧版 effective_to。
 */
@Service
public class RuleReleaseService {
    private final JdbcTemplate jdbc;

    public RuleReleaseService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 发布新版本：全量快照规则+判定点，旧版失效。回归未过（regressionJson 含 fail）拒绝发布。 */
    @Transactional
    public String publish(String tenantId, String versionNo, String changeNote,
                          String submittedBy, String reviewedBy, String regressionJson) {
        if (regressionJson != null && regressionJson.contains("\"fail\":true")) {
            throw new IllegalStateException("样本回归未通过，拒绝发布");
        }
        List<Map<String, Object>> rules = jdbc.queryForList(
            "SELECT * FROM issuer_rule WHERE tenant_id=? ORDER BY rule_id", tenantId);
        if (rules.isEmpty()) throw new IllegalStateException("规则库为空，先导入种子");
        List<Map<String, Object>> checkpoints = jdbc.queryForList(
            "SELECT * FROM issuer_rule_checkpoint WHERE tenant_id=? ORDER BY checkpoint_id", tenantId);
        String snapshot = toJson(rules, checkpoints);
        String releaseId = UUID.randomUUID().toString().replace("-", "").substring(0, 26);
        jdbc.update("UPDATE issuer_rule_release SET effective_to=NOW(3) WHERE tenant_id=? AND effective_to IS NULL", tenantId);
        jdbc.update("INSERT INTO issuer_rule_release (release_id,tenant_id,version_no,snapshot_json,change_note,"
                + "regression_json,submitted_by,reviewed_by,published_at,effective_from) VALUES (?,?,?,?,?,?,?,?,NOW(3),NOW(3))",
            releaseId, tenantId, versionNo, snapshot, changeNote, regressionJson, submittedBy, reviewedBy);
        return releaseId;
    }

    /** 当前生效版本（run 绑定用）。 */
    public String currentReleaseId(String tenantId) {
        List<String> ids = jdbc.queryForList(
            "SELECT release_id FROM issuer_rule_release WHERE tenant_id=? AND effective_to IS NULL "
            + "ORDER BY effective_from DESC LIMIT 1", String.class, tenantId);
        return ids.isEmpty() ? null : ids.get(0);
    }

    private String toJson(List<Map<String, Object>> rules, List<Map<String, Object>> checkpoints) {
        StringBuilder sb = new StringBuilder("{\"rules\":[");
        appendRows(sb, rules);
        sb.append("],\"checkpoints\":[");
        appendRows(sb, checkpoints);
        return sb.append("]}").toString();
    }

    private void appendRows(StringBuilder sb, List<Map<String, Object>> rows) {
        for (int i = 0; i < rows.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append('{');
            boolean first = true;
            for (Map.Entry<String, Object> e : rows.get(i).entrySet()) {
                if (!first) sb.append(',');
                first = false;
                sb.append('"').append(e.getKey()).append("\":");
                Object v = e.getValue();
                if (v == null) sb.append("null");
                else if (v instanceof Number || v instanceof Boolean) sb.append(v);
                else sb.append('"').append(String.valueOf(v).replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
            }
            sb.append('}');
        }
    }
}
