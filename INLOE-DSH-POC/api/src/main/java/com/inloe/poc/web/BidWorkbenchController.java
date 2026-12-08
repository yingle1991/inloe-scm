package com.inloe.poc.web;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.bid.BidClauseService;
import com.inloe.poc.bid.BidConstants;
import com.inloe.poc.bid.BidDocumentRepository;
import com.inloe.poc.bid.BidDocumentView;
import com.inloe.poc.bid.BidExportService;
import com.inloe.poc.bid.BidParseService;
import com.inloe.poc.bid.BidProject;
import com.inloe.poc.bid.BidProjectRepository;
import com.inloe.poc.bid.BidProjectSummary;
import com.inloe.poc.bid.BidReviewService;
import com.inloe.poc.bid.BidUploadService;
import com.inloe.poc.persistence.TaskPersistence;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.ArrayList;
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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.util.UriUtils;

/**
 * 招采业务工作台：项目总览、文档登记/解析、条款归口、双维矩阵、五档结论复核与导出追溯。
 * 所有页面复用任务看板的服务端渲染外壳；写操作全部走表单 + CSRF，并写平台审计。
 */
@Controller
@RequestMapping("/workbench/bid")
public class BidWorkbenchController {

    private static final int LIST_LIMIT = 200;
    private static final int DOC_PREVIEW = 6;

    private final BidDocumentRepository documents;
    private final BidParseService parseService;
    private final BidUploadService uploads;
    private final BidClauseService clauses;
    private final BidReviewService reviews;
    private final BidExportService exports;
    private final BidProjectRepository projects;
    private final TaskPersistence persistence;
    private final com.inloe.poc.org.OrgScopeService orgScope;

    public BidWorkbenchController(BidDocumentRepository documents, BidParseService parseService,
            BidUploadService uploads, BidClauseService clauses, BidReviewService reviews,
            BidExportService exports, BidProjectRepository projects, TaskPersistence persistence,
            com.inloe.poc.org.OrgScopeService orgScope) {
        this.documents = documents;
        this.parseService = parseService;
        this.uploads = uploads;
        this.clauses = clauses;
        this.reviews = reviews;
        this.exports = exports;
        this.projects = projects;
        this.persistence = persistence;
        this.orgScope = orgScope;
    }

    @GetMapping
    public ResponseEntity<String> overview(
            @RequestParam(value = "projectId", required = false) String projectId,
            @AuthenticationPrincipal PilotUserPrincipal user, CsrfToken token, Model model) {
        String pid;
        try {
            pid = requireProject(user, projectId);
        } catch (AccessDeniedException e) {
            return forbidden(e, user, token);
        }
        long documentTotal = documents.count(user.tenantId(), pid);
        List<BidDocumentView> docs = documents.list(user.tenantId(), pid, null, null, DOC_PREVIEW);
        Map<String, Object> matrix = clauses.indexMatrix(user.tenantId(), pid, true);
        Map<String, Object> findingSummary = reviews.listFindings(
                user.tenantId(), pid, null, null, null, null, null, null, null, 1).get("summary") instanceof Map<?, ?> m
                        ? cast(m)
                        : Map.of();
        List<Map<String, Object>> allArtifacts = artifactList(user, pid, LIST_LIMIT);
        List<Map<String, Object>> artifacts = allArtifacts.subList(0, Math.min(5, allArtifacts.size()));
        String body = """
                <div class="page-head">
                  <div>
                    <h1>招采工作台</h1>
                    <p class="sub">项目：__PROJECT__。按“文件登记 → 解析 → 条款归口 → 主题索引 → 结论复核 → 导出”推进招采审查。</p>
                  </div>
                  <div class="right"><a class="btn" href="__SELF__">刷新</a>
                    <a class="btn secondary" href="__DOCS__">文档</a>
                    <a class="btn secondary" href="__EXPORT__">导出</a></div>
                </div>
                __BANNERS__
                __TABS__
                <div class="metric-grid">
                  <div class="metric"><div class="k">项目文件</div><div class="v">__DOC_COUNT__</div><div class="d">已登记 __DOC_TOTAL__ 份</div></div>
                  <div class="metric"><div class="k">归口条款</div><div class="v">__CLAUSE_COUNT__</div><div class="d">启用条款合计</div></div>
                  <div class="metric"><div class="k">待复核结论</div><div class="v">__PENDING__</div><div class="d">共 __FINDING_TOTAL__ 条结论</div></div>
                  <div class="metric"><div class="k">导出产物</div><div class="v">__ARTIFACT_COUNT__</div><div class="d">可下载清单与报告</div></div>
                </div>
                __PROJECT_SWITCH__
                <div class="grid">
                  <section class="card">
                    <div class="card-h"><h2>最近文件</h2><span class="hint">点击进入文档页完成解析与归口</span>
                      <div class="acts"><a class="btn secondary small" href="__DOCS__">全部</a></div></div>
                    <div class="table-wrap">
                      <table><thead><tr><th>文件</th><th>类型</th><th>解析</th></tr></thead>
                      <tbody>__DOC_ROWS__</tbody></table>
                    </div>
                  </section>
                  <section class="card">
                    <div class="card-h"><h2>归口分布</h2><span class="hint">仅启用条款</span>
                      <div class="acts"><a class="btn secondary small" href="__CLAUSES__">条款清单</a></div></div>
                    <div class="card-b">__CATEGORY_BARS__</div>
                  </section>
                </div>
                """;
        return WorkbenchController.html(WorkbenchController.page(
                WorkbenchController.shell(user, token, "bid", "招采工作台", body),
                WorkbenchController.values(
                        "__PROJECT__", WorkbenchController.esc(projectLabel(user, pid)),
                        "__SELF__", link("/workbench/bid", user, pid),
                        "__DOCS__", link("/workbench/bid/documents", user, pid),
                        "__EXPORT__", link("/workbench/bid/artifacts", user, pid),
                        "__CLAUSES__", link("/workbench/bid/clauses", user, pid),
                        "__BANNERS__", WorkbenchController.banners(model),
                        "__TABS__", tabs("overview", user, pid),
                        "__DOC_COUNT__", String.valueOf(documentTotal),
                        "__DOC_TOTAL__", String.valueOf(documentTotal),
                        "__CLAUSE_COUNT__", String.valueOf(num(matrix.get("grandTotal"))),
                        "__PENDING__", String.valueOf(num(findingSummary.get("pendingReview"))),
                        "__FINDING_TOTAL__", String.valueOf(num(findingSummary.get("total"))),
                        "__ARTIFACT_COUNT__", String.valueOf(allArtifacts.size()),
                        "__DOC_ROWS__", documentRows(docs, false, user, token, pid),
                        "__CATEGORY_BARS__", categoryBars(matrix),
                        "__PROJECT_SWITCH__", projectSwitcher(user, pid))));
    }

    @GetMapping("/documents")
    public ResponseEntity<String> documentsPage(
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam(value = "kind", required = false) String kind,
            @RequestParam(value = "subject", required = false) String subject,
            @AuthenticationPrincipal PilotUserPrincipal user, CsrfToken token, Model model) {
        String pid;
        try {
            pid = requireProject(user, projectId);
        } catch (AccessDeniedException e) {
            return forbidden(e, user, token);
        }
        String kindFilter = trim(kind);
        String subjectFilter = trim(subject);
        List<BidDocumentView> rows = documents.list(user.tenantId(), pid, kindFilter, subjectFilter, LIST_LIMIT);
        boolean canPrep = canPrep(user);
        String body = """
                <div class="page-head">
                  <div>
                    <h1>项目文件</h1>
                    <p class="sub">上传并解析招标/补遗/澄清/投标/报价文件；投标与报价文件必须填写投标人全称。</p>
                  </div>
                  <div class="right"><a class="btn" href="__SELF__">刷新</a></div>
                </div>
                __BANNERS__
                __TABS__
                __UPLOAD_CARD__
                <section class="card">
                  <div class="card-h"><h2>文件清单</h2><span class="hint">共 __TOTAL__ 份</span></div>
                  <div class="card-b">__FILTERS__</div>
                  <div class="table-wrap">
                    <table><thead><tr><th>文件</th><th>类型 / 投标人</th><th>状态</th><th>操作</th></tr></thead>
                    <tbody>__ROWS__</tbody></table>
                  </div>
                </section>
                """;
        return WorkbenchController.html(WorkbenchController.page(
                WorkbenchController.shell(user, token, "bid", "项目文件", body),
                WorkbenchController.values(
                        "__SELF__", link("/workbench/bid/documents", user, pid),
                        "__BANNERS__", WorkbenchController.banners(model),
                        "__TABS__", tabs("documents", user, pid),
                        "__UPLOAD_CARD__", canPrep ? uploadCard(pid, token) : "",
                        "__TOTAL__", String.valueOf(rows.size()),
                        "__FILTERS__", documentFilters(pid, kindFilter, subjectFilter),
                        "__ROWS__", documentRows(rows, canPrep, user, token, pid))));
    }

