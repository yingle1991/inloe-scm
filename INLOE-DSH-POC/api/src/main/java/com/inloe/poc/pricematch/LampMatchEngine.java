package com.inloe.poc.pricematch;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 灯具分层匹配。红线同桥架：价格只引用价格库行，疑似映射人工确认，无来源明示。
 * 硬约束：同灯具族 + 功率精确（双方都有功率时）；应急/防爆属性冲突排除。
 * 色温/IP/尺寸/感应进置信度与备注，不自动定价。候选按置信降序截断展示。
 */
public final class LampMatchEngine {
    static final int MAX_CANDIDATES = 10;

    private LampMatchEngine() {}

    public static MatchEngine.Result match(MatchEngine.QuoteLine line, List<MatchEngine.PriceItem> library) {
        LampSpecParser.LampSpec s = LampSpecParser.parse(line.name(), line.specText());
        if (s.family().isEmpty())
            return new MatchEngine.Result("UNMATCHED", List.of(), null, "灯具族未识别，待人工核对品名规格");
        List<MatchEngine.Candidate> out = new ArrayList<>();
        int familyCount = 0, powerMismatch = 0;
        for (MatchEngine.PriceItem item : library) {
            LampSpecParser.LampSpec p = LampSpecParser.parse(item.name(), item.specText());
            if (!s.family().equals(p.family())) continue;
            familyCount++;
            if (s.powerW() != null && p.powerW() != null
                    && Math.abs(s.powerW() - p.powerW()) > 0.01) { powerMismatch++; continue; }
            // 泛族弱候选拦截：其他灯具必须功率双方精确，不拿功率缺失行凑候选
            if ("其他灯具".equals(s.family()) && (s.powerW() == null || p.powerW() == null)) continue;
            if (s.emergency() && !p.emergency() && ("应急照明".equals(s.family()) || "指示标志".equals(s.family()))) continue;
            if (s.explosionProof() && !p.explosionProof()) continue;

            double conf = 0.55;
            List<String> hits = new ArrayList<>(), notes = new ArrayList<>();
            hits.add("同族「" + s.family() + "」");
            if (s.powerW() != null && p.powerW() != null) { conf += 0.20; hits.add("功率精确 " + trim(s.powerW()) + "W"); }
            else { conf -= 0.10; notes.add("功率一方缺失待核"); }
            if (s.colorTempK() != null && s.colorTempK().equals(p.colorTempK())) { conf += 0.08; hits.add("色温 " + s.colorTempK() + "K"); }
            else if (s.colorTempK() != null && p.colorTempK() != null) notes.add("色温不同（清单" + s.colorTempK() + "K/库" + p.colorTempK() + "K）");
            if (s.ip() != null && p.ip() != null && p.ip() >= s.ip()) { conf += 0.05; hits.add("IP" + p.ip() + "≥IP" + s.ip()); }
            else if (s.ip() != null) notes.add("IP 待确认（清单 IP" + s.ip() + "）");
            if (!s.sizeKey().isEmpty() && s.sizeKey().equals(p.sizeKey())) { conf += 0.07; hits.add("尺寸 " + s.sizeKey()); }
            else if (!s.sizeKey().isEmpty() && !p.sizeKey().isEmpty()) notes.add("尺寸不同（清单" + s.sizeKey() + "/库" + p.sizeKey() + "）");
            if (s.sensing() == p.sensing()) conf += 0.03; else notes.add("感应/声控属性不同待确认");
            if (s.emergency() == p.emergency()) conf += 0.02;
            String level = conf >= 0.85 ? "L1" : "L2";
            String reason = (level.equals("L1") ? "灯具精确候选：" : "疑似映射（人工确认）：")
                    + String.join("、", hits);
            out.add(new MatchEngine.Candidate(item.id(), item.code(), level, item.priceExTax(), item.taxRate(),
                    null, reason, Math.min(conf, 0.98), null, null, String.join("；", notes)));
        }
        if (out.isEmpty()) {
            String why = familyCount == 0 ? "价格库无「" + s.family() + "」族灯具，不强行匹配"
                    : "同族 " + familyCount + " 行但功率/应急/防爆约束无一命中（功率不符 " + powerMismatch + " 行），不做插值估价";
            return new MatchEngine.Result("UNMATCHED", List.of(), null, why);
        }
        out.sort(Comparator.comparingDouble(MatchEngine.Candidate::confidence).reversed()
                .thenComparing(MatchEngine.Candidate::priceExTax));
        int total = out.size();
        List<MatchEngine.Candidate> top = out.subList(0, Math.min(MAX_CANDIDATES, total));
        BigDecimal min = null, max = null;
        for (MatchEngine.Candidate c : top) {
            if (min == null || c.priceExTax().compareTo(min) < 0) min = c.priceExTax();
            if (max == null || c.priceExTax().compareTo(max) > 0) max = c.priceExTax();
        }
        BigDecimal spread = (min == null || min.signum() == 0) ? null
                : max.divide(min, 3, RoundingMode.HALF_UP);
        return new MatchEngine.Result("CANDIDATES", List.copyOf(top), spread,
                total + " 个候选" + (total > MAX_CANDIDATES ? "（展示置信前 " + MAX_CANDIDATES + "）" : "")
                        + "，族/功率已约束，色温/IP/尺寸待人工确认");
    }

    static String trim(double v) {
        return v == Math.floor(v) ? String.valueOf((long) v) : String.valueOf(v);
    }
}
