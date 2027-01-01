package com.inloe.poc.pricematch;

import com.inloe.poc.auth.PilotUserPrincipal;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 完整价格清单查询（看板#68）：知识库全部价格观测可查可筛可导出。
 * 口径与匹配一致：价格只来自 kb_price 已入库记录；过期标示可用；日期缺失明示。
 */
@RestController
@RequestMapping("/api/pm/kb/prices")
public class PriceListController {
    private final JdbcTemplate jdbc;
    public PriceListController(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    private record Filter(String where, List<Object> args) {}

    private Filter filter(String tenant, String category, String keyword, String supplier,
                          String brand, String status, LocalDate dateFrom, LocalDate dateTo,
                          BigDecimal priceMin, BigDecimal priceMax, Boolean expiredOnly) {
        StringBuilder w = new StringBuilder(" WHERE p.tenant_id=?");
        List<Object> args = new ArrayList<>(List.of(tenant));
        if (category != null && !category.isBlank()) { w.append(" AND i.category=?"); args.add(category.trim()); }
        if (keyword != null && !keyword.isBlank()) {
            w.append(" AND (i.name LIKE ? OR i.spec_text LIKE ? OR i.brand LIKE ? OR p.supplier LIKE ?)");
            String k = "%" + keyword.trim() + "%";
            args.addAll(List.of(k, k, k, k));
        }
        if (supplier != null && !supplier.isBlank()) { w.append(" AND p.supplier=?"); args.add(supplier.trim()); }
        if (brand != null && !brand.isBlank()) { w.append(" AND i.brand=?"); args.add(brand.trim()); }
        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
            w.append(" AND p.status=?"); args.add(status.trim().toUpperCase());
        }
        if (dateFrom != null) { w.append(" AND p.contract_date>=?"); args.add(dateFrom); }
        if (dateTo != null) { w.append(" AND p.contract_date<=?"); args.add(dateTo); }
        if (priceMin != null) { w.append(" AND p.price_ex_tax>=?"); args.add(priceMin); }
        if (priceMax != null) { w.append(" AND p.price_ex_tax<=?"); args.add(priceMax); }
        if (Boolean.TRUE.equals(expiredOnly)) {
            w.append(" AND p.date_missing=0 AND p.contract_date < DATE_SUB(CURDATE(), INTERVAL 12 MONTH)");
        }
        return new Filter(w.toString(), args);
    }

    private static final String FROM = " FROM kb_price p JOIN kb_item i ON i.id=p.kb_item_id"
            + " LEFT JOIN kb_ingest g ON g.id=p.ingest_id";
    private static final Map<String, String> SORTS = Map.of(
            "contractDate", "p.contract_date", "price", "p.price_ex_tax",
            "name", "i.name", "category", "i.category", "createdAt", "p.created_at",
            "supplier", "p.supplier");

    private List<Map<String, Object>> rows(Filter f, String sort, String order, int limit, int offset) {
        String col = SORTS.getOrDefault(sort == null ? "" : sort, "p.contract_date");
        String dir = "asc".equalsIgnoreCase(order) ? "ASC" : "DESC";
        List<Object> args = new ArrayList<>(f.args());
        args.add(limit); args.add(offset);
        var list = jdbc.queryForList(
                "SELECT p.id priceId, i.id itemId, i.category, i.name, i.spec_text spec, i.material,"
                + " i.brand, i.unit, p.supplier, p.price_ex_tax priceExTax, p.tax_rate taxRate,"
                + " p.source_type sourceType, p.source_ref sourceRef, p.source_row sourceRow,"
                + " p.contract_date contractDate, p.date_missing dateMissing, p.status,"
                + " p.ingest_id ingestId, g.file_name sourceFile, p.created_by createdBy,"
                + " p.created_at createdAt" + FROM + f.where()
                + " ORDER BY " + col + " " + dir + ", p.id DESC LIMIT ? OFFSET ?",
                args.toArray());
        LocalDate today = LocalDate.now();
        for (var r : list) {
            Object d = r.get("contractDate");
            LocalDate cd = d == null ? null : ((java.sql.Date) d).toLocalDate();
            boolean missing = ((Number) r.getOrDefault("dateMissing", 0)).intValue() != 0;
            r.put("priceLabel", PriceKbService.priceLabel(cd, missing, today));
            r.put("expired", PriceKbService.isExpired(cd, missing, today));
            Object price = r.get("priceExTax"), tax = r.get("taxRate");
            if (price instanceof BigDecimal pe && tax instanceof BigDecimal tr) {
                r.put("priceIncTax", pe.multiply(BigDecimal.ONE.add(tr))
                        .setScale(4, java.math.RoundingMode.HALF_UP));
            }
        }
        return list;
    }

