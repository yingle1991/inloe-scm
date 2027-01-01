package com.inloe.poc.pricematch;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 分层匹配引擎。红线：价格只能引用价格库行；材质硬约束；尺寸精确才给候选；
 * 类型映射只给疑似+理由，厚度不预选，人工确认才生效。
 */
public final class MatchEngine {
    public record PriceItem(long id, String code, String name, String specText, SpecParser.Spec spec,
                            String unit, BigDecimal priceExTax, BigDecimal taxRate, int sourceRow) {}
    public record QuoteLine(long id, String category, String name, String specText, SpecParser.Spec spec,
                            String unit, BigDecimal quantity) {}
    public record Candidate(long priceItemId, String code, String level, BigDecimal priceExTax,
                            BigDecimal taxRate, Double thickness, String mappingReason, double confidence,
                            Long coverItemId, BigDecimal coverPriceExTax, String note) {}
    public record Result(String status, List<Candidate> candidates, BigDecimal priceSpreadRatio, String reason) {}

    /** 类型映射词典（疑似，需人工确认）：来自物料本体配置 bridge.typeMap（#57）。 */
    static Map<String, List<String>> typeMap() { return OntologyConfig.get().bridge().typeMap(); }

    private MatchEngine() {}

    public static Result match(QuoteLine line, List<PriceItem> library) {
        if (library.isEmpty()) return new Result("NO_SOURCE", List.of(), null, "无价格来源：该品类价格库未导入");
        SpecParser.Spec s = line.spec();
        if (s.width() == null) return new Result("UNMATCHED", List.of(), null, "规格缺失，待人工核对");
        List<Candidate> out = new ArrayList<>();
        for (PriceItem item : library) {
            SpecParser.Spec p = item.spec();
            if (p.coverOnly()) continue;
            if (!p.material().equals(s.material())) continue; // 材质硬约束
            if (!s.width().equals(p.width())) continue;
            if (s.height() != null && !s.height().equals(p.height())) continue;
            boolean exactType = s.type().equals(p.type());
            boolean mapped = typeMap().getOrDefault(s.type(), List.of()).contains(p.type());
            if (!exactType && !mapped) continue;
            if (s.thickness() != null && p.thickness() != null
                    && Math.abs(s.thickness() - p.thickness()) > 0.001) continue;
            String level = exactType && s.thickness() != null ? "L1" : "L2";
            String reason = exactType ? "品名类型一致，尺寸精确命中"
                    : "疑似映射：" + s.type() + "→" + p.type() + "（尺寸精确命中，类型映射需人工确认）";
            // 盖板组合计价
            Long coverId = null; BigDecimal coverPrice = null; String note = "";
            if (s.withCover()) {
                PriceItem cover = library.stream().filter(c -> c.spec().coverOnly()
                        && s.width().equals(c.spec().width())
                        && c.spec().material().equals(s.material())).findFirst().orElse(null);
                if (cover != null) { coverId = cover.id(); coverPrice = cover.priceExTax(); note = "含盖板组合计价"; }
                else note = "盖板无对应规格，价格未含盖板";
            }
            out.add(new Candidate(item.id(), item.code(), level, item.priceExTax(), item.taxRate(),
                    p.thickness(), reason, exactType ? OntologyConfig.get().bridge().confidenceExact()
                    : OntologyConfig.get().bridge().confidenceMapped(), coverId, coverPrice, note));
        }
        if (out.isEmpty()) {
            boolean materialMissing = library.stream().noneMatch(i -> i.spec().material().equals(s.material()));
            String why = materialMissing ? "价格库无此材质（" + s.material() + "），不强行匹配"
                    : "价格库无此尺寸规格，不做插值估价";
            return new Result("UNMATCHED", List.of(), null, why);
        }
        BigDecimal min = null, max = null;
        for (Candidate c : out) {
            BigDecimal total = c.priceExTax().add(c.coverPriceExTax() == null ? BigDecimal.ZERO : c.coverPriceExTax());
            if (min == null || total.compareTo(min) < 0) min = total;
            if (max == null || total.compareTo(max) > 0) max = total;
        }
        BigDecimal spread = min.signum() == 0 ? null
                : max.divide(min, 3, RoundingMode.HALF_UP);
        return new Result("CANDIDATES", out, spread,
                out.size() + " 个候选，厚度/类型映射待人工确认");
    }
}
