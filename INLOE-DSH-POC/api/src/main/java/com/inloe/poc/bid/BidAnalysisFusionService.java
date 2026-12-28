package com.inloe.poc.bid;

import com.inloe.poc.bid.BidDocumentTaskRepository.CompletedAnalysis;
import com.inloe.poc.bid.clause.BidThemeIndexer;
import com.inloe.poc.bid.writing.BidWritingStore;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * AI 分析结果融合：把 tender-analysis 结果转换为 bid_clause（条款归口/条款分布）与
 * bid_writing_fact（标书撰写待确认参考事实）。按文件幂等替换 AI 条款，保留人工确认结论。
 */
@Service
public class BidAnalysisFusionService {

    private static final String AI_METHOD = "ai_analysis";
    private static final String SOURCE_PREFIX = "AI 分析提取·待确认";
    private static final int MAX_TITLE = 120;
    private static final int MAX_BODY = 2000;
    private static final int MAX_FACT_VALUE = 900;
    private static final int MAX_FACT_LABEL = 128;
    private static final int MAX_FACTS = 50;
    private static final Pattern RE_DISQUALIFY = Pattern.compile("废标|否决|无效投标|取消投标|拒收|不予受理");

    private static final List<String[]> OVERVIEW_FIELDS = List.of(
            new String[] {"projectName", "ai_project_name", "AI分析·项目名称"},
            new String[] {"tenderer", "ai_tenderer", "AI分析·招标人"},
            new String[] {"bidDeadline", "ai_bid_deadline", "AI分析·投标截止时间"},
            new String[] {"budget", "ai_budget", "AI分析·预算"},
            new String[] {"controlPrice", "ai_control_price", "AI分析·最高限价"},
            new String[] {"bidBond", "ai_bid_bond", "AI分析·投标保证金"},
            new String[] {"duration", "ai_duration", "AI分析·工期/服务期"},
            new String[] {"locations", "ai_locations", "AI分析·项目地点"},
            new String[] {"paymentTerms", "ai_payment_terms", "AI分析·付款方式"},
            new String[] {"scope", "ai_scope", "AI分析·招标范围"});

    private final BidDocumentTaskRepository documentTasks;
    private final BidClauseStore clauses;
    private final BidWritingStore writing;

    public BidAnalysisFusionService(BidDocumentTaskRepository documentTasks, BidClauseStore clauses,
            BidWritingStore writing) {
        this.documentTasks = documentTasks;
        this.clauses = clauses;
        this.writing = writing;
    }

    /** 将项目内每个文件最新一次成功的 AI 分析融合进条款归口与条款分布。 */
    public int fuseClauses(String tenantId, String projectId) {
        int written = 0;
        for (CompletedAnalysis analysis : completedAnalyses(tenantId, projectId)) {
            List<BidClauseStore.AiClause> drafts = clausesFor(analysis);
            if (!drafts.isEmpty()) {
                written += clauses.replaceAiClauses(tenantId, projectId, analysis.documentId(), drafts);
            }
        }
        return written;
    }

    /** 将项目内 AI 分析提取为标书撰写草稿的待确认事实；已确认/忽略过的事实保持原结论。 */
    public int extractWritingFacts(String tenantId, String projectId, String draftId) {
        if (draftId == null || draftId.isBlank()) {
            return 0;
        }
        List<CompletedAnalysis> analyses = completedAnalyses(tenantId, projectId);
        if (analyses.isEmpty()) {
            return 0;
        }
        Set<String> keys = new HashSet<>();
        int total = 0;
        for (int i = 0; i < analyses.size() && total < MAX_FACTS; i++) {
            CompletedAnalysis analysis = analyses.get(i);
            String prefix = i == 0 ? "ai" : "ai" + (i + 1);
            for (FactDraft fact : factsFor(analysis, prefix)) {
                if (total >= MAX_FACTS) {
                    break;
                }
                if (!keys.add(fact.key())) {
                    continue;
                }
                writing.insertFactIfAbsent(tenantId, projectId, draftId, fact.key(), fact.label(),
                        fact.value(), fact.source());
                total++;
            }
        }
        return total;
    }