    @GetMapping("/clauses")
    public ResponseEntity<String> clausesPage(
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam(value = "documentId", required = false) String documentId,
            @RequestParam(value = "category", required = false) String category,
            @RequestParam(value = "theme", required = false) String theme,
            @RequestParam(value = "includeDisabled", required = false) String includeDisabled,
            @AuthenticationPrincipal PilotUserPrincipal user, CsrfToken token, Model model) {
        String pid;
        try {
            pid = requireProject(user, projectId);
        } catch (AccessDeniedException e) {
            return forbidden(e, user, token);
        }
        String docId = trim(documentId);
        String categoryFilter = trim(category);
        String themeFilter = trim(theme);
        boolean enabledOnly = includeDisabled == null;
        List<Map<String, Object>> rows = clauses.list(user.tenantId(), pid, categoryFilter, themeFilter,
                docId, enabledOnly, LIST_LIMIT, 0).get("clauses") instanceof List<?> list
                        ? castList(list)
                        : List.of();
        List<BidDocumentView> docs = documents.list(user.tenantId(), pid, null, null, LIST_LIMIT);
        boolean canEdit = canReview(user);
        String body = """
                <div class="page-head">
                  <div>
                    <h1>条款归口</h1>
                    <p class="sub">十类要求归口结果，人工确认后 method 标记为 manual，重跑归口不会覆盖人工选择。</p>
                  </div>
                  <div class="right"><a class="btn" href="__SELF__">刷新</a></div>
                </div>
                __BANNERS__
                __TABS__
                <section class="card">
                  <div class="card-h"><h2>条款清单</h2><span class="hint">最多展示 __LIMIT__ 条</span>
                    <div class="acts"><a class="btn secondary small" href="__MATRIX__">双维矩阵</a></div></div>
                  <div class="card-b">__FILTERS__</div>
                  <div class="table-wrap">
                    <table><thead><tr><th>条款</th><th>归口 / 主题</th><th>定位 / 方法</th>__ACTION_HEAD__</tr></thead>
                    <tbody>__ROWS__</tbody></table>
                  </div>
                </section>
                """;
        return WorkbenchController.html(WorkbenchController.page(
                WorkbenchController.shell(user, token, "bid", "条款归口", body),
                WorkbenchController.values(
                        "__SELF__", link("/workbench/bid/clauses", user, pid),
                        "__MATRIX__", link("/workbench/bid/matrix", user, pid),
                        "__BANNERS__", WorkbenchController.banners(model),
                        "__TABS__", tabs("clauses", user, pid),
                        "__LIMIT__", String.valueOf(LIST_LIMIT),
                        "__FILTERS__", clauseFilters(pid, docs, docId, categoryFilter, themeFilter, enabledOnly),
                        "__ACTION_HEAD__", canEdit ? "<th>人工调整</th>" : "",
                        "__ROWS__", clauseRows(rows, canEdit, token, pid))));
    }

    @GetMapping("/matrix")
    public ResponseEntity<String> matrixPage(
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam(value = "documentId", required = false) String documentId,
            @AuthenticationPrincipal PilotUserPrincipal user, CsrfToken token, Model model) {
        String pid;
        try {
            pid = requireProject(user, projectId);
        } catch (AccessDeniedException e) {
            return forbidden(e, user, token);
        }
        Map<String, Object> matrix = clauses.indexMatrix(user.tenantId(), pid, true);
        List<BidDocumentView> docs = documents.list(user.tenantId(), pid, null, null, LIST_LIMIT);
        boolean canPrep = canPrep(user);
        String body = """
                <div class="page-head">
                  <div>
                    <h1>双维索引矩阵</h1>
                    <p class="sub">内容主题 × 归口类别。仅统计启用条款；人工已确认主题的条款在重跑索引时保留。</p>
                  </div>
                  <div class="right"><a class="btn" href="__SELF__">刷新</a></div>
                </div>
                __BANNERS__
                __TABS__
                <div class="metric-grid">
                  <div class="metric"><div class="k">矩阵条款</div><div class="v">__TOTAL__</div><div class="d">主题行 × 类别列</div></div>
                </div>
                <section class="card">
                  <div class="card-h"><h2>主题分布</h2><span class="hint">行合计按主题，列按类别合计降序</span>
                    <div class="acts">__INDEX_FORM__</div></div>
                  <div class="table-wrap">__MATRIX__</div>
                </section>
                """;
        return WorkbenchController.html(WorkbenchController.page(
                WorkbenchController.shell(user, token, "bid", "双维索引矩阵", body),
                WorkbenchController.values(
                        "__SELF__", link("/workbench/bid/matrix", user, pid),
                        "__BANNERS__", WorkbenchController.banners(model),
                        "__TABS__", tabs("matrix", user, pid),
                        "__TOTAL__", String.valueOf(num(matrix.get("grandTotal"))),
                        "__INDEX_FORM__", canPrep ? indexForm(pid, docs, documentId, token) : "",
                        "__MATRIX__", matrixTable(matrix))));
    }

