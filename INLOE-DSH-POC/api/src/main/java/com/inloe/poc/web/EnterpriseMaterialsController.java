package com.inloe.poc.web;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.bid.supplier.SupplierMaterialService;
import com.inloe.poc.bid.supplier.SupplierMaterialStore;
import com.inloe.poc.bid.supplier.SupplierMaterialTypes;
import com.inloe.poc.persistence.TaskPersistence;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.util.UriUtils;

/**
 * 企业资料维护：独立于招标项目，按当前登录账号所在企业自动绑定并隔离。
 * 不信任客户端传入的主体或项目参数。
 */
@Controller
public class EnterpriseMaterialsController {

    private static final String PATH = "/workbench/materials";

    private final SupplierMaterialService materials;
    private final TaskPersistence persistence;

    public EnterpriseMaterialsController(SupplierMaterialService materials, TaskPersistence persistence) {
        this.materials = materials;
        this.persistence = persistence;
    }

    private record Enterprise(String key, String name, String orgId) {
    }

    @GetMapping(PATH)
    public ResponseEntity<String> materialsPage(
            @RequestParam(value = "edit", required = false) String edit,
            @AuthenticationPrincipal PilotUserPrincipal user, CsrfToken token, Model model) {
        Enterprise enterprise;
        try {
            requireMaterialsAccess(user);
            enterprise = enterpriseOf(user);
        } catch (AccessDeniedException e) {
            return forbidden(e, user, token);
        }
        Map<String, Object> view = materials.view(user.tenantId(), enterprise.key(), LocalDate.now());
        Map<String, Object> summary = map(view.get("summary"));
        List<Map<String, Object>> materialRows = mapList(view.get("materials"));
        List<Map<String, Object>> qualificationRows = mapList(view.get("qualifications"));
        boolean canWrite = canWriteMaterials(user);
        String editId = trim(edit);
        Map<String, Object> editRow = null;
        if (editId != null) {
            for (Map<String, Object> row : qualificationRows) {
                if (editId.equals(str(row.get("qualificationId")))) {
                    editRow = row;
                    break;
                }
            }
        }
        String body = """
                <div class="page-head">
                  <div>
                    <h1>企业资料维护</h1>
                    <p class="sub">维护当前账号所属企业的内部资料与资质台账；独立于招标项目，企业由账号自动绑定。</p>
                  </div>
                  <div class="right"><a class="btn" href="__SELF__">刷新</a></div>
                </div>
                __BANNERS__
                __ENTERPRISE_BAR__
                <div class="metric-grid">
                  <div class="metric"><div class="k">内部资料</div><div class="v">__MATERIALS_TOTAL__</div><div class="d">已解析 __PARSED__ · 解析失败 __PARSE_FAILED__</div></div>
                  <div class="metric"><div class="k">千帆已映射</div><div class="v">__KB_MAPPED__</div><div class="d">已登记 kb_document_id 的资料</div></div>
                  <div class="metric"><div class="k">有效资质</div><div class="v accent">__QUAL_ACTIVE__</div><div class="d">台账共 __QUAL_TOTAL__ 条</div></div>
                  <div class="metric"><div class="k">过期 / 失效</div><div class="v">__QUAL_INVALID__</div><div class="d">临期（30 天内）__QUAL_EXPIRING__ 条</div></div>
                </div>
                __UPLOAD_CARD__
                __MATERIALS_CARD__
                __QUALIFICATIONS_CARD__
                """;
        return WorkbenchController.html(WorkbenchController.page(
                WorkbenchController.shell(user, token, "materials", "企业资料维护", body),
                WorkbenchController.values(
                        "__SELF__", PATH,
                        "__BANNERS__", WorkbenchController.banners(model),
                        "__ENTERPRISE_BAR__", enterpriseBar(enterprise),
                        "__MATERIALS_TOTAL__", String.valueOf(num(summary.get("materialsTotal"))),
                        "__PARSED__", String.valueOf(num(summary.get("parsed"))),
                        "__PARSE_FAILED__", String.valueOf(num(summary.get("parseFailed"))),
                        "__KB_MAPPED__", String.valueOf(num(summary.get("kbMapped"))),
                        "__QUAL_ACTIVE__", String.valueOf(num(summary.get("qualificationsActive"))),
                        "__QUAL_TOTAL__", String.valueOf(num(summary.get("qualificationsTotal"))),
                        "__QUAL_INVALID__", String.valueOf(num(summary.get("qualificationsInvalid"))),
                        "__QUAL_EXPIRING__", String.valueOf(num(summary.get("qualificationsExpiring"))),
                        "__UPLOAD_CARD__", materialsUploadCard(token, canWrite),
                        "__MATERIALS_CARD__", materialsListCard(token, canWrite, materialRows),
                        "__QUALIFICATIONS_CARD__", qualificationsCard(token, canWrite,
                                qualificationRows, materialRows, editRow, PATH))));
    }

