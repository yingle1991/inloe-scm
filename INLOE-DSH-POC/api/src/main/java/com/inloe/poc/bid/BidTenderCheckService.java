package com.inloe.poc.bid;

import com.inloe.poc.annotation.AnnotationStore;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.web.ApiDtos;
import com.inloe.poc.web.TaskService;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** 招标文件发布前合规检查：按启用的企业标注清单，对招标文件 AI 分析结果逐条汇总。 */
@Service
public class BidTenderCheckService {

    private static final int DOC_LIMIT = 50;
    private static final List<String> RUNNING_STATES = List.of(
            "CREATED", "QUEUED", "RUNNING", "DELEGATING", "WAITING_APPROVAL");

    private final BidDocumentRepository documents;
    private final BidDocumentTaskRepository documentTasks;
    private final AnnotationStore annotations;
    private final TaskService taskService;

    public BidTenderCheckService(BidDocumentRepository documents, BidDocumentTaskRepository documentTasks,
            AnnotationStore annotations, TaskService taskService) {
        this.documents = documents;
        this.documentTasks = documentTasks;
        this.annotations = annotations;
        this.taskService = taskService;
    }

    public Map<String, Object> view(String tenantId, String projectId, String documentId) {
        List<BidDocumentView> tenderDocs = documents.list(tenantId, projectId, "tender", null, DOC_LIMIT);
        Map<String, Object> snapshot = annotations.resolveForTask(tenantId, projectId, null, null, null);
        Map<String, Object> checklist = checklistInfo(tenantId, snapshot);
        Map<String, Map<String, Object>> latest = tenderDocs.isEmpty() ? Map.of()
                : documentTasks.latestForTenderCheck(tenantId, projectId,
                        tenderDocs.stream().map(BidDocumentView::documentId).toList());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("checklist", checklist);
        out.put("documents", documentRows(tenderDocs, latest, checklist));
        out.put("selectedDocument", null);
        out.put("task", null);
        out.put("ready", false);
        out.put("conclusion", null);
        out.put("tenderProfile", null);
        out.put("summary", null);
        out.put("findings", List.of());
        out.put("violations", List.of());
        out.put("unjudged", List.of());
        out.put("compliant", List.of());
        out.put("notApplicable", List.of());
        out.put("skippedItems", List.of());
        out.put("logicIssues", List.of());
        out.put("logicSummary", emptyLogicSummary());
        out.put("byCategory", List.of());
        out.put("bySeverity", List.of());

        if (tenderDocs.isEmpty()) {
            return state(out, "NO_DOCUMENT", "没有招标文件",
                    "项目里还没有招标文件。请先在「项目文件」上传并解析招标文件，再进行发布前检查。");
        }
        BidDocumentView selected = selectDocument(tenderDocs, latest, checklist, documentId);
        out.put("selectedDocument", selected.toMap());

        if (checklist == null) {
            return state(out, "NO_CHECKLIST", "未配置标注清单",
                    "当前没有启用的标注清单。请先到「标注清单」发布并启用集团/企业清单，或将其绑定到当前项目。");
        }
        if (!"PARSED".equalsIgnoreCase(selected.parseStatus())) {
            return state(out, "DOCUMENT_NOT_PARSED", "招标文件未解析",
                    "所选招标文件尚未解析完成，请先在「项目文件」完成解析后再进行发布前检查。");
        }

        Map<String, Object> latestTask = latest.get(selected.documentId());
        if (latestTask == null) {
            return state(out, "NEED_RUN", "尚未检查",
                    "该招标文件尚未按当前标注清单执行检查，点击「开始发布前检查」生成合规结论。");
        }
        out.put("task", taskInfo(latestTask));
        String taskState = str(latestTask.get("state"));
        if (RUNNING_STATES.contains(taskState)) {
            return state(out, "RUNNING", "检查中",
                    "正在按标注清单逐条检查招标文件，请稍后刷新查看结果。");
        }
        if (!"COMPLETED".equals(taskState)) {
            String err = str(latestTask.get("errorCode"));
            return state(out, "FAILED", "上次检查未完成",
                    "上次检查状态为 " + stateLabel(taskState) + (err.isBlank() ? "" : "（" + err + "）")
                            + "，请重新发起检查。");
        }

        Map<String, Object> result = map(latestTask.get("result"));
        Map<String, Object> checklistResult = map(result.get("checklist"));
        String resultProfile = str(checklistResult.get("profileId"));
        int resultVersion = intValue(checklistResult.get("version"));
        int expectedVersion = intValue(checklist.get("version"));
        List<Map<String, Object>> rawFindings = mapList(checklistResult.get("findings"));
        int resultSkipped = intValue(checklistResult.get("skipped"));
        int resultSourceTotal = intValue(checklistResult.get("sourceTotal"));
        boolean matches = checklist.get("profileId").equals(resultProfile)
                && expectedVersion == resultVersion
                && (!rawFindings.isEmpty() || resultSkipped > 0 || resultSourceTotal > 0);
        if (!matches) {
            return state(out, "NEED_RUN", "需重新检查",
                    "已有分析结果未包含当前标注清单的逐条判定（清单可能已更新或上次分析未绑定清单），请按当前清单重新检查。");
        }
        if (!result.containsKey("logicIssues") && !checklistResult.containsKey("logicIssues")) {
            return state(out, "NEED_RUN", "需重新检查",
                    "已有检查结果未包含一般逻辑校验（分值合计、前后表述一致性等），请重新检查。");
        }
        List<Map<String, Object>> rawLogic = result.containsKey("logicIssues")
                ? mapList(result.get("logicIssues"))
                : mapList(checklistResult.get("logicIssues"));
        applyReport(out, checklist, snapshot, checklistResult, rawFindings, rawLogic);
        return out;
    }

