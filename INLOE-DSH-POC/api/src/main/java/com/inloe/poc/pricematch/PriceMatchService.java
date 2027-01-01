package com.inloe.poc.pricematch;

import com.inloe.poc.auth.PilotUserPrincipal;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 价格匹配服务：导入/匹配/确认/导出。红线：确认价只能从候选（价格库行）复制，接口不接受价格数值。 */
@Service
public class PriceMatchService {
    private final JdbcTemplate jdbc;
    public PriceMatchService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public static class PmException extends RuntimeException {
        final int status; final String code;
        PmException(int s, String c, String m) { super(m); status = s; code = c; }
    }
    /** 经办只看自己清单候选（ALLAN 拍板）；ADMIN（库管理员）可见全部。 */
    static void requireProjectAccess(JdbcTemplate jdbc, PilotUserPrincipal u, long projectId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT created_by FROM pm_quote_project WHERE id=? AND tenant_id=?",
                projectId, u.tenantId());
        if (rows.isEmpty()) throw new PmException(404, "NOT_FOUND", "清单项目不存在");
        if (!"ADMIN".equals(u.role()) && !u.username().equals(rows.get(0).get("created_by")))
            throw new PmException(403, "FORBIDDEN", "经办只能看自己清单的候选");
    }

    static void requireWrite(PilotUserPrincipal u) {
        if ("SUPPLIER".equals(u.role()) || "ANALYST".equals(u.role()))
            throw new PmException(403, "FORBIDDEN", "该角色只读，不能确认价格");
    }

    @Transactional
    public Map<String, Object> importLibrary(PilotUserPrincipal u, String name, byte[] bytes) throws Exception {
        requireWrite(u);
        List<ExcelImporter.LibraryRow> rows = ExcelImporter.importLibrary(new ByteArrayInputStream(bytes));
        if (rows.isEmpty()) throw new PmException(400, "EMPTY", "价格库无有效行");
        String version = "v" + System.currentTimeMillis();
        GeneratedKeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(c -> { var ps = c.prepareStatement(
            "INSERT INTO pm_price_library_version(tenant_id,name,version_no,item_count,created_by) VALUES(?,?,?,?,?)",
            new String[]{"id"});
            ps.setString(1, u.tenantId()); ps.setString(2, name); ps.setString(3, version);
            ps.setInt(4, rows.size()); ps.setString(5, u.username()); return ps; }, kh);
        long vid = kh.getKey().longValue();
        jdbc.batchUpdate("INSERT INTO pm_price_item(version_id,code,name,spec_text,unit,price_ex_tax,tax_rate,source_row) VALUES(?,?,?,?,?,?,?,?)",
            rows, 200, (ps, r) -> { ps.setLong(1, vid); ps.setString(2, r.code()); ps.setString(3, r.name());
                ps.setString(4, r.spec()); ps.setString(5, r.unit()); ps.setBigDecimal(6, r.priceExTax());
                ps.setBigDecimal(7, r.taxRate()); ps.setInt(8, r.sourceRow()); });
        return Map.of("libraryVersionId", vid, "versionNo", version, "itemCount", rows.size());
    }

    @Transactional
    public Map<String, Object> importQuote(PilotUserPrincipal u, String name, long libraryVersionId, byte[] bytes) throws Exception {
        requireWrite(u);
        List<ExcelImporter.QuoteRow> rows = ExcelImporter.importQuote(new ByteArrayInputStream(bytes));
        if (rows.isEmpty()) throw new PmException(400, "EMPTY", "清单无有效行");
        GeneratedKeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(c -> { var ps = c.prepareStatement(
            "INSERT INTO pm_quote_project(tenant_id,name,library_version_id,line_count,created_by) VALUES(?,?,?,?,?)",
            new String[]{"id"});
            ps.setString(1, u.tenantId()); ps.setString(2, name); ps.setLong(3, libraryVersionId);
            ps.setInt(4, rows.size()); ps.setString(5, u.username()); return ps; }, kh);
        long pid = kh.getKey().longValue();
        jdbc.batchUpdate("INSERT INTO pm_quote_line(project_id,category,name,spec_text,unit,quantity,source_sheet,source_row) VALUES(?,?,?,?,?,?,?,?)",
            rows, 200, (ps, r) -> { ps.setLong(1, pid); ps.setString(2, r.category()); ps.setString(3, r.name());
                ps.setString(4, r.spec()); ps.setString(5, r.unit()); ps.setBigDecimal(6, r.quantity());
                ps.setString(7, r.sheet()); ps.setInt(8, r.sourceRow()); });
        return Map.of("projectId", pid, "lineCount", rows.size());
    }

    @Transactional
    public Map<String, Object> runMatch(PilotUserPrincipal u, long projectId) {
        requireWrite(u);
        Long vid = jdbc.queryForObject("SELECT library_version_id FROM pm_quote_project WHERE id=? AND tenant_id=?",
                Long.class, projectId, u.tenantId());
        List<MatchEngine.PriceItem> library = jdbc.query(
            "SELECT id,code,name,spec_text,unit,price_ex_tax,tax_rate,source_row FROM pm_price_item WHERE version_id=?",
            (rs, i) -> new MatchEngine.PriceItem(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                SpecParser.parse(rs.getString(3), rs.getString(4)), rs.getString(5),
                rs.getBigDecimal(6), rs.getBigDecimal(7), rs.getInt(8)), vid);
        List<Map<String, Object>> lines = jdbc.queryForList(
            "SELECT id,category,name,spec_text,unit,quantity FROM pm_quote_line WHERE project_id=?", projectId);
        int cand = 0, unmatched = 0, noSource = 0;
        for (Map<String, Object> l : lines) {
            long lineId = ((Number) l.get("id")).longValue();
            String category = String.valueOf(l.get("category"));
            // 桥架走桥架引擎，灯具走灯具引擎，其余明示无来源
            String lineName = String.valueOf(l.get("name")), lineSpec = String.valueOf(l.get("spec_text"));
            boolean bridge = category.contains("桥架") || lineName.contains("桥架") || lineSpec.contains("桥架");
            boolean lamp = !bridge && LampSpecParser.isLampLine(category, lineName, lineSpec);
            MatchEngine.QuoteLine ql = new MatchEngine.QuoteLine(lineId, category,
                    lineName, lineSpec,
                    SpecParser.parse(lineName, lineSpec),
                    String.valueOf(l.get("unit")), (BigDecimal) l.get("quantity"));
            MatchEngine.Result r = bridge ? MatchEngine.match(ql, library)
                    : lamp ? LampMatchEngine.match(ql, library)
                    : new MatchEngine.Result("NO_SOURCE", List.of(), null, "无价格来源：该品类价格库未导入");
            jdbc.update("DELETE FROM pm_match_candidate WHERE line_id=?", lineId);
            for (MatchEngine.Candidate c : r.candidates()) {
                jdbc.update("INSERT INTO pm_match_candidate(line_id,price_item_id,level,price_ex_tax,tax_rate,thickness,mapping_reason,confidence,cover_item_id,cover_price_ex_tax,note) VALUES(?,?,?,?,?,?,?,?,?,?,?)",
                    lineId, c.priceItemId(), c.level(), c.priceExTax(), c.taxRate(), c.thickness(),
                    c.mappingReason(), c.confidence(), c.coverItemId(), c.coverPriceExTax(), c.note());
            }
            jdbc.update("UPDATE pm_quote_line SET match_status=?,match_reason=? WHERE id=? AND confirmed_item_id IS NULL",
                    r.status(), r.reason() + (r.priceSpreadRatio() != null ? "，候选价差比 " + r.priceSpreadRatio() : ""), lineId);
            if ("CANDIDATES".equals(r.status())) cand++; else if ("NO_SOURCE".equals(r.status())) noSource++; else unmatched++;
        }
        return Map.of("projectId", projectId, "total", lines.size(), "withCandidates", cand,
                "unmatched", unmatched, "noSource", noSource);
    }

    public List<Map<String, Object>> lines(PilotUserPrincipal u, long projectId, String status) {
        requireProjectAccess(jdbc, u, projectId);
        String sql = "SELECT l.* FROM pm_quote_line l JOIN pm_quote_project p ON p.id=l.project_id "
                + "WHERE l.project_id=? AND p.tenant_id=?" + (status == null ? "" : " AND l.match_status=?")
                + " ORDER BY l.id LIMIT 1000";
        List<Map<String, Object>> rows = status == null
                ? jdbc.queryForList(sql, projectId, u.tenantId())
                : jdbc.queryForList(sql, projectId, u.tenantId(), status);
        for (Map<String, Object> r : rows) {
            r.put("candidates", jdbc.queryForList(
                "SELECT c.*, COALESCE(i.code, kp.source_ref) AS item_code,"
                + " COALESCE(i.name, ki.name) AS item_name,"
                + " COALESCE(i.spec_text, ki.spec_text) AS item_spec,"
                + " COALESCE(i.source_row, kp.source_row) AS source_row,"
                + " ki.brand AS kb_brand, ki.category AS kb_category, kp.contract_date"
                + " FROM pm_match_candidate c"
                + " LEFT JOIN pm_price_item i ON i.id=c.price_item_id"
                + " LEFT JOIN kb_price kp ON kp.id=c.kb_price_id"
                + " LEFT JOIN kb_item ki ON ki.id=c.kb_item_id"
                + " WHERE c.line_id=? ORDER BY c.confidence DESC, c.price_ex_tax",
                r.get("id")));
        }
        return rows;
    }

    @Transactional
    public Map<String, Object> confirm(PilotUserPrincipal u, long lineId, long candidateId) {
        requireWrite(u);
        Map<String, Object> c = jdbc.queryForMap(
            "SELECT c.*, l.project_id, l.name AS line_name, l.spec_text AS line_spec"
            + " FROM pm_match_candidate c JOIN pm_quote_line l ON l.id=c.line_id "
            + "JOIN pm_quote_project p ON p.id=l.project_id WHERE c.id=? AND c.line_id=? AND p.tenant_id=?",
            candidateId, lineId, u.tenantId());
        requireProjectAccess(jdbc, u, ((Number) c.get("project_id")).longValue());
        // 红线：价格从候选（价格库行）复制，含盖板组合；不接受外部传入价格
        BigDecimal total = ((BigDecimal) c.get("price_ex_tax"))
                .add(c.get("cover_price_ex_tax") == null ? BigDecimal.ZERO : (BigDecimal) c.get("cover_price_ex_tax"));
        jdbc.update("UPDATE pm_quote_line SET match_status='CONFIRMED',confirmed_item_id=?,confirmed_kb_price_id=?,confirmed_price_ex_tax=?,confirmed_by=?,confirmed_at=NOW() WHERE id=?",
                c.get("price_item_id"), c.get("kb_price_id"), total, u.username(), lineId);
        // 确认回流：别名映射确认计数+1，下次同写法标注历史确认
        if (c.get("kb_item_id") != null)
            new PriceKbService(jdbc).aliasFeedback(u.tenantId(), String.valueOf(c.get("line_name")),
                    c.get("line_spec") == null ? "" : String.valueOf(c.get("line_spec")),
                    ((Number) c.get("kb_item_id")).longValue(), true, "人工确认候选");
        jdbc.update("INSERT INTO pm_match_event(line_id,action,actor,reason,candidate_snapshot) VALUES(?,?,?,?,?)",
                lineId, "CONFIRM", u.username(), String.valueOf(c.get("mapping_reason")),
                "candidateId=" + candidateId + " priceItemId=" + c.get("price_item_id")
                + " kbPriceId=" + c.get("kb_price_id") + " priceExTax=" + total);
        return Map.of("lineId", lineId, "status", "CONFIRMED", "priceExTax", total);
    }

    @Transactional
    public Map<String, Object> reject(PilotUserPrincipal u, long lineId, String reason) {
        requireWrite(u);
        if (reason == null || reason.isBlank()) throw new PmException(400, "REASON_REQUIRED", "驳回必须填写理由");
        Map<String, Object> line = jdbc.queryForMap(
                "SELECT project_id,name,spec_text FROM pm_quote_line WHERE id=?", lineId);
        requireProjectAccess(jdbc, u, ((Number) line.get("project_id")).longValue());
        jdbc.update("UPDATE pm_quote_line SET match_status='REJECTED',match_reason=? WHERE id=?", reason, lineId);
        // 驳回回流：该行已有别名映射则驳回计数+1（累计多于确认自动不再补候选）
        jdbc.update("UPDATE kb_alias SET reject_count=reject_count+1,last_reason=?"
                + " WHERE tenant_id=? AND alias_key=?", reason, u.tenantId(),
                PriceKbService.aliasKey(String.valueOf(line.get("name")),
                        line.get("spec_text") == null ? "" : String.valueOf(line.get("spec_text"))));
        jdbc.update("INSERT INTO pm_match_event(line_id,action,actor,reason) VALUES(?,?,?,?)",
                lineId, "REJECT", u.username(), reason);
        return Map.of("lineId", lineId, "status", "REJECTED");
    }

    public byte[] export(PilotUserPrincipal u, long projectId) throws Exception {
        List<Map<String, Object>> rows = lines(u, projectId, null);
        int confirmed = 0, blank = 0;
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            Sheet sh = wb.createSheet("回填清单");
            String[] head = {"品类", "名称", "规格", "单位", "数量", "不含税单价", "税率", "含税单价", "状态", "来源/原因"};
            Row hr = sh.createRow(0);
            for (int i = 0; i < head.length; i++) hr.createCell(i).setCellValue(head[i]);
            int r = 1;
            for (Map<String, Object> l : rows) {
                Row row = sh.createRow(r++);
                row.createCell(0).setCellValue(String.valueOf(l.get("category")));
                row.createCell(1).setCellValue(String.valueOf(l.get("name")));
                row.createCell(2).setCellValue(String.valueOf(l.get("spec_text")));
                row.createCell(3).setCellValue(String.valueOf(l.get("unit")));
                if (l.get("quantity") != null) row.createCell(4).setCellValue(((BigDecimal) l.get("quantity")).doubleValue());
                if (l.get("confirmed_price_ex_tax") != null) {
                    confirmed++;
                    BigDecimal ex = (BigDecimal) l.get("confirmed_price_ex_tax");
                    row.createCell(5).setCellValue(ex.doubleValue());
                    row.createCell(6).setCellValue(0.13);
                    row.createCell(7).setCellFormula("F" + r + "*(1+G" + r + ")");
                    row.createCell(9).setCellValue(l.get("confirmed_kb_price_id") != null
                            ? "知识库价格ID=" + l.get("confirmed_kb_price_id") + " 确认人=" + l.get("confirmed_by")
                            : "价格库行ID=" + l.get("confirmed_item_id") + " 确认人=" + l.get("confirmed_by"));
                } else {
                    blank++;
                    row.createCell(9).setCellValue(String.valueOf(l.get("match_reason")));
                }
                row.createCell(8).setCellValue(String.valueOf(l.get("match_status")));
            }
            wb.write(bos);
            byte[] bytes = bos.toByteArray();
            String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            jdbc.update("INSERT INTO pm_export_record(project_id,file_hash,confirmed_count,blank_count,exported_by) VALUES(?,?,?,?,?)",
                    projectId, hash, confirmed, blank, u.username());
            return bytes;
        }
    }

    public Map<String, Object> summary(PilotUserPrincipal u, long projectId) {
        requireProjectAccess(jdbc, u, projectId);
        Map<String, Object> out = new LinkedHashMap<>();
        jdbc.queryForList("SELECT match_status,COUNT(*) c FROM pm_quote_line WHERE project_id=? GROUP BY match_status", projectId)
            .forEach(m -> out.put(String.valueOf(m.get("match_status")), m.get("c")));
        out.put("events", jdbc.queryForList(
            "SELECT e.* FROM pm_match_event e JOIN pm_quote_line l ON l.id=e.line_id WHERE l.project_id=? ORDER BY e.id DESC LIMIT 100", projectId));
        return out;
    }
}