    @PostMapping(PATH + "/upload")
    public String uploadMaterial(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "materialType", required = false) String materialType,
            @RequestParam(value = "title", required = false) String title,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        try {
            requireMaterialsWrite(user);
            Enterprise enterprise = enterpriseOf(user);
            byte[] bytes;
            try {
                bytes = file.getBytes();
            } catch (java.io.IOException e) {
                throw new IllegalStateException("读取上传文件失败：" + e.getMessage(), e);
            }
            Map<String, Object> result = materials.upload(user.tenantId(), enterprise.key(), trim(materialType),
                    trim(title), bytes, originalFilename(file), user.userId(), user.displayName());
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("enterprise", enterprise.name());
            detail.put("materialId", result.get("materialId"));
            detail.put("filename", result.get("filename"));
            detail.put("materialType", result.get("materialType"));
            detail.put("parseStatus", result.get("parseStatus"));
            audit(user, "ENTERPRISE_MATERIAL_UPLOAD", String.valueOf(result.get("materialId")), detail);
            String notice = "已上传内部资料：" + result.get("filename");
            if ("PARSED".equals(result.get("parseStatus"))) {
                notice += "（解析 " + result.get("chunkCount") + " 个文本块）";
            } else if (result.get("parseError") != null) {
                notice += "；解析失败：" + result.get("parseError");
            }
            redirect.addFlashAttribute("notice", notice);
        } catch (Exception e) {
            redirect.addFlashAttribute("error", flashError(e));
        }
        return "redirect:" + PATH;
    }

    @PostMapping(PATH + "/{materialId}/kb")
    public String mapMaterialKb(
            @PathVariable String materialId,
            @RequestParam(value = "kbDocumentId", required = false) String kbDocumentId,
            @RequestParam(value = "kbKnowledgebaseId", required = false) String kbKnowledgebaseId,
            @RequestParam(value = "kbProjectId", required = false) String kbProjectId,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        try {
            requireMaterialsWrite(user);
            Enterprise enterprise = enterpriseOf(user);
            SupplierMaterialStore.Material updated = materials.registerKbMapping(user.tenantId(),
                    enterprise.key(), materialId, kbDocumentId, kbKnowledgebaseId, kbProjectId);
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("enterprise", enterprise.name());
            detail.put("materialId", updated.materialId());
            detail.put("kbDocumentId", updated.kbDocumentId());
            detail.put("kbKnowledgebaseId", nullToEmpty(updated.kbKnowledgebaseId()));
            detail.put("kbProjectId", nullToEmpty(updated.kbProjectId()));
            audit(user, "ENTERPRISE_MATERIAL_KB_MAP", updated.materialId(), detail);
            redirect.addFlashAttribute("notice", "已登记千帆知识库映射：" + updated.title()
                    + " → " + updated.kbDocumentId());
        } catch (Exception e) {
            redirect.addFlashAttribute("error", flashError(e));
        }
        return "redirect:" + PATH;
    }

    @PostMapping(PATH + "/qualifications")
    public String saveMaterialQualification(
            @RequestParam(value = "qualificationId", required = false) String qualificationId,
            @RequestParam(value = "materialType", required = false) String materialType,
            @RequestParam(value = "name", required = false) String name,
            @RequestParam(value = "certNo", required = false) String certNo,
            @RequestParam(value = "issuer", required = false) String issuer,
            @RequestParam(value = "levelOrScope", required = false) String levelOrScope,
            @RequestParam(value = "validFrom", required = false) String validFrom,
            @RequestParam(value = "validTo", required = false) String validTo,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "sourceMaterialId", required = false) String sourceMaterialId,
            @RequestParam(value = "assetId", required = false) String assetId,
            @RequestParam(value = "fieldsJson", required = false) String fieldsJson,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        try {
            requireMaterialsWrite(user);
            Enterprise enterprise = enterpriseOf(user);
            String cleanQualificationId = trim(qualificationId);
            boolean created = cleanQualificationId == null;
            LocalDate from = parseDateParam(validFrom, "有效期开始日期");
            LocalDate to = parseDateParam(validTo, "有效期截止日期");
            SupplierMaterialStore.Qualification saved = materials.saveQualification(user.tenantId(),
                    enterprise.key(), cleanQualificationId, trim(materialType), name, certNo, issuer,
                    levelOrScope, from, to, status, sourceMaterialId, assetId, fieldsJson, user.userId());
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("enterprise", enterprise.name());
            detail.put("qualificationId", saved.qualificationId());
            detail.put("name", saved.name());
            detail.put("status", saved.status());
            detail.put("created", created);
            audit(user, "ENTERPRISE_QUALIFICATION_SAVE", saved.qualificationId(), detail);
            redirect.addFlashAttribute("notice", (created ? "已新增资质：" : "已更新资质：") + saved.name());
        } catch (Exception e) {
            redirect.addFlashAttribute("error", flashError(e));
        }
        return "redirect:" + PATH;
    }

    @PostMapping(PATH + "/qualifications/{qualificationId}/delete")
    public String deleteMaterialQualification(
            @PathVariable String qualificationId,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        try {
            requireMaterialsWrite(user);
            Enterprise enterprise = enterpriseOf(user);
            boolean deleted = materials.deleteQualification(user.tenantId(), enterprise.key(), qualificationId);
            if (!deleted) {
                throw new IllegalArgumentException("资质不存在或不属于当前企业：" + qualificationId);
            }
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("enterprise", enterprise.name());
            detail.put("qualificationId", qualificationId);
            audit(user, "ENTERPRISE_QUALIFICATION_DELETE", qualificationId, detail);
            redirect.addFlashAttribute("notice", "已删除资质：" + qualificationId);
        } catch (Exception e) {
            redirect.addFlashAttribute("error", flashError(e));
        }
        return "redirect:" + PATH;
    }

    /** 账号所在企业：优先使用账号显式绑定的企业，否则落到账号所属组织。 */
    private static Enterprise enterpriseOf(PilotUserPrincipal user) {
        String bound = trim(user.supplierSubject());
        if (bound != null) {
            return new Enterprise(bound, bound, trim(user.orgId()));
        }
        String orgId = trim(user.orgId());
        String orgName = trim(user.orgName());
        if (orgId != null) {
            return new Enterprise(orgId, orgName == null ? orgId : orgName, orgId);
        }
        if (orgName != null) {
            return new Enterprise(orgName, orgName, null);
        }
        throw new AccessDeniedException("当前账号未归属企业，请联系管理员配置所属组织");
    }

    private static String enterpriseBar(Enterprise enterprise) {
        return """
                <section class="card"><div class="card-b">
                  <div><span class="hint">当前所属企业</span>
                    <div style="font-size:20px;font-weight:600;letter-spacing:-.2px;color:#17233F;margin-top:3px">__ENTERPRISE__</div></div>
                  <p class="hint" style="margin:8px 0 0">企业资料按“租户 + 当前账号所属企业”自动隔离，无需选择项目或手动填写主体；企业归属由管理员在用户管理中配置账号组织。</p>
                </div></section>
                """.replace("__ENTERPRISE__", esc(enterprise.name()));
    }

    private static String materialsUploadCard(CsrfToken token, boolean canWrite) {
        if (!canWrite) {
            return "<section class=\"card\"><div class=\"card-h\"><h2>上传内部资料</h2>"
                    + "<span class=\"hint\">当前角色只读</span></div></section>";
        }
        return """
                <section class="card">
                  <div class="card-h"><h2>上传内部资料</h2><span class="hint">PDF / Word(.docx) / Excel(.xlsx) / 文本(.txt/.md)，上传后自动解析文本块</span></div>
                  <div class="card-b">
                    <form method="post" action="/workbench/materials/upload" enctype="multipart/form-data">
                      __CSRF__
                      <div class="grid">
                        <div>
                          <label for="matFile">选择文件</label>
                          <input id="matFile" name="file" type="file" accept=".pdf,.docx,.xlsx,.txt,.md" required>
                        </div>
                        <div>
                          <label for="matType">资料类型</label>
                          <select id="matType" name="materialType">__TYPES__</select>
                        </div>
                        <div>
                          <label for="matTitle">资料标题（可选）</label>
                          <input id="matTitle" name="title" type="text" placeholder="留空默认使用文件名">
                        </div>
                      </div>
                      <div class="actions"><button class="btn primary" type="submit">上传并解析</button></div>
                      <p class="hint">一期支持文本类资料本地解析与台账登记；旧版 .doc 请另存为 .docx，图片/证书 OCR 与 Word 嵌图在二期支持。</p>
                    </form>
                  </div>
                </section>
                """
                .replace("__CSRF__", csrf(token))
                .replace("__TYPES__", materialTypeOptions(null));
    }

    private static String materialTypeOptions(String selected) {
        StringBuilder sb = new StringBuilder();
        for (String type : SupplierMaterialTypes.MATERIAL_TYPES) {
            sb.append("<option value=\"").append(esc(type)).append("\"")
                    .append(type.equals(selected) ? " selected" : "").append(">")
                    .append(esc(SupplierMaterialTypes.typeLabel(type))).append("</option>");
        }
        return sb.toString();
    }

    private static String qualificationStatusOptions(String selected) {
        StringBuilder sb = new StringBuilder();
        for (String status : SupplierMaterialTypes.QUALIFICATION_STATUSES) {
            sb.append("<option value=\"").append(esc(status)).append("\"")
                    .append(status.equals(selected) ? " selected" : "").append(">")
                    .append(esc(SupplierMaterialTypes.statusLabel(status))).append("（").append(esc(status))
                    .append("）</option>");
        }
        return sb.toString();
    }

    private static String rowStr(Map<String, Object> row, String key) {
        return row == null ? "" : str(row.get(key));
    }

    private static LocalDate parseDateParam(String raw, String label) {
        String clean = trim(raw);
        if (clean == null) {
            return null;
        }
        try {
            return LocalDate.parse(clean);
        } catch (java.time.format.DateTimeParseException e) {
            throw new IllegalArgumentException(label + "格式须为 YYYY-MM-DD：" + clean);
        }
    }

    private static String materialsListCard(CsrfToken token, boolean canWrite,
            List<Map<String, Object>> rows) {
        StringBuilder body = new StringBuilder();
        if (rows.isEmpty()) {
            body.append("<tr><td colspan=\"3\" class=\"empty\">")
                    .append("暂无内部资料，可在上方上传 PDF / Word / Excel / 文本文件。")
                    .append("</td></tr>");
        } else {
            for (Map<String, Object> row : rows) {
                String materialId = str(row.get("materialId"));
                String parseStatus = str(row.get("parseStatus"));
                String parseClass = "PARSED".equals(parseStatus) ? "ok" : "FAILED".equals(parseStatus) ? "bad" : "warn";
                boolean mapped = Boolean.TRUE.equals(row.get("kbMapped"));
                body.append("<tr><td><div><b>").append(esc(str(row.get("title")))).append("</b></div>")
                        .append("<div class=\"muted\">").append(esc(str(row.get("filename")))).append(" · ")
                        .append(esc(str(row.get("materialTypeLabel")))).append(" · ")
                        .append(formatBytes(Math.min(Integer.MAX_VALUE, num(row.get("sizeBytes"))))).append("</div>")
                        .append("<div class=\"muted\">").append(esc(str(row.get("createdByName"))))
                        .append(str(row.get("createdAt")).isBlank() ? "" : " · " + esc(str(row.get("createdAt"))))
                        .append(" · ").append(esc(shortId(materialId))).append("</div></td>");
                body.append("<td><span class=\"badge ").append(parseClass).append("\">")
                        .append(esc(str(row.get("parseStatusLabel")))).append("</span>")
                        .append(" <span class=\"muted\">").append(num(row.get("chunkCount"))).append(" 块");
                Object pages = row.get("pageCount");
                if (pages instanceof Number n && n.intValue() > 0) {
                    body.append(" · ").append(n.intValue()).append(" 页");
                }
                body.append("</span>");
                String parseError = str(row.get("parseError"));
                if (!parseError.isBlank()) {
                    body.append("<div class=\"muted\">").append(esc(parseError)).append("</div>");
                }
                String preview = str(row.get("preview"));
                if (!preview.isBlank()) {
                    body.append("<div class=\"muted\">").append(esc(preview)).append("</div>");
                }
                body.append("</td><td>");
                body.append("<span class=\"badge ").append(mapped ? "ok" : "muted").append("\">")
                        .append(esc(str(row.get("kbStatusLabel")))).append("</span>");
                if (canWrite) {
                    body.append("<form class=\"form-row\" style=\"margin-top:6px\" method=\"post\" action=\"/workbench/materials/")
                            .append(esc(enc(materialId))).append("/kb\">")
                            .append(csrf(token))
                            .append("<input type=\"text\" name=\"kbDocumentId\" placeholder=\"kb_document_id（必填）\" value=\"")
                            .append(esc(str(row.get("kbDocumentId")))).append("\" required>")
                            .append("<input type=\"text\" name=\"kbKnowledgebaseId\" placeholder=\"kb_knowledgebase_id（可选）\" value=\"")
                            .append(esc(str(row.get("kbKnowledgebaseId")))).append("\">")
                            .append("<input type=\"text\" name=\"kbProjectId\" placeholder=\"kb_project_id（可选）\" value=\"")
                            .append(esc(str(row.get("kbProjectId")))).append("\">")
                            .append("<button class=\"btn secondary small\" type=\"submit\">登记映射</button></form>");
                } else if (!str(row.get("kbDocumentId")).isBlank()) {
                    body.append("<div class=\"muted\">").append(esc(str(row.get("kbDocumentId")))).append("</div>");
                }
                body.append("</td></tr>");
            }
        }
        return "<section class=\"card\"><div class=\"card-h\"><h2>内部资料</h2>"
                + "<span class=\"hint\">共 " + rows.size() + " 份 · 按当前账号所属企业隔离</span></div>"
                + "<div class=\"table-wrap\"><table><thead><tr><th>资料</th><th>解析</th><th>千帆知识库映射</th></tr></thead>"
                + "<tbody>" + body + "</tbody></table></div></section>";
    }

    private static String qualificationsCard(CsrfToken token, boolean canWrite,
            List<Map<String, Object>> rows, List<Map<String, Object>> materials,
            Map<String, Object> editRow, String selfPath) {
        String qid = rowStr(editRow, "qualificationId");
        StringBuilder form = new StringBuilder();
        if (canWrite) {
            String typeSel = editRow == null ? "qualification" : rowStr(editRow, "materialType");
            String statusSel = editRow == null ? "active" : rowStr(editRow, "status");
            StringBuilder sourceOpts = new StringBuilder("<option value=\"\">不关联内部资料</option>");
            String selectedSource = rowStr(editRow, "sourceMaterialId");
            for (Map<String, Object> m : materials) {
                String mid = str(m.get("materialId"));
                sourceOpts.append("<option value=\"").append(esc(mid)).append("\"")
                        .append(mid.equals(selectedSource) ? " selected" : "").append(">")
                        .append(esc(str(m.get("title")))).append("（").append(esc(str(m.get("filename"))))
                        .append("）</option>");
            }
            form.append("<div class=\"card-b\"><h3 style=\"margin:0 0 10px;font-size:13.5px;font-weight:600;color:#1B2943\">")
                    .append(qid.isEmpty() ? "新增资质/资信" : "编辑资质/资信").append("</h3>")
                    .append("<form method=\"post\" action=\"/workbench/materials/qualifications\">")
                    .append(csrf(token))
                    .append(hidden("qualificationId", qid))
                    .append("<div class=\"grid\">")
                    .append("<div><label for=\"qType\">资料类型</label><select id=\"qType\" name=\"materialType\">")
                    .append(materialTypeOptions(typeSel)).append("</select></div>")
                    .append("<div><label for=\"qName\">资质/证书名称</label><input id=\"qName\" name=\"name\" type=\"text\" value=\"")
                    .append(esc(rowStr(editRow, "name"))).append("\" placeholder=\"如 营业执照 / 建筑企业资质证书\" required></div>")
                    .append("<div><label for=\"qCertNo\">证书编号</label><input id=\"qCertNo\" name=\"certNo\" type=\"text\" value=\"")
                    .append(esc(rowStr(editRow, "certNo"))).append("\" placeholder=\"如 91310000XXXXXXXX\"></div>")
                    .append("<div><label for=\"qIssuer\">发证机关</label><input id=\"qIssuer\" name=\"issuer\" type=\"text\" value=\"")
                    .append(esc(rowStr(editRow, "issuer"))).append("\" placeholder=\"如 市场监督管理局\"></div>")
                    .append("<div><label for=\"qScope\">等级/范围</label><input id=\"qScope\" name=\"levelOrScope\" type=\"text\" value=\"")
                    .append(esc(rowStr(editRow, "levelOrScope"))).append("\" placeholder=\"如 一级 / 电子与智能化工程专业承包\"></div>")
                    .append("<div><label for=\"qFrom\">有效期开始</label><input id=\"qFrom\" name=\"validFrom\" type=\"date\" value=\"")
                    .append(esc(rowStr(editRow, "validFrom"))).append("\"></div>")
                    .append("<div><label for=\"qTo\">有效期截止（留空为长期有效）</label><input id=\"qTo\" name=\"validTo\" type=\"date\" value=\"")
                    .append(esc(rowStr(editRow, "validTo"))).append("\"></div>")
                    .append("<div><label for=\"qStatus\">台账状态</label><select id=\"qStatus\" name=\"status\">")
                    .append(qualificationStatusOptions(statusSel)).append("</select></div>")
                    .append("<div><label for=\"qSource\">来源内部资料（可选）</label><select id=\"qSource\" name=\"sourceMaterialId\">")
                    .append(sourceOpts).append("</select></div>")
                    .append("<div><label for=\"qAsset\">证书资产 ID（二期预留，可选）</label><input id=\"qAsset\" name=\"assetId\" type=\"text\" value=\"")
                    .append(esc(rowStr(editRow, "assetId"))).append("\" placeholder=\"二期图片/OCR 证书资产\"></div>")
                    .append("<div><label for=\"qFields\">扩展字段 JSON（可选）</label><input id=\"qFields\" name=\"fieldsJson\" type=\"text\" value=\"")
                    .append(esc(rowStr(editRow, "fieldsJson"))).append("\" placeholder=\"如 {\\\"scope\\\":\\\"全国\\\"}\"></div>")
                    .append("</div><div class=\"actions\"><button class=\"btn primary\" type=\"submit\">保存资质</button>");
            if (editRow != null) {
                form.append(" <a class=\"btn secondary\" href=\"").append(esc(selfPath)).append("\">取消编辑</a>");
            }
            form.append("</div><p class=\"hint\">台账状态为 active 但超过截止日期时，自动按已过期处理；临期提示为 30 天内。</p></form></div>");
        }
        return "<section class=\"card\"><div class=\"card-h\"><h2>资质 / 资信台账</h2>"
                + "<span class=\"hint\">共 " + rows.size() + " 条 · 当前账号所属企业</span></div>"
                + form + qualificationRowsTable(token, canWrite, rows, selfPath) + "</section>";
    }

    private static String qualificationRowsTable(CsrfToken token, boolean canWrite,
            List<Map<String, Object>> rows, String selfPath) {
        int active = 0;
        int invalid = 0;
        int expiring = 0;
        for (Map<String, Object> row : rows) {
            boolean effective = Boolean.TRUE.equals(row.get("effective"));
            String validity = str(row.get("validityLabel"));
            if (effective) {
                active++;
                if (validity.startsWith("临期")) {
                    expiring++;
                }
            } else if (!"draft".equals(str(row.get("status")))) {
                invalid++;
            }
        }
        StringBuilder table = new StringBuilder();
        if (rows.isEmpty()) {
            table.append("<tr><td colspan=\"4\" class=\"empty\">")
                    .append("暂无资质台账，可在上方新增营业执照、资质证书、资信证明等。")
                    .append("</td></tr>");
        } else {
            for (Map<String, Object> row : rows) {
                boolean effective = Boolean.TRUE.equals(row.get("effective"));
                String validity = str(row.get("validityLabel"));
                String badge = effective ? (validity.startsWith("临期") ? "warn" : "ok")
                        : ("draft".equals(str(row.get("status"))) ? "muted" : "bad");
                String validFrom = str(row.get("validFrom"));
                String validTo = str(row.get("validTo"));
                String period = (validFrom.isBlank() ? "长期" : validFrom) + " ~ "
                        + (validTo.isBlank() ? "长期有效" : validTo);
                String rowId = str(row.get("qualificationId"));
                table.append("<tr><td><div><b>").append(esc(str(row.get("name")))).append("</b></div>")
                        .append("<div class=\"muted\">").append(esc(str(row.get("materialTypeLabel"))))
                        .append(str(row.get("certNo")).isBlank() ? "" : " · 编号 " + esc(str(row.get("certNo"))))
                        .append(str(row.get("issuer")).isBlank() ? "" : " · " + esc(str(row.get("issuer"))))
                        .append("</div>")
                        .append(str(row.get("levelOrScope")).isBlank() ? ""
                                : "<div class=\"muted\">等级/范围：" + esc(str(row.get("levelOrScope"))) + "</div>")
                        .append("</td><td>").append(esc(period))
                        .append("<div><span class=\"badge ").append(badge).append("\">").append(esc(validity))
                        .append("</span> <span class=\"muted\">台账状态：").append(esc(str(row.get("statusLabel"))))
                        .append("</span></div></td><td>")
                        .append(str(row.get("sourceMaterialId")).isBlank() ? "<span class=\"muted\">未关联资料</span>"
                                : "<span class=\"muted\">资料 " + esc(shortId(str(row.get("sourceMaterialId")))) + "</span>")
                        .append(str(row.get("assetId")).isBlank() ? ""
                                : "<div class=\"muted\">资产 " + esc(str(row.get("assetId"))) + "（二期）</div>")
                        .append(str(row.get("verifiedAt")).isBlank() ? ""
                                : "<div class=\"muted\">核验 " + esc(str(row.get("verifiedAt"))) + "</div>")
                        .append("</td><td>");
                if (canWrite) {
                    table.append("<a class=\"btn secondary small\" href=\"")
                            .append(esc(selfPath + (selfPath.contains("?") ? "&" : "?") + "edit=" + enc(rowId)))
                            .append("\">编辑</a> <form class=\"inline-form\" method=\"post\" action=\"/workbench/materials/qualifications/")
                            .append(esc(enc(rowId))).append("/delete\">")
                            .append(csrf(token))
                            .append("<button class=\"btn secondary small\" type=\"submit\">删除</button></form>");
                } else {
                    table.append("<span class=\"muted\">只读</span>");
                }
                table.append("</td></tr>");
            }
        }
        return "<div class=\"table-wrap\"><div class=\"card-b\"><span class=\"hint\">有效 " + active
                + " · 过期/失效 " + invalid + " · 临期 " + expiring + "</span></div>"
                + "<table><thead><tr><th>资质</th><th>有效期 / 有效口径</th><th>来源</th><th>操作</th></tr></thead>"
                + "<tbody>" + table + "</tbody></table></div>";
    }

    private static boolean canAccessMaterials(PilotUserPrincipal user) {
        return user != null && ("ADMIN".equals(user.role()) || "SUPPLIER".equals(user.role()));
    }

    private static boolean canWriteMaterials(PilotUserPrincipal user) {
        return canAccessMaterials(user);
    }

    private static void requireMaterialsAccess(PilotUserPrincipal user) {
        if (!canAccessMaterials(user)) {
            throw new AccessDeniedException("企业资料维护仅对供应商与管理员开放");
        }
    }

    private static void requireMaterialsWrite(PilotUserPrincipal user) {
        if (!canWriteMaterials(user)) {
            throw new AccessDeniedException("仅供应商与管理员可维护企业资料");
        }
    }

    private static String flashError(Throwable error) {
        if (error instanceof AccessDeniedException && error.getMessage() != null
                && !error.getMessage().isBlank()) {
            return error.getMessage();
        }
        return WorkbenchController.message(error);
    }

    private static ResponseEntity<String> forbidden(AccessDeniedException e, PilotUserPrincipal user, CsrfToken token) {
        String reason = e.getMessage() == null || e.getMessage().isBlank() ? "无权访问" : e.getMessage();
        return WorkbenchController.html(
                WorkbenchController.errorPage("无权限", reason, user, token),
                HttpServletResponse.SC_FORBIDDEN);
    }

    private void audit(PilotUserPrincipal user, String action, String object, Map<String, Object> detail) {
        persistence.recordAudit(user.tenantId(), user.userId(), "HUMAN", action, object, detail);
    }

    private static String originalFilename(MultipartFile file) {
        String original = file.getOriginalFilename();
        return original == null || original.isBlank() ? "未命名文件" : original;
    }

    private static String csrf(CsrfToken token) {
        return token == null ? "" : "<input type=\"hidden\" name=\"" + esc(token.getParameterName())
                + "\" value=\"" + esc(token.getToken()) + "\">";
    }

    private static String hidden(String name, String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        return "<input type=\"hidden\" name=\"" + esc(name) + "\" value=\"" + esc(value) + "\">";
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return value instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> mapList(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> m) {
                out.add((Map<String, Object>) m);
            }
        }
        return out;
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static String nullToEmpty(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static String trim(String value) {
        if (value == null) {
            return null;
        }
        String t = value.trim();
        return t.isEmpty() ? null : t;
    }

    private static String shortId(String id) {
        if (id == null) {
            return "";
        }
        return id.length() <= 12 ? id : id.substring(0, 8) + "…";
    }

    private static String formatBytes(int bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format("%.1f KB", bytes / 1024.0);
        }
        return String.format("%.1f MB", bytes / (1024.0 * 1024.0));
    }

    private static int num(Object value) {
        return value instanceof Number n ? n.intValue() : 0;
    }

    private static String enc(String value) {
        return value == null ? "" : UriUtils.encodePathSegment(value, StandardCharsets.UTF_8);
    }

    private static String esc(String value) {
        return WorkbenchController.esc(value);
    }
}
