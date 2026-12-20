package com.inloe.poc.bid;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 事前审核策略：复用条款归口的十类要求作为需求底账，把五档结论映射为
 * 严重度（废标阻断/高风险/一般/优化）与可执行的修改建议。
 */
public final class BidPrecheckPolicy {

    public static final String CHECK_CLAUSE_RESPONSE = "A05";
    public static final String CHECK_DOC_AVAILABILITY = "P01";
    public static final String METHOD_DOC_AVAILABILITY = "文件可用性检查（解析状态与证据池准入）";
    public static final String RULE_DOC_AVAILABILITY = "P01 文件可用性：投标/报价文件须解析成功并进入文本层证据池";

    private BidPrecheckPolicy() {
    }

    public static String severityForCategory(String category) {
        String cat = category == null ? "" : category.trim();
        return switch (cat) {
            case "disqualify" -> "BLOCKER";
            case "qualification", "mandatory" -> "HIGH";
            case "format", "drafting", "scoring" -> "MEDIUM";
            default -> "LOW";
        };
    }

    public static String severityLabel(String severity) {
        return BidConstants.SEVERITY_LABELS.getOrDefault(severity, severity == null ? "" : severity);
    }

    public static boolean isIssue(String verdict) {
        return "violated".equals(verdict) || "suspect".equals(verdict) || "insufficient".equals(verdict);
    }

    public static String suggestion(String category, String verdict) {
        String cat = category == null ? "" : category.trim();
        return switch (verdict == null ? "" : verdict) {
            case "supported" -> "已有文件证据支持满足；仍建议人工抽查原件、页码与签章一致性。";
            case "violated" -> switch (cat) {
                case "disqualify" -> "命中废标红线：立即核对否决条款原文，评估补充/更正或澄清的可行性并留存处理记录。";
                case "qualification" -> "补齐或更正资格证明文件，核对主体名称、有效期、证照范围与盖章是否一致。";
                case "mandatory" -> "按硬性响应条款逐项补齐内容，并在对应章节标注条款编号与页码。";
                case "format" -> "按招标文件格式与签署盖章要求修正标书后重新生成并上传。";
                case "drafting" -> "按编制要求调整目录、装订、份数、密封或递交安排。";
                case "scoring" -> "补充对应评分项证明材料并标注页码，提升评分项覆盖与得分证据。";
                case "technical" -> "对照技术条款补充参数响应、偏离说明或技术方案。";
                default -> "核对条款原文并纠正不满足项，补充对应证据后重跑审核。";
            };
            case "suspect" -> "存在疑似偏差：请复核原文与证据，确属偏差则按条款要求补齐或更正；非偏差请在复核备注中说明。";
            case "insufficient" -> switch (cat) {
                case "qualification" -> "资格证照类要求未在文本层找到有效证据：补充证照扫描件/附件并提供可检索文本层，或在目录中标注对应页码后重跑。";
                case "format" -> "格式/签署类要求未见有效证据：核对目录、签署盖章页与格式附件是否完整上传并解析。";
                case "scoring" -> "评分项未定位到响应证据：补充对应证明材料并标注页码，避免评分项覆盖缺失。";
                case "disqualify" -> "废标红线条款未确认到响应证据：优先人工核对否决项，确认不存在否决情形或补充说明。";
                default -> "未在文本层定位到有效证据：请补充对应章节/附件，确认投标文件完整上传；扫描件需提供文本层后重跑。";
            };
            case "not_applicable" -> "条款不适用或已排除，无需响应。";
            default -> "请人工核对条款响应情况。";
        };
    }

    /** 为 A05 条目补类别、严重度与修改建议，返回同一批条目供统一写入 bid_finding。 */
    public static List<Map<String, Object>> enrichClauseFindings(List<Map<String, Object>> items,
            List<Map<String, Object>> baseline) {
        Map<String, Map<String, Object>> byId = new LinkedHashMap<>();
        for (Map<String, Object> clause : baseline) {
            Object id = clause.get("clauseId");
            if (id != null) {
                byId.put(String.valueOf(id), clause);
            }
        }
        List<Map<String, Object>> out = new ArrayList<>();
        if (items == null) {
            return out;
        }
        for (Map<String, Object> item : items) {
            Map<String, Object> row = new LinkedHashMap<>(item);
            Map<String, Object> clause = byId.get(String.valueOf(item.get("clauseId")));
            String category = clause == null ? "" : str(clause.get("category"));
            if (category.isBlank()) {
                category = "other";
            }
            row.put("category", category);
            row.put("severity", severityForCategory(category));
            row.put("suggestion", suggestion(category, str(item.get("verdict"))));
            out.add(row);
        }
        return out;
    }

    /** 未解析成功的投标/报价文件产生 P01 文件可用性问题，不进入 A05 证据池。 */
    public static List<Map<String, Object>> documentAvailabilityFindings(List<BidDocumentView> pool, String subject) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (pool == null) {
            return out;
        }
        for (BidDocumentView doc : pool) {
            if ("PARSED".equalsIgnoreCase(doc.parseStatus())) {
                continue;
            }
            String status = doc.parseStatus() == null || doc.parseStatus().isBlank() ? "UNKNOWN" : doc.parseStatus();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("documentId", doc.documentId());
            item.put("subject", subject);
            item.put("checkCode", CHECK_DOC_AVAILABILITY);
            item.put("verdict", "suspect");
            item.put("severity", "HIGH");
            item.put("suggestion", "重新上传并解析「" + doc.filename() + "」；确认文件可正常解析且文本层可用后重跑事前审核。");
            item.put("evidence", "文件「" + doc.filename() + "」（" + doc.kind() + "）当前解析状态为 "
                    + status + "，未进入条款响应证据池，本册要求可能漏检。");
            item.put("method", METHOD_DOC_AVAILABILITY);
            item.put("ruleRef", RULE_DOC_AVAILABILITY);
            item.put("limitation", "该文件未解析成功，A05 条款响应结论未覆盖其内容；解析完成后需重跑。");
            item.put("status", "open");
            out.add(item);
        }
        return out;
    }

    /** 按四档严重度汇总问题条目（supported / not_applicable 不计入问题）。 */
    public static List<Map<String, Object>> bySeverity(List<Map<String, Object>> items) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String sev : BidConstants.SEVERITIES) {
            counts.put(sev, 0);
        }
        if (items != null) {
            for (Map<String, Object> item : items) {
                if (!isIssue(str(item.get("verdict")))) {
                    continue;
                }
                String sev = str(item.get("severity"));
                if (counts.containsKey(sev)) {
                    counts.merge(sev, 1, Integer::sum);
                }
            }
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (String sev : BidConstants.SEVERITIES) {
            out.add(Map.of("severity", sev, "label", severityLabel(sev), "count", counts.get(sev)));
        }
        return out;
    }

    /** 从 [{"severity":"BLOCKER","label":"废标阻断","count":2}] 取指定档位数量。 */
    public static int severityCount(Object bySeverity, String severity) {
        if (bySeverity instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> row && severity.equals(String.valueOf(row.get("severity")))) {
                    Object count = row.get("count");
                    return count instanceof Number n ? n.intValue() : 0;
                }
            }
        }
        return 0;
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
