package com.inloe.poc.pricematch;

import static org.junit.jupiter.api.Assertions.*;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 自主优化闭环 v1 断言（#72）：异写自动合并门槛、硬属性误合并防护、优化后匹配。脱敏构造样本。 */
class SelfOptimizeTest {

    @Test void variantAutoEligible() {
        // 碟形阀（多一字+形近异写）→蝶阀，规格 DN50 一致：达自动门槛
        var d = SelfOptimizeService.score("碟形阀", "蝶阀", "DN50 PN16",
                List.of("DN50 PN16", "DN65 PN16"), 2, "UNMATCHED");
        assertTrue(d.similarity() >= 0.8, d.toString());
        assertTrue(d.autoEligible(), d.toString());
        assertEquals("LOW", d.risk());
        // 繁体閥门→阀门 纯繁简
        var t = SelfOptimizeService.score("閥门", "阀门", "", List.of("DN25"), 1, "NO_SOURCE");
        assertEquals(1.0, t.similarity());
        assertTrue(t.autoEligible(), t.toString());
    }

    @Test void hardAttributeNeverAuto() {
        // 材质不同：含硬属性词，永不自动
        var m = SelfOptimizeService.score("不锈钢碟阀", "蝶阀", "DN50",
                List.of("DN50"), 3, "UNMATCHED");
        assertFalse(m.autoEligible());
        // DN 冲突：规格一致性 0，不自动
        var dn = SelfOptimizeService.score("碟形阀", "蝶阀", "DN25 PN16",
                List.of("DN50 PN10"), 3, "UNMATCHED");
        assertEquals(0.0, dn.specConsistency());
        assertFalse(dn.autoEligible());
        // 功率冲突同理
        var w = SelfOptimizeService.score("LED灯俱", "LED灯具", "100W",
                List.of("50W"), 3, "UNMATCHED");
        assertFalse(w.autoEligible());
    }

    @Test void realDifferentProductsNotProposed() {
        // 球阀/闸阀一字真差异：相似度低，不达提案线 0.6
        assertTrue(SelfOptimizeService.similarity("球阀", "闸阀") < 0.6);
        assertTrue(SelfOptimizeService.similarity("截止阀", "止回阀") < 0.8);
    }

    /** 优化前未匹配→同义词合并进本体后分类命中并出候选（构造阀门品类）。 */
    @Test void synonymMergeFixesMatch() throws Exception {
        var cur0 = OntologyConfig.get();
        // 文件配置阀门为草稿，测试里启用它模拟线上已确认状态
        var cats = new java.util.ArrayList<OntologyConfig.GenericCategory>();
        for (var g : cur0.genericCategories())
            cats.add("阀门".equals(g.category()) ? g.withEnabledDraft(true, false, g.source()) : g);
        var cur = new OntologyConfig(cur0.version(), cur0.description(), cur0.bridge(),
                cur0.lamp(), cats, cur0.synonyms());
        OntologyConfig.replace(cur);
        var valve = cur.genericByCategory("阀门");
        assertNotNull(valve);
        var lib = List.of(new MatchEngine.PriceItem(21, "t21", "蝶阀", "DN50 PN16",
                SpecParser.parse("", ""), "个", new BigDecimal("100"),
                new BigDecimal("0.13"), 1));
        var line = new MatchEngine.QuoteLine(1, "其他", "碟形阀", "DN50 PN16",
                SpecParser.parse("", ""), "个", BigDecimal.ONE);
        // 优化前：异写名分类不到阀门
        assertEquals("其他", PriceKbService.classifyCategory("碟形阀", "DN50"));
        try {
            OntologyConfig.replace(cur.withSynonyms(Map.of("碟形阀", "蝶阀")));
            assertEquals("阀门", PriceKbService.classifyCategory("碟形阀", "DN50"));
            var r = GenericOntologyMatcher.match(valve, line, lib);
            assertEquals("CANDIDATES", r.status());
            assertFalse(r.candidates().isEmpty());
        } finally {
            OntologyConfig.replace(cur0);
        }
    }
}
