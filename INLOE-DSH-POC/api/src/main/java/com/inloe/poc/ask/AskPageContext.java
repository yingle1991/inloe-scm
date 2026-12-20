package com.inloe.poc.ask;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 智能助手页面上下文：页面键、展示文案、按角色裁剪的推荐问题与会话能力标签都来自服务端白名单。
 * 客户端只传页面键，不在服务端信任任何页面标题、路径或项目 ID。
 */
public final class AskPageContext {

    public record Page(String key, String label, String scope) {
    }

    private record Suggestion(String question, Set<String> roles) {
        boolean visibleTo(String role) {
            return roles.isEmpty() || (role != null && roles.contains(role));
        }
    }

    public record CapabilityRule(String label, Set<String> tools, Set<String> citationKinds) {
        boolean matches(Set<String> signals) {
            for (String tool : tools) {
                if (signals.contains("tool:" + tool)) {
                    return true;
                }
            }
            for (String kind : citationKinds) {
                if (signals.contains("citation:" + kind)) {
                    return true;
                }
            }
            return false;
        }
    }

    private static final Set<String> NON_SUPPLIER = Set.of("ADMIN", "ANALYST", "SUBMITTER", "APPROVER");
    private static final Set<String> DATA_ROLES = Set.of("ADMIN", "ANALYST");
    private static final Set<String> MATERIAL_ROLES = Set.of("ADMIN", "SUPPLIER");
    private static final Set<String> APPROVAL_ROLES = Set.of("ADMIN", "APPROVER");
    private static final Set<String> ALL_ROLES = Set.of();

    private static final Map<String, Page> PAGES = new LinkedHashMap<>();

    static {
        PAGES.put("bid", new Page("bid", "招采项目", "招采项目 · 数仓 T+1 · 只读"));
        PAGES.put("hr", new Page("hr", "人资工作台", "人资洞察 · 组织口径 · 按权限"));
        PAGES.put("materials", new Page("materials", "企业资料维护", "企业资料 · 当前企业 · 按权限"));
        PAGES.put("tasks", new Page("tasks", "任务中心", "任务与流程 · 按权限"));
        PAGES.put("approvals", new Page("approvals", "审批待办", "审批待办 · 按权限"));
        PAGES.put("audit", new Page("audit", "审计日志", "审计与追溯 · 按权限"));
        PAGES.put("flow-templates", new Page("flow-templates", "流程模板", "评标流程模板 · 只读问答"));
        PAGES.put("models", new Page("models", "模型设置", "系统设置 · 只读问答"));
        PAGES.put("orgs", new Page("orgs", "组织机构", "系统设置 · 组织口径 · 按权限"));
        PAGES.put("users", new Page("users", "用户管理", "系统设置 · 按权限"));
    }

    private static final Page DEFAULT_PAGE = new Page("", "智能助手", "招采 · 企业资料 · 人资 · 知识（按权限）");

    private static final List<Suggestion> DEFAULT_SUGGESTIONS = List.of(
            suggestion("打开任务看板", NON_SUPPLIER),
            suggestion("投标保证金一般有哪些规定？", ALL_ROLES),
            suggestion("成交金额口径为什么不能直接对明细行求和？", ALL_ROLES));

    private static final Map<String, List<Suggestion>> SUGGESTIONS = Map.of(
            "bid", List.of(
                    suggestion("本公司近一年中标金额最高的供应商是谁？", DATA_ROLES),
                    suggestion("当前项目招标文件对投标保证金有哪些要求？", ALL_ROLES),
                    suggestion("打开本项目上传项目文件入口", Set.of("ADMIN", "SUBMITTER", "SUPPLIER")),
                    suggestion("打开项目文件列表", ALL_ROLES)),
            "hr", List.of(
                    suggestion("打开人资工作台", DATA_ROLES),
                    suggestion("打开任务看板", NON_SUPPLIER),
                    suggestion("投标保证金一般有哪些规定？", ALL_ROLES)),
            "materials", List.of(
                    suggestion("打开企业资料维护", MATERIAL_ROLES),
                    suggestion("打开项目文件列表", ALL_ROLES),
                    suggestion("投标保证金一般有哪些规定？", ALL_ROLES)),
            "tasks", List.of(
                    suggestion("打开任务看板", NON_SUPPLIER),
                    suggestion("打开项目文件列表", ALL_ROLES),
                    suggestion("本公司近一年中标金额最高的供应商是谁？", DATA_ROLES)),
            "approvals", List.of(
                    suggestion("打开审批待办", APPROVAL_ROLES),
                    suggestion("打开任务看板", NON_SUPPLIER),
                    suggestion("我有哪些正在处理的任务？", NON_SUPPLIER)),
            "audit", List.of(
                    suggestion("打开任务看板", NON_SUPPLIER),
                    suggestion("打开项目文件列表", ALL_ROLES),
                    suggestion("成交金额口径为什么不能直接对明细行求和？", ALL_ROLES)));