    @GetMapping
    public Map<String, Object> list(@AuthenticationPrincipal PilotUserPrincipal u,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String supplier,
            @RequestParam(required = false) String brand,
            @RequestParam(required = false, defaultValue = "ACTIVE") String status,
            @RequestParam(required = false) LocalDate dateFrom,
            @RequestParam(required = false) LocalDate dateTo,
            @RequestParam(required = false) BigDecimal priceMin,
            @RequestParam(required = false) BigDecimal priceMax,
            @RequestParam(required = false) Boolean expiredOnly,
            @RequestParam(required = false, defaultValue = "contractDate") String sort,
            @RequestParam(required = false, defaultValue = "desc") String order,
            @RequestParam(required = false, defaultValue = "1") int page,
            @RequestParam(required = false, defaultValue = "20") int size) {
        int sz = Math.min(Math.max(size, 1), 200);
        int pg = Math.max(page, 1);
        Filter f = filter(u.tenantId(), category, keyword, supplier, brand, status,
                dateFrom, dateTo, priceMin, priceMax, expiredOnly);
        Long total = jdbc.queryForObject("SELECT COUNT(*)" + FROM + f.where(),
                Long.class, f.args().toArray());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", total == null ? 0 : total);
        out.put("page", pg); out.put("size", sz);
        out.put("rows", rows(f, sort, order, sz, (pg - 1) * sz));
        return out;
    }

    /** 筛选下拉：品类/供应商/品牌及计数。 */
    @GetMapping("/facets")
    public Map<String, Object> facets(@AuthenticationPrincipal PilotUserPrincipal u) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("categories", jdbc.queryForList(
                "SELECT i.category value, COUNT(*) count FROM kb_price p"
                + " JOIN kb_item i ON i.id=p.kb_item_id WHERE p.tenant_id=?"
                + " GROUP BY i.category ORDER BY count DESC", u.tenantId()));
        out.put("suppliers", jdbc.queryForList(
                "SELECT supplier value, COUNT(*) count FROM kb_price"
                + " WHERE tenant_id=? AND supplier IS NOT NULL AND supplier<>''"
                + " GROUP BY supplier ORDER BY count DESC LIMIT 200", u.tenantId()));
        out.put("brands", jdbc.queryForList(
                "SELECT i.brand value, COUNT(*) count FROM kb_price p"
                + " JOIN kb_item i ON i.id=p.kb_item_id WHERE p.tenant_id=?"
                + " AND i.brand IS NOT NULL AND i.brand<>''"
                + " GROUP BY i.brand ORDER BY count DESC LIMIT 200", u.tenantId()));
        return out;
    }

    /** 按当前筛选导出 CSV（上限1万行），UTF-8 BOM 供 Excel 直接打开。 */
    @GetMapping("/export")
    public ResponseEntity<byte[]> export(@AuthenticationPrincipal PilotUserPrincipal u,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String supplier,
            @RequestParam(required = false) String brand,
            @RequestParam(required = false, defaultValue = "ACTIVE") String status,
            @RequestParam(required = false) LocalDate dateFrom,
            @RequestParam(required = false) LocalDate dateTo,
            @RequestParam(required = false) BigDecimal priceMin,
            @RequestParam(required = false) BigDecimal priceMax,
            @RequestParam(required = false) Boolean expiredOnly,
            @RequestParam(required = false, defaultValue = "contractDate") String sort,
            @RequestParam(required = false, defaultValue = "desc") String order) {
        Filter f = filter(u.tenantId(), category, keyword, supplier, brand, status,
                dateFrom, dateTo, priceMin, priceMax, expiredOnly);
        var list = rows(f, sort, order, 10000, 0);
        StringBuilder csv = new StringBuilder("\uFEFF品类,物料,规格,材质,品牌,单位,供应商,"
                + "不含税单价,税率,含税单价,合同日期,时效,状态,来源类型,来源文件,来源行,入库批次,录入人,录入时间\n");
        for (var r : list) {
            csv.append(String.join(",", csv(r.get("category")), csv(r.get("name")), csv(r.get("spec")),
                    csv(r.get("material")), csv(r.get("brand")), csv(r.get("unit")),
                    csv(r.get("supplier")), csv(r.get("priceExTax")), csv(r.get("taxRate")),
                    csv(r.get("priceIncTax")), csv(r.get("contractDate")), csv(r.get("priceLabel")),
                    csv(r.get("status")), csv(r.get("sourceType")), csv(r.get("sourceFile")),
                    csv(r.get("sourceRow")), csv(r.get("ingestId")), csv(r.get("createdBy")),
                    csv(r.get("createdAt")))).append("\n");
        }
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=price-list-export.csv")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(csv.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static String csv(Object v) {
        if (v == null) return "";
        String s = String.valueOf(v);
        return s.contains(",") || s.contains("\"") || s.contains("\n")
                ? "\"" + s.replace("\"", "\"\"") + "\"" : s;
    }
}
