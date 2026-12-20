package com.inloe.poc.bid;

import java.util.List;
import java.util.Map;

/** 事前审核报告 HTML：服务端渲染、全字段转义，可直接另存或打印为 PDF。 */
public final class BidPrecheckReport {

    private BidPrecheckReport() {
    }

    public static String html(Map<String, Object> report) {
        Map<String, Object> summary = map(report.get("summary"));
        StringBuilder sb = new StringBuilder();
        sb.append("<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
                .append("<title>投标文件事前审核报告 · ").append(esc(str(report.get("subject"))))
                .append("</title><style>")
                .append("body{margin:0;background:#f4f6fa;color:#1d2433;font:14px/1.65 -apple-system,BlinkMacSystemFont,'Segoe UI','PingFang SC','Microsoft YaHei',sans-serif}")
                .append(".wrap{max-width:1180px;margin:0 auto;padding:28px 20px 48px}")
                .append(".card{background:#fff;border:1px solid #e5eaf2;border-radius:14px;padding:20px 22px;margin:0 0 16px;box-shadow:0 4px 16px rgba(24,40,72,.05)}")
                .append("h1{font-size:23px;margin:0 0 6px}h2{font-size:17px;margin:0 0 12px}")
                .append(".sub,.hint{color:#6b7688;font-size:13px}.metrics{display:grid;grid-template-columns:repeat(auto-fit,minmax(150px,1fr));gap:12px;margin:14px 0}")
                .append(".metric{border:1px solid #e5eaf2;border-radius:12px;padding:12px 14px;background:#fbfcfe}")
                .append(".metric .k{font-size:12px;color:#6b7688}.metric .v{font-size:24px;font-weight:700;margin:3px 0}")
                .append(".table-wrap{overflow-x:auto}table{width:100%;border-collapse:collapse;font-size:13px}")
                .append("th,td{padding:9px 10px;border-bottom:1px solid #edf0f5;text-align:left;vertical-align:top}")
                .append("th{background:#f7f9fc;color:#4a566a;font-weight:600;white-space:nowrap}")
                .append(".badge{display:inline-block;border-radius:999px;padding:2px 9px;font-size:12px;font-weight:600;white-space:nowrap}")
                .append(".badge.ok{background:#e8f7ee;color:#177245}.badge.warn{background:#fff4e0;color:#9a5b00}")
                .append(".badge.bad{background:#fdeaea;color:#b42318}.badge.run{background:#e9f0ff;color:#2457c5}")
                .append(".badge.muted{background:#eef1f5;color:#5c6676}")
                .append(".banner{border-radius:10px;padding:10px 14px;margin:12px 0;background:#fff8e7;border:1px solid #f5dfae;color:#7a5100}")
                .append(".disclaimer{color:#7a5100;font-size:12px}.meta{color:#6b7688;font-size:12px;margin-top:6px}")
                .append("@media print{body{background:#fff}.card{box-shadow:none;break-inside:avoid}.wrap{padding:0}}")
                .append("</style></head><body><div class=\"wrap\">");

        sb.append("<div class=\"card\"><h1>投标文件事前审核报告</h1>")
                .append("<div class=\"sub\">投标人：<b>").append(esc(str(report.get("subject"))))
                .append("</b> · 项目：").append(esc(str(report.get("projectId"))))
                .append(" · 生成时间：").append(esc(timeText(report.get("generatedAt"))))
                .append("</div><div class=\"meta\">方法：").append(esc(str(report.get("method"))))
                .append("</div><div class=\"banner disclaimer\">").append(esc(str(report.get("disclaimer"))))
                .append("</div>");

        sb.append("<div class=\"metrics\">")
                .append(metric("招标要求条款", str(summary.get("clausesTotal")), "来自统一条款归口"))
                .append(metric("已检查", str(summary.get("checked")), "已有 A05 结论"))
                .append(metric("待检查", str(summary.get("pending")), "尚未运行或未覆盖"))
                .append(metric("待复核问题", str(summary.get("pendingReview")), "open 状态"))
                .append("</div>");
        List<Map<String, Object>> bySeverity = list(report.get("bySeverity"));
        sb.append("<div class=\"metrics\">");
        for (String sev : BidConstants.SEVERITIES) {
            sb.append(metric(BidConstants.SEVERITY_LABELS.get(sev), String.valueOf(severityCount(bySeverity, sev)),
                    severityDesc(sev)));
        }
        sb.append("</div>");
        sb.append("<h2>五档结论分布</h2><div class=\"table-wrap\"><table><thead><tr><th>结论档位</th><th>数量</th></tr></thead><tbody>");
        for (Map<String, Object> row : list(report.get("byVerdict"))) {
            sb.append("<tr><td>").append(esc(str(row.get("label")))).append("</td><td><b>")
                    .append(esc(str(row.get("count")))).append("</b></td></tr>");
        }
        sb.append("</tbody></table></div></div>");

        List<Map<String, Object>> docIssues = list(report.get("docIssues"));
        if (!docIssues.isEmpty()) {
            sb.append("<div class=\"card\"><h2>文件可用性问题（P01）</h2><div class=\"table-wrap\"><table>")
                    .append("<thead><tr><th>文件</th><th>结论</th><th>严重度</th><th>证据</th><th>修改建议</th><th>状态</th></tr></thead><tbody>");
            for (Map<String, Object> row : docIssues) {
                sb.append("<tr><td>").append(esc(str(row.get("documentId")))).append("</td><td>")
                        .append(badge(str(row.get("verdictLabel")), verdictClass(str(row.get("verdict")))))
                        .append("</td><td>")
                        .append(badge(str(row.get("severityLabel")), severityClass(str(row.get("severity")))))
                        .append("</td><td>").append(esc(str(row.get("evidence")))).append("</td><td>")
                        .append(esc(str(row.get("suggestion")))).append("</td><td>")
                        .append(esc(statusLabel(str(row.get("status"))))).append("</td></tr>");
            }
            sb.append("</tbody></table></div></div>");
        }

        sb.append("<div class=\"card\"><h2>投标响应矩阵（招标要求 × 响应结论）</h2>")
                .append("<p class=\"hint\">要求底账来自统一条款归口；每行对应一条招标要求，"
                        + "响应/证据/结论/修改建议来自统一结论表 bid_finding（A05）。</p>")
                .append("<div class=\"table-wrap\"><table><thead><tr><th>招标要求</th><th>归口 / 主题</th>")
                .append("<th>结论</th><th>严重度</th><th>响应证据</th><th>修改建议</th><th>状态</th></tr></thead><tbody>");
        List<Map<String, Object>> rows = list(report.get("rows"));
        if (rows.isEmpty()) {
            sb.append("<tr><td colspan=\"7\" class=\"hint\">暂无启用招标条款：请先在项目文件解析招标文件并完成条款归口。</td></tr>");
        }
        for (Map<String, Object> row : rows) {
            sb.append("<tr><td style=\"min-width:220px\">");
            String code = str(row.get("code"));
            if (!code.isBlank()) {
                sb.append("<b>").append(esc(code)).append("</b> ");
            }
            sb.append(esc(str(row.get("title"))))
                    .append("<div class=\"hint\">").append(esc(str(row.get("body")))).append("</div>")
                    .append("<div class=\"hint\">").append(esc(str(row.get("locator")))).append("</div></td><td>")
                    .append(esc(str(row.get("categoryLabel")))).append("<div class=\"hint\">")
                    .append(esc(str(row.get("themeLabel")))).append("</div></td><td>")
                    .append(badge(str(row.get("verdictLabel")), verdictClass(str(row.get("verdict")))))
                    .append("</td><td>")
                    .append(badge(str(row.get("severityLabel")), severityClass(str(row.get("severity")))))
                    .append("</td><td style=\"min-width:220px\">").append(esc(str(row.get("evidence"))))
                    .append("<div class=\"hint\">").append(esc(str(row.get("limitation")))).append("</div></td><td style=\"min-width:220px\">")
                    .append(esc(str(row.get("suggestion")))).append("</td><td>")
                    .append(esc(str(row.get("statusLabel")))).append("</td></tr>");
        }
        sb.append("</tbody></table></div></div>");
        sb.append("<p class=\"hint\">本报告由 INLOE 投标工作台事前审核生成；结论与建议供投标响应自查及招标工作台复核参考。</p>");
        sb.append("</div></body></html>");
        return sb.toString();
    }

    private static String metric(String label, String value, String desc) {
        return "<div class=\"metric\"><div class=\"k\">" + esc(label) + "</div><div class=\"v\">"
                + esc(value) + "</div><div class=\"hint\">" + esc(desc) + "</div></div>";
    }

    private static String badge(String label, String cls) {
        return "<span class=\"badge " + cls + "\">" + esc(label) + "</span>";
    }

    private static int severityCount(List<Map<String, Object>> bySeverity, String severity) {
        for (Map<String, Object> row : bySeverity) {
            if (severity.equals(str(row.get("severity")))) {
                Object count = row.get("count");
                return count instanceof Number n ? n.intValue() : 0;
            }
        }
        return 0;
    }

    private static String severityDesc(String severity) {
        return switch (severity == null ? "" : severity) {
            case "BLOCKER" -> "废标红线类问题";
            case "HIGH" -> "资格/硬性响应/文件可用性";
            case "MEDIUM" -> "格式/编制/评分覆盖";
            default -> "技术建议与优化项";
        };
    }

    private static String verdictClass(String verdict) {
        return switch (verdict == null ? "" : verdict) {
            case "supported" -> "ok";
            case "violated" -> "bad";
            case "suspect", "insufficient" -> "warn";
            default -> "muted";
        };
    }

    private static String severityClass(String severity) {
        return switch (severity == null ? "" : severity) {
            case "BLOCKER" -> "bad";
            case "HIGH" -> "warn";
            case "MEDIUM" -> "run";
            case "LOW" -> "muted";
            default -> "muted";
        };
    }

    private static String statusLabel(String status) {
        return BidPrecheckService.statusLabel(status);
    }

    private static String timeText(Object value) {
        String text = str(value);
        return (text.length() > 19 ? text.substring(0, 19) : text).replace('T', ' ');
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return value instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Object value) {
        if (!(value instanceof List<?> items)) {
            return List.of();
        }
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (Object item : items) {
            if (item instanceof Map<?, ?> m) {
                out.add((Map<String, Object>) m);
            }
        }
        return out;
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
