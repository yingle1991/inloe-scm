package com.inloe.poc.pricematch;

import com.inloe.poc.auth.PilotUserPrincipal;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 公司价格知识库（看板#49 P0+P1，ALLAN 拍板口径）：
 * 价格入库一次持续积累，日常新清单只传清单；同物料多供应商候选全部并列人选不预选；
 * 时效12个月过期提醒、过期价标示可用；试点期库管理员=ADMIN，经办只看自己清单候选；
 * 753行种子生效日期缺失先按生效并明示。红线：定价只来自 kb_price 已入库记录，模型不定价。
 */
@Service
public class PriceKbService {
    private final JdbcTemplate jdbc;
    private final BaiduOcrClient ocr;
    public PriceKbService(JdbcTemplate jdbc) { this(jdbc, null); }
    @org.springframework.beans.factory.annotation.Autowired
    public PriceKbService(JdbcTemplate jdbc, BaiduOcrClient ocr) {
        this.jdbc = jdbc; this.ocr = ocr;
    }
    public Map<String, Object> ocrStatus(PilotUserPrincipal u) {
        requireAdmin(u);
        return ocr == null ? Map.of("provider", "baidu-table-v2", "configured", false,
                "tokenOk", false) : ocr.status();
    }

    static void requireAdmin(PilotUserPrincipal u) {
        if (!"ADMIN".equals(u.role()))
            throw new PriceMatchService.PmException(403, "KB_ADMIN_ONLY",
                    "价格库管理员（试点期 ADMIN）才能入库/发布/种子迁移");
    }
    static String sha(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
    static String norm(String s) { return s == null ? "" : s.replaceAll("\\s+", "").toUpperCase(); }

    /** 品类归一：词表来自物料本体配置（#57）。桥架配件归桥架；已启用通用品类按配置识别。 */
    public static String classifyCategory(String name, String spec) {
        String t = norm(name) + norm(spec);
        var onto = OntologyConfig.get();
        if (OntologyConfig.containsAny(t, onto.bridge().classifyKeywords()))
            return onto.bridge().category();
        if (!LampSpecParser.parse(name, spec).family().isEmpty()) return onto.lamp().category();
        var generic = onto.genericByText(t);
        return generic != null ? generic.category() : "其他";
    }
    /** 预定品类整批覆盖自动识别（#67），不再碎片化成开关/插座/其他等；未预定走自动识别。 */
    public static String resolveIngestCategory(String preset, String name, String spec) {
        return preset == null || preset.isBlank() ? classifyCategory(name, spec) : preset.trim();
    }
    static String itemKey(String category, String name, String spec, String brand, String unit) {
        // 规格归一：200×100×1.5 与 200*100*1.5 同物；单位 米/m 同义
        String specN = norm(spec).replace("×", "*").replace("X", "*");
        String unitN = norm(unit).replace("米", "M");
        return sha(category + "|" + norm(name) + "|" + specN + "|" + norm(brand) + "|" + unitN);
    }
    static String aliasKey(String name, String spec) { return sha(norm(name) + "|" + norm(spec)); }

    /** 时效标示：合同日期缺失明示；超12个月标已过期但可用（ALLAN 拍板）。 */
    public static String priceLabel(LocalDate contractDate, boolean dateMissing, LocalDate today) {
        if (dateMissing || contractDate == null) return "来源日期缺失，先按生效";
        if (contractDate.isBefore(today.minusMonths(12)))
            return "已过期（合同价超12个月，标示可用，确认前复核时效）";
        return "生效中（合同日 " + contractDate + "）";
    }
    public static boolean isExpired(LocalDate contractDate, boolean dateMissing, LocalDate today) {
        return !dateMissing && contractDate != null && contractDate.isBefore(today.minusMonths(12));
    }

    long upsertItem(String tenant, String category, String name, String spec, String brand,
                    String unit, String actor) {
        String key = itemKey(category, name, spec, brand, unit);
        List<Long> found = jdbc.queryForList(
                "SELECT id FROM kb_item WHERE tenant_id=? AND dedupe_key=?", Long.class, tenant, key);
        if (!found.isEmpty()) return found.get(0);
        String material = "桥架".equals(category) ? SpecParser.parse(name, spec).material() : null;
        String specJson = "灯具".equals(category)
                ? "{\"family\":\"" + LampSpecParser.parse(name, spec).family() + "\"}" : null;
        GeneratedKeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(c -> { var ps = c.prepareStatement(
            "INSERT INTO kb_item(tenant_id,category,name,spec_text,material,brand,unit,spec_json,dedupe_key,created_by)"
            + " VALUES(?,?,?,?,?,?,?,?,?,?)", new String[]{"id"});
            ps.setString(1, tenant); ps.setString(2, category); ps.setString(3, name);
            ps.setString(4, spec); ps.setString(5, material);
            ps.setString(6, brand == null || brand.isBlank() ? null : brand);
            ps.setString(7, unit); ps.setString(8, specJson); ps.setString(9, key);
            ps.setString(10, actor); return ps; }, kh);
        return kh.getKey().longValue();
    }

    /** 种子迁移：试点价格库版本行 -> 知识库。幂等（source_ref 唯一），日期缺失先按生效。 */
    @Transactional
    public Map<String, Object> seed(PilotUserPrincipal u, List<Long> versionIds) {
        requireAdmin(u);
        int items = 0, prices = 0, skipped = 0;
        for (Long vid : versionIds) {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT i.* FROM pm_price_item i JOIN pm_price_library_version v ON v.id=i.version_id"
                    + " WHERE i.version_id=? AND v.tenant_id=?", vid, u.tenantId());
            for (Map<String, Object> r : rows) {
                String ref = "pm_item:" + r.get("id");
                Integer exists = jdbc.queryForObject(
                        "SELECT COUNT(*) FROM kb_price WHERE tenant_id=? AND source_ref=?",
                        Integer.class, u.tenantId(), ref);
                if (exists != null && exists > 0) { skipped++; continue; }
                String name = String.valueOf(r.get("name"));
                String spec = r.get("spec_text") == null ? "" : String.valueOf(r.get("spec_text"));
                String category = classifyCategory(name, spec);
                long itemId = upsertItem(u.tenantId(), category, name, spec, "",
                        String.valueOf(r.get("unit")), u.username());
                jdbc.update("INSERT INTO kb_price(tenant_id,kb_item_id,supplier,price_ex_tax,tax_rate,"
                        + "source_type,source_ref,source_row,date_missing,status,created_by)"
                        + " VALUES(?,?,NULL,?,?, 'SEED',?,?,1,'ACTIVE',?)",
                        u.tenantId(), itemId, r.get("price_ex_tax"), r.get("tax_rate"), ref,
                        r.get("source_row"), u.username());
                prices++;
            }
        }
        // 已确认映射转别名初始计数
        int aliasSeeded = 0;
        List<Map<String, Object>> confirmed = jdbc.queryForList(
                "SELECT l.name,l.spec_text,kp.kb_item_id FROM pm_quote_line l"
                + " JOIN pm_quote_project p ON p.id=l.project_id"
                + " JOIN kb_price kp ON kp.tenant_id=p.tenant_id AND kp.source_ref=CONCAT('pm_item:',l.confirmed_item_id)"
                + " WHERE p.tenant_id=? AND l.confirmed_item_id IS NOT NULL", u.tenantId());
        for (Map<String, Object> c : confirmed) {
            aliasFeedback(u.tenantId(), String.valueOf(c.get("name")),
                    c.get("spec_text") == null ? "" : String.valueOf(c.get("spec_text")),
                    ((Number) c.get("kb_item_id")).longValue(), true, "试点已确认映射迁移");
            aliasSeeded++;
        }
        items = jdbc.queryForObject("SELECT COUNT(*) FROM kb_item WHERE tenant_id=?",
                Integer.class, u.tenantId());
        return Map.of("kbItems", items, "pricesSeeded", prices, "skippedExisting", skipped,
                "aliasSeeded", aliasSeeded);
    }

