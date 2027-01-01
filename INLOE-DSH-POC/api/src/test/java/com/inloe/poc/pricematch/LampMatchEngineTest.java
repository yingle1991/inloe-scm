package com.inloe.poc.pricematch;

import static org.junit.jupiter.api.Assertions.*;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 脱敏构造样本：灯具族/功率硬约束/应急防爆拦截/非灯具不入族/疑似映射。 */
class LampMatchEngineTest {
    static MatchEngine.PriceItem item(long id, String name, String spec, String price) {
        return new MatchEngine.PriceItem(id, "L" + id, name, spec, SpecParser.parse(name, spec),
                "套", new BigDecimal(price), new BigDecimal("0.13"), (int) id);
    }
    static MatchEngine.QuoteLine line(String name, String spec) {
        return new MatchEngine.QuoteLine(1, "电气-灯具", name, spec, SpecParser.parse(name, spec), "套", BigDecimal.TEN);
    }
    static final List<MatchEngine.PriceItem> LIB = List.of(
            item(1, "LED普通吸顶灯", "18W 4000K Φ320mm", "50"),
            item(2, "LED普通吸顶灯", "24W 4000K Φ375mm", "65"),
            item(3, "LED应急吸顶灯", "18W 应急时间≥180min", "90"),
            item(4, "安全出口标志灯", "1W DC36V", "80"),
            item(5, "单联单控开关", "86型 220V 10A", "10"),
            item(6, "LED单灯管及支架", "1.2m 15W 4000K", "45"),
            item(7, "LED防爆吸顶灯", "18W IP67", "120"));

    @Test void ceilingPowerExactCandidates() {
        var r = LampMatchEngine.match(line("普通灯具", "1.名称：LED吸顶灯 2.规格：配LED灯管 1*18W"), LIB);
        assertEquals("CANDIDATES", r.status());
        assertTrue(r.candidates().stream().allMatch(c -> c.mappingReason().contains("功率精确 18W")));
        assertTrue(r.candidates().stream().noneMatch(c -> c.priceItemId() == 2)); // 24W 功率不符排除
    }
    @Test void indicatorFamilyFromSpecName() {
        var r = LampMatchEngine.match(line("装饰灯", "1、名称：安全出口指示灯 2、规格：1.0W"), LIB);
        assertEquals("CANDIDATES", r.status());
        assertEquals(4, r.candidates().get(0).priceItemId());
    }
    @Test void explosionProofHardConstraint() {
        var r = LampMatchEngine.match(line("普通灯具", "1、名称：防爆吸顶灯 2、规格：18W"), LIB);
        assertEquals("CANDIDATES", r.status());
        assertTrue(r.candidates().stream().allMatch(c -> c.priceItemId() == 7));
    }
    @Test void nonLampLibraryItemExcluded() {
        assertEquals("", LampSpecParser.familyOf("单联单控开关"));
        var r = LampMatchEngine.match(line("普通灯具", "1、名称：吸顶灯 2、规格：11W"), LIB);
        assertEquals("UNMATCHED", r.status()); // 同族无 11W，不插值
    }
    @Test void tubeMapsToStraightFamily() {
        var r = LampMatchEngine.match(line("荧光灯", "1、名称：1.2m单管日光灯 2、规格：配LED灯管 1*15W"), LIB);
        assertEquals("CANDIDATES", r.status());
        assertEquals(6, r.candidates().get(0).priceItemId());
    }
    @Test void parserFields() {
        var s = LampSpecParser.parse("普通灯具", "1、名称：防水防尘灯具 2、规格：220V 15W 色温4000K IP54");
        assertEquals(15.0, s.powerW());
        assertEquals(4000, s.colorTempK());
        assertEquals(54, s.ip());
    }
}