    private List<CompletedAnalysis> completedAnalyses(String tenantId, String projectId) {
        try {
            return documentTasks.latestCompletedAnalysis(tenantId, projectId);
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    private static List<BidClauseStore.AiClause> clausesFor(CompletedAnalysis analysis) {
        Map<String, Object> root = payload(analysis.result());
        List<BidClauseStore.AiClause> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int index = 0;
        for (Object raw : list(root.get("qualifications"))) {
            Map<String, Object> item = map(raw);
            Map<String, Object> ev = map(item.get("evidence"));
            String requirement = firstNonBlank(clean(item.get("requirement")), clean(ev.get("quote")));
            if (requirement.isBlank()) {
                continue;
            }
            String code = "AI-Q" + (++index);
            String id = firstNonBlank(clean(item.get("id")), code);
            boolean disqualifying = truthy(item.get("disqualifying"));
            addClause(out, seen, disqualifying ? "disqualify" : "qualification", code,
                    cut(requirement, MAX_TITLE), requirement, ev,
                    ref("qualifications", id, item, analysis.taskId()), analysis.taskId());
        }
        index = 0;
        Map<String, Object> scoring = map(root.get("scoring"));
        for (Object raw : list(scoring.get("items"))) {
            Map<String, Object> item = map(raw);
            Map<String, Object> ev = map(item.get("evidence"));
            String itemText = clean(item.get("item"));
            String criteria = clean(item.get("criteria"));
            String title = firstNonBlank(itemText, criteria, clean(ev.get("quote")));
            if (title.isBlank()) {
                continue;
            }
            String body = !criteria.isBlank() ? criteria : title;
            if (!itemText.isBlank() && !criteria.isBlank() && !criteria.contains(itemText)) {
                body = itemText + "；" + criteria;
            }
            String code = "AI-S" + (++index);
            String extra = clean(item.get("maxScore"));
            String ref = ref("scoring", code, item, analysis.taskId())
                    + (extra.isBlank() ? "" : ";maxScore=" + cut(extra, 20));
            addClause(out, seen, "scoring", code, cut(title, MAX_TITLE), body, ev, ref, analysis.taskId());
        }
        index = 0;
        for (Object raw : list(root.get("keyTerms"))) {
            Map<String, Object> item = map(raw);
            Map<String, Object> ev = map(item.get("evidence"));
            String term = clean(item.get("term"));
            String value = clean(item.get("value"));
            String title = firstNonBlank(term, value, clean(ev.get("quote")));
            if (title.isBlank()) {
                continue;
            }
            String body = firstNonBlank(value, term);
            String code = "AI-K" + (++index);
            addClause(out, seen, "mandatory", code, cut(title, MAX_TITLE), body, ev,
                    ref("keyTerms", code, item, analysis.taskId()), analysis.taskId());
        }
        index = 0;
        for (Object raw : list(root.get("risks"))) {
            Map<String, Object> item = map(raw);
            Map<String, Object> ev = map(item.get("evidence"));
            String type = clean(item.get("type"));
            String description = firstNonBlank(clean(item.get("description")), clean(ev.get("quote")));
            if (description.isBlank()) {
                continue;
            }
            String consequence = clean(item.get("consequence"));
            String body = description + (consequence.isBlank() ? "" : "；后果：" + consequence);
            String category = RE_DISQUALIFY.matcher(type + " " + description + " " + consequence).find()
                    ? "disqualify" : "manual_review";
            String code = "AI-R" + (++index);
            String ref = ref("risks", code, item, analysis.taskId());
            String checklist = clean(item.get("checklistItemId"));
            if (!checklist.isBlank()) {
                ref += ";checklist=" + cut(checklist, 40);
            }
            String title = (type.isBlank() ? "" : "[" + cut(type, 16) + "] ") + description;
            addClause(out, seen, category, code, cut(title, MAX_TITLE), body, ev, ref, analysis.taskId());
        }
        index = 0;
        for (Object raw : list(root.get("clarifications"))) {
            Map<String, Object> item = map(raw);
            Map<String, Object> ev = map(item.get("evidence"));
            String question = firstNonBlank(clean(item.get("question")), clean(ev.get("quote")));
            if (question.isBlank()) {
                continue;
            }
            String reason = clean(item.get("reason"));
            String body = question + (reason.isBlank() ? "" : "；原因：" + reason);
            String code = "AI-C" + (++index);
            addClause(out, seen, "manual_review", code, cut(question, MAX_TITLE), body, ev,
                    ref("clarifications", code, item, analysis.taskId()), analysis.taskId());
        }
        return out;
    }

    private static void addClause(List<BidClauseStore.AiClause> out, Set<String> seen, String category,
            String code, String title, String body, Map<String, Object> evidence, String ruleRef, String taskId) {
        String normalized = normalizeKey(firstNonBlank(body, title));
        if (normalized.isEmpty() || !seen.add(normalized)) {
            return;
        }
        String safeTitle = cut(firstNonBlank(title, body), 255);
        String safeBody = cut(body, MAX_BODY);
        String section = cut(clean(evidence.get("section")), 255);
        Integer page = pageOf(evidence);
        String locator = "AI 分析 · " + code
                + (page == null ? "" : " · 第" + page + "页")
                + (section.isBlank() ? "" : " · 节" + section);
        BidThemeIndexer.Assignment assignment = BidThemeIndexer.assign(safeTitle, safeBody, section, "AI 分析");
        String theme = assignment.theme();
        String themeRule = assignment.themeRule();
        if (BidThemeIndexer.UNCLASSIFIED.equals(theme)) {
            if ("disqualify".equals(category) || "scoring".equals(category)) {
                theme = "evaluation";
                themeRule = "AI分析类别兜底:evaluation";
            } else if ("qualification".equals(category)) {
                theme = "license";
                themeRule = "AI分析类别兜底:license";
            }
        }
        out.add(new BidClauseStore.AiClause(
                category,
                cut(code, 64),
                safeTitle,
                safeBody,
                section,
                page,
                cut(locator, 512),
                sha256(category + "|" + normalized),
                theme,
                cut(themeRule, 512),
                cut(ruleRef, 512)));
    }

    private static String ref(String kind, String id, Map<String, Object> item, String taskId) {
        StringBuilder sb = new StringBuilder("AI分析;tender-analysis/v1.1;kind=").append(kind)
                .append(";id=").append(id);
        String category = clean(item.get("category"));
        if (!category.isBlank()) {
            sb.append(";category=").append(cut(category, 20));
        }
        String confidence = clean(item.get("confidence"));
        if (!confidence.isBlank()) {
            sb.append(";confidence=").append(cut(confidence, 12));
        }
        String verified = clean(map(item.get("evidence")).get("verified"));
        if (!verified.isBlank()) {
            sb.append(";verified=").append(cut(verified, 8));
        }
        if (taskId != null && !taskId.isBlank()) {
            sb.append(";task=").append(cut(taskId, 60));
        }
        return sb.toString();
    }

    private static List<FactDraft> factsFor(CompletedAnalysis analysis, String prefix) {
        Map<String, Object> root = payload(analysis.result());
        String source = cut(SOURCE_PREFIX + "（" + analysis.taskId() + "）", 255);
        List<FactDraft> out = new ArrayList<>();
        Set<String> keys = new HashSet<>();

        Map<String, Object> overview = map(root.get("overview"));
        for (String[] field : OVERVIEW_FIELDS) {
            String value = clean(overview.get(field[0]));
            if (value.isBlank()) {
                continue;
            }
            addFact(out, keys, prefix + "_" + field[1].substring(3), field[2], value, source);
        }

        int n = 0;
        for (Object raw : list(root.get("keyTerms"))) {
            if (n >= 10) {
                break;
            }
            Map<String, Object> item = map(raw);
            Map<String, Object> ev = map(item.get("evidence"));
            String term = clean(item.get("term"));
            String value = firstNonBlank(clean(item.get("value")), term, clean(ev.get("quote")));
            if (value.isBlank()) {
                continue;
            }
            n++;
            addFact(out, keys, prefix + "_key_term_" + n,
                    "AI分析·关键条款" + n + shortSuffix(term), value, source);
        }

        n = 0;
        for (Object raw : list(root.get("qualifications"))) {
            if (n >= 12) {
                break;
            }
            Map<String, Object> item = map(raw);
            Map<String, Object> ev = map(item.get("evidence"));
            String requirement = firstNonBlank(clean(item.get("requirement")), clean(ev.get("quote")));
            if (requirement.isBlank()) {
                continue;
            }
            n++;
            addFact(out, keys, prefix + "_qualification_" + n,
                    "AI分析·资格要求" + n + shortSuffix(requirement), requirement, source);
        }

        n = 0;
        for (Object raw : list(map(root.get("scoring")).get("items"))) {
            if (n >= 8) {
                break;
            }
            Map<String, Object> item = map(raw);
            Map<String, Object> ev = map(item.get("evidence"));
            String itemText = clean(item.get("item"));
            String criteria = clean(item.get("criteria"));
            String value = firstNonBlank(criteria, itemText, clean(ev.get("quote")));
            if (value.isBlank()) {
                continue;
            }
            n++;
            addFact(out, keys, prefix + "_scoring_" + n,
                    "AI分析·评分项" + n + shortSuffix(firstNonBlank(itemText, value)), value, source);
        }

        n = 0;
        for (Object raw : list(root.get("risks"))) {
            if (n >= 8) {
                break;
            }
            Map<String, Object> item = map(raw);
            Map<String, Object> ev = map(item.get("evidence"));
            String type = clean(item.get("type"));
            String description = firstNonBlank(clean(item.get("description")), clean(ev.get("quote")));
            if (description.isBlank()) {
                continue;
            }
            String consequence = clean(item.get("consequence"));
            String value = description + (consequence.isBlank() ? "" : "；后果：" + consequence);
            n++;
            addFact(out, keys, prefix + "_risk_" + n,
                    "AI分析·风险" + n + (type.isBlank() ? "" : "（" + cut(type, 12) + "）"),
                    value, source);
        }

        n = 0;
        for (Object raw : list(root.get("clarifications"))) {
            if (n >= 4) {
                break;
            }
            Map<String, Object> item = map(raw);
            Map<String, Object> ev = map(item.get("evidence"));
            String question = firstNonBlank(clean(item.get("question")), clean(ev.get("quote")));
            if (question.isBlank()) {
                continue;
            }
            String reason = clean(item.get("reason"));
            n++;
            addFact(out, keys, prefix + "_clarification_" + n,
                    "AI分析·澄清问题" + n + shortSuffix(question),
                    question + (reason.isBlank() ? "" : "；原因：" + reason), source);
        }
        return out;
    }

    private static void addFact(List<FactDraft> out, Set<String> keys, String key, String label,
            String value, String source) {
        if (key == null || key.length() > 64 || !keys.add(key)) {
            return;
        }
        String safeValue = cut(value, MAX_FACT_VALUE);
        if (safeValue.isBlank()) {
            return;
        }
        out.add(new FactDraft(key, cut(label, MAX_FACT_LABEL), safeValue, source));
    }

    private static String shortSuffix(String text) {
        String clean = clean(text);
        if (clean.isBlank()) {
            return "";
        }
        return "·" + cut(clean, 32);
    }

    private static Map<String, Object> payload(Map<String, Object> raw) {
        if (raw == null || raw.isEmpty()) {
            return Map.of();
        }
        if (looksLikeAnalysis(raw)) {
            return raw;
        }
        for (String key : List.of("data", "result")) {
            Object nested = raw.get(key);
            if (nested instanceof Map<?, ?> map) {
                Map<String, Object> cast = stringMap(map);
                if (looksLikeAnalysis(cast)) {
                    return cast;
                }
            }
        }
        return raw;
    }

    private static boolean looksLikeAnalysis(Map<String, Object> map) {
        return map.containsKey("qualifications") || map.containsKey("scoring")
                || map.containsKey("keyTerms") || map.containsKey("risks")
                || map.containsKey("clarifications") || map.containsKey("overview");
    }

    private static Map<String, Object> stringMap(Map<?, ?> raw) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (raw != null) {
            for (Map.Entry<?, ?> entry : raw.entrySet()) {
                out.put(String.valueOf(entry.getKey()), entry.getValue());
            }
        }
        return out;
    }

    private static Map<String, Object> map(Object raw) {
        return raw instanceof Map<?, ?> m ? stringMap(m) : Map.of();
    }

    private static List<?> list(Object raw) {
        return raw instanceof List<?> l ? l : List.of();
    }

    private static String clean(Object raw) {
        if (raw == null) {
            return "";
        }
        String text = String.valueOf(raw);
        boolean hadTab = text.contains("\\t") || text.contains("\t");
        text = text.replace("\\t", " ").replace('\t', ' ').replace('\u00a0', ' ')
                .replaceAll("\\s+", " ").trim();
        if (hadTab) {
            text = text.replaceFirst("\\s+\\d{1,4}$", "").trim();
        }
        return text;
    }

    private static boolean truthy(Object raw) {
        if (raw instanceof Boolean b) {
            return b;
        }
        return raw != null && "true".equalsIgnoreCase(String.valueOf(raw).trim());
    }

    private static Integer pageOf(Map<String, Object> evidence) {
        String page = clean(evidence.get("page"));
        if (page.matches("\\d{1,6}")) {
            try {
                return Integer.parseInt(page);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return "";
    }

    private static String normalizeKey(String text) {
        return text == null ? "" : text.replaceAll("[\\s\\p{Punct}]+", "").toLowerCase();
    }

    private static String cut(String text, int max) {
        if (text == null) {
            return "";
        }
        if (text.codePointCount(0, text.length()) <= max) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, max));
    }

    private static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private record FactDraft(String key, String label, String value, String source) {
    }
}