    public Map<String, Object> start(String tenantId, String projectId, String documentId,
            PilotUserPrincipal user) {
        String docId = documentId == null ? "" : documentId.trim();
        if (docId.isEmpty()) {
            throw new IllegalArgumentException("请选择要检查的招标文件");
        }
        BidDocumentView doc = documents.findInTenant(tenantId, docId)
                .orElseThrow(() -> new IllegalArgumentException("招标文件不存在或不属于当前租户"));
        if (!projectId.equals(doc.projectId())) {
            throw new IllegalArgumentException("招标文件不属于当前项目");
        }
        if (!"tender".equals(doc.kind())) {
            throw new IllegalArgumentException("发布前检查仅支持招标文件（tender）");
        }
        if (!"READY".equals(doc.status()) || !"PARSED".equalsIgnoreCase(doc.parseStatus())) {
            throw new IllegalArgumentException("招标文件尚未解析完成，请先在「项目文件」完成解析");
        }
        Map<String, Object> snapshot = annotations.resolveForTask(tenantId, projectId, null, null, null);
        if (snapshot == null) {
            throw new IllegalArgumentException("当前没有启用的标注清单，请先发布并启用清单后再检查");
        }
        String profileId = str(snapshot.get("profileId"));
        int version = intValue(snapshot.get("version"));
        ApiDtos.CreateTaskRequest request = new ApiDtos.CreateTaskRequest(
                tenantId,
                projectId,
                "BID_TENDER_CHECK",
                "bid-analysis",
                "web-" + UUID.randomUUID().toString().replace("-", "").substring(0, 20),
                new ApiDtos.CreateTaskRequest.Input(List.of(doc.documentId()),
                        "按标注清单逐条检查招标文件是否合规合法，并校验分值合计、前后表述一致性等一般逻辑，输出逐条判定结果与一般逻辑问题",
                        doc.documentId(), null),
                new ApiDtos.CreateTaskRequest.Context("project", false, null, null,
                        profileId, version, null, null, null, null, null, null));
        Map<String, Object> response = taskService.create(request, user);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("taskId", response.get("taskId"));
        out.put("documentId", doc.documentId());
        out.put("profileId", profileId);
        out.put("version", version);
        return out;
    }

