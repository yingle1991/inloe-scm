package com.inloe.poc.pricematch;

import com.inloe.poc.auth.PilotUserPrincipal;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** 价格知识库 API（看板#49）：日常只传清单；入库中心仅库管理员。 */
@RestController
@RequestMapping("/api/pm/kb")
public class PriceKbController {
    private final PriceKbService svc;
    private final OntologyService ontoSvc;
    private final SelfOptimizeService optSvc;
    public PriceKbController(PriceKbService svc, OntologyService ontoSvc,
                             SelfOptimizeService optSvc) {
        this.svc = svc; this.ontoSvc = ontoSvc; this.optSvc = optSvc;
    }

    @org.springframework.web.bind.annotation.ExceptionHandler(PriceMatchService.PmException.class)
    public org.springframework.http.ResponseEntity<Map<String, String>> handle(
            PriceMatchService.PmException e) {
        return org.springframework.http.ResponseEntity.status(e.status)
                .body(Map.of("code", e.code, "message", e.getMessage()));
    }

    /** 物料本体显式配置（#57）：概念/属性/关系/规则可查，改配置不改代码。 */
    @GetMapping("/ontology")
    public OntologyConfig ontology(@AuthenticationPrincipal PilotUserPrincipal u) {
        return OntologyConfig.get();
    }

    public record OntologySaveRequest(OntologyConfig config, String note) {}

    /** 本体保存前校验（#62，仅管理员）：返回错误列表，空=可保存。 */
    @PostMapping("/ontology/validate")
    public Map<String, Object> ontologyValidate(@AuthenticationPrincipal PilotUserPrincipal u,
            @RequestBody OntologySaveRequest req) {
        var errs = ontoSvc.validate(u, req.config());
        return Map.of("valid", errs.isEmpty(), "errors", errs);
    }

    /** 本体在线编辑保存（#62，仅管理员）：校验通过落版本表并热生效。 */
    @org.springframework.web.bind.annotation.PutMapping("/ontology")
    public Map<String, Object> ontologySave(@AuthenticationPrincipal PilotUserPrincipal u,
            @RequestBody OntologySaveRequest req) throws Exception {
        return ontoSvc.save(u, req.config(), req.note());
    }

    @GetMapping("/ontology/versions")
    public List<Map<String, Object>> ontologyVersions(@AuthenticationPrincipal PilotUserPrincipal u) {
        return ontoSvc.versions(u);
    }

    /** 新增品类（#66，仅管理员）：表单名称/识别词/属性/权重，勾选启用才生效。 */
    @PostMapping("/ontology/categories")
    public Map<String, Object> ontologyAddCategory(@AuthenticationPrincipal PilotUserPrincipal u,
            @RequestBody OntologyConfig.GenericCategory cat) throws Exception {
        return ontoSvc.addCategory(u, cat);
    }

    /** 确认入库自动生成的本体草稿并启用（#66，仅管理员）；确认前草稿不参与分类/匹配。 */
    @PostMapping("/ontology/categories/{category}/confirm")
    public Map<String, Object> ontologyConfirmDraft(@AuthenticationPrincipal PilotUserPrincipal u,
            @PathVariable String category) throws Exception {
        return ontoSvc.confirmDraft(u, category);
    }

    /** 驳回本体草稿（#66，仅管理员）。 */
    @PostMapping("/ontology/categories/{category}/reject")
    public Map<String, Object> ontologyRejectDraft(@AuthenticationPrincipal PilotUserPrincipal u,
            @PathVariable String category) throws Exception {
        return ontoSvc.rejectDraft(u, category);
    }

    /** 存量未知品类回填草稿+重分类（仅管理员，幂等；启动时亦自动跑）。 */
    @PostMapping("/ontology/drafts/backfill")
    public List<Map<String, Object>> ontologyBackfillDrafts(
            @AuthenticationPrincipal PilotUserPrincipal u) throws Exception {
        return ontoSvc.backfillDrafts(u);
    }

    @PostMapping("/ontology/versions/{id}/rollback")
    public Map<String, Object> ontologyRollback(@AuthenticationPrincipal PilotUserPrincipal u,
            @PathVariable long id) throws Exception {
        return ontoSvc.rollback(u, id);
    }

