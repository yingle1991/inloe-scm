package com.inloe.poc.pricematch;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 通用本体匹配器（看板#57）：新品类只在 material-ontology.json 的 genericCategories
 * 加一条配置（概念/属性抽取/硬软约束/权重），本引擎直接匹配，不改代码。
 * 红线不变：价格只引用知识库行，硬约束不满足排除，疑似候选人工确认，不插值估价。
 */
public final class GenericOntologyMatcher {
    private GenericOntologyMatcher() {}

    /** 按属性定义抽取：enum 关键词映射 / number 正则 / bool 关键词。 */
    public static Map<String, Object> extract(OntologyConfig.GenericCategory cat, String text) {
        String t = OntologyConfig.normalizeSynonyms(text == null ? "" : text);
        String upper = t.toUpperCase();
        Map<String, Object> out = new LinkedHashMap<>();
        for (OntologyConfig.Attr a : cat.attributes()) {
            switch (a.type()) {
                case "enum" -> {
                    String hit = null;
                    if (a.values() != null)
                        for (var e : a.values().entrySet()) {
                            for (String k : e.getValue())
                                if (upper.contains(k.toUpperCase())) { hit = e.getKey(); break; }
                            if (hit != null) break;
                        }
                    out.put(a.key(), hit);
                }
                case "number" -> {
                    Double v = null;
                    if (a.pattern() != null) {
                        Matcher m = Pattern.compile(a.pattern()).matcher(t);
                        if (m.find()) v = Double.valueOf(m.group(1));
                    }
                    out.put(a.key(), v);
                }
                case "bool" -> out.put(a.key(),
                        OntologyConfig.containsAny(upper,
                                a.keywords() == null ? List.of()
                                        : a.keywords().stream().map(String::toUpperCase).toList()));
                default -> out.put(a.key(), null);
            }
        }
        return out;
    }

    public static MatchEngine.Result match(OntologyConfig.GenericCategory cat,
            MatchEngine.QuoteLine line, List<MatchEngine.PriceItem> library) {
        if (library.isEmpty())
            return new MatchEngine.Result("NO_SOURCE", List.of(), null,
                    "无价格来源：知识库暂无「" + cat.category() + "」价格，列入待补库清单");
        Map<String, Object> q = extract(cat, line.name() + " " + line.specText());
        List<MatchEngine.Candidate> out = new ArrayList<>();
        for (MatchEngine.PriceItem item : library) {
            Map<String, Object> p = extract(cat, item.name() + " " + item.specText());
            double conf = 0.5;
            List<String> hits = new ArrayList<>(), notes = new ArrayList<>();
            boolean excluded = false;
            for (OntologyConfig.Attr a : cat.attributes()) {
                Object qv = q.get(a.key()), pv = p.get(a.key());
                double w = a.weight() == null ? 0.1 : a.weight();
                if ("bool".equals(a.type())) {
                    // 布尔硬约束：清单要求 true 时库行必须 true（如阻燃不得用非阻燃价）
                    if (Boolean.TRUE.equals(qv) && !Boolean.TRUE.equals(pv)) {
                        if (a.hard()) { excluded = true; break; }
                        notes.add(a.label() + "不满足待确认");
                    } else if (Boolean.TRUE.equals(qv)) { conf += w; hits.add(a.label()); }
                    continue;
                }
                if (qv == null) { notes.add(a.label() + "清单未明示待核"); continue; }
                if (pv == null) {
                    if (a.hard()) { excluded = true; break; }
                    notes.add(a.label() + "库行缺失待核"); continue;
                }
                boolean equal = qv instanceof Number && pv instanceof Number
                        ? Math.abs(((Number) qv).doubleValue() - ((Number) pv).doubleValue()) < 0.001
                        : qv.equals(pv);
                if (equal) { conf += w; hits.add(a.label() + " " + fmt(qv)); }
                else if (a.hard()) { excluded = true; break; }
                else notes.add(a.label() + "不同（清单" + fmt(qv) + "/库" + fmt(pv) + "）");
            }
            if (excluded || hits.isEmpty()) continue;
            conf = Math.min(conf, 0.98);
            String level = conf >= 0.85 ? "L1" : "L2";
            out.add(new MatchEngine.Candidate(item.id(), item.code(), level, item.priceExTax(),
                    item.taxRate(), null,
                    (level.equals("L1") ? "本体精确候选：" : "疑似映射（人工确认）：")
                            + String.join("、", hits),
                    conf, null, null, String.join("；", notes)));
        }
        if (out.isEmpty())
            return new MatchEngine.Result("UNMATCHED", List.of(), null,
                    "「" + cat.category() + "」硬约束无一命中，不强行匹配、不插值估价");
        out.sort(Comparator.comparingDouble(MatchEngine.Candidate::confidence).reversed()
                .thenComparing(MatchEngine.Candidate::priceExTax));
        List<MatchEngine.Candidate> top = out.subList(0, Math.min(10, out.size()));
        BigDecimal min = null, max = null;
        for (MatchEngine.Candidate c : top) {
            if (min == null || c.priceExTax().compareTo(min) < 0) min = c.priceExTax();
            if (max == null || c.priceExTax().compareTo(max) > 0) max = c.priceExTax();
        }
        BigDecimal spread = min == null || min.signum() == 0 ? null
                : max.divide(min, 3, RoundingMode.HALF_UP);
        return new MatchEngine.Result("CANDIDATES", List.copyOf(top), spread,
                out.size() + " 个候选，本体硬约束已过滤，待人工确认");
    }

    static String fmt(Object v) {
        if (v instanceof Double d) return d == Math.floor(d) ? String.valueOf(d.longValue()) : String.valueOf(d);
        return String.valueOf(v);
    }
}
