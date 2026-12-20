package com.inloe.poc.bid.flow;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** 评标报告 HTML 渲染：只读展示，所有动态文本转义输出。 */
public final class BidEvalFlowReport {

    private BidEvalFlowReport() {
    }

    public static String html(Map<String, Object> report) {
        Map<String, Object> data = report == null ? Map.of() : report;
        List<Map<String, Object>> bidders = mapList(data.get("bidders"));
        List<Map<String, Object>> matrix = mapList(data.get("matrix"));
        List<Map<String, Object>> gateMatrix = mapList(data.get("gateMatrix"));
        List<Map<String, Object>> pending = mapList(data.get("pendingReview"));
        Map<String, Object> rubric = map(data.get("rubric"));
        List<Map<String, Object>> items = mapList(rubric.get("items"));
        List<Map<String, Object>> gates = mapList(rubric.get("gateClauses"));

        StringBuilder sb = new StringBuilder();
        sb.append("<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
                .append("<title>评标报告 · ").append(esc(str(data.get("flowName")))).append("</title>")
                .append("<style>")
                .append("body{font-family:-apple-system,BlinkMacSystemFont,'PingFang SC','Microsoft YaHei',sans-serif;")
                .append("margin:0;padding:28px 34px;color:#1F2A44;background:#F6F8FC;line-height:1.55;}")
                .append("h1{font-size:22px;margin:0 0 6px;}h2{font-size:15px;margin:22px 0 10px;}")
                .append(".sub{color:#61708A;font-size:12.5px;margin:0 0 14px;}")
                .append(".card{background:#fff;border:1px solid #E3E9F3;border-radius:12px;padding:16px 18px;margin-bottom:16px;}")
                .append(".metrics{display:flex;flex-wrap:wrap;gap:22px;margin:12px 0 4px;}")
                .append(".metric .k{font-size:11px;color:#7A879E;}.metric .v{font-size:21px;font-weight:650;}")
                .append("table{width:100%;border-collapse:collapse;font-size:12.5px;}")
                .append("th,td{border-bottom:1px solid #E8EDF5;padding:8px 9px;text-align:left;vertical-align:top;}")
                .append("th{background:#F3F6FB;color:#4A5872;font-weight:600;white-space:nowrap;}")
                .append(".hint{color:#7A879E;font-size:11.5px;margin-top:3px;}")
                .append(".badge{display:inline-block;border-radius:999px;padding:1px 8px;font-size:11px;background:#EEF2F9;color:#4A5872;}")
                .append(".ok{background:#E4F7F0;color:#15966B;}.warn{background:#FFF4E6;color:#B26A00;}")
                .append(".bad{background:#FFF0F0;color:#DC6262;}.run{background:#EAF0FF;color:#2A55C9;}")
                .append(".disclaimer{margin-top:16px;padding:11px 14px;border-radius:10px;background:#FFF8E8;color:#7A4E08;font-size:12.5px;}")
                .append(".banner{background:#FFF0F0;color:#8F2A20;padding:10px 13px;border-radius:10px;margin-bottom:14px;font-size:12.5px;}")
                .append("</style></head><body>");

        sb.append("<h1>").append(esc(str(data.get("flowName")))).append(" · 评标报告</h1>")
                .append("<p class=\"sub\">项目：").append(esc(str(data.get("projectName"))))
                .append("（").append(esc(str(data.get("projectId")))).append("） · 流程：")
                .append(esc(str(data.get("flowId")))).append(" · 生成时间：")
                .append(esc(str(data.get("generatedAt")))).append("</p>");
        Object disclaimer = data.get("disclaimer");
        if (disclaimer != null && !String.valueOf(disclaimer).isBlank()) {
            sb.append("<div class=\"banner\">").append(esc(String.valueOf(disclaimer))).append("</div>");
        }
        sb.append("<div class=\"card\"><div class=\"metrics\">")
                .append(metric("投标人", bidders.size()))
                .append(metric("评分项", items.size()))
                .append(metric("门槛条款", gates.size()))
                .append(metric("满分", fmt(dbl(rubric.get("totalMaxScore")))))
                .append(metric("待复核", pending.size()))
                .append("</div><div class=\"hint\">评分表来源：")
                .append(esc(str(rubric.get("source"))))
                .append(" · 确认人：").append(esc(str(rubric.get("confirmedByName"))))
                .append(" · 确认时间：").append(esc(str(rubric.get("confirmedAt"))))
                .append(" · 编排方法：").append(esc(str(data.get("method"))))
                .append("</div></div>");

        sb.append("<div class=\"card\"><h2>投标人排名与得分汇总</h2>");
        sb.append("<table><thead><tr><th>排名</th><th>投标人</th><th>标书类型</th><th>门槛核查</th>")
                .append("<th>AI 建议总分</th><th>满分</th><th>评分项</th><th>待复核</th><th>结论分布</th></tr></thead><tbody>");
        if (bidders.isEmpty()) {
            sb.append("<tr><td colspan=\"9\" class=\"hint\">暂无投标人评分结果</td></tr>");
        }
        for (Map<String, Object> b : bidders) {
            String gateStatus = str(b.get("gateStatus"));
            sb.append("<tr><td>").append(esc(str(b.get("rank"))))
                    .append("</td><td><b>").append(esc(str(b.get("subject")))).append("</b></td><td>")
                    .append(esc(str(b.get("kind")))).append("</td><td><span class=\"badge ")
                    .append(gateClass(gateStatus)).append("\">")
                    .append(esc(str(b.get("gateStatusLabel")))).append("</span></td><td><b>")
                    .append(fmt(dbl(b.get("aiScore")))).append("</b>")
                    .append("</td><td>").append(fmt(dbl(b.get("maxScore"))))
                    .append("</td><td>").append(esc(str(b.get("itemCount"))))
                    .append("</td><td>").append(esc(str(b.get("needsReviewCount"))))
                    .append("</td><td class=\"hint\">").append(esc(verdictSummary(b.get("verdictCounts"))))
                    .append("</td></tr>");
        }
        sb.append("</tbody></table></div>");

        sb.append("<div class=\"card\"><h2>评分项矩阵</h2>");
        sb.append("<table><thead><tr><th>评分项</th><th>满分</th>");
        for (Map<String, Object> b : bidders) {
            sb.append("<th>").append(esc(str(b.get("subject")))).append("</th>");
        }
        sb.append("</tr></thead><tbody>");
        if (matrix.isEmpty()) {
            sb.append("<tr><td colspan=\"").append(2 + bidders.size())
                    .append("\" class=\"hint\">暂无评分项</td></tr>");
        }
        for (Map<String, Object> row : matrix) {
            sb.append("<tr><td><b>").append(esc(str(row.get("name"))))
                    .append("</b><div class=\"hint\">").append(esc(str(row.get("itemId")))).append("</div></td><td>")
                    .append(fmt(dbl(row.get("maxScore")))).append("</td>");
            Map<String, Object> results = map(row.get("results"));
            for (Map<String, Object> b : bidders) {
                Map<String, Object> cell = map(results.get(str(b.get("subject"))));
                if (cell.isEmpty()) {
                    sb.append("<td class=\"hint\">—</td>");
                    continue;
                }
                sb.append("<td><span class=\"badge ").append(verdictClass(cell.get("verdict")))
                        .append("\">").append(esc(str(cell.get("verdictLabel")))).append("</span> ")
                        .append("<b>").append(fmt(dbl(cell.get("suggestedScore")))).append("</b> 分");
                if (Boolean.TRUE.equals(cell.get("needsReview"))) {
                    sb.append(" <span class=\"badge warn\">待复核</span>");
                }
                String reason = str(cell.get("reason"));
                if (!reason.isBlank()) {
                    sb.append("<div class=\"hint\">").append(esc(reason)).append("</div>");
                }
                String evidence = joinList(cell.get("evidenceBlockIds"));
                if (!evidence.isBlank()) {
                    sb.append("<div class=\"hint\">证据块：").append(esc(evidence)).append("</div>");
                }
                sb.append("</td>");
            }
            sb.append("</tr>");
        }
        sb.append("</tbody></table></div>");

        sb.append("<div class=\"card\"><h2>门槛条款核查矩阵</h2>");
        sb.append("<table><thead><tr><th>门槛条款</th><th>类别</th>");
        for (Map<String, Object> b : bidders) {
            sb.append("<th>").append(esc(str(b.get("subject")))).append("</th>");
        }
        sb.append("</tr></thead><tbody>");
        if (gateMatrix.isEmpty()) {
            sb.append("<tr><td colspan=\"").append(2 + bidders.size())
                    .append("\" class=\"hint\">暂无门槛条款</td></tr>");
        }
        for (Map<String, Object> row : gateMatrix) {
            sb.append("<tr><td><b>").append(esc(str(row.get("clauseId")))).append("</b> ")
                    .append(esc(str(row.get("text")))).append("</td><td>")
                    .append(esc(str(row.get("category")))).append("</td>");
            Map<String, Object> results = map(row.get("results"));
            for (Map<String, Object> b : bidders) {
                Map<String, Object> cell = map(results.get(str(b.get("subject"))));
                if (cell.isEmpty()) {
                    sb.append("<td class=\"hint\">—</td>");
                    continue;
                }
                sb.append("<td><span class=\"badge ").append(gateClass(str(cell.get("verdict"))))
                        .append("\">").append(esc(str(cell.get("verdictLabel")))).append("</span>");
                if (Boolean.TRUE.equals(cell.get("needsReview"))) {
                    sb.append(" <span class=\"badge warn\">待复核</span>");
                }
                String reason = str(cell.get("reason"));
                if (!reason.isBlank()) {
                    sb.append("<div class=\"hint\">").append(esc(reason)).append("</div>");
                }
                sb.append("</td>");
            }
            sb.append("</tr>");
        }
        sb.append("</tbody></table></div>");

        sb.append("<div class=\"card\"><h2>待人工复核清单</h2>");
        sb.append("<table><thead><tr><th>投标人</th><th>类型</th><th>评分项 / 门槛</th>")
                .append("<th>结论</th><th>说明</th></tr></thead><tbody>");
        if (pending.isEmpty()) {
            sb.append("<tr><td colspan=\"5\" class=\"hint\">无待复核项</td></tr>");
        }
        for (Map<String, Object> p : pending) {
            sb.append("<tr><td>").append(esc(str(p.get("subject")))).append("</td><td>")
                    .append("gate".equals(str(p.get("type"))) ? "门槛" : "评分项").append("</td><td>")
                    .append(esc(str(p.get("name")))).append("</td><td><span class=\"badge ")
                    .append(verdictClass(p.get("verdict"))).append("\">")
                    .append(esc(str(p.get("verdictLabel")))).append("</span></td><td class=\"hint\">")
                    .append(esc(str(p.get("reason")))).append("</td></tr>");
        }
        sb.append("</tbody></table></div>");
        sb.append("</body></html>");
        return sb.toString();
    }

    private static String metric(String label, Object value) {
        return "<div class=\"metric\"><div class=\"k\">" + esc(label) + "</div><div class=\"v\">"
                + esc(str(value)) + "</div></div>";
    }

    private static String verdictSummary(Object value) {
        Map<String, Object> counts = map(value);
        if (counts.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        appendCount(sb, "满足", counts.get("met"));
        appendCount(sb, "部分", counts.get("partial"));
        appendCount(sb, "不满足", counts.get("not_met"));
        appendCount(sb, "未找到", counts.get("not_found"));
        appendCount(sb, "待复核", counts.get("uncertain"));
        return sb.toString();
    }

    private static void appendCount(StringBuilder sb, String label, Object value) {
        long n = (long) dbl(value);
        if (n <= 0) {
            return;
        }
        if (sb.length() > 0) {
            sb.append(" · ");
        }
        sb.append(label).append(' ').append(n);
    }

    private static String joinList(Object value) {
        if (value instanceof List<?> list) {
            StringBuilder sb = new StringBuilder();
            for (Object item : list) {
                if (item == null) {
                    continue;
                }
                if (sb.length() > 0) {
                    sb.append("、");
                }
                sb.append(String.valueOf(item));
            }
            return sb.toString();
        }
        return "";
    }

    private static String verdictClass(Object verdict) {
        return switch (verdict == null ? "" : String.valueOf(verdict)) {
            case "met", "verified" -> "ok";
            case "partial", "uncertain" -> "warn";
            case "not_met", "not_found", "failed" -> "bad";
            default -> "";
        };
    }

    private static String gateClass(String status) {
        return switch (status == null ? "" : status) {
            case "pass", "verified" -> "ok";
            case "fail", "failed" -> "bad";
            case "uncertain" -> "warn";
            default -> "";
        };
    }

    private static Map<String, Object> map(Object value) {
        return value instanceof Map<?, ?> m ? cast(m) : Map.of();
    }

    private static List<Map<String, Object>> mapList(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        java.util.ArrayList<Map<String, Object>> out = new java.util.ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> m) {
                out.add(cast(m));
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Map<?, ?> map) {
        return (Map<String, Object>) map;
    }

    private static double dbl(Object value) {
        if (value instanceof Number n) {
            return n.doubleValue();
        }
        if (value instanceof String s) {
            try {
                return Double.parseDouble(s.trim());
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }

    private static String fmt(double value) {
        if (value == Math.rint(value)) {
            return String.valueOf((long) value);
        }
        return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static String esc(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }
}