    /** 百度云OCR配置/token状态（#59，仅库管理员，不返回密钥与token）。 */
    @GetMapping("/ocr/status")
    public Map<String, Object> ocrStatus(@AuthenticationPrincipal PilotUserPrincipal u) {
        return svc.ocrStatus(u);
    }

    @GetMapping("/stats")
    public Map<String, Object> stats(@AuthenticationPrincipal PilotUserPrincipal u) {
        return svc.stats(u);
    }

    public record SeedRequest(List<Long> versionIds) {}
    @PostMapping("/seed")
    public Map<String, Object> seed(@AuthenticationPrincipal PilotUserPrincipal u,
                                    @RequestBody SeedRequest req) {
        return svc.seed(u, req.versionIds());
    }

    @PostMapping("/projects")
    public Map<String, Object> importQuoteKb(@AuthenticationPrincipal PilotUserPrincipal u,
            @RequestParam String name, @RequestParam MultipartFile file) throws Exception {
        return svc.importQuoteKb(u, name, file.getBytes());
    }

    @PostMapping("/projects/{id}/match")
    public Map<String, Object> match(@AuthenticationPrincipal PilotUserPrincipal u,
                                     @PathVariable long id) {
        var out = new java.util.LinkedHashMap<>(svc.runMatchKb(u, id));
        // 自主优化闭环（#72）：匹配后沉淀未匹配/弱候选信号并生成提案，
        // 低风险异写自动合并本体；有自动生效则重跑一次匹配让本清单直接受益。
        // 优化失败不拖垮匹配，明示警告。
        try {
            var opt = optSvc.runOptimization(u);
            out.put("selfOptimize", opt);
            if (((Number) opt.get("autoApplied")).intValue() > 0)
                out.putAll(svc.runMatchKb(u, id));
        } catch (Exception e) {
            out.put("selfOptimizeWarning", "自主优化未完成：" + e.getMessage());
        }
        return out;
    }

    /** 自主优化区块（#72）：信号统计/最近自动生效/待确认提案。 */
    @GetMapping("/optimize")
    public Map<String, Object> optimizeOverview(@AuthenticationPrincipal PilotUserPrincipal u) {
        return optSvc.overview(u);
    }

    /** 手动跑一轮自主优化（仅管理员）：收集信号→提案→低风险自动生效。 */
    @PostMapping("/optimize/run")
    public Map<String, Object> optimizeRun(@AuthenticationPrincipal PilotUserPrincipal u)
            throws Exception {
        PriceKbService.requireAdmin(u);
        return optSvc.runOptimization(u);
    }

    @PostMapping("/optimize/proposals/{id}/confirm")
    public Map<String, Object> optimizeConfirm(@AuthenticationPrincipal PilotUserPrincipal u,
                                               @PathVariable long id) throws Exception {
        return optSvc.confirmProposal(u, id);
    }

    @PostMapping("/optimize/proposals/{id}/reject")
    public Map<String, Object> optimizeReject(@AuthenticationPrincipal PilotUserPrincipal u,
                                              @PathVariable long id) {
        return optSvc.rejectProposal(u, id);
    }

    @PostMapping("/optimize/proposals/{id}/rollback")
    public Map<String, Object> optimizeRollback(@AuthenticationPrincipal PilotUserPrincipal u,
                                                @PathVariable long id) throws Exception {
        return optSvc.rollbackProposal(u, id);
    }

    @GetMapping("/projects/{id}/gaps")
    public List<Map<String, Object>> gaps(@AuthenticationPrincipal PilotUserPrincipal u,
                                          @PathVariable long id) {
        return svc.gapList(u, id);
    }

