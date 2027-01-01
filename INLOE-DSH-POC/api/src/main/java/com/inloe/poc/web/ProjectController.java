package com.inloe.poc.web;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.bid.BidBlockStore;
import com.inloe.poc.bid.BidConstants;
import com.inloe.poc.bid.BidDocumentRepository;
import com.inloe.poc.bid.BidDocumentView;
import com.inloe.poc.bid.BidProject;
import com.inloe.poc.bid.BidProjectRepository;
import com.inloe.poc.bid.BidProjectSummary;
import com.inloe.poc.bid.BidUploadService;
import com.inloe.poc.org.OrgScope;
import com.inloe.poc.org.OrgScopeService;
import com.inloe.poc.persistence.TaskPersistence;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

/** 招采项目列表、新建与项目文件：供任务提交端/审查向导选择项目与复用文件，按登录用户的组织范围裁剪。 */
@RestController
@RequestMapping("/api/projects")
public class ProjectController {

    private static final int MAX_LIMIT = 200;
    private static final int DOC_LIMIT = 100;

    private final BidProjectRepository projects;
    private final OrgScopeService orgScope;
    private final BidUploadService uploads;
    private final BidDocumentRepository documents;
    private final BidBlockStore blocks;
    private final TaskPersistence persistence;

    public ProjectController(BidProjectRepository projects, OrgScopeService orgScope,
            BidUploadService uploads, BidDocumentRepository documents, BidBlockStore blocks,
            TaskPersistence persistence) {
        this.projects = projects;
        this.orgScope = orgScope;
        this.uploads = uploads;
        this.documents = documents;
        this.blocks = blocks;
        this.persistence = persistence;
    }

