package com.inloe.poc.ask;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 问数回答中的受控跳转动作白名单。
 * 模型只决定 target；按钮文案、真实路由与角色权限都在这里按白名单解析，
 * 不接受模型输出的 URL、路径或项目 ID。
 */
final class AskActions {

    static final int LIMIT = 3;

    private record Target(String target, String label, String path, boolean projectScoped,
            boolean anchorUpload, Set<String> roles) {
    }

    private static final Map<String, Target> WHITELIST = new LinkedHashMap<>();

    static {
        register(new Target("bid.documents.upload", "打开项目文件上传入口",
                "/workbench/bid/documents", true, true,
                Set.of("ADMIN", "SUBMITTER", "SUPPLIER")));
        register(new Target("bid.documents.list", "打开项目文件列表",
                "/workbench/bid/documents", true, false,
                Set.of("ADMIN", "ANALYST", "SUBMITTER", "SUPPLIER")));
        register(new Target("bid.clauses.list", "打开条款归口",
                "/workbench/bid/clauses", true, false,
                Set.of("ADMIN", "ANALYST", "SUBMITTER", "SUPPLIER")));
        register(new Target("bid.matrix", "打开条款分布矩阵",
                "/workbench/bid/matrix", true, false,
                Set.of("ADMIN", "ANALYST", "SUBMITTER", "SUPPLIER")));
        register(new Target("bid.precheck", "打开投标文件事前审核",
                "/workbench/bid/precheck", true, false,
                Set.of("ADMIN", "ANALYST", "SUBMITTER", "SUPPLIER")));
        register(new Target("bid.findings", "打开五档结论复核",
                "/workbench/bid/findings", true, false,
                Set.of("ADMIN", "ANALYST", "SUBMITTER", "APPROVER")));
        register(new Target("bid.scoring", "打开评分测算",
                "/workbench/bid/scoring", true, false,
                Set.of("ADMIN", "ANALYST", "SUBMITTER", "APPROVER")));
        register(new Target("bid.workflow", "打开评标流程",
                "/workbench/bid/workflow", true, false,
                Set.of("ADMIN", "ANALYST", "SUBMITTER", "APPROVER")));
        register(new Target("bid.writing", "打开标书撰写",
                "/workbench/bid/writing", true, false,
                Set.of("ADMIN", "SUPPLIER")));
        register(new Target("bid.artifacts", "打开导出与追溯",
                "/workbench/bid/artifacts", true, false,
                Set.of("ADMIN", "ANALYST", "SUBMITTER", "APPROVER")));
        register(new Target("bid.project.overview", "打开项目总览",
                "/workbench/bid", true, false,
                Set.of("ADMIN", "ANALYST", "SUBMITTER", "SUPPLIER")));
        register(new Target("materials.enterprise", "打开企业资料维护",
                "/workbench/materials", false, false,
                Set.of("ADMIN", "SUPPLIER")));
        register(new Target("hr.workbench", "打开人资工作台",
                "/workbench/hr", false, false,
                Set.of("ADMIN", "ANALYST")));
        register(new Target("tasks.board", "打开任务看板",
                "/workbench/tasks", false, false,
                Set.of("ADMIN", "ANALYST", "SUBMITTER", "APPROVER")));
        register(new Target("approvals.list", "打开审批待办",
                "/workbench/approvals", false, false,
                Set.of("ADMIN", "APPROVER")));
    }

    private AskActions() {
    }

    private static void register(Target target) {
        WHITELIST.put(target.target(), target);
    }

    static List<Map<String, Object>> resolve(Object rawActions, String role, String projectId) {
        if (!(rawActions instanceof List<?> list) || role == null) {
            return List.of();
        }
        String pid = projectId == null ? "" : projectId.trim();
        List<Map<String, Object>> actions = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) {
                continue;
            }
            if (!"navigate".equals(text(map.get("type")))) {
                continue;
            }
            String targetKey = text(map.get("target"));
            Target target = WHITELIST.get(targetKey);
            if (target == null || seen.contains(targetKey) || !target.roles().contains(role)) {
                continue;
            }
            if (target.projectScoped() && pid.isEmpty()) {
                continue;
            }
            String url = target.projectScoped()
                    ? target.path() + "?projectId=" + URLEncoder.encode(pid, StandardCharsets.UTF_8)
                    : target.path();
            if (target.anchorUpload()) {
                url += "#bid-upload";
            }
            seen.add(targetKey);
            Map<String, Object> action = new LinkedHashMap<>();
            action.put("type", "navigate");
            action.put("target", target.target());
            action.put("label", target.label());
            action.put("url", url);
            actions.add(action);
            if (actions.size() >= LIMIT) {
                break;
            }
        }
        return actions;
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
