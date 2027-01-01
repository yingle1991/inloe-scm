package com.inloe.poc.issuer;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.issuer.IssuerDtos.ApiError;
import com.inloe.poc.issuer.IssuerDtos.BatchConfirmRequest;
import com.inloe.poc.issuer.IssuerDtos.ConfirmRequest;
import com.inloe.poc.issuer.IssuerDtos.CorrectFactRequest;
import com.inloe.poc.issuer.IssuerDtos.CreateReleaseRequest;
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
import com.inloe.poc.issuer.IssuerDtos.RuleReleaseView;
import com.inloe.poc.issuer.IssuerDtos.RuleResultView;
import com.inloe.poc.issuer.IssuerDtos.RuleView;
import com.inloe.poc.issuer.IssuerDtos.RunView;
import com.inloe.poc.issuer.IssuerDtos.StartRunRequest;
import com.inloe.poc.issuer.IssuerDtos.SummaryView;
import com.inloe.poc.issuer.IssuerDtos.TodoView;
import com.inloe.poc.issuer.IssuerDtos.ToggleRuleRequest;
import com.inloe.poc.issuer.IssuerDtos.UpdateRuleRequest;
import com.inloe.poc.issuer.IssuerDtos.UpdateThresholdRequest;
import com.inloe.poc.issuer.IssuerDtos.VoidReviewRequest;
import jakarta.validation.Valid;
import java.util.List;
import java.nio.charset.StandardCharsets;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 招标侧采购文件发布前审查 API（契约 docs/issuer-api-contract.md，29 端点 W3 接通）。
 * 全部走现有鉴权（登录令牌/会话）+ 租户隔离；角色守卫在服务层：
 * 经办=SUBMITTER、审核人=APPROVER、合规审计=ANALYST 只读、管理员=ADMIN，供应商不进。
 */
@RestController
@RequestMapping("/api/issuer")
public class IssuerReviewController {

    private final IssuerReviewService reviews;
    private final IssuerRuleService rules;

    public IssuerReviewController(IssuerReviewService reviews, IssuerRuleService rules) {
        this.reviews = reviews;
        this.rules = rules;
    }

    @ExceptionHandler(IssuerApiException.class)
    public ResponseEntity<ApiError> handleApi(IssuerApiException e) {
        return ResponseEntity.status(e.status()).body(new ApiError(e.code(), e.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiError> handleValidation(MethodArgumentNotValidException e) {
        String message = e.getBindingResult().getFieldErrors().stream()
                .map(f -> f.getField() + " " + f.getDefaultMessage())
                .findFirst().orElse("参数校验失败");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ApiError("VALIDATION_ERROR", message));
    }

    // ------------------------------------------------------------------ 审查任务

    @PostMapping("/reviews")
    public ReviewView createReview(@Valid @RequestBody CreateReviewRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return reviews.createReview(user, request);
    }

    @GetMapping("/reviews")
    public Page<ReviewView> listReviews(
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "purchaseMethod", required = false) String purchaseMethod,
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "size", required = false) Integer size,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return reviews.listReviews(user, status, purchaseMethod, projectId, page, size);
    }

    @GetMapping("/reviews/{id}")
    public ReviewView getReview(@PathVariable("id") String id,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return reviews.getReview(user, id);
    }

    /** 上传新文件版本（multipart file）：直解析落 bid_block，版本链+1（兜底通道）。 */
    @PostMapping("/reviews/{id}/documents")
    public ReviewView uploadDocument(@PathVariable("id") String id,
            @RequestParam("file") MultipartFile file,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return reviews.uploadDocument(user, id, file);
    }

    /** 绑定项目已解析文件版本（复用 bid_block，不重复上传解析）：审查锁定该版本。 */
    @PostMapping("/reviews/{id}/documents/{documentId}")
    public ReviewView bindDocument(@PathVariable("id") String id,
            @PathVariable("documentId") String documentId,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return reviews.bindDocument(user, id, documentId);
    }

