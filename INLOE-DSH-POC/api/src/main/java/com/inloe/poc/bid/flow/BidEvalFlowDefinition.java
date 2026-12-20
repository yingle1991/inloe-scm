package com.inloe.poc.bid.flow;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 评标流程定义（参照 bbmg-bid 五阶段）：extract → tender → bid_parse → scoring → report。
 * 九个 BBMG 数字员工按阶段挂载，供接口、工作台与文档共用同一份真源。
 */
public final class BidEvalFlowDefinition {

    public static final String CONTRACT = "bbmg-dsh-workflow/v1";

    public static final String STAGE_EXTRACT = "extract";
    public static final String STAGE_TENDER = "tender";
    public static final String STAGE_BID_PARSE = "bid_parse";
    public static final String STAGE_SCORING = "scoring";
    public static final String STAGE_REPORT = "report";

    public static final String PROFILE_PAGE_OCR = "bbmg-bid-page-ocr";
    public static final String PROFILE_OUTLINE = "bbmg-bid-outline";
    public static final String PROFILE_CLASSIFY = "bbmg-bid-classify";
    public static final String PROFILE_RUBRIC_EXTRACT = "bbmg-bid-rubric-extract";
    public static final String PROFILE_RUBRIC_DRAFT = "bbmg-bid-rubric-draft";
    public static final String PROFILE_REQ_DECOMPOSE = "bbmg-bid-req-decompose";
    public static final String PROFILE_GATE_CHECK = "bbmg-bid-gate-check";
    public static final String PROFILE_SCORE_ITEM = "bbmg-bid-score-item";
    public static final String PROFILE_EVIDENCE_VERIFY = "bbmg-bid-evidence-verify";

    private static final List<Map<String, Object>> STAGES = List.of(
            stage(STAGE_EXTRACT, "文档解析与 OCR",
                    "读取已解析的招标与投标文件，调用页面文字识别员工形成后续阶段资料底稿。",
                    List.of(PROFILE_PAGE_OCR)),
            stage(STAGE_TENDER, "招标评分表提取",
                    "提取评分项与门槛条款；未提取到评分项时由起草员工生成草案，并拆解技术/评审需求。完成后暂停等待人工确认。",
                    List.of(PROFILE_RUBRIC_EXTRACT, PROFILE_RUBRIC_DRAFT, PROFILE_REQ_DECOMPOSE)),
            stage(STAGE_BID_PARSE, "投标文件解析",
                    "按投标人聚合投标文件，生成标题树并判别章节属于商务标/技术标/合订。",
                    List.of(PROFILE_OUTLINE, PROFILE_CLASSIFY)),
            stage(STAGE_SCORING, "门槛核查与逐项评分",
                    "逐投标人核查门槛条款、逐评分项给出建议分与证据、核验引文与印章线索。",
                    List.of(PROFILE_GATE_CHECK, PROFILE_SCORE_ITEM, PROFILE_EVIDENCE_VERIFY)),
            stage(STAGE_REPORT, "评标报告汇总",
                    "跨投标人聚合得分、门槛状态与待复核项，输出评标报告（AI 建议分供人工复评）。",
                    List.of()));

    private static final Map<String, String> PROFILE_LABELS = Map.ofEntries(
            Map.entry(PROFILE_PAGE_OCR, "标书页面文字识别"),
            Map.entry(PROFILE_OUTLINE, "标书标题树解析"),
            Map.entry(PROFILE_CLASSIFY, "标书章节内容判别"),
            Map.entry(PROFILE_RUBRIC_EXTRACT, "招标评分表提取"),
            Map.entry(PROFILE_RUBRIC_DRAFT, "评分表起草"),
            Map.entry(PROFILE_REQ_DECOMPOSE, "技术需求拆解"),
            Map.entry(PROFILE_GATE_CHECK, "门槛条款核查"),
            Map.entry(PROFILE_SCORE_ITEM, "评分项逐项判分"),
            Map.entry(PROFILE_EVIDENCE_VERIFY, "证据引文与印章核验"));

    private static final Set<String> REQUIRED_PROFILES = Set.of(PROFILE_SCORE_ITEM);

