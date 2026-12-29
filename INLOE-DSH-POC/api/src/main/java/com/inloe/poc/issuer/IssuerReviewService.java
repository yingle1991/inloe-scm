package com.inloe.poc.issuer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.bid.BidBlockStore;
import com.inloe.poc.bid.parse.BidDocumentParser;
import com.inloe.poc.bid.parse.BidParseResult;
import com.inloe.poc.bid.parse.BidParsedBlock;
import com.inloe.poc.issuer.IssuerDtos.BatchConfirmRequest;
import com.inloe.poc.issuer.IssuerDtos.ConfirmRequest;
import com.inloe.poc.issuer.IssuerDtos.CorrectFactRequest;
import com.inloe.poc.issuer.IssuerDtos.CoverageView;
import com.inloe.poc.issuer.IssuerDtos.CreateReviewRequest;
import com.inloe.poc.issuer.IssuerDtos.DocumentVerifyView;
import com.inloe.poc.issuer.IssuerDtos.DiffView;
import com.inloe.poc.issuer.IssuerDtos.ExportRequest;
import com.inloe.poc.issuer.IssuerDtos.ExportView;
import com.inloe.poc.issuer.IssuerDtos.FactView;
import com.inloe.poc.issuer.IssuerDtos.FindingEventView;
import com.inloe.poc.issuer.IssuerDtos.FindingView;
import com.inloe.poc.issuer.IssuerDtos.Page;
import com.inloe.poc.issuer.IssuerDtos.RectifyRequest;
import com.inloe.poc.issuer.IssuerDtos.ReviewView;
import com.inloe.poc.issuer.IssuerDtos.RuleResultView;
import com.inloe.poc.issuer.IssuerDtos.RunView;
import com.inloe.poc.issuer.IssuerDtos.StartRunRequest;
import com.inloe.poc.issuer.IssuerDtos.SummaryView;
import com.inloe.poc.issuer.IssuerDtos.TodoView;
import com.inloe.poc.issuer.IssuerDtos.VoidReviewRequest;
import com.inloe.poc.issuer.engine.CheckResult;
import com.inloe.poc.issuer.engine.DispositionPolicy;
import com.inloe.poc.issuer.engine.RuleCatalog;
import com.inloe.poc.issuer.engine.RuleCatalog.DocumentType;
import com.inloe.poc.issuer.engine.RuleCheckpoint;
import com.inloe.poc.issuer.engine.RuleEngine;
import com.inloe.poc.issuer.facts.DocumentFactExtractor;
import com.inloe.poc.issuer.facts.DocumentFacts;
import com.inloe.poc.issuer.facts.FactValue;
import com.inloe.poc.issuer.rule.RuleReleaseService;
import com.inloe.poc.storage.ObjectKeys;
import com.inloe.poc.storage.ObjectStorageException;
import com.inloe.poc.storage.ObjectStorageService;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

/**
 * 招标侧审查服务层（W3 后端接线）：审查 CRUD、上传抽取、判定落库、逐条确认、
 * 整改复审、报告/导出登记、轨迹与待办。
 *
 * <p>落库口径（dev-plan §3.1/§4）：每轮 run 逐条写 issuer_rule_result（未命中也记
 * 「已查无命中」），命中写 bid_finding 扩列（只追加不删除，check_code=ISSUER 前缀
 * 与投标侧隔离），确认/整改动作写 issuer_finding_event 只追加流水，导出写
 * issuer_report_export。B 类语义/C 类外部数据本轮不做真实调用：记 unjudged 明示
 * 未覆盖，不沉默、不猜（覆盖声明如实反映）。
 */
@Service
public class IssuerReviewService {

    private static final String DISCLAIMER = "辅助审查、风险提示，不替代法定审查；是否违规、是否发布由审查人确认定性。";

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final BidDocumentParser parser;
    private final BidBlockStore blocks;
    private final RuleReleaseService releases;
    private final ObjectProvider<ObjectStorageService> storageProvider;

