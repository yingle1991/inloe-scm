package com.inloe.poc.bid.writing;

import java.util.List;
import java.util.Map;

/** 标书撰写合规自检报告 HTML：服务端渲染、全字段转义，可另存或打印为 PDF。 */
public final class BidWritingReport {

    private BidWritingReport() {
    }

    public static String html(Map<String, Object> report) {
        Map<String, Object> summary = map(report.get("summary"));
        StringBuilder sb = new StringBuilder();
        sb.append("<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
                .append("<title>投标文件撰写自检报告 · ").append(esc(str(report.get("subject"))))
                .append("</title><style>")
                .append("body{margin:0;background:#f4f6fa;color:#1d2433;font:14px/1.65 -apple-system,BlinkMacSystemFont,'Segoe UI','PingFang SC','Microsoft YaHei',sans-serif}")
                .append(".wrap{max-width:1120px;margin:0 auto;padding:28px 20px 48px}")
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
                .append(".badge.bad{background:#fdeaea;color:#b42318}.badge.muted{background:#eef1f5;color:#5c6676}")
                .append(".banner{border-radius:10px;padding:10px 14px;margin:12px 0;background:#fff8e7;border:1px solid #f5dfae;color:#7a5100}")
                .append(".meta{color:#6b7688;font-size:12px;margin-top:6px}")
                .append("@media print{body{background:#fff}.card{box-shadow:none;break-inside:avoid}.wrap{padding:0}}")
                .append("</style></head><body><div class=\"wrap\">");

        sb.append("<div class=\"card\"><h1>投标文件撰写自检报告</h1>")
                .append("<div class=\"sub\">投标人：<b>").append(esc(str(report.get("subject"))))
                .append("</b> · 项目：").append(esc(str(report.get("projectId"))))
                .append(" · 生成时间：").append(esc(str(report.get("generatedAt"))))
                .append("</div><div class=\"meta\">方法：").append(esc(str(report.get("method"))))
                .append("</div><div class=\"banner\">").append(esc(str(report.get("disclaimer"))))
                .append("</div><div class=\"metrics\">")
                .append(metric("章节总数", str(summary.get("chaptersTotal")), "按招标文件锁定目录"))
                .append(metric("已生成", str(summary.get("generated")), "已有版本正文"))
                .append(metric("总字数", str(summary.get("wordsTotal")), "章节正文字数估算"))
                .append(metric("未确认事实", str(summary.get("factsPending")), "生成前须确认或忽略"))
                .append(metric("自检问题", str(summary.get("issuesTotal")), "一致性检查发现"))
                .append(metric("条款覆盖率", str(summary.get("coveragePct")) + "%", "正文关键词命中"))
                .append("</div></div>");

        List<Map<String, Object>> chapters = list(report.get("chapters"));
        sb.append("<div class=\"card\"><h2>章节清单</h2><div class=\"table-wrap\"><table>")
                .append("<thead><tr><th>序号</th><th>章节</th><th>类型</th><th>状态</th><th>当前版本</th><th>字数</th></tr></thead><tbody>");
        if (chapters.isEmpty()) {
            sb.append("<tr><td colspan=\"6\" class=\"hint\">尚未初始化目录或生成章节。</td></tr>");
        }
        for (Map<String, Object> c : chapters) {
            sb.append("<tr><td>").append(esc(str(c.get("chapterNo")))).append("</td><td><b>")
                    .append(esc(str(c.get("title")))).append("</b>")
                    .append(c.get("needsReview") instanceof Boolean b && b
                            ? " <span class=\"badge warn\">待人工确认</span>" : "")
                    .append("<div class=\"hint\">").append(esc(str(c.get("brief")))).append("</div></td><td>")
                    .append(esc(str(c.get("typeLabel")))).append("</td><td>")
                    .append(esc(str(c.get("statusLabel")))).append("</td><td>")
                    .append(c.get("versionNo") == null || "0".equals(str(c.get("versionNo"))) ? "—"
                            : "v" + esc(str(c.get("versionNo"))))
                    .append("</td><td>").append(esc(str(c.get("wordCount")))).append("</td></tr>");
        }
        sb.append("</tbody></table></div></div>");

        List<Map<String, Object>> issues = list(report.get("issues"));
        sb.append("<div class=\"card\"><h2>一致性自检问题</h2><div class=\"table-wrap\"><table>")
                .append("<thead><tr><th>严重度</th><th>类型</th><th>问题</th><th>证据/位置</th></tr></thead><tbody>");
        if (issues.isEmpty()) {
            sb.append("<tr><td colspan=\"4\" class=\"hint\">尚未执行一致性检查，或未发现规则问题。</td></tr>");
        }
        for (Map<String, Object> issue : issues) {
            String sev = str(issue.get("severity"));
            sb.append("<tr><td><span class=\"badge ").append(sevClass(sev)).append("\">")
                    .append(esc(sevLabel(sev))).append("</span></td><td>")
                    .append(esc(typeLabel(str(issue.get("issueType"))))).append("</td><td>")
                    .append(esc(str(issue.get("issueText")))).append("</td><td>")
                    .append(esc(str(issue.get("evidence")))).append("</td></tr>");
        }
        sb.append("</tbody></table></div></div>");

        List<Map<String, Object>> uncovered = list(report.get("uncoveredClauses"));
        sb.append("<div class=\"card\"><h2>未覆盖招标要求</h2><div class=\"table-wrap\"><table>")
                .append("<thead><tr><th>条款号</th><th>类别</th><th>要求</th><th>定位</th></tr></thead><tbody>");
        if (uncovered.isEmpty()) {
            sb.append("<tr><td colspan=\"4\" class=\"hint\">全部启用招标条款均在正文中命中关键词（或尚未生成正文）。</td></tr>");
        }
        for (Map<String, Object> row : uncovered) {
            sb.append("<tr><td>").append(esc(str(row.get("code")))).append("</td><td>")
                    .append(esc(str(row.get("categoryLabel")))).append("</td><td>")
                    .append(esc(str(row.get("title")))).append("<div class=\"hint\">")
                    .append(esc(str(row.get("body")))).append("</div></td><td>")
                    .append(esc(str(row.get("locator")))).append("</td></tr>");
        }
        sb.append("</tbody></table></div></div>");

        sb.append("<p class=\"hint\">本报告由 INLOE 投标工作台标书撰写生成；模型生成内容与自检结果仅供参考，"
                + "企业资质、业绩、人员、金额等事实须由投标人确认后以原件为准。</p>");
        sb.append("</div></body></html>");
        return sb.toString();
    }

    private static String metric(String label, String value, String desc) {
        return "<div class=\"metric\"><div class=\"k\">" + esc(label) + "</div><div class=\"v\">"
                + esc(value) + "</div><div class=\"hint\">" + esc(desc) + "</div></div>";
    }

    private static String sevClass(String severity) {
        return switch (severity == null ? "" : severity) {
            case "HIGH" -> "bad";
            case "MEDIUM" -> "warn";
            default -> "muted";
        };
    }

    private static String sevLabel(String severity) {
        return switch (severity == null ? "" : severity) {
            case "HIGH" -> "高";
            case "MEDIUM" -> "中";
            case "LOW" -> "低";
            default -> severity == null ? "" : severity;
        };
    }

    private static String typeLabel(String type) {
        return switch (type == null ? "" : type) {
            case "fact_missing" -> "事实缺失";
            case "term" -> "口吻/禁用词";
            case "placeholder" -> "占位未填";
            case "word_count" -> "字数不足";
            case "chapter_missing" -> "章节未生成";
            case "uncovered_clause" -> "要求未覆盖";
            default -> type == null ? "" : type;
        };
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
