package com.inloe.poc.pricematch;

import static org.junit.jupiter.api.Assertions.*;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 脱敏构造样本断言：映射/材质拦截/无规格/盖板组合/价差。 */
class PriceMatchEngineTest {
    static MatchEngine.PriceItem item(long id, String name, String spec, String price) {
        return new MatchEngine.PriceItem(id, "WLK" + id, name, spec, SpecParser.parse(name, spec),
                "米", new BigDecimal(price), new BigDecimal("0.13"), (int) id);
    }
    static MatchEngine.QuoteLine line(String name, String spec) {
        return new MatchEngine.QuoteLine(1, "桥架", name, spec, SpecParser.parse(name, spec), "米", BigDecimal.TEN);
    }
    static final List<MatchEngine.PriceItem> LIB = List.of(
            item(1, "热镀锌板槽式桥架", "200*100*1.5", "30"),
            item(2, "热镀锌板槽式桥架", "200*100*2.0", "40"),
            item(3, "镀锌盖板", "宽200", "8"),
            item(4, "热镀锌板槽式桥架", "100*50*1.0", "12"));

    @Test void trayMapsToSlotWithCandidatesAndSpread() {
        var r = MatchEngine.match(line("热镀锌托盘式桥架带盖板", "200*100"), LIB);
        assertEquals("CANDIDATES", r.status());
        assertEquals(2, r.candidates().size());
        assertTrue(r.candidates().get(0).mappingReason().contains("疑似映射"));
        assertEquals(new BigDecimal("8"), r.candidates().get(0).coverPriceExTax());
        // (40+8)/(30+8)=1.263
        assertEquals(0, new BigDecimal("1.263").compareTo(r.priceSpreadRatio()));
    }
    @Test void stainlessBlocked() {
        var r = MatchEngine.match(line("不锈钢防水线槽", "200*100"), LIB);
        assertEquals("UNMATCHED", r.status());
        assertTrue(r.reason().contains("无此材质"));
    }
    @Test void missingSizeNoInterpolation() {
        var r = MatchEngine.match(line("热镀锌托盘式桥架", "100*70"), LIB);
        assertEquals("UNMATCHED", r.status());
    }
    @Test void emptyLibraryNoSource() {
        assertEquals("NO_SOURCE", MatchEngine.match(line("桥架", "200*100"), List.of()).status());
    }
    @Test void exactL1() {
        var r = MatchEngine.match(line("热镀锌板槽式桥架", "100*50*1.0"), LIB);
        assertEquals("L1", r.candidates().get(0).level());
    }
    @Test void coverMissingNoted() {
        var r = MatchEngine.match(line("热镀锌托盘式桥架带盖板", "100*50"), LIB);
        assertTrue(r.candidates().get(0).note().contains("未含盖板"));
    }
}