    public IssuerReviewService(JdbcTemplate jdbc, ObjectMapper mapper, BidDocumentParser parser,
            BidBlockStore blocks, RuleReleaseService releases,
            ObjectProvider<ObjectStorageService> storageProvider) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.parser = parser;
        this.blocks = blocks;
        this.releases = releases;
        this.storageProvider = storageProvider;
    }

    // ------------------------------------------------------------------ 审查任务

    @Transactional
    public ReviewView createReview(PilotUserPrincipal user, CreateReviewRequest request) {
        IssuerSupport.requireWritable(user);
        String reviewId = IssuerSupport.newId();
        String projectId = blankToNull(request.projectId());
        Map<String, Object> metadata = new LinkedHashMap<>();
        if (request.metadata() != null) {
            metadata.putAll(request.metadata());
        }
        Object metaType = metadata.get("documentType");
        DocumentType documentType = DocumentType.fromString(
                blankToNull(request.documentType()) != null ? request.documentType()
                        : metaType == null ? null : metaType.toString());
        metadata.put("documentType", documentType.name());
        jdbc.update("""
                INSERT INTO issuer_review
                  (review_id, tenant_id, org_id, project_id, title, purchase_method, category,
                   budget_amount, metadata_json, owner_user_id, status, current_version_no)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'draft', 0)
                """,
                reviewId, user.tenantId(), user.orgId(), projectId, request.title().trim(),
                blankToNull(request.purchaseMethod()), blankToNull(request.category()),
                request.budgetAmount(),
                IssuerSupport.toJson(mapper, metadata),
                user.userId());
        return toReviewView(reviewRow(user, reviewId));
    }

    public Page<ReviewView> listReviews(PilotUserPrincipal user, String status, String purchaseMethod,
            Integer page, Integer size) {
        IssuerSupport.requireWorkbench(user);
        int p = IssuerSupport.page(page);
        int s = IssuerSupport.size(size);
        StringBuilder where = new StringBuilder(" WHERE tenant_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(user.tenantId());
        if (status != null && !status.isBlank()) {
            where.append(" AND status = ?");
            args.add(status.trim());
        }
        if (purchaseMethod != null && !purchaseMethod.isBlank()) {
            where.append(" AND purchase_method = ?");
            args.add(purchaseMethod.trim());
        }
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM issuer_review" + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(s);
        pageArgs.add((p - 1) * s);
        List<ReviewView> items = jdbc.queryForList(
                "SELECT * FROM issuer_review" + where + " ORDER BY updated_at DESC LIMIT ? OFFSET ?",
                pageArgs.toArray()).stream().map(IssuerReviewService::toReviewView).toList();
        return new Page<>(items, p, s, total == null ? 0 : total);
    }

    public ReviewView getReview(PilotUserPrincipal user, String reviewId) {
        IssuerSupport.requireWorkbench(user);
        return toReviewView(reviewRow(user, reviewId));
    }

    /**
     * 上传新文件版本：原件存对象存储（配置启用时，失败即整单失败不留假留痕）、
     * 直解析文本块落 bid_block、登记 bid_document（storage_key=对象键、content_hash
     * =原件 SHA-256），版本链 +1。整改复审上传新版本走同一入口。
     */
    @Transactional
    public ReviewView uploadDocument(PilotUserPrincipal user, String reviewId, MultipartFile file) {
        IssuerSupport.requireWritable(user);
        Map<String, Object> review = reviewRow(user, reviewId);
        if ("void".equals(IssuerSupport.str(review.get("status")))) {
            throw IssuerApiException.conflict("审查任务已作废，不能再上传文件");
        }
        if (file == null || file.isEmpty()) {
            throw IssuerApiException.validation("上传文件为空");
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (Exception e) {
            throw IssuerApiException.validation("读取上传文件失败：" + e.getMessage());
        }
        String filename = file.getOriginalFilename() == null ? "upload.txt" : file.getOriginalFilename();
        BidParseResult parsed;
        try {
            parsed = parser.parse(bytes, filename, file.getContentType());
        } catch (RuntimeException e) {
            throw IssuerApiException.validation("文件解析失败：" + e.getMessage());
        }
        if (parsed.blocks().isEmpty()) {
            throw IssuerApiException.validation("未提取到可用文本：" + filename);
        }
        String projectId = projectIdOf(review);
        String documentId = "doc_" + IssuerSupport.newId().substring(0, 22);
        int versionNo = IssuerSupport.intVal(review.get("current_version_no"), 0) + 1;
        String contentType = file.getContentType() == null ? "text/plain" : file.getContentType();
        String storageKey = storeOriginal(user, reviewId, documentId, bytes, contentType);
        jdbc.update("""
                INSERT INTO bid_document
                  (document_id, tenant_id, project_id, org_id, filename, kind, version, page_count,
                   content_hash, status, parse_status, storage_key, created_by, size_bytes, content_type)
                VALUES (?, ?, ?, ?, ?, 'tender', ?, 0, ?, 'READY', 'PARSED', ?, ?, ?, ?)
                """,
                documentId, user.tenantId(), projectId, user.orgId(),
                IssuerSupport.trunc(filename, 255), "V" + versionNo,
                IssuerSupport.sha256(bytes), storageKey,
                user.userId(), (long) bytes.length, contentType);
        blocks.replaceBlocks(user.tenantId(), projectId, documentId, parsed.blocks());
        jdbc.update("""
                UPDATE issuer_review SET current_document_id = ?, current_version_no = ?,
                  status = CASE WHEN status IN ('draft', 'parsing') THEN 'pending' ELSE status END
                WHERE tenant_id = ? AND review_id = ?
                """, documentId, versionNo, user.tenantId(), reviewId);
        return toReviewView(reviewRow(user, reviewId));
    }

    /** 原件入对象存储；未启用存储时退回旧占位键（仅哈希留痕，明示于校验接口）。 */
    private String storeOriginal(PilotUserPrincipal user, String reviewId, String documentId,
            byte[] bytes, String contentType) {
        ObjectStorageService storage = storageProvider.getIfAvailable();
        if (storage == null) {
            return "issuer/" + reviewId + "/" + documentId;
        }
        String key = ObjectKeys.issuerKey(user.tenantId(), reviewId, documentId);
        try {
            storage.ensureBucket();
            storage.putIssuer(user.tenantId(), key, bytes, contentType);
        } catch (ObjectStorageException e) {
            throw new IssuerApiException(HttpStatus.BAD_GATEWAY, "STORAGE_ERROR",
                    "原件存储失败，未登记文件版本：" + e.getMessage());
        }
        return key;
    }

    /** 当前文件版本原件下载（对象存储直读，租户隔离校验在键域与审查归属双重把关）。 */
    public byte[] downloadCurrentDocument(PilotUserPrincipal user, String reviewId) {
        IssuerSupport.requireWorkbench(user);
        Map<String, Object> document = currentDocument(user, reviewId);
        ObjectStorageService storage = storageProvider.getIfAvailable();
        if (storage == null) {
            throw new IssuerApiException(HttpStatus.SERVICE_UNAVAILABLE, "STORAGE_DISABLED",
                    "对象存储未启用，原件未保存");
        }
        try {
            return storage.readIssuerAll(user.tenantId(),
                    IssuerSupport.str(document.get("storage_key")), 200L * 1024 * 1024);
        } catch (ObjectStorageException e) {
            throw new IssuerApiException(HttpStatus.BAD_GATEWAY, "STORAGE_ERROR",
                    "原件读取失败：" + e.getMessage());
        }
    }

    public String currentDocumentFilename(PilotUserPrincipal user, String reviewId) {
        IssuerSupport.requireWorkbench(user);
        return IssuerSupport.str(currentDocument(user, reviewId).get("filename"));
    }

    public String currentDocumentContentType(PilotUserPrincipal user, String reviewId) {
        IssuerSupport.requireWorkbench(user);
        String type = IssuerSupport.str(currentDocument(user, reviewId).get("content_type"));
        return type == null || type.isBlank() ? "application/octet-stream" : type;
    }

    /** 原件校验：读回对象算 SHA-256，与登记哈希比对（会签一致性证据链）。 */
    public DocumentVerifyView verifyCurrentDocument(PilotUserPrincipal user, String reviewId) {
        IssuerSupport.requireWorkbench(user);
        Map<String, Object> document = currentDocument(user, reviewId);
        String storageKey = IssuerSupport.str(document.get("storage_key"));
        String registeredHash = IssuerSupport.str(document.get("content_hash"));
        long sizeBytes = document.get("size_bytes") instanceof Number n ? n.longValue() : 0L;
        ObjectStorageService storage = storageProvider.getIfAvailable();
        if (storage == null) {
            return new DocumentVerifyView(IssuerSupport.str(document.get("document_id")),
                    IssuerSupport.str(document.get("filename")), storageKey, false,
                    registeredHash, null, false, sizeBytes);
        }
        try {
            byte[] actual = storage.readIssuerAll(user.tenantId(), storageKey, 200L * 1024 * 1024);
            String actualHash = IssuerSupport.sha256(actual);
            return new DocumentVerifyView(IssuerSupport.str(document.get("document_id")),
                    IssuerSupport.str(document.get("filename")), storageKey, true,
                    registeredHash, actualHash,
                    registeredHash != null && registeredHash.equalsIgnoreCase(actualHash),
                    actual.length);
        } catch (ObjectStorageException e) {
            return new DocumentVerifyView(IssuerSupport.str(document.get("document_id")),
                    IssuerSupport.str(document.get("filename")), storageKey, false,
                    registeredHash, null, false, sizeBytes);
        }
    }

    private Map<String, Object> currentDocument(PilotUserPrincipal user, String reviewId) {
        Map<String, Object> review = reviewRow(user, reviewId);
        String documentId = IssuerSupport.str(review.get("current_document_id"));
        if (documentId == null || documentId.isBlank()) {
            throw IssuerApiException.notFound("审查文件（尚未上传）");
        }
        return documentRow(user, documentId);
    }

    @Transactional
    public ReviewView voidReview(PilotUserPrincipal user, String reviewId, VoidReviewRequest request) {
        IssuerSupport.requireWritable(user);
        reviewRow(user, reviewId);
        jdbc.update("UPDATE issuer_review SET status = 'void', void_reason = ? WHERE tenant_id = ? AND review_id = ?",
                request.reason().trim(), user.tenantId(), reviewId);
        return toReviewView(reviewRow(user, reviewId));
    }

    // ------------------------------------------------------------------ 审查执行

    /**
     * 发起审查/复审（同步判定，A 类纯本地毫秒级）：抽取事实→A 类执行器判定→
     * 逐条落 issuer_rule_result + 命中落 bid_finding + 事实落 issuer_document_fact。
     * 同文件版本+同规则版本重复发起返回 409（幂等提示，防两份轨迹）。
     */
    @Transactional
    public RunView startRun(PilotUserPrincipal user, String reviewId, StartRunRequest request) {
        IssuerSupport.requireWritable(user);
        Map<String, Object> review = reviewRow(user, reviewId);
        if ("void".equals(IssuerSupport.str(review.get("status")))) {
            throw IssuerApiException.conflict("审查任务已作废，不能发起审查");
        }
        String documentId = request != null && blankToNull(request.documentId()) != null
                ? request.documentId().trim()
                : IssuerSupport.str(review.get("current_document_id"));
        if (documentId == null) {
            throw IssuerApiException.validation("尚未上传采购文件，先上传再发起审查");
        }
        Map<String, Object> document = documentRow(user, documentId);
        String releaseId = request != null && blankToNull(request.ruleReleaseId()) != null
                ? request.ruleReleaseId().trim()
                : firstNonNull(IssuerSupport.str(review.get("locked_release_id")),
                        releases.currentReleaseId(user.tenantId()));
        if (releaseId == null) {
            throw IssuerApiException.validation("规则库尚无生效版本，先发布规则版本再审查");
        }
        Long dup = jdbc.queryForObject("""
                SELECT COUNT(*) FROM issuer_review_run
                WHERE tenant_id = ? AND review_id = ? AND document_id = ? AND rule_release_id = ?
                  AND status <> 'failed'
                """, Long.class, user.tenantId(), reviewId, documentId, releaseId);
        if (dup != null && dup > 0) {
            throw IssuerApiException.conflict("同一文件版本+同一规则版本已有审查轮次，请查看已有 run；"
                    + "整改后请先上传新文件版本再复审");
        }
        Integer maxRound = jdbc.queryForObject(
                "SELECT COALESCE(MAX(round_no), 0) FROM issuer_review_run WHERE review_id = ?",
                Integer.class, reviewId);
        int roundNo = (maxRound == null ? 0 : maxRound) + 1;
        String runId = IssuerSupport.newId();
        jdbc.update("""
                INSERT INTO issuer_review_run
                  (run_id, tenant_id, review_id, round_no, document_id, content_hash,
                   rule_release_id, status, started_at, created_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'judging', NOW(3), ?)
                """,
                runId, user.tenantId(), reviewId, roundNo, documentId,
                IssuerSupport.str(document.get("content_hash")), releaseId, user.userId());
        jdbc.update("UPDATE issuer_review SET status = ?, locked_release_id = ? WHERE tenant_id = ? AND review_id = ?",
                roundNo > 1 ? "rechecking" : "running", releaseId, user.tenantId(), reviewId);

        // 文本块 → 字段抽取（元数据为一等事实）→ A 类判定
        List<BidParsedBlock> docBlocks = loadBlocks(user, documentId);
        String documentText = String.join("\n", docBlocks.stream().map(BidParsedBlock::text).toList());
        DocumentFacts facts = new DocumentFactExtractor().extract(documentText);
        facts.put(new FactValue("document_text", documentText, null, null, "text", 1.0, "rule", "原文"));
        String purchaseMethod = IssuerSupport.str(review.get("purchase_method"));
        if (purchaseMethod != null) {
            facts.putMetadata(new FactValue("procurement_method", purchaseMethod, null, null,
                    "text", 1.0, "metadata", "经办填报"));
        }
        DocumentType documentType = request != null && blankToNull(request.documentType()) != null
                ? DocumentType.fromString(request.documentType())
                : documentTypeOf(review);
        facts.putMetadata(new FactValue("document_type", documentType.name(), null, null,
                "text", 1.0, "metadata", "经办填报文件类型"));
        if (review.get("budget_amount") instanceof Number budget && facts.budgetAmount().isEmpty()) {
            facts.putMetadata(FactValue.num(DocumentFacts.BUDGET_AMOUNT,
                    new BigDecimal(budget.toString()), "CNY", 1.0, "metadata", "经办填报预算"));
        }
        Map<String, RuleCheckpoint> catalogByCheckpoint = new LinkedHashMap<>();
        for (RuleCheckpoint cp : RuleCatalog.checkpoints()) {
            catalogByCheckpoint.put(cp.checkpointId(), cp);
        }
        List<CheckResult> results = new ArrayList<>(RuleCatalog.applyDocumentType(
                RuleEngine.defaultEngine().run(RuleCatalog.checkpoints(), facts), documentType));
        // B 类首两条（1.2.1/1.2.5）：环境变量启用才调模型，未启用记未判定
        results.addAll(com.inloe.poc.issuer.semantic.SemanticJudges.judgeText(documentText));
        List<String> notices = new ArrayList<>();
        if (documentType != DocumentType.TENDER) {
            notices.add("【文件类型分流】本文件按" + documentType.label() + "（" + documentType.name()
                    + "）审查：非完整采购文件，不适用的完整性要素记不适用并明示原因，"
                    + "其余完整性命中降为提示级，不套完整采购文件完整性清单报致命。");
        }
        notices.addAll(RuleCatalog.keyDateNotices(facts, documentType));

        // 规则库全量（113 条）：启停与分型决定本轮覆盖口径
        List<Map<String, Object>> rules = jdbc.queryForList(
                "SELECT * FROM issuer_rule WHERE tenant_id = ? ORDER BY rule_id", user.tenantId());
        Map<String, Map<String, Object>> ruleById = new LinkedHashMap<>();
        for (Map<String, Object> rule : rules) {
            ruleById.put(IssuerSupport.str(rule.get("rule_id")), rule);
        }
        Map<String, List<CheckResult>> resultsByRule = new LinkedHashMap<>();
        for (CheckResult r : results) {
            resultsByRule.computeIfAbsent(r.ruleId(), k -> new ArrayList<>()).add(r);
        }

        persistFacts(user, runId, facts);
        Map<String, String> prevFindingByFingerprint = prevFingerprints(user, reviewId, roundNo);
        int findingTotal = 0;
        for (Map<String, Object> rule : rules) {
            String ruleId = IssuerSupport.str(rule.get("rule_id"));
            boolean enabled = IssuerSupport.boolVal(rule.get("enabled"));
            String judgeType = IssuerSupport.str(rule.get("judge_type"));
            List<CheckResult> ruleResults = resultsByRule.getOrDefault(ruleId, List.of());
            if (!enabled) {
                insertRuleResult(user, runId, ruleId, "", "skipped", "规则已停用，本轮跳过", 0);
                continue;
            }
            if (ruleResults.isEmpty()) {
                // B/C 类或未编码 A 类：明示未判定，不做真实模型/外部数据调用
                String reason = switch (judgeType == null ? "" : judgeType) {
                    case "B" -> "B 类语义识别未启用（P1），本轮未判定";
                    case "C" -> "C 类需外部数据，数据不足未判定（只预警不定性）";
                    default -> "A 类判定点未编码（去重映射/互补复核/需过程数据），本轮未判定";
                };
                insertRuleResult(user, runId, ruleId, "", "unjudged", reason, 0);
                continue;
            }
            for (CheckResult r : ruleResults) {
                int hits = 0;
                if (r.outcome() == CheckResult.Outcome.HIT) {
                    insertFinding(user, review, runId, releaseId, documentId, rule,
                            catalogByCheckpoint.get(r.checkpointId()), r, prevFindingByFingerprint,
                            documentType);
                    hits = 1;
                    findingTotal++;
                }
                insertRuleResult(user, runId, ruleId, r.checkpointId(),
                        r.outcome().name().toLowerCase(),
                        IssuerSupport.trunc(r.message(), 1000), hits);
            }
        }
        markRecheckResults(user, reviewId, roundNo, runId, resultsByRule, catalogByCheckpoint);

        CoverageView coverage = buildCoverage(user, runId, rules, notices);
        jdbc.update("""
                UPDATE issuer_review_run SET status = 'confirming', coverage_json = ?, finished_at = NOW(3)
                WHERE tenant_id = ? AND run_id = ?
                """, IssuerSupport.toJson(mapper, coverage), user.tenantId(), runId);
        refreshReviewState(user, reviewId);
        return toRunView(runRow(user, runId));
    }

    public RunView getRun(PilotUserPrincipal user, String runId) {
        IssuerSupport.requireWorkbench(user);
        return toRunView(runRow(user, runId));
    }

    public List<RuleResultView> listRuleResults(PilotUserPrincipal user, String runId) {
        IssuerSupport.requireWorkbench(user);
        runRow(user, runId);
        return jdbc.queryForList("""
                SELECT rule_id, checkpoint_id, outcome, reason, finding_count
                FROM issuer_rule_result WHERE tenant_id = ? AND run_id = ?
                ORDER BY rule_id, checkpoint_id
                """, user.tenantId(), runId).stream().map(r -> new RuleResultView(
                IssuerSupport.str(r.get("rule_id")),
                IssuerSupport.str(r.get("checkpoint_id")),
                IssuerSupport.str(r.get("outcome")),
                IssuerSupport.str(r.get("reason")),
                IssuerSupport.intVal(r.get("finding_count"), 0))).toList();
    }

    public List<FactView> listFacts(PilotUserPrincipal user, String runId) {
        IssuerSupport.requireWorkbench(user);
        runRow(user, runId);
        return jdbc.queryForList(
                "SELECT * FROM issuer_document_fact WHERE tenant_id = ? AND run_id = ? ORDER BY field_name",
                user.tenantId(), runId).stream().map(IssuerReviewService::toFactView).toList();
    }

    /** 修正关键字段：改事实快照+留痕（原值/修正人），不动原文；修正后提示重跑。 */
    @Transactional
    public FactView correctFact(PilotUserPrincipal user, String runId, String field,
            CorrectFactRequest request) {
        IssuerSupport.requireWritable(user);
        runRow(user, runId);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM issuer_document_fact WHERE tenant_id = ? AND run_id = ? AND field_name = ?",
                user.tenantId(), runId, field);
        String original = rows.isEmpty() ? null : IssuerSupport.str(rows.get(0).get("value_text"));
        BigDecimal num = parseDecimal(request.valueText());
        LocalDate date = parseDate(request.valueText());
        if (rows.isEmpty()) {
            jdbc.update("""
                    INSERT INTO issuer_document_fact
                      (fact_id, tenant_id, run_id, field_name, value_text, value_num, value_date,
                       confidence, source_kind, locator, evidence_quote, corrected_by, corrected_at, original_value)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 1.000, 'manual', '人工修正', ?, ?, NOW(3), NULL)
                    """,
                    IssuerSupport.newId(), user.tenantId(), runId, field,
                    IssuerSupport.trunc(request.valueText(), 512), num,
                    date == null ? null : Timestamp.valueOf(date.atStartOfDay()),
                    IssuerSupport.trunc(request.reason(), 2000), user.userId());
        } else {
            jdbc.update("""
                    UPDATE issuer_document_fact SET value_text = ?, value_num = ?, value_date = ?,
                      source_kind = 'manual', confidence = 1.000, corrected_by = ?, corrected_at = NOW(3),
                      original_value = COALESCE(original_value, ?),
                      evidence_quote = COALESCE(?, evidence_quote)
                    WHERE tenant_id = ? AND run_id = ? AND field_name = ?
                    """,
                    IssuerSupport.trunc(request.valueText(), 512), num,
                    date == null ? null : Timestamp.valueOf(date.atStartOfDay()),
                    user.userId(), IssuerSupport.trunc(original, 512),
                    IssuerSupport.trunc(request.reason(), 2000),
                    user.tenantId(), runId, field);
        }
        return jdbc.queryForList(
                "SELECT * FROM issuer_document_fact WHERE tenant_id = ? AND run_id = ? AND field_name = ?",
                user.tenantId(), runId, field).stream().map(IssuerReviewService::toFactView)
                .findFirst().orElseThrow(() -> IssuerApiException.notFound("事实字段 " + field));
    }

    // ------------------------------------------------------------------ 命中确认

    public Page<FindingView> listFindings(PilotUserPrincipal user, String reviewId, String disposition,
            String status, String ruleId, Integer page, Integer size) {
        IssuerSupport.requireWorkbench(user);
        reviewRow(user, reviewId);
        int p = IssuerSupport.page(page);
        int s = IssuerSupport.size(size);
        StringBuilder where = new StringBuilder(
                " WHERE tenant_id = ? AND review_id = ? AND check_code LIKE 'ISSUER%'");
        List<Object> args = new ArrayList<>();
        args.add(user.tenantId());
        args.add(reviewId);
        if (disposition != null && !disposition.isBlank()) {
            where.append(" AND disposition = ?");
            args.add(disposition.trim());
        }
        if (status != null && !status.isBlank()) {
            // status 兼容粗粒度 open/closed，也接受确认动作 accept/reject/keep 与 pending
            if ("pending".equals(status.trim())) {
                where.append(" AND confirm_action IS NULL");
            } else if (List.of("accept", "reject", "keep").contains(status.trim())) {
                where.append(" AND confirm_action = ?");
                args.add(status.trim());
            } else {
                where.append(" AND status = ?");
                args.add(status.trim());
            }
        }
        if (ruleId != null && !ruleId.isBlank()) {
            where.append(" AND rule_id = ?");
            args.add(ruleId.trim());
        }
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM bid_finding" + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(s);
        pageArgs.add((p - 1) * s);
        List<FindingView> items = jdbc.queryForList(
                "SELECT * FROM bid_finding" + where
                        + " ORDER BY FIELD(disposition,'blocker','must_fix','fix_advice','optimize'),"
                        + " created_at, finding_id LIMIT ? OFFSET ?",
                pageArgs.toArray()).stream().map(IssuerReviewService::toFindingView).toList();
        return new Page<>(items, p, s, total == null ? 0 : total);
    }

    /**
     * 逐条确认三选一：采纳/驳回（理由必填）/说明保留（说明必填）。
     * 不能自批：确认人须为审核人/管理员且不是经办本人；终态不可改，纠错走追加流水。
     */
    @Transactional
    public FindingView confirm(PilotUserPrincipal user, String findingId, ConfirmRequest request) {
        IssuerSupport.requireWritable(user);
        return doConfirm(user, findingId, request.action(), request.reason());
    }

    @Transactional
    public List<FindingView> batchConfirm(PilotUserPrincipal user, BatchConfirmRequest request) {
        IssuerSupport.requireWritable(user);
        // 护栏：仅同规则同判定点、单批 ≤20（DTO 已限），逐条落事件
        Set<String> keys = new LinkedHashSet<>();
        for (String findingId : request.findingIds()) {
            Map<String, Object> f = findingRow(user, findingId);
            keys.add(IssuerSupport.str(f.get("rule_id")) + "|" + IssuerSupport.str(f.get("checkpoint_id")));
        }
        if (keys.size() > 1) {
            throw IssuerApiException.validation("批量确认仅允许同规则同判定点的命中项");
        }
        List<FindingView> out = new ArrayList<>();
        for (String findingId : request.findingIds()) {
            out.add(doConfirm(user, findingId, request.action(), request.reason()));
        }
        return out;
    }

    private FindingView doConfirm(PilotUserPrincipal user, String findingId, String action, String reason) {
        if (("reject".equals(action) || "keep".equals(action))
                && (reason == null || reason.isBlank())) {
            throw IssuerApiException.reasonRequired(
                    "reject".equals(action) ? "驳回必须填写理由（误报数据沉淀）" : "说明保留必须填写说明");
        }
        Map<String, Object> finding = findingRow(user, findingId);
        String reviewId = IssuerSupport.str(finding.get("review_id"));
        Map<String, Object> review = reviewRow(user, reviewId);
        if (!"APPROVER".equals(user.role()) && !IssuerSupport.isAdmin(user)) {
            throw IssuerApiException.forbidden("逐条确认须审核人/管理员（issuer:confirm），经办只整改");
        }
        if (user.userId().equals(IssuerSupport.str(review.get("owner_user_id")))) {
            throw IssuerApiException.forbidden("不能自批：经办本人不能确认自己文件的命中项");
        }
        String prevAction = IssuerSupport.str(finding.get("confirm_action"));
        if (prevAction != null) {
            throw IssuerApiException.conflict("该命中已确认（" + prevAction + "），终态不可改，纠错走追加说明");
        }
        String disposition = IssuerSupport.str(finding.get("disposition"));
        // B/C 疑似致命确认采纳后升回原档（dev-plan §1.2）；经验阈值不进阻断档
        if ("accept".equals(action) && "fatal".equals(IssuerSupport.str(finding.get("risk_level")))
                && !"experience".equals(IssuerSupport.str(finding.get("threshold_kind")))) {
            disposition = "blocker";
        }
        String coarseStatus = "accept".equals(action) ? "confirmed" : "closed";
        jdbc.update("""
                UPDATE bid_finding SET confirm_action = ?, confirm_by = ?, confirm_at = NOW(3),
                  confirm_reason = ?, disposition = ?, severity = ?, status = ?,
                  reviewer = ?, review_note = ?, reviewed_at = NOW(3),
                  rectify_status = CASE WHEN ? = 'accept' THEN COALESCE(rectify_status, 'pending')
                                        WHEN ? = 'keep' THEN 'kept' ELSE rectify_status END
                WHERE tenant_id = ? AND finding_id = ? AND confirm_action IS NULL
                """,
                action, user.userId(), IssuerSupport.trunc(reason, 2000), disposition,
                severityOf(disposition), coarseStatus, user.userId(),
                IssuerSupport.trunc(reason, 2000), action, action, user.tenantId(), findingId);
        insertEvent(user, findingId, reviewId, "confirm_" + action, "pending", action, reason);
        refreshReviewState(user, reviewId);
        return toFindingView(findingRow(user, findingId));
    }

    @Transactional
    public FindingView rectify(PilotUserPrincipal user, String findingId, RectifyRequest request) {
        IssuerSupport.requireWritable(user);
        Map<String, Object> finding = findingRow(user, findingId);
        String reviewId = IssuerSupport.str(finding.get("review_id"));
        String prev = IssuerSupport.str(finding.get("rectify_status"));
        jdbc.update("""
                UPDATE bid_finding SET rectify_status = ?, rectify_by = ?, rectify_at = NOW(3),
                  rectify_document_id = COALESCE(?, rectify_document_id),
                  status = CASE WHEN ? = 'done' THEN 'closed' ELSE status END
                WHERE tenant_id = ? AND finding_id = ?
                """,
                request.rectifyStatus(), user.userId(), blankToNull(request.rectifyDocumentId()),
                request.rectifyStatus(), user.tenantId(), findingId);
        insertEvent(user, findingId, reviewId, "rectify", prev, request.rectifyStatus(), request.note());
        refreshReviewState(user, reviewId);
        return toFindingView(findingRow(user, findingId));
    }

    public List<FindingEventView> listEvents(PilotUserPrincipal user, String findingId) {
        IssuerSupport.requireWorkbench(user);
        findingRow(user, findingId);
        return jdbc.queryForList("""
                SELECT * FROM issuer_finding_event
                WHERE tenant_id = ? AND finding_id = ? ORDER BY created_at, event_id
                """, user.tenantId(), findingId).stream().map(r -> new FindingEventView(
                IssuerSupport.str(r.get("event_id")),
                IssuerSupport.str(r.get("finding_id")),
                IssuerSupport.str(r.get("action")),
                IssuerSupport.str(r.get("from_status")),
                IssuerSupport.str(r.get("to_status")),
                IssuerSupport.str(r.get("reason")),
                IssuerSupport.str(r.get("operator_id")),
                IssuerSupport.toInstant(r.get("created_at")))).toList();
    }

    // ------------------------------------------------------------------ 复审 diff

    /**
     * 复审 diff 四组：新增/存续（指纹精确配对）/疑似已整改待确认/待人工关联
     * （同规则仍命中但证据指纹对不上，原文已改，须人工关联，不自动判通过）。
     */
    public DiffView diff(PilotUserPrincipal user, String reviewId, String fromRun, String toRun) {
        IssuerSupport.requireWorkbench(user);
        reviewRow(user, reviewId);
        List<Map<String, Object>> prev = findingsOfRun(user, reviewId, fromRun);
        List<Map<String, Object>> curr = findingsOfRun(user, reviewId, toRun);
        Set<String> prevFingerprints = new LinkedHashSet<>();
        for (Map<String, Object> f : prev) {
            prevFingerprints.add(IssuerSupport.str(f.get("fingerprint")));
        }
        Set<String> currFingerprints = new LinkedHashSet<>();
        Set<String> currRuleKeys = new LinkedHashSet<>();
        for (Map<String, Object> f : curr) {
            currFingerprints.add(IssuerSupport.str(f.get("fingerprint")));
            currRuleKeys.add(IssuerSupport.str(f.get("rule_id")) + "|" + IssuerSupport.str(f.get("checkpoint_id")));
        }
        List<FindingView> added = new ArrayList<>();
        List<FindingView> persisting = new ArrayList<>();
        for (Map<String, Object> f : curr) {
            if (prevFingerprints.contains(IssuerSupport.str(f.get("fingerprint")))) {
                persisting.add(toFindingView(f));
            } else {
                added.add(toFindingView(f));
            }
        }
        List<FindingView> suspectedFixed = new ArrayList<>();
        List<FindingView> needsManual = new ArrayList<>();
        for (Map<String, Object> f : prev) {
            if (currFingerprints.contains(IssuerSupport.str(f.get("fingerprint")))) {
                continue;
            }
            String key = IssuerSupport.str(f.get("rule_id")) + "|" + IssuerSupport.str(f.get("checkpoint_id"));
            if (currRuleKeys.contains(key)) {
                needsManual.add(toFindingView(f));
            } else {
                suspectedFixed.add(toFindingView(f));
            }
        }
        return new DiffView(fromRun, toRun, added, persisting, suspectedFixed, needsManual);
    }

    // ------------------------------------------------------------------ 报告导出

    public String reportHtml(PilotUserPrincipal user, String reviewId) {
        IssuerSupport.requireWorkbench(user);
        Map<String, Object> review = reviewRow(user, reviewId);
        Map<String, Object> run = latestRun(user, reviewId);
        List<Map<String, Object>> findings = run == null ? List.of()
                : findingsOfRun(user, reviewId, IssuerSupport.str(run.get("run_id")));
        CoverageView coverage = run == null ? null : coverageOf(user, run);
        StringBuilder sb = new StringBuilder();
        sb.append("<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">")
                .append("<title>采购文件发布前审查报告</title>")
                .append("<style>body{font-family:sans-serif;margin:32px;color:#222}")
                .append("table{border-collapse:collapse;width:100%}td,th{border:1px solid #ccc;padding:6px;font-size:13px}")
                .append(".blocker{color:#b00020;font-weight:bold}.must_fix{color:#e65100}")
                .append("@media print{body{margin:12px}}</style></head><body>");
        sb.append("<h1>采购文件发布前审查报告</h1>");
        sb.append("<p>").append(esc(DISCLAIMER)).append("</p>");
        DocumentType reportType = documentTypeOf(review);
        sb.append("<p>审查任务：").append(esc(IssuerSupport.str(review.get("title"))))
                .append("｜文件类型：").append(esc(reportType.label()))
                .append("（").append(esc(reportType.name())).append("）")
                .append("｜采购方式：").append(esc(IssuerSupport.str(review.get("purchase_method"))))
                .append("｜品类：").append(esc(IssuerSupport.str(review.get("category"))))
                .append("｜总体结论（提示）：").append(esc(IssuerSupport.str(review.get("overall_conclusion"))))
                .append("</p>");
        if (run != null) {
            sb.append("<p>审查轮次：第 ").append(IssuerSupport.intVal(run.get("round_no"), 0))
                    .append(" 轮｜规则库版本：").append(esc(IssuerSupport.str(run.get("rule_release_id"))))
                    .append("｜文件哈希：").append(esc(IssuerSupport.str(run.get("content_hash"))))
                    .append("</p>");
        }
        if (coverage != null) {
            sb.append("<p>覆盖范围声明：规则共 ").append(coverage.totalRules())
                    .append(" 条，启用 ").append(coverage.enabledRules())
                    .append(" 条，停用 ").append(coverage.disabledRules())
                    .append(" 条；结果分布 ").append(esc(String.valueOf(coverage.byOutcome())))
                    .append("。B 类语义/C 类外部数据未覆盖部分已在逐条结果中明示未判定。</p>");
            if (coverage.notices() != null) {
                for (String notice : coverage.notices()) {
                    sb.append("<p>").append(esc(notice)).append("</p>");
                }
            }
        }
        sb.append("<table><tr><th>规则</th><th>处置/等级</th><th>定位</th><th>证据摘录</th>")
                .append("<th>实测/阈值</th><th>依据</th><th>整改建议</th><th>确认/整改</th></tr>");
        for (Map<String, Object> f : findings) {
            sb.append("<tr><td>").append(esc(IssuerSupport.str(f.get("rule_id")))).append(" ")
                    .append(esc(IssuerSupport.str(f.get("rule_name_snapshot")))).append("</td>")
                    .append("<td class=\"").append(esc(IssuerSupport.str(f.get("disposition")))).append("\">")
                    .append(esc(dispositionLabel(IssuerSupport.str(f.get("disposition")))))
                    .append(" / ").append(esc(riskLabel(IssuerSupport.str(f.get("risk_level")))))
                    .append("experience".equals(IssuerSupport.str(f.get("threshold_kind")))
                            ? "（预警阈值，可配置）" : "（法规红线）")
                    .append("</td><td>").append(esc(IssuerSupport.str(f.get("locator"))))
                    .append("</td><td>").append(esc(IssuerSupport.str(f.get("evidence_quote"))))
                    .append("</td><td>").append(esc(IssuerSupport.str(f.get("measured_value"))))
                    .append(" / ").append(esc(IssuerSupport.str(f.get("threshold_value"))))
                    .append("</td><td>").append(esc(IssuerSupport.str(f.get("basis_snapshot"))))
                    .append("</td><td>").append(esc(IssuerSupport.str(f.get("suggestion"))))
                    .append("</td><td>").append(esc(IssuerSupport.str(f.get("confirm_action"))))
                    .append(" / ").append(esc(IssuerSupport.str(f.get("rectify_status"))))
                    .append("</td></tr>");
        }
        sb.append("</table><p>命中 ").append(findings.size())
                .append(" 条；驳回项保留展示不消失，轨迹以确认流水为准。</p></body></html>");
        return sb.toString();
    }

    public String reportCsv(PilotUserPrincipal user, String reviewId) {
        IssuerSupport.requireWorkbench(user);
        reviewRow(user, reviewId);
        Map<String, Object> run = latestRun(user, reviewId);
        List<Map<String, Object>> findings = run == null ? List.of()
                : findingsOfRun(user, reviewId, IssuerSupport.str(run.get("run_id")));
        StringBuilder sb = new StringBuilder();
        sb.append("﻿rule_id,rule_name,risk_level,disposition,judge_type,certainty,threshold_kind,"
                + "locator,evidence_quote,measured_value,threshold_value,basis,suggestion,"
                + "confirm_action,confirm_by,confirm_reason,rectify_status,recheck_result\n");
        for (Map<String, Object> f : findings) {
            sb.append(csv(f.get("rule_id"))).append(',').append(csv(f.get("rule_name_snapshot"))).append(',')
                    .append(csv(f.get("risk_level"))).append(',').append(csv(f.get("disposition"))).append(',')
                    .append(csv(f.get("judge_type"))).append(',').append(csv(f.get("certainty"))).append(',')
                    .append(csv(f.get("threshold_kind"))).append(',').append(csv(f.get("locator"))).append(',')
                    .append(csv(f.get("evidence_quote"))).append(',').append(csv(f.get("measured_value"))).append(',')
                    .append(csv(f.get("threshold_value"))).append(',').append(csv(f.get("basis_snapshot"))).append(',')
                    .append(csv(f.get("suggestion"))).append(',').append(csv(f.get("confirm_action"))).append(',')
                    .append(csv(f.get("confirm_by"))).append(',').append(csv(f.get("confirm_reason"))).append(',')
                    .append(csv(f.get("rectify_status"))).append(',').append(csv(f.get("recheck_result")))
                    .append('\n');
        }
        return sb.toString();
    }

    /** 登记导出：写 issuer_report_export（用途/格式/文件哈希），导出动作本身留痕。 */
    @Transactional
    public ExportView createExport(PilotUserPrincipal user, String reviewId, ExportRequest request) {
        IssuerSupport.requireWorkbench(user);
        reviewRow(user, reviewId);
        Map<String, Object> run = latestRun(user, reviewId);
        String content = "csv".equals(request.format())
                ? reportCsv(user, reviewId) : reportHtml(user, reviewId);
        String exportId = IssuerSupport.newId();
        String fileHash = IssuerSupport.sha256(content);
        jdbc.update("""
                INSERT INTO issuer_report_export
                  (export_id, tenant_id, review_id, run_id, format, purpose, file_hash, exported_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """,
                exportId, user.tenantId(), reviewId,
                run == null ? null : IssuerSupport.str(run.get("run_id")),
                request.format(), IssuerSupport.trunc(request.purpose(), 255), fileHash, user.userId());
        Map<String, Object> row = jdbc.queryForList(
                "SELECT * FROM issuer_report_export WHERE tenant_id = ? AND export_id = ?",
                user.tenantId(), exportId).get(0);
        return new ExportView(exportId, reviewId, IssuerSupport.str(row.get("run_id")),
                IssuerSupport.str(row.get("format")), IssuerSupport.str(row.get("purpose")),
                IssuerSupport.str(row.get("file_hash")), IssuerSupport.str(row.get("exported_by")),
                IssuerSupport.toInstant(row.get("created_at")));
    }

    public SummaryView summary(PilotUserPrincipal user, String reviewId) {
        IssuerSupport.requireWorkbench(user);
        Map<String, Object> review = reviewRow(user, reviewId);
        Map<String, Object> run = latestRun(user, reviewId);
        List<Map<String, Object>> findings = run == null ? List.of()
                : findingsOfRun(user, reviewId, IssuerSupport.str(run.get("run_id")));
        Map<String, Integer> byRisk = new LinkedHashMap<>();
        Map<String, Integer> byDisposition = new LinkedHashMap<>();
        int unclosed = 0;
        int rectified = 0;
        for (Map<String, Object> f : findings) {
            byRisk.merge(IssuerSupport.str(f.get("risk_level")), 1, Integer::sum);
            byDisposition.merge(IssuerSupport.str(f.get("disposition")), 1, Integer::sum);
            if (!isClosed(f)) {
                unclosed++;
            }
            if ("done".equals(IssuerSupport.str(f.get("rectify_status")))
                    || "passed".equals(IssuerSupport.str(f.get("recheck_result")))) {
                rectified++;
            }
        }
        return new SummaryView(reviewId, IssuerSupport.str(review.get("title")),
                IssuerSupport.str(review.get("overall_conclusion")),
                run == null ? IssuerSupport.str(review.get("locked_release_id"))
                        : IssuerSupport.str(run.get("rule_release_id")),
                run == null ? IssuerSupport.str(review.get("current_document_id"))
                        : IssuerSupport.str(run.get("document_id")),
                run == null ? null : IssuerSupport.str(run.get("content_hash")),
                byRisk, byDisposition, unclosed, rectified,
                run == null ? null : coverageOf(user, run));
    }

    // ------------------------------------------------------------------ 待办

    /** 站内待办派生查询（不建表）：待确认/待整改/待复审，含超时标记（>3 天）。 */
    public List<TodoView> todos(PilotUserPrincipal user) {
        IssuerSupport.requireWorkbench(user);
        List<TodoView> out = new ArrayList<>();
        List<Map<String, Object>> reviews = jdbc.queryForList("""
                SELECT * FROM issuer_review WHERE tenant_id = ?
                  AND status IN ('confirming', 'rectifying', 'rechecking', 'pending')
                ORDER BY updated_at
                """, user.tenantId());
        Instant overdueBefore = Instant.now().minusSeconds(3L * 24 * 3600);
        for (Map<String, Object> review : reviews) {
            String reviewId = IssuerSupport.str(review.get("review_id"));
            Map<String, Object> run = latestRun(user, reviewId);
            Instant since = IssuerSupport.toInstant(review.get("updated_at"));
            boolean overdue = since != null && since.isBefore(overdueBefore);
            String status = IssuerSupport.str(review.get("status"));
            if (run != null) {
                String runId = IssuerSupport.str(run.get("run_id"));
                Long pendingConfirm = jdbc.queryForObject("""
                        SELECT COUNT(*) FROM bid_finding WHERE tenant_id = ? AND run_id = ?
                          AND check_code LIKE 'ISSUER%' AND confirm_action IS NULL
                        """, Long.class, user.tenantId(), runId);
                if (pendingConfirm != null && pendingConfirm > 0) {
                    out.add(new TodoView(reviewId, IssuerSupport.str(review.get("title")),
                            "confirm", pendingConfirm.intValue(), overdue, since));
                }
                Long pendingRectify = jdbc.queryForObject("""
                        SELECT COUNT(*) FROM bid_finding WHERE tenant_id = ? AND run_id = ?
                          AND check_code LIKE 'ISSUER%' AND confirm_action = 'accept'
                          AND COALESCE(rectify_status, 'pending') <> 'done'
                        """, Long.class, user.tenantId(), runId);
                if (pendingRectify != null && pendingRectify > 0) {
                    out.add(new TodoView(reviewId, IssuerSupport.str(review.get("title")),
                            "rectify", pendingRectify.intValue(), overdue, since));
                }
            }
            if ("pending".equals(status) || "rechecking".equals(status)) {
                out.add(new TodoView(reviewId, IssuerSupport.str(review.get("title")),
                        "recheck", 1, overdue, since));
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ 落库内部

    private void persistFacts(PilotUserPrincipal user, String runId, DocumentFacts facts) {
        for (FactValue fact : facts.all().values()) {
            if ("document_text".equals(fact.fieldName())) {
                continue; // 原文在 bid_block，事实表只存结构化字段
            }
            jdbc.update("""
                    INSERT INTO issuer_document_fact
                      (fact_id, tenant_id, run_id, field_name, value_text, value_num, value_date,
                       unit, confidence, source_kind, locator, evidence_quote)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON DUPLICATE KEY UPDATE value_text = VALUES(value_text), value_num = VALUES(value_num),
                      value_date = VALUES(value_date), unit = VALUES(unit),
                      confidence = VALUES(confidence), source_kind = VALUES(source_kind),
                      evidence_quote = VALUES(evidence_quote)
                    """,
                    IssuerSupport.newId(), user.tenantId(), runId,
                    IssuerSupport.trunc(fact.fieldName(), 64),
                    IssuerSupport.trunc(fact.valueText(), 512), fact.valueNum(),
                    fact.valueDate() == null ? null : Timestamp.valueOf(fact.valueDate().atStartOfDay()),
                    IssuerSupport.trunc(fact.unit(), 32),
                    BigDecimal.valueOf(fact.confidence()),
                    IssuerSupport.trunc(fact.sourceKind(), 16), null,
                    IssuerSupport.trunc(fact.evidenceQuote(), 2000));
        }
    }

    private void insertRuleResult(PilotUserPrincipal user, String runId, String ruleId,
            String checkpointId, String outcome, String reason, int findingCount) {
        jdbc.update("""
                INSERT INTO issuer_rule_result
                  (result_id, tenant_id, run_id, rule_id, checkpoint_id, outcome, reason, finding_count)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """,
                IssuerSupport.newId(), user.tenantId(), runId, ruleId,
                checkpointId == null ? "" : checkpointId, outcome,
                IssuerSupport.trunc(reason, 1000), findingCount);
    }

    private void insertFinding(PilotUserPrincipal user, Map<String, Object> review, String runId,
            String releaseId, String documentId, Map<String, Object> rule, RuleCheckpoint cp,
            CheckResult result, Map<String, String> prevFindingByFingerprint,
            DocumentType documentType) {
        String riskLevel = normalizeRisk(IssuerSupport.str(rule.get("risk_level")));
        // 提示级封顶：2.10 会签改轨迹核对口径；非完整文件完整性命中降提示，
        // 不以规则库原致命/严重等级驱动总体结论（规则库等级本身不动）。
        boolean promptOnly = "2.10".equals(result.ruleId())
                || (documentType != DocumentType.TENDER && cp != null
                        && cp.executorType() == RuleCheckpoint.ExecutorType.COMPLETENESS);
        if (promptOnly) {
            riskLevel = "advice";
        }
        String certainty = result.certainty().name().toLowerCase();
        String thresholdKind = cp == null ? "legal" : cp.thresholdKind().name().toLowerCase();
        if ("none".equals(thresholdKind)) {
            thresholdKind = "legal";
        }
        DispositionPolicy.Disposition disposition = DispositionPolicy.map(
                riskLevel, result.certainty(),
                cp == null ? RuleCheckpoint.ThresholdKind.LEGAL : cp.thresholdKind());
        String dispositionCode = disposition.name().toLowerCase();
        String fingerprint = fingerprint(result);
        String basis = basisSnapshot(rule);
        jdbc.update("""
                INSERT INTO bid_finding
                  (finding_id, tenant_id, project_id, document_id, check_code, verdict, severity,
                   suggestion, confidence, evidence, method, rule_ref, limitation, source_hash, status,
                   review_id, run_id, rule_id, checkpoint_id, rule_release_id, rule_name_snapshot,
                   basis_snapshot, threshold_snapshot, risk_level, disposition, judge_type, certainty,
                   threshold_kind, locator, evidence_quote, measured_value, threshold_value,
                   fingerprint, prev_finding_id, rectify_status)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'open',
                        ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'pending')
                """,
                IssuerSupport.newId(), user.tenantId(), projectIdOf(review), documentId,
                "ISSUER_" + IssuerSupport.str(rule.get("judge_type")),
                "hard".equals(certainty) ? "violated" : "suspect",
                severityOf(dispositionCode),
                IssuerSupport.trunc(suggestionOf(rule, result), 1024),
                BigDecimal.valueOf("hard".equals(certainty) ? 0.95 : "warning".equals(certainty) ? 0.5 : 0.6),
                IssuerSupport.trunc(result.message(), 4000),
                cp == null ? null : cp.executorType().name().toLowerCase(),
                IssuerSupport.trunc(result.ruleId() + " " + IssuerSupport.str(rule.get("name")), 512),
                DISCLAIMER, IssuerSupport.sha256(result.evidenceQuote()),
                IssuerSupport.str(review.get("review_id")), runId, result.ruleId(),
                result.checkpointId(), releaseId,
                IssuerSupport.trunc(IssuerSupport.str(rule.get("name")), 255),
                IssuerSupport.trunc(basis, 4000),
                IssuerSupport.trunc(result.thresholdValue(), 1000),
                riskLevel, dispositionCode, IssuerSupport.str(rule.get("judge_type")), certainty,
                thresholdKind, null,
                IssuerSupport.trunc(result.evidenceQuote(), 2000),
                IssuerSupport.trunc(result.measuredValue(), 255),
                IssuerSupport.trunc(result.thresholdValue(), 255),
                fingerprint, prevFindingByFingerprint.get(fingerprint));
    }

    private void insertEvent(PilotUserPrincipal user, String findingId, String reviewId, String action,
            String fromStatus, String toStatus, String reason) {
        jdbc.update("""
                INSERT INTO issuer_finding_event
                  (event_id, tenant_id, finding_id, review_id, action, from_status, to_status, reason, operator_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                IssuerSupport.newId(), user.tenantId(), findingId, reviewId, action,
                IssuerSupport.trunc(fromStatus, 64), IssuerSupport.trunc(toStatus, 64),
                IssuerSupport.trunc(reason, 2000), user.userId());
    }

    /** 上一轮 finding 指纹→finding_id（复审配对 prev_finding_id）。 */
    private Map<String, String> prevFingerprints(PilotUserPrincipal user, String reviewId, int roundNo) {
        if (roundNo <= 1) {
            return Map.of();
        }
        List<Map<String, Object>> prevRun = jdbc.queryForList("""
                SELECT run_id FROM issuer_review_run WHERE tenant_id = ? AND review_id = ? AND round_no = ?
                """, user.tenantId(), reviewId, roundNo - 1);
        if (prevRun.isEmpty()) {
            return Map.of();
        }
        Map<String, String> map = new LinkedHashMap<>();
        for (Map<String, Object> f : findingsOfRun(user, reviewId,
                IssuerSupport.str(prevRun.get(0).get("run_id")))) {
            map.put(IssuerSupport.str(f.get("fingerprint")), IssuerSupport.str(f.get("finding_id")));
        }
        return map;
    }

    /**
     * 复审判定回写上一轮：指纹配对仍命中→still_hit；消失且数值/日期类字段已判定通过
     * →passed（自动复审通过）；其余消失→pending_manual（疑似已整改，待人工确认）。
     */
    private void markRecheckResults(PilotUserPrincipal user, String reviewId, int roundNo, String runId,
            Map<String, List<CheckResult>> resultsByRule,
            Map<String, RuleCheckpoint> catalogByCheckpoint) {
        if (roundNo <= 1) {
            return;
        }
        List<Map<String, Object>> prevRun = jdbc.queryForList("""
                SELECT run_id FROM issuer_review_run WHERE tenant_id = ? AND review_id = ? AND round_no = ?
                """, user.tenantId(), reviewId, roundNo - 1);
        if (prevRun.isEmpty()) {
            return;
        }
        Set<String> currFingerprints = new LinkedHashSet<>();
        for (Map<String, Object> f : findingsOfRun(user, reviewId, runId)) {
            currFingerprints.add(IssuerSupport.str(f.get("fingerprint")));
        }
        for (Map<String, Object> prev : findingsOfRun(user, reviewId,
                IssuerSupport.str(prevRun.get(0).get("run_id")))) {
            String recheck;
            if (currFingerprints.contains(IssuerSupport.str(prev.get("fingerprint")))) {
                recheck = "still_hit";
            } else {
                RuleCheckpoint cp = catalogByCheckpoint.get(IssuerSupport.str(prev.get("checkpoint_id")));
                boolean numericOrDate = cp != null && (cp.executorType() == RuleCheckpoint.ExecutorType.NUMERIC
                        || cp.executorType() == RuleCheckpoint.ExecutorType.DATE_INTERVAL);
                boolean rulePassed = resultsByRule
                        .getOrDefault(IssuerSupport.str(prev.get("rule_id")), List.of()).stream()
                        .anyMatch(r -> r.checkpointId().equals(IssuerSupport.str(prev.get("checkpoint_id")))
                                && r.outcome() == CheckResult.Outcome.PASS);
                recheck = numericOrDate && rulePassed ? "passed" : "pending_manual";
            }
            jdbc.update("UPDATE bid_finding SET recheck_result = ? WHERE tenant_id = ? AND finding_id = ?",
                    recheck, user.tenantId(), IssuerSupport.str(prev.get("finding_id")));
            insertEvent(user, IssuerSupport.str(prev.get("finding_id")), reviewId, "recheck",
                    null, recheck, "第 " + roundNo + " 轮复审判定");
        }
    }

    private CoverageView buildCoverage(PilotUserPrincipal user, String runId,
            List<Map<String, Object>> rules, List<String> notices) {
        int enabled = 0;
        Map<String, Integer> byJudgeType = new LinkedHashMap<>();
        for (Map<String, Object> rule : rules) {
            if (IssuerSupport.boolVal(rule.get("enabled"))) {
                enabled++;
            }
            byJudgeType.merge(IssuerSupport.str(rule.get("judge_type")), 1, Integer::sum);
        }
        Map<String, Integer> byOutcome = new LinkedHashMap<>();
        List<String> unjudgedReasons = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList("""
                SELECT outcome, reason, COUNT(*) AS c FROM issuer_rule_result
                WHERE tenant_id = ? AND run_id = ? GROUP BY outcome, reason
                """, user.tenantId(), runId)) {
            byOutcome.merge(IssuerSupport.str(r.get("outcome")),
                    IssuerSupport.intVal(r.get("c"), 0), Integer::sum);
            if ("unjudged".equals(IssuerSupport.str(r.get("outcome")))
                    && r.get("reason") != null && unjudgedReasons.size() < 20
                    && !unjudgedReasons.contains(IssuerSupport.str(r.get("reason")))) {
                unjudgedReasons.add(IssuerSupport.str(r.get("reason")));
            }
        }
        return new CoverageView(rules.size(), enabled, rules.size() - enabled,
                byJudgeType, byOutcome, unjudgedReasons,
                notices == null ? List.of() : List.copyOf(notices));
    }

    private CoverageView coverageOf(PilotUserPrincipal user, Map<String, Object> run) {
        Object raw = run.get("coverage_json");
        if (raw != null) {
            try {
                return mapper.readValue(raw.toString(), CoverageView.class);
            } catch (Exception ignored) {
                // 快照损坏时按 rule_result 现算，不阻塞报告
            }
        }
        List<Map<String, Object>> rules = jdbc.queryForList(
                "SELECT * FROM issuer_rule WHERE tenant_id = ?", user.tenantId());
        return buildCoverage(user, IssuerSupport.str(run.get("run_id")), rules, List.of());
    }

    /** 按最新一轮命中重算任务状态与总体结论（提示性，不硬阻断发布）。 */
    private void refreshReviewState(PilotUserPrincipal user, String reviewId) {
        Map<String, Object> review = reviewRow(user, reviewId);
        if ("void".equals(IssuerSupport.str(review.get("status")))) {
            return;
        }
        Map<String, Object> run = latestRun(user, reviewId);
        if (run == null) {
            return;
        }
        List<Map<String, Object>> findings = findingsOfRun(user, reviewId,
                IssuerSupport.str(run.get("run_id")));
        boolean anyPendingConfirm = findings.stream()
                .anyMatch(f -> f.get("confirm_action") == null);
        boolean anyPendingRectify = findings.stream().anyMatch(f ->
                "accept".equals(IssuerSupport.str(f.get("confirm_action")))
                        && !"done".equals(IssuerSupport.str(f.get("rectify_status"))));
        String status = anyPendingConfirm ? "confirming"
                : anyPendingRectify ? "rectifying" : "done";
        boolean blockerUnclosed = findings.stream().anyMatch(f ->
                "blocker".equals(IssuerSupport.str(f.get("disposition"))) && !isClosed(f));
        boolean mustFixUnclosed = findings.stream().anyMatch(f ->
                "must_fix".equals(IssuerSupport.str(f.get("disposition"))) && !isClosed(f));
        String conclusion = blockerUnclosed ? "不建议发布"
                : mustFixUnclosed ? "整改后发布" : "建议发布";
        jdbc.update("""
                UPDATE issuer_review SET status = ?, overall_conclusion = ?
                WHERE tenant_id = ? AND review_id = ?
                """, status, conclusion, user.tenantId(), reviewId);
    }

    private static boolean isClosed(Map<String, Object> f) {
        String action = IssuerSupport.str(f.get("confirm_action"));
        if ("reject".equals(action) || "keep".equals(action)) {
            return true;
        }
        return "accept".equals(action)
                && ("done".equals(IssuerSupport.str(f.get("rectify_status")))
                || "passed".equals(IssuerSupport.str(f.get("recheck_result"))));
    }

    // ------------------------------------------------------------------ 查询内部

    private Map<String, Object> reviewRow(PilotUserPrincipal user, String reviewId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM issuer_review WHERE tenant_id = ? AND review_id = ?",
                user.tenantId(), reviewId);
        if (rows.isEmpty()) {
            throw IssuerApiException.notFound("审查任务 " + reviewId);
        }
        return rows.get(0);
    }

    private Map<String, Object> runRow(PilotUserPrincipal user, String runId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM issuer_review_run WHERE tenant_id = ? AND run_id = ?",
                user.tenantId(), runId);
        if (rows.isEmpty()) {
            throw IssuerApiException.notFound("审查轮次 " + runId);
        }
        return rows.get(0);
    }

    private Map<String, Object> findingRow(PilotUserPrincipal user, String findingId) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT * FROM bid_finding WHERE tenant_id = ? AND finding_id = ?
                  AND check_code LIKE 'ISSUER%'
                """, user.tenantId(), findingId);
        if (rows.isEmpty()) {
            throw IssuerApiException.notFound("命中项 " + findingId);
        }
        return rows.get(0);
    }

    private Map<String, Object> documentRow(PilotUserPrincipal user, String documentId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM bid_document WHERE tenant_id = ? AND document_id = ?",
                user.tenantId(), documentId);
        if (rows.isEmpty()) {
            throw IssuerApiException.notFound("文件 " + documentId);
        }
        return rows.get(0);
    }

    private Map<String, Object> latestRun(PilotUserPrincipal user, String reviewId) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT * FROM issuer_review_run WHERE tenant_id = ? AND review_id = ?
                ORDER BY round_no DESC LIMIT 1
                """, user.tenantId(), reviewId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private List<Map<String, Object>> findingsOfRun(PilotUserPrincipal user, String reviewId, String runId) {
        return jdbc.queryForList("""
                SELECT * FROM bid_finding WHERE tenant_id = ? AND review_id = ? AND run_id = ?
                  AND check_code LIKE 'ISSUER%'
                ORDER BY FIELD(disposition,'blocker','must_fix','fix_advice','optimize'), rule_id, finding_id
                """, user.tenantId(), reviewId, runId);
    }

    private List<BidParsedBlock> loadBlocks(PilotUserPrincipal user, String documentId) {
        return jdbc.queryForList("""
                SELECT seq, kind, style, level, chapter, section, page, table_index, row_index,
                       `text`, char_count, locator, source_hash
                FROM bid_block WHERE tenant_id = ? AND document_id = ? ORDER BY seq
                """, user.tenantId(), documentId).stream().map(r -> new BidParsedBlock(
                IssuerSupport.intVal(r.get("seq"), 0),
                IssuerSupport.str(r.get("kind")), IssuerSupport.str(r.get("style")),
                r.get("level") instanceof Number n ? n.intValue() : null,
                IssuerSupport.str(r.get("chapter")), IssuerSupport.str(r.get("section")),
                r.get("page") instanceof Number n ? n.intValue() : null,
                r.get("table_index") instanceof Number n ? n.intValue() : null,
                r.get("row_index") instanceof Number n ? n.intValue() : null,
                IssuerSupport.str(r.get("text")),
                IssuerSupport.intVal(r.get("char_count"), 0),
                List.of(), IssuerSupport.str(r.get("source_hash")),
                IssuerSupport.str(r.get("locator")))).toList();
    }

    // ------------------------------------------------------------------ 视图映射

    /** 文件类型存 metadata_json.documentType（不加表列）；旧单无此键默认 TENDER。 */
    private static DocumentType documentTypeOf(Map<String, Object> review) {
        Object raw = review.get("metadata_json");
        if (raw == null) {
            return DocumentType.TENDER;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\"documentType\"\\s*:\\s*\"([A-Za-z_]+)\"")
                .matcher(raw.toString());
        return m.find() ? DocumentType.fromString(m.group(1)) : DocumentType.TENDER;
    }

    private static ReviewView toReviewView(Map<String, Object> r) {
        return new ReviewView(
                IssuerSupport.str(r.get("review_id")),
                IssuerSupport.str(r.get("title")),
                IssuerSupport.str(r.get("project_id")),
                IssuerSupport.str(r.get("purchase_method")),
                IssuerSupport.str(r.get("category")),
                r.get("budget_amount") instanceof Number n ? new BigDecimal(n.toString()) : null,
                documentTypeOf(r).name(),
                IssuerSupport.str(r.get("owner_user_id")),
                IssuerSupport.str(r.get("status")),
                IssuerSupport.str(r.get("current_document_id")),
                IssuerSupport.intVal(r.get("current_version_no"), 0),
                IssuerSupport.str(r.get("locked_release_id")),
                IssuerSupport.str(r.get("overall_conclusion")),
                IssuerSupport.toInstant(r.get("created_at")),
                IssuerSupport.toInstant(r.get("updated_at")));
    }

    private RunView toRunView(Map<String, Object> r) {
        CoverageView coverage = null;
        Object raw = r.get("coverage_json");
        if (raw != null) {
            try {
                coverage = mapper.readValue(raw.toString(), CoverageView.class);
            } catch (Exception ignored) {
                coverage = null;
            }
        }
        return new RunView(
                IssuerSupport.str(r.get("run_id")),
                IssuerSupport.str(r.get("review_id")),
                IssuerSupport.intVal(r.get("round_no"), 0),
                IssuerSupport.str(r.get("document_id")),
                IssuerSupport.str(r.get("content_hash")),
                IssuerSupport.str(r.get("rule_release_id")),
                IssuerSupport.str(r.get("status")),
                coverage,
                IssuerSupport.str(r.get("error_message")),
                IssuerSupport.toInstant(r.get("started_at")),
                IssuerSupport.toInstant(r.get("finished_at")));
    }

    private static FactView toFactView(Map<String, Object> r) {
        return new FactView(
                IssuerSupport.str(r.get("field_name")),
                IssuerSupport.str(r.get("value_text")),
                r.get("value_num") instanceof Number n ? new BigDecimal(n.toString()) : null,
                IssuerSupport.toInstant(r.get("value_date")),
                IssuerSupport.str(r.get("unit")),
                r.get("confidence") instanceof Number n ? new BigDecimal(n.toString()) : null,
                IssuerSupport.str(r.get("source_kind")),
                IssuerSupport.str(r.get("locator")),
                IssuerSupport.str(r.get("evidence_quote")),
                IssuerSupport.str(r.get("corrected_by")),
                IssuerSupport.str(r.get("original_value")));
    }

    private static FindingView toFindingView(Map<String, Object> f) {
        return new FindingView(
                IssuerSupport.str(f.get("finding_id")),
                IssuerSupport.str(f.get("review_id")),
                IssuerSupport.str(f.get("run_id")),
                IssuerSupport.str(f.get("rule_id")),
                IssuerSupport.str(f.get("checkpoint_id")),
                IssuerSupport.str(f.get("rule_name_snapshot")),
                IssuerSupport.str(f.get("risk_level")),
                IssuerSupport.str(f.get("disposition")),
                IssuerSupport.str(f.get("judge_type")),
                IssuerSupport.str(f.get("certainty")),
                IssuerSupport.str(f.get("threshold_kind")),
                IssuerSupport.str(f.get("verdict")),
                IssuerSupport.str(f.get("locator")),
                IssuerSupport.str(f.get("evidence_quote")),
                IssuerSupport.str(f.get("measured_value")),
                IssuerSupport.str(f.get("threshold_value")),
                IssuerSupport.str(f.get("basis_snapshot")),
                IssuerSupport.str(f.get("suggestion")),
                IssuerSupport.str(f.get("confirm_action")),
                IssuerSupport.str(f.get("confirm_by")),
                IssuerSupport.toInstant(f.get("confirm_at")),
                IssuerSupport.str(f.get("confirm_reason")),
                IssuerSupport.str(f.get("rectify_status")),
                IssuerSupport.str(f.get("recheck_result")),
                IssuerSupport.toInstant(f.get("created_at")));
    }

    // ------------------------------------------------------------------ 小工具

    /** bid_finding/bid_block 的 project_id 非空：无关联项目时以 review_id 占位隔离。 */
    private static String projectIdOf(Map<String, Object> review) {
        String projectId = IssuerSupport.str(review.get("project_id"));
        return projectId == null || projectId.isBlank()
                ? IssuerSupport.str(review.get("review_id")) : projectId;
    }

    private static String fingerprint(CheckResult r) {
        return IssuerSupport.sha256(r.ruleId() + "|" + r.checkpointId() + "|"
                + (r.evidenceQuote() == null ? "" : r.evidenceQuote().replaceAll("\\s+", ""))
                + "|" + (r.measuredValue() == null ? "" : r.measuredValue()));
    }

    private String basisSnapshot(Map<String, Object> rule) {
        List<String> legal = IssuerSupport.jsonStringList(mapper, rule.get("legal_basis"));
        List<String> enterprise = IssuerSupport.jsonStringList(mapper, rule.get("enterprise_basis"));
        List<String> all = new ArrayList<>(legal);
        all.addAll(enterprise);
        return all.isEmpty() ? null : String.join("；", all);
    }

    private static String suggestionOf(Map<String, Object> rule, CheckResult result) {
        String template = IssuerSupport.str(rule.get("suggestion_template"));
        if (template != null && !template.isBlank()) {
            return template;
        }
        return "按规则 " + result.ruleId() + " 整改：实测 " + result.measuredValue()
                + "，阈值 " + result.thresholdValue() + "；" + result.message();
    }

    private static String severityOf(String disposition) {
        return switch (disposition == null ? "" : disposition) {
            case "blocker" -> "BLOCKER";
            case "must_fix" -> "HIGH";
            case "fix_advice" -> "MEDIUM";
            default -> "LOW";
        };
    }

    private static String normalizeRisk(String riskLevel) {
        return "suggestion".equals(riskLevel) ? "advice" : riskLevel;
    }

    private static String dispositionLabel(String disposition) {
        return switch (disposition == null ? "" : disposition) {
            case "blocker" -> "阻断发布（提示）";
            case "must_fix" -> "发布前必改";
            case "fix_advice" -> "提示整改";
            case "optimize" -> "建议优化";
            default -> disposition;
        };
    }

    private static String riskLabel(String riskLevel) {
        return switch (riskLevel == null ? "" : riskLevel) {
            case "fatal" -> "致命";
            case "serious" -> "严重";
            case "general" -> "一般";
            case "advice" -> "建议";
            default -> riskLevel;
        };
    }

    private static BigDecimal parseDecimal(String text) {
        try {
            return new BigDecimal(text.trim());
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static LocalDate parseDate(String text) {
        try {
            return LocalDate.parse(text.trim());
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String firstNonNull(String a, String b) {
        return a != null ? a : b;
    }

    private static String esc(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    private static String csv(Object value) {
        if (value == null) {
            return "";
        }
        String text = value.toString();
        return text.contains(",") || text.contains("\"") || text.contains("\n")
                ? "\"" + text.replace("\"", "\"\"") + "\"" : text;
    }
}