    /** 当前文件版本原件下载（对象存储直读）。 */
    @GetMapping("/reviews/{id}/documents/current/download")
    public ResponseEntity<byte[]> downloadDocument(@PathVariable("id") String id,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        byte[] content = reviews.downloadCurrentDocument(user, id);
        String filename = reviews.currentDocumentFilename(user, id);
        MediaType type;
        try {
            type = MediaType.parseMediaType(reviews.currentDocumentContentType(user, id));
        } catch (RuntimeException e) {
            type = MediaType.APPLICATION_OCTET_STREAM;
        }
        return ResponseEntity.ok()
                .contentType(type)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(filename == null ? "document" : filename, StandardCharsets.UTF_8)
                        .build().toString())
                .body(content);
    }

    /** 原件校验：对象实际 SHA-256 与登记哈希比对结果。 */
    @GetMapping("/reviews/{id}/documents/current/verify")
    public DocumentVerifyView verifyDocument(@PathVariable("id") String id,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return reviews.verifyCurrentDocument(user, id);
    }

    @PostMapping("/reviews/{id}/void")
    public ReviewView voidReview(@PathVariable("id") String id,
            @Valid @RequestBody VoidReviewRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return reviews.voidReview(user, id, request);
    }

    // ------------------------------------------------------------------ 审查执行

    /** 发起审查/复审：抽取→判定→落库同步完成；重复发起同版本返回 409。 */
    @PostMapping("/reviews/{id}/runs")
    public RunView startRun(@PathVariable("id") String id,
            @RequestBody(required = false) StartRunRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return reviews.startRun(user, id, request);
    }

    @GetMapping("/runs/{id}")
    public RunView getRun(@PathVariable("id") String id,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return reviews.getRun(user, id);
    }

    @GetMapping("/runs/{id}/rule-results")
    public List<RuleResultView> listRuleResults(@PathVariable("id") String id,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return reviews.listRuleResults(user, id);
    }

    @GetMapping("/runs/{id}/facts")
    public List<FactView> listFacts(@PathVariable("id") String id,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return reviews.listFacts(user, id);
    }

    @PutMapping("/runs/{id}/facts/{field}")
    public FactView correctFact(@PathVariable("id") String id,
            @PathVariable("field") String field,
            @Valid @RequestBody CorrectFactRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return reviews.correctFact(user, id, field, request);
    }

    // ------------------------------------------------------------------ 命中确认

    @GetMapping("/reviews/{id}/findings")
    public Page<FindingView> listFindings(@PathVariable("id") String id,
            @RequestParam(value = "disposition", required = false) String disposition,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "ruleId", required = false) String ruleId,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "size", required = false) Integer size,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return reviews.listFindings(user, id, disposition, status, ruleId, page, size);
    }

    /** 不能自批守卫 + 理由校验（驳回/说明保留必填）。 */
    @PostMapping("/findings/{id}/confirm")
    public FindingView confirm(@PathVariable("id") String id,
            @Valid @RequestBody ConfirmRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return reviews.confirm(user, id, request);
    }

    @PostMapping("/findings/batch-confirm")
    public List<FindingView> batchConfirm(@Valid @RequestBody BatchConfirmRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return reviews.batchConfirm(user, request);
    }

    @PostMapping("/findings/{id}/rectify")
    public FindingView rectify(@PathVariable("id") String id,
            @Valid @RequestBody RectifyRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return reviews.rectify(user, id, request);
    }

    @GetMapping("/findings/{id}/events")
    public List<FindingEventView> listEvents(@PathVariable("id") String id,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return reviews.listEvents(user, id);
    }

    // ------------------------------------------------------------------ 复审 diff

    @GetMapping("/reviews/{id}/diff")
    public DiffView diff(@PathVariable("id") String id,
            @RequestParam("fromRun") String fromRun,
            @RequestParam("toRun") String toRun,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return reviews.diff(user, id, fromRun, toRun);
    }

    // ------------------------------------------------------------------ 报告导出

    /** 可打印 HTML 报告（A4 白底+打印样式，新窗口打开后打印/另存 PDF）。 */
    @GetMapping(value = "/reviews/{id}/report", produces = "text/html;charset=UTF-8")
    public String reportHtml(@PathVariable("id") String id,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return reviews.reportHtml(user, id);
    }

    /** 整改闭环台账 CSV 下载（命中/确认人/整改状态/复审结果，UTF-8 BOM）。 */
    @GetMapping(value = "/reviews/{id}/report.csv", produces = "text/csv;charset=UTF-8")
    public ResponseEntity<byte[]> reportCsv(@PathVariable("id") String id,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        byte[] content = reviews.reportCsv(user, id).getBytes(StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename("issuer-review-" + id + "-ledger.csv", StandardCharsets.UTF_8)
                        .build().toString())
                .body(content);
    }

    @PostMapping("/reviews/{id}/exports")
    public ExportView createExport(@PathVariable("id") String id,
            @Valid @RequestBody ExportRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return reviews.createExport(user, id, request);
    }

    @GetMapping("/reviews/{id}/summary")
    public SummaryView summary(@PathVariable("id") String id,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return reviews.summary(user, id);
    }

    // ------------------------------------------------------------------ 规则库

    @GetMapping("/rules")
    public Page<RuleView> listRules(
            @RequestParam(value = "judgeType", required = false) String judgeType,
            @RequestParam(value = "riskLevel", required = false) String riskLevel,
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "size", required = false) Integer size,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return rules.listRules(user, judgeType, riskLevel, keyword, page, size);
    }

    @GetMapping("/rules/{id}")
    public RuleView getRule(@PathVariable("id") String id,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return rules.getRule(user, id);
    }

    @PutMapping("/rules/{id}")
    public RuleView updateRule(@PathVariable("id") String id,
            @Valid @RequestBody UpdateRuleRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return rules.updateRule(user, id, request);
    }

    @PostMapping("/rules/{id}/toggle")
    public RuleView toggleRule(@PathVariable("id") String id,
            @Valid @RequestBody ToggleRuleRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return rules.toggleRule(user, id, request);
    }

    @PutMapping("/checkpoints/{id}/threshold")
    public RuleView updateThreshold(@PathVariable("id") String id,
            @Valid @RequestBody UpdateThresholdRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return rules.updateThreshold(user, id, request);
    }

    /** 发布规则版本：冻结快照，旧版失效，旧报告引用旧版本。 */
    @PostMapping("/rule-releases")
    public RuleReleaseView createRelease(@Valid @RequestBody CreateReleaseRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return rules.createRelease(user, request);
    }

    @GetMapping("/rule-releases")
    public List<RuleReleaseView> listReleases(
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return rules.listReleases(user);
    }

    /** 回滚=以旧快照发新版，不抹历史。 */
    @PostMapping("/rule-releases/{id}/rollback")
    public RuleReleaseView rollbackRelease(@PathVariable("id") String id,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return rules.rollbackRelease(user, id);
    }

    // ------------------------------------------------------------------ 待办

    @GetMapping("/todos")
    public List<TodoView> todos(@AuthenticationPrincipal PilotUserPrincipal user) {
        return reviews.todos(user);
    }
}