    @GetMapping("/findings")
    public ResponseEntity<String> findingsPage(
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam(value = "documentId", required = false) String documentId,
            @RequestParam(value = "verdict", required = false) String verdict,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "subject", required = false) String subject,
            @AuthenticationPrincipal PilotUserPrincipal user, CsrfToken token, Model model) {
        String pid;
        try {
            pid = requireProject(user, projectId);
        } catch (AccessDeniedException e) {
            return forbidden(e, user, token);
        }
        String docId = trim(documentId);
        String verdictFilter = trim(verdict);
        String statusFilter = trim(status);
        String subjectFilter = trim(subject);
        Map<String, Object> result = reviews.listFindings(user.tenantId(), pid, null, null,
                verdictFilter, null, statusFilter, subjectFilter, docId, LIST_LIMIT);
        List<Map<String, Object>> rows = result.get("findings") instanceof List<?> list ? castList(list) : List.of();
        Map<String, Object> summary = result.get("summary") instanceof Map<?, ?> m ? cast(m) : Map.of();
        List<BidDocumentView> docs = documents.list(user.tenantId(), pid, null, null, LIST_LIMIT);
        Map<String, Object> bidderInfo = reviews.bidderList(user.tenantId(), pid);
        List<Map<String, Object>> bidders = bidderInfo.get("bidders") instanceof List<?> list
                ? castList(list) : List.of();
        boolean canReview = canReview(user);
        boolean canCheck = canPrep(user);
        String body = """
                <div class="page-head">
                  <div>
                    <h1>五档结论复核</h1>
                    <p class="sub">逐条核对证据后确认、驳回或要求澄清；满足/不满足必须能回指条款或原文指纹。</p>
                  </div>
                  <div class="right"><a class="btn" href="__SELF__">刷新</a></div>
                </div>
                __BANNERS__
                __TABS__
                <section class="card">
                  <div class="card-h"><h2>运行对照评判</h2><span class="hint">招标启用条款 × 投标人成套文本层，结果落五档</span></div>
                  <div class="card-b">__CHECK_FORM__</div>
                </section>
                <div class="metric-grid">
                  <div class="metric"><div class="k">结论总数</div><div class="v">__TOTAL__</div><div class="d">不适用 __NA__ 条</div></div>
                  <div class="metric"><div class="k">待复核</div><div class="v">__PENDING__</div><div class="d">open 状态</div></div>
                  <div class="metric"><div class="k">已确认</div><div class="v">__CONFIRMED__</div><div class="d">人工确认</div></div>
                  <div class="metric"><div class="k">已驳回</div><div class="v">__REJECTED__</div><div class="d">人工驳回</div></div>
                </div>
                <section class="card">
                  <div class="card-h"><h2>结论清单</h2><span class="hint">按创建时间倒序</span></div>
                  <div class="card-b">__FILTERS__</div>
                  <div class="table-wrap">
                    <table><thead><tr><th>结论 / 证据</th><th>对象</th><th>状态</th>__ACTION_HEAD__</tr></thead>
                    <tbody>__ROWS__</tbody></table>
                  </div>
                </section>
                """;
        return WorkbenchController.html(WorkbenchController.page(
                WorkbenchController.shell(user, token, "bid", "五档结论复核", body),
                WorkbenchController.values(
                        "__SELF__", link("/workbench/bid/findings", user, pid),
                        "__BANNERS__", WorkbenchController.banners(model),
                        "__TABS__", tabs("findings", user, pid),
                        "__CHECK_FORM__", canCheck ? checkForm(pid, bidders, token) : "仅提交人与管理员可发起对照评判。",
                        "__TOTAL__", String.valueOf(num(summary.get("total"))),
                        "__NA__", String.valueOf(num(summary.get("excludedNotApplicable"))),
                        "__PENDING__", String.valueOf(num(summary.get("pendingReview"))),
                        "__CONFIRMED__", statusCount(summary, "confirmed"),
                        "__REJECTED__", statusCount(summary, "rejected"),
                        "__FILTERS__", findingFilters(pid, docs, docId, verdictFilter, statusFilter, subjectFilter),
                        "__ACTION_HEAD__", canReview ? "<th>复核</th>" : "",
                        "__ROWS__", findingRows(rows, canReview, token, pid, user))));
    }

    @GetMapping("/scoring")
    public ResponseEntity<String> scoringPage(
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam(value = "subject", required = false) String subject,
            @AuthenticationPrincipal PilotUserPrincipal user, CsrfToken token, Model model) {
        String pid;
        try {
            pid = requireProject(user, projectId);
        } catch (AccessDeniedException e) {
            return forbidden(e, user, token);
        }
        String selected = nullToEmpty(trim(subject));
        Map<String, Object> result = null;
        String computeError = null;
        if (!selected.isEmpty()) {
            try {
                result = reviews.scoreSheet(user.tenantId(), pid, selected, 1000);
            } catch (Exception e) {
                computeError = WorkbenchController.message(e);
            }
        }
        Map<String, Object> bidderInfo = reviews.bidderList(user.tenantId(), pid);
        List<Map<String, Object>> bidders = bidderInfo.get("bidders") instanceof List<?> list
                ? castList(list) : List.of();
        String body = """
                <div class="page-head">
                  <div>
                    <h1>评分测算</h1>
                    <p class="sub">评分项满分识别 + 投标证据定位 + 人工赋分提示；系统只做证据辅助，不自动给分。</p>
                  </div>
                  <div class="right"><a class="btn" href="__SELF__">刷新</a></div>
                </div>
                __BANNERS__
                __TABS__
                __FORM_CARD__
                __RESULT__
                """;
        return WorkbenchController.html(WorkbenchController.page(
                WorkbenchController.shell(user, token, "bid", "评分测算", body),
                WorkbenchController.values(
                        "__SELF__", link("/workbench/bid/scoring", user, pid),
                        "__BANNERS__", WorkbenchController.banners(model),
                        "__TABS__", tabs("scoring", user, pid),
                        "__FORM_CARD__", canPrep(user) ? """
                                <section class="card">
                                  <div class="card-h"><h2>生成评分测算</h2><span class="hint">按投标人成套文件对照启用评分项</span></div>
                                  <div class="card-b">__FORM__</div>
                                </section>
                                """.replace("__FORM__", scoreForm(pid, bidders, selected, token)) : "",
                        "__RESULT__", scoringResult(result, computeError))));
    }

    @PostMapping("/scoring/run")
    public String runScoreSheet(
            @RequestParam("subject") String subject,
            @RequestParam(value = "projectId", required = false) String projectId,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        String pid = fallbackProject(user, projectId);
        String clean = nullToEmpty(trim(subject));
        try {
            pid = requireProject(user, projectId);
            requirePrep(user);
            Map<String, Object> result = reviews.scoreSheet(user.tenantId(), pid, clean, 1000);
            Map<String, Object> summary = result.get("summary") instanceof Map<?, ?> m ? cast(m) : Map.of();
            audit(user, "BID_SCORE_SHEET", clean,
                    Map.of("projectId", pid,
                            "items", String.valueOf(summary.get("items")),
                            "totalMaxScore", String.valueOf(summary.get("totalMaxScore")),
                            "evidenceHits", String.valueOf(summary.get("evidenceHits"))));
            redirect.addFlashAttribute("notice", "评分测算已生成：「" + clean + "」评分项 "
                    + summary.get("items") + " 条，识别满分合计 " + summary.get("totalMaxScore")
                    + " 分；系统不自动赋分");
        } catch (Exception e) {
            redirect.addFlashAttribute("error", WorkbenchController.message(e));
        }
        String path = "/workbench/bid/scoring";
        if (!clean.isEmpty()) {
            path += "?subject=" + enc(clean);
        }
        return "redirect:" + redirectPath(path, user, pid);
    }

    @GetMapping("/artifacts")
    public ResponseEntity<String> artifactsPage(
            @RequestParam(value = "projectId", required = false) String projectId,
            @AuthenticationPrincipal PilotUserPrincipal user, CsrfToken token, Model model) {
        String pid;
        try {
            pid = requireProject(user, projectId);
        } catch (AccessDeniedException e) {
            return forbidden(e, user, token);
        }
        List<Map<String, Object>> rows = artifactList(user, pid, LIST_LIMIT);
        List<BidDocumentView> docs = documents.list(user.tenantId(), pid, null, null, LIST_LIMIT);
        boolean canExport = canReview(user);
        String body = """
                <div class="page-head">
                  <div>
                    <h1>导出与追溯</h1>
                    <p class="sub">导出分派清单（Excel）或解读报告（Word），产物带 SHA-256 指纹；导出动作写入平台审计。</p>
                  </div>
                  <div class="right"><a class="btn" href="__SELF__">刷新</a>
                    __AUDIT_LINK__</div>
                </div>
                __BANNERS__
                __TABS__
                <section class="card">
                  <div class="card-h"><h2>生成导出件</h2><span class="hint">需先完成条款归口</span></div>
                  <div class="card-b">__EXPORT_FORM__</div>
                </section>
                <section class="card">
                  <div class="card-h"><h2>已生成产物</h2><span class="hint">共 __TOTAL__ 个</span></div>
                  <div class="table-wrap">
                    <table><thead><tr><th>产物</th><th>类型</th><th>大小</th><th>SHA-256</th><th>生成时间</th><th>下载</th></tr></thead>
                    <tbody>__ROWS__</tbody></table>
                  </div>
                </section>
                """;
        return WorkbenchController.html(WorkbenchController.page(
                WorkbenchController.shell(user, token, "bid", "导出与追溯", body),
                WorkbenchController.values(
                        "__SELF__", link("/workbench/bid/artifacts", user, pid),
                        "__AUDIT_LINK__", "ADMIN".equals(user.role())
                                ? "<a class=\"btn secondary\" href=\"/workbench/audit\">审计日志</a>" : "",
                        "__BANNERS__", WorkbenchController.banners(model),
                        "__TABS__", tabs("artifacts", user, pid),
                        "__EXPORT_FORM__", canExport ? exportForm(pid, docs, token) : "当前角色无导出权限。",
                        "__TOTAL__", String.valueOf(rows.size()),
                        "__ROWS__", artifactRows(rows, user, pid))));
    }

    @PostMapping("/documents/upload")
    public String upload(
            @RequestParam("file") MultipartFile file,
            @RequestParam("kind") String kind,
            @RequestParam(value = "subject", required = false) String subject,
            @RequestParam(value = "version", required = false) String version,
            @RequestParam(value = "projectId", required = false) String projectId,
            @AuthenticationPrincipal PilotUserPrincipal user,
            RedirectAttributes redirect) {
        String pid = fallbackProject(user, projectId);
        try {
            pid = requireProject(user, projectId);
            requirePrep(user);
            byte[] bytes;
            try {
                bytes = file.getBytes();
            } catch (IOException e) {
                throw new IllegalStateException("读取上传文件失败：" + e.getMessage(), e);
            }
            Map<String, Object> result = uploads.upload(user.tenantId(), pid, user.userId(),
                    bytes, originalFilename(file), trim(kind), trim(subject), trim(version));
            audit(user, "BID_DOCUMENT_UPLOAD", String.valueOf(result.get("documentId")),
                    Map.of("projectId", pid, "kind", trim(kind), "subject", nullToEmpty(subject),
                            "filename", String.valueOf(result.get("filename"))));
            String notice = "已上传并解析：" + result.get("filename")
                    + "（" + result.get("blockCount") + " 个文本块）";
            if (result.get("parseError") != null) {
                notice = "已上传：" + result.get("filename") + "；解析失败：" + result.get("parseError");
            }
            redirect.addFlashAttribute("notice", notice);
        } catch (Exception e) {
            redirect.addFlashAttribute("error", WorkbenchController.message(e));
        }
        return "redirect:" + redirectPath("/workbench/bid/documents", user, pid);
    }

    @PostMapping("/documents/{documentId}/register")
    public String register(
            @PathVariable String documentId,
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam("kind") String kind,
            @RequestParam(value = "subject", required = false) String subject,
            @RequestParam(value = "version", required = false) String version,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        String pid = fallbackProject(user, projectId);
        try {
            pid = requireProject(user, projectId);
            requirePrep(user);
            parseService.register(user.tenantId(), pid, documentId, null, trim(kind), trim(subject), trim(version));
            audit(user, "BID_DOCUMENT_REGISTER", documentId,
                    Map.of("projectId", pid, "kind", trim(kind), "subject", nullToEmpty(subject),
                            "version", nullToEmpty(version)));
            redirect.addFlashAttribute("notice", "文件登记已更新");
        } catch (Exception e) {
            redirect.addFlashAttribute("error", WorkbenchController.message(e));
        }
        return "redirect:" + redirectPath("/workbench/bid/documents", user, pid);
    }

    @PostMapping("/documents/{documentId}/parse")
    public String parse(
            @PathVariable String documentId,
            @RequestParam(value = "projectId", required = false) String projectId,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        String pid = fallbackProject(user, projectId);
        try {
            pid = requireProject(user, projectId);
            requirePrep(user);
            Map<String, Object> result = parseService.parse(user.tenantId(), pid, documentId);
            audit(user, "BID_DOCUMENT_PARSE", documentId, Map.of("projectId", pid,
                    "blockCount", String.valueOf(result.get("blockCount")),
                    "pageCount", String.valueOf(result.get("pageCount"))));
            redirect.addFlashAttribute("notice", "解析完成："
                    + result.get("blockCount") + " 个文本块，"
                    + result.get("pageCount") + " 页");
        } catch (Exception e) {
            redirect.addFlashAttribute("error", WorkbenchController.message(e));
        }
        return "redirect:" + redirectPath("/workbench/bid/documents", user, pid);
    }

    @PostMapping("/documents/{documentId}/extract")
    public String extract(
            @PathVariable String documentId,
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam(value = "assist", required = false) String assist,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        String pid = fallbackProject(user, projectId);
        try {
            pid = requireProject(user, projectId);
            requirePrep(user);
            String mode = "auto".equalsIgnoreCase(trim(assist)) ? "auto" : "off";
            Map<String, Object> result = clauses.extract(user.tenantId(), pid, documentId, mode);
            audit(user, "BID_CLAUSE_EXTRACT", documentId, Map.of("projectId", pid, "assist", mode,
                    "clausesWritten", String.valueOf(result.get("clausesWritten")),
                    "clausesByRule", String.valueOf(result.get("clausesByRule")),
                    "clausesByLlm", String.valueOf(result.get("clausesByLlm"))));
            redirect.addFlashAttribute("notice", "归口完成：写入 " + result.get("clausesWritten")
                    + " 条，规则 " + result.get("clausesByRule") + " 条，模型 " + result.get("clausesByLlm") + " 条");
        } catch (Exception e) {
            redirect.addFlashAttribute("error", WorkbenchController.message(e));
        }
        return "redirect:" + redirectPath("/workbench/bid/clauses?documentId="
                + enc(documentId), user, pid);
    }

    @PostMapping("/clauses/{clauseId}/update")
    public String updateClause(
            @PathVariable String clauseId,
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam(value = "category", required = false) String category,
            @RequestParam(value = "theme", required = false) String theme,
            @RequestParam(value = "enabled", required = false) String enabled,
            @RequestParam(value = "note", required = false) String note,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        String pid = fallbackProject(user, projectId);
        try {
            pid = requireProject(user, projectId);
            requireReview(user);
            Boolean enabledValue = enabled == null ? null : "1".equals(enabled) || "true".equalsIgnoreCase(enabled);
            clauses.update(user.tenantId(), clauseId, trim(category), trim(theme), enabledValue, trim(note));
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("projectId", pid);
            detail.put("category", nullToEmpty(category));
            detail.put("theme", nullToEmpty(theme));
            detail.put("enabled", enabledValue == null ? "" : enabledValue.toString());
            detail.put("note", nullToEmpty(note));
            audit(user, "BID_CLAUSE_UPDATE", clauseId, detail);
            redirect.addFlashAttribute("notice", "条款已更新");
        } catch (Exception e) {
            redirect.addFlashAttribute("error", WorkbenchController.message(e));
        }
        return "redirect:" + redirectPath("/workbench/bid/clauses", user, pid);
    }

    @PostMapping("/index")
    public String index(
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam(value = "documentId", required = false) String documentId,
            @RequestParam(value = "includeDisabled", required = false) String includeDisabled,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        String pid = fallbackProject(user, projectId);
        try {
            pid = requireProject(user, projectId);
            requirePrep(user);
            String docId = trim(documentId);
            Map<String, Object> result = clauses.indexBuild(user.tenantId(), pid, docId,
                    includeDisabled != null, LIST_LIMIT);
            audit(user, "BID_INDEX_BUILD", docId == null ? pid : docId,
                    Map.of("projectId", pid, "clausesRead", String.valueOf(result.get("clausesRead")),
                            "clausesIndexed", String.valueOf(result.get("clausesIndexed")),
                            "manualKept", String.valueOf(result.get("manualKept"))));
            redirect.addFlashAttribute("notice", "索引完成：读取 " + result.get("clausesRead")
                    + " 条，回写 " + result.get("clausesIndexed") + " 条，保留人工主题 "
                    + result.get("manualKept") + " 条");
        } catch (Exception e) {
            redirect.addFlashAttribute("error", WorkbenchController.message(e));
        }
        return "redirect:" + redirectPath("/workbench/bid/matrix", user, pid);
    }

    @PostMapping("/findings/check")
    public String runCheck(
            @RequestParam("subject") String subject,
            @RequestParam(value = "category", required = false) String category,
            @RequestParam(value = "keepReviewed", required = false) String keepReviewed,
            @RequestParam(value = "projectId", required = false) String projectId,
            @AuthenticationPrincipal PilotUserPrincipal user,
            RedirectAttributes redirect) {
        String pid = fallbackProject(user, projectId);
        try {
            pid = requireProject(user, projectId);
            requirePrep(user);
            boolean keep = "1".equals(keepReviewed);
            Map<String, Object> result = reviews.responseCheck(user.tenantId(), pid, trim(subject),
                    trim(category), keep, 1000);
            audit(user, "BID_RESPONSE_CHECK", trim(subject),
                    Map.of("projectId", pid, "category", nullToEmpty(category),
                            "clausesChecked", String.valueOf(result.get("clausesChecked")),
                            "scored", String.valueOf(result.get("scored")),
                            "keepReviewed", String.valueOf(keep)));
            redirect.addFlashAttribute("notice", checkNotice(result));
        } catch (Exception e) {
            redirect.addFlashAttribute("error", WorkbenchController.message(e));
        }
        return "redirect:" + redirectPath("/workbench/bid/findings", user, pid);
    }

    private static String checkNotice(Map<String, Object> result) {
        StringBuilder sb = new StringBuilder("对照评判完成：条款 ").append(result.get("clausesChecked"))
                .append(" 条，已判 ").append(result.get("scored")).append(" 条（");
        if (result.get("byVerdict") instanceof List<?> list) {
            List<String> parts = new ArrayList<>();
            for (Object item : list) {
                if (item instanceof Map<?, ?> row) {
                    long count = num(row.get("count"));
                    if (count > 0) {
                        parts.add(row.get("label") + " " + count + " 条");
                    }
                }
            }
            sb.append(String.join(" / ", parts));
        }
        return sb.append("）").toString();
    }

    @PostMapping("/findings/{findingId}/review")
    public String reviewFinding(
            @PathVariable String findingId,
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam("status") String status,
            @RequestParam(value = "note", required = false) String note,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        String pid = fallbackProject(user, projectId);
        try {
            pid = requireProject(user, projectId);
            requireReview(user);
            reviews.reviewFinding(user.tenantId(), findingId, trim(status), user.userId(), trim(note));
            audit(user, "BID_FINDING_REVIEW", findingId,
                    Map.of("projectId", pid, "status", trim(status), "note", nullToEmpty(note)));
            redirect.addFlashAttribute("notice", "结论复核已记录：" + trim(status));
        } catch (Exception e) {
            redirect.addFlashAttribute("error", WorkbenchController.message(e));
        }
        return "redirect:" + redirectPath("/workbench/bid/findings", user, pid);
    }

    @PostMapping("/export")
    public String export(
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam("documentId") String documentId,
            @RequestParam("kind") String kind,
            @RequestParam(value = "includeDisabled", required = false) String includeDisabled,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        String pid = fallbackProject(user, projectId);
        try {
            pid = requireProject(user, projectId);
            requireReview(user);
            String docId = trim(documentId);
            boolean include = includeDisabled != null;
            Map<String, Object> result = "report".equals(trim(kind))
                    ? exports.exportReport(user.tenantId(), pid, docId, include, LIST_LIMIT, user.userId())
                    : exports.exportPlan(user.tenantId(), pid, docId, include, LIST_LIMIT, user.userId());
            audit(user, "report".equals(trim(kind)) ? "BID_EXPORT_REPORT" : "BID_EXPORT_PLAN",
                    String.valueOf(result.get("artifactId")),
                    Map.of("projectId", pid, "documentId", docId,
                            "sha256", String.valueOf(result.get("sha256")),
                            "sizeBytes", String.valueOf(result.get("sizeBytes"))));
            redirect.addFlashAttribute("notice", "导出完成：" + result.get("name"));
        } catch (Exception e) {
            redirect.addFlashAttribute("error", WorkbenchController.message(e));
        }
        return "redirect:" + redirectPath("/workbench/bid/artifacts", user, pid);
    }

    private String uploadCard(String pid, CsrfToken token) {
        long maxMb = Math.max(1, uploads.maxBytes() / (1024 * 1024));
        return """
                <section class="card">
                  <div class="card-h"><h2>上传项目文件</h2><span class="hint">PDF / Word(.docx) / Excel(.xlsx) / 文本，单文件 ≤ __MAX_MB__MB</span></div>
                  <div class="card-b">
                    <form method="post" action="__ACTION__" enctype="multipart/form-data">
                      __CSRF__ __PROJECT__
                      <div class="grid">
                        <div>
                          <label for="bidFile">选择文件</label>
                          <input id="bidFile" name="file" type="file"
                            accept=".pdf,.docx,.xlsx,.txt,.md" required>
                        </div>
                        <div>
                          <label for="bidKind">文件类型</label>
                          <select id="bidKind" name="kind">__KINDS__</select>
                        </div>
                        <div>
                          <label for="bidSubject">投标人全称</label>
                          <input id="bidSubject" name="subject" type="text"
                            placeholder="类型为投标文件/报价清单时必填">
                        </div>
                        <div>
                          <label for="bidVersion">版本（可选）</label>
                          <input id="bidVersion" name="version" type="text" placeholder="如 V1.0">
                        </div>
                      </div>
                      <div class="actions"><button class="btn primary" type="submit">上传并解析</button></div>
                      <p class="hint">上传后自动拆分为带章节/页码的文本块；旧版 .doc 请另存为 .docx，扫描件需先 OCR。</p>
                    </form>
                  </div>
                </section>
                """
                .replace("__ACTION__", "/workbench/bid/documents/upload")
                .replace("__CSRF__", csrf(token))
                .replace("__PROJECT__", hidden("projectId", pid))
                .replace("__KINDS__", options(BidConstants.DOC_KINDS, BidConstants.DOC_KIND_LABELS, null))
                .replace("__MAX_MB__", String.valueOf(maxMb));
    }

    private static String documentRows(List<BidDocumentView> rows, boolean actions,
            PilotUserPrincipal user, CsrfToken token, String pid) {
        if (rows.isEmpty()) {
            return "<tr><td colspan=\"" + (actions ? 4 : 3) + "\" class=\"empty\">暂无文件。可在上方上传，或从任务看板提交招标文件后在此登记。</td></tr>";
        }
        StringBuilder sb = new StringBuilder();
        for (BidDocumentView doc : rows) {
            sb.append("<tr><td><div><b>").append(WorkbenchController.esc(doc.filename())).append("</b></div>")
                    .append("<div class=\"muted\">").append(WorkbenchController.esc(shortId(doc.documentId())))
                    .append(" · ").append(doc.sizeBytes()).append(" B</div></td>")
                    .append("<td><span class=\"tag\">").append(WorkbenchController.esc(kindLabel(doc.kind())))
                    .append("</span>")
                    .append(doc.subject() == null ? "" : "<div class=\"muted\">"
                            + WorkbenchController.esc(doc.subject()) + "</div>")
                    .append("</td><td>").append(documentStatus(doc.status(), doc.parseStatus())).append("</td>");
            sb.append("<td>");
            if (actions) {
                sb.append(registerForm(doc, token, pid));
                sb.append("<div class=\"form-row\" style=\"margin-top:6px\">");
                sb.append(actionForm(pid, token, "/documents/" + enc(doc.documentId()) + "/parse", "解析",
                        "btn secondary small"));
                sb.append(extractForm(pid, token, doc.documentId()));
                sb.append("</div>");
            } else {
                sb.append("<span class=\"muted\">").append(WorkbenchController.esc(shortId(doc.documentId())))
                        .append("</span>");
            }
            sb.append("</td></tr>");
        }
        return sb.toString();
    }

    private static String registerForm(BidDocumentView doc, CsrfToken token, String pid) {
        StringBuilder sb = new StringBuilder("<form class=\"form-row\" method=\"post\" action=\"")
                .append(link("/workbench/bid/documents/" + enc(doc.documentId()) + "/register", null, null))
                .append("\">").append(csrf(token)).append(hidden("projectId", pid));
        sb.append("<select name=\"kind\" aria-label=\"文件类型\">")
                .append(options(BidConstants.DOC_KINDS, BidConstants.DOC_KIND_LABELS, doc.kind()))
                .append("</select>");
        sb.append("<input type=\"text\" name=\"subject\" placeholder=\"投标人全称（bid/boq 必填）\" value=\"")
                .append(WorkbenchController.esc(doc.subject())).append("\">");
        sb.append("<input type=\"text\" name=\"version\" placeholder=\"版本\" style=\"width:70px\" value=\"")
                .append(WorkbenchController.esc(doc.version())).append("\">");
        sb.append("<button class=\"btn secondary small\" type=\"submit\">登记</button></form>");
        return sb.toString();
    }

    private static String extractForm(String pid, CsrfToken token, String documentId) {
        return "<form class=\"form-row\" method=\"post\" action=\""
                + link("/workbench/bid/documents/" + enc(documentId) + "/extract", null, null) + "\">"
                + csrf(token) + hidden("projectId", pid)
                + "<select name=\"assist\" aria-label=\"模型消歧\"><option value=\"off\">纯规则</option>"
                + "<option value=\"auto\">规则+模型</option></select>"
                + "<button class=\"btn primary small\" type=\"submit\">归口</button></form>";
    }

    private static String documentFilters(String pid, String kind, String subject) {
        return "<form class=\"filters\" method=\"get\" action=\"/workbench/bid/documents\">"
                + hidden("projectId", pid)
                + "<div><label>文件类型</label><select name=\"kind\">"
                + "<option value=\"\">全部类型</option>"
                + options(BidConstants.DOC_KINDS, BidConstants.DOC_KIND_LABELS, kind)
                + "</select></div>"
                + "<div><label>投标人</label><input type=\"text\" name=\"subject\" value=\""
                + WorkbenchController.esc(subject) + "\" placeholder=\"投标人全称\"></div>"
                + "<div class=\"filter-actions\"><button class=\"btn primary\" type=\"submit\">筛选</button>"
                + "<a class=\"btn secondary\" href=\"" + link("/workbench/bid/documents", null, pid) + "\">重置</a></div>"
                + "</form>";
    }

    private static String documentStatus(String status, String parseStatus) {
        String ready = "READY".equals(status) ? "ok" : "FAILED".equals(status) ? "bad" : "warn";
        String parsed = "PARSED".equals(parseStatus) ? "ok"
                : "FAILED".equals(parseStatus) ? "bad"
                : "PARSING".equals(parseStatus) ? "run" : "muted";
        return "<span class=\"badge " + ready + "\">文件 " + WorkbenchController.esc(status) + "</span> "
                + "<span class=\"badge " + parsed + "\">解析 "
                + WorkbenchController.esc(parseStatus == null ? "未解析" : parseStatus) + "</span>";
    }

    private static String clauseFilters(String pid, List<BidDocumentView> docs, String documentId,
            String category, String theme, boolean enabledOnly) {
        return "<form class=\"filters\" method=\"get\" action=\"/workbench/bid/clauses\">"
                + hidden("projectId", pid)
                + "<div><label>文件</label><select name=\"documentId\"><option value=\"\">全部文件</option>"
                + documentOptions(docs, documentId) + "</select></div>"
                + "<div><label>归口类别</label><select name=\"category\"><option value=\"\">全部类别</option>"
                + optionsWithEmpty(BidConstants.CATEGORY_CODES, BidConstants.CATEGORY_LABELS, category)
                + "</select></div>"
                + "<div><label>内容主题</label><select name=\"theme\"><option value=\"\">全部主题</option>"
                + optionsWithEmpty(BidConstants.THEME_CODES, BidConstants.THEME_LABELS, theme)
                + "</select></div>"
                + "<div><label>低信号条目</label><label class=\"check\" style=\"margin-top:0\">"
                + "<input type=\"checkbox\" name=\"includeDisabled\" value=\"1\" "
                + (enabledOnly ? "" : "checked") + ">包含已停用</label></div>"
                + "<div class=\"filter-actions\"><button class=\"btn primary\" type=\"submit\">筛选</button>"
                + "<a class=\"btn secondary\" href=\"" + link("/workbench/bid/clauses", null, pid)
                + "\">重置</a></div></form>";
    }

    private static String clauseRows(List<Map<String, Object>> rows, boolean canEdit, CsrfToken token, String pid) {
        if (rows.isEmpty()) {
            return "<tr><td colspan=\"" + (canEdit ? 4 : 3) + "\" class=\"empty\">暂无条款。请先在项目文件页完成解析与归口。</td></tr>";
        }
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> row : rows) {
            String clauseId = str(row.get("clauseId"));
            String category = str(row.get("category"));
            String theme = str(row.get("theme"));
            sb.append("<tr><td style=\"white-space:normal;max-width:460px\"><div>")
                    .append("<span class=\"tag\">").append(WorkbenchController.esc(str(row.get("code"))))
                    .append("</span> <b>").append(WorkbenchController.esc(title(row))).append("</b></div>")
                    .append("<div class=\"evidence\">").append(WorkbenchController.esc(cut(str(row.get("body")), 180)))
                    .append("</div></td>")
                    .append("<td><span class=\"badge run\">").append(WorkbenchController.esc(categoryLabel(category)))
                    .append("</span>")
                    .append("<div class=\"muted\">").append(WorkbenchController.esc(themeLabel(theme)))
                    .append("</div>")
                    .append(Boolean.TRUE.equals(row.get("enabled")) ? ""
                            : "<span class=\"badge muted\">已停用</span>")
                    .append("</td><td><div class=\"muted\">")
                    .append(WorkbenchController.esc(str(row.get("locator"))))
                    .append("</div><span class=\"tag\">").append(WorkbenchController.esc(str(row.get("method"))))
                    .append("</span></td>");
            if (canEdit) {
                sb.append("<td>").append(clauseUpdateForm(clauseId, category, theme,
                        Boolean.TRUE.equals(row.get("enabled")), token, pid)).append("</td>");
            }
            sb.append("</tr>");
        }
        return sb.toString();
    }

    private static String clauseUpdateForm(String clauseId, String category, String theme,
            boolean enabled, CsrfToken token, String pid) {
        return "<form class=\"form-row\" method=\"post\" action=\"/workbench/bid/clauses/"
                + enc(clauseId) + "/update\">" + csrf(token) + hidden("projectId", pid)
                + "<select name=\"category\" aria-label=\"归口类别\">"
                + optionsWithEmpty(BidConstants.CATEGORY_CODES, BidConstants.CATEGORY_LABELS, category)
                + "</select><select name=\"theme\" aria-label=\"内容主题\">"
                + optionsWithEmpty(BidConstants.THEME_CODES, BidConstants.THEME_LABELS, theme)
                + "</select><label class=\"check\" style=\"margin-top:0\"><input type=\"checkbox\" name=\"enabled\" value=\"1\" "
                + (enabled ? "checked" : "") + ">启用</label>"
                + "<input type=\"text\" name=\"note\" placeholder=\"备注\" style=\"width:90px\">"
                + "<button class=\"btn primary small\" type=\"submit\">保存</button></form>";
    }

    private static String findingFilters(String pid, List<BidDocumentView> docs, String docId,
            String verdict, String status, String subject) {
        return "<form class=\"filters\" method=\"get\" action=\"/workbench/bid/findings\">"
                + hidden("projectId", pid)
                + "<div><label>文件</label><select name=\"documentId\"><option value=\"\">全部文件</option>"
                + documentOptions(docs, docId) + "</select></div>"
                + "<div><label>结论档位</label><select name=\"verdict\"><option value=\"\">全部档位</option>"
                + optionsWithEmpty(BidConstants.VERDICTS, BidConstants.VERDICT_LABELS, verdict)
                + "</select></div>"
                + "<div><label>复核状态</label><select name=\"status\"><option value=\"\">全部状态</option>"
                + statusOptions(status) + "</select></div>"
                + "<div><label>投标人</label><input type=\"text\" name=\"subject\" value=\""
                + WorkbenchController.esc(subject) + "\" placeholder=\"投标人全称\"></div>"
                + "<div class=\"filter-actions\"><button class=\"btn primary\" type=\"submit\">筛选</button>"
                + "<a class=\"btn secondary\" href=\"" + link("/workbench/bid/findings", null, pid)
                + "\">重置</a></div></form>";
    }

    private static String checkForm(String pid, List<Map<String, Object>> bidders, CsrfToken token) {
        if (bidders.isEmpty()) {
            return "<p class=\"hint\">还没有带投标人的投标文件：先在「项目文件」上传并选类型“投标文件/报价清单”、"
                    + "填写投标人全称（或对已有文件做登记），再回来运行评判。</p>";
        }
        StringBuilder subjects = new StringBuilder();
        for (Map<String, Object> bidder : bidders) {
            Object subject = bidder.get("subject");
            subjects.append("<option value=\"").append(WorkbenchController.esc(String.valueOf(subject)))
                    .append("\">").append(WorkbenchController.esc(String.valueOf(subject)))
                    .append("（").append(num(bidder.get("docCount"))).append(" 册）</option>");
        }
        return "<form class=\"filters\" method=\"post\" action=\"/workbench/bid/findings/check\">"
                + csrf(token) + hidden("projectId", pid)
                + "<div><label>投标人</label><select name=\"subject\">" + subjects + "</select></div>"
                + "<div><label>要求类别</label><select name=\"category\"><option value=\"\">全部类别</option>"
                + optionsWithEmpty(BidConstants.CATEGORY_CODES, BidConstants.CATEGORY_LABELS, null)
                + "</select></div>"
                + "<div><label>重跑口径</label><label class=\"check\" style=\"margin-top:0\">"
                + "<input type=\"checkbox\" name=\"keepReviewed\" value=\"1\" checked>保留人工复核过的结论</label></div>"
                + "<div class=\"filter-actions\"><button class=\"btn primary\" type=\"submit\">运行评判</button></div>"
                + "</form>"
                + "<p class=\"hint\">前提：招标文件已完成条款归口且条款处于启用状态。评判只读文本层，"
                + "查不到证据一律落「证据不足待确认」，不自动判满足。</p>";
    }

    private static String scoreForm(String pid, List<Map<String, Object>> bidders, String selected,
            CsrfToken token) {
        if (bidders.isEmpty()) {
            return "<p class=\"hint\">还没有带投标人的投标文件：先在「项目文件」上传并选类型“投标文件/报价清单”、"
                    + "填写投标人全称，解析完成后再生成评分测算。</p>";
        }
        StringBuilder subjects = new StringBuilder();
        for (Map<String, Object> bidder : bidders) {
            String subject = String.valueOf(bidder.get("subject"));
            subjects.append("<option value=\"").append(WorkbenchController.esc(subject)).append("\"")
                    .append(subject.equals(selected) ? " selected" : "").append(">")
                    .append(WorkbenchController.esc(subject))
                    .append("（").append(num(bidder.get("parsed"))).append(" 册已解析）</option>");
        }
        return "<form class=\"filters\" method=\"post\" action=\"/workbench/bid/scoring/run\">"
                + csrf(token) + hidden("projectId", pid)
                + "<div><label>投标人</label><select name=\"subject\">" + subjects + "</select></div>"
                + "<div class=\"filter-actions\"><button class=\"btn primary\" type=\"submit\">生成评分测算</button></div>"
                + "</form>"
                + "<p class=\"hint\">前提：评分办法条款已归到「评分项」并启用，投标文件已解析出文本块。"
                + "系统识别满分并定位证据，不代替评委赋分；排序／报价类需多家同场计算。</p>";
    }

    private static String scoringResult(Map<String, Object> result, String error) {
        StringBuilder sb = new StringBuilder();
        if (error != null && !error.isBlank()) {
            return "<section class=\"card\"><div class=\"card-b\">" + WorkbenchController.esc(error)
                    + "</div></section>";
        }
        if (result == null) {
            return "";
        }
        Map<String, Object> summary = result.get("summary") instanceof Map<?, ?> m ? cast(m) : Map.of();
        sb.append("<div class=\"metric-grid\">")
                .append(metric("评分项", str(summary.get("items")), "启用条款"))
                .append(metric("识别满分合计", str(summary.get("totalMaxScore")),
                        "分（" + str(summary.get("withMaxScore")) + "/" + str(summary.get("items"))
                                + " 条可识别分值）"))
                .append(metric("有响应线索", str(summary.get("evidenceHits")), "文本层见承诺／索引"))
                .append(metric("未见证据", str(summary.get("noEvidence")), "需人工核对附件"))
                .append("</div>");
        sb.append("<section class=\"card\"><div class=\"card-h\"><h2>评分测算表 · ")
                .append(WorkbenchController.esc(str(result.get("subject"))))
                .append("</h2><span class=\"hint\">")
                .append(WorkbenchController.esc(str(result.get("method"))))
                .append("</span></div><div class=\"table-wrap\"><table><thead><tr>")
                .append("<th>评分项</th><th>满分</th><th>证据档位</th><th>证据摘要</th><th>赋分提示</th>")
                .append("</tr></thead><tbody>");
        List<Map<String, Object>> items = result.get("items") instanceof List<?> list
                ? castList(list) : List.of();
        if (items.isEmpty()) {
            sb.append("<tr><td colspan=\"5\" class=\"empty\">没有可测算的评分项。</td></tr>");
        }
        for (Map<String, Object> item : items) {
            String verdict = str(item.get("verdict"));
            sb.append("<tr><td style=\"white-space:normal;max-width:320px\">");
            if (item.get("code") != null && !str(item.get("code")).isBlank()) {
                sb.append("<b>").append(WorkbenchController.esc(str(item.get("code")))).append("</b> ");
            }
            sb.append(WorkbenchController.esc(str(item.get("title"))))
                    .append("<div class=\"muted\">")
                    .append(WorkbenchController.esc(nullToEmpty(item.get("locator"))))
                    .append("</div></td><td><b>").append(scoreText(item.get("maxScore")))
                    .append("</b></td><td><span class=\"badge ").append(verdictClass(verdict)).append("\">")
                    .append(WorkbenchController.esc(str(item.get("verdictLabel"))))
                    .append("</span></td><td style=\"white-space:normal;max-width:460px\"><div class=\"evidence\">")
                    .append(WorkbenchController.esc(cut(str(item.get("evidence")), 260)))
                    .append("</div><div class=\"muted\">")
                    .append(WorkbenchController.esc(nullToEmpty(item.get("limitation"))))
                    .append("</div></td><td style=\"white-space:normal;max-width:300px\">")
                    .append(WorkbenchController.esc(str(item.get("suggestion"))))
                    .append("</td></tr>");
        }
        sb.append("</tbody></table></div><div class=\"card-b hint\">")
                .append(WorkbenchController.esc(str(result.get("hint"))))
                .append("</div></section>");
        return sb.toString();
    }

    private static String metric(String key, String value, String desc) {
        return "<div class=\"metric\"><div class=\"k\">" + WorkbenchController.esc(key)
                + "</div><div class=\"v\">" + WorkbenchController.esc(value)
                + "</div><div class=\"d\">" + WorkbenchController.esc(desc) + "</div></div>";
    }

    private static String scoreText(Object value) {
        if (!(value instanceof Number n)) {
            return "未识别";
        }
        double v = n.doubleValue();
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v);
    }

    private static String findingRows(List<Map<String, Object>> rows, boolean canReview,
            CsrfToken token, String pid, PilotUserPrincipal user) {
        if (rows.isEmpty()) {
            return "<tr><td colspan=\"" + (canReview ? 4 : 3) + "\" class=\"empty\">暂无结论。请先执行对照评判或人工登记结论。</td></tr>";
        }
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> row : rows) {
            String verdict = str(row.get("verdict"));
            sb.append("<tr><td style=\"white-space:normal;max-width:520px\"><div>")
                    .append("<span class=\"badge ").append(verdictClass(verdict)).append("\">")
                    .append(WorkbenchController.esc(str(row.get("verdictLabel")))).append("</span> ")
                    .append("<b>").append(WorkbenchController.esc(str(row.get("checkCode")))).append("</b>")
                    .append("</div><div class=\"evidence\">")
                    .append(WorkbenchController.esc(cut(str(row.get("evidence")), 240))).append("</div>")
                    .append("<div class=\"muted\">")
                    .append(WorkbenchController.esc(nullToEmpty(row.get("limitation"))))
                    .append("</div></td><td>")
                    .append("<div>投标人 ").append(WorkbenchController.esc(nullToEmpty(row.get("subject")))).append("</div>")
                    .append("<div class=\"muted\">").append(WorkbenchController.esc(nullToEmpty(row.get("clauseTitle"))))
                    .append("</div><div class=\"muted\">")
                    .append(WorkbenchController.esc(nullToEmpty(row.get("locator")))).append("</div>")
                    .append("<span class=\"tag\">").append(WorkbenchController.esc(str(row.get("level"))))
                    .append("</span></td><td>")
                    .append(findingStatus(str(row.get("status")))).append("</td>");
            if (canReview) {
                sb.append("<td>").append(reviewForm(str(row.get("findingId")), str(row.get("status")),
                        token, pid)).append("</td>");
            }
            sb.append("</tr>");
        }
        return sb.toString();
    }

    private static String reviewForm(String findingId, String status, CsrfToken token, String pid) {
        return "<form class=\"form-row\" method=\"post\" action=\"/workbench/bid/findings/"
                + enc(findingId) + "/review\">" + csrf(token) + hidden("projectId", pid)
                + "<select name=\"status\" aria-label=\"复核状态\">"
                + statusOptions(status) + "</select>"
                + "<input type=\"text\" name=\"note\" placeholder=\"复核意见\" style=\"width:110px\">"
                + "<button class=\"btn primary small\" type=\"submit\">记录</button></form>";
    }

    private static String findingStatus(String status) {
        String cls = switch (status == null ? "" : status) {
            case "confirmed" -> "ok";
            case "rejected" -> "bad";
            case "clarified" -> "warn";
            default -> "muted";
        };
        return "<span class=\"badge " + cls + "\">" + WorkbenchController.esc(statusLabel(status)) + "</span>";
    }

    private static String matrixTable(Map<String, Object> matrix) {
        List<Map<String, Object>> categories = matrix.get("categories") instanceof List<?> l
                ? castList(l) : List.of();
        List<Map<String, Object>> themes = matrix.get("themes") instanceof List<?> l
                ? castList(l) : List.of();
        if (categories.isEmpty() || themes.isEmpty()) {
            return "<div class=\"empty\">暂无可统计条款。请先执行条款归口与索引。</div>";
        }
        StringBuilder sb = new StringBuilder("<table class=\"matrix-table\"><thead><tr><th>内容主题</th>");
        for (Map<String, Object> category : categories) {
            sb.append("<th>").append(WorkbenchController.esc(str(category.get("label")))).append("</th>");
        }
        sb.append("<th>合计</th></tr></thead><tbody>");
        for (Map<String, Object> theme : themes) {
            sb.append("<tr><td><b>").append(WorkbenchController.esc(str(theme.get("label")))).append("</b></td>");
            Map<String, Object> cells = theme.get("cells") instanceof Map<?, ?> m ? cast(m) : Map.of();
            for (Map<String, Object> category : categories) {
                int n = num(cells.get(str(category.get("category"))));
                sb.append("<td class=\"n").append(n > 0 ? " nz" : "").append("\">").append(n).append("</td>");
            }
            sb.append("<td class=\"n\"><b>").append(num(theme.get("total"))).append("</b></td></tr>");
        }
        sb.append("<tr><td><b>合计</b></td>");
        for (Map<String, Object> category : categories) {
            sb.append("<td class=\"n\"><b>").append(num(category.get("total"))).append("</b></td>");
        }
        sb.append("<td class=\"n\"><b>").append(num(matrix.get("grandTotal"))).append("</b></td></tr>");
        sb.append("</tbody></table>");
        return sb.toString();
    }

    private static String indexForm(String pid, List<BidDocumentView> docs, String selected, CsrfToken token) {
        return "<form class=\"form-row\" method=\"post\" action=\"/workbench/bid/index\">"
                + csrf(token) + hidden("projectId", pid)
                + "<select name=\"documentId\" aria-label=\"索引文件\"><option value=\"\">全部文件</option>"
                + documentOptions(docs, selected) + "</select>"
                + "<label class=\"check\" style=\"margin-top:0\"><input type=\"checkbox\" name=\"includeDisabled\" value=\"1\">含停用条款</label>"
                + "<button class=\"btn primary small\" type=\"submit\">重建索引</button></form>";
    }

    private static String exportForm(String pid, List<BidDocumentView> docs, CsrfToken token) {
        return "<form class=\"form-row\" method=\"post\" action=\"/workbench/bid/export\">"
                + csrf(token) + hidden("projectId", pid)
                + "<label style=\"margin:0\">文件</label><select name=\"documentId\" required>"
                + documentOptions(docs, null) + "</select>"
                + "<label style=\"margin:0\">类型</label><select name=\"kind\">"
                + "<option value=\"plan\">分派清单 Excel</option><option value=\"report\">解读报告 Word</option>"
                + "</select><label class=\"check\" style=\"margin-top:0\"><input type=\"checkbox\" name=\"includeDisabled\" value=\"1\">含停用条款</label>"
                + "<button class=\"btn primary\" type=\"submit\">生成导出件</button></form>";
    }

    private static String artifactRows(List<Map<String, Object>> rows, PilotUserPrincipal user, String pid) {
        if (rows.isEmpty()) {
            return "<tr><td colspan=\"6\" class=\"empty\">暂无导出产物。</td></tr>";
        }
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> row : rows) {
            String artifactId = str(row.get("artifactId"));
            String download = "/api/bid/artifacts/" + enc(artifactId) + "?projectId=" + enc(pid);
            sb.append("<tr><td><b>").append(WorkbenchController.esc(str(row.get("name")))).append("</b></td>")
                    .append("<td><span class=\"tag\">").append(WorkbenchController.esc(kindLabel(str(row.get("kind")))))
                    .append("</span></td><td>").append(formatBytes(num(row.get("sizeBytes")))).append("</td>")
                    .append("<td><span class=\"tag\">").append(WorkbenchController.esc(shortHash(str(row.get("sha256")))))
                    .append("</span></td><td class=\"muted\">")
                    .append(WorkbenchController.esc(WorkbenchController.formatTimeSeconds(row.get("createdAt"))))
                    .append("</td><td><a class=\"btn secondary small\" href=\"").append(download)
                    .append("\">下载</a></td></tr>");
        }
        return sb.toString();
    }

    private List<Map<String, Object>> artifactList(PilotUserPrincipal user, String pid, int limit) {
        Object rows = exports.listArtifacts(user.tenantId(), pid, null, limit).get("artifacts");
        return rows instanceof List<?> list ? castList(list) : List.of();
    }

    private static String categoryBars(Map<String, Object> matrix) {
        List<Map<String, Object>> categories = matrix.get("categories") instanceof List<?> l
                ? castList(l) : List.of();
        int total = Math.max(1, num(matrix.get("grandTotal")));
        if (categories.isEmpty()) {
            return "<div class=\"empty\">暂无归口条款。</div>";
        }
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> category : categories) {
            int n = num(category.get("total"));
            int pct = Math.max(2, Math.round(n * 100f / total));
            sb.append("<div style=\"margin:0 0 10px\"><div style=\"display:flex;justify-content:space-between;font-size:12px\">")
                    .append("<span>").append(WorkbenchController.esc(str(category.get("label")))).append("</span>")
                    .append("<b>").append(n).append("</b></div>")
                    .append("<div class=\"coverage-bar\" style=\"margin:4px 0 0\"><span style=\"width:")
                    .append(pct).append("%\"></span></div></div>");
        }
        return sb.toString();
    }

    private static String tabs(String active, PilotUserPrincipal user, String pid) {
        return "<div class=\"tabs\">"
                + tab("overview", "/workbench/bid", "总览", active, user, pid)
                + tab("documents", "/workbench/bid/documents", "项目文件", active, user, pid)
                + tab("clauses", "/workbench/bid/clauses", "条款归口", active, user, pid)
                + tab("matrix", "/workbench/bid/matrix", "双维矩阵", active, user, pid)
                + tab("findings", "/workbench/bid/findings", "结论复核", active, user, pid)
                + tab("scoring", "/workbench/bid/scoring", "评分测算", active, user, pid)
                + tab("artifacts", "/workbench/bid/artifacts", "导出与追溯", active, user, pid)
                + "</div>";
    }

    private static String tab(String key, String path, String label, String active,
            PilotUserPrincipal user, String pid) {
        return "<a class=\"tab" + (key.equals(active) ? " on" : "") + "\" href=\""
                + link(path, user, pid) + "\">" + label + "</a>";
    }

    private static String link(String path, PilotUserPrincipal user, String pid) {
        if (user != null && "ADMIN".equals(user.role()) && pid != null && !pid.isBlank()) {
            return path + (path.contains("?") ? "&" : "?") + "projectId=" + enc(pid);
        }
        return path;
    }

    private static String redirectPath(String path, PilotUserPrincipal user, String pid) {
        return link(path, user, pid);
    }

    private static String documentOptions(List<BidDocumentView> docs, String selected) {
        StringBuilder sb = new StringBuilder();
        for (BidDocumentView doc : docs) {
            sb.append("<option value=\"").append(WorkbenchController.esc(doc.documentId())).append("\"")
                    .append(doc.documentId().equals(selected) ? " selected" : "").append(">")
                    .append(WorkbenchController.esc(doc.filename())).append(" · ")
                    .append(WorkbenchController.esc(kindLabel(doc.kind()))).append("</option>");
        }
        return sb.toString();
    }

    private static String options(List<String> codes, List<String> labels, String selected) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < codes.size(); i++) {
            String code = codes.get(i);
            String label = labels.get(i);
            sb.append("<option value=\"").append(WorkbenchController.esc(code)).append("\"")
                    .append(code.equals(selected) ? " selected" : "").append(">")
                    .append(WorkbenchController.esc(label)).append("</option>");
        }
        return sb.toString();
    }

    private static String optionsWithEmpty(List<String> codes, Map<String, String> labels, String selected) {
        List<String> labelList = new ArrayList<>(codes.size());
        for (String code : codes) {
            labelList.add(labels.getOrDefault(code, code));
        }
        return options(codes, labelList, selected);
    }

    private static String statusOptions(String selected) {
        List<String> labels = List.of("待复核", "已确认", "已驳回", "已澄清");
        return options(BidConstants.FINDING_STATUS, labels, selected);
    }

    private static String csrf(CsrfToken token) {
        return token == null ? "" : "<input type=\"hidden\" name=\"" + WorkbenchController.esc(token.getParameterName())
                + "\" value=\"" + WorkbenchController.esc(token.getToken()) + "\">";
    }

    private static String hidden(String name, String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        return "<input type=\"hidden\" name=\"" + WorkbenchController.esc(name) + "\" value=\""
                + WorkbenchController.esc(value) + "\">";
    }

    private static String actionForm(String pid, CsrfToken token, String action, String label, String css) {
        return "<form class=\"inline-form\" method=\"post\" action=\"/workbench/bid" + action + "\">"
                + csrf(token) + hidden("projectId", pid)
                + "<button class=\"" + css + "\" type=\"submit\">" + label + "</button></form>";
    }

    private static ResponseEntity<String> forbidden(AccessDeniedException e, PilotUserPrincipal user, CsrfToken token) {
        String reason = e.getMessage() == null || e.getMessage().isBlank() ? "无权访问" : e.getMessage();
        return WorkbenchController.html(
                WorkbenchController.errorPage("无权限", reason, user, token),
                HttpServletResponse.SC_FORBIDDEN);
    }

    private static String originalFilename(MultipartFile file) {
        String original = file.getOriginalFilename();
        return original == null || original.isBlank() ? "未命名文件" : original;
    }

    private String requireProject(PilotUserPrincipal user, String requested) {
        String pid = requested == null || requested.isBlank() ? user.projectId() : requested.trim();
        if (pid == null || pid.isBlank()) {
            java.util.Set<String> filter = orgScope.scopeFor(user).filter();
            pid = projects.listSummaries(user.tenantId(), filter, 1).stream()
                    .map(row -> row.project().projectId())
                    .findFirst()
                    .orElseThrow(() -> new AccessDeniedException("当前组织下没有可访问的项目"));
        }
        BidProject project = projects.find(user.tenantId(), pid)
                .orElseThrow(() -> new AccessDeniedException("项目不存在或无权访问"));
        if (!"ADMIN".equals(user.role()) && project.orgId() != null
                && !orgScope.canSeeData(user, project.orgId())) {
            throw new AccessDeniedException("无权访问其他组织的项目");
        }
        return pid;
    }

    private static String fallbackProject(PilotUserPrincipal user, String requested) {
        if (requested != null && !requested.isBlank()) {
            return requested.trim();
        }
        return user.projectId();
    }

    private static void requirePrep(PilotUserPrincipal user) {
        if (!"ADMIN".equals(user.role()) && !"SUBMITTER".equals(user.role())) {
            throw new AccessDeniedException("仅提交人与管理员可执行文件登记、解析与归口");
        }
    }

    private static boolean canPrep(PilotUserPrincipal user) {
        return "ADMIN".equals(user.role()) || "SUBMITTER".equals(user.role());
    }

    private static void requireReview(PilotUserPrincipal user) {
        if (!"ADMIN".equals(user.role()) && !"APPROVER".equals(user.role())) {
            throw new AccessDeniedException("仅审批人与管理员可复核结论、调整归口或导出");
        }
    }

    private static boolean canReview(PilotUserPrincipal user) {
        return "ADMIN".equals(user.role()) || "APPROVER".equals(user.role());
    }

    private void audit(PilotUserPrincipal user, String action, String object, Map<String, Object> detail) {
        persistence.recordAudit(user.tenantId(), user.userId(), "HUMAN", action, object, detail);
    }

    /** 只列出当前用户组织范围内可切换的项目。 */
    private String projectSwitcher(PilotUserPrincipal user, String current) {
        List<BidProjectSummary> rows = projects.listSummaries(
                user.tenantId(), orgScope.scopeFor(user).filter(), 50);
        if (rows.isEmpty()) {
            return "";
        }
        StringBuilder body = new StringBuilder();
        for (BidProjectSummary row : rows) {
            BidProject p = row.project();
            String mark = p.projectId().equals(current)
                    ? " <span class=\"tag\">当前</span>" : "";
            body.append("<tr><td><a href=\"/workbench/bid?projectId=").append(enc(p.projectId()))
                    .append("\">").append(WorkbenchController.esc(p.name())).append("</a>")
                    .append(mark)
                    .append(p.code() == null || p.code().isBlank() ? ""
                            : "<div class=\"hint\">" + WorkbenchController.esc(p.code()) + "</div>")
                    .append("</td><td>").append(WorkbenchController.esc(
                            BidConstants.PROJECT_STAGE_LABELS.getOrDefault(p.stage(), p.stage())))
                    .append("</td><td>").append(row.documentCount())
                    .append("</td><td>").append(row.clauseCount())
                    .append("</td><td>").append(row.findingCount())
                    .append("</td></tr>");
        }
        return "<section class=\"card\"><div class=\"card-h\"><h2>项目列表</h2>"
                + "<span class=\"hint\">按组织范围展示可访问项目</span></div>"
                + "<div class=\"table-wrap\"><table><thead><tr><th>项目</th><th>阶段</th>"
                + "<th>文件</th><th>条款</th><th>结论</th></tr></thead><tbody>"
                + body + "</tbody></table></div></section>";
    }

    private String projectLabel(PilotUserPrincipal user, String pid) {
        if (pid == null) {
            return "未绑定项目";
        }
        return projects.findName(user.tenantId(), pid)
                .map(name -> name + "（" + pid + "）")
                .orElse(pid);
    }

    private static String kindLabel(String kind) {
        int idx = BidConstants.DOC_KINDS.indexOf(kind);
        if (idx >= 0) {
            return BidConstants.DOC_KIND_LABELS.get(idx);
        }
        return switch (kind == null ? "" : kind) {
            case "plan" -> "分派清单";
            case "report" -> "解读报告";
            default -> kind == null ? "" : kind;
        };
    }

    private static String categoryLabel(String category) {
        return BidConstants.CATEGORY_LABELS.getOrDefault(category, category);
    }

    private static String themeLabel(String theme) {
        return theme == null || theme.isBlank() ? "未归类" : BidConstants.THEME_LABELS.getOrDefault(theme, theme);
    }

    private static String statusLabel(String status) {
        return switch (status == null ? "" : status) {
            case "open" -> "待复核";
            case "confirmed" -> "已确认";
            case "rejected" -> "已驳回";
            case "clarified" -> "已澄清";
            default -> status == null ? "" : status;
        };
    }

    private static String statusCount(Map<String, Object> summary, String status) {
        Object byStatus = summary.get("byStatus");
        if (byStatus instanceof List<?> list) {
            for (Map<String, Object> item : castList(list)) {
                if (status.equals(str(item.get("status")))) {
                    return String.valueOf(num(item.get("count")));
                }
            }
        }
        return "0";
    }

    private static String verdictClass(String verdict) {
        return switch (verdict == null ? "" : verdict) {
            case "supported" -> "ok";
            case "violated" -> "bad";
            case "suspect", "insufficient" -> "warn";
            default -> "muted";
        };
    }

    private static String title(Map<String, Object> row) {
        String title = str(row.get("title"));
        if (!title.isBlank()) {
            return title;
        }
        return cut(str(row.get("body")), 80);
    }

    private static String shortId(String id) {
        if (id == null) {
            return "";
        }
        return id.length() <= 12 ? id : id.substring(0, 8) + "…";
    }

    private static String shortHash(String hash) {
        if (hash == null || hash.isBlank()) {
            return "";
        }
        return hash.length() <= 16 ? hash : hash.substring(0, 12) + "…";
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

    private static String cut(String text, int max) {
        if (text == null) {
            return "";
        }
        if (text.codePointCount(0, text.length()) <= max) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, max)) + "…";
    }

    private static String enc(String value) {
        return value == null ? "" : UriUtils.encodePathSegment(value, java.nio.charset.StandardCharsets.UTF_8);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Map<?, ?> map) {
        return (Map<String, Object>) map;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> castList(List<?> list) {
        return (List<Map<String, Object>>) list;
    }
}