    void aliasFeedback(String tenant, String name, String spec, Long kbItemId,
                       boolean confirm, String reason) {
        String key = aliasKey(name, spec);
        int n = jdbc.update("UPDATE kb_alias SET "
                + (confirm ? "confirm_count=confirm_count+1" : "reject_count=reject_count+1")
                + ",last_reason=? WHERE tenant_id=? AND alias_key=? AND kb_item_id"
                + (kbItemId == null ? " IS NULL" : "=?"),
                kbItemId == null ? new Object[]{reason, tenant, key}
                        : new Object[]{reason, tenant, key, kbItemId});
        if (n == 0) jdbc.update("INSERT INTO kb_alias(tenant_id,alias_name,alias_spec,alias_key,"
                + "kb_item_id,confirm_count,reject_count,last_reason) VALUES(?,?,?,?,?,?,?,?)",
                tenant, name, spec, key, kbItemId, confirm ? 1 : 0, confirm ? 0 : 1, reason);
    }

    public Map<String, Object> stats(PilotUserPrincipal u) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", jdbc.queryForObject("SELECT COUNT(*) FROM kb_item WHERE tenant_id=?",
                Integer.class, u.tenantId()));
        out.put("activePrices", jdbc.queryForObject(
                "SELECT COUNT(*) FROM kb_price WHERE tenant_id=? AND status='ACTIVE'",
                Integer.class, u.tenantId()));
        out.put("expiredPrices", jdbc.queryForObject(
                "SELECT COUNT(*) FROM kb_price WHERE tenant_id=? AND status='ACTIVE'"
                + " AND date_missing=0 AND contract_date < DATE_SUB(CURDATE(), INTERVAL 12 MONTH)",
                Integer.class, u.tenantId()));
        out.put("dateMissingPrices", jdbc.queryForObject(
                "SELECT COUNT(*) FROM kb_price WHERE tenant_id=? AND status='ACTIVE' AND date_missing=1",
                Integer.class, u.tenantId()));
        out.put("byCategory", jdbc.queryForList(
                "SELECT i.category,COUNT(DISTINCT i.id) items,COUNT(p.id) prices FROM kb_item i"
                + " LEFT JOIN kb_price p ON p.kb_item_id=i.id AND p.status='ACTIVE'"
                + " WHERE i.tenant_id=? GROUP BY i.category", u.tenantId()));
        out.put("aliasCount", jdbc.queryForObject("SELECT COUNT(*) FROM kb_alias WHERE tenant_id=?",
                Integer.class, u.tenantId()));
        out.put("snapshot", snapshot(u.tenantId()));
        return out;
    }
    String snapshot(String tenant) {
        Long maxIngest = jdbc.queryForObject(
                "SELECT COALESCE(MAX(id),0) FROM kb_ingest WHERE tenant_id=? AND status='PUBLISHED'",
                Long.class, tenant);
        Integer prices = jdbc.queryForObject(
                "SELECT COUNT(*) FROM kb_price WHERE tenant_id=? AND status='ACTIVE'",
                Integer.class, tenant);
        return "kb-ingest" + maxIngest + "-prices" + prices;
    }

    /** 日常只传清单：不绑价格库版本，记知识库快照。 */
    @Transactional
    public Map<String, Object> importQuoteKb(PilotUserPrincipal u, String name, byte[] bytes)
            throws Exception {
        PriceMatchService.requireWrite(u);
        List<ExcelImporter.QuoteRow> rows = ExcelImporter.importQuote(
                new java.io.ByteArrayInputStream(bytes));
        if (rows.isEmpty()) throw new PriceMatchService.PmException(400, "EMPTY", "清单无有效行");
        GeneratedKeyHolder kh = new GeneratedKeyHolder();
        String snap = snapshot(u.tenantId());
        jdbc.update(c -> { var ps = c.prepareStatement(
            "INSERT INTO pm_quote_project(tenant_id,name,library_version_id,line_count,created_by,kb_snapshot,source_mode)"
            + " VALUES(?,?,NULL,?,?,?,'KB')", new String[]{"id"});
            ps.setString(1, u.tenantId()); ps.setString(2, name); ps.setInt(3, rows.size());
            ps.setString(4, u.username()); ps.setString(5, snap); return ps; }, kh);
        long pid = kh.getKey().longValue();
        jdbc.batchUpdate("INSERT INTO pm_quote_line(project_id,category,name,spec_text,unit,quantity,source_sheet,source_row)"
                + " VALUES(?,?,?,?,?,?,?,?)", rows, 200, (ps, r) -> {
            ps.setLong(1, pid); ps.setString(2, r.category()); ps.setString(3, r.name());
            ps.setString(4, r.spec()); ps.setString(5, r.unit()); ps.setBigDecimal(6, r.quantity());
            ps.setString(7, r.sheet()); ps.setInt(8, r.sourceRow()); });
        return Map.of("projectId", pid, "lineCount", rows.size(), "kbSnapshot", snap);
    }

    record KbPriceRow(long priceId, long itemId, String category, String name, String spec,
                      String brand, String unit, BigDecimal price, BigDecimal tax,
                      String supplier, LocalDate contractDate, boolean dateMissing, String sourceRef) {}

    /** 只传清单匹配知识库：多供应商候选全部并列、不预选；过期标示可用；别名历史确认标注。 */
    @Transactional
    public Map<String, Object> runMatchKb(PilotUserPrincipal u, long projectId) {
        PriceMatchService.requireWrite(u);
        PriceMatchService.requireProjectAccess(jdbc, u, projectId);
        List<KbPriceRow> kb = jdbc.query(
                "SELECT p.id,p.kb_item_id,i.category,i.name,i.spec_text,i.brand,i.unit,"
                + "p.price_ex_tax,p.tax_rate,p.supplier,p.contract_date,p.date_missing,p.source_ref"
                + " FROM kb_price p JOIN kb_item i ON i.id=p.kb_item_id"
                + " WHERE p.tenant_id=? AND p.status='ACTIVE'",
                (rs, i) -> new KbPriceRow(rs.getLong(1), rs.getLong(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7),
                        rs.getBigDecimal(8), rs.getBigDecimal(9), rs.getString(10),
                        rs.getDate(11) == null ? null : rs.getDate(11).toLocalDate(),
                        rs.getBoolean(12), rs.getString(13)), u.tenantId());
        Map<Long, KbPriceRow> byPriceId = new LinkedHashMap<>();
        List<MatchEngine.PriceItem> bridgeLib = new ArrayList<>(), lampLib = new ArrayList<>();
        Map<String, List<MatchEngine.PriceItem>> genericLibs = new LinkedHashMap<>();
        for (KbPriceRow k : kb) {
            byPriceId.put(k.priceId(), k);
            var item = new MatchEngine.PriceItem(k.priceId(), k.sourceRef(), k.name(), k.spec(),
                    SpecParser.parse(k.name(), k.spec()), k.unit(), k.price(), k.tax(), 0);
            if ("桥架".equals(k.category())) bridgeLib.add(item);
            else if ("灯具".equals(k.category())) lampLib.add(item);
            else genericLibs.computeIfAbsent(k.category(), x -> new ArrayList<>()).add(item);
        }
        List<Map<String, Object>> lines = jdbc.queryForList(
                "SELECT id,category,name,spec_text,unit,quantity FROM pm_quote_line WHERE project_id=?",
                projectId);
        int cand = 0, unmatched = 0, noSource = 0;
        LocalDate today = LocalDate.now();
        for (Map<String, Object> l : lines) {
            long lineId = ((Number) l.get("id")).longValue();
            String category = String.valueOf(l.get("category"));
            String lineName = String.valueOf(l.get("name"));
            String lineSpec = l.get("spec_text") == null ? "" : String.valueOf(l.get("spec_text"));
            boolean bridge = category.contains("桥架") || lineName.contains("桥架")
                    || lineSpec.contains("桥架");
            boolean lamp = !bridge && LampSpecParser.isLampLine(category, lineName, lineSpec);
            var ql = new MatchEngine.QuoteLine(lineId, category, lineName, lineSpec,
                    SpecParser.parse(lineName, lineSpec), String.valueOf(l.get("unit")),
                    (BigDecimal) l.get("quantity"));
            // 通用本体品类：配置启用即匹配，不改代码（#57）
            var genericCat = bridge || lamp ? null
                    : OntologyConfig.get().genericByCategory(category);
            if (genericCat == null && !bridge && !lamp)
                genericCat = OntologyConfig.get().genericByText(norm(lineName) + norm(lineSpec));
            MatchEngine.Result r = bridge ? MatchEngine.match(ql, bridgeLib)
                    : lamp ? LampMatchEngine.match(ql, lampLib)
                    : genericCat != null ? GenericOntologyMatcher.match(genericCat, ql,
                            genericLibs.getOrDefault(genericCat.category(), List.of()))
                    : new MatchEngine.Result("NO_SOURCE", List.of(), null,
                            "无价格来源：知识库暂无该品类，列入待补库清单");
            // 别名映射：历史确认的物料价格并列补入（积累回流），驳回多于确认不补
            List<Map<String, Object>> aliases = jdbc.queryForList(
                    "SELECT kb_item_id,confirm_count,reject_count FROM kb_alias"
                    + " WHERE tenant_id=? AND alias_key=? AND kb_item_id IS NOT NULL"
                    + " AND confirm_count>reject_count", u.tenantId(), aliasKey(lineName, lineSpec));
            Map<Long, Integer> aliasConfirmByItem = new LinkedHashMap<>();
            aliases.forEach(a -> aliasConfirmByItem.put(
                    ((Number) a.get("kb_item_id")).longValue(),
                    ((Number) a.get("confirm_count")).intValue()));
            List<MatchEngine.Candidate> all = new ArrayList<>(r.candidates());
            java.util.Set<Long> present = new java.util.HashSet<>();
            all.forEach(c -> present.add(c.priceItemId()));
            for (Long itemId : aliasConfirmByItem.keySet()) {
                for (KbPriceRow k : kb) {
                    if (k.itemId() == itemId && !present.contains(k.priceId())) {
                        all.add(new MatchEngine.Candidate(k.priceId(), k.sourceRef(), "L2",
                                k.price(), k.tax(), null,
                                "别名映射：历史确认 " + aliasConfirmByItem.get(itemId) + " 次",
                                0.8, null, null, ""));
                        present.add(k.priceId());
                    }
                }
            }
            String status = all.isEmpty() ? r.status() : "CANDIDATES";
            jdbc.update("DELETE FROM pm_match_candidate WHERE line_id=?", lineId);
            for (MatchEngine.Candidate c : all) {
                KbPriceRow k = byPriceId.get(c.priceItemId());
                KbPriceRow cover = c.coverItemId() == null ? null : byPriceId.get(c.coverItemId());
                String label = k == null ? "" : priceLabel(k.contractDate(), k.dateMissing(), today)
                        + (k.supplier() == null || k.supplier().isBlank() ? "；供应商未登记"
                                : "；供应商 " + k.supplier())
                        + (k.brand() == null || k.brand().isBlank() ? "" : "；品牌 " + k.brand());
                jdbc.update("INSERT INTO pm_match_candidate(line_id,price_item_id,kb_price_id,kb_item_id,"
                        + "level,price_ex_tax,tax_rate,thickness,mapping_reason,confidence,"
                        + "cover_item_id,cover_price_ex_tax,note,supplier,price_label,alias_confirm_count)"
                        + " VALUES(?,NULL,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                        lineId, c.priceItemId(), k == null ? null : k.itemId(), c.level(),
                        c.priceExTax(), c.taxRate(), c.thickness(), c.mappingReason(), c.confidence(),
                        cover == null ? null : cover.priceId(), c.coverPriceExTax(), c.note(),
                        k == null ? null : k.supplier(), label,
                        k == null ? 0 : aliasConfirmByItem.getOrDefault(k.itemId(), 0));
            }
            BigDecimal spread = spread(all);
            jdbc.update("UPDATE pm_quote_line SET match_status=?,match_reason=? WHERE id=? AND confirmed_item_id IS NULL AND confirmed_kb_price_id IS NULL",
                    status, r.reason() + (spread != null ? "，候选价差比 " + spread : "")
                            + "；候选全部并列人工选，不预选", lineId);
            if ("CANDIDATES".equals(status)) cand++;
            else if ("NO_SOURCE".equals(status)) noSource++; else unmatched++;
        }
        jdbc.update("UPDATE pm_quote_project SET kb_snapshot=? WHERE id=?", snapshot(u.tenantId()), projectId);
        return Map.of("projectId", projectId, "total", lines.size(), "withCandidates", cand,
                "unmatched", unmatched, "noSource", noSource, "kbSnapshot", snapshot(u.tenantId()));
    }
    static BigDecimal spread(List<MatchEngine.Candidate> all) {
        BigDecimal min = null, max = null;
        for (MatchEngine.Candidate c : all) {
            BigDecimal t = c.priceExTax().add(
                    c.coverPriceExTax() == null ? BigDecimal.ZERO : c.coverPriceExTax());
            if (min == null || t.compareTo(min) < 0) min = t;
            if (max == null || t.compareTo(max) > 0) max = t;
        }
        return min == null || min.signum() == 0 ? null : max.divide(min, 3, RoundingMode.HALF_UP);
    }

    /** 待补库清单：无来源/未匹配行按品类聚合，补库有方向。 */
    public List<Map<String, Object>> gapList(PilotUserPrincipal u, long projectId) {
        PriceMatchService.requireProjectAccess(jdbc, u, projectId);
        return jdbc.queryForList(
                "SELECT category,match_status,COUNT(*) AS line_count FROM pm_quote_line"
                + " WHERE project_id=? AND match_status IN ('NO_SOURCE','UNMATCHED')"
                + " GROUP BY category,match_status ORDER BY line_count DESC", projectId);
    }

    // ---------- 入库中心 P1：增量导入 -> 差异预览 -> 管理员发布 ----------
    @Transactional
    public Map<String, Object> ingest(PilotUserPrincipal u, String fileName, String supplier,
                                      LocalDate contractDate, byte[] bytes) throws Exception {
        return ingest(u, fileName, supplier, contractDate, null, bytes);
    }

    /** 预定品类入库（#67）：选定后整批归该品类，覆盖自动识别碎片（如整批阀门）。 */
    @Transactional
    public Map<String, Object> ingest(PilotUserPrincipal u, String fileName, String supplier,
                                      LocalDate contractDate, String presetCategory,
                                      byte[] bytes) throws Exception {
        requireAdmin(u); ensurePresetColumn(); ensureDateSourceColumn();
        String preset = presetCategory == null ? null : presetCategory.trim();
        if (preset != null && preset.isBlank()) preset = null;
        if (preset != null && preset.length() > 64)
            throw new PriceMatchService.PmException(400, "PRESET_CATEGORY_TOO_LONG",
                    "预定品类名称不能超过64字");
        String hash = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(bytes));
        var dupRows = jdbc.queryForList(
                "SELECT id,total_rows,status FROM kb_ingest WHERE tenant_id=? AND file_hash=?",
                u.tenantId(), hash);
        for (var d : dupRows) {
            long dupId = ((Number) d.get("id")).longValue();
            int dupTotal = d.get("total_rows") == null ? 0 : ((Number) d.get("total_rows")).intValue();
            // 0行失败批次（如表头未识别）允许同文件重传重试，删旧批次不挡路
            if (dupTotal == 0 && "PREVIEW".equals(d.get("status"))) {
                jdbc.update("DELETE FROM kb_ingest_row WHERE ingest_id=?", dupId);
                jdbc.update("DELETE FROM kb_ingest WHERE id=?", dupId);
            } else throw new PriceMatchService.PmException(409, "DUPLICATE_FILE",
                    "同一文件已入库过（哈希去重），不重复积累");
        }
        ContractExtractor.ExtractResult er = ContractExtractor.extract(fileName, bytes);
        List<Map<String, Object>> ocrPages = null;
        if (er.scannedPdf() && ocr != null && ocr.configured()) {
            // 百度云表格V2逐页识别（#59）：结果只进差异预览，发布仍须管理员确认
            List<ContractExtractor.ExtractRow> ocrRows = new ArrayList<>();
            ocrPages = new ArrayList<>();
            for (BaiduOcrClient.PageResult pr : ocr.recognizePdf(bytes, er.pageCount())) {
                ocrRows.addAll(pr.rows());
                Map<String, Object> pm = new LinkedHashMap<>();
                pm.put("page", pr.page()); pm.put("rows", pr.rows().size());
                pm.put("tables", pr.tableCount()); pm.put("cells", pr.cellCount());
                pm.put("elapsedMs", pr.elapsedMs()); pm.put("error", pr.error());
                ocrPages.add(pm);
            }
            if (!ocrRows.isEmpty()) {
                var detected = er.contractDate();
                if (detected == null) {
                    StringBuilder ot = new StringBuilder();
                    ocrRows.forEach(r -> ot.append(r.name()).append(' ')
                            .append(r.spec()).append(' ').append(r.rawText()).append('\n'));
                    detected = ContractExtractor.detectContractDate(ot.toString());
                }
                er = new ContractExtractor.ExtractResult(ocrRows, true, er.pageCount(), detected);
            }
        }
        // 合同日期：手动填写覆盖自动识别；未填用抽取自动识别的签订/生效日期，来源明示
        var detectedDate = er.contractDate();
        final LocalDate effectiveDate = contractDate != null ? contractDate
                : detectedDate == null ? null : detectedDate.date();
        final String dateSource = contractDate != null
                ? "手动填写" + (detectedDate != null && !detectedDate.date().equals(contractDate)
                        ? "（覆盖" + detectedDate.source() + " " + detectedDate.date() + "）" : "")
                : detectedDate == null ? null : detectedDate.source();
        final String presetFinal = preset;
        GeneratedKeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(c -> { var ps = c.prepareStatement(
            "INSERT INTO kb_ingest(tenant_id,file_name,file_hash,supplier,contract_date,contract_date_source,preset_category,status,created_by)"
            + " VALUES(?,?,?,?,?,?,?,'PREVIEW',?)", new String[]{"id"});
            ps.setString(1, u.tenantId()); ps.setString(2, fileName); ps.setString(3, hash);
            ps.setString(4, supplier);
            ps.setDate(5, effectiveDate == null ? null : java.sql.Date.valueOf(effectiveDate));
            ps.setString(6, dateSource);
            ps.setString(7, presetFinal);
            ps.setString(8, u.username()); return ps; }, kh);
        long ingestId = kh.getKey().longValue();
        for (ContractExtractor.ExtractRow r : er.rows()) insertIngestRow(u, ingestId, r, supplier, preset);
        refreshIngestCounts(ingestId);
        Map<String, Object> out = new LinkedHashMap<>(ingestDetail(u, ingestId));
        out.put("scannedPdf", er.scannedPdf());
        out.put("pageCount", er.pageCount());
        if (ocrPages != null) out.put("ocrPages", ocrPages);
        return out;
    }

    void insertIngestRow(PilotUserPrincipal u, long ingestId,
                         ContractExtractor.ExtractRow r, String defaultSupplier) {
        insertIngestRow(u, ingestId, r, defaultSupplier, null);
    }

    void insertIngestRow(PilotUserPrincipal u, long ingestId,
                         ContractExtractor.ExtractRow r, String defaultSupplier,
                         String presetCategory) {
        String supplier = r.supplier() == null || r.supplier().isBlank()
                ? defaultSupplier : r.supplier();
        String category = resolveIngestCategory(presetCategory, r.name(), r.spec());
        var cls = classifyRow(u, category, r.name(), r.spec(), r.brand(), r.unit(),
                r.priceExTax(), supplier, r.anomaly());
        String classify = cls[0];
        Long matchedItem = cls[1] == null ? null : Long.valueOf(cls[1]);
        jdbc.update("INSERT INTO kb_ingest_row(ingest_id,row_no,category,name,spec_text,brand,unit,"
                + "quantity,price_ex_tax,tax_rate,amount,supplier,classify,anomaly_reason,"
                + "matched_kb_item_id,raw_text) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                ingestId, r.rowNo(), category, r.name(), r.spec(), r.brand(), r.unit(),
                r.quantity(), r.priceExTax(), r.taxRate(), r.amount(), supplier, classify,
                r.anomaly(), matchedItem, r.rawText());
    }

    /** 入库行分类（新增物料/新价格/冲突/重复/异常），插入与预览纠错共用同一口径。 */
    String[] classifyRow(PilotUserPrincipal u, String category, String name, String spec,
                         String brand, String unit, BigDecimal price, String supplier,
                         String anomaly) {
        boolean pdfWarn = anomaly != null && (anomaly.startsWith("PDF文本抽取")
                || anomaly.startsWith("云OCR识别"));
        if (anomaly != null && anomaly.startsWith("扫描件")) return new String[]{"OCR_PENDING", null};
        if (anomaly != null && !pdfWarn) return new String[]{"ANOMALY", null};
        if (price == null) return new String[]{"ANOMALY", null};
        String key = itemKey(category, name, spec, brand, unit);
        List<Long> found = jdbc.queryForList(
                "SELECT id FROM kb_item WHERE tenant_id=? AND dedupe_key=?",
                Long.class, u.tenantId(), key);
        if (found.isEmpty()) return new String[]{"NEW_ITEM", null};
        long matchedItem = found.get(0);
        List<Map<String, Object>> active = jdbc.queryForList(
                "SELECT price_ex_tax,supplier FROM kb_price WHERE kb_item_id=? AND status='ACTIVE'",
                matchedItem);
        boolean samePriceSameSupplier = active.stream().anyMatch(a ->
                ((BigDecimal) a.get("price_ex_tax")).compareTo(price) == 0
                && norm(String.valueOf(a.get("supplier"))).equals(norm(supplier)));
        boolean sameSupplierDiffPrice = active.stream().anyMatch(a ->
                norm(String.valueOf(a.get("supplier"))).equals(norm(supplier))
                && ((BigDecimal) a.get("price_ex_tax")).compareTo(price) != 0);
        return new String[]{samePriceSameSupplier ? "DUPLICATE"
                : sameSupplierDiffPrice ? "CONFLICT" : "NEW_PRICE", String.valueOf(matchedItem)};
    }

    /** 编辑留痕列兜底建列（#69，迁移20261256，ensure防漏灌，只在测试库自动建）。 */
    void ensureEditColumns() {
        for (String[] c : new String[][]{{"edited_by","VARCHAR(64) NULL"},
                {"edited_at","DATETIME NULL"},{"edit_log","TEXT NULL"}}) {
            Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.COLUMNS"
                    + " WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='kb_ingest_row'"
                    + " AND COLUMN_NAME=?", Integer.class, c[0]);
            if (n == null || n == 0)
                jdbc.execute("ALTER TABLE kb_ingest_row ADD COLUMN " + c[0] + " " + c[1]);
        }
    }

    /**
     * 入库预览行可编辑纠错（#69）：管理员逐行改品名/规格/品牌/单位/数量/税前单价/税率，
     * 保存后金额勾稽重算、异常标记与分类更新、修改留痕（原值→新值/人/时间），
     * 发布只用修正值；已排除行保留排除状态；非管理员不可改。
     * 编辑后品名在发布时经预定品类本体增量更新参与本体（见 publish 接口），
     * 无预定品类时按修正后品名重新分类品类。
     */
    @Transactional
    public Map<String, Object> editIngestRow(PilotUserPrincipal u, long ingestId, long rowId,
            String name, String spec, String brand, String unit, BigDecimal quantity,
            BigDecimal priceExTax, BigDecimal taxRate) {
        requireAdmin(u); ensureExcludeColumns(); ensureEditColumns(); ensurePresetColumn();
        Map<String, Object> head = jdbc.queryForMap(
                "SELECT status,preset_category,supplier FROM kb_ingest WHERE id=? AND tenant_id=?",
                ingestId, u.tenantId());
        if (!"PREVIEW".equals(head.get("status")))
            throw new PriceMatchService.PmException(409, "ALREADY_PUBLISHED", "批次已发布，不能再改行");
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM kb_ingest_row WHERE id=? AND ingest_id=?", rowId, ingestId);
        if (rows.isEmpty())
            throw new PriceMatchService.PmException(404, "ROW_NOT_FOUND", "预览行不存在");
        Map<String, Object> old = rows.get(0);
        String nName = name == null ? "" : name.trim();
        if (nName.isBlank())
            throw new PriceMatchService.PmException(400, "NAME_REQUIRED", "品名不能为空");
        if (priceExTax == null || priceExTax.signum() < 0)
            throw new PriceMatchService.PmException(400, "PRICE_REQUIRED", "税前单价不能为空且不能为负");
        BigDecimal tax = taxRate == null ? new BigDecimal("0.13") : taxRate;
        if (tax.compareTo(BigDecimal.ONE) > 0) tax = tax.movePointLeft(2);
        String nSpec = spec == null ? "" : spec.trim();
        String nBrand = brand == null ? "" : brand.trim();
        String nUnit = unit == null ? "" : unit.trim();
        BigDecimal amount = old.get("amount") == null ? null
                : new BigDecimal(String.valueOf(old.get("amount")));
        // 金额勾稽重算：数量×修正单价与原金额核对，不过标异常（不静默改金额）
        String anomaly = ContractExtractor.amountCheck(quantity, priceExTax, tax, amount);
        String preset = head.get("preset_category") == null ? null
                : String.valueOf(head.get("preset_category"));
        String category = resolveIngestCategory(preset, nName, nSpec);
        String supplier = old.get("supplier") == null ? null : String.valueOf(old.get("supplier"));
        var cls = classifyRow(u, category, nName, nSpec, nBrand, nUnit, priceExTax, supplier, anomaly);
        // 留痕：只记变化字段 原值→新值
        StringBuilder log = new StringBuilder();
        logChange(log, "品名", old.get("name"), nName);
        logChange(log, "规格", old.get("spec_text"), nSpec);
        logChange(log, "品牌", old.get("brand"), nBrand);
        logChange(log, "单位", old.get("unit"), nUnit);
        logChange(log, "数量", old.get("quantity"), quantity);
        logChange(log, "税前单价", old.get("price_ex_tax"), priceExTax);
        logChange(log, "税率", old.get("tax_rate"), tax);
        String stamp = java.time.LocalDateTime.now()
                .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        String entry = "[" + stamp + " " + u.username() + "] "
                + (log.length() == 0 ? "保存无变化" : log.toString().trim());
        String prevLog = old.get("edit_log") == null ? "" : String.valueOf(old.get("edit_log"));
        jdbc.update("UPDATE kb_ingest_row SET category=?,name=?,spec_text=?,brand=?,unit=?,"
                + "quantity=?,price_ex_tax=?,tax_rate=?,classify=?,anomaly_reason=?,"
                + "matched_kb_item_id=?,edited_by=?,edited_at=NOW(),edit_log=? WHERE id=? AND ingest_id=?",
                category, nName, nSpec, nBrand, nUnit, quantity, priceExTax, tax,
                cls[0], anomaly, cls[1] == null ? null : Long.valueOf(cls[1]),
                u.username(), prevLog.isBlank() ? entry : prevLog + "\n" + entry, rowId, ingestId);
        refreshIngestCounts(ingestId);
        Map<String, Object> out = new LinkedHashMap<>(ingestDetail(u, ingestId));
        out.put("editedRowId", rowId);
        out.put("editLogEntry", entry);
        return out;
    }
    static void logChange(StringBuilder log, String label, Object oldV, Object newV) {
        String o = oldV == null ? "" : String.valueOf(oldV);
        String n = newV == null ? "" : String.valueOf(newV);
        // 数值按数值比较，避免 1.0→1.00 假变化
        try {
            if (!o.isBlank() && !n.isBlank()
                    && new BigDecimal(o).compareTo(new BigDecimal(n)) == 0) return;
        } catch (NumberFormatException ignored) { }
        if (!o.equals(n)) log.append(label).append(":").append(o.isBlank() ? "（空）" : o)
                .append("→").append(n.isBlank() ? "（空）" : n).append("；");
    }

    void refreshIngestCounts(long ingestId) {
        jdbc.update("UPDATE kb_ingest SET total_rows=(SELECT COUNT(*) FROM kb_ingest_row WHERE ingest_id=?),"
                + "new_item_count=(SELECT COUNT(*) FROM kb_ingest_row WHERE ingest_id=? AND classify='NEW_ITEM'),"
                + "new_price_count=(SELECT COUNT(*) FROM kb_ingest_row WHERE ingest_id=? AND classify='NEW_PRICE'),"
                + "duplicate_count=(SELECT COUNT(*) FROM kb_ingest_row WHERE ingest_id=? AND classify='DUPLICATE'),"
                + "conflict_count=(SELECT COUNT(*) FROM kb_ingest_row WHERE ingest_id=? AND classify='CONFLICT'),"
                + "anomaly_count=(SELECT COUNT(*) FROM kb_ingest_row WHERE ingest_id=? AND classify='ANOMALY'),"
                + "ocr_pending_count=(SELECT COUNT(*) FROM kb_ingest_row WHERE ingest_id=? AND classify='OCR_PENDING')"
                + " WHERE id=?", ingestId, ingestId, ingestId, ingestId, ingestId, ingestId, ingestId, ingestId);
    }

    public Map<String, Object> ingestDetail(PilotUserPrincipal u, long ingestId) {
        ensureExcludeColumns(); ensureEditColumns(); ensurePresetColumn(); ensureDateSourceColumn();
        Map<String, Object> head = jdbc.queryForMap(
                "SELECT * FROM kb_ingest WHERE id=? AND tenant_id=?", ingestId, u.tenantId());
        Map<String, Object> out = new LinkedHashMap<>(head);
        var rows = jdbc.queryForList(
                "SELECT * FROM kb_ingest_row WHERE ingest_id=? ORDER BY id LIMIT 1000", ingestId);
        out.put("rows", rows);
        out.put("excluded_count", rows.stream().filter(r ->
                r.get("excluded") instanceof Number num && num.intValue() == 1).count());
        return out;
    }
    public List<Map<String, Object>> ingests(PilotUserPrincipal u) {
        requireAdmin(u); ensurePresetColumn(); ensureDateSourceColumn();
        return jdbc.queryForList("SELECT * FROM kb_ingest WHERE tenant_id=? ORDER BY id DESC LIMIT 50",
                u.tenantId());
    }

    /** OCR/扫描件人工预览录入：管理员逐行补录，重新分类进差异预览。 */
    @Transactional
    public Map<String, Object> addManualRow(PilotUserPrincipal u, long ingestId,
            ContractExtractor.ExtractRow r) {
        requireAdmin(u); ensurePresetColumn();
        Map<String, Object> head = jdbc.queryForMap(
                "SELECT supplier,status,preset_category FROM kb_ingest WHERE id=? AND tenant_id=?", ingestId, u.tenantId());
        if (!"PREVIEW".equals(head.get("status")))
            throw new PriceMatchService.PmException(409, "ALREADY_PUBLISHED", "批次已发布，不能再加行");
        String anomaly = r.priceExTax() == null ? "单价缺失"
                : ContractExtractor.amountCheck(r.quantity(), r.priceExTax(), r.taxRate(), r.amount());
        insertIngestRow(u, ingestId, new ContractExtractor.ExtractRow(r.rowNo(), r.name(), r.spec(),
                r.brand(), r.unit(), r.quantity(), r.priceExTax(), r.taxRate(), r.amount(),
                r.supplier(), anomaly, "人工预览录入"), String.valueOf(head.get("supplier")),
                head.get("preset_category") == null ? null
                        : String.valueOf(head.get("preset_category")));
        refreshIngestCounts(ingestId);
        return ingestDetail(u, ingestId);
    }

    /** 预定品类列兜底建列（#67，迁移20261254，ensure防漏灌，只在测试库自动建）。 */
    void ensurePresetColumn() {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.COLUMNS"
                + " WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='kb_ingest'"
                + " AND COLUMN_NAME='preset_category'", Integer.class);
        if (n == null || n == 0)
            jdbc.execute("ALTER TABLE kb_ingest ADD COLUMN preset_category VARCHAR(64) NULL");
    }

    /** 合同日期来源列兜底建列（迁移20261255）：自动识别/手动覆盖明示。 */
    void ensureDateSourceColumn() {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.COLUMNS"
                + " WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='kb_ingest'"
                + " AND COLUMN_NAME='contract_date_source'", Integer.class);
        if (n == null || n == 0)
            jdbc.execute("ALTER TABLE kb_ingest ADD COLUMN contract_date_source VARCHAR(255) NULL");
    }

    /** 排除列兜底建列（#65 抵押物料可选择不入库，迁移20261253，ensure防漏灌）。 */
    void ensureExcludeColumns() {
        for (String[] c : new String[][]{{"excluded","TINYINT NOT NULL DEFAULT 0"},
                {"excluded_by","VARCHAR(64) NULL"},{"excluded_at","DATETIME NULL"},
                {"exclude_reason","VARCHAR(200) NULL"}}) {
            Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.COLUMNS"
                    + " WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='kb_ingest_row'"
                    + " AND COLUMN_NAME=?", Integer.class, c[0]);
            if (n == null || n == 0)
                jdbc.execute("ALTER TABLE kb_ingest_row ADD COLUMN " + c[0] + " " + c[1]);
        }
    }

    /** 逐行排除/恢复（#65）：抵押物料等不入库行勾选排除，留痕可恢复，发布只入未排除行。 */
    @Transactional
    public Map<String, Object> setRowsExcluded(PilotUserPrincipal u, long ingestId,
            List<Long> rowIds, boolean excluded, String reason) {
        requireAdmin(u); ensureExcludeColumns();
        Map<String, Object> head = jdbc.queryForMap(
                "SELECT status FROM kb_ingest WHERE id=? AND tenant_id=?", ingestId, u.tenantId());
        if (!"PREVIEW".equals(head.get("status")))
            throw new PriceMatchService.PmException(409, "ALREADY_PUBLISHED", "批次已发布，不能再改排除");
        int n = 0;
        if (rowIds != null) for (Long rid : rowIds) {
            if (rid == null) continue;
            n += excluded
                ? jdbc.update("UPDATE kb_ingest_row SET excluded=1,excluded_by=?,excluded_at=NOW(),"
                        + "exclude_reason=? WHERE id=? AND ingest_id=?",
                        u.username(), reason, rid, ingestId)
                : jdbc.update("UPDATE kb_ingest_row SET excluded=0,excluded_by=NULL,"
                        + "excluded_at=NULL,exclude_reason=NULL WHERE id=? AND ingest_id=?",
                        rid, ingestId);
        }
        Map<String, Object> out = new LinkedHashMap<>(ingestDetail(u, ingestId));
        out.put("updatedRows", n);
        return out;
    }

    /** 发布：新增物料/新价格/冲突价入 kb_price（旧同供应商价标被替代，历史保留）；
     *  重复跳过，异常/OCR待处理不发布。 */
    @Transactional
    public Map<String, Object> publish(PilotUserPrincipal u, long ingestId) {
        requireAdmin(u); ensureExcludeColumns();
        Map<String, Object> head = jdbc.queryForMap(
                "SELECT * FROM kb_ingest WHERE id=? AND tenant_id=?", ingestId, u.tenantId());
        if (!"PREVIEW".equals(head.get("status")))
            throw new PriceMatchService.PmException(409, "ALREADY_PUBLISHED", "批次已发布");
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM kb_ingest_row WHERE ingest_id=? AND status='PENDING'"
                + " AND COALESCE(excluded,0)=0"
                + " AND classify IN ('NEW_ITEM','NEW_PRICE','CONFLICT') ORDER BY id", ingestId);
        int published = 0;
        for (Map<String, Object> r : rows) {
            long itemId = r.get("matched_kb_item_id") != null
                    ? ((Number) r.get("matched_kb_item_id")).longValue()
                    : upsertItem(u.tenantId(), String.valueOf(r.get("category")),
                            String.valueOf(r.get("name")),
                            r.get("spec_text") == null ? "" : String.valueOf(r.get("spec_text")),
                            r.get("brand") == null ? "" : String.valueOf(r.get("brand")),
                            String.valueOf(r.get("unit")), u.username());
            String supplier = r.get("supplier") == null ? null : String.valueOf(r.get("supplier"));
            if ("CONFLICT".equals(r.get("classify")))
                jdbc.update("UPDATE kb_price SET status='SUPERSEDED' WHERE kb_item_id=?"
                        + " AND status='ACTIVE' AND COALESCE(supplier,'')=COALESCE(?,'')",
                        itemId, supplier);
            jdbc.update("INSERT INTO kb_price(tenant_id,kb_item_id,supplier,price_ex_tax,tax_rate,"
                    + "source_type,source_ref,source_file_hash,source_row,contract_date,date_missing,"
                    + "status,ingest_id,created_by) VALUES(?,?,?,?,?,'CONTRACT',?,?,?,?,?,'ACTIVE',?,?)",
                    u.tenantId(), itemId, supplier, r.get("price_ex_tax"), r.get("tax_rate"),
                    "ingest_row:" + r.get("id"), head.get("file_hash"), r.get("row_no"),
                    head.get("contract_date"), head.get("contract_date") == null ? 1 : 0,
                    ingestId, u.username());
            jdbc.update("UPDATE kb_ingest_row SET status='PUBLISHED',matched_kb_item_id=? WHERE id=?",
                    itemId, r.get("id"));
            published++;
        }
        int excludedRows = jdbc.update("UPDATE kb_ingest_row SET status='EXCLUDED'"
                + " WHERE ingest_id=? AND status='PENDING' AND COALESCE(excluded,0)=1", ingestId);
        jdbc.update("UPDATE kb_ingest_row SET status='SKIPPED' WHERE ingest_id=? AND status='PENDING'",
                ingestId);
        jdbc.update("UPDATE kb_ingest SET status='PUBLISHED',published_by=?,published_at=NOW() WHERE id=?",
                u.username(), ingestId);
        return Map.of("ingestId", ingestId, "publishedRows", published, "excludedRows", excludedRows,
                "skippedRows", ((Number) head.get("duplicate_count")).intValue()
                        + ((Number) head.get("anomaly_count")).intValue()
                        + ((Number) head.get("ocr_pending_count")).intValue(),
                "kbSnapshot", snapshot(u.tenantId()));
    }
}