    public record CreateProjectRequest(
            @NotBlank @Size(max = 255) String name,
            @Size(max = 64) String code,
            @Size(max = 255) String buyer,
            @Size(max = 32) String stage,
            @Size(max = 1000) String note,
            @Pattern(regexp = "TENDERER|BIDDER") String bidderRole) {
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleBadRequest(IllegalArgumentException e) {
        return error(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", e.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> handleValidation(MethodArgumentNotValidException e) {
        String message = e.getBindingResult().getFieldErrors().stream()
                .map(f -> f.getField() + " " + f.getDefaultMessage())
                .findFirst().orElse("参数校验失败");
        return error(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", message);
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, Object>> handleStatus(ResponseStatusException e) {
        String reason = e.getReason() == null ? "请求失败" : e.getReason();
        return ResponseEntity.status(e.getStatusCode())
                .body(errorBody("HTTP_" + e.getStatusCode().value(), reason));
    }

    private static ResponseEntity<Map<String, Object>> error(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).body(errorBody(code, message));
    }

    private static Map<String, Object> errorBody(String code, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code);
        body.put("message", message);
        return body;
    }

    @GetMapping
    public Map<String, Object> list(
            @RequestParam(value = "limit", required = false) Integer limit,
            @RequestParam(value = "keyword", required = false) String keyword,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        int size = limit == null ? 100 : Math.min(Math.max(limit, 1), MAX_LIMIT);
        String needle = keyword == null ? "" : keyword.trim();
        if (needle.length() > 64) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "关键词不能超过 64 个字符");
        }
        String lower = needle.toLowerCase(Locale.ROOT);
        OrgScope scope = orgScope.scopeFor(user);
        List<BidProjectSummary> rows = projects.listSummaries(user.tenantId(), scope.filter(), MAX_LIMIT);
        List<Map<String, Object>> items = new ArrayList<>();
        int matched = 0;
        for (BidProjectSummary row : rows) {
            Map<String, Object> view = row.toMap();
            if (!lower.isEmpty() && !matches(view, lower)) {
                continue;
            }
            matched++;
            if (items.size() < size) {
                items.add(view);
            }
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", items);
        body.put("total", matched);
        return body;
    }

    @PostMapping
    public Map<String, Object> create(@Valid @RequestBody CreateProjectRequest request,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        if (!"ADMIN".equals(user.role()) && !"SUBMITTER".equals(user.role())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅管理员与提交人可新建项目");
        }
        String stage = trim(request.stage());
        if (stage == null) {
            stage = BidConstants.PROJECT_STAGES.get(0);
        }
        if (!BidConstants.PROJECT_STAGES.contains(stage)) {
            throw new IllegalArgumentException("项目阶段须为：" + String.join("/", BidConstants.PROJECT_STAGES));
        }
        String bidderRole = trim(request.bidderRole());
        if (bidderRole == null) {
            bidderRole = "TENDERER";
        }
        if (!"TENDERER".equals(bidderRole) && !"BIDDER".equals(bidderRole)) {
            throw new IllegalArgumentException("项目角色须为 TENDERER 或 BIDDER");
        }
        String orgId = orgScope.primaryOrgId(user);
        BidProject created = projects.create(user.tenantId(), orgId, request.name().trim(),
                trim(request.code()), trim(request.buyer()), stage, trim(request.note()), bidderRole);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("name", created.name());
        detail.put("stage", created.stage());
        detail.put("bidderRole", created.bidderRole());
        if (created.code() != null) {
            detail.put("code", created.code());
        }
        if (orgId != null) {
            detail.put("orgId", orgId);
        }
        persistence.recordAudit(user.tenantId(), user.userId(), "HUMAN",
                "BID_PROJECT_CREATE", created.projectId(), detail);
        return created.toMap();
    }

    /** 项目文件列表（按创建时间倒序，附带文本块数量，供审查向导选择已解析版本）。 */
    @GetMapping("/{projectId}/documents")
    public Map<String, Object> listDocuments(@PathVariable("projectId") String projectId,
            @RequestParam(value = "kind", required = false) String kind,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireProject(user, projectId);
        List<BidDocumentView> rows = documents.list(user.tenantId(), projectId, trim(kind), null, DOC_LIMIT);
        List<Map<String, Object>> items = new ArrayList<>();
        for (BidDocumentView doc : rows) {
            Map<String, Object> view = new LinkedHashMap<>(doc.toMap());
            view.put("blockCount", blocks.countByDocument(user.tenantId(), projectId, doc.documentId()));
            items.add(view);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", items);
        body.put("total", items.size());
        return body;
    }

    /** 上传项目文件（沿用招标工作台同一上传解析通道：写对象存储 → 登记 bid_document → 解析 bid_block）。 */
    @PostMapping("/{projectId}/documents")
    public Map<String, Object> uploadDocument(@PathVariable("projectId") String projectId,
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "kind", required = false, defaultValue = "tender") String kind,
            @RequestParam(value = "subject", required = false) String subject,
            @RequestParam(value = "version", required = false) String version,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        requireProject(user, projectId);
        if (!"ADMIN".equals(user.role()) && !"SUBMITTER".equals(user.role())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅管理员与提交人可上传项目文件");
        }
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("文件内容为空，请重新上传");
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new IllegalArgumentException("读取上传文件失败：" + e.getMessage());
        }
        String rawName = file.getOriginalFilename();
        String filename = rawName == null || rawName.isBlank() ? "未命名文件" : rawName;
        String cleanKind = trim(kind);
        if (cleanKind == null) {
            cleanKind = "tender";
        }
        Map<String, Object> result = uploads.upload(user.tenantId(), projectId, user.userId(),
                bytes, filename, cleanKind, trim(subject), trim(version));
        String documentId = String.valueOf(result.get("documentId"));
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("projectId", projectId);
        detail.put("kind", cleanKind);
        detail.put("filename", String.valueOf(result.get("filename")));
        detail.put("subject", subject == null ? "" : subject);
        persistence.recordAudit(user.tenantId(), user.userId(), "HUMAN",
                "BID_DOCUMENT_UPLOAD", documentId, detail);
        Map<String, Object> body = new LinkedHashMap<>(result);
        documents.find(user.tenantId(), projectId, documentId).ifPresent(doc -> body.putAll(doc.toMap()));
        body.put("documentId", documentId);
        if (!body.containsKey("blockCount") || body.get("blockCount") == null) {
            body.put("blockCount", blocks.countByDocument(user.tenantId(), projectId, documentId));
        }
        return body;
    }

    private BidProject requireProject(PilotUserPrincipal user, String projectId) {
        BidProject project = projects.find(user.tenantId(), projectId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "项目不存在或无权访问"));
        if ("SUPPLIER".equals(user.role())) {
            String bound = user.projectId() == null ? "" : user.projectId().trim();
            if (!bound.equals(projectId)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "投标工作台账号只能访问绑定的投标项目");
            }
        }
        if (!"ADMIN".equals(user.role()) && project.orgId() != null
                && !orgScope.canSeeData(user, project.orgId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问其他组织的项目");
        }
        return project;
    }

    private static String trim(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static boolean matches(Map<String, Object> view, String lower) {
        for (String key : List.of("projectId", "name", "code", "buyer")) {
            Object value = view.get(key);
            if (value != null && String.valueOf(value).toLowerCase(Locale.ROOT).contains(lower)) {
                return true;
            }
        }
        return false;
    }
}