    private void applyReport(Map<String, Object> out, Map<String, Object> checklist,
            Map<String, Object> snapshot, Map<String, Object> checklistResult,
            List<Map<String, Object>> rawFindings, List<Map<String, Object>> rawLogic) {
        List<Map<String, Object>> findings = new ArrayList<>();
        for (Map<String, Object> raw : rawFindings) {
            findings.add(decorate(raw));
        }
        List<Map<String, Object>> logicIssues = decorateLogicIssues(rawLogic);
        List<Map<String, Object>> skippedItems = skippedItems(snapshot, checklistResult);
        Map<String, Object> tenderProfile = tenderProfile(checklistResult.get("tenderProfile"));
        List<Map<String, Object>> violations = findings.stream()
                .filter(f -> "hit".equals(f.get("verdict")))
                .sorted(Comparator.comparingInt((Map<String, Object> f) -> intValue(f.get("severityRank")))
                        .reversed()
                        .thenComparing(f -> str(f.get("clause")))
                        .thenComparing(f -> str(f.get("itemId"))))
                .toList();
        List<Map<String, Object>> unjudged = findings.stream()
                .filter(f -> "unjudged".equals(f.get("verdict"))).toList();
        List<Map<String, Object>> compliant = findings.stream()
                .filter(f -> "miss".equals(f.get("verdict"))).toList();
        List<Map<String, Object>> notApplicable = findings.stream()
                .filter(f -> "na".equals(f.get("verdict"))).toList();

        int total = findings.size();
        int skipped = intValue(checklistResult.get("skipped"));
        if (skipped <= 0) {
            skipped = skippedItems.size();
        }
        int sourceTotal = intValue(checklistResult.get("sourceTotal"));
        if (sourceTotal <= 0) {
            sourceTotal = total + skipped;
        }
        int judged = total - unjudged.size();
        double judgedRate = total == 0 ? 0 : Math.round((judged * 1000.0) / total) / 1000.0;
        int blocker = countSeverity(violations, "BLOCKER");
        int high = countSeverity(violations, "HIGH");
        int medium = countSeverity(violations, "MEDIUM");
        int low = countSeverity(violations, "LOW");
        int logicBlocker = countSeverity(logicIssues, "BLOCKER");
        int logicHigh = countSeverity(logicIssues, "HIGH");
        int logicMedium = countSeverity(logicIssues, "MEDIUM");
        int logicLow = countSeverity(logicIssues, "LOW");

        List<Map<String, Object>> bySeverity = new ArrayList<>();
        for (String[] meta : new String[][]{
                {"BLOCKER", "致命"}, {"HIGH", "严重"}, {"MEDIUM", "一般"}, {"LOW", "建议"}}) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("severity", meta[0]);
            row.put("label", meta[1]);
            row.put("count", countSeverity(violations, meta[0]));
            bySeverity.add(row);
        }
        List<Map<String, Object>> logicBySeverity = new ArrayList<>();
        for (String[] meta : new String[][]{
                {"BLOCKER", "致命"}, {"HIGH", "严重"}, {"MEDIUM", "一般"}, {"LOW", "建议"}}) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("severity", meta[0]);
            row.put("label", meta[1]);
            row.put("count", countSeverity(logicIssues, meta[0]));
            logicBySeverity.add(row);
        }
        Map<String, Object> logicSummary = new LinkedHashMap<>();
        logicSummary.put("total", logicIssues.size());
        logicSummary.put("blocker", logicBlocker);
        logicSummary.put("high", logicHigh);
        logicSummary.put("medium", logicMedium);
        logicSummary.put("low", logicLow);
        logicSummary.put("bySeverity", logicBySeverity);
        List<Map<String, Object>> byCategory = categorySummary(findings);

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("total", total);
        summary.put("matched", total);
        summary.put("skipped", skipped);
        summary.put("sourceTotal", sourceTotal);
        summary.put("violations", violations.size());
        summary.put("compliant", compliant.size());
        summary.put("notApplicable", notApplicable.size());
        summary.put("unjudged", unjudged.size());
        summary.put("judged", judged);
        summary.put("judgedRate", judgedRate);
        summary.put("blocker", blocker);
        summary.put("high", high);
        summary.put("medium", medium);
        summary.put("low", low);
        summary.put("logicTotal", logicIssues.size());
        summary.put("logicBlocker", logicBlocker);
        summary.put("logicHigh", logicHigh);
        summary.put("logicMedium", logicMedium);
        summary.put("logicLow", logicLow);
        summary.put("logicBySeverity", logicBySeverity);
        summary.put("bySeverity", bySeverity);
        summary.put("byCategory", byCategory);

        String code;
        String label;
        String tone;
        String message;
        int combinedBlocker = blocker + logicBlocker;
        int combinedHigh = high + logicHigh;
        if (combinedBlocker + combinedHigh > 0) {
            code = "FAIL";
            label = "不通过";
            tone = "bad";
            if (logicBlocker + logicHigh == 0) {
                message = "存在 " + (blocker + high) + " 项致命/严重违规（致命 " + blocker
                        + "、严重 " + high + "），需整改并复核后再发布。";
            } else if (blocker + high == 0) {
                message = "存在 " + (logicBlocker + logicHigh) + " 项致命/严重一般逻辑问题（致命 " + logicBlocker
                        + "、严重 " + logicHigh + "），需整改并复核后再发布。";
            } else {
                message = "存在 " + (blocker + high) + " 项致命/严重违规（致命 " + blocker
                        + "、严重 " + high + "）及 " + (logicBlocker + logicHigh)
                        + " 项致命/严重一般逻辑问题，需整改并复核后再发布。";
            }
        } else if (!violations.isEmpty() || !logicIssues.isEmpty()) {
            code = "WARN";
            label = "整改后通过";
            tone = "warn";
            if (logicIssues.isEmpty()) {
                message = "发现 " + violations.size() + " 项一般/建议整改项，建议修改后再发布。";
            } else if (violations.isEmpty()) {
                message = "发现 " + logicIssues.size() + " 项一般逻辑问题（分值合计、前后表述一致性等），建议修改后再发布。";
            } else {
                message = "发现 " + violations.size() + " 项清单整改项及 " + logicIssues.size()
                        + " 项一般逻辑问题，建议修改后再发布。";
            }
        } else if (!unjudged.isEmpty()) {
            code = "REVIEW";
            label = "待人工复核";
            tone = "warn";
            message = "清单中有 " + unjudged.size() + " 条未完成判定，请人工复核后再发布。";
        } else if (total == 0) {
            code = "REVIEW";
            label = "待人工复核";
            tone = "warn";
            message = "按当前招标类型等关键信息未匹配到适用清单项（未纳入 " + skipped
                    + " 条不相关项），请人工确认清单与招标文件是否匹配。";
        } else {
            code = "PASS";
            label = "通过";
            tone = "ok";
            message = "未发现标注清单中的禁止或风险情形。";
        }
        if ((!violations.isEmpty() || !logicIssues.isEmpty()) && !unjudged.isEmpty()) {
            message += "另有 " + unjudged.size() + " 条未判定需人工复核。";
        }
        Map<String, Object> conclusion = new LinkedHashMap<>();
        conclusion.put("code", code);
        conclusion.put("label", label);
        conclusion.put("tone", tone);
        conclusion.put("message", message);
        out.put("ready", true);
        out.put("state", "READY");
        out.put("stateLabel", label);
        out.put("stateMessage", message);
        out.put("conclusion", conclusion);
        out.put("tenderProfile", tenderProfile);
        out.put("summary", summary);
        out.put("logicIssues", logicIssues);
        out.put("logicSummary", logicSummary);
        out.put("bySeverity", bySeverity);
        out.put("byCategory", byCategory);
        out.put("findings", findings);
        out.put("violations", violations);
        out.put("unjudged", unjudged);
        out.put("compliant", compliant);
        out.put("notApplicable", notApplicable);
        out.put("skippedItems", skippedItems);
    }

    private static Map<String, Object> emptyLogicSummary() {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("total", 0);
        summary.put("blocker", 0);
        summary.put("high", 0);
        summary.put("medium", 0);
        summary.put("low", 0);
        summary.put("bySeverity", List.of());
        return summary;
    }

    private static List<Map<String, Object>> decorateLogicIssues(List<Map<String, Object>> rawList) {
        List<Map<String, Object>> issues = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Map<String, Object> raw : rawList) {
            String type = str(raw.get("type"));
            if (type.isBlank()) {
                type = "其他";
            }
            String title = str(raw.get("title"));
            String description = str(raw.get("description"));
            if (title.isBlank() && description.isBlank()) {
                continue;
            }
            if (!seen.add(type + "|" + (title.isBlank() ? description : title))) {
                continue;
            }
            issues.add(decorateLogicIssue(raw, issues.size() + 1, type, title, description));
            if (issues.size() >= 40) {
                break;
            }
        }
        return issues.stream()
                .sorted(Comparator.comparingInt((Map<String, Object> f) -> intValue(f.get("severityRank")))
                        .reversed()
                        .thenComparing(f -> str(f.get("type")))
                        .thenComparing(f -> str(f.get("issueId"))))
                .toList();
    }

    private static Map<String, Object> decorateLogicIssue(Map<String, Object> raw, int index,
            String type, String title, String description) {
        String[] severity = logicSeverityOf(str(raw.get("severity")));
        List<Map<String, Object>> evidence = new ArrayList<>();
        List<String> evidenceTexts = new ArrayList<>();
        Object rawEvidence = raw.get("evidence");
        List<?> evidenceList = rawEvidence instanceof List<?> list ? list
                : (rawEvidence instanceof Map<?, ?> ? List.of(rawEvidence) : List.of());
        for (Object entry : evidenceList) {
            Map<String, Object> e = map(entry);
            String section = str(e.get("section"));
            String page = str(e.get("page"));
            String quote = str(e.get("quote"));
            if (section.isBlank() && page.isBlank() && quote.isBlank()) {
                continue;
            }
            String text = evidenceText(section, page, quote);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("section", section);
            row.put("page", page);
            row.put("quote", quote);
            row.put("text", text);
            evidence.add(row);
            evidenceTexts.add(text);
            if (evidence.size() >= 4) {
                break;
            }
        }
        Map<String, Object> issue = new LinkedHashMap<>();
        issue.put("issueId", str(raw.get("id")).isBlank() ? "L" + index : str(raw.get("id")));
        issue.put("type", type);
        issue.put("title", title.isBlank() ? description : title);
        issue.put("description", description.isBlank() ? title : description);
        issue.put("basis", str(raw.get("basis")));
        issue.put("suggestion", str(raw.get("suggestion")));
        issue.put("severity", severity[0]);
        issue.put("severityLabel", severity[1]);
        issue.put("severityRank", Integer.parseInt(severity[2]));
        issue.put("evidence", evidence);
        issue.put("evidenceText", String.join(" ｜ ", evidenceTexts));
        return issue;
    }

    private static String evidenceText(String section, String page, String quote) {
        return (section.isBlank() ? "" : section)
                + (page.isBlank() ? "" : (section.isBlank() ? "" : " · ") + "P" + page)
                + (quote.isBlank() ? "" : (section.isBlank() && page.isBlank() ? "" : "：") + quote);
    }

    private static String[] logicSeverityOf(String raw) {
        String value = raw == null ? "" : raw.trim();
        String lower = value.toLowerCase();
        if (value.contains("🔴") || value.contains("致命") || lower.contains("blocker")
                || lower.contains("critical") || lower.contains("fatal")) {
            return new String[]{"BLOCKER", "🔴 致命", "4"};
        }
        if (value.contains("🟠") || value.contains("严重") || lower.contains("high")
                || lower.contains("major")) {
            return new String[]{"HIGH", "🟠 严重", "3"};
        }
        if (value.contains("🟢") || value.contains("建议") || lower.contains("low")
                || lower.contains("minor") || lower.contains("suggest")) {
            return new String[]{"LOW", "🟢 建议", "1"};
        }
        return new String[]{"MEDIUM", "🟡 一般", "2"};
    }

    private static Map<String, Object> tenderProfile(Object raw) {
        Map<String, Object> source = map(raw);
        Map<String, Object> out = new LinkedHashMap<>();
        for (String key : List.of("tenderType", "procurementCategory", "evaluationMethod",
                "projectName", "budget", "matchingBasis")) {
            String value = str(source.get(key));
            if (!value.isBlank()) {
                out.put(key, value);
            }
        }
        return out;
    }

    private static List<Map<String, Object>> skippedItems(Map<String, Object> snapshot,
            Map<String, Object> checklistResult) {
        Set<String> ids = new LinkedHashSet<>();
        if (checklistResult.get("skippedItemIds") instanceof List<?> list) {
            for (Object id : list) {
                String value = str(id);
                if (!value.isBlank()) {
                    ids.add(value);
                }
            }
        }
        if (ids.isEmpty() || snapshot == null) {
            return List.of();
        }
        Map<String, Map<String, Object>> itemById = new LinkedHashMap<>();
        for (Map<String, Object> item : mapList(snapshot.get("items"))) {
            itemById.put(str(item.get("itemId")), item);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (String id : ids) {
            Map<String, Object> item = itemById.get(id);
            if (item == null) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("itemId", id);
            row.put("group", str(item.get("group")));
            row.put("clause", str(item.get("clause")));
            row.put("content", str(item.get("content")));
            row.put("consequence", str(item.get("consequence")));
            out.add(row);
        }
        return out;
    }

    private static Map<String, Object> decorate(Map<String, Object> raw) {
        String verdict = str(raw.get("verdict"));
        if (!List.of("hit", "miss", "na", "unjudged").contains(verdict)) {
            verdict = "unjudged";
        }
        String group = str(raw.get("group"));
        String consequence = str(raw.get("consequence"));
        String[] severity = severityOf(consequence);
        String[] category = categoryOf(group);
        Map<String, Object> content = parseContent(str(raw.get("content")));
        Map<String, Object> evidence = map(raw.get("evidence"));
        String quote = str(evidence.get("quote"));
        String section = str(evidence.get("section"));
        String page = str(evidence.get("page"));
        String evidenceText = (section.isBlank() ? "" : section)
                + (page.isBlank() ? "" : (section.isBlank() ? "" : " · ") + "P" + page)
                + (quote.isBlank() ? "" : (section.isBlank() && page.isBlank() ? "" : "：") + quote);

        Map<String, Object> item = new LinkedHashMap<>();
        item.put("itemId", str(raw.get("itemId")));
        item.put("group", group);
        item.put("category", category[0]);
        item.put("categoryLabel", category[1]);
        item.put("clause", str(raw.get("clause")));
        item.put("content", str(raw.get("content")));
        item.put("issue", content.get("issue"));
        item.put("basis", content.get("basis"));
        item.put("advice", content.get("advice"));
        item.put("consequence", consequence);
        item.put("severity", severity[0]);
        item.put("severityLabel", severity[1]);
        item.put("severityRank", Integer.parseInt(severity[2]));
        item.put("verdict", verdict);
        item.put("verdictLabel", verdictLabel(verdict));
        item.put("statusKey", switch (verdict) {
            case "hit" -> "violation";
            case "miss" -> "pass";
            case "na" -> "na";
            default -> "pending";
        });
        item.put("note", str(raw.get("note")));
        item.put("evidenceSection", section);
        item.put("evidencePage", page);
        item.put("evidenceQuote", quote);
        item.put("evidenceText", evidenceText);
        return item;
    }

    private static Map<String, Object> parseContent(String content) {
        String issue = "";
        String basis = "";
        String advice = "";
        for (String part : content.split("；")) {
            String piece = part.trim();
            if (piece.isEmpty()) {
                continue;
            }
            if (piece.startsWith("依据：") || piece.startsWith("判定：") || piece.startsWith("判定标准：")
                    || piece.startsWith("校验规则：") || piece.startsWith("缺失后果：")
                    || piece.startsWith("后果预测：")) {
                basis = basis.isEmpty() ? piece : basis + "；" + piece;
            } else if (piece.startsWith("整改：") || piece.startsWith("补充建议：")
                    || piece.startsWith("修正原则：") || piece.startsWith("规避建议：")) {
                if (advice.isEmpty()) {
                    advice = piece;
                }
            } else if (issue.isEmpty()) {
                issue = piece;
            }
        }
        if (issue.isEmpty()) {
            issue = content;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("issue", issue);
        out.put("basis", basis);
        out.put("advice", advice);
        return out;
    }

    private static List<Map<String, Object>> categorySummary(List<Map<String, Object>> findings) {
        Map<String, int[]> counts = new LinkedHashMap<>();
        String[][] order = {
                {"compliance", "合规性"}, {"completeness", "完整性"},
                {"logic", "逻辑一致性"}, {"risk", "风险性"}, {"other", "其他"}};
        for (String[] meta : order) {
            counts.put(meta[0], new int[3]);
        }
        for (Map<String, Object> f : findings) {
            int[] c = counts.computeIfAbsent(str(f.get("category")), k -> new int[3]);
            c[0]++;
            if ("hit".equals(f.get("verdict"))) {
                c[1]++;
            } else if ("unjudged".equals(f.get("verdict"))) {
                c[2]++;
            }
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (String[] meta : order) {
            int[] c = counts.get(meta[0]);
            if (c[0] == 0) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("category", meta[0]);
            row.put("label", meta[1]);
            row.put("total", c[0]);
            row.put("violations", c[1]);
            row.put("unjudged", c[2]);
            rows.add(row);
        }
        return rows;
    }

    private static int countSeverity(List<Map<String, Object>> violations, String severity) {
        return (int) violations.stream().filter(v -> severity.equals(v.get("severity"))).count();
    }

    private static String[] severityOf(String consequence) {
        if (consequence.contains("🔴") || consequence.contains("致命")) {
            return new String[]{"BLOCKER", "🔴 致命", "4"};
        }
        if (consequence.contains("🟠") || consequence.contains("严重")) {
            return new String[]{"HIGH", "🟠 严重", "3"};
        }
        if (consequence.contains("🟡") || consequence.contains("一般")) {
            return new String[]{"MEDIUM", "🟡 一般", "2"};
        }
        if (consequence.contains("🟢") || consequence.contains("建议")) {
            return new String[]{"LOW", "🟢 建议", "1"};
        }
        return new String[]{"UNKNOWN", "未分级", "0"};
    }

    private static String[] categoryOf(String group) {
        if (group.startsWith("合规")) {
            return new String[]{"compliance", "合规性"};
        }
        if (group.startsWith("完整性")) {
            return new String[]{"completeness", "完整性"};
        }
        if (group.startsWith("逻辑")) {
            return new String[]{"logic", "逻辑一致性"};
        }
        if (group.startsWith("风险")) {
            return new String[]{"risk", "风险性"};
        }
        return new String[]{"other", "其他"};
    }

    private static String verdictLabel(String verdict) {
        return switch (verdict) {
            case "hit" -> "存在违规/风险";
            case "miss" -> "未发现";
            case "na" -> "不适用";
            default -> "未判定";
        };
    }

    private BidDocumentView selectDocument(List<BidDocumentView> docs,
            Map<String, Map<String, Object>> latest, Map<String, Object> checklist, String requestedId) {
        String wanted = requestedId == null ? "" : requestedId.trim();
        if (!wanted.isEmpty()) {
            for (BidDocumentView doc : docs) {
                if (doc.documentId().equals(wanted)) {
                    return doc;
                }
            }
            throw new IllegalArgumentException("所选招标文件不在当前项目中");
        }
        if (checklist != null) {
            String profileId = str(checklist.get("profileId"));
            int version = intValue(checklist.get("version"));
            for (BidDocumentView doc : docs) {
                Map<String, Object> task = latest.get(doc.documentId());
                if (task == null || !"COMPLETED".equals(task.get("state"))) {
                    continue;
                }
                Map<String, Object> ck = map(map(task.get("result")).get("checklist"));
                if (profileId.equals(str(ck.get("profileId"))) && version == intValue(ck.get("version"))
                        && !mapList(ck.get("findings")).isEmpty()) {
                    return doc;
                }
            }
        }
        for (BidDocumentView doc : docs) {
            if ("PARSED".equalsIgnoreCase(doc.parseStatus())) {
                return doc;
            }
        }
        return docs.get(0);
    }

    private List<Map<String, Object>> documentRows(List<BidDocumentView> docs,
            Map<String, Map<String, Object>> latest, Map<String, Object> checklist) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (BidDocumentView doc : docs) {
            Map<String, Object> row = new LinkedHashMap<>(doc.toMap());
            Map<String, Object> task = latest.get(doc.documentId());
            row.put("taskId", task == null ? null : task.get("taskId"));
            row.put("taskState", task == null ? null : stateLabel(str(task.get("state"))));
            boolean checked = false;
            if (task != null && "COMPLETED".equals(task.get("state")) && checklist != null) {
                Map<String, Object> taskResult = map(task.get("result"));
                Map<String, Object> ck = map(taskResult.get("checklist"));
                checked = str(checklist.get("profileId")).equals(str(ck.get("profileId")))
                        && intValue(checklist.get("version")) == intValue(ck.get("version"))
                        && (taskResult.containsKey("logicIssues") || ck.containsKey("logicIssues"));
            }
            row.put("checked", checked);
            rows.add(row);
        }
        return rows;
    }

    private Map<String, Object> checklistInfo(String tenantId, Map<String, Object> snapshot) {
        if (snapshot == null) {
            return null;
        }
        String profileId = str(snapshot.get("profileId"));
        String profileName = "";
        try {
            profileName = str(annotations.get(tenantId, profileId).get("name"));
        } catch (RuntimeException ignored) {
            profileName = "";
        }
        List<?> items = snapshot.get("items") instanceof List<?> list ? list : List.of();
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("profileId", profileId);
        info.put("profileName", profileName);
        info.put("version", snapshot.get("version"));
        info.put("matchedBy", snapshot.get("matchedBy"));
        info.put("matchedByLabel", switch (str(snapshot.get("matchedBy"))) {
            case "PROJECT" -> "项目绑定清单";
            case "ENTERPRISE_RANGE" -> "企业金额区间清单";
            case "DEFAULT" -> "租户默认清单";
            case "EXPLICIT" -> "指定清单";
            default -> "启用清单";
        });
        info.put("itemCount", items.size());
        return info;
    }

    private static Map<String, Object> taskInfo(Map<String, Object> latestTask) {
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("taskId", str(latestTask.get("taskId")));
        task.put("state", str(latestTask.get("state")));
        task.put("stateLabel", stateLabel(str(latestTask.get("state"))));
        task.put("errorCode", str(latestTask.get("errorCode")));
        task.put("createdAt", str(latestTask.get("createdAt")));
        task.put("stateChangedAt", str(latestTask.get("stateChangedAt")));
        return task;
    }

    private static Map<String, Object> state(Map<String, Object> out, String code, String label,
            String message) {
        out.put("state", code);
        out.put("stateLabel", label);
        out.put("stateMessage", message);
        return out;
    }

    private static String stateLabel(String state) {
        return switch (state == null ? "" : state) {
            case "CREATED" -> "已创建";
            case "QUEUED" -> "排队中";
            case "RUNNING" -> "运行中";
            case "DELEGATING" -> "执行中";
            case "WAITING_APPROVAL" -> "待审批";
            case "COMPLETED" -> "已完成";
            case "FAILED" -> "失败";
            case "CANCELLED" -> "已取消";
            case "TIMEOUT" -> "超时";
            default -> state == null || state.isBlank() ? "未检查" : state;
        };
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static int intValue(Object value) {
        if (value instanceof Number n) {
            return n.intValue();
        }
        if (value == null) {
            return 0;
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static Map<String, Object> map(Object raw) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (raw instanceof Map<?, ?> m) {
            for (Map.Entry<?, ?> e : m.entrySet()) {
                out.put(String.valueOf(e.getKey()), e.getValue());
            }
        }
        return out;
    }

    private static List<Map<String, Object>> mapList(Object raw) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?>) {
                    out.add(map(item));
                }
            }
        }
        return out;
    }
}
