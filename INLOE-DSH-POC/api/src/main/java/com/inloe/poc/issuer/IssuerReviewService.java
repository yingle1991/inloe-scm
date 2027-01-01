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
        if (projectId == null) {
            throw IssuerApiException.validation("所属招标项目必填（projectId）");
        }
        Long projectCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM bid_project WHERE tenant_id = ? AND project_id = ? AND deleted_at IS NULL",
                Long.class, user.tenantId(), projectId);
        if (projectCount == null || projectCount == 0) {
            throw IssuerApiException.validation("所属招标项目不存在：" + projectId);
        }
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
            String projectId, Integer page, Integer size) {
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
        if (projectId != null && !projectId.isBlank()) {
            where.append(" AND project_id = ?");
            args.add(projectId.trim());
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

    /**
     * 绑定项目已有文件版本：复用 bid_document/bid_block 的解析结果，不重复上传与解析，
     * 只把审查当前文件锁到所选版本；项目后续上传新版本不影响本审查。
     */
    @Transactional
    public ReviewView bindDocument(PilotUserPrincipal user, String reviewId, String documentId) {
        IssuerSupport.requireWritable(user);
        Map<String, Object> review = reviewRow(user, reviewId);
        if ("void".equals(IssuerSupport.str(review.get("status")))) {
            throw IssuerApiException.conflict("审查任务已作废，不能绑定文件");
        }
        String projectId = blankToNull(IssuerSupport.str(review.get("project_id")));
        if (projectId == null) {
            throw IssuerApiException.validation("该审查未关联招标项目，请直接上传文件");
        }
        if (documentId == null || documentId.isBlank()) {
            throw IssuerApiException.validation("请选择项目文件版本");
        }
        String targetDocumentId = documentId.trim();
        Map<String, Object> document = documentRow(user, targetDocumentId);
        if (!projectId.equals(IssuerSupport.str(document.get("project_id")))) {
            throw IssuerApiException.validation("所选文件不属于该审查关联的项目");
        }
        if (!"tender".equalsIgnoreCase(IssuerSupport.str(document.get("kind")))) {
            throw IssuerApiException.validation("只能绑定招标文件（tender）版本");
        }
        if (!"PARSED".equalsIgnoreCase(IssuerSupport.str(document.get("parse_status")))) {
            throw IssuerApiException.validation("所选文件尚未解析完成，请先在项目中完成解析");
        }
        if (blocks.countByDocument(user.tenantId(), projectId, targetDocumentId) <= 0) {
            throw IssuerApiException.validation("所选文件未解析出文本块，请先在项目中重新解析");
        }
        if (targetDocumentId.equals(IssuerSupport.str(review.get("current_document_id")))) {
            return toReviewView(review);
        }
        int versionNo = IssuerSupport.intVal(review.get("current_version_no"), 0) + 1;
        jdbc.update("""
                UPDATE issuer_review SET current_document_id = ?, current_version_no = ?,
                  status = CASE WHEN status IN ('draft', 'parsing') THEN 'pending' ELSE status END
                WHERE tenant_id = ? AND review_id = ?
                """, targetDocumentId, versionNo, user.tenantId(), reviewId);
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
            return readDocumentBytes(storage, user, document, 200L * 1024 * 1024);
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
            byte[] actual = readDocumentBytes(storage, user, document, 200L * 1024 * 1024);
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

    /** 原件读取：审查自传原件走 _issuer 域，绑定项目文件走项目 incoming 域。 */
    private byte[] readDocumentBytes(ObjectStorageService storage, PilotUserPrincipal user,
            Map<String, Object> document, long maxBytes) {
        String key = IssuerSupport.str(document.get("storage_key"));
        String issuerPrefix = user.tenantId() + "/" + ObjectKeys.ISSUER_SEGMENT + "/";
        if (key != null && key.startsWith(issuerPrefix)) {
            return storage.readIssuerAll(user.tenantId(), key, maxBytes);
        }
        String projectId = blankToNull(IssuerSupport.str(document.get("project_id")));
        if (projectId == null) {
            throw new ObjectStorageException(ObjectStorageException.OBJECT_KEY_INVALID,
                    "文件缺少项目归属，无法读取原件");
        }
        return storage.readAll(user.tenantId(), projectId, key, maxBytes);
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
        String reviewProjectId = blankToNull(IssuerSupport.str(review.get("project_id")));
        if (reviewProjectId != null
                && !reviewProjectId.equals(IssuerSupport.str(document.get("project_id")))) {
            throw IssuerApiException.validation("所选文件不属于该审查关联的项目");
        }
        List<BidParsedBlock> docBlocks = loadBlocks(user, documentId);
        if (docBlocks.isEmpty()) {
            throw IssuerApiException.validation("所选文件尚未解析出文本内容，请先在项目中解析文件");
        }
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
        // B 类语义判定：环境变量启用才调模型，未启用记未判定；调用计量逐条落库（#76）
        com.inloe.poc.issuer.semantic.SemanticJudges.MeteredResults metered =
                com.inloe.poc.issuer.semantic.SemanticJudges.judgeTextMetered(documentText);
        results.addAll(metered.results());
        persistModelCalls(user, reviewId, runId, metered.meter());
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

        DocumentLocator locator = DocumentLocator.of(documentText);
        persistFacts(user, runId, facts, locator);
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
                    case "C" -> ExternalDataWarnings.reason(ruleId,
                            IssuerSupport.str(rule.get("name")));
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
                            documentType, locator);
                    hits = 1;
                    findingTotal++;
                }
                insertRuleResult(user, runId, ruleId, r.checkpointId(),
                        r.outcome().name().toLowerCase(),
                        IssuerSupport.trunc(r.message(), 1000), hits);
            }
        }
        markRecheckResults(user, reviewId, roundNo, runId, resultsByRule, catalogByCheckpoint);

        CoverageView coverage = buildCoverage(user, runId, rules, notices, metered.meter());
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

    /**
     * 可打印 HTML 报告（A4 白底、打印样式）：审查概要/覆盖范围声明/命中明细（带条款
     * 定位与确认状态）/规则版本/辅助审查声明。存量命中 locator 为空时按证据现算回填
     * 展示（不回写库，落库回填在 startRun）。浏览器打开后可直接打印/另存 PDF。
     */
    public String reportHtml(PilotUserPrincipal user, String reviewId) {
        IssuerSupport.requireWorkbench(user);
        Map<String, Object> review = reviewRow(user, reviewId);
        Map<String, Object> run = latestRun(user, reviewId);
        List<Map<String, Object>> findings = run == null ? List.of()
                : findingsOfRun(user, reviewId, IssuerSupport.str(run.get("run_id")));
        CoverageView coverage = run == null ? null : coverageOf(user, run);
        DocumentLocator locator = locatorForRun(user, run);
        DocumentType reportType = documentTypeOf(review);
        String generatedAt = java.time.LocalDateTime.now(IssuerSupport.ZONE)
                .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));

        Map<String, Integer> byDisposition = new LinkedHashMap<>();
        Map<String, Integer> byConfirm = new LinkedHashMap<>();
        int unclosed = 0;
        for (Map<String, Object> f : findings) {
            byDisposition.merge(IssuerSupport.str(f.get("disposition")), 1, Integer::sum);
            byConfirm.merge(confirmLabel(IssuerSupport.str(f.get("confirm_action"))), 1, Integer::sum);
            if (!isClosed(f)) {
                unclosed++;
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append("<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">")
                .append("<title>采购文件发布前审查报告</title><style>")
                .append("@page{size:A4;margin:18mm 15mm}")
                .append("body{background:#fff;color:#1a1a1a;font-family:\"PingFang SC\",\"Microsoft YaHei\",sans-serif;")
                .append("margin:32px auto;max-width:1024px;padding:0 24px;font-size:14px;line-height:1.6}")
                .append("h1{text-align:center;font-size:22px;margin:0 0 8px}")
                .append("h2{font-size:16px;border-bottom:2px solid #333;padding-bottom:4px;margin:28px 0 12px}")
                .append(".sub{text-align:center;color:#555;margin:0 0 16px}")
                .append(".disclaimer{border:1px solid #b00020;background:#fff8f8;padding:10px 14px;margin:16px 0}")
                .append("table{border-collapse:collapse;width:100%}")
                .append("td,th{border:1px solid #bbb;padding:6px 8px;font-size:12.5px;vertical-align:top;text-align:left}")
                .append("th{background:#f2f2f2}")
                .append(".meta td:first-child{width:140px;background:#f7f7f7;font-weight:bold}")
                .append(".blocker{color:#b00020;font-weight:bold}.must_fix{color:#e65100;font-weight:bold}")
                .append(".fix_advice{color:#8d6e00}.optimize{color:#555}")
                .append(".locator{color:#1a4d8f}.evidence{color:#333;white-space:pre-wrap;word-break:break-all}")
                .append(".toolbar{text-align:right;margin-bottom:12px}")
                .append(".toolbar button{padding:6px 18px;font-size:14px;cursor:pointer}")
                .append(".foot{margin-top:24px;color:#555;font-size:12.5px}")
                .append("@media print{body{margin:0;max-width:none;padding:0}.toolbar{display:none}")
                .append("thead{display:table-header-group}tr{page-break-inside:avoid}h2{page-break-after:avoid}}")
                .append("</style></head><body>");
        sb.append("<div class=\"toolbar\"><button onclick=\"window.print()\">打印 / 另存 PDF</button></div>");
        sb.append("<h1>采购文件发布前审查报告</h1>");
        sb.append("<p class=\"sub\">").append(esc(IssuerSupport.str(review.get("title"))))
                .append("｜生成时间 ").append(generatedAt).append("（Asia/Shanghai）</p>");
        sb.append("<div class=\"disclaimer\"><b>声明：</b>").append(esc(DISCLAIMER))
                .append("本报告覆盖范围见下文「覆盖范围声明」，未覆盖/未判定部分已明示，")
                .append("不因报告未提及而视为无风险。</div>");

        // 一、审查概要
        sb.append("<h2>一、审查概要</h2><table class=\"meta\">");
        metaRow(sb, "审查任务", IssuerSupport.str(review.get("title")));
        metaRow(sb, "文件类型", reportType.label() + "（" + reportType.name() + "）");
        metaRow(sb, "采购方式 / 品类", joinSlash(IssuerSupport.str(review.get("purchase_method")),
                IssuerSupport.str(review.get("category"))));
        metaRow(sb, "总体结论（提示）", IssuerSupport.str(review.get("overall_conclusion")));
        if (run != null) {
            metaRow(sb, "审查轮次", "第 " + IssuerSupport.intVal(run.get("round_no"), 0) + " 轮");
            metaRow(sb, "规则库版本", releaseLabel(user, run, review));
            metaRow(sb, "文件哈希（SHA-256）", IssuerSupport.str(run.get("content_hash")));
        } else {
            metaRow(sb, "审查轮次", "尚未发起审查");
            metaRow(sb, "规则库版本", releaseLabel(user, null, review));
        }
        metaRow(sb, "命中总数", findings.size() + " 条（未闭环 " + unclosed + " 条）");
        metaRow(sb, "处置档分布", dispositionSummary(byDisposition));
        metaRow(sb, "确认状态分布", mapSummary(byConfirm));
        sb.append("</table>");

        // 二、覆盖范围声明
        sb.append("<h2>二、覆盖范围声明</h2>");
        if (coverage != null) {
            sb.append("<p>本轮按规则库版本 ").append(esc(releaseLabel(user, run, review)))
                    .append(" 审查：规则共 ").append(coverage.totalRules())
                    .append(" 条，启用 ").append(coverage.enabledRules())
                    .append(" 条，停用 ").append(coverage.disabledRules())
                    .append(" 条。判定类型分布：").append(esc(judgeTypeSummary(coverage.byJudgeType())))
                    .append("；逐条结果分布：").append(esc(outcomeSummary(coverage.byOutcome())))
                    .append("。</p>");
            sb.append("<p>B 类语义识别、C 类外部数据核验未覆盖或数据不足的部分，已在逐条结果中")
                    .append("明示「未判定」并给出原因，不沉默、不猜测；未判定不等于无风险，")
                    .append("发布前须由审查人结合原文人工复核。</p>");
            if (coverage.unjudgedReasons() != null && !coverage.unjudgedReasons().isEmpty()) {
                sb.append("<p>未判定原因（去重）：")
                        .append(esc(String.join("；", coverage.unjudgedReasons()))).append("</p>");
            }
            if (coverage.notices() != null) {
                for (String notice : coverage.notices()) {
                    sb.append("<p>").append(esc(notice)).append("</p>");
                }
            }
            if (coverage.externalDataWarnings() != null
                    && !coverage.externalDataWarnings().isEmpty()) {
                sb.append("<p><b>C 类未判定-需外部数据预警（")
                        .append(coverage.externalDataWarnings().size())
                        .append(" 条）：</b>以下规则因缺外部/过程数据本轮未判定，"
                                + "不算通过、不算命中，不升级总体结论；外部数据接入前"
                                + "请按逐条建议人工核查。</p><ul>");
                for (String warning : coverage.externalDataWarnings()) {
                    sb.append("<li>").append(esc(warning)).append("</li>");
                }
                sb.append("</ul>");
            }
            if (coverage.modelCalls() != null) {
                sb.append("<p><b>模型调用计量：</b>")
                        .append(esc(coverage.modelCalls().summaryLine()))
                        .append("。逐条记录见 issuer_model_call（kind/组/规则/尝试序号/成败/耗时/token）。</p>");
            } else {
                sb.append("<p><b>模型调用计量：</b>本轮为计量上线前轮次，未计量（不估算）。</p>");
            }
        } else {
            sb.append("<p>尚未发起审查，无覆盖范围可声明；本报告不构成任何审查结论。</p>");
        }

        // 三、命中明细
        sb.append("<h2>三、命中明细（").append(findings.size()).append(" 条）</h2>");
        if (findings.isEmpty()) {
            sb.append("<p>本轮无命中。无命中仅表示已覆盖规则未检出问题，")
                    .append("未覆盖/未判定部分见覆盖范围声明。</p>");
        } else {
            sb.append("<table><thead><tr><th>#</th><th>规则</th><th>处置 / 等级</th>")
                    .append("<th>条款定位</th><th>证据摘录</th><th>实测 / 阈值</th>")
                    .append("<th>依据</th><th>整改建议</th><th>确认 / 整改 / 复审</th></tr></thead><tbody>");
            int seq = 0;
            for (Map<String, Object> f : findings) {
                seq++;
                sb.append("<tr><td>").append(seq).append("</td><td>")
                        .append(esc(IssuerSupport.str(f.get("rule_id")))).append(" ")
                        .append(esc(IssuerSupport.str(f.get("rule_name_snapshot"))))
                        .append("<br>").append(esc(judgeTypeLabel(IssuerSupport.str(f.get("judge_type")))))
                        .append(" · ").append(esc(certaintyLabel(IssuerSupport.str(f.get("certainty")))))
                        .append("</td><td class=\"").append(esc(IssuerSupport.str(f.get("disposition"))))
                        .append("\">")
                        .append(esc(dispositionLabel(IssuerSupport.str(f.get("disposition")))))
                        .append("<br>").append(esc(riskLabel(IssuerSupport.str(f.get("risk_level")))))
                        .append("experience".equals(IssuerSupport.str(f.get("threshold_kind")))
                                ? "（预警阈值，可配置）" : "（法规红线）")
                        .append("</td><td class=\"locator\">")
                        .append(esc(findingLocator(f, locator)))
                        .append("</td><td class=\"evidence\">")
                        .append(esc(IssuerSupport.str(f.get("evidence_quote"))))
                        .append("</td><td>").append(esc(IssuerSupport.str(f.get("measured_value"))))
                        .append(" / ").append(esc(IssuerSupport.str(f.get("threshold_value"))))
                        .append("</td><td>").append(esc(IssuerSupport.str(f.get("basis_snapshot"))))
                        .append("</td><td>").append(esc(IssuerSupport.str(f.get("suggestion"))))
                        .append("</td><td>")
                        .append(esc(confirmLabel(IssuerSupport.str(f.get("confirm_action")))))
                        .append(confirmBySuffix(f))
                        .append("<br>整改：").append(esc(rectifyLabel(IssuerSupport.str(f.get("rectify_status")))))
                        .append("<br>复审：").append(esc(recheckLabel(IssuerSupport.str(f.get("recheck_result")))))
                        .append("</td></tr>");
            }
            sb.append("</tbody></table>");
        }
        sb.append("<p class=\"foot\">驳回/说明保留项保留展示不消失，轨迹以确认流水为准；")
                .append("条款定位为证据摘录在原文中的逐字定位（完整性缺失类标「全文未检出」，")
                .append("汇总/改写证据标「原文未定位」），定位偏移以解析文本为准，")
                .append("与原件版式页码可能不一致，复核时以章节标题为准。</p>");
        sb.append("<p class=\"foot\">").append(esc(DISCLAIMER))
                .append("导出动作经「登记导出」留痕（issuer_report_export：用途/格式/文件哈希/导出人）。</p>");
        sb.append("</body></html>");
        return sb.toString();
    }

    /**
     * 整改闭环台账 CSV（UTF-8 BOM，Excel 直开）：命中、定位、确认人、整改状态、
     * 复审结果一表闭环；中文表头与中文状态标签，末尾附声明行。
     */
    public String reportCsv(PilotUserPrincipal user, String reviewId) {
        IssuerSupport.requireWorkbench(user);
        Map<String, Object> review = reviewRow(user, reviewId);
        Map<String, Object> run = latestRun(user, reviewId);
        List<Map<String, Object>> findings = run == null ? List.of()
                : findingsOfRun(user, reviewId, IssuerSupport.str(run.get("run_id")));
        DocumentLocator locator = locatorForRun(user, run);
        String release = releaseLabel(user, run, review);
        String round = run == null ? "" : "第" + IssuerSupport.intVal(run.get("round_no"), 0) + "轮";
        StringBuilder sb = new StringBuilder();
        sb.append("\uFEFF序号,审查任务,审查轮次,规则库版本,规则编号,判定点,规则名称,处置档,风险等级,"
                + "判定类型,确定性,阈值属性,条款定位,证据摘录,实测值,阈值,依据,整改建议,"
                + "确认状态,确认人,确认时间,确认理由,整改状态,整改人,整改时间,复审结果\n");
        int seq = 0;
        for (Map<String, Object> f : findings) {
            seq++;
            sb.append(csv(seq)).append(',').append(csv(review.get("title"))).append(',')
                    .append(csv(round)).append(',').append(csv(release)).append(',')
                    .append(csv(f.get("rule_id"))).append(',').append(csv(f.get("checkpoint_id"))).append(',')
                    .append(csv(f.get("rule_name_snapshot"))).append(',')
                    .append(csv(dispositionLabel(IssuerSupport.str(f.get("disposition"))))).append(',')
                    .append(csv(riskLabel(IssuerSupport.str(f.get("risk_level"))))).append(',')
                    .append(csv(judgeTypeLabel(IssuerSupport.str(f.get("judge_type"))))).append(',')
                    .append(csv(certaintyLabel(IssuerSupport.str(f.get("certainty"))))).append(',')
                    .append(csv("experience".equals(IssuerSupport.str(f.get("threshold_kind")))
                            ? "经验预警（可配置）" : "法规红线")).append(',')
                    .append(csv(findingLocator(f, locator))).append(',')
                    .append(csv(f.get("evidence_quote"))).append(',')
                    .append(csv(f.get("measured_value"))).append(',')
                    .append(csv(f.get("threshold_value"))).append(',')
                    .append(csv(f.get("basis_snapshot"))).append(',')
                    .append(csv(f.get("suggestion"))).append(',')
                    .append(csv(confirmLabel(IssuerSupport.str(f.get("confirm_action"))))).append(',')
                    .append(csv(f.get("confirm_by"))).append(',')
                    .append(csv(formatTime(f.get("confirm_at")))).append(',')
                    .append(csv(f.get("confirm_reason"))).append(',')
                    .append(csv(rectifyLabel(IssuerSupport.str(f.get("rectify_status"))))).append(',')
                    .append(csv(f.get("rectify_by"))).append(',')
                    .append(csv(formatTime(f.get("rectify_at")))).append(',')
                    .append(csv(recheckLabel(IssuerSupport.str(f.get("recheck_result")))))
                    .append('\n');
        }
        sb.append("# 声明：").append(DISCLAIMER)
                .append("覆盖范围见 HTML 报告「覆盖范围声明」；未判定不等于无风险。\n");
        sb.append("# 条款定位为证据摘录在原文中的逐字定位，完整性缺失类标「全文未检出」。\n");
        CoverageView csvCoverage = run == null ? null : coverageOf(user, run);
        if (csvCoverage != null) {
            sb.append("# 模型调用计量：").append(csvCoverage.modelCalls() == null
                    ? "本轮为计量上线前轮次，未计量（不估算）"
                    : csvCoverage.modelCalls().summaryLine().replace("\n", " ")).append('\n');
        }
        if (csvCoverage != null && csvCoverage.externalDataWarnings() != null
                && !csvCoverage.externalDataWarnings().isEmpty()) {
            sb.append("# C类未判定-需外部数据预警 ").append(csvCoverage.externalDataWarnings().size())
                    .append(" 条（不算通过/命中，不升级结论）：\n");
            for (String warning : csvCoverage.externalDataWarnings()) {
                sb.append("# ").append(warning.replace("\n", " ")).append('\n');
            }
        }
        return sb.toString();
    }

    private static void metaRow(StringBuilder sb, String label, String value) {
        sb.append("<tr><td>").append(esc(label)).append("</td><td>")
                .append(esc(value == null || value.isBlank() ? "—" : value)).append("</td></tr>");
    }

    private static String joinSlash(String a, String b) {
        if (a == null || a.isBlank()) {
            return b;
        }
        return b == null || b.isBlank() ? a : a + " / " + b;
    }

    private static String mapSummary(Map<String, Integer> counts) {
        if (counts.isEmpty()) {
            return "—";
        }
        List<String> parts = new ArrayList<>();
        counts.forEach((k, v) -> parts.add(k + " " + v + " 条"));
        return String.join("，", parts);
    }

    private static String dispositionSummary(Map<String, Integer> byDisposition) {
        Map<String, Integer> labeled = new LinkedHashMap<>();
        for (String code : List.of("blocker", "must_fix", "fix_advice", "optimize")) {
            if (byDisposition.containsKey(code)) {
                labeled.put(dispositionLabel(code), byDisposition.get(code));
            }
        }
        byDisposition.forEach((k, v) -> labeled.putIfAbsent(String.valueOf(k), v));
        return mapSummary(labeled);
    }

    private static String outcomeSummary(Map<String, Integer> byOutcome) {
        if (byOutcome == null || byOutcome.isEmpty()) {
            return "—";
        }
        Map<String, Integer> labeled = new LinkedHashMap<>();
        byOutcome.forEach((k, v) -> labeled.put(switch (k == null ? "" : k) {
            case "hit" -> "命中";
            case "pass" -> "已查无命中";
            case "na" -> "不适用";
            case "unjudged" -> "未判定";
            case "skipped" -> "停用跳过";
            default -> String.valueOf(k);
        }, v));
        return mapSummary(labeled);
    }

    private static String judgeTypeSummary(Map<String, Integer> byJudgeType) {
        if (byJudgeType == null || byJudgeType.isEmpty()) {
            return "—";
        }
        Map<String, Integer> labeled = new LinkedHashMap<>();
        byJudgeType.forEach((k, v) -> labeled.put(judgeTypeLabel(k), v));
        return mapSummary(labeled);
    }

    private static String judgeTypeLabel(String judgeType) {
        return switch (judgeType == null ? "" : judgeType) {
            case "A" -> "A 类硬规则";
            case "B" -> "B 类语义识别";
            case "C" -> "C 类外部数据";
            default -> judgeType == null ? "—" : judgeType;
        };
    }

    private static String certaintyLabel(String certainty) {
        return switch (certainty == null ? "" : certainty) {
            case "hard" -> "确定";
            case "suspect" -> "疑似待确认";
            case "warning" -> "预警提示";
            default -> certainty == null ? "—" : certainty;
        };
    }

    private static String confirmLabel(String action) {
        return switch (action == null ? "" : action) {
            case "accept" -> "已采纳";
            case "reject" -> "已驳回";
            case "keep" -> "说明保留";
            default -> "待确认";
        };
    }

    private static String confirmBySuffix(Map<String, Object> f) {
        String by = IssuerSupport.str(f.get("confirm_by"));
        if (by == null || by.isBlank()) {
            return "";
        }
        String at = formatTime(f.get("confirm_at"));
        return esc("（" + by + (at.isBlank() ? "" : "，" + at) + "）");
    }

    private static String rectifyLabel(String status) {
        return switch (status == null ? "" : status) {
            case "pending" -> "待整改";
            case "partial" -> "部分整改";
            case "done" -> "已整改";
            case "kept" -> "说明保留（不整改）";
            default -> status == null ? "待整改" : status;
        };
    }

    private static String recheckLabel(String result) {
        return switch (result == null ? "" : result) {
            case "passed" -> "复审通过";
            case "still_hit" -> "复审仍命中";
            case "pending_manual" -> "疑似已整改，待人工确认";
            default -> "未复审";
        };
    }

    private static String formatTime(Object value) {
        java.time.Instant instant = IssuerSupport.toInstant(value);
        if (instant == null) {
            return "";
        }
        return java.time.LocalDateTime.ofInstant(instant, IssuerSupport.ZONE)
                .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
    }

    /** 登记导出：写 issuer_report_export（用途/格式/文件哈希），导出动作本身留痕。 */
    @Transactional
    public ExportView createExport(PilotUserPrincipal user, String reviewId, ExportRequest request) {
        IssuerSupport.requireWorkbench(user);
        reviewRow(user, reviewId);
        Map<String, Object> run = latestRun(user, reviewId);
        if ("pdf".equals(request.format())) {
            // 不拿 HTML 内容冒充 PDF 登记哈希：PDF 走 HTML 报告打印另存
            throw IssuerApiException.validation(
                    "PDF 文件导出未上线，请打开 HTML 报告打印另存 PDF，或导出 CSV 整改台账");
        }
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

    private void persistFacts(PilotUserPrincipal user, String runId, DocumentFacts facts,
            DocumentLocator locator) {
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
                      locator = VALUES(locator), evidence_quote = VALUES(evidence_quote)
                    """,
                    IssuerSupport.newId(), user.tenantId(), runId,
                    IssuerSupport.trunc(fact.fieldName(), 64),
                    IssuerSupport.trunc(fact.valueText(), 512), fact.valueNum(),
                    fact.valueDate() == null ? null : Timestamp.valueOf(fact.valueDate().atStartOfDay()),
                    IssuerSupport.trunc(fact.unit(), 32),
                    BigDecimal.valueOf(fact.confidence()),
                    IssuerSupport.trunc(fact.sourceKind(), 16),
                    IssuerSupport.trunc(locator.locateOrNull(fact.evidenceQuote()), 512),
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
            DocumentType documentType, DocumentLocator locator) {
        String riskLevel = normalizeRisk(IssuerSupport.str(rule.get("risk_level")));
        // 提示级封顶：2.10 会签改轨迹核对口径；非完整文件完整性命中降提示，
        // 不以规则库原致命/严重等级驱动总体结论（规则库等级本身不动）。
        boolean promptOnly = "2.10".equals(result.ruleId())
                || (documentType != DocumentType.TENDER && cp != null
                        && cp.executorType() == RuleCheckpoint.ExecutorType.COMPLETENESS);
        if (promptOnly) {
            riskLevel = "advice";
        }
        // 分级与置信挂钩（看板 #60）：B 类疑似等级按置信封顶，双模型
        // 复核不一致/未完成直接降提示级人工确认，治分级置信脱钩。
        double findingConfidence = parseConfidence(result.measuredValue());
        if (result.certainty() == CheckResult.Certainty.SUSPECT && findingConfidence >= 0) {
            String capped = capByConfidence(riskLevel, findingConfidence);
            if (result.message() != null && (result.message().contains("复核:disagree")
                    || result.message().contains("复核:review_failed"))) {
                capped = "advice";
            }
            riskLevel = capped;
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
        // 条款定位回填：完整性缺失类标全文未检出，其余按证据摘录在原文逐字定位
        String locatorText = locator.locate(result.evidenceQuote(),
                cp != null && cp.executorType() == RuleCheckpoint.ExecutorType.COMPLETENESS);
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
                BigDecimal.valueOf("hard".equals(certainty) ? 0.95
                        : findingConfidence >= 0 ? findingConfidence
                        : "warning".equals(certainty) ? 0.5 : 0.6),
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
                thresholdKind, IssuerSupport.trunc(locatorText, 512),
                IssuerSupport.trunc(result.evidenceQuote(), 2000),
                IssuerSupport.trunc(result.measuredValue(), 255),
                IssuerSupport.trunc(result.thresholdValue(), 255),
                fingerprint, prevFindingByFingerprint.get(fingerprint));
    }

    /** measuredValue 形如 confidence=0.42 时解析置信，否则 -1。 */
    static double parseConfidence(String measured) {
        if (measured == null || !measured.startsWith("confidence=")) return -1;
        try {
            return Double.parseDouble(measured.substring("confidence=".length()).trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** 置信封顶等级：<0.4 提示、<0.6 一般、<0.75 严重封顶、>=0.75 不封。 */
    static String capByConfidence(String riskLevel, double confidence) {
        int rank = switch (riskLevel) {
            case "fatal" -> 3;
            case "serious" -> 2;
            case "general" -> 1;
            default -> 0;
        };
        int cap = confidence < 0.4 ? 0 : confidence < 0.6 ? 1 : confidence < 0.75 ? 2 : 3;
        return switch (Math.min(rank, cap)) {
            case 3 -> "fatal";
            case 2 -> "serious";
            case 1 -> "general";
            default -> "advice";
        };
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

    /** 模型调用逐条落库（#76）：表不存在时 ensure 建表（只在当前库，部署为 inloe-test）。 */
    private void persistModelCalls(PilotUserPrincipal user, String reviewId, String runId,
            com.inloe.poc.issuer.semantic.ModelCallMeter meter) {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS issuer_model_call (
                  call_id VARCHAR(64) NOT NULL PRIMARY KEY,
                  tenant_id VARCHAR(64) NOT NULL,
                  review_id VARCHAR(64) NOT NULL,
                  run_id VARCHAR(64) NOT NULL,
                  seq INT NOT NULL,
                  kind VARCHAR(16) NOT NULL,
                  group_label VARCHAR(64) NULL,
                  rule_codes VARCHAR(512) NULL,
                  attempt INT NOT NULL,
                  success TINYINT NOT NULL,
                  duration_ms BIGINT NOT NULL,
                  prompt_tokens INT NULL,
                  completion_tokens INT NULL,
                  total_tokens INT NULL,
                  error VARCHAR(512) NULL,
                  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
                  KEY idx_model_call_run (tenant_id, run_id, seq)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """);
        for (com.inloe.poc.issuer.semantic.ModelCallMeter.Entry e : meter.entries()) {
            jdbc.update("""
                    INSERT INTO issuer_model_call
                      (call_id, tenant_id, review_id, run_id, seq, kind, group_label,
                       rule_codes, attempt, success, duration_ms, prompt_tokens,
                       completion_tokens, total_tokens, error)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    IssuerSupport.newId(), user.tenantId(), reviewId, runId, e.seq(),
                    e.kind(), e.groupLabel(), IssuerSupport.trunc(e.ruleCodes(), 512),
                    e.attempt(), e.success() ? 1 : 0, e.durationMs(),
                    e.promptTokens(), e.completionTokens(), e.totalTokens(),
                    IssuerSupport.trunc(e.error(), 512));
        }
    }

    private static IssuerDtos.ModelCallSummaryView toSummaryView(
            com.inloe.poc.issuer.semantic.ModelCallMeter meter) {
        com.inloe.poc.issuer.semantic.ModelCallMeter.Summary s = meter.summary();
        return new IssuerDtos.ModelCallSummaryView(s.totalCalls(), s.successCalls(),
                s.failedCalls(), s.retryCalls(), s.totalDurationMs(), s.promptTokens(),
                s.completionTokens(), s.totalTokens(), s.usageReported(), meter.summaryLine());
    }

    /** 旧轮次按落库记录现算汇总；无记录返回 null 明示未计量。 */
    private IssuerDtos.ModelCallSummaryView modelCallSummaryOf(
            PilotUserPrincipal user, String runId) {
        try {
            java.util.List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT * FROM issuer_model_call WHERE tenant_id = ? AND run_id = ? ORDER BY seq",
                    user.tenantId(), runId);
            if (rows.isEmpty()) {
                return null;
            }
            com.inloe.poc.issuer.semantic.ModelCallMeter meter =
                    new com.inloe.poc.issuer.semantic.ModelCallMeter();
            for (Map<String, Object> r : rows) {
                meter.record(IssuerSupport.str(r.get("kind")),
                        IssuerSupport.str(r.get("group_label")),
                        IssuerSupport.str(r.get("rule_codes")),
                        IssuerSupport.intVal(r.get("attempt"), 1),
                        IssuerSupport.boolVal(r.get("success")),
                        r.get("duration_ms") instanceof Number n ? n.longValue() : 0L,
                        new com.inloe.poc.issuer.semantic.SemanticModelClient.Completion("",
                                r.get("prompt_tokens") instanceof Number a ? a.intValue() : null,
                                r.get("completion_tokens") instanceof Number b ? b.intValue() : null,
                                r.get("total_tokens") instanceof Number c ? c.intValue() : null),
                        IssuerSupport.str(r.get("error")));
            }
            return toSummaryView(meter);
        } catch (Exception e) {
            return null;
        }
    }

    private CoverageView buildCoverage(PilotUserPrincipal user, String runId,
            List<Map<String, Object>> rules, List<String> notices) {
        return buildCoverage(user, runId, rules, notices, null);
    }

    private CoverageView buildCoverage(PilotUserPrincipal user, String runId,
            List<Map<String, Object>> rules, List<String> notices,
            com.inloe.poc.issuer.semantic.ModelCallMeter meter) {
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
        // C 类预警逐条清单：未判定单独列，不混入通过/命中，结论计算不读此清单（软闸门不误升级）
        List<String> externalDataWarnings = jdbc.queryForList("""
                SELECT rr.rule_id, r.name AS rule_name FROM issuer_rule_result rr
                JOIN issuer_rule r ON r.tenant_id = rr.tenant_id AND r.rule_id = rr.rule_id
                WHERE rr.tenant_id = ? AND rr.run_id = ? AND rr.outcome = 'unjudged'
                  AND r.judge_type = 'C'
                ORDER BY rr.rule_id
                """, user.tenantId(), runId).stream()
                .map(r -> ExternalDataWarnings.reason(IssuerSupport.str(r.get("rule_id")),
                        IssuerSupport.str(r.get("rule_name"))))
                .distinct().toList();
        return new CoverageView(rules.size(), enabled, rules.size() - enabled,
                byJudgeType, byOutcome, unjudgedReasons,
                notices == null ? List.of() : List.copyOf(notices),
                externalDataWarnings,
                meter == null ? modelCallSummaryOf(user, runId) : toSummaryView(meter));
    }

    private CoverageView coverageOf(PilotUserPrincipal user, Map<String, Object> run) {
        Object raw = run.get("coverage_json");
        if (raw != null) {
            try {
                CoverageView snapshot = mapper.readValue(raw.toString(), CoverageView.class);
                if (snapshot.externalDataWarnings() != null && snapshot.modelCalls() != null) {
                    return snapshot;
                }
                // #70 前旧快照无 C 类预警清单：按 rule_result 现算补齐，保留原 notices
                List<Map<String, Object>> rules = jdbc.queryForList(
                        "SELECT * FROM issuer_rule WHERE tenant_id = ?", user.tenantId());
                CoverageView recomputed = buildCoverage(user,
                        IssuerSupport.str(run.get("run_id")), rules, snapshot.notices());
                return new CoverageView(snapshot.totalRules(), snapshot.enabledRules(),
                        snapshot.disabledRules(), snapshot.byJudgeType(), snapshot.byOutcome(),
                        snapshot.unjudgedReasons(), snapshot.notices(),
                        snapshot.externalDataWarnings() != null
                                ? snapshot.externalDataWarnings()
                                : recomputed.externalDataWarnings(),
                        snapshot.modelCalls() != null ? snapshot.modelCalls()
                                : recomputed.modelCalls());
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

    // ------------------------------------------------------------------ 条款定位

    /**
     * 条款定位器（落库与报告生成共用）：按 evidenceQuote 在原文中逐字定位，
     * 输出「最近章节/条标题｜原文第 N 字·第 M 行」。
     *
     * <p>口径：证据先整段、再拆段（复合证据以 ； 拼接）、去标签前缀/引号/推断注记后
     * 逐个候选匹配；匹配走去空白归一（摘录的空白折叠与原文换行差异不影响定位），
     * 偏移回映射到原文字符位置。完整性缺失类（无原文证据）标「全文未检出」；
     * 证据为汇总/改写、原文逐字检不出的明示「原文未定位」，不编造章节。
     * 同一证据多处出现时取首处并注明处数。
     */
    static final class DocumentLocator {

        private static final java.util.regex.Pattern BRACKET_HEADING =
                java.util.regex.Pattern.compile("^【([^】]{1,20})】(.*)$");
        private static final java.util.regex.Pattern CHAPTER_HEADING = java.util.regex.Pattern.compile(
                "^第[一二三四五六七八九十百千0-9]+[章编部分]\\s*\\S.*$");
        private static final java.util.regex.Pattern SECTION_HEADING = java.util.regex.Pattern.compile(
                "^第[一二三四五六七八九十百千0-9]+节\\s*\\S.*$");
        private static final java.util.regex.Pattern ARTICLE_HEADING = java.util.regex.Pattern.compile(
                "^第[一二三四五六七八九十百千0-9]+条\\s*\\S.*$");
        private static final java.util.regex.Pattern APPENDIX_HEADING = java.util.regex.Pattern.compile(
                "^(附件|附表|附录)[一二三四五六七八九十0-9]*[：:、\\s].*$");
        private static final java.util.regex.Pattern CN_NUM_HEADING = java.util.regex.Pattern.compile(
                "^[一二三四五六七八九十]+[、.．]\\s*\\S.*$");
        private static final java.util.regex.Pattern PAREN_HEADING = java.util.regex.Pattern.compile(
                "^[（(][一二三四五六七八九十0-9]+[）)]\\s*\\S.*$");
        // 点分编号标题「2.1 资格要求」与单编号「1、投标人须知」两种
        private static final java.util.regex.Pattern NUMERIC_HEADING = java.util.regex.Pattern.compile(
                "^(\\d+(?:\\.\\d+)+)\\s+\\D.*$|^(\\d+)[、.．]\\s*\\D.*$");
        private static final java.util.regex.Pattern LABEL_PREFIX = java.util.regex.Pattern.compile(
                "^[^：:，。；;]{2,8}[：:](.+)$");
        private static final java.util.regex.Pattern TRAILING_NOTE = java.util.regex.Pattern.compile(
                "（[^）]*(推断|不一致|分部|合计|代截止|百分制)[^）]*）\\s*$");

        private record Heading(int offset, int level, String title) {
        }

        private final String text;
        private final String normalized;
        private final int[] normToOrig;
        private final List<Heading> headings;
        private final int[] lineStarts;

        private DocumentLocator(String text) {
            this.text = text;
            StringBuilder norm = new StringBuilder(text.length());
            List<Integer> mapping = new ArrayList<>(text.length());
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (!isSpace(c)) {
                    norm.append(c);
                    mapping.add(i);
                }
            }
            this.normalized = norm.toString();
            this.normToOrig = mapping.stream().mapToInt(Integer::intValue).toArray();
            List<Heading> found = new ArrayList<>();
            List<Integer> starts = new ArrayList<>();
            starts.add(0);
            int lineStart = 0;
            for (int i = 0; i <= text.length(); i++) {
                if (i == text.length() || text.charAt(i) == '\n') {
                    Heading heading = headingOf(text.substring(lineStart, i), lineStart);
                    if (heading != null) {
                        found.add(heading);
                    }
                    if (i < text.length()) {
                        starts.add(i + 1);
                        lineStart = i + 1;
                    }
                }
            }
            this.headings = found;
            this.lineStarts = starts.stream().mapToInt(Integer::intValue).toArray();
        }

        static DocumentLocator of(String text) {
            return new DocumentLocator(text == null ? "" : text);
        }

        /** 命中定位串；completenessMissing=true（完整性要素缺失）直接标全文未检出。 */
        String locate(String evidenceQuote, boolean completenessMissing) {
            String evidence = evidenceQuote == null ? "" : evidenceQuote.trim();
            if (completenessMissing || evidence.startsWith("全文检索未命中")) {
                return "全文未检出（完整性要素缺失，无原文证据）";
            }
            if (evidence.isBlank()) {
                return "全文未检出（无原文证据）";
            }
            if (text.isBlank()) {
                return "原文未定位（原文文本为空）";
            }
            for (String candidate : candidates(evidence)) {
                String norm = normalize(candidate);
                if (norm.length() < 4) {
                    continue;
                }
                int idx = normalized.indexOf(norm);
                if (idx >= 0) {
                    return format(normToOrig[idx], countOccurrences(norm));
                }
            }
            return "原文未定位（证据为汇总/改写摘录，未能在原文逐字检出）";
        }

        /** 事实落库用：定位不到返回 null，不写假定位。 */
        String locateOrNull(String evidenceQuote) {
            String located = locate(evidenceQuote, false);
            return located.startsWith("原文未定位") || located.startsWith("全文未检出")
                    ? null : located;
        }

        private String format(int offset, int occurrences) {
            Heading nearest = null;
            Heading chapter = null;
            for (Heading heading : headings) {
                if (heading.offset() > offset) {
                    break;
                }
                nearest = heading;
                if (heading.level() == 1) {
                    chapter = heading;
                }
            }
            StringBuilder sb = new StringBuilder();
            if (chapter != null && nearest != null && chapter != nearest) {
                sb.append(chapter.title()).append(" · ").append(nearest.title());
            } else if (nearest != null) {
                sb.append(nearest.title());
            } else {
                sb.append("（标题前正文）");
            }
            sb.append("｜原文第").append(offset + 1).append("字·第")
                    .append(lineNumber(offset)).append("行");
            if (occurrences > 1) {
                sb.append("（证据共").append(occurrences).append("处，取首处）");
            }
            return sb.toString();
        }

        private int lineNumber(int offset) {
            int lo = 0;
            int hi = lineStarts.length - 1;
            while (lo < hi) {
                int mid = (lo + hi + 1) / 2;
                if (lineStarts[mid] <= offset) {
                    lo = mid;
                } else {
                    hi = mid - 1;
                }
            }
            return lo + 1;
        }

        private int countOccurrences(String norm) {
            int count = 0;
            int from = 0;
            while (count < 99) {
                int idx = normalized.indexOf(norm, from);
                if (idx < 0) {
                    break;
                }
                count++;
                from = idx + 1;
            }
            return count;
        }

        /** 候选摘录：整段→拆段（长者优先）→分句→前缀截断，逐个尝试逐字匹配。 */
        private static List<String> candidates(String evidence) {
            java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
            addClean(out, evidence);
            List<String> segments = new ArrayList<>();
            for (String segment : evidence.split("[；;]")) {
                segments.add(segment);
            }
            segments.sort((a, b) -> Integer.compare(b.trim().length(), a.trim().length()));
            for (String segment : segments) {
                addClean(out, segment);
            }
            for (String segment : segments) {
                for (String clause : segment.split("[，。]")) {
                    if (clause.trim().length() >= 10) {
                        addClean(out, clause);
                    }
                }
                String trimmed = segment.trim();
                for (int len : new int[] {60, 40, 24}) {
                    if (trimmed.length() > len) {
                        addClean(out, trimmed.substring(0, len));
                    }
                }
            }
            return new ArrayList<>(out);
        }

        private static void addClean(java.util.LinkedHashSet<String> out, String raw) {
            if (raw == null) {
                return;
            }
            String s = raw.trim();
            // 抽取标签前缀【前附表】/【正文】等不是原文内容
            java.util.regex.Matcher bracket = BRACKET_HEADING.matcher(s);
            if (bracket.matches() && bracket.group(2).trim().length() >= 4) {
                s = bracket.group(2).trim();
            }
            s = TRAILING_NOTE.matcher(s).replaceFirst("").trim();
            s = stripQuotes(s);
            if (!s.isBlank()) {
                out.add(s);
            }
            // 「权重抽取：…」类汇总前缀：剥掉标签再试
            java.util.regex.Matcher label = LABEL_PREFIX.matcher(s);
            if (label.matches() && label.group(1).trim().length() >= 6) {
                out.add(stripQuotes(label.group(1).trim()));
            }
        }

        private static String stripQuotes(String s) {
            String[][] pairs = {{"「", "」"}, {"『", "』"}, {"“", "”"}, {"\"", "\""}, {"'", "'"}};
            for (String[] pair : pairs) {
                if (s.length() > 2 && s.startsWith(pair[0]) && s.endsWith(pair[1])) {
                    return s.substring(pair[0].length(), s.length() - pair[1].length()).trim();
                }
            }
            return s;
        }

        private static Heading headingOf(String rawLine, int offset) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.length() > 64) {
                return null;
            }
            java.util.regex.Matcher bracket = BRACKET_HEADING.matcher(line);
            if (bracket.matches() && bracket.group(2).trim().length() <= 24) {
                return new Heading(offset, 2, "【" + bracket.group(1).trim() + "】");
            }
            if (CHAPTER_HEADING.matcher(line).matches() && !line.contains("。") && !line.contains("；")) {
                return new Heading(offset, 1, title(line));
            }
            if (APPENDIX_HEADING.matcher(line).matches() && !line.contains("。")) {
                return new Heading(offset, 1, title(line));
            }
            if (SECTION_HEADING.matcher(line).matches() && !line.contains("。") && !line.contains("；")) {
                return new Heading(offset, 2, title(line));
            }
            if (ARTICLE_HEADING.matcher(line).matches()) {
                // 条标题行可能连带正文（第十二条 投标人应当…。），标题截到首句
                String head = line.split("[。；]")[0].trim();
                return new Heading(offset, 3, title(head.length() >= 4 ? head : line));
            }
            if (line.length() <= 48 && !line.contains("。") && !line.contains("；")
                    && !line.contains("，")) {
                if (CN_NUM_HEADING.matcher(line).matches()) {
                    return new Heading(offset, 2, title(line));
                }
                if (PAREN_HEADING.matcher(line).matches()) {
                    return new Heading(offset, 3, title(line));
                }
                java.util.regex.Matcher numeric = NUMERIC_HEADING.matcher(line);
                if (numeric.matches()) {
                    String number = numeric.group(1) != null ? numeric.group(1) : numeric.group(2);
                    int dots = (int) number.chars().filter(c -> c == '.').count();
                    return new Heading(offset, Math.min(2 + dots, 4), title(line));
                }
            }
            return null;
        }

        private static String title(String line) {
            String t = line.replaceAll("[：:\\s]+$", "").trim();
            return t.length() <= 48 ? t : t.substring(0, 48) + "…";
        }

        private static boolean isSpace(char c) {
            return Character.isWhitespace(c) || c == '\u3000' || c == '\u00A0';
        }

        private static String normalize(String s) {
            StringBuilder sb = new StringBuilder(s.length());
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (!isSpace(c)) {
                    sb.append(c);
                }
            }
            return sb.toString();
        }
    }

    /** 定位函数入口（harness 单元断言用）：构造文本验证章节定位。 */
    static String locateEvidence(String documentText, String evidenceQuote,
            boolean completenessMissing) {
        return DocumentLocator.of(documentText).locate(evidenceQuote, completenessMissing);
    }

    /** 报告生成处回填：已落库 locator 优先，空缺按证据现算（存量命中同样有定位）。 */
    private static String findingLocator(Map<String, Object> finding, DocumentLocator locator) {
        String stored = IssuerSupport.str(finding.get("locator"));
        if (stored != null && !stored.isBlank()) {
            return stored;
        }
        return locator.locate(IssuerSupport.str(finding.get("evidence_quote")),
                "completeness".equals(IssuerSupport.str(finding.get("method"))));
    }

    /** 本轮文件原文定位器（与 startRun 的 documentText 同口径拼接，偏移一致）。 */
    private DocumentLocator locatorForRun(PilotUserPrincipal user, Map<String, Object> run) {
        if (run == null || IssuerSupport.str(run.get("document_id")) == null) {
            return DocumentLocator.of("");
        }
        List<BidParsedBlock> docBlocks = loadBlocks(user, IssuerSupport.str(run.get("document_id")));
        return DocumentLocator.of(
                String.join("\n", docBlocks.stream().map(BidParsedBlock::text).toList()));
    }

    /** 规则版本标签：version_no（release_id）；查不到只报 release_id，不编版本号。 */
    private String releaseLabel(PilotUserPrincipal user, Map<String, Object> run,
            Map<String, Object> review) {
        String releaseId = run != null ? IssuerSupport.str(run.get("rule_release_id"))
                : IssuerSupport.str(review.get("locked_release_id"));
        if (releaseId == null || releaseId.isBlank()) {
            return "未绑定";
        }
        List<String> versions = jdbc.queryForList(
                "SELECT version_no FROM issuer_rule_release WHERE tenant_id = ? AND release_id = ?",
                String.class, user.tenantId(), releaseId);
        return versions.isEmpty() || versions.get(0) == null
                ? releaseId : versions.get(0) + "（" + releaseId + "）";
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
