package com.inloe.poc.pricematch;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 新增品类/入库自动草稿断言（#66）：草稿不生效、单行杂项不生成、模板转草稿。 */
class OntologyDraftTest {
    static Map<String, Object> row(String name, String spec, String cat) {
        return Map.of("name", name, "spec_text", spec, "category", cat);
    }

    static OntologyConfig withoutValve() {
        var c = OntologyConfig.get();
        return new OntologyConfig(c.version(), c.description(), c.bridge(), c.lamp(),
                c.genericCategories().stream()
                        .filter(g -> !"阀门".equals(g.category())).toList());
    }

    @Test void unknownCategoryTwoRowsGeneratesDraftNotEnabled() {
        var cur = withoutValve();
        var drafts = OntologyService.inferDrafts(List.of(
                row("不锈钢球阀", "DN50 1.6MPa", "其他"),
                row("铜球阀", "DN25 1.6MPa", "其他"),
                row("贵州某酒(500mL)-6瓶", "", "其他")), cur, 99);
        assertEquals(1, drafts.size());
        var d = drafts.get(0);
        assertEquals("阀门", d.category());
        assertTrue(d.draft()); assertFalse(d.enabled());
        assertTrue(d.source().contains("批次#99"));
        assertTrue(d.attributes().stream().anyMatch(a -> "dn".equals(a.key())));
        // 草稿并入配置后不参与分类，校验通过；草稿直接启用被校验拦
        var withDraft = new OntologyConfig(cur.version(), cur.description(), cur.bridge(),
                cur.lamp(), java.util.stream.Stream.concat(
                        cur.genericCategories().stream(), drafts.stream()).toList());
        assertTrue(OntologyConfig.validate(withDraft).isEmpty(),
                OntologyConfig.validate(withDraft).toString());
        assertNull(withDraft.genericByText("不锈钢球阀DN50"));
        var bad = new OntologyConfig(cur.version(), cur.description(), cur.bridge(),
                cur.lamp(), List.of(d.withEnabledDraft(true, true, d.source())));
        assertFalse(OntologyConfig.validate(bad).isEmpty());
    }

    @Test void singleRowAndKnownCategoryNoDraft() {
        var cur = OntologyConfig.get();
        assertTrue(OntologyService.inferDrafts(List.of(
                row("不锈钢球阀", "DN50", "其他")), cur, 1).isEmpty());
        assertTrue(OntologyService.inferDrafts(List.of(
                row("槽式桥架", "200*100", "桥架"),
                row("槽式桥架", "300*100", "桥架")), cur, 1).isEmpty());
    }

    @Test void disabledTemplateBecomesDraft() {
        var cur = OntologyConfig.get();
        var drafts = OntologyService.inferDrafts(List.of(
                row("阻燃YJV电缆", "4芯*25", "其他"),
                row("YJV电缆", "5芯*25", "其他")), cur, 7);
        assertEquals(1, drafts.size());
        assertEquals("电线电缆", drafts.get(0).category());
        assertTrue(drafts.get(0).draft()); assertFalse(drafts.get(0).enabled());
        assertFalse(drafts.get(0).attributes().isEmpty());
    }

    @Test void valveTypesUnifiedAndUnknownFallback() {
        var cur = withoutValve();
        // 配置已预置阀门草稿时不再重复生成（存量靠重分类显示阀门）
        assertTrue(OntologyConfig.get().genericCategories().stream()
                .anyMatch(g -> "阀门".equals(g.category()) && g.draft() && !g.enabled()));
        // 减压阀/截止阀等旧词表缺失阀种统一归阀门草稿
        var drafts = OntologyService.inferDrafts(List.of(
                row("减压阀", "DN80 1.0MPa", "其他"),
                row("全铜截止阀", "DN50 1.0MPa", "其他"),
                row("自动排气阀", "DN20 1.0MPa", "其他"),
                row("弹性座封铸铁闸阀", "DN100 1.0MPa", "其他")), cur, 7);
        assertEquals(1, drafts.size());
        assertEquals("阀门", drafts.get(0).category());
        assertTrue(drafts.get(0).classifyKeywords().contains("截止阀"));
        // 未知品类同名>=2 兜底生成草稿（词表没有也不再静默其他）
        var unknown = OntologyService.inferDrafts(List.of(
                row("橡胶软接头", "DN100", "其他"),
                row("橡胶软接头", "DN80", "其他")), cur, 7);
        assertEquals(1, unknown.size());
        assertTrue(unknown.get(0).draft() && !unknown.get(0).enabled());
        // 单行未知杂项仍不生成
        assertTrue(OntologyService.inferDrafts(List.of(
                row("贵州某酒(500mL)-6瓶", "", "其他")), cur, 7).isEmpty());
    }

    @Test void duplicateCategoryNameRejectedByValidate() {
        var cur = OntologyConfig.get();
        var dup = new OntologyConfig.GenericCategory("桥架", "x", true, List.of("桥架"),
                List.of(new OntologyConfig.Attr("model", "型号", "enum", true, null, 0.3,
                        null, null, Map.of("A", List.of("A")))),
                List.of(), List.of(), false, null);
        var cfg = new OntologyConfig(cur.version(), cur.description(), cur.bridge(),
                cur.lamp(), List.of(dup));
        assertFalse(OntologyConfig.validate(cfg).isEmpty());
    }
}
