package com.inloe.poc.pricematch;

import com.inloe.poc.auth.PilotUserPrincipal;
import jakarta.annotation.PostConstruct;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 本体在线编辑（看板#62）：管理员改词典/权重/映射/品类启用，保存校验后
 * 落版本表 kb_ontology_version 并热替换内存配置（匹配下一次调用即生效）；
 * 历史版本可回滚（回滚生成新版本，不删历史）。试点单租户，缓存全局一份。
 */
@Service
public class OntologyService {
    private final JdbcTemplate jdbc;
    public OntologyService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @PostConstruct
    void init() {
        try {
            ensureTable();
            var rows = jdbc.queryForList(
                    "SELECT config_json FROM kb_ontology_version WHERE active=1 ORDER BY id DESC LIMIT 1");
            if (!rows.isEmpty()) {
                var cfg = OntologyConfig.parse(String.valueOf(rows.get(0).get("config_json")));
                if (OntologyConfig.validate(cfg).isEmpty()) OntologyConfig.replace(cfg);
            }
        } catch (Exception e) {
            // 表未迁移/库不可达时保留文件配置，不阻断启动
            System.err.println("[ontology] 版本表加载跳过，用文件配置: " + e.getMessage());
        }
        // 存量回填：自动草稿上线前入库的未知品类（如阀门批次）启动时补草稿+重分类，幂等
        try {
            var tenants = jdbc.queryForList(
                    "SELECT DISTINCT tenant_id FROM kb_ingest", String.class);
            for (String t : tenants) {
                var sys = new PilotUserPrincipal("system", "system", "", "系统回填",
                        t, null, "ADMIN", true, null);
                var r = backfillDrafts(sys);
                if (!r.isEmpty()) System.out.println("[ontology] 存量草稿回填 " + r);
            }
        } catch (Exception e) {
            System.err.println("[ontology] 存量草稿回填跳过: " + e.getMessage());
        }
    }

