package com.inloe.poc.bid.score;

import com.inloe.poc.bid.BidConstants;
import com.inloe.poc.bid.response.BidEvidenceBlock;
import com.inloe.poc.bid.response.BidResponseJudge;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 评分项测算辅助表：识别满分并定位投标证据，但不自动赋分。
 * 排序类、报价类必须横向比较多家投标人，系统只给「需人工」提示，避免把文本线索当成得分。
 */
public final class BidScoreSheet {

    public static final String METHOD = "评分项满分识别 × 投标人成套文本层证据定位（辅助表，不自动赋分）";

    /** 条款末尾常带「0-5 5」这种区间+满分写法。 */
    private static final Pattern RANGE_TAIL = Pattern.compile(
            "(\\d+(?:\\.\\d+)?)\\s*[-—~～]\\s*(\\d+(?:\\.\\d+)?)\\s+(\\d+(?:\\.\\d+)?)\\s*$");
    private static final Pattern MAX_GET = Pattern.compile("最多(?:可)?得\\s*(\\d+(?:\\.\\d+)?)\\s*分");
    private static final Pattern FULL = Pattern.compile("满分(?:分值)?\\s*(\\d+(?:\\.\\d+)?)\\s*分");
    private static final Pattern HIGHEST = Pattern.compile("最高(?:可)?得?\\s*(\\d+(?:\\.\\d+)?)\\s*分");
    private static final Pattern TOTAL = Pattern.compile("总分\\s*(\\d+(?:\\.\\d+)?)\\s*分");
    private static final Pattern RANKING = Pattern.compile("排序|基准价|横向比较|价格得分|综合评定");

    private BidScoreSheet() {
    }

    public static Double maxScore(Map<String, Object> clause) {
        String text = join(str(clause.get("title")), str(clause.get("body")));
        Matcher m = RANGE_TAIL.matcher(text.strip());
        if (m.find()) {
            return Double.parseDouble(m.group(3));
        }
        for (Pattern p : List.of(MAX_GET, FULL, HIGHEST, TOTAL)) {
            m = p.matcher(text);
            Double best = null;
            while (m.find()) {
                double v = Double.parseDouble(m.group(1));
                if (best == null || v > best) {
                    best = v;
                }
            }
            if (best != null) {
                return best;
            }
        }
        return null;
    }

    public static List<Map<String, Object>> sheet(List<Map<String, Object>> clauses,
            List<BidEvidenceBlock> blocks, Map<String, String> docNames, String subject) {
        Map<String, String> names = docNames == null ? Map.of() : docNames;
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> clause : clauses) {
            BidResponseJudge.ClauseAnchors anchors = BidResponseJudge.clauseAnchors(clause);
            List<BidResponseJudge.Evidence> evidence =
                    BidResponseJudge.collectEvidence(anchors, blocks);
            Map<String, Object> judged = BidResponseJudge.judge(clause, anchors, evidence, names, subject);
            String verdict = str(judged.get("verdict"));
            Double max = maxScore(clause);
            boolean ranking = RANKING.matcher(join(str(clause.get("title")), str(clause.get("body")))).find();

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("clauseId", clause.get("clauseId"));
            row.put("code", clause.get("code"));
            row.put("title", clause.get("title"));
            row.put("locator", clause.get("locator"));
            row.put("maxScore", max);
            row.put("ranking", ranking);
            row.put("verdict", verdict);
            row.put("verdictLabel", BidConstants.VERDICT_LABELS.getOrDefault(verdict, verdict));
            row.put("confidence", judged.get("confidence"));
            row.put("evidence", judged.get("evidence"));
            row.put("limitation", judged.get("limitation"));
            row.put("suggestion", suggestion(verdict, max, ranking));
            rows.add(row);
        }
        return rows;
    }

    private static String suggestion(String verdict, Double max, boolean ranking) {
        if ("not_applicable".equals(verdict)) {
            return "不适用：停用或排除审查条目，不参与赋分";
        }
        if (ranking) {
            return "需横向比较：排序／基准价／综合评定类" + (max == null ? "" : "（0–" + trim(max) + " 分）")
                    + "，须多家有效投标同场计算，系统不赋分";
        }
        if (max == null) {
            return "未识别分值：若该条实为资格／符合性评审，请先在「条款归口」改类别；确属评分项时人工补分值";
        }
        String range = "（0–" + trim(max) + " 分）";
        return switch (verdict) {
            case "supported" -> "有响应线索" + range + "：按评分规则人工赋分，并核对所引附件是否齐备";
            case "suspect" -> "证据存在冲突" + range + "：人工核定以哪份文件为准后再赋分";
            case "violated" -> "文本层显示不满足" + range + "：人工核定，通常按 0 分或按规则扣分";
            default -> "未见证据线索" + range + "：人工核对扫描件／另册附件后赋分；未检出≠0 分";
        };
    }

    private static String trim(double value) {
        return value == Math.rint(value) ? String.valueOf((long) value) : String.valueOf(value);
    }

    private static String join(String a, String b) {
        if (a == null || a.isBlank()) {
            return b == null ? "" : b;
        }
        if (b == null || b.isBlank()) {
            return a;
        }
        return a + " " + b;
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