    @PostMapping("/ingests")
    public Map<String, Object> ingest(@AuthenticationPrincipal PilotUserPrincipal u,
            @RequestParam(required = false) String supplier,
            @RequestParam(required = false) String contractDate,
            @RequestParam(required = false) String presetCategory,
            @RequestParam MultipartFile file) throws Exception {
        var out = new java.util.LinkedHashMap<>(svc.ingest(u, file.getOriginalFilename(),
                supplier,
                contractDate == null || contractDate.isBlank() ? null : LocalDate.parse(contractDate),
                presetCategory, file.getBytes()));
        // 入库发现新品类自动生成本体草稿（#66）：不自动生效，管理员确认后启用；
        // 草稿生成失败不拖垮入库，明示警告。
        try {
            long ingestId = ((Number) out.get("id")).longValue();
            // 预定品类（#67）整批已归类，不按碎片生成草稿；改为自动更新选中品类本体
            // （新识别词/新属性增量合并落版本，草稿保持待确认，Boss 2026-12-31 追问补齐）
            if (presetCategory == null || presetCategory.isBlank()) {
                out.put("ontologyDrafts", ontoSvc.generateDraftsFromIngest(u, ingestId));
            } else {
                out.put("ontologyDrafts", List.of());
                out.put("ontologyUpdate",
                        ontoSvc.updatePresetCategoryFromIngest(u, ingestId, presetCategory));
            }
        } catch (Exception e) {
            out.put("ontologyDrafts", List.of());
            out.put("ontologyDraftWarning", "本体草稿自动生成失败：" + e.getMessage());
        }
        return out;
    }

    @GetMapping("/ingests")
    public List<Map<String, Object>> ingests(@AuthenticationPrincipal PilotUserPrincipal u) {
        return svc.ingests(u);
    }

    @GetMapping("/ingests/{id}")
    public Map<String, Object> ingestDetail(@AuthenticationPrincipal PilotUserPrincipal u,
                                            @PathVariable long id) {
        PriceKbService.requireAdmin(u);
        return svc.ingestDetail(u, id);
    }

    public record ManualRowRequest(String name, String spec, String brand, String unit,
                                   BigDecimal quantity, BigDecimal priceExTax,
                                   BigDecimal amount, String supplier) {}
    @PostMapping("/ingests/{id}/rows")
    public Map<String, Object> addRow(@AuthenticationPrincipal PilotUserPrincipal u,
                                      @PathVariable long id, @RequestBody ManualRowRequest r) {
        return svc.addManualRow(u, id, new ContractExtractor.ExtractRow(0, r.name(),
                r.spec() == null ? "" : r.spec(), r.brand() == null ? "" : r.brand(),
                r.unit() == null ? "" : r.unit(), r.quantity(), r.priceExTax(),
                new BigDecimal("0.13"), r.amount(), r.supplier(), null, "人工预览录入"));
    }

    public record ExcludeRequest(java.util.List<Long> rowIds, boolean excluded, String reason) {}
    @PostMapping("/ingests/{id}/rows/exclude")
    public Map<String, Object> excludeRows(@AuthenticationPrincipal PilotUserPrincipal u,
            @PathVariable long id, @RequestBody ExcludeRequest r) {
        return svc.setRowsExcluded(u, id, r.rowIds(), r.excluded(), r.reason());
    }

    public record EditRowRequest(String name, String spec, String brand, String unit,
                                 BigDecimal quantity, BigDecimal priceExTax, BigDecimal taxRate) {}
    /** 入库预览行纠错（#69，仅管理员）：保存后勾稽重算+分类更新+留痕，发布只用修正值。 */
    @org.springframework.web.bind.annotation.PutMapping("/ingests/{id}/rows/{rowId}")
    public Map<String, Object> editRow(@AuthenticationPrincipal PilotUserPrincipal u,
            @PathVariable long id, @PathVariable long rowId, @RequestBody EditRowRequest r) {
        return svc.editIngestRow(u, id, rowId, r.name(), r.spec(), r.brand(), r.unit(),
                r.quantity(), r.priceExTax(), r.taxRate());
    }

    @PostMapping("/ingests/{id}/publish")
    public Map<String, Object> publish(@AuthenticationPrincipal PilotUserPrincipal u,
                                       @PathVariable long id) {
        var out = new java.util.LinkedHashMap<>(svc.publish(u, id));
        // 编辑纠错后的品名在发布时参与预定品类本体增量更新（#69 口径）；
        // 本体更新失败不拖垮发布，明示警告。无预定品类不走此路。
        try {
            var head = svc.ingestDetail(u, id);
            Object preset = head.get("preset_category");
            if (preset != null && !String.valueOf(preset).isBlank())
                out.put("ontologyUpdate",
                        ontoSvc.updatePresetCategoryFromIngest(u, id, String.valueOf(preset)));
        } catch (Exception e) {
            out.put("ontologyUpdateWarning", "发布后本体增量更新失败：" + e.getMessage());
        }
        return out;
    }
}
