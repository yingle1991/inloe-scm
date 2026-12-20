package com.inloe.poc.ask;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 智能助手按业务角色裁剪能力：工具白名单随任务下发给网关，网关只能在该子集内调度。
 * 工具名与 gateway/plugins 工具目录保持一致；任一角色未知时拒绝使用。
 */
public final class AskAssistantPolicy {

    private static final List<String> PROJECT_READ = List.of(
            "inloe_bid_document_list",
            "inloe_bid_clause_list",
            "inloe_bid_index_matrix",
            "inloe_bid_bidder_detect",
            "inloe_bid_finding_list");
    private static final List<String> PROCUREMENT_DATA = List.of(
            "inloe_data_supplier_search",
            "inloe_data_supplier_profile",
            "inloe_data_deal_query",
            "inloe_data_quote_query",
            "inloe_data_procurement_summary");
    private static final List<String> KNOWLEDGE = List.of(
            "inloe_kb_list",
            "inloe_kb_query");
    private static final List<String> VIDEO = List.of(
            "inloe_video_list",
            "inloe_video_get",
            "inloe_video_search",
            "inloe_video_qa");
    private static final List<String> ONTOLOGY = List.of("inloe_ontology_query");
    private static final List<String> HR = List.of(
            "inloe_hr_ontology_browse",
            "inloe_hr_ontology_resolve",
            "inloe_hr_talent_profile",
            "inloe_hr_talent_recommend",
            "inloe_hr_talent_reserve",
            "inloe_hr_db_tables",
            "inloe_hr_db_describe",
            "inloe_hr_db_query");
    private static final List<String> MATERIALS = List.of("inloe_materials_overview");
    private static final List<String> TASKS = List.of("inloe_task_list");

    private static final Set<String> ROLES = Set.of("ADMIN", "ANALYST", "SUBMITTER", "APPROVER", "SUPPLIER");

    private AskAssistantPolicy() {
    }

    public static boolean canUse(String role) {
        return role != null && ROLES.contains(role);
    }

    public static List<String> toolAllowlist(String role) {
        if (!canUse(role)) {
            return List.of();
        }
        List<String> tools = new ArrayList<>();
        add(tools, PROJECT_READ);
        if ("ADMIN".equals(role) || "ANALYST".equals(role)) {
            add(tools, PROCUREMENT_DATA);
        }
        add(tools, KNOWLEDGE);
        add(tools, VIDEO);
        add(tools, ONTOLOGY);
        if ("ADMIN".equals(role) || "ANALYST".equals(role)) {
            add(tools, HR);
        }
        if ("ADMIN".equals(role) || "SUPPLIER".equals(role)) {
            add(tools, MATERIALS);
        }
        if (!"SUPPLIER".equals(role)) {
            add(tools, TASKS);
        }
        return List.copyOf(tools);
    }

    private static void add(List<String> target, List<String> items) {
        LinkedHashSet<String> set = new LinkedHashSet<>(target);
        set.addAll(items);
        target.clear();
        target.addAll(set);
    }
}
