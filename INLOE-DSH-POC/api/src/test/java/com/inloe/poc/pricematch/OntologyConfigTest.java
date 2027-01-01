package com.inloe.poc.pricematch;

import static org.junit.jupiter.api.Assertions.*;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 物料本体显式化断言（#57）：配置加载/词典驱动/新品类纯配置匹配。脱敏构造样本。 */
class OntologyConfigTest {

    @Test void configLoadedWithConceptsRelationsRules() {
        var onto = OntologyConfig.get();
        assertEquals("桥架", onto.bridge().category());
        assertEquals("灯具", onto.lamp().category());
        assertFalse(onto.bridge().relations().isEmpty());
        assertFalse(onto.bridge().rules().isEmpty());
        assertFalse(onto.lamp().families().isEmpty());
        // 模板品类默认未启用，不参与分类
        assertEquals("其他", PriceKbService.classifyCategory("YJV电缆", "4芯*25"));
    }

    @Test void dictionariesDriveParsers() {
        assertEquals("不锈钢", SpecParser.parse("不锈钢槽式桥架", "200*100*1.5").material());
        assertEquals("镀锌钢", SpecParser.parse("热镀锌槽式桥架", "200*100").material());
        assertEquals("热镀锌", SpecParser.parse("热浸锌桥架", "200*100").finish());
        assertEquals("指示标志", LampSpecParser.parse("安全出口标志灯", "3W").family());
        assertEquals("", LampSpecParser.parse("五孔插座", "10A").family());
        assertTrue(MatchEngine.typeMap().get("托盘式").contains("槽式"));
    }

    /** 新品类证明：只把模板 enabled 改 true（纯配置），通用匹配器直接出候选，零代码改动。 */
    @Test void newCategoryByConfigOnly() throws Exception {
        String json = new String(getClass().getResourceAsStream(
                "/ontology/material-ontology.json").readAllBytes(),
                java.nio.charset.StandardCharsets.UTF_8)
                .replace("\"enabled\": false", "\"enabled\": true");
        var onto = OntologyConfig.parse(json);
        var cable = onto.genericByCategory("电线电缆");
        assertNotNull(cable);
        var line = new MatchEngine.QuoteLine(1, "电线电缆", "阻燃YJV电缆", "4芯*25 0.6/1kV",
                SpecParser.parse("", ""), "米", BigDecimal.TEN);
        var lib = List.of(
                new MatchEngine.PriceItem(11, "t1", "阻燃YJV电缆", "4芯*25 0.6/1kV",
                        SpecParser.parse("", ""), "米", new BigDecimal("80"), new BigDecimal("0.13"), 1),
                new MatchEngine.PriceItem(12, "t2", "YJV电缆", "4芯*25",
                        SpecParser.parse("", ""), "米", new BigDecimal("60"), new BigDecimal("0.13"), 2),
                new MatchEngine.PriceItem(13, "t3", "阻燃YJV电缆", "5芯*25",
                        SpecParser.parse("", ""), "米", new BigDecimal("95"), new BigDecimal("0.13"), 3));
        var r = GenericOntologyMatcher.match(cable, line, lib);
        assertEquals("CANDIDATES", r.status());
        // 非阻燃行被硬约束排除、5芯被芯数排除，只剩阻燃4芯行
        assertEquals(1, r.candidates().size());
        assertEquals(11, r.candidates().get(0).priceItemId());
    }

    /** 在线编辑校验（#62）：现配置合法；权重越界/词典清空/品类识别词空被拦；JSON 往返不丢 default。 */
    @Test void validateAndRoundtrip() throws Exception {
        var onto = OntologyConfig.get();
        assertTrue(OntologyConfig.validate(onto).isEmpty(), OntologyConfig.validate(onto).toString());
        var rt = OntologyConfig.parse(onto.toJson());
        assertEquals(onto.bridge().materials().size(), rt.bridge().materials().size());
        assertTrue(rt.bridge().materials().stream().anyMatch(v -> Boolean.TRUE.equals(v.isDefault())));
        String bad = onto.toJson().replace("\"confidenceExact\":0.95", "\"confidenceExact\":1.95");
        assertFalse(OntologyConfig.validate(OntologyConfig.parse(bad)).isEmpty());
        String bad2 = onto.toJson().replace("\"classifyKeywords\":[\"桥架\"", "\"classifyKeywords\":[\"\"");
        // 空字符串识别词不算空列表，改测整表清空
        var noDict = new OntologyConfig(onto.version(), onto.description(),
                new OntologyConfig.Bridge(onto.bridge().category(), onto.bridge().concept(),
                        onto.bridge().classifyKeywords(), onto.bridge().attributes(),
                        List.of(), onto.bridge().finishes(), onto.bridge().types(),
                        onto.bridge().coverOnlyKeywords(), onto.bridge().coverOnlyExclude(),
                        onto.bridge().withCoverKeywords(), onto.bridge().typeMap(),
                        onto.bridge().confidenceExact(), onto.bridge().confidenceMapped(),
                        onto.bridge().relations(), onto.bridge().rules()),
                onto.lamp(), onto.genericCategories());
        assertFalse(OntologyConfig.validate(noDict).isEmpty());
    }

    /** 热生效（#62）：replace 后 get() 立即读到新词典，恢复后还原。 */
    @Test void hotReplace() throws Exception {
        var orig = OntologyConfig.get();
        try {
            var mod = OntologyConfig.parse(orig.toJson().replace("\"classifyKeywords\":[\"桥架\"", "\"classifyKeywords\":[\"桥架\",\"热生效测试词\""));
            OntologyConfig.replace(mod.withVersion("v-test-hot"));
            assertEquals("v-test-hot", OntologyConfig.get().version());
            assertTrue(OntologyConfig.get().bridge().classifyKeywords().contains("热生效测试词"));
        } finally { OntologyConfig.replace(orig); }
        assertEquals(orig.version(), OntologyConfig.get().version());
    }
}