    void ensureTable() {
        jdbc.execute("CREATE TABLE IF NOT EXISTS kb_ontology_version ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT, tenant_id VARCHAR(64) NOT NULL,"
                + "version_label VARCHAR(64) NOT NULL, config_json MEDIUMTEXT NOT NULL,"
                + "note VARCHAR(500), active TINYINT NOT NULL DEFAULT 0,"
                + "created_by VARCHAR(64), created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,"
                + "KEY idx_kb_onto_active (tenant_id, active)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
    }

    public List<String> validate(PilotUserPrincipal u, OntologyConfig cfg) {
        PriceKbService.requireAdmin(u);
        return OntologyConfig.validate(cfg);
    }

    @Transactional
    public Map<String, Object> save(PilotUserPrincipal u, OntologyConfig cfg, String note)
            throws Exception {
        PriceKbService.requireAdmin(u);
        var errs = OntologyConfig.validate(cfg);
        if (!errs.isEmpty())
            throw new PriceMatchService.PmException(400, "ONTOLOGY_INVALID",
                    "本体校验未通过：" + String.join("；", errs));
        ensureTable();
        String label = "v" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        var versioned = cfg.withVersion(label);
        jdbc.update("UPDATE kb_ontology_version SET active=0 WHERE tenant_id=?", u.tenantId());
        jdbc.update("INSERT INTO kb_ontology_version(tenant_id,version_label,config_json,note,active,created_by)"
                        + " VALUES(?,?,?,?,1,?)",
                u.tenantId(), label, versioned.toJson(), note, u.username());
        OntologyConfig.replace(versioned);
        return Map.of("version", label, "active", true, "hotReloaded", true);
    }

    public List<Map<String, Object>> versions(PilotUserPrincipal u) {
        PriceKbService.requireAdmin(u);
        ensureTable();
        return jdbc.queryForList("SELECT id,version_label,note,active,created_by,created_at"
                + " FROM kb_ontology_version WHERE tenant_id=? ORDER BY id DESC LIMIT 50", u.tenantId());
    }

    @Transactional
    public Map<String, Object> rollback(PilotUserPrincipal u, long versionId) throws Exception {
        PriceKbService.requireAdmin(u);
        ensureTable();
        var rows = jdbc.queryForList("SELECT version_label,config_json FROM kb_ontology_version"
                + " WHERE id=? AND tenant_id=?", versionId, u.tenantId());
        if (rows.isEmpty())
            throw new PriceMatchService.PmException(404, "ONTOLOGY_VERSION_NOT_FOUND", "本体版本不存在");
        var cfg = OntologyConfig.parse(String.valueOf(rows.get(0).get("config_json")));
        return save(u, cfg, "回滚到 " + rows.get(0).get("version_label") + " (#" + versionId + ")");
    }

    // ---------- 新增品类与入库自动草稿（看板#66） ----------
    /** 人工新增品类：管理员表单提交，校验后落版本热生效；enabled 由管理员勾选决定。 */
    @Transactional
    public Map<String, Object> addCategory(PilotUserPrincipal u,
            OntologyConfig.GenericCategory cat) throws Exception {
        PriceKbService.requireAdmin(u);
        if (cat == null || cat.category() == null || cat.category().isBlank())
            throw new PriceMatchService.PmException(400, "CATEGORY_EMPTY", "品类名称不能为空");
        var cur = OntologyConfig.get();
        var list = new java.util.ArrayList<>(
                cur.genericCategories() == null ? List.of() : cur.genericCategories());
        var clean = new OntologyConfig.GenericCategory(cat.category().trim(),
                cat.concept() == null || cat.concept().isBlank()
                        ? cat.category().trim() : cat.concept().trim(),
                cat.enabled(), cat.classifyKeywords(), cat.attributes(),
                cat.relations() == null ? List.of() : cat.relations(),
                cat.rules() == null || cat.rules().isEmpty()
                        ? List.of("硬约束不满足排除，疑似候选人工确认", "价格只引用知识库行")
                        : cat.rules(),
                false, null);
        list.add(clean);
        var next = new OntologyConfig(cur.version(), cur.description(), cur.bridge(),
                cur.lamp(), list);
        var out = new java.util.LinkedHashMap<>(save(u, next,
                "新增品类「" + clean.category() + "」" + (clean.enabled() ? "并启用" : "（未启用）")));
        out.put("category", clean.category()); out.put("enabled", clean.enabled());
        return out;
    }

    /** 管理员确认草稿：draft->正式并启用，落版本热生效。此前草稿不参与分类/匹配。 */
    @Transactional
    public Map<String, Object> confirmDraft(PilotUserPrincipal u, String category)
            throws Exception {
        PriceKbService.requireAdmin(u);
        var cur = OntologyConfig.get();
        var list = new java.util.ArrayList<OntologyConfig.GenericCategory>();
        boolean found = false;
        for (var g : cur.genericCategories() == null
                ? List.<OntologyConfig.GenericCategory>of() : cur.genericCategories()) {
            if (g.category().equals(category) && g.draft()) {
                found = true;
                list.add(g.withEnabledDraft(true, false,
                        (g.source() == null ? "" : g.source() + "；") + "管理员确认启用"));
            } else list.add(g);
        }
        if (!found) throw new PriceMatchService.PmException(404, "DRAFT_NOT_FOUND",
                "待确认草稿品类不存在: " + category);
        var out = new java.util.LinkedHashMap<>(save(u,
                new OntologyConfig(cur.version(), cur.description(), cur.bridge(),
                        cur.lamp(), list),
                "确认启用本体草稿「" + category + "」"));
        out.put("category", category); out.put("enabled", true);
        return out;
    }

    /** 驳回草稿：仅删 draft 品类，正式品类不可由此删除。 */
    @Transactional
    public Map<String, Object> rejectDraft(PilotUserPrincipal u, String category)
            throws Exception {
        PriceKbService.requireAdmin(u);
        var cur = OntologyConfig.get();
        var list = new java.util.ArrayList<OntologyConfig.GenericCategory>();
        boolean found = false;
        for (var g : cur.genericCategories() == null
                ? List.<OntologyConfig.GenericCategory>of() : cur.genericCategories()) {
            if (g.category().equals(category) && g.draft()) found = true;
            else list.add(g);
        }
        if (!found) throw new PriceMatchService.PmException(404, "DRAFT_NOT_FOUND",
                "待确认草稿品类不存在: " + category);
        var out = new java.util.LinkedHashMap<>(save(u,
                new OntologyConfig(cur.version(), cur.description(), cur.bridge(),
                        cur.lamp(), list),
                "驳回本体草稿「" + category + "」"));
        out.put("category", category); out.put("rejected", true);
        return out;
    }

    /**
     * 入库预览发现新品类自动生成本体草稿（#66）：未知品类（分类=其他）同类样本>=2 行才生成，
     * 单行杂项（如抵押物料）不生成。草稿 enabled=false 不参与分类/匹配，管理员在物料本体页
     * 确认后才启用。命中未启用模板（如电线电缆）时把模板转草稿待确认，不重复建。
     * 返回本次新生成/转草稿的品类清单（无则空，不落版本）。
     */
    @Transactional
    public List<Map<String, Object>> generateDraftsFromIngest(PilotUserPrincipal u,
            long ingestId) throws Exception {
        PriceKbService.requireAdmin(u);
        var rows = jdbc.queryForList(
                "SELECT id,name,spec_text,category FROM kb_ingest_row WHERE ingest_id=?"
                + " AND COALESCE(excluded,0)=0", ingestId);
        var cur = OntologyConfig.get();
        var drafts = inferDrafts(rows, cur, ingestId);
        if (drafts.isEmpty()) {
            // 已有草稿品类（如阀门）的新批次行直接重分类显示，不再停在「其他」
            reclassifyRows(rows, cur, ingestId);
            return List.of();
        }
        var list = new java.util.ArrayList<>(
                cur.genericCategories() == null ? List.of() : cur.genericCategories());
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (var d : drafts) {
            int idx = -1;
            for (int i = 0; i < list.size(); i++)
                if (list.get(i).category().equals(d.category())) idx = i;
            if (idx >= 0) list.set(idx, d); else list.add(d);
            out.add(Map.of("category", d.category(), "draft", true, "enabled", false,
                    "source", d.source() == null ? "" : d.source(),
                    "classifyKeywords", d.classifyKeywords(),
                    "attributeCount", d.attributes().size()));
        }
        save(u, new OntologyConfig(cur.version(), cur.description(), cur.bridge(),
                cur.lamp(), list),
                "入库批次#" + ingestId + " 自动生成本体草稿 " + out.size() + " 个（待管理员确认）");
        // 预览行品类同步为草稿品类（如阀门），不再显示「其他」；草稿确认前仍不参与匹配
        reclassifyRows(rows, OntologyConfig.get(), ingestId);
        return out;
    }


    /**
     * 预定品类入库后自动更新该品类本体（Boss 2026-12-31 追问）：此前预定品类直接跳过
     * 草稿生成、本体不更新。现按本批行增量合并：新识别词（品名词）与新属性
     * （DN/压力/材质等推断）只增不删，落新版本可回滚；草稿品类保持草稿待确认，
     * 已启用品类合并后热生效；本体无此品类则建草稿待确认，不自动启用。
     * 桥架/灯具为内置本体（非通用品类），明示不走此路、词典在编辑本体维护。
     */
    @Transactional
    public Map<String, Object> updatePresetCategoryFromIngest(PilotUserPrincipal u,
            long ingestId, String preset) throws Exception {
        PriceKbService.requireAdmin(u);
        String cat = preset == null ? "" : preset.trim();
        if (cat.isBlank()) return Map.of("updated", false, "reason", "未预定品类");
        if (cat.equals("桥架") || cat.equals("灯具"))
            return Map.of("updated", false, "category", cat,
                    "reason", "桥架/灯具为内置本体，词典请在物料本体编辑维护");
        var rows = jdbc.queryForList(
                "SELECT id,name,spec_text,category FROM kb_ingest_row WHERE ingest_id=?"
                + " AND category=? AND COALESCE(excluded,0)=0 AND name<>''", ingestId, cat);
        if (rows.isEmpty()) return Map.of("updated", false, "category", cat,
                "reason", "本批无该品类有效行（抽取0行时不更新本体）");
        var cur = OntologyConfig.get();
        var list = new java.util.ArrayList<>(
                cur.genericCategories() == null ? List.of() : cur.genericCategories());
        int idx = -1;
        for (int i = 0; i < list.size(); i++)
            if (list.get(i).category().equals(cat)) idx = i;
        // 本批新识别词：品名词推断（阀门归阀种词、洁具归蹲便器/地漏等），去重限量防污染
        var keywords = new java.util.LinkedHashSet<String>();
        if (idx >= 0 && list.get(idx).classifyKeywords() != null)
            keywords.addAll(list.get(idx).classifyKeywords());
        var addedKw = new java.util.ArrayList<String>();
        for (var r : rows) {
            String noun = nounOf(String.valueOf(r.getOrDefault("name", "")));
            if (noun == null || noun.equals(cat) || keywords.contains(noun)) continue;
            if (addedKw.size() >= 30) break;
            keywords.add(noun); addedKw.add(noun);
        }
        if (keywords.isEmpty()) keywords.add(cat);
        // 属性增量：推断出的新属性键补入，已有属性不覆盖（权重/硬软以管理员编辑为准）
        var attrs = new java.util.ArrayList<OntologyConfig.Attr>();
        if (idx >= 0 && list.get(idx).attributes() != null) attrs.addAll(list.get(idx).attributes());
        var addedAttrs = new java.util.ArrayList<String>();
        for (var a : inferAttrs(rows))
            if (attrs.stream().noneMatch(x -> x.key().equals(a.key()))) {
                attrs.add(a); addedAttrs.add(a.label());
            }
        boolean isNew = idx < 0;
        if (!isNew && addedKw.isEmpty() && addedAttrs.isEmpty())
            return Map.of("updated", false, "category", cat,
                    "reason", "本批无新识别词/新属性，本体已覆盖");
        String src = "入库批次#" + ingestId + " 预定品类自动更新，样本" + rows.size() + "行";
        OntologyConfig.GenericCategory merged;
        if (isNew) {
            merged = new OntologyConfig.GenericCategory(cat,
                    cat + "（预定品类入库自动建草稿，待管理员核对后确认启用）",
                    false, List.copyOf(keywords), attrs,
                    List.of(new OntologyConfig.Relation(cat, "规格由", "属性组合",
                            "自动生成，确认前可编辑")),
                    List.of("硬约束不满足排除，疑似候选人工确认", "价格只引用知识库行"),
                    true, src);
            list.add(merged);
        } else {
            var g = list.get(idx);
            merged = new OntologyConfig.GenericCategory(g.category(), g.concept(),
                    g.enabled(), List.copyOf(keywords), attrs,
                    g.relations(), g.rules(), g.draft(),
                    (g.source() == null || g.source().isBlank() ? "" : g.source() + "；") + src);
            list.set(idx, merged);
        }
        var saved = save(u, new OntologyConfig(cur.version(), cur.description(),
                cur.bridge(), cur.lamp(), list),
                "预定品类「" + cat + "」入库批次#" + ingestId + " 自动更新本体：+识别词"
                + addedKw.size() + " +属性" + addedAttrs.size()
                + (merged.draft() ? "（草稿待确认）" : "（已启用热生效）"));
        var out = new java.util.LinkedHashMap<String, Object>();
        out.put("updated", true); out.put("category", cat);
        out.put("addedKeywords", addedKw); out.put("addedAttributes", addedAttrs);
        out.put("draft", merged.draft()); out.put("enabled", merged.enabled());
        out.put("version", saved.get("version")); out.put("sampleRows", rows.size());
        return out;
    }

    /** 阀门统一品类：球阀/闸阀/截止阀/减压阀/止回阀等一律归「阀门」，不再按阀种碎片分组。 */
    static final List<String> VALVE_KEYWORDS = List.of(
            "阀门", "球阀", "闸阀", "蝶阀", "截止阀", "止回阀", "减压阀", "安全阀",
            "排气阀", "疏水阀", "平衡阀", "调节阀", "电磁阀", "角阀", "旋塞阀",
            "浮球阀", "呼吸阀", "泄压阀", "电动阀", "气动阀", "针型阀", "柱塞阀", "隔膜阀");

    static final List<String> NOUN_HINTS = List.of(
            "配电箱", "配电柜", "控制柜", "水泵", "风机", "空调",
            "水管", "排水管", "给水管", "钢管", "管材", "型钢", "钢筋",
            "钢板", "开关", "插座", "断路器", "接触器", "变压器", "涂料", "油漆", "瓷砖",
            "地板", "水泥", "砂石", "门窗", "防火门", "玻璃", "保温", "防水", "卷材",
            "风管", "水箱", "洁具", "坐便器", "洗脸盆", "水龙头", "地漏", "弯头", "三通",
            "法兰", "螺栓", "支架", "吊架", "线管", "母线", "发电机", "电梯", "锅炉",
            "接头", "过滤器", "压力表", "倒流防止器", "真空破坏器", "软接头");

    /** 纯函数推断草稿（可单测）：rows 含 name/spec_text/category。 */
    static List<OntologyConfig.GenericCategory> inferDrafts(
            List<Map<String, Object>> rows, OntologyConfig cur, long ingestId) {
        // 已启用品类名/识别词命中行不算新品类
        Map<String, List<Map<String, Object>>> groups = new java.util.LinkedHashMap<>();
        Map<String, OntologyConfig.GenericCategory> templateHit =
                new java.util.LinkedHashMap<>();
        for (var r : rows) {
            String name = String.valueOf(r.getOrDefault("name", ""));
            String spec = r.get("spec_text") == null ? "" : String.valueOf(r.get("spec_text"));
            String cat = r.get("category") == null ? "" : String.valueOf(r.get("category"));
            if (!"其他".equals(cat) && !cat.isBlank()) continue;
            String text = name + " " + spec;
            // 命中未启用模板/已有草稿：转草稿待确认（已有草稿不重复）
            OntologyConfig.GenericCategory hit = null;
            if (cur.genericCategories() != null)
                for (var g : cur.genericCategories())
                    if (!g.enabled() && OntologyConfig.containsAny(
                            PriceKbService.norm(text), g.classifyKeywords())) hit = g;
            if (hit != null) {
                if (!hit.draft()) templateHit.put(hit.category(), hit);
                groups.computeIfAbsent(hit.category(), k -> new java.util.ArrayList<>()).add(r);
                continue;
            }
            String noun = nounOf(name);
            if (noun == null) continue; // 单行杂项由同名>=2兜底判定，见 nounOf
            groups.computeIfAbsent(noun, k -> new java.util.ArrayList<>()).add(r);
        }
        List<OntologyConfig.GenericCategory> out = new java.util.ArrayList<>();
        for (var e : groups.entrySet()) {
            var samples = e.getValue();
            if (samples.size() < 2) continue; // 同类>=2行才生成
            String category = e.getKey();
            String sampleNames = String.join("、", samples.stream()
                    .map(r -> String.valueOf(r.get("name"))).distinct().limit(3).toList());
            String source = "入库批次#" + ingestId + " 自动生成，样本" + samples.size()
                    + "行：" + sampleNames;
            var tpl = templateHit.get(category);
            if (tpl != null) {
                out.add(tpl.withEnabledDraft(false, true, source + "（原模板未启用，转草稿待确认）"));
                continue;
            }
            // 已有同名正式/草稿品类不重复
            if (cur.genericCategories() != null && cur.genericCategories().stream()
                    .anyMatch(g -> g.category().equals(category))) continue;
            out.add(new OntologyConfig.GenericCategory(category,
                    category + "（入库自动草稿，待管理员核对属性后确认启用）",
                    false, "阀门".equals(category) ? VALVE_KEYWORDS : List.of(category),
                    inferAttrs(samples),
                    List.of(new OntologyConfig.Relation(category, "规格由", "属性组合",
                            "自动草稿，确认前可编辑")),
                    List.of("硬约束不满足排除，疑似候选人工确认", "价格只引用知识库行"),
                    true, source));
        }
        return out;
    }


    /** 品类词推断：含「阀」一律阀门；命中词表用词表；否则用清洗后品名兜底（未知品类也能生成草稿，
     *  同名>=2 才成组，单行杂项如抵押物料仍不生成）。 */
    static String nounOf(String name) {
        if (name == null || name.isBlank()) return null;
        if (name.contains("阀")) return "阀门";
        for (String h : NOUN_HINTS) if (name.contains(h)) return h;
        String clean = name.replaceAll("\\(.*\\)", "").replaceAll("（.*）", "")
                .replaceAll("^(不锈钢|全铜|铜|铸铁|球墨铸铁|弹性座封铸铁|镀锌|热镀锌|PVC|PPR|PE|铝合金|橡胶)+", "")
                .trim();
        return clean.length() >= 2 && clean.length() <= 12 ? clean : null;
    }

    /** 把预览行品类重分类为已生成/已有草稿品类（显示阀门而非其他）；仅改 category 显示，
     *  草稿确认启用前不参与匹配。rows 需含 id/name/spec_text/category。 */
    int reclassifyRows(List<Map<String, Object>> rows, OntologyConfig cur, long ingestId) {
        var draftCats = new java.util.HashSet<String>();
        if (cur.genericCategories() != null)
            for (var g : cur.genericCategories()) if (g.draft()) draftCats.add(g.category());
        if (draftCats.isEmpty()) return 0;
        int n = 0;
        for (var r : rows) {
            if (!"其他".equals(String.valueOf(r.getOrDefault("category", "")))) continue;
            String noun = nounOf(String.valueOf(r.getOrDefault("name", "")));
            if (noun == null || !draftCats.contains(noun) || r.get("id") == null) continue;
            n += jdbc.update("UPDATE kb_ingest_row SET category=? WHERE id=? AND ingest_id=?",
                    noun, ((Number) r.get("id")).longValue(), ingestId);
        }
        return n;
    }

    /**
     * 存量回填（自动草稿上线前入库批次）：扫描全部「其他」入库行生成草稿并重分类，
     * 已发布物料 kb_item 同步改品类+dedupe_key。幂等：重分类后不再命中。
     */
    @Transactional
    public List<Map<String, Object>> backfillDrafts(PilotUserPrincipal u) throws Exception {
        PriceKbService.requireAdmin(u);
        var rows = jdbc.queryForList(
                "SELECT r.id,r.ingest_id,r.name,r.spec_text,r.category FROM kb_ingest_row r"
                + " JOIN kb_ingest i ON i.id=r.ingest_id WHERE i.tenant_id=?"
                + " AND r.category='其他' AND COALESCE(r.excluded,0)=0", u.tenantId());
        if (rows.isEmpty()) return List.of();
        var cur = OntologyConfig.get();
        var drafts = inferDrafts(rows, cur, 0);
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        if (!drafts.isEmpty()) {
            var list = new java.util.ArrayList<>(
                    cur.genericCategories() == null ? List.of() : cur.genericCategories());
            for (var d : drafts) {
                int idx = -1;
                for (int i = 0; i < list.size(); i++)
                    if (list.get(i).category().equals(d.category())) idx = i;
                if (idx >= 0) list.set(idx, d); else list.add(d);
                out.add(Map.of("category", d.category(), "draft", true, "enabled", false,
                        "source", "存量回填", "attributeCount", d.attributes().size()));
            }
            save(u, new OntologyConfig(cur.version(), cur.description(), cur.bridge(),
                    cur.lamp(), list),
                    "存量入库行回填本体草稿 " + out.size() + " 个（待管理员确认）");
        }
        // 按批次重分类预览/已发布行
        var byIngest = new java.util.LinkedHashMap<Long, List<Map<String, Object>>>();
        for (var r : rows) byIngest.computeIfAbsent(
                ((Number) r.get("ingest_id")).longValue(), k -> new java.util.ArrayList<>()).add(r);
        int reclassified = 0;
        for (var e : byIngest.entrySet())
            reclassified += reclassifyRows(e.getValue(), OntologyConfig.get(), e.getKey());
        // 已发布物料同步品类（阀门等草稿品类），dedupe_key 随品类重算防后续重复建物
        var draftCats = new java.util.HashSet<String>();
        for (var g : OntologyConfig.get().genericCategories() == null
                ? List.<OntologyConfig.GenericCategory>of()
                : OntologyConfig.get().genericCategories())
            if (g.draft()) draftCats.add(g.category());
        int items = 0;
        if (!draftCats.isEmpty()) {
            var kbRows = jdbc.queryForList(
                    "SELECT id,name,spec_text,brand,unit FROM kb_item WHERE tenant_id=?"
                    + " AND category='其他'", u.tenantId());
            for (var r : kbRows) {
                String noun = nounOf(String.valueOf(r.getOrDefault("name", "")));
                if (noun == null || !draftCats.contains(noun)) continue;
                String key = PriceKbService.itemKey(noun, String.valueOf(r.get("name")),
                        r.get("spec_text") == null ? "" : String.valueOf(r.get("spec_text")),
                        r.get("brand") == null ? "" : String.valueOf(r.get("brand")),
                        r.get("unit") == null ? "" : String.valueOf(r.get("unit")));
                try {
                    items += jdbc.update("UPDATE kb_item SET category=?,dedupe_key=? WHERE id=?",
                            noun, key, ((Number) r.get("id")).longValue());
                } catch (Exception dup) { /* 撞键保留原样，人工处理 */ }
            }
        }
        if (out.isEmpty() && reclassified == 0 && items == 0) return List.of();
        out.add(Map.of("reclassifiedRows", reclassified, "reclassifiedItems", items));
        return out;
    }

    /** 从样本规格推断属性：DN/尺寸/压力/功率/电压/材质，无命中给规格型号枚举兜底。 */
    static List<OntologyConfig.Attr> inferAttrs(List<Map<String, Object>> samples) {
        String all = String.join(" ", samples.stream().map(r ->
                r.get("name") + " " + (r.get("spec_text") == null ? "" : r.get("spec_text")))
                .toList());
        var attrs = new java.util.ArrayList<OntologyConfig.Attr>();
        var materials = new java.util.LinkedHashMap<String, List<String>>();
        for (String m : List.of("不锈钢", "镀锌", "铜", "铸铁", "PVC", "PPR", "PE", "铝合金"))
            if (all.toUpperCase().contains(m)) materials.put(m, List.of(m));
        if (materials.size() >= 2) attrs.add(new OntologyConfig.Attr("material", "材质",
                "enum", true, "自动推断，确认前核对", 0.25, null, null, materials));
        if (all.matches("(?s).*DN\\s*\\d+.*")) attrs.add(new OntologyConfig.Attr("dn",
                "公称直径DN", "number", true, "自动推断", 0.3, "DN\\s*(\\d+(?:\\.\\d+)?)",
                null, null));
        if (all.matches("(?s).*\\d+(\\.\\d+)?\\s*MPa.*")) attrs.add(new OntologyConfig.Attr(
                "pressure", "压力MPa", "number", true, "自动推断", 0.2,
                "(\\d+(?:\\.\\d+)?)\\s*MPa", null, null));
        if (all.matches("(?s).*\\d+(\\.\\d+)?\\s*(kW|KW).*")) attrs.add(new OntologyConfig.Attr(
                "powerKw", "功率kW", "number", true, "自动推断", 0.25,
                "(\\d+(?:\\.\\d+)?)\\s*(?:kW|KW)", null, null));
        if (all.matches("(?s).*\\d+(\\.\\d+)?\\s*mm.*")) attrs.add(new OntologyConfig.Attr(
                "sizeMm", "尺寸mm", "number", false, "自动推断", 0.15,
                "(\\d+(?:\\.\\d+)?)\\s*mm", null, null));
        if (attrs.isEmpty()) {
            var models = new java.util.LinkedHashMap<String, List<String>>();
            for (var r : samples) {
                String spec = r.get("spec_text") == null ? ""
                        : String.valueOf(r.get("spec_text")).trim();
                if (!spec.isBlank() && models.size() < 8)
                    models.putIfAbsent(spec, List.of(spec));
            }
            if (models.isEmpty()) models.put("标准", List.of("标准"));
            attrs.add(new OntologyConfig.Attr("model", "规格型号", "enum", true,
                    "自动推断，确认前核对取值", 0.3, null, null, models));
        }
        return attrs;
    }

}
