package com.inloe.poc.pricematch;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.util.List;
import java.util.Map;

/**
 * 物料本体配置（看板#57）：概念/属性/关系/规则从代码抽到
 * resources/ontology/material-ontology.json。改词典、类型映射、置信权重只改配置；
 * 新品类按 genericCategories 模板加一条 enabled=true，通用匹配器直接生效，不改代码。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record OntologyConfig(String version, String description, Bridge bridge, Lamp lamp,
                             List<GenericCategory> genericCategories,
                             Map<String, String> synonyms) {
    /** 旧构造兼容：无同义词表时为空（自主优化#72 合并的异写→标准词存 synonyms）。 */
    public OntologyConfig(String version, String description, Bridge bridge, Lamp lamp,
                          List<GenericCategory> genericCategories) {
        this(version, description, bridge, lamp, genericCategories, null);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Attr(String key, String label, String type, boolean hard, String note,
                       Double weight, String pattern, List<String> keywords,
                       Map<String, List<String>> values) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record EnumVal(String value, List<String> keywords,
                      @com.fasterxml.jackson.annotation.JsonProperty("default") Boolean isDefault) {
        // JSON 字段名为 default（Java 保留字），用别名绑定
        @com.fasterxml.jackson.annotation.JsonCreator
        public EnumVal(@com.fasterxml.jackson.annotation.JsonProperty("value") String value,
                       @com.fasterxml.jackson.annotation.JsonProperty("keywords") List<String> keywords,
                       @com.fasterxml.jackson.annotation.JsonProperty("default") Boolean isDefault) {
            this.value = value; this.keywords = keywords; this.isDefault = isDefault;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Relation(String from, String rel, String to, String note) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Bridge(String category, String concept, List<String> classifyKeywords,
                         List<Attr> attributes, List<EnumVal> materials, List<EnumVal> finishes,
                         List<EnumVal> types, List<String> coverOnlyKeywords,
                         List<String> coverOnlyExclude, List<String> withCoverKeywords,
                         Map<String, List<String>> typeMap, double confidenceExact,
                         double confidenceMapped, List<Relation> relations, List<String> rules) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Lamp(String category, String concept, List<String> categoryKeywords,
                       List<Attr> attributes, List<String> exclusions,
                       List<String> exclusionExceptions, List<EnumVal> families,
                       String genericFamily, String weakFamilyRequiresPower,
                       List<String> emergencyHardFamilies, List<String> emergencyKeywords,
                       List<String> explosionKeywords, List<String> sensingKeywords,
                       List<String> correctionTubeKeywords, List<String> correctionWaterproofKeywords,
                       List<String> correctionCeilingKeywords, int maxCandidates, double maxPowerW,
                       Map<String, Double> weights, List<Relation> relations, List<String> rules) {
        public double w(String key) { return weights.getOrDefault(key, 0.0); }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    /** draft=true 为入库自动生成/待确认草稿（#66）：enabled 必须为 false，管理员确认后才启用，不自动生效。
     *  source 记录草稿来源（如入库批次与样本），人工新增为空。旧配置无此二字段时默认 false/null。 */
    public record GenericCategory(String category, String concept, boolean enabled,
                                  List<String> classifyKeywords, List<Attr> attributes,
                                  List<Relation> relations, List<String> rules,
                                  boolean draft, String source) {
        public GenericCategory withEnabledDraft(boolean e, boolean d, String src) {
            return new GenericCategory(category, concept, e, classifyKeywords, attributes,
                    relations, rules, d, src);
        }
    }

    private static volatile OntologyConfig cached;

    public static OntologyConfig get() {
        if (cached == null) {
            synchronized (OntologyConfig.class) {
                if (cached == null) cached = load();
            }
        }
        return cached;
    }

    static OntologyConfig load() {
        try (InputStream in = OntologyConfig.class
                .getResourceAsStream("/ontology/material-ontology.json")) {
            if (in == null) throw new IllegalStateException("缺少物料本体配置 /ontology/material-ontology.json");
            return parse(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("物料本体配置加载失败: " + e.getMessage(), e);
        }
    }

    public static OntologyConfig parse(String json) throws Exception {
        return new ObjectMapper().readValue(json, OntologyConfig.class);
    }

    public String toJson() throws Exception {
        return new ObjectMapper().writeValueAsString(this);
    }

    public OntologyConfig withVersion(String v) {
        return new OntologyConfig(v, description, bridge, lamp, genericCategories, synonyms);
    }
    public OntologyConfig withSynonyms(Map<String, String> syn) {
        return new OntologyConfig(version, description, bridge, lamp, genericCategories, syn);
    }

    /** 热生效（#62 在线编辑保存/回滚后调用，匹配引擎下一次调用即读新配置）。 */
    public static void replace(OntologyConfig cfg) { cached = cfg; }

    /** 保存前校验：结构完整、词典非空、权重/置信在合理区间、属性键不重复。 */
    public static java.util.List<String> validate(OntologyConfig c) {
        var errs = new java.util.ArrayList<String>();
        if (c == null) { errs.add("配置为空"); return errs; }
        if (c.bridge() == null) errs.add("缺桥架本体");
        if (c.lamp() == null) errs.add("缺灯具本体");
        if (errs.size() > 0) return errs;
        if (blank(c.bridge().category()) || empty(c.bridge().classifyKeywords()))
            errs.add("桥架品类名/识别词不能为空");
        if (blank(c.lamp().category()) || empty(c.lamp().categoryKeywords()))
            errs.add("灯具品类名/识别词不能为空");
        checkAttrs(errs, "桥架", c.bridge().attributes());
        checkAttrs(errs, "灯具", c.lamp().attributes());
        checkDict(errs, "材质词典", c.bridge().materials());
        checkDict(errs, "表面处理词典", c.bridge().finishes());
        checkDict(errs, "类型词典", c.bridge().types());
        checkDict(errs, "灯具族词典", c.lamp().families());
        if (c.bridge().typeMap() != null) c.bridge().typeMap().forEach((k, v) -> {
            if (blank(k) || empty(v)) errs.add("类型映射「" + k + "」目标不能为空");
        });
        range(errs, "桥架精确置信", c.bridge().confidenceExact(), 0, 1);
        range(errs, "桥架映射置信", c.bridge().confidenceMapped(), 0, 1);
        if (c.lamp().weights() == null || c.lamp().weights().isEmpty()) errs.add("灯具置信权重不能为空");
        else c.lamp().weights().forEach((k, v) -> range(errs, "灯具权重 " + k, v, -1, 1));
        if (c.lamp().maxCandidates() < 1 || c.lamp().maxCandidates() > 50)
            errs.add("灯具候选上限须在 1-50");
        if (c.synonyms() != null) c.synonyms().forEach((k, v) -> {
            if (blank(k) || blank(v)) errs.add("同义词异写/标准词不能为空");
            else if (k.equals(v)) errs.add("同义词「" + k + "」异写与标准词相同");
        });
        var catNames = new java.util.HashSet<String>();
        catNames.add(c.bridge().category()); catNames.add(c.lamp().category());
        if (c.genericCategories() != null) for (var g : c.genericCategories()) {
            if (blank(g.category()) || empty(g.classifyKeywords()))
                errs.add("通用品类名/识别词不能为空");
            else if (!catNames.add(g.category()))
                errs.add("品类名重复: " + g.category());
            if (g.draft() && g.enabled())
                errs.add("品类「" + g.category() + "」是待确认草稿，不能直接启用，须管理员确认");
            checkAttrs(errs, g.category(), g.attributes());
            if (g.attributes() != null) for (var a : g.attributes()) {
                if (!java.util.Set.of("enum", "number", "bool").contains(
                        a.type() == null ? "" : a.type()))
                    errs.add(g.category() + "属性 " + a.key() + " 类型须为 enum/number/bool");
                else if ("enum".equals(a.type()) && (a.values() == null || a.values().isEmpty()))
                    errs.add(g.category() + "属性 " + a.key() + " 枚举取值不能为空");
                else if ("bool".equals(a.type()) && empty(a.keywords()))
                    errs.add(g.category() + "属性 " + a.key() + " 布尔识别词不能为空");
                else if ("number".equals(a.type()) && blank(a.pattern()))
                    errs.add(g.category() + "属性 " + a.key() + " 数值正则不能为空");
            }
        }
        return errs;
    }
    private static boolean blank(String s) { return s == null || s.isBlank(); }
    private static boolean empty(java.util.Collection<?> c) { return c == null || c.isEmpty(); }
    private static void range(java.util.List<String> errs, String name, Double v, double lo, double hi) {
        if (v == null || v < lo || v > hi) errs.add(name + " 须在 " + lo + "~" + hi + "，当前 " + v);
    }
    private static void checkAttrs(java.util.List<String> errs, String cat, List<Attr> attrs) {
        if (empty(attrs)) { errs.add(cat + "属性不能为空"); return; }
        var seen = new java.util.HashSet<String>();
        for (var a : attrs) {
            if (blank(a.key()) || blank(a.label())) errs.add(cat + "属性键/名称不能为空");
            else if (!seen.add(a.key())) errs.add(cat + "属性键重复: " + a.key());
            if (a.weight() != null) range(errs, cat + "属性权重 " + a.key(), a.weight(), 0, 1);
            if (a.pattern() != null && !a.pattern().isBlank()) {
                try { java.util.regex.Pattern.compile(a.pattern()); }
                catch (Exception e) { errs.add(cat + "属性 " + a.key() + " 正则不合法"); }
            }
        }
    }
    private static void checkDict(java.util.List<String> errs, String name, List<EnumVal> dict) {
        if (empty(dict)) { errs.add(name + "不能为空"); return; }
        for (var v : dict)
            if (!Boolean.TRUE.equals(v.isDefault()) && empty(v.keywords()))
                errs.add(name + "「" + v.value() + "」识别词不能为空");
    }

    /** 枚举归一：按配置顺序首个关键词命中；无命中取 default 值。 */
    public static String enumOf(List<EnumVal> vals, String text) {
        String fallback = "";
        for (EnumVal v : vals) {
            if (Boolean.TRUE.equals(v.isDefault())) { fallback = v.value(); continue; }
            if (v.keywords() != null)
                for (String k : v.keywords()) if (text.contains(k)) return v.value();
        }
        return fallback;
    }

    public static boolean containsAny(String text, List<String> keys) {
        if (keys == null) return false;
        for (String k : keys) if (text.contains(k)) return true;
        return false;
    }

    /** 已启用通用品类按关键词分类；未启用模板不参与。 */
    /** 异写归一：内置碟阀→蝶阀（#69）+ 自主优化#72 自动/确认合并进本体的同义词表。
     *  长词优先替换，避免短词先吃掉长词；只改品名词，不碰材质/厚度/DN/压力/功率等硬属性词
     *  （提案生成侧已拦截，见 SelfOptimizeService）。 */
    public static String normalizeSynonyms(String text) {
        if (text == null) return "";
        String t = text.replace("碟阀", "蝶阀");
        try {
            Map<String, String> syn = get().synonyms();
            if (syn != null && !syn.isEmpty()) {
                var keys = new java.util.ArrayList<>(syn.keySet());
                keys.sort((a, b) -> Integer.compare(b.length(), a.length()));
                for (String k : keys)
                    if (k != null && !k.isBlank() && syn.get(k) != null)
                        t = t.replace(k, syn.get(k));
            }
        } catch (Exception ignored) { /* 配置未就绪时只用内置归一 */ }
        // 同义词目标可能是库内异写（如碟形阀→碟阀），再归一到标准词蝶阀对上识别词
        return t.replace("碟阀", "蝶阀");
    }

    public GenericCategory genericByText(String text) {
        if (genericCategories == null) return null;
        text = normalizeSynonyms(text);
        for (GenericCategory g : genericCategories)
            if (g.enabled() && !g.draft() && containsAny(text, g.classifyKeywords())) return g;
        return null;
    }

    public GenericCategory genericByCategory(String category) {
        if (genericCategories == null || category == null) return null;
        for (GenericCategory g : genericCategories)
            if (g.enabled() && !g.draft() && (category.contains(g.category())
                    || containsAny(category, g.classifyKeywords()))) return g;
        return null;
    }
}