    private static final List<CapabilityRule> CAPABILITY_RULES = List.of(
            new CapabilityRule("知识库", Set.of("inloe_kb_list", "inloe_kb_query"), Set.of()),
            new CapabilityRule("招采数仓", Set.of(
                    "inloe_data_supplier_search",
                    "inloe_data_supplier_profile",
                    "inloe_data_deal_query",
                    "inloe_data_quote_query",
                    "inloe_data_procurement_summary"), Set.of("data")),
            new CapabilityRule("项目证据", Set.of(
                    "inloe_bid_document_list",
                    "inloe_bid_clause_list",
                    "inloe_bid_index_matrix",
                    "inloe_bid_bidder_detect",
                    "inloe_bid_finding_list"), Set.of("clause", "finding", "document")),
            new CapabilityRule("视频知识", Set.of(
                    "inloe_video_list",
                    "inloe_video_get",
                    "inloe_video_search",
                    "inloe_video_qa"), Set.of()),
            new CapabilityRule("招采本体", Set.of("inloe_ontology_query"), Set.of()),
            new CapabilityRule("企业资料", Set.of("inloe_materials_overview"), Set.of()),
            new CapabilityRule("人资洞察", Set.of(
                    "inloe_hr_ontology_browse",
                    "inloe_hr_ontology_resolve",
                    "inloe_hr_talent_profile",
                    "inloe_hr_talent_recommend",
                    "inloe_hr_talent_reserve",
                    "inloe_hr_db_tables",
                    "inloe_hr_db_describe",
                    "inloe_hr_db_query"), Set.of()),
            new CapabilityRule("任务流程", Set.of("inloe_task_list"), Set.of()));

    private AskPageContext() {
    }

    private static Suggestion suggestion(String question, Set<String> roles) {
        return new Suggestion(question, roles);
    }

    public static Optional<Page> resolve(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String key = raw.trim().toLowerCase();
        if (key.isEmpty() || key.length() > 32 || !key.matches("[a-z0-9-]+")) {
            return Optional.empty();
        }
        return Optional.ofNullable(PAGES.get(key));
    }

    public static Page fallback() {
        return DEFAULT_PAGE;
    }

    public static List<String> suggestions(String pageKey, String role) {
        List<Suggestion> source = pageKey == null ? null : SUGGESTIONS.get(pageKey);
        if (source == null) {
            source = DEFAULT_SUGGESTIONS;
        }
        LinkedHashSet<String> questions = new LinkedHashSet<>();
        for (Suggestion suggestion : source) {
            if (suggestion.visibleTo(role)) {
                questions.add(suggestion.question());
            }
        }
        return List.copyOf(questions);
    }

    public static List<String> roleCapabilities(String role) {
        if (!AskAssistantPolicy.canUse(role)) {
            return List.of();
        }
        Set<String> signals = new LinkedHashSet<>();
        for (String tool : AskAssistantPolicy.toolAllowlist(role)) {
            signals.add("tool:" + tool);
        }
        return labelsFor(signals);
    }

    public static List<String> conversationCapabilities(List<String> usedTools, List<String> citationKinds) {
        Set<String> signals = new LinkedHashSet<>();
        if (usedTools != null) {
            for (String tool : usedTools) {
                if (tool != null && !tool.isBlank()) {
                    signals.add("tool:" + tool.trim());
                }
            }
        }
        if (citationKinds != null) {
            for (String kind : citationKinds) {
                if (kind != null && !kind.isBlank()) {
                    signals.add("citation:" + kind.trim());
                }
            }
        }
        return labelsFor(signals);
    }

    private static List<String> labelsFor(Set<String> signals) {
        if (signals.isEmpty()) {
            return List.of();
        }
        List<String> labels = new ArrayList<>();
        for (CapabilityRule rule : CAPABILITY_RULES) {
            if (rule.matches(signals)) {
                labels.add(rule.label());
            }
        }
        return List.copyOf(labels);
    }
}