    private static final Map<String, String> PROFILE_FALLBACKS = Map.ofEntries(
            Map.entry(PROFILE_PAGE_OCR, "停用后使用本地解析块作为 OCR 底稿"),
            Map.entry(PROFILE_RUBRIC_EXTRACT, "停用后不提取评分表，回退评分表起草或本地条款"),
            Map.entry(PROFILE_RUBRIC_DRAFT, "停用后由本地评分条款兜底生成评分表"),
            Map.entry(PROFILE_REQ_DECOMPOSE, "停用后技术/评审需求要点为空"),
            Map.entry(PROFILE_OUTLINE, "停用后按标题与短块在本地生成章节树"),
            Map.entry(PROFILE_CLASSIFY, "停用后按章节标题关键词在本地判别标书类型"),
            Map.entry(PROFILE_GATE_CHECK, "停用后门槛结论标记为待确认并进入人工复核"),
            Map.entry(PROFILE_SCORE_ITEM, "核心必选：逐项判分不可停用"),
            Map.entry(PROFILE_EVIDENCE_VERIFY, "停用后跳过引文核验并提示人工复核引文"));

    private BidEvalFlowDefinition() {
    }

    private static Map<String, Object> stage(String key, String label, String description,
            List<String> employees) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("key", key);
        map.put("label", label);
        map.put("description", description);
        map.put("employees", employees);
        return map;
    }

    public static Map<String, Object> definition() {
        List<Map<String, Object>> employees = new ArrayList<>();
        for (Map<String, Object> stage : STAGES) {
            Object profiles = stage.get("employees");
            if (profiles instanceof List<?> list) {
                for (Object profile : list) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("agentProfile", profile);
                    row.put("taskType", profile);
                    row.put("label", PROFILE_LABELS.getOrDefault(String.valueOf(profile), String.valueOf(profile)));
                    row.put("stage", stage.get("key"));
                    row.put("required", REQUIRED_PROFILES.contains(String.valueOf(profile)));
                    row.put("fallback", PROFILE_FALLBACKS.getOrDefault(String.valueOf(profile), ""));
                    employees.add(row);
                }
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("contract", CONTRACT);
        result.put("stages", STAGES);
        result.put("employees", employees);
        result.put("statuses", List.of(
                Map.of("key", BidEvalFlow.RUNNING, "label", "执行中"),
                Map.of("key", BidEvalFlow.AWAITING_RUBRIC, "label", "待确认评分表"),
                Map.of("key", BidEvalFlow.COMPLETED, "label", "已完成"),
                Map.of("key", BidEvalFlow.FAILED, "label", "失败"),
                Map.of("key", BidEvalFlow.CANCELLED, "label", "已取消")));
        result.put("rubricGate",
                "tender 阶段完成后流程进入 AWAITING_RUBRIC，人工确认或编辑评分表后继续 bid_parse → scoring → report");
        return result;
    }

    public static String stageLabel(String key) {
        for (Map<String, Object> stage : STAGES) {
            if (String.valueOf(stage.get("key")).equals(key)) {
                return String.valueOf(stage.get("label"));
            }
        }
        return key == null ? "" : key;
    }

    public static String stageDescription(String key) {
        for (Map<String, Object> stage : STAGES) {
            if (String.valueOf(stage.get("key")).equals(key)) {
                return String.valueOf(stage.get("description"));
            }
        }
        return "";
    }

    public static List<String> stageKeys() {
        List<String> keys = new ArrayList<>();
        for (Map<String, Object> stage : STAGES) {
            keys.add(String.valueOf(stage.get("key")));
        }
        return keys;
    }

    public static String profileLabel(String profile) {
        return PROFILE_LABELS.getOrDefault(profile, profile);
    }

    public static boolean profileRequired(String profile) {
        return REQUIRED_PROFILES.contains(profile);
    }

    public static String profileFallback(String profile) {
        return PROFILE_FALLBACKS.getOrDefault(profile, "");
    }

    public static List<Map<String, Object>> employeeDefinitions() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> stage : STAGES) {
            Object profiles = stage.get("employees");
            if (!(profiles instanceof List<?> list)) {
                continue;
            }
            for (Object profile : list) {
                String p = String.valueOf(profile);
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("agentProfile", p);
                row.put("label", profileLabel(p));
                row.put("stage", stage.get("key"));
                row.put("stageLabel", stage.get("label"));
                row.put("required", profileRequired(p));
                row.put("fallback", profileFallback(p));
                rows.add(row);
            }
        }
        return rows;
    }

    public static String statusLabel(String status) {
        return switch (status == null ? "" : status) {
            case BidEvalFlow.RUNNING -> "执行中";
            case BidEvalFlow.AWAITING_RUBRIC -> "待确认评分表";
            case BidEvalFlow.COMPLETED -> "已完成";
            case BidEvalFlow.FAILED -> "失败";
            case BidEvalFlow.CANCELLED -> "已取消";
            default -> status == null ? "" : status;
        };
    }
}
