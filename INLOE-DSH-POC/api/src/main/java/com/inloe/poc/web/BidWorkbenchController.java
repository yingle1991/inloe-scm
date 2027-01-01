package com.inloe.poc.web;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.bid.BidClauseService;
import com.inloe.poc.bid.BidCollusionService;
import com.inloe.poc.bid.BidConstants;
import com.inloe.poc.bid.BidDocumentRepository;
import com.inloe.poc.bid.BidDocumentTaskRepository;
import com.inloe.poc.bid.BidDocumentView;
import com.inloe.poc.bid.BidExportService;
import com.inloe.poc.bid.BidParseService;
import com.inloe.poc.bid.BidPrecheckPolicy;
import com.inloe.poc.bid.BidPrecheckReport;
import com.inloe.poc.bid.BidPrecheckService;
import com.inloe.poc.bid.BidProject;
import com.inloe.poc.bid.BidProjectRepository;
import com.inloe.poc.bid.BidProjectSummary;
import com.inloe.poc.bid.BidReviewService;
import com.inloe.poc.bid.BidTenderCheckService;
import com.inloe.poc.bid.BidUploadService;
import com.inloe.poc.bid.flow.BidEvalFlow;
import com.inloe.poc.bid.flow.BidEvalFlowDefinition;
import com.inloe.poc.bid.flow.BidEvalFlowDtos.ConfirmRubricRequest;
import com.inloe.poc.bid.flow.BidEvalFlowDtos.CreateFlowRequest;
import com.inloe.poc.bid.flow.BidEvalFlowDtos.GateClauseInput;
import com.inloe.poc.bid.flow.BidEvalFlowDtos.RubricItemInput;
import com.inloe.poc.bid.flow.BidEvalFlowException;
import com.inloe.poc.bid.flow.BidEvalFlowService;
import com.inloe.poc.bid.writing.BidWritingDocx;
import com.inloe.poc.bid.writing.BidWritingReport;
import com.inloe.poc.bid.writing.BidWritingService;
import com.inloe.poc.persistence.TaskPersistence;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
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
 * 招标工作台 / 投标工作台：项目总览、文档登记/解析、条款归口、条款分布、事前审核与五档结论复核/导出追溯。
 * 所有页面复用任务看板的服务端渲染外壳；写操作全部走表单 + CSRF，并写平台审计。
 */
@Controller
@RequestMapping("/workbench/bid")
public class BidWorkbenchController {

    private static final int LIST_LIMIT = 200;
    private static final int DOC_PREVIEW = 6;

    private final BidDocumentRepository documents;
    private final BidDocumentTaskRepository documentTasks;
    private final BidParseService parseService;
    private final BidUploadService uploads;
    private final BidClauseService clauses;
    private final BidReviewService reviews;
    private final BidExportService exports;
    private final BidProjectRepository projects;
    private final TaskPersistence persistence;
    private final com.inloe.poc.org.OrgScopeService orgScope;
    private final BidEvalFlowService flows;
    private final BidPrecheckService precheck;
    private final BidWritingService writing;
    private final BidTenderCheckService tenderCheck;
    private final BidCollusionService collusion;

    public BidWorkbenchController(BidDocumentRepository documents, BidDocumentTaskRepository documentTasks,
            BidParseService parseService, BidUploadService uploads, BidClauseService clauses,
            BidReviewService reviews, BidExportService exports, BidProjectRepository projects,
            TaskPersistence persistence, com.inloe.poc.org.OrgScopeService orgScope,
            BidEvalFlowService flows, BidPrecheckService precheck, BidWritingService writing,
            BidTenderCheckService tenderCheck, BidCollusionService collusion) {
        this.documents = documents;
        this.documentTasks = documentTasks;
        this.parseService = parseService;
        this.uploads = uploads;
        this.clauses = clauses;
        this.reviews = reviews;
        this.exports = exports;
        this.projects = projects;
        this.persistence = persistence;
        this.orgScope = orgScope;
        this.flows = flows;
        this.precheck = precheck;
        this.writing = writing;
        this.tenderCheck = tenderCheck;
        this.collusion = collusion;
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
        clauses.syncAnalysis(user.tenantId(), pid);
        Map<String, Object> matrix = clauses.indexMatrix(user.tenantId(), pid, true);
        Map<String, Object> findingSummary = reviews.listFindings(
                user.tenantId(), pid, null, null, null, null, null, null, null, 1).get("summary") instanceof Map<?, ?> m
                        ? cast(m)
                        : Map.of();
        List<Map<String, Object>> allArtifacts = artifactList(user, pid, LIST_LIMIT);
        List<Map<String, Object>> artifacts = allArtifacts.subList(0, Math.min(5, allArtifacts.size()));
        if (!isSupplier(user)) {
            List<BidDocumentView> allDocs = documents.list(user.tenantId(), pid, null, null, LIST_LIMIT);
            if (allDocs == null) {
                allDocs = List.of();
            }
            Map<String, Object> tenderView = safeTenderCheckView(user.tenantId(), pid);
            Map<String, Object> collusionView = safeCollusionView(user.tenantId(), pid);
            List<Map<String, Object>> bidderRows = safeBidders(user.tenantId(), pid);
            List<Map<String, Object>> flowRows = safeFlowRows(user, pid);
            String stageBody = renderStageOverview(user, token, pid, docs, allDocs, documentTotal, matrix,
                    findingSummary, allArtifacts.size(), tenderView, collusionView, bidderRows, flowRows,
                    WorkbenchController.banners(model), projectSwitcher(user, pid, token));
            return WorkbenchController.html(WorkbenchController.page(
                    shell(user, token, workbenchTitle(user), stageBody, pid),
                    WorkbenchController.values()));
        }
        String body = """
                <div class="page-head">
                  <div>
                    <h1>__WORKBENCH_TITLE__</h1>
                    <p class="sub">__WORKBENCH_SUBTITLE__</p>
                  </div>
                  <div class="right"><a class="btn" href="__SELF__">刷新</a>
                    <a class="btn secondary" href="__DOCS__">文档</a>
                    <a class="btn secondary" href="__PRECHECK__">事前审核</a>
                    __WRITING_LINK__
                    __INNER_ACTIONS__</div>
                </div>
                __BANNERS__
                __TABS__
                <div class="metric-grid">
                  <div class="metric"><div class="k">项目文件</div><div class="v">__DOC_COUNT__</div><div class="d">已登记 __DOC_TOTAL__ 份</div></div>
                  <div class="metric"><div class="k">归口条款</div><div class="v">__CLAUSE_COUNT__</div><div class="d">启用条款合计</div></div>
                  <div class="metric"><div class="k">待复核结论</div><div class="v accent">__PENDING__</div><div class="d">共 __FINDING_TOTAL__ 条结论</div></div>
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
                shell(user, token, workbenchTitle(user), body, pid),
                WorkbenchController.values(
                        "__WORKBENCH_TITLE__", workbenchTitle(user),
                        "__WORKBENCH_SUBTITLE__", "项目：" + WorkbenchController.esc(projectLabel(user, pid)) + "。"
                                + (isSupplier(user)
                                ? "按“文件登记 → 解析 → 条款归口 → 条款分布 → 事前审核”准备投标文件并完成自查。"
                                : "按“文件登记 → 解析 → 条款归口 → 条款分布 → 事前审核 / 结论复核 → 导出”推进招标审查。"),
                        "__SELF__", link("/workbench/bid", user, pid),
                        "__DOCS__", link("/workbench/bid/documents", user, pid),
                        "__PRECHECK__", link("/workbench/bid/precheck", user, pid),
                        "__WRITING_LINK__", canAccessWriting(user)
                                ? "<a class=\"btn secondary\" href=\""
                                        + esc(link("/workbench/bid/writing", user, pid)) + "\">标书撰写</a>"
                                : "",
                        "__INNER_ACTIONS__", isSupplier(user) ? ""
                                : "<a class=\"btn secondary\" href=\"" + esc(link("/workbench/bid/workflow", user, pid))
                                + "\">评标流程</a> <a class=\"btn secondary\" href=\""
                                + esc(link("/workbench/bid/artifacts", user, pid)) + "\">导出</a>",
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
                        "__PROJECT_SWITCH__", projectSwitcher(user, pid, token))));
    }

    @GetMapping("/stage/tender")
    public ResponseEntity<String> stageTenderPage(
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam(value = "documentId", required = false) String documentId,
            @AuthenticationPrincipal PilotUserPrincipal user, CsrfToken token, Model model) {
        String pid;
        try {
            pid = requireProject(user, projectId);
            requireInternal(user);
        } catch (AccessDeniedException e) {
            return forbidden(e, user, token);
        }
        clauses.syncAnalysis(user.tenantId(), pid);
        Map<String, Object> matrix = clauses.indexMatrix(user.tenantId(), pid, true);
        Map<String, Object> findingSummary = safeFindingSummary(user.tenantId(), pid);
        List<BidDocumentView> docs = documents.list(user.tenantId(), pid, null, null, LIST_LIMIT);
        if (docs == null) {
            docs = List.of();
        }
        long tenderCount = 0;
        long parsedTender = 0;
        for (BidDocumentView doc : docs) {
            if ("tender".equals(doc.kind())) {
                tenderCount++;
                if ("PARSED".equalsIgnoreCase(doc.parseStatus())) {
                    parsedTender++;
                }
            }
        }
        Map<String, Object> view;
        try {
            view = tenderCheck.view(user.tenantId(), pid, documentId);
            if (view == null) {
                view = Map.of();
            }
        } catch (RuntimeException e) {
            return WorkbenchController.html(WorkbenchController.errorPage(
                    "招标文件审查", WorkbenchController.message(e), user, token),
                    HttpServletResponse.SC_BAD_REQUEST);
        }
        Map<String, Object> checklist = view.get("checklist") instanceof Map<?, ?> cm ? map(cm) : null;
        Map<String, Object> doc = view.get("selectedDocument") instanceof Map<?, ?> dm ? map(dm) : null;
        String selectedDocId = doc == null ? "" : str(doc.get("documentId"));
        String state = str(view.get("state"));
        boolean running = "RUNNING".equals(state);
        boolean canRunCheck = canPrep(user);
        String checklistHint = checklist == null ? "未启用标注清单"
                : "清单：" + str(checklist.get("profileName")) + " · v" + str(checklist.get("version"))
                + " · 共 " + str(checklist.get("itemCount")) + " 条 · "
                + str(checklist.get("matchedByLabel"));
        String body = """
                <div class="page-head">
                  <div>
                    <h1>阶段一 · 招标文件审查</h1>
                    <p class="sub">先审查项目招标文件：发布前按企业标注清单做 AI 合规审查，自动识别招标类型等关键信息并只核验相关清单项；同时独立校验分值合计、前后表述一致性等一般逻辑，并完成文件解析与条款归口，为后续投标响应核验和评标准备底账。</p>
                  </div>
                  <div class="right"><a class="btn" href="__SELF__">刷新</a>
                    <a class="btn secondary" href="__DETAIL__">发布前检查详情</a></div>
                </div>
                __BANNERS__
                __TABS__
                __RAIL__
                <div class="metric-grid">
                  <div class="metric"><div class="k">招标文件</div><div class="v">__TENDER_COUNT__</div><div class="d">已解析 __PARSED_COUNT__ 份</div></div>
                  <div class="metric"><div class="k">归口条款</div><div class="v">__CLAUSE_COUNT__</div><div class="d">启用条款合计</div></div>
                  <div class="metric"><div class="k">待复核结论</div><div class="v">__PENDING__</div><div class="d">共 __FINDING_TOTAL__ 条结论</div></div>
                  <div class="metric"><div class="k">AI 审查状态</div><div class="v">__AI_STATE__</div><div class="d">合规审查 + 一般逻辑校验</div></div>
                </div>
                <section class="card">
                  <div class="card-h"><h2>审查对象与 AI 合规审查</h2><span class="hint">__CHECKLIST_HINT__</span></div>
                  <div class="card-b">
                    __DOC_SELECT__
                    __RUN_FORM__
                  </div>
                </section>
                __STATUS__
                __REPORT__
                <section class="card">
                  <div class="card-h"><h2>阶段一关联入口</h2><span class="hint">文件与条款底账支撑后续阶段</span></div>
                  <div class="card-b"><div class="stage-links" style="border-top:0;padding-top:0">
                    <a href="__DOCS__">项目文件 ›</a>
                    <a href="__CLAUSES__">条款归口 ›</a>
                    <a href="__MATRIX__">条款分布 ›</a>
                    <a href="__STAGE2__">下一阶段：投标响应与围串标 ›</a>
                  </div></div>
                </section>
                """;
        return WorkbenchController.html(WorkbenchController.page(
                shell(user, token, "阶段一 · 招标文件审查", body, pid),
                WorkbenchController.values(
                        "__HEAD__", running ? "<meta http-equiv=\"refresh\" content=\"5\">" : "",
                        "__SELF__", link("/workbench/bid/stage/tender"
                                + (selectedDocId.isEmpty() ? "" : "?documentId=" + enc(selectedDocId)), user, pid),
                        "__DETAIL__", link("/workbench/bid/tender-check"
                                + (selectedDocId.isEmpty() ? "" : "?documentId=" + enc(selectedDocId)), user, pid),
                        "__BANNERS__", WorkbenchController.banners(model),
                        "__TABS__", tabs("stage-tender", user, pid),
                        "__RAIL__", stageRail(1, user, pid),
                        "__TENDER_COUNT__", String.valueOf(tenderCount),
                        "__PARSED_COUNT__", String.valueOf(parsedTender),
                        "__CLAUSE_COUNT__", String.valueOf(num(matrix.get("grandTotal"))),
                        "__PENDING__", String.valueOf(num(findingSummary.get("pendingReview"))),
                        "__FINDING_TOTAL__", String.valueOf(num(findingSummary.get("total"))),
                        "__AI_STATE__", esc(str(view.get("stateLabel")).isBlank() ? "待检查" : str(view.get("stateLabel"))),
                        "__CHECKLIST_HINT__", esc(checklistHint),
                        "__DOC_SELECT__", tenderCheckDocForm(pid, mapList(view.get("documents")),
                                selectedDocId, token),
                        "__RUN_FORM__", tenderCheckRunForm(pid, doc, checklist, state, canRunCheck, token),
                        "__STATUS__", tenderCheckStatus(view, user, pid),
                        "__REPORT__", "READY".equals(state) ? tenderCheckReport(view) : "",
                        "__DOCS__", link("/workbench/bid/documents", user, pid),
                        "__CLAUSES__", link("/workbench/bid/clauses", user, pid),
                        "__MATRIX__", link("/workbench/bid/matrix", user, pid),
                        "__STAGE2__", link("/workbench/bid/stage/bidders", user, pid))));
    }

    @GetMapping("/stage/bidders")
    public ResponseEntity<String> stageBiddersPage(
            @RequestParam(value = "projectId", required = false) String projectId,
            @AuthenticationPrincipal PilotUserPrincipal user, CsrfToken token, Model model) {
        String pid;
        try {
            pid = requireProject(user, projectId);
            requireInternal(user);
        } catch (AccessDeniedException e) {
            return forbidden(e, user, token);
        }
        clauses.syncAnalysis(user.tenantId(), pid);
        List<Map<String, Object>> bidderRows = safeBidders(user.tenantId(), pid);
        int parsedBidders = 0;
        for (Map<String, Object> row : bidderRows) {
            if (num(row.get("parsed")) > 0) {
                parsedBidders++;
            }
        }
        Map<String, Object> collusionView;
        try {
            collusionView = collusion.scan(user.tenantId(), pid);
            if (collusionView == null) {
                collusionView = Map.of();
            }
        } catch (RuntimeException e) {
            collusionView = Map.of();
        }
        Map<String, Object> findingsResp = Map.of();
        try {
            Map<String, Object> loaded = reviews.listFindings(user.tenantId(), pid,
                    null, null, null, null, null, null, null, 300);
            if (loaded != null) {
                findingsResp = loaded;
            }
        } catch (RuntimeException ignored) {
            findingsResp = Map.of();
        }
        Map<String, Object> findingSummary = map(findingsResp.get("summary"));
        List<Map<String, Object>> findings = mapList(findingsResp.get("findings"));

        String cState = str(collusionView.get("state"));
        boolean ready = "READY".equals(cState);
        String tone = ready ? bannerTone(str(collusionView.get("tone")), "warn") : "info";
        String label = str(collusionView.get("stateLabel")).isBlank() ? "待检查" : str(collusionView.get("stateLabel"));
        StringBuilder ai = new StringBuilder();
        ai.append("<div class=\"banner ").append(tone).append("\"><b>").append(esc(label))
                .append("</b><span>").append(esc(str(collusionView.get("summary")).isBlank()
                        ? (bidderRows.isEmpty() ? "尚未登记投标文件，无法运行投标响应核验与围串标扫描。"
                                : "点击下方按钮运行阶段二 AI 核验。")
                        : str(collusionView.get("summary"))))
                .append("</span></div>");
        if (ready) {
            StringBuilder levelTags = new StringBuilder();
            for (Map<String, Object> level : mapList(collusionView.get("byLevel"))) {
                if (num(level.get("count")) > 0) {
                    levelTags.append("<span class=\"tag\">").append(esc(str(level.get("label"))))
                            .append(" ").append(num(level.get("count"))).append("</span> ");
                }
            }
            if (levelTags.length() > 0) {
                ai.append("<p class=\"stage-note\">").append(levelTags).append("</p>");
            }
            ai.append(stageSignalList(mapList(collusionView.get("signals")), 5));
        }
        ai.append("<p class=\"stage-note\">").append(esc(str(collusionView.get("limitations")))).append("</p>");

        StringBuilder runCard = new StringBuilder();
        if (canPrecheck(user) && !bidderRows.isEmpty()) {
            runCard.append("<section class=\"card\"><div class=\"card-h\"><h2>运行阶段二 AI 核验</h2>")
                    .append("<span class=\"hint\">对每家投标人运行 A05 条款响应 / P01 文件可用性核验，再执行跨投标人围串标线索扫描；结果写入结论底账并记录审计</span></div>")
                    .append("<div class=\"card-b\"><form class=\"inline-form\" method=\"post\" action=\"/workbench/bid/stage2/run\">")
                    .append(csrf(token)).append(hidden("projectId", pid))
                    .append("<button class=\"btn primary\" type=\"submit\">AI 核验响应与围串标</button></form>")
                    .append("<span class=\"hint\" style=\"margin-left:10px\">AI 辅助核验，结果仅供人工复核</span></div></section>");
        }
        String body = """
                <div class="page-head">
                  <div>
                    <h1>阶段二 · 投标方响应与围串标检查</h1>
                    <p class="sub">按投标人核验其对招标要求的响应情况（A05 五档结论 / P01 文件可用性问题），并跨投标人扫描联系电话、关键人员、文件指纹、文本重合、相互提及等围串标线索；AI 结果仅供人工复核。</p>
                  </div>
                  <div class="right"><a class="btn" href="__SELF__">刷新</a>
                    <a class="btn secondary" href="__COLLUSION__">围串标检查</a></div>
                </div>
                __BANNERS__
                __TABS__
                __RAIL__
                <div class="metric-grid">
                  <div class="metric"><div class="k">投标人</div><div class="v">__BIDDERS__</div><div class="d">已解析 __PARSED__ 家</div></div>
                  <div class="metric"><div class="k">响应核验结论</div><div class="v">__FINDING_TOTAL__</div><div class="d">待复核 __PENDING__ 条</div></div>
                  <div class="metric"><div class="k">围串标线索</div><div class="v accent">__SIGNALS__</div><div class="d">D 类 AI 结论 __AI_FINDINGS__ 条</div></div>
                  <div class="metric"><div class="k">扫描文本块</div><div class="v">__BLOCKS__</div><div class="d">已解析投标文本层</div></div>
                </div>
                __RUN_CARD__
                <section class="card">
                  <div class="card-h"><h2>阶段二 AI 分析摘要</h2><span class="hint">响应核验 + 跨投标人围串标线索扫描</span>
                    <div class="acts"><a class="btn secondary small" href="__COLLUSION__">查看全部围串标线索</a></div></div>
                  <div class="card-b">__AI__</div>
                </section>
                <section class="card">
                  <div class="card-h"><h2>投标人清单</h2><span class="hint">共 __BIDDERS__ 家；点击操作进入对应投标人的事前审核、结论复核或评分测算</span></div>
                  <div class="table-wrap"><table><thead><tr><th>投标人</th><th>文件数</th><th>解析状态</th><th>文本块</th><th>操作</th></tr></thead>
                    <tbody>__BIDDER_ROWS__</tbody></table></div>
                </section>
                <section class="card">
                  <div class="card-h"><h2>响应核验结论（最近 __FINDING_ROWS_COUNT__ 条）</h2><span class="hint">A05 条款响应 / P01 文件可用性等</span>
                    <div class="acts"><a class="btn secondary small" href="__PRECHECK__">事前审核</a></div></div>
                  __FINDINGS_TABLE__
                </section>
                <section class="card">
                  <div class="card-h"><h2>下一步</h2><span class="hint">完成响应与围串标核验后进入供应商评标</span></div>
                  <div class="card-b"><div class="stage-links" style="border-top:0;padding-top:0">
                    <a href="__PRECHECK__">事前审核 ›</a>
                    <a href="__FINDINGS_LINK__">结论复核 ›</a>
                    <a href="__STAGE3__">下一阶段：供应商评标 ›</a>
                    <a href="__STAGE1__">返回阶段一：招标文件审查 ›</a>
                  </div></div>
                </section>
                """;
        return WorkbenchController.html(WorkbenchController.page(
                shell(user, token, "阶段二 · 投标响应与围串标", body, pid),
                WorkbenchController.values(
                        "__SELF__", link("/workbench/bid/stage/bidders", user, pid),
                        "__BANNERS__", WorkbenchController.banners(model),
                        "__TABS__", tabs("stage-bidders", user, pid),
                        "__RAIL__", stageRail(2, user, pid),
                        "__BIDDERS__", String.valueOf(bidderRows.size()),
                        "__PARSED__", String.valueOf(parsedBidders),
                        "__FINDING_TOTAL__", String.valueOf(num(findingSummary.get("total"))),
                        "__PENDING__", String.valueOf(num(findingSummary.get("pendingReview"))),
                        "__SIGNALS__", String.valueOf(num(collusionView.get("signalCount"))),
                        "__AI_FINDINGS__", String.valueOf(num(collusionView.get("aiFindingCount"))),
                        "__BLOCKS__", String.valueOf(num(collusionView.get("scannedBlocks"))),
                        "__RUN_CARD__", runCard.toString(),
                        "__AI__", ai.toString(),
                        "__BIDDER_ROWS__", stageBidderRows(bidderRows, user, pid),
                        "__FINDING_ROWS_COUNT__", String.valueOf(Math.min(findings.size(), 12)),
                        "__FINDINGS_TABLE__", stageFindingsTable(findings, 12, user, pid),
                        "__COLLUSION__", link("/workbench/bid/collusion", user, pid),
                        "__PRECHECK__", link("/workbench/bid/precheck", user, pid),
                        "__FINDINGS_LINK__", link("/workbench/bid/findings", user, pid),
                        "__STAGE3__", link("/workbench/bid/stage/evaluation", user, pid),
                        "__STAGE1__", link("/workbench/bid/stage/tender", user, pid))));
    }

    private static String stageFindingsTable(List<Map<String, Object>> findings, int limit,
            PilotUserPrincipal user, String pid) {
        if (findings.isEmpty()) {
            return "<div class=\"card-b\"><p class=\"empty\">暂无响应核验结论。运行阶段二 AI 核验或进入「事前审核」按投标人执行检查。</p></div>";
        }
        StringBuilder sb = new StringBuilder("<div class=\"table-wrap\"><table><thead><tr>")
                .append("<th>投标人 / 检查项</th><th>结论</th><th>严重度</th><th>状态</th><th>条款 / 证据</th></tr></thead><tbody>");
        int count = Math.min(limit <= 0 ? findings.size() : limit, findings.size());
        for (int i = 0; i < count; i++) {
            Map<String, Object> row = findings.get(i);
            String verdict = str(row.get("verdict"));
            String severity = str(row.get("severity"));
            sb.append("<tr><td><b>").append(esc(str(row.get("subject")))).append("</b><div class=\"hint\">")
                    .append(esc(str(row.get("checkCode")))).append("</div></td><td><span class=\"badge ")
                    .append(verdictClass(verdict)).append("\">")
                    .append(esc(BidConstants.VERDICT_LABELS.getOrDefault(verdict, verdict))).append("</span></td><td>")
                    .append("<span class=\"badge ").append(severityBadgeClass(severity)).append("\">")
                    .append(esc(BidConstants.SEVERITY_LABELS.getOrDefault(severity, severity))).append("</span></td><td>")
                    .append(esc(statusLabel(str(row.get("status"))))).append("</td><td style=\"white-space:normal;max-width:420px\">");
            String code = str(row.get("clauseCode"));
            String title = str(row.get("clauseTitle"));
            if (!code.isBlank() || !title.isBlank()) {
                sb.append("<span class=\"tag\">").append(esc(code)).append("</span> ")
                        .append(esc(title)).append("<br>");
            }
            String evidence = str(row.get("evidence"));
            if (!evidence.isBlank()) {
                sb.append("<span class=\"muted\">").append(esc(evidence.length() > 180 ? evidence.substring(0, 180) + "…" : evidence))
                        .append("</span>");
            }
            sb.append("</td></tr>");
        }
        sb.append("</tbody></table></div>");
        if (findings.size() > count) {
            sb.append("<div class=\"card-b\"><p class=\"hint\">仅展示前 ").append(count).append(" 条，共 ")
                    .append(findings.size()).append(" 条；前往 <a href=\"")
                    .append(esc(link("/workbench/bid/findings", user, pid))).append("\">结论复核</a> 查看全部。</p></div>");
        }
        return sb.toString();
    }

    @GetMapping("/stage/evaluation")
    public ResponseEntity<String> stageEvaluationPage(
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam(value = "flowId", required = false) String flowId,
            @RequestParam(value = "subject", required = false) String subject,
            @AuthenticationPrincipal PilotUserPrincipal user, CsrfToken token, Model model) {
        String pid;
        try {
            pid = requireProject(user, projectId);
            requireInternal(user);
        } catch (AccessDeniedException e) {
            return forbidden(e, user, token);
        }
        clauses.syncAnalysis(user.tenantId(), pid);
        List<Map<String, Object>> bidderRows = safeBidders(user.tenantId(), pid);
        int parsedBidders = 0;
        for (Map<String, Object> row : bidderRows) {
            if (num(row.get("parsed")) > 0) {
                parsedBidders++;
            }
        }
        List<Map<String, Object>> flowRows = safeFlowRows(user, pid);
        String selectedFlowId = nullToEmpty(trim(flowId));
        if (selectedFlowId.isEmpty() && !flowRows.isEmpty()) {
            selectedFlowId = str(flowRows.get(0).get("flowId"));
        }
        Map<String, Object> detail = null;
        String detailError = null;
        if (!selectedFlowId.isEmpty()) {
            try {
                detail = flows.get(user, selectedFlowId);
            } catch (RuntimeException e) {
                detailError = WorkbenchController.message(e);
            }
        }
        String selectedSubject = nullToEmpty(trim(subject));
        Map<String, Object> scoreResult = null;
        String scoreError = null;
        if (!selectedSubject.isEmpty()) {
            try {
                scoreResult = reviews.scoreSheet(user.tenantId(), pid, selectedSubject, 1000);
            } catch (RuntimeException e) {
                scoreError = WorkbenchController.message(e);
            }
        }
        int awaiting = 0;
        int completed = 0;
        int running = 0;
        for (Map<String, Object> row : flowRows) {
            String st = str(row.get("status"));
            if (BidEvalFlow.AWAITING_RUBRIC.equals(st)) {
                awaiting++;
            } else if (BidEvalFlow.COMPLETED.equals(st)) {
                completed++;
            } else if (BidEvalFlow.RUNNING.equals(st)) {
                running++;
            }
        }
        String body = """
                <div class="page-head">
                  <div>
                    <h1>阶段三 · 供应商评标</h1>
                    <p class="sub">开展供应商评分测算与五阶段 AI 评标（extract → tender → bid_parse → scoring → report）；tender 完成后人工确认评分表，评分只做证据辅助、不自动给分，最终评标报告可导出追溯。</p>
                  </div>
                  <div class="right"><a class="btn" href="__SELF__">刷新</a>
                    <a class="btn secondary" href="__WORKFLOW__">评标流程</a></div>
                </div>
                __BANNERS__
                __TABS__
                __RAIL__
                <div class="metric-grid">
                  <div class="metric"><div class="k">已解析投标人</div><div class="v">__PARSED__</div><div class="d">可参与 AI 评标</div></div>
                  <div class="metric"><div class="k">评标流程</div><div class="v">__FLOWS__</div><div class="d">执行中 __RUNNING__ 个</div></div>
                  <div class="metric"><div class="k">待确认评分表</div><div class="v accent">__AWAITING__</div><div class="d">tender 完成后人工确认</div></div>
                  <div class="metric"><div class="k">已完成</div><div class="v">__COMPLETED__</div><div class="d">已生成评标报告</div></div>
                </div>
                <section class="card">
                  <div class="card-h"><h2>评分测算</h2><span class="hint">评分项满分识别 + 投标证据定位 + 人工赋分提示</span>
                    <div class="acts"><a class="btn secondary small" href="__SCORING__">评分测算页</a></div></div>
                  <div class="card-b">__SCORE_FORM__</div>
                </section>
                __SCORE_RESULT__
                <section class="card">
                  <div class="card-h"><h2>AI 评标流程与阶段进度</h2><span class="hint">流程模板由管理端维护；创建时快照模板配置</span>
                    <div class="acts"><a class="btn secondary small" href="__WORKFLOW__">全部流程 / 发起评标</a></div></div>
                  __FLOW_LIST__
                </section>
                __FLOW_DETAIL__
                <section class="card">
                  <div class="card-h"><h2>阶段三关联入口</h2><span class="hint">结论、报告与导出追溯</span></div>
                  <div class="card-b"><div class="stage-links" style="border-top:0;padding-top:0">
                    <a href="__SCORING__">评分测算 ›</a>
                    <a href="__WORKFLOW__">评标流程 ›</a>
                    <a href="__ARTIFACTS__">导出与追溯 ›</a>
                    <a href="__STAGE2__">返回阶段二：投标响应与围串标 ›</a>
                  </div></div>
                </section>
                __FLOW_SCRIPT__
                """;
        return WorkbenchController.html(WorkbenchController.page(
                shell(user, token, "阶段三 · 供应商评标", body, pid),
                WorkbenchController.values(
                        "__SELF__", link("/workbench/bid/stage/evaluation"
                                + (selectedFlowId.isEmpty() ? "" : "?flowId=" + enc(selectedFlowId))
                                + (selectedSubject.isEmpty() ? "" : (selectedFlowId.isEmpty() ? "?" : "&")
                                        + "subject=" + enc(selectedSubject)), user, pid),
                        "__BANNERS__", WorkbenchController.banners(model),
                        "__TABS__", tabs("stage-evaluation", user, pid),
                        "__RAIL__", stageRail(3, user, pid),
                        "__PARSED__", String.valueOf(parsedBidders),
                        "__FLOWS__", String.valueOf(flowRows.size()),
                        "__RUNNING__", String.valueOf(running),
                        "__AWAITING__", String.valueOf(awaiting),
                        "__COMPLETED__", String.valueOf(completed),
                        "__SCORE_FORM__", canPrep(user)
                                ? scoreForm(pid, bidderRows, selectedSubject, token)
                                : "<p class=\"hint\">当前角色只读查看评分测算结果；提交人与管理员可生成评分测算。</p>",
                        "__SCORE_RESULT__", scoreResult != null || scoreError != null
                                ? scoringResult(scoreResult, scoreError) : "",
                        "__FLOW_LIST__", workflowListCard(flowRows, selectedFlowId, user, pid),
                        "__FLOW_DETAIL__", detailError != null
                                ? "<div class=\"banner bad\">" + esc(detailError) + "</div>"
                                : (detail != null ? workflowDetail(pid, detail, user, token) : ""),
                        "__FLOW_SCRIPT__", detail != null
                                ? "<script src=\"/workbench-flow.js\" defer></script>" : "",
                        "__WORKFLOW__", link("/workbench/bid/workflow", user, pid),
                        "__SCORING__", link("/workbench/bid/scoring", user, pid),
                        "__ARTIFACTS__", link("/workbench/bid/artifacts", user, pid),
                        "__STAGE2__", link("/workbench/bid/stage/bidders", user, pid))));
    }

    @GetMapping("/collusion")
    public ResponseEntity<String> collusionPage(
            @RequestParam(value = "projectId", required = false) String projectId,
            @AuthenticationPrincipal PilotUserPrincipal user, CsrfToken token, Model model) {
        String pid;
        try {
            pid = requireProject(user, projectId);
            requireInternal(user);
        } catch (AccessDeniedException e) {
            return forbidden(e, user, token);
        }
        Map<String, Object> view;
        try {
            view = collusion.scan(user.tenantId(), pid);
            if (view == null) {
                view = Map.of();
            }
        } catch (RuntimeException e) {
            return WorkbenchController.html(WorkbenchController.errorPage(
                    "围串标检查", WorkbenchController.message(e), user, token),
                    HttpServletResponse.SC_BAD_REQUEST);
        }
        List<Map<String, Object>> signals = mapList(view.get("signals"));
        List<Map<String, Object>> aiFindings = mapList(view.get("aiFindings"));
        StringBuilder levelCards = new StringBuilder("<div class=\"metric-grid\">");
        for (Map<String, Object> level : mapList(view.get("byLevel"))) {
            levelCards.append(metricCard(str(level.get("label")), level.get("count"), str(level.get("level"))));
        }
        levelCards.append("</div>");
        StringBuilder aiTable = new StringBuilder();
        if (!aiFindings.isEmpty()) {
            aiTable.append("<section class=\"card\"><div class=\"card-h\"><h2>D 类 AI 围串标结论（")
                    .append(aiFindings.size()).append("）</h2><span class=\"hint\">来自任务看板已有 AI 结论，需人工复核</span></div>")
                    .append("<div class=\"table-wrap\"><table><thead><tr><th>检查项</th><th>投标人</th><th>结论</th><th>严重度</th>")
                    .append("<th>证据 / 建议</th><th>状态</th></tr></thead><tbody>");
            for (Map<String, Object> row : aiFindings) {
                String verdict = str(row.get("verdict"));
                String severity = str(row.get("severity"));
                aiTable.append("<tr><td><span class=\"tag\">").append(esc(str(row.get("checkCode"))))
                        .append("</span></td><td>").append(esc(str(row.get("subject")))).append("</td><td><span class=\"badge ")
                        .append(verdictClass(verdict)).append("\">").append(esc(str(row.get("verdictLabel"))))
                        .append("</span></td><td><span class=\"badge ").append(severityBadgeClass(severity)).append("\">")
                        .append(esc(str(row.get("severityLabel")))).append("</span></td><td style=\"white-space:normal;max-width:460px\">");
                if (!str(row.get("evidence")).isBlank()) {
                    aiTable.append("<div class=\"evidence\">").append(esc(str(row.get("evidence")))).append("</div>");
                }
                if (!str(row.get("suggestion")).isBlank()) {
                    aiTable.append("<div class=\"muted\">").append(esc(str(row.get("suggestion")))).append("</div>");
                }
                aiTable.append("</td><td>").append(esc(statusLabel(str(row.get("status"))))).append("</td></tr>");
            }
            aiTable.append("</tbody></table></div></section>");
        }
        String body = """
                <div class="page-head">
                  <div>
                    <h1>围串标检查</h1>
                    <p class="sub">跨已解析投标人比对联系电话、邮箱、关键人员、文件内容指纹、文本重合与相互提及，并汇总既有 D 类 AI 结论；只输出线索与证据，不自动定性，须人工复核。</p>
                  </div>
                  <div class="right"><a class="btn" href="__SELF__">刷新</a>
                    <a class="btn secondary" href="__STAGE2__">返回阶段二</a></div>
                </div>
                __BANNERS__
                __TABS__
                <div class="banner __TONE__"><b>__LABEL__</b><span>__MESSAGE__</span></div>
                <div class="metric-grid">
                  <div class="metric"><div class="k">投标人</div><div class="v">__BIDDERS__</div><div class="d">已解析 __PARSED__ 家</div></div>
                  <div class="metric"><div class="k">围串标线索</div><div class="v accent">__SIGNALS__</div><div class="d">最多展示 40 条</div></div>
                  <div class="metric"><div class="k">D 类 AI 结论</div><div class="v">__AI_FINDINGS__</div><div class="d">既有 AI 检查结果</div></div>
                  <div class="metric"><div class="k">扫描文本块</div><div class="v">__BLOCKS__</div><div class="d">已解析投标文本层</div></div>
                </div>
                __LEVEL_CARDS__
                <div class="banner info"><span>__LIMITATIONS__</span></div>
                <section class="card">
                  <div class="card-h"><h2>围串标线索（__SIGNALS__）</h2><span class="hint">按证据等级与严重度排序</span>
                    <div class="acts">__RUN_FORM__</div></div>
                  <div class="card-b">__SIGNAL_LIST__</div>
                </section>
                __AI_TABLE__
                """;
        StringBuilder runForm = new StringBuilder();
        if (canPrecheck(user)) {
            runForm.append("<form class=\"inline-form\" method=\"post\" action=\"/workbench/bid/stage2/run\">")
                    .append(csrf(token)).append(hidden("projectId", pid))
                    .append("<button class=\"btn primary small\" type=\"submit\">重新扫描（含响应核验）</button></form>");
        }
        return WorkbenchController.html(WorkbenchController.page(
                shell(user, token, "围串标检查", body, pid),
                WorkbenchController.values(
                        "__SELF__", link("/workbench/bid/collusion", user, pid),
                        "__BANNERS__", WorkbenchController.banners(model),
                        "__TABS__", tabs("collusion", user, pid),
                        "__TONE__", bannerTone(str(view.get("tone")), "info"),
                        "__LABEL__", esc(str(view.get("stateLabel")).isBlank() ? "待检查" : str(view.get("stateLabel"))),
                        "__MESSAGE__", esc(str(view.get("stateMessage"))),
                        "__BIDDERS__", String.valueOf(num(view.get("bidderCount"))),
                        "__PARSED__", String.valueOf(num(view.get("parsedBidders"))),
                        "__SIGNALS__", String.valueOf(num(view.get("signalCount"))),
                        "__AI_FINDINGS__", String.valueOf(num(view.get("aiFindingCount"))),
                        "__BLOCKS__", String.valueOf(num(view.get("scannedBlocks"))),
                        "__LEVEL_CARDS__", levelCards.toString(),
                        "__LIMITATIONS__", esc(str(view.get("limitations"))),
                        "__RUN_FORM__", runForm.toString(),
                        "__SIGNAL_LIST__", stageSignalList(signals, 0),
                        "__AI_TABLE__", aiTable.toString(),
                        "__STAGE2__", link("/workbench/bid/stage/bidders", user, pid))));
    }

    @PostMapping("/stage2/run")
    public String runStage2(
            @RequestParam(value = "projectId", required = false) String projectId,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        String pid = fallbackProject(user, projectId);
        try {
            pid = requireProject(user, projectId);
            requireInternal(user);
            requirePrecheck(user);
            clauses.syncAnalysis(user.tenantId(), pid);
            List<Map<String, Object>> bidderRows = safeBidders(user.tenantId(), pid);
            if (bidderRows.isEmpty()) {
                throw new IllegalArgumentException("项目里还没有带投标人全称的投标文件/报价清单，请先在项目文件登记并解析");
            }
            int runCount = 0;
            int clausesChecked = 0;
            int documentIssues = 0;
            List<String> failed = new ArrayList<>();
            for (Map<String, Object> row : bidderRows) {
                String subject = str(row.get("subject")).strip();
                if (subject.isEmpty()) {
                    continue;
                }
                try {
                    Map<String, Object> result = precheck.run(user.tenantId(), pid, subject, null, false);
                    runCount++;
                    clausesChecked += num(result.get("clausesChecked"));
                    documentIssues += num(result.get("documentIssues"));
                } catch (RuntimeException e) {
                    failed.add(subject);
                }
            }
            Map<String, Object> scan;
            try {
                scan = collusion.scan(user.tenantId(), pid);
            } catch (RuntimeException e) {
                scan = Map.of("signalCount", 0, "stateLabel", "扫描失败");
            }
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("projectId", pid);
            detail.put("bidders", String.valueOf(bidderRows.size()));
            detail.put("checked", String.valueOf(runCount));
            detail.put("failed", String.valueOf(failed.size()));
            detail.put("clausesChecked", String.valueOf(clausesChecked));
            detail.put("documentIssues", String.valueOf(documentIssues));
            detail.put("collusionSignals", String.valueOf(num(scan.get("signalCount"))));
            detail.put("collusionState", str(scan.get("state")));
            audit(user, "BID_STAGE2_ANALYZE", pid, detail);
            String notice = "阶段二 AI 核验完成：已核验 " + runCount + " 家投标人（条款 " + clausesChecked
                    + " 条 · 文件问题 " + documentIssues + " 条），围串标线索 "
                    + num(scan.get("signalCount")) + " 条";
            if (!failed.isEmpty()) {
                notice += "；" + failed.size() + " 家核验失败：" + String.join("、", failed);
            }
            redirect.addFlashAttribute("notice", notice);
        } catch (Exception e) {
            redirect.addFlashAttribute("error", WorkbenchController.message(e));
        }
        return "redirect:" + redirectPath("/workbench/bid/stage/bidders", user, pid);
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
        boolean canPrep = canDocPrep(user);
        Map<String, Map<String, Object>> analyses;
        try {
            analyses = documentTasks.latestByDocument(user.tenantId(), pid,
                    rows.stream().map(BidDocumentView::documentId).toList());
        } catch (RuntimeException e) {
            analyses = Map.of();
        }
        clauses.syncAnalysis(user.tenantId(), pid);
        String body = """
                <div class="page-head">
                  <div>
                    <h1>项目文件</h1>
                    <p class="sub">上传并解析招标/补遗/澄清/投标/报价文件；投标与报价文件必须填写投标人全称。解析完成后可在任务看板创建 AI 分析，结果将回显在文件行。</p>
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
                    <table><thead><tr><th>文件</th><th>类型 / 投标人</th><th>状态</th><th>AI 分析</th><th>操作</th></tr></thead>
                    <tbody>__ROWS__</tbody></table>
                  </div>
                </section>
                """;
        return WorkbenchController.html(WorkbenchController.page(
                shell(user, token, "项目文件", body, pid),
                WorkbenchController.values(
                        "__SELF__", link("/workbench/bid/documents", user, pid),
                        "__BANNERS__", WorkbenchController.banners(model),
                        "__TABS__", tabs("documents", user, pid),
                        "__UPLOAD_CARD__", canPrep ? uploadCard(pid, token) : "",
                        "__TOTAL__", String.valueOf(rows.size()),
                        "__FILTERS__", documentFilters(pid, kindFilter, subjectFilter),
                        "__ROWS__", documentRows(rows, canPrep, user, token, pid, analyses, true))));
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
        clauses.syncAnalysis(user.tenantId(), pid);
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
                    <p class="sub">十类要求归口结果，人工确认后 method 标记为 manual，重跑归口不会覆盖人工选择；任务看板 AI 分析完成后，其结果会自动融合为条款。</p>
                  </div>
                  <div class="right"><a class="btn" href="__SELF__">刷新</a></div>
                </div>
                __BANNERS__
                __TABS__
                <section class="card">
                  <div class="card-h"><h2>条款清单</h2><span class="hint">最多展示 __LIMIT__ 条</span>
                    <div class="acts"><a class="btn secondary small" href="__MATRIX__">条款分布</a></div></div>
                  <div class="card-b">__FILTERS__</div>
                  <div class="table-wrap">
                    <table><thead><tr><th>条款</th><th>归口 / 主题</th><th>定位 / 方法</th>__ACTION_HEAD__</tr></thead>
                    <tbody>__ROWS__</tbody></table>
                  </div>
                </section>
                """;
        return WorkbenchController.html(WorkbenchController.page(
                shell(user, token, "条款归口", body, pid),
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
        clauses.syncAnalysis(user.tenantId(), pid);
        Map<String, Object> matrix = clauses.indexMatrix(user.tenantId(), pid, true);
        List<BidDocumentView> docs = documents.list(user.tenantId(), pid, null, null, LIST_LIMIT);
        boolean canPrep = canDocPrep(user);
        String body = """
                <div class="page-head">
                  <div>
                    <h1>条款分布矩阵</h1>
                    <p class="sub">内容主题 × 归口类别的条款分布统计，仅统计启用招标条款；不是投标响应矩阵（响应矩阵见「事前审核」）。人工已确认主题的条款在重跑索引时保留，AI 分析结果会自动融合并带主题。</p>
                  </div>
                  <div class="right"><a class="btn" href="__SELF__">刷新</a></div>
                </div>
                __BANNERS__
                __TABS__
                <div class="metric-grid">
                  <div class="metric"><div class="k">分布条款</div><div class="v">__TOTAL__</div><div class="d">主题行 × 类别列</div></div>
                </div>
                <section class="card">
                  <div class="card-h"><h2>条款分布（内容主题 × 归口类别）</h2><span class="hint">行合计按主题，列按类别合计降序</span>
                    <div class="acts">__INDEX_FORM__</div></div>
                  <div class="table-wrap">__MATRIX__</div>
                </section>
                """;
        return WorkbenchController.html(WorkbenchController.page(
                shell(user, token, "条款分布", body, pid),
                WorkbenchController.values(
                        "__SELF__", link("/workbench/bid/matrix", user, pid),
                        "__BANNERS__", WorkbenchController.banners(model),
                        "__TABS__", tabs("matrix", user, pid),
                        "__TOTAL__", String.valueOf(num(matrix.get("grandTotal"))),
                        "__INDEX_FORM__", canPrep ? indexForm(pid, docs, documentId, token) : "",
                        "__MATRIX__", matrixTable(matrix))));
    }

    @GetMapping("/tender-check")
    public ResponseEntity<String> tenderCheckPage(
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam(value = "documentId", required = false) String documentId,
            @AuthenticationPrincipal PilotUserPrincipal user, CsrfToken token, Model model) {
        String pid;
        try {
            pid = requireProject(user, projectId);
            requireInternal(user);
        } catch (AccessDeniedException e) {
            return forbidden(e, user, token);
        }
        Map<String, Object> view;
        try {
            view = tenderCheck.view(user.tenantId(), pid, documentId);
        } catch (RuntimeException e) {
            return WorkbenchController.html(WorkbenchController.errorPage(
                    "发布前检查", WorkbenchController.message(e), user, token),
                    HttpServletResponse.SC_BAD_REQUEST);
        }
        Map<String, Object> checklist = view.get("checklist") instanceof Map<?, ?> cm ? map(cm) : null;
        Map<String, Object> doc = view.get("selectedDocument") instanceof Map<?, ?> dm ? map(dm) : null;
        String selectedDocId = doc == null ? "" : str(doc.get("documentId"));
        String state = str(view.get("state"));
        boolean running = "RUNNING".equals(state);
        boolean canRunCheck = canPrep(user);
        String checklistHint = checklist == null ? "未启用标注清单"
                : "清单：" + str(checklist.get("profileName")) + " · v" + str(checklist.get("version"))
                + " · 共 " + str(checklist.get("itemCount")) + " 条 · "
                + str(checklist.get("matchedByLabel"));
        String body = """
                <div class="page-head">
                  <div>
                    <h1>招标文件发布前合规检查</h1>
                    <p class="sub">按启用的企业标注清单，先识别招标类型等关键信息并匹配相关清单项，只对相关项逐条审核合规性；不相关项不参与判定。同时独立校验商务分/技术分等分值合计、前后表述矛盾、日期金额与程序评审等一般逻辑问题。AI 结论需业务/合规人员复核后发布。</p>
                  </div>
                  <div class="right"><a class="btn" href="__SELF__">刷新</a></div>
                </div>
                __BANNERS__
                __TABS__
                <section class="card">
                  <div class="card-h"><h2>检查对象与标注清单</h2><span class="hint">__CHECKLIST_HINT__</span></div>
                  <div class="card-b">
                    __DOC_SELECT__
                    __RUN_FORM__
                  </div>
                </section>
                __STATUS__
                __REPORT__
                """;
        return WorkbenchController.html(WorkbenchController.page(
                shell(user, token, "发布前检查", body, pid),
                WorkbenchController.values(
                        "__HEAD__", running ? "<meta http-equiv=\"refresh\" content=\"5\">" : "",
                        "__SELF__", link("/workbench/bid/tender-check"
                                + (selectedDocId.isEmpty() ? "" : "?documentId=" + enc(selectedDocId)), user, pid),
                        "__BANNERS__", WorkbenchController.banners(model),
                        "__TABS__", tabs("tender-check", user, pid),
                        "__CHECKLIST_HINT__", esc(checklistHint),
                        "__DOC_SELECT__", tenderCheckDocForm(pid, mapList(view.get("documents")),
                                selectedDocId, token),
                        "__RUN_FORM__", tenderCheckRunForm(pid, doc, checklist, state, canRunCheck, token),
                        "__STATUS__", tenderCheckStatus(view, user, pid),
                        "__REPORT__", "READY".equals(state) ? tenderCheckReport(view) : "")));
    }

    @PostMapping("/tender-check/run")
    public String runTenderCheck(
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam("documentId") String documentId,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        String pid = fallbackProject(user, projectId);
        String docId = nullToEmpty(trim(documentId));
        try {
            pid = requireProject(user, projectId);
            requireInternal(user);
            requirePrep(user);
            Map<String, Object> result = tenderCheck.start(user.tenantId(), pid, docId, user);
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("projectId", pid);
            detail.put("documentId", docId);
            detail.put("taskId", String.valueOf(result.get("taskId")));
            detail.put("checklistProfileId", String.valueOf(result.get("profileId")));
            detail.put("checklistVersion", String.valueOf(result.get("version")));
            audit(user, "BID_TENDER_CHECK_RUN", docId, detail);
            redirect.addFlashAttribute("notice", "已发起招标文件发布前合规检查：" + result.get("taskId"));
        } catch (Exception e) {
            redirect.addFlashAttribute("error", WorkbenchController.message(e));
        }
        String path = "/workbench/bid/tender-check" + (docId.isEmpty() ? "" : "?documentId=" + enc(docId));
        return "redirect:" + redirectPath(path, user, pid);
    }

    @GetMapping("/precheck")
    public ResponseEntity<String> precheckPage(
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam(value = "subject", required = false) String subject,
            @RequestParam(value = "category", required = false) String category,
            @AuthenticationPrincipal PilotUserPrincipal user, CsrfToken token, Model model) {
        String pid;
        try {
            pid = requireProject(user, projectId);
        } catch (AccessDeniedException e) {
            return forbidden(e, user, token);
        }
        clauses.syncAnalysis(user.tenantId(), pid);
        String selected = nullToEmpty(trim(subject));
        String categoryFilter = trim(category);
        Map<String, Object> bidderInfo = reviews.bidderList(user.tenantId(), pid);
        List<Map<String, Object>> bidders = bidderInfo.get("bidders") instanceof List<?> list
                ? castList(list) : List.of();
        Map<String, Object> matrix = null;
        String computeError = null;
        if (selected.isEmpty() && !bidders.isEmpty()) {
            selected = nullToEmpty(trim(str(bidders.get(0).get("subject"))));
        }
        if (!selected.isEmpty()) {
            try {
                matrix = precheck.matrix(user.tenantId(), pid, selected, 1000);
            } catch (Exception e) {
                computeError = WorkbenchController.message(e);
            }
        } else {
            try {
                matrix = precheck.baselineMatrix(user.tenantId(), pid, 1000);
            } catch (Exception e) {
                computeError = WorkbenchController.message(e);
            }
        }
        boolean canRun = canPrecheck(user);
        boolean canReviewPrecheck = canPrecheckReview(user);
        String selfPath = link("/workbench/bid/precheck"
                + (selected.isEmpty() ? "" : "?subject=" + enc(selected)), user, pid);
        String reportLink = selected.isEmpty() ? ""
                : "<a class=\"btn secondary\" target=\"_blank\" rel=\"noopener\" href=\""
                + esc(link("/workbench/bid/precheck/report?subject=" + enc(selected), user, pid))
                + "\">审核报告 HTML</a>";
        String summary;
        if (computeError != null) {
            summary = "<div class=\"banner bad\">" + esc(computeError) + "</div>";
        } else if (matrix != null) {
            Object clausesTotal = matrix.get("clausesTotal");
            if (clausesTotal == null && matrix.get("summary") instanceof Map<?, ?> ms) {
                clausesTotal = ms.get("clausesTotal");
            }
            String baselineNotice = selected.isEmpty()
                    ? "<div class=\"banner info\"><span>已识别启用招标条款 "
                    + esc(str(clausesTotal)) + " 条；当前尚未登记投标人的投标文件/报价清单，"
                    + "下方仅展示条款底账（均为待检查）。上传并解析投标文件后即可选择投标人运行事前审核。</span></div>"
                    : "";
            summary = baselineNotice + precheckSummary(matrix);
        } else {
            summary = "<div class=\"banner info\"><span>选择投标人并运行事前审核后，这里显示严重度汇总、投标响应矩阵与修改建议。</span></div>";
        }
        String body = """
                <div class="page-head">
                  <div>
                    <h1>投标文件事前审核</h1>
                    <p class="sub">统一复用条款归口作需求底账：A05 条款响应 + P01 文件可用性，结论写入统一结论表；按“废标阻断 / 高风险 / 一般 / 优化”汇总并给出修改建议。</p>
                  </div>
                  <div class="right"><a class="btn" href="__SELF__">刷新</a>__REPORT_LINK__</div>
                </div>
                __BANNERS__
                __TABS__
                <section class="card">
                  <div class="card-h"><h2>运行事前审核</h2><span class="hint">按投标人成套投标文件对照启用招标条款</span></div>
                  <div class="card-b">__FORM__</div>
                </section>
                __SUMMARY__
                __MATRIX_CARD__
                __DOC_ISSUES__
                """;
        return WorkbenchController.html(WorkbenchController.page(
                shell(user, token, "事前审核", body, pid),
                WorkbenchController.values(
                        "__SELF__", selfPath,
                        "__REPORT_LINK__", reportLink,
                        "__BANNERS__", WorkbenchController.banners(model),
                        "__TABS__", tabs("precheck", user, pid),
                        "__FORM__", canRun ? precheckForm(pid, bidders, selected, categoryFilter, token)
                                : "当前角色仅可查看事前审核结果。",
                        "__SUMMARY__", summary,
                        "__MATRIX_CARD__", matrix == null || computeError != null ? ""
                                : precheckMatrixCard(matrix, canReviewPrecheck, token, pid, selected),
                        "__DOC_ISSUES__", matrix == null || computeError != null ? ""
                                : precheckDocIssuesCard(mapList(matrix.get("docIssues")),
                                        canReviewPrecheck, token, pid, selected))));
    }

    @PostMapping("/precheck/run")
    public String runPrecheck(
            @RequestParam("subject") String subject,
            @RequestParam(value = "category", required = false) String category,
            @RequestParam(value = "keepReviewed", required = false) String keepReviewed,
            @RequestParam(value = "projectId", required = false) String projectId,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        String pid = fallbackProject(user, projectId);
        String clean = nullToEmpty(trim(subject));
        try {
            pid = requireProject(user, projectId);
            requirePrecheck(user);
            clauses.syncAnalysis(user.tenantId(), pid);
            Map<String, Object> result = precheck.run(user.tenantId(), pid, clean, trim(category),
                    "1".equals(keepReviewed));
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("projectId", pid);
            detail.put("subject", clean);
            detail.put("clausesChecked", String.valueOf(result.get("clausesChecked")));
            detail.put("documentIssues", String.valueOf(result.get("documentIssues")));
            detail.put("bySeverity", severitySummaryText(result.get("bySeverity")));
            detail.put("keepReviewed", String.valueOf("1".equals(keepReviewed)));
            audit(user, "BID_PRECHECK_RUN", clean, detail);
            redirect.addFlashAttribute("notice", precheckNotice(result));
        } catch (Exception e) {
            redirect.addFlashAttribute("error", WorkbenchController.message(e));
        }
        String path = "/workbench/bid/precheck";
        if (!clean.isEmpty()) {
            path += "?subject=" + enc(clean);
        }
        return "redirect:" + redirectPath(path, user, pid);
    }

    @PostMapping("/precheck/findings/{findingId}/review")
    public String reviewPrecheckFinding(
            @PathVariable String findingId,
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam(value = "subject", required = false) String subject,
            @RequestParam("status") String status,
            @RequestParam(value = "note", required = false) String note,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        String pid = fallbackProject(user, projectId);
        String clean = nullToEmpty(trim(subject));
        try {
            pid = requireProject(user, projectId);
            requirePrecheckReview(user);
            reviews.reviewFinding(user.tenantId(), findingId, trim(status), user.userId(), trim(note));
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("projectId", pid);
            detail.put("status", trim(status));
            detail.put("note", nullToEmpty(note));
            detail.put("subject", clean);
            audit(user, "BID_PRECHECK_REVIEW", findingId, detail);
            redirect.addFlashAttribute("notice", "事前审核结论复核已记录：" + trim(status));
        } catch (Exception e) {
            redirect.addFlashAttribute("error", WorkbenchController.message(e));
        }
        String path = "/workbench/bid/precheck";
        if (!clean.isEmpty()) {
            path += "?subject=" + enc(clean);
        }
        return "redirect:" + redirectPath(path, user, pid);
    }

    @GetMapping("/precheck/report")
    public ResponseEntity<String> precheckReport(
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam(value = "subject", required = false) String subject,
            @AuthenticationPrincipal PilotUserPrincipal user, CsrfToken token) {
        try {
            String pid = requireProject(user, projectId);
            String clean = trim(subject);
            if (clean == null) {
                throw new IllegalArgumentException("必须指定投标人（subject）才能生成事前审核报告");
            }
            clauses.syncAnalysis(user.tenantId(), pid);
            Map<String, Object> report = precheck.report(user.tenantId(), pid, clean, 1000);
            return ResponseEntity.ok()
                    .contentType(MediaType.parseMediaType("text/html;charset=UTF-8"))
                    .body(BidPrecheckReport.html(report));
        } catch (AccessDeniedException e) {
            return forbidden(e, user, token);
        } catch (RuntimeException e) {
            return WorkbenchController.html(WorkbenchController.errorPage(
                    "事前审核报告", WorkbenchController.message(e), user, token),
                    HttpServletResponse.SC_BAD_REQUEST);
        }
    }

    @GetMapping("/writing")
    public ResponseEntity<String> writingPage(
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam(value = "subject", required = false) String subject,
            @AuthenticationPrincipal PilotUserPrincipal user, CsrfToken token, Model model) {
        String pid;
        try {
            pid = requireProject(user, projectId);
            requireWritingAccess(user);
        } catch (AccessDeniedException e) {
            return forbidden(e, user, token);
        }
        String selected = nullToEmpty(trim(subject));
        Map<String, Object> bidderInfo = reviews.bidderList(user.tenantId(), pid);
        List<Map<String, Object>> bidders = bidderInfo.get("bidders") instanceof List<?> list
                ? castList(list) : List.of();
        Set<String> subjects = new LinkedHashSet<>();
        for (Map<String, Object> bidder : bidders) {
            String s = nullToEmpty(trim(str(bidder.get("subject"))));
            if (!s.isEmpty()) {
                subjects.add(s);
            }
        }
        Map<String, Object> view = writing.view(user.tenantId(), pid, selected);
        if (selected.isEmpty() && subjects.size() == 1) {
            selected = subjects.iterator().next();
            view = writing.view(user.tenantId(), pid, selected);
        }
        List<Map<String, Object>> drafts = mapList(view.get("drafts"));
        for (Map<String, Object> d : drafts) {
            String s = nullToEmpty(trim(str(d.get("subject"))));
            if (!s.isEmpty()) {
                subjects.add(s);
            }
        }
        boolean hasDraft = Boolean.TRUE.equals(view.get("hasDraft"));
        boolean canWrite = canWriteWriting(user);
        boolean generatedAny = hasDraft && num(map(view.get("summary")).get("generated")) > 0;
        String selfPath = link("/workbench/bid/writing"
                + (selected.isEmpty() ? "" : "?subject=" + enc(selected)), user, pid);
        String reportLink = hasDraft
                ? "<a class=\"btn secondary\" target=\"_blank\" rel=\"noopener\" href=\""
                        + esc(link("/workbench/bid/writing/report?subject=" + enc(selected), user, pid))
                        + "\">自检报告 HTML</a>" : "";
        String exportLink = hasDraft && generatedAny
                ? "<a class=\"btn secondary\" href=\""
                        + esc(link("/workbench/bid/writing/export?format=docx&subject=" + enc(selected), user, pid))
                        + "\">导出 Word</a> <a class=\"btn secondary\" href=\""
                        + esc(link("/workbench/bid/writing/export?format=md&subject=" + enc(selected), user, pid))
                        + "\">导出 Markdown</a>" : "";
        StringBuilder stream = new StringBuilder();
        Object chatUser = model.getAttribute("chatUser");
        if (chatUser != null && !String.valueOf(chatUser).isBlank()) {
            stream.append(writingUserMessage(String.valueOf(chatUser)));
        }
        if (model.getAttribute("notice") != null) {
            stream.append(writingAssistantMessage("<div class=\"banner ok\">"
                    + esc(String.valueOf(model.getAttribute("notice"))) + "</div>"));
        }
        if (model.getAttribute("error") != null) {
            stream.append(writingAssistantMessage("<div class=\"banner bad\">"
                    + esc(String.valueOf(model.getAttribute("error"))) + "</div>"));
        }
        String headHint;
        String quickPrompts = "";
        String composer;
        if (selected.isEmpty()) {
            headHint = "先选投标人，我来准备标书草稿";
            StringBuilder welcome = new StringBuilder();
            welcome.append("<p><b>你好，我是标书撰写助手。</b>我可以按招标文件的格式要求帮你拆目录、确认事实、逐章生成正文、做一致性自检并导出。</p>");
            if (!subjects.isEmpty()) {
                welcome.append("<p>先告诉我这次要写哪家投标人的标书：</p><div class=\"writing-quick\">");
                for (String s : subjects) {
                    welcome.append("<a class=\"btn\" href=\"")
                            .append(esc(link("/workbench/bid/writing?subject=" + enc(s), user, pid)))
                            .append("\">").append(esc(s)).append("</a>");
                }
                welcome.append("</div><p class=\"hint\" style=\"margin:8px 0 0\">也可以直接在下方输入投标人全称。</p>");
            } else {
                welcome.append("<p>还没有识别到投标人文件。你可以在下方输入投标人全称开始，或先到「项目文件」上传并解析招标文件/投标文件。</p>");
            }
            stream.append(writingAssistantMessage(welcome.toString()));
            stream.append(writingDraftList(drafts, selected, user, pid));
            composer = writingComposer(pid, selected, true, token,
                    "输入投标人全称，例如：北京示例科技有限公司",
                    "输入投标人全称后发送；若项目里已有草稿，会一起列出来。");
        } else if (!hasDraft) {
            headHint = "当前投标人：" + selected;
            StringBuilder intro = new StringBuilder();
            intro.append("<p>好，这次写 <b>「").append(esc(selected)).append("」</b> 的标书。</p>")
                    .append("<p>我会先读取已解析的招标文件，优先按“投标文件格式/组成”拆分目录：格式模板章保留原文，其余作为扩写章，并提取待确认事实。生成正文前需要你确认这些事实。</p>")
                    .append(writingToolRow(false, "初始化标书草稿", "等待开始"));
            if (canWrite) {
                intro.append("<p class=\"hint\" style=\"margin:6px 0 8px\">这一步会初始化「")
                        .append(esc(selected)).append("」标书草稿；点击按钮或直接对我说“开始写标书”。</p>")
                        .append("<form class=\"inline-form\" method=\"post\" action=\"/workbench/bid/writing/prepare\">")
                        .append(csrf(token)).append(hidden("projectId", pid)).append(hidden("subject", selected))
                        .append("<button class=\"btn primary\" type=\"submit\">开始写标书</button></form>");
            } else {
                intro.append("<p class=\"hint\">当前角色仅可查看；仅供应商可在投标工作台初始化标书草稿。</p>");
            }
            stream.append(writingAssistantMessage(intro.toString()));
            stream.append(writingDraftList(drafts, selected, user, pid));
            String ph = canWrite ? "对助手说：开始写标书（或输入你的要求）"
                    : "当前角色仅可查看标书草稿";
            composer = writingComposer(pid, selected, canWrite, token, ph,
                    "可以从“开始写标书”开始；初始化后这里会出现事实确认与章节列表。");
        } else {
            headHint = "当前投标人：" + selected;
            Map<String, Object> draft = map(view.get("draft"));
            Map<String, Object> summary = map(view.get("summary"));
            int factsTotal = num(summary.get("factsTotal"));
            int factsPending = num(summary.get("factsPending"));
            int factsConfirmed = num(summary.get("factsConfirmed"));
            int chaptersTotal = num(summary.get("chaptersTotal"));
            int generated = num(summary.get("generated"));
            int issuesTotal = num(summary.get("issuesTotal"));
            String coveragePct = str(summary.get("coveragePct"));
            String outlineLabel = nullToEmpty(str(draft.get("outlineSourceLabel")));
            if (outlineLabel.isBlank()) {
                outlineLabel = "格式优先目录";
            }
            StringBuilder summaryMsg = new StringBuilder();
            summaryMsg.append("<p>好，「<b>").append(esc(selected)).append("</b>」的标书草稿已打开");
            if (!str(draft.get("title")).isBlank()) {
                summaryMsg.append(" · ").append(esc(str(draft.get("title"))));
            }
            summaryMsg.append("。</p>");
            summaryMsg.append(writingSummary(view));
            summaryMsg.append(writingToolRow(true, "读取招标文件并规划目录",
                    outlineLabel + " · " + chaptersTotal + " 章"));
            summaryMsg.append(writingToolRow(factsPending == 0, "事实确认",
                    factsPending > 0 ? "待确认 " + factsPending + " 项"
                            : (factsTotal > 0 ? "已确认 " + factsConfirmed + " 项" : "暂无事实")));
            summaryMsg.append(writingToolRow(generated >= chaptersTotal && chaptersTotal > 0, "章节生成",
                    "已生成 " + generated + "/" + chaptersTotal + " 章"));
            summaryMsg.append(writingToolRow(issuesTotal == 0 && generated > 0, "一致性自检",
                    "问题 " + issuesTotal + " 项 · 条款覆盖率 " + coveragePct + "%"));
            if (!canWrite) {
                summaryMsg.append("<p style=\"margin-top:8px\">当前角色只读：可展开下方面板查看事实、章节、自检与覆盖率。</p>");
            } else if (factsPending > 0) {
                summaryMsg.append("<p style=\"margin-top:8px\">下一步先确认事实。我已把待确认项列在下方，逐条保存后就能生成章节；也可以直接对我说“确认全部事实”。</p>");
            } else if (generated < chaptersTotal) {
                summaryMsg.append("<p style=\"margin-top:8px\">事实已确认，可以开始生成章节。点击下方快捷回复或对我说“生成第 ")
                        .append(firstPendingChapterNo(view)).append(" 章”/“生成下一章”。</p>");
            } else {
                summaryMsg.append("<p style=\"margin-top:8px\">章节已全部生成，可以执行一致性自检并导出 Word / Markdown。</p>");
            }
            stream.append(writingAssistantMessage(summaryMsg.toString()));

            stream.append(writingAssistantMessage(
                    "<details class=\"writing-fold\"" + (factsPending > 0 ? " open" : "") + "><summary>事实确认 · 待确认 "
                            + factsPending + " 项</summary>"
                            + writingFactsCard(view, pid, selected, canWrite, token) + "</details>"));
            stream.append(writingAssistantMessage(
                    "<details class=\"writing-fold\"><summary>标书章节 · 已生成 " + generated + "/" + chaptersTotal
                            + "（点击展开逐章生成、改写、人工编辑与版本历史）</summary>"
                            + writingChaptersCard(view, pid, selected, canWrite, token) + "</details>"));
            stream.append(writingAssistantMessage(
                    "<details class=\"writing-fold\"" + (issuesTotal > 0 ? " open" : "") + "><summary>一致性自检 · "
                            + issuesTotal + " 项问题</summary>"
                            + writingCheckCard(view, pid, selected, canWrite, token) + "</details>"));
            stream.append(writingAssistantMessage(
                    "<details class=\"writing-fold\"><summary>招标条款覆盖率 · " + coveragePct + "%</summary>"
                            + writingCoverageCard(view) + "</details>"));
            if (!canWrite) {
                stream.append(writingAssistantMessage(
                        "<p class=\"hint\" style=\"margin:0\">当前角色仅可查看标书草稿；仅供应商可在投标工作台初始化、确认事实、生成/重写/编辑章节与执行自检。</p>"));
            }
            quickPrompts = writingQuickPrompts(view, pid, selected, canWrite, user, token);
            String ph = !canWrite ? "当前角色仅可查看标书草稿"
                    : factsPending > 0 ? "对助手说：确认全部事实 / 执行一致性检查 / 导出 Word"
                    : "对助手说：生成第 1 章、突出本地服务团队 / 执行一致性检查 / 导出 Word";
            String hint = !canWrite ? "只读视图：可在下方展开查看事实、章节、自检与覆盖率。"
                    : factsPending > 0 ? "先确认事实，再生成章节；也可以点击上方快捷回复。"
                    : "支持：生成第 N 章 / 生成《章节标题》并附加要求 / 执行一致性检查 / 导出 Word。";
            composer = writingComposer(pid, selected, canWrite, token, ph, hint);
        }
        String body = """
                <div class="page-head">
                  <div>
                    <h1>标书撰写</h1>
                    <p class="sub">和标书撰写助手对话，完成目录规划、事实确认、逐章生成、自检与导出。</p>
                  </div>
                  <div class="right"><a class="btn" href="__SELF__">刷新</a>__REPORT_LINK____EXPORT_LINK__</div>
                </div>
                __TABS__
                <section class="writing-chat">
                  <div class="writing-chat-head">
                    <div class="writing-chat-avatar">AI</div>
                    <div>
                      <div class="title">标书撰写助手 <span class="status">在线</span></div>
                      <div class="head-sub">__HEAD_HINT__</div>
                    </div>
                    <div class="head-right">__SELECTOR__</div>
                  </div>
                  <div class="writing-chat-stream">__STREAM__</div>
                  <div class="writing-composer-wrap">__QUICK_PROMPTS____COMPOSER__</div>
                </section>
                """;
        return WorkbenchController.html(WorkbenchController.page(
                shell(user, token, "标书撰写", body, pid),
                WorkbenchController.values(
                        "__SELF__", selfPath,
                        "__REPORT_LINK__", reportLink,
                        "__EXPORT_LINK__", exportLink,
                        "__TABS__", tabs("writing", user, pid),
                        "__HEAD_HINT__", esc(headHint),
                        "__SELECTOR__", writingSelector(pid, subjects, selected),
                        "__STREAM__", stream.toString(),
                        "__QUICK_PROMPTS__", quickPrompts,
                        "__COMPOSER__", composer)));
    }

    @PostMapping("/writing/prepare")
    public String prepareWriting(
            @RequestParam("subject") String subject,
            @RequestParam(value = "projectId", required = false) String projectId,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        String pid = fallbackProject(user, projectId);
        String clean = nullToEmpty(trim(subject));
        try {
            pid = requireProject(user, projectId);
            requireWritingAccess(user);
            doPrepareWriting(user, pid, clean, redirect);
        } catch (Exception e) {
            redirect.addFlashAttribute("error", WorkbenchController.message(e));
        }
        return "redirect:" + redirectPath(writingPath(clean), user, pid);
    }

    @PostMapping("/writing/chat")
    public String writingChat(
            @RequestParam(value = "message", required = false) String message,
            @RequestParam(value = "subject", required = false) String subject,
            @RequestParam(value = "projectId", required = false) String projectId,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        String pid = fallbackProject(user, projectId);
        String clean = nullToEmpty(trim(subject));
        String msg = nullToEmpty(trim(message));
        if (!msg.isEmpty()) {
            redirect.addFlashAttribute("chatUser", msg);
        }
        try {
            pid = requireProject(user, projectId);
            requireWritingAccess(user);
            if (msg.isEmpty()) {
                redirect.addFlashAttribute("error", "请输入你想让我做的事，例如“开始写标书”。");
                return "redirect:" + redirectPath(writingPath(clean), user, pid);
            }
            if (clean.isEmpty()) {
                if (looksLikeWritingCommand(msg)) {
                    redirect.addFlashAttribute("error", "请先选择或输入投标人，再开始写标书。");
                    return "redirect:" + redirectPath("/workbench/bid/writing", user, pid);
                }
                String target = msg.length() > 120 ? msg.substring(0, 120).trim() : msg;
                redirect.addFlashAttribute("notice", "已选择投标人「" + target + "」。");
                return "redirect:" + redirectPath(writingPath(target), user, pid);
            }
            Map<String, Object> view = writing.view(user.tenantId(), pid, clean);
            boolean hasDraft = Boolean.TRUE.equals(view.get("hasDraft"));
            if (!hasDraft) {
                if (containsAny(msg, "开始", "初始化", "写标书", "写一份", "帮我写", "生成草稿")) {
                    doPrepareWriting(user, pid, clean, redirect);
                } else {
                    redirect.addFlashAttribute("error", "还没有标书草稿。可以对我说“开始写标书”来初始化。");
                }
                return "redirect:" + redirectPath(writingPath(clean), user, pid);
            }
            if (msg.contains("导出")) {
                String format = msg.toLowerCase().contains("md") || msg.contains("markdown") ? "md" : "docx";
                return "redirect:" + redirectPath(
                        "/workbench/bid/writing/export?format=" + format + "&subject=" + enc(clean), user, pid);
            }
            if (msg.contains("忽略") && containsAny(msg, "全部", "所有", "都")) {
                doIgnoreAllFacts(user, pid, clean, view, redirect);
                return "redirect:" + redirectPath(writingPath(clean), user, pid);
            }
            if (msg.contains("确认") && (!msg.contains("生成")
                    || containsAny(msg, "确认全部", "全部确认", "确认所有", "所有确认"))) {
                doConfirmAllFacts(user, pid, clean, view, redirect);
                return "redirect:" + redirectPath(writingPath(clean), user, pid);
            }
            if (msg.contains("自检") || msg.contains("一致性")
                    || (msg.contains("检查") && !msg.contains("生成"))) {
                doWritingCheck(user, pid, clean, redirect);
                return "redirect:" + redirectPath(writingPath(clean), user, pid);
            }
            if (containsAny(msg, "生成", "写", "重写", "扩写", "起草")) {
                doGenerateFromChat(user, pid, clean, view, msg, redirect);
                return "redirect:" + redirectPath(writingPath(clean), user, pid);
            }
            redirect.addFlashAttribute("error",
                    "我没太理解。你可以试试：确认全部事实 / 生成第 1 章 / 生成《章节标题》 / 执行一致性检查 / 导出 Word。");
        } catch (Exception e) {
            redirect.addFlashAttribute("error", WorkbenchController.message(e));
        }
        return "redirect:" + redirectPath(writingPath(clean), user, pid);
    }

    private void doPrepareWriting(PilotUserPrincipal user, String pid, String clean, RedirectAttributes redirect) {
        requireWritingWrite(user);
        Map<String, Object> result = writing.prepare(user.tenantId(), pid, clean,
                user.userId(), user.displayName());
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("projectId", pid);
        detail.put("subject", clean);
        detail.put("draftId", result.get("draftId"));
        detail.put("created", result.get("created"));
        detail.put("chapters", result.get("chapters"));
        audit(user, "BID_WRITING_PREPARE", clean, detail);
        if (Boolean.TRUE.equals(result.get("created"))) {
            String outlineNotes = nullToEmpty(result.get("outlineNotes"));
            String source = outlineNotes.isBlank() ? ""
                    : (outlineNotes.startsWith("目录来源：") ? outlineNotes : "目录来源：" + outlineNotes);
            redirect.addFlashAttribute("notice", "已初始化标书草稿：" + result.get("chapters") + " 个章节、"
                    + result.get("facts") + " 项待确认事实。" + source);
        } else {
            redirect.addFlashAttribute("notice", "已存在标书草稿，已直接打开。");
        }
    }

    @PostMapping("/writing/facts")
    public String saveWritingFact(
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam("subject") String subject,
            @RequestParam("factKey") String factKey,
            @RequestParam(value = "factLabel", required = false) String factLabel,
            @RequestParam(value = "factValue", required = false) String factValue,
            @RequestParam(value = "status", required = false) String status,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        String pid = fallbackProject(user, projectId);
        String clean = nullToEmpty(trim(subject));
        try {
            pid = requireProject(user, projectId);
            requireWritingWrite(user);
            Map<String, Object> result = writing.saveFact(user.tenantId(), pid, clean, factKey,
                    factLabel, factValue, status == null ? "confirmed" : status, user.displayName());
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("projectId", pid);
            detail.put("subject", clean);
            detail.put("factKey", result.get("factKey"));
            detail.put("status", result.get("status"));
            audit(user, "BID_WRITING_FACT_SAVE", clean, detail);
            redirect.addFlashAttribute("notice", "事实已保存：" + result.get("factLabel")
                    + "（" + BidWritingService.factStatusLabel(str(result.get("status"))) + "）");
        } catch (Exception e) {
            redirect.addFlashAttribute("error", WorkbenchController.message(e));
        }
        return "redirect:" + redirectPath(writingPath(clean), user, pid);
    }

    @PostMapping("/writing/chapters/{chapterId}/generate")
    public String generateWritingChapter(
            @PathVariable String chapterId,
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam("subject") String subject,
            @RequestParam(value = "instruction", required = false) String instruction,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        String pid = fallbackProject(user, projectId);
        String clean = nullToEmpty(trim(subject));
        try {
            pid = requireProject(user, projectId);
            requireWritingWrite(user);
            String inst = trim(instruction);
            Map<String, Object> result = writing.generateChapter(user.tenantId(), pid, clean, chapterId,
                    inst, user.displayName());
            auditGenerateChapter(user, pid, clean, chapterId, inst, result);
            redirect.addFlashAttribute("notice", writingGenerateNotice(result));
        } catch (Exception e) {
            redirect.addFlashAttribute("error", WorkbenchController.message(e));
        }
        return "redirect:" + redirectPath(writingPath(clean), user, pid);
    }

    @PostMapping("/writing/chapters/{chapterId}/save")
    public String saveWritingChapter(
            @PathVariable String chapterId,
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam("subject") String subject,
            @RequestParam(value = "content", required = false) String content,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        String pid = fallbackProject(user, projectId);
        String clean = nullToEmpty(trim(subject));
        try {
            pid = requireProject(user, projectId);
            requireWritingWrite(user);
            Map<String, Object> result = writing.saveManual(user.tenantId(), pid, clean, chapterId,
                    content, user.displayName());
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("projectId", pid);
            detail.put("subject", clean);
            detail.put("chapterId", chapterId);
            detail.put("versionNo", result.get("versionNo"));
            detail.put("wordCount", result.get("wordCount"));
            audit(user, "BID_WRITING_CHAPTER_SAVE", chapterId, detail);
            redirect.addFlashAttribute("notice", "已保存人工编辑版本 v" + result.get("versionNo")
                    + "（" + result.get("wordCount") + " 字）");
        } catch (Exception e) {
            redirect.addFlashAttribute("error", WorkbenchController.message(e));
        }
        return "redirect:" + redirectPath(writingPath(clean), user, pid);
    }

    @PostMapping("/writing/chapters/{chapterId}/restore")
    public String restoreWritingVersion(
            @PathVariable String chapterId,
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam("subject") String subject,
            @RequestParam("versionId") String versionId,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        String pid = fallbackProject(user, projectId);
        String clean = nullToEmpty(trim(subject));
        try {
            pid = requireProject(user, projectId);
            requireWritingWrite(user);
            Map<String, Object> result = writing.restoreVersion(user.tenantId(), pid, clean, chapterId,
                    versionId, user.displayName());
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("projectId", pid);
            detail.put("subject", clean);
            detail.put("chapterId", chapterId);
            detail.put("restoredFrom", versionId);
            detail.put("versionNo", result.get("versionNo"));
            audit(user, "BID_WRITING_CHAPTER_RESTORE", chapterId, detail);
            redirect.addFlashAttribute("notice", "已还原旧版本内容为新版本 v" + result.get("versionNo"));
        } catch (Exception e) {
            redirect.addFlashAttribute("error", WorkbenchController.message(e));
        }
        return "redirect:" + redirectPath(writingPath(clean), user, pid);
    }

    @PostMapping("/writing/check")
    public String checkWriting(
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam("subject") String subject,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        String pid = fallbackProject(user, projectId);
        String clean = nullToEmpty(trim(subject));
        try {
            pid = requireProject(user, projectId);
            doWritingCheck(user, pid, clean, redirect);
        } catch (Exception e) {
            redirect.addFlashAttribute("error", WorkbenchController.message(e));
        }
        return "redirect:" + redirectPath(writingPath(clean), user, pid);
    }

    @GetMapping("/writing/report")
    public ResponseEntity<String> writingReport(
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam(value = "subject", required = false) String subject,
            @AuthenticationPrincipal PilotUserPrincipal user, CsrfToken token) {
        try {
            String pid = requireProject(user, projectId);
            requireWritingAccess(user);
            String clean = trim(subject);
            if (clean == null) {
                throw new IllegalArgumentException("必须指定投标人（subject）才能生成标书自检报告");
            }
            Map<String, Object> report = writing.report(user.tenantId(), pid, clean);
            return ResponseEntity.ok()
                    .contentType(MediaType.parseMediaType("text/html;charset=UTF-8"))
                    .body(BidWritingReport.html(report));
        } catch (AccessDeniedException e) {
            return forbidden(e, user, token);
        } catch (RuntimeException e) {
            return WorkbenchController.html(WorkbenchController.errorPage(
                    "标书自检报告", WorkbenchController.message(e), user, token),
                    HttpServletResponse.SC_BAD_REQUEST);
        }
    }

    @GetMapping("/writing/export")
    public ResponseEntity<?> writingExport(
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam(value = "subject", required = false) String subject,
            @RequestParam(value = "format", required = false) String format,
            @AuthenticationPrincipal PilotUserPrincipal user, CsrfToken token) {
        try {
            String pid = requireProject(user, projectId);
            requireWritingAccess(user);
            String clean = trim(subject);
            if (clean == null) {
                throw new IllegalArgumentException("必须指定投标人（subject）才能导出标书");
            }
            String title = writing.draftTitle(user.tenantId(), pid, clean);
            String base = safeFilename(title);
            HttpHeaders headers = new HttpHeaders();
            if ("md".equalsIgnoreCase(trim(format)) || "markdown".equalsIgnoreCase(trim(format))) {
                String markdown = writing.markdown(user.tenantId(), pid, clean);
                headers.setContentDisposition(ContentDisposition.attachment()
                        .filename(base + ".md", StandardCharsets.UTF_8).build());
                headers.setContentType(new MediaType("text", "markdown", StandardCharsets.UTF_8));
                return ResponseEntity.ok().headers(headers).body(markdown);
            }
            byte[] bytes = writing.docx(user.tenantId(), pid, clean);
            headers.setContentDisposition(ContentDisposition.attachment()
                    .filename(base + ".docx", StandardCharsets.UTF_8).build());
            headers.setContentType(new MediaType("application",
                    "vnd.openxmlformats-officedocument.wordprocessingml.document"));
            headers.setContentLength(bytes.length);
            return ResponseEntity.ok().headers(headers).body(bytes);
        } catch (AccessDeniedException e) {
            return forbidden(e, user, token);
        } catch (RuntimeException e) {
            return WorkbenchController.html(WorkbenchController.errorPage(
                    "标书导出", WorkbenchController.message(e), user, token),
                    HttpServletResponse.SC_BAD_REQUEST);
        }
    }

    private void doWritingCheck(PilotUserPrincipal user, String pid, String clean, RedirectAttributes redirect) {
        requireWritingWrite(user);
        Map<String, Object> result = writing.checkConsistency(user.tenantId(), pid, clean);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("projectId", pid);
        detail.put("subject", clean);
        detail.put("issuesTotal", result.get("issuesTotal"));
        detail.put("bySeverity", writingSeveritySummaryText(result.get("bySeverity")));
        audit(user, "BID_WRITING_CHECK", clean, detail);
        Map<String, Object> coverage = map(result.get("coverage"));
        redirect.addFlashAttribute("notice", "一致性自检完成：共 " + result.get("issuesTotal")
                + " 项问题（" + writingSeveritySummaryText(result.get("bySeverity")) + "），条款覆盖率 "
                + str(coverage.get("pct")) + "%");
    }

    private void doConfirmAllFacts(PilotUserPrincipal user, String pid, String clean,
            Map<String, Object> view, RedirectAttributes redirect) {
        requireWritingWrite(user);
        int confirmed = 0;
        int skipped = 0;
        for (Map<String, Object> fact : mapList(view.get("facts"))) {
            if (!"pending".equals(str(fact.get("status")))) {
                continue;
            }
            String value = nullToEmpty(trim(str(fact.get("factValue"))));
            if (value.isEmpty()) {
                skipped++;
                continue;
            }
            writing.saveFact(user.tenantId(), pid, clean, str(fact.get("factKey")),
                    str(fact.get("factLabel")), value, "confirmed", user.displayName());
            confirmed++;
        }
        if (confirmed > 0) {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("projectId", pid);
            detail.put("subject", clean);
            detail.put("confirmed", confirmed);
            detail.put("skipped", skipped);
            audit(user, "BID_WRITING_FACT_CONFIRM_ALL", clean, detail);
            String notice = "已确认 " + confirmed + " 项事实";
            if (skipped > 0) {
                notice += "；另有 " + skipped + " 项事实值为空，请在「事实确认」里补充后保存";
            }
            redirect.addFlashAttribute("notice", notice + "。");
        } else if (skipped > 0) {
            redirect.addFlashAttribute("error",
                    "有 " + skipped + " 项事实值为空，无法直接确认；请在「事实确认」里补充事实值。");
        } else {
            redirect.addFlashAttribute("notice", "没有待确认事实。");
        }
    }

    private void doIgnoreAllFacts(PilotUserPrincipal user, String pid, String clean,
            Map<String, Object> view, RedirectAttributes redirect) {
        requireWritingWrite(user);
        int ignored = 0;
        for (Map<String, Object> fact : mapList(view.get("facts"))) {
            if (!"pending".equals(str(fact.get("status")))) {
                continue;
            }
            writing.saveFact(user.tenantId(), pid, clean, str(fact.get("factKey")),
                    str(fact.get("factLabel")), str(fact.get("factValue")), "ignored", user.displayName());
            ignored++;
        }
        if (ignored > 0) {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("projectId", pid);
            detail.put("subject", clean);
            detail.put("ignored", ignored);
            audit(user, "BID_WRITING_FACT_IGNORE_ALL", clean, detail);
            redirect.addFlashAttribute("notice", "已忽略 " + ignored + " 项待确认事实。");
        } else {
            redirect.addFlashAttribute("notice", "没有待确认事实。");
        }
    }

    private void doGenerateFromChat(PilotUserPrincipal user, String pid, String clean,
            Map<String, Object> view, String msg, RedirectAttributes redirect) {
        requireWritingWrite(user);
        List<Map<String, Object>> chapters = mapList(view.get("chapters"));
        if (chapters.isEmpty()) {
            redirect.addFlashAttribute("error", "尚未规划章节，请先初始化标书草稿。");
            return;
        }
        int pending = 0;
        for (Map<String, Object> fact : mapList(view.get("facts"))) {
            if ("pending".equals(str(fact.get("status")))) {
                pending++;
            }
        }
        if (pending > 0) {
            redirect.addFlashAttribute("error", "还有 " + pending
                    + " 项待确认事实：请先确认或忽略后再生成章节，也可以对我说“确认全部事实”。");
            return;
        }
        Map<String, Object> target = matchChapter(msg, chapters);
        if (target == null) {
            redirect.addFlashAttribute("error",
                    "请指定要生成的章节，例如“生成第 1 章”或“生成《技术方案》”；也可以说“生成下一章”。");
            return;
        }
        String chapterId = str(target.get("chapterId"));
        boolean template = "locked_template".equals(str(target.get("chapterType")));
        String inst = template ? null : chatInstruction(msg, str(target.get("title")));
        Map<String, Object> result = writing.generateChapter(user.tenantId(), pid, clean, chapterId,
                inst, user.displayName());
        auditGenerateChapter(user, pid, clean, chapterId, inst, result);
        redirect.addFlashAttribute("notice", writingGenerateNotice(result));
    }

    private void auditGenerateChapter(PilotUserPrincipal user, String pid, String clean,
            String chapterId, String inst, Map<String, Object> result) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("projectId", pid);
        detail.put("subject", clean);
        detail.put("chapterId", chapterId);
        detail.put("versionNo", result.get("versionNo"));
        detail.put("wordCount", result.get("wordCount"));
        detail.put("rewrite", inst != null);
        audit(user, "BID_WRITING_CHAPTER_GENERATE", chapterId, detail);
    }

    private static String writingGenerateNotice(Map<String, Object> result) {
        StringBuilder notice = new StringBuilder("章节已生成：v").append(result.get("versionNo"))
                .append("（").append(result.get("wordCount")).append(" 字）");
        String modelSummary = nullToEmpty(result.get("modelSummary"));
        if (!modelSummary.isBlank()) {
            notice.append("，模型 ").append(modelSummary);
        }
        if (result.get("degradedReasons") instanceof List<?> degraded) {
            List<String> reasons = new ArrayList<>();
            for (Object item : degraded) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    reasons.add(String.valueOf(item));
                }
            }
            if (!reasons.isEmpty()) {
                notice.append("；").append(String.join("；", reasons));
            }
        }
        return notice.toString();
    }

    private static Map<String, Object> matchChapter(String msg, List<Map<String, Object>> chapters) {
        Matcher matcher = Pattern.compile("第\\s*(\\d+)\\s*章").matcher(msg);
        if (matcher.find()) {
            int no = Integer.parseInt(matcher.group(1));
            for (Map<String, Object> chapter : chapters) {
                if (num(chapter.get("chapterNo")) == no) {
                    return chapter;
                }
            }
        }
        if (msg.contains("下一章")) {
            Map<String, Object> pending = firstPendingChapter(chapters);
            if (pending != null) {
                return pending;
            }
        }
        Map<String, Object> best = null;
        int bestLen = 0;
        for (Map<String, Object> chapter : chapters) {
            String title = str(chapter.get("title")).trim();
            if (title.length() >= 2 && msg.contains(title) && title.length() > bestLen) {
                best = chapter;
                bestLen = title.length();
            }
        }
        return best;
    }

    private static String chatInstruction(String msg, String title) {
        String rest = msg;
        if (title != null && !title.isBlank()) {
            rest = rest.replace(title, " ");
        }
        rest = rest.replaceAll("第\\s*\\d+\\s*章", " ");
        rest = rest.replaceAll("帮我|请你?|麻烦|生成|撰写|写一下|重写|扩写|起草|正文|章节|一下", " ");
        rest = rest.replaceAll("[，,。.!！?？:：;；\"'“”《》\\[\\]()（）]", " ")
                .replaceAll("\\s+", " ").trim();
        if (rest.length() < 2) {
            return null;
        }
        return rest.length() > 500 ? rest.substring(0, 500) : rest;
    }

    private static boolean containsAny(String text, String... words) {
        for (String word : words) {
            if (text.contains(word)) {
                return true;
            }
        }
        return false;
    }

    private static boolean looksLikeWritingCommand(String msg) {
        String compact = msg.replaceAll("[\\s，。,.!！?？]", "");
        return Set.of("开始", "开始写", "开始写标书", "初始化", "初始化标书草稿",
                "写标书", "帮我写标书", "生成标书").contains(compact);
    }

    private static Map<String, Object> firstPendingChapter(Map<String, Object> view) {
        return firstPendingChapter(mapList(view.get("chapters")));
    }

    private static Map<String, Object> firstPendingChapter(List<Map<String, Object>> chapters) {
        for (Map<String, Object> chapter : chapters) {
            if (str(chapter.get("content")).isBlank()) {
                return chapter;
            }
        }
        return null;
    }

    private static int firstPendingChapterNo(Map<String, Object> view) {
        Map<String, Object> pending = firstPendingChapter(view);
        if (pending != null) {
            int no = num(pending.get("chapterNo"));
            if (no > 0) {
                return no;
            }
        }
        List<Map<String, Object>> chapters = mapList(view.get("chapters"));
        if (!chapters.isEmpty()) {
            int no = num(chapters.get(0).get("chapterNo"));
            if (no > 0) {
                return no;
            }
        }
        return 1;
    }

    private static String writingAssistantMessage(String html) {
        return "<div class=\"writing-msg assistant\"><div class=\"avatar\">AI</div>"
                + "<div class=\"bubble\">" + html + "</div></div>";
    }

    private static String writingUserMessage(String text) {
        return "<div class=\"writing-msg user\"><div class=\"bubble\">"
                + WorkbenchController.esc(text) + "</div></div>";
    }

    private static String writingToolRow(boolean done, String title, String status) {
        return "<div class=\"writing-tool " + (done ? "done" : "todo") + "\"><span class=\"ico\">"
                + (done ? "✓" : "…") + "</span><b>" + WorkbenchController.esc(title)
                + "</b><span class=\"st\">" + WorkbenchController.esc(status) + "</span></div>";
    }

    private static String writingComposer(String pid, String subject, boolean enabled, CsrfToken token,
            String placeholder, String hint) {
        String disabled = enabled ? "" : " disabled";
        return "<form class=\"writing-composer" + (enabled ? "" : " is-disabled")
                + "\" method=\"post\" action=\"/workbench/bid/writing/chat\">"
                + csrf(token) + hidden("projectId", pid) + hidden("subject", subject)
                + "<textarea name=\"message\" rows=\"1\" placeholder=\""
                + WorkbenchController.esc(placeholder) + "\"" + disabled + " required></textarea>"
                + "<button class=\"btn primary\" type=\"submit\"" + disabled + ">发送</button>"
                + "</form><p class=\"writing-composer-hint\">" + WorkbenchController.esc(hint) + "</p>";
    }

    private static String writingQuickPrompts(Map<String, Object> view, String pid, String subject,
            boolean canWrite, PilotUserPrincipal user, CsrfToken token) {
        if (!canWrite || subject.isBlank()) {
            return "";
        }
        Map<String, Object> summary = map(view.get("summary"));
        int factsPending = num(summary.get("factsPending"));
        int generated = num(summary.get("generated"));
        int issuesTotal = num(summary.get("issuesTotal"));
        StringBuilder sb = new StringBuilder("<div class=\"writing-quickbar\">");
        if (factsPending > 0) {
            sb.append(chatPromptForm(pid, subject, token, "确认全部事实", "btn primary"));
        } else {
            Map<String, Object> next = firstPendingChapter(view);
            if (next != null) {
                sb.append(chatPromptForm(pid, subject, token,
                        "生成第 " + str(next.get("chapterNo")) + " 章", "btn primary"));
            }
            if (generated > 0 || issuesTotal > 0) {
                sb.append(chatPromptForm(pid, subject, token, "执行一致性检查", "btn"));
            }
        }
        if (generated > 0) {
            sb.append("<a class=\"btn\" href=\"")
                    .append(WorkbenchController.esc(link(
                            "/workbench/bid/writing/export?format=docx&subject=" + enc(subject), user, pid)))
                    .append("\">导出 Word</a>");
        }
        return sb.append("</div>").toString();
    }

    private static String chatPromptForm(String pid, String subject, CsrfToken token,
            String message, String css) {
        return "<form class=\"inline-form\" method=\"post\" action=\"/workbench/bid/writing/chat\">"
                + csrf(token) + hidden("projectId", pid) + hidden("subject", subject)
                + hidden("message", message)
                + "<button class=\"" + css + "\" type=\"submit\">"
                + WorkbenchController.esc(message) + "</button></form>";
    }

    private static String writingPath(String subject) {
        return "/workbench/bid/writing" + (subject == null || subject.isBlank()
                ? "" : "?subject=" + enc(subject));
    }

    private static String safeFilename(String raw) {
        String t = raw == null ? "" : raw.replaceAll("[\\\\/:*?\"<>|\\r\\n]", "_").strip();
        return t.isEmpty() ? "投标文件" : t;
    }

    private static String writingSelector(String pid, Set<String> subjects, String selected) {
        StringBuilder sb = new StringBuilder("<details class=\"writing-pick\"><summary>切换投标人</summary>")
                .append("<div class=\"writing-pick-body\">")
                .append("<form class=\"filters\" method=\"get\" action=\"/workbench/bid/writing\">")
                .append(hidden("projectId", pid));
        if (subjects.isEmpty()) {
            sb.append("<div><label>投标人全称</label><input type=\"text\" name=\"subject\" value=\"")
                    .append(WorkbenchController.esc(selected))
                    .append("\" placeholder=\"如：XX有限公司\"></div>")
                    .append("<div class=\"filter-actions\"><button class=\"btn\" type=\"submit\">进入撰写</button></div>")
                    .append("</form><p class=\"hint\">还没有带投标人的项目文件时可直接输入投标人全称初始化草稿；"
                            + "建议先在「项目文件」上传并解析招标文件与投标文件。</p>");
        } else {
            sb.append("<div><label>投标人</label><select name=\"subject\">")
                    .append("<option value=\"\">请选择投标人</option>");
            for (String s : subjects) {
                sb.append("<option value=\"").append(WorkbenchController.esc(s)).append("\"")
                        .append(s.equals(selected) ? " selected" : "").append(">")
                        .append(WorkbenchController.esc(s)).append("</option>");
            }
            sb.append("</select></div><div class=\"filter-actions\"><button class=\"btn\" type=\"submit\">切换</button></div></form>");
        }
        return sb.append("</div></details>").toString();
    }

    private static String writingDraftList(List<Map<String, Object>> drafts, String selected,
            PilotUserPrincipal user, String pid) {
        if (drafts.isEmpty()) {
            return "";
        }
        StringBuilder bubble = new StringBuilder("<p><b>已有标书草稿</b>（").append(drafts.size())
                .append(" 份），点一份继续：</p><div class=\"writing-quick\">");
        for (Map<String, Object> d : drafts) {
            String s = str(d.get("subject"));
            bubble.append("<a class=\"btn\" href=\"")
                    .append(esc(link("/workbench/bid/writing?subject=" + enc(s), user, pid))).append("\">")
                    .append(esc(s));
            if (!str(d.get("title")).isBlank()) {
                bubble.append(" · ").append(esc(str(d.get("title"))));
            }
            if (s.equals(selected)) {
                bubble.append(" · 当前");
            }
            bubble.append("</a>");
        }
        return writingAssistantMessage(bubble.append("</div>").toString());
    }

    private static String writingSummary(Map<String, Object> view) {
        Map<String, Object> summary = map(view.get("summary"));
        return "<div class=\"writing-stats\">"
                + "<span class=\"writing-stat\"><b>" + esc(str(summary.get("chaptersTotal")))
                + "</b>章节</span>"
                + "<span class=\"writing-stat\"><b>" + esc(str(summary.get("generated")))
                + "</b>已生成</span>"
                + "<span class=\"writing-stat\"><b>" + esc(str(summary.get("wordsTotal")))
                + "</b>总字数</span>"
                + "<span class=\"writing-stat\"><b>" + esc(str(summary.get("factsPending")))
                + "</b>未确认事实</span>"
                + "<span class=\"writing-stat\"><b>" + esc(str(summary.get("issuesTotal")))
                + "</b>自检问题</span>"
                + "<span class=\"writing-stat\"><b>" + esc(str(summary.get("coveragePct")))
                + "%</b>条款覆盖率</span>"
                + "</div>";
    }

    private static String writingFactsCard(Map<String, Object> view, String pid, String subject,
            boolean canWrite, CsrfToken token) {
        List<Map<String, Object>> facts = mapList(view.get("facts"));
        StringBuilder sb = new StringBuilder("<section class=\"card\"><div class=\"card-h\"><h2>事实确认</h2>")
                .append("<span class=\"hint\">生成章节前，待确认事实必须全部确认或忽略；已确认事实用于约束模型不得编造企业信息，AI 分析提取内容会以待确认事实进入本区</span></div>")
                .append("<div class=\"card-b\">");
        if (facts.isEmpty()) {
            sb.append("<p class=\"empty\">暂无事实底稿。</p>");
        }
        for (Map<String, Object> f : facts) {
            String key = str(f.get("factKey"));
            String label = str(f.get("factLabel"));
            String value = str(f.get("factValue"));
            String status = str(f.get("status"));
            if (canWrite) {
                sb.append("<form class=\"filters\" method=\"post\" action=\"/workbench/bid/writing/facts\">")
                        .append(csrf(token)).append(hidden("projectId", pid)).append(hidden("subject", subject))
                        .append(hidden("factKey", key)).append(hidden("factLabel", label));
            } else {
                sb.append("<div class=\"filters\">");
            }
            sb.append("<div style=\"flex:1;min-width:260px\"><label>")
                    .append(esc(label)).append(" <span class=\"tag\">").append(esc(key)).append("</span>")
                    .append(" <span class=\"badge ").append(factBadgeClass(status)).append("\">")
                    .append(esc(str(f.get("statusLabel")))).append("</span></label>")
                    .append("<input type=\"text\" name=\"factValue\" value=\"").append(esc(value)).append("\"")
                    .append(canWrite ? "" : " disabled").append("></div>")
                    .append("<div><label>来源</label><div class=\"hint\" style=\"padding-top:8px\">")
                    .append(esc(str(f.get("source")))).append("</div></div>");
            if (canWrite) {
                sb.append("<div><label>状态</label><select name=\"status\">")
                        .append("<option value=\"pending\"").append("pending".equals(status) ? " selected" : "")
                        .append(">待确认</option>")
                        .append("<option value=\"confirmed\"").append("confirmed".equals(status) ? " selected" : "")
                        .append(">已确认</option>")
                        .append("<option value=\"ignored\"").append("ignored".equals(status) ? " selected" : "")
                        .append(">已忽略</option></select></div>")
                        .append("<div class=\"filter-actions\"><button class=\"btn secondary small\" type=\"submit\">保存</button></div>")
                        .append("</form>");
            } else {
                sb.append("<div class=\"filter-actions\"><span class=\"hint\">只读</span></div></div>");
            }
        }
        if (canWrite) {
            sb.append("<details style=\"margin-top:12px\"><summary>新增自定义事实</summary>")
                    .append("<form class=\"filters\" style=\"margin-top:8px\" method=\"post\" action=\"/workbench/bid/writing/facts\">")
                    .append(csrf(token)).append(hidden("projectId", pid)).append(hidden("subject", subject))
                    .append("<div><label>事实键</label><input type=\"text\" name=\"factKey\" placeholder=\"如 legal_representative\" required></div>")
                    .append("<div><label>事实名称</label><input type=\"text\" name=\"factLabel\" placeholder=\"如 法定代表人\" required></div>")
                    .append("<div style=\"flex:1;min-width:220px\"><label>事实值</label><input type=\"text\" name=\"factValue\" placeholder=\"须与标书正文保持一致\" required></div>")
                    .append("<input type=\"hidden\" name=\"status\" value=\"confirmed\">")
                    .append("<div class=\"filter-actions\"><button class=\"btn secondary\" type=\"submit\">新增事实</button></div>")
                    .append("</form></details>");
        }
        return sb.append("</div></section>").toString();
    }

    private static String writingChaptersCard(Map<String, Object> view, String pid, String subject,
            boolean canWrite, CsrfToken token) {
        List<Map<String, Object>> chapters = mapList(view.get("chapters"));
        StringBuilder sb = new StringBuilder("<section class=\"card\"><div class=\"card-h\"><h2>标书章节</h2>")
                .append("<span class=\"hint\">格式模板章按招标原文复制；扩写章结合确认事实、招标条款、事前审核开放问题与千帆知识库片段生成；每次生成/编辑/还原都追加新版本</span></div>");
        if (chapters.isEmpty()) {
            return sb.append("<div class=\"card-b\"><p class=\"empty\">尚未规划目录。</p></div></section>").toString();
        }
        for (Map<String, Object> c : chapters) {
            String cid = str(c.get("chapterId"));
            boolean template = "locked_template".equals(str(c.get("chapterType")));
            String content = str(c.get("content"));
            boolean hasContent = !content.isBlank();
            String generateUrl = "/workbench/bid/writing/chapters/" + enc(cid) + "/generate";
            String saveUrl = "/workbench/bid/writing/chapters/" + enc(cid) + "/save";
            String restoreUrl = "/workbench/bid/writing/chapters/" + enc(cid) + "/restore";
            sb.append("<div class=\"card-b\" style=\"border-top:1px solid #EDF1F8\">")
                    .append("<div style=\"display:flex;gap:8px;align-items:center;flex-wrap:wrap\"><b>")
                    .append(esc(str(c.get("chapterNo")))).append(". ").append(esc(str(c.get("title"))))
                    .append("</b><span class=\"badge ").append(template ? "run" : "muted").append("\">")
                    .append(esc(str(c.get("typeLabel")))).append("</span><span class=\"badge ")
                    .append(hasContent ? "ok" : "muted").append("\">").append(esc(str(c.get("statusLabel"))))
                    .append("</span>");
            if (Boolean.TRUE.equals(c.get("needsReview"))) {
                sb.append("<span class=\"badge warn\">待人工确认</span>");
            }
            if (c.get("versionNo") != null) {
                sb.append("<span class=\"hint\">当前 v").append(esc(str(c.get("versionNo")))).append(" · ")
                        .append(esc(str(c.get("wordCount")))).append(" 字</span>");
            }
            sb.append("</div><div class=\"hint\" style=\"margin-top:4px\">").append(esc(str(c.get("brief"))))
                    .append("</div>");
            if (Boolean.TRUE.equals(c.get("templateMissing"))) {
                sb.append("<div class=\"banner bad\" style=\"margin:8px 0\">格式模板章缺少招标文件原始模板正文：生成会被拦截；"
                        + "请补充招标文件格式章节并重新解析/归口，或直接使用人工编辑填写正文。</div>");
            }
            if (canWrite) {
                if (template) {
                    if (!Boolean.TRUE.equals(c.get("templateMissing"))) {
                        sb.append("<form class=\"inline-form\" style=\"margin-top:8px\" method=\"post\" action=\"")
                                .append(generateUrl).append("\">").append(csrf(token))
                                .append(hidden("projectId", pid)).append(hidden("subject", subject))
                                .append("<button class=\"btn secondary small\" type=\"submit\">")
                                .append(hasContent ? "重新复制原文" : "按招标原文生成").append("</button></form>");
                    }
                } else {
                    sb.append("<form class=\"filters\" style=\"margin-top:8px\" method=\"post\" action=\"")
                            .append(generateUrl).append("\">").append(csrf(token))
                            .append(hidden("projectId", pid)).append(hidden("subject", subject))
                            .append("<div style=\"flex:1;min-width:260px\"><label>")
                            .append(hasContent ? "按意见重写（可选；留空则重新生成）" : "生成要求（可选）")
                            .append("</label><input type=\"text\" name=\"instruction\" placeholder=\"如：突出天津本地服务团队与 2 小时响应承诺\"></div>")
                            .append("<div class=\"filter-actions\"><button class=\"btn small\" type=\"submit\">")
                            .append(hasContent ? "按意见重写 / 重新生成" : "生成正文").append("</button></div></form>");
                }
                sb.append("<details style=\"margin-top:8px\"><summary>人工编辑正文</summary>")
                        .append("<form method=\"post\" action=\"").append(saveUrl).append("\" style=\"margin-top:8px\">")
                        .append(csrf(token)).append(hidden("projectId", pid)).append(hidden("subject", subject))
                        .append("<textarea name=\"content\" rows=\"14\" style=\"font-family:ui-monospace,Menlo,monospace;line-height:1.6\"")
                        .append(" placeholder=\"在此填写或粘贴章节 Markdown 正文\">")
                        .append(WorkbenchController.esc(content)).append("</textarea>")
                        .append("<div style=\"margin-top:8px\"><button class=\"btn secondary\" type=\"submit\">保存人工版本</button></div>")
                        .append("</form></details>");
            }
            if (hasContent) {
                sb.append("<details style=\"margin-top:8px\"><summary>查看当前正文（")
                        .append(esc(str(c.get("wordCount")))).append(" 字）</summary>")
                        .append("<pre style=\"white-space:pre-wrap;word-break:break-word;background:#F7F9FC;border:1px solid #EDF1F8;border-radius:10px;padding:12px;margin:8px 0 0;font:13px/1.7 inherit\">")
                        .append(WorkbenchController.esc(content)).append("</pre></details>");
            }
            List<Map<String, Object>> versions = mapList(c.get("versions"));
            if (!versions.isEmpty()) {
                String currentVersionId = str(c.get("currentVersionId"));
                sb.append("<details style=\"margin-top:8px\"><summary>版本历史（").append(versions.size())
                        .append("）</summary><div class=\"table-wrap\"><table><thead><tr><th>版本</th><th>来源</th>")
                        .append("<th>字数</th><th>说明 / 模型</th><th>时间</th>")
                        .append(canWrite ? "<th>操作</th>" : "").append("</tr></thead><tbody>");
                for (Map<String, Object> v : versions) {
                    String vid = str(v.get("versionId"));
                    sb.append("<tr><td><b>v").append(esc(str(v.get("versionNo")))).append("</b></td><td><span class=\"tag\">")
                            .append(esc(str(v.get("changeLabel")))).append("</span></td><td>")
                            .append(esc(str(v.get("wordCount")))).append("</td><td>");
                    if (!str(v.get("instruction")).isBlank()) {
                        sb.append("<div>").append(esc(cut(str(v.get("instruction")), 120))).append("</div>");
                    }
                    if (!str(v.get("modelSummary")).isBlank()) {
                        sb.append("<div class=\"muted\">").append(esc(str(v.get("modelSummary")))).append("</div>");
                    }
                    if (!str(v.get("preview")).isBlank()) {
                        sb.append("<div class=\"muted\">").append(esc(cut(str(v.get("preview")), 120))).append("</div>");
                    }
                    sb.append("</td><td class=\"muted\">").append(esc(str(v.get("createdAt")))).append("</td>");
                    if (canWrite) {
                        sb.append("<td>");
                        if (!vid.equals(currentVersionId)) {
                            sb.append("<form class=\"inline-form\" method=\"post\" action=\"").append(restoreUrl).append("\">")
                                    .append(csrf(token)).append(hidden("projectId", pid)).append(hidden("subject", subject))
                                    .append(hidden("versionId", vid))
                                    .append("<button class=\"btn ghost small\" type=\"submit\">还原为新版本</button></form>");
                        } else {
                            sb.append("<span class=\"hint\">当前</span>");
                        }
                        sb.append("</td>");
                    }
                    sb.append("</tr>");
                }
                sb.append("</tbody></table></div></details>");
            }
            sb.append("</div>");
        }
        return sb.append("</section>").toString();
    }

    private static String writingCheckCard(Map<String, Object> view, String pid, String subject,
            boolean canWrite, CsrfToken token) {
        List<Map<String, Object>> issues = mapList(view.get("issues"));
        StringBuilder sb = new StringBuilder("<section class=\"card\"><div class=\"card-h\"><h2>一致性自检</h2>")
                .append("<span class=\"hint\">已确认事实覆盖、禁用口吻词（我们/你们）、占位符、字数下限、章节缺失与条款覆盖；每次执行整批替换上次结果</span></div>")
                .append("<div class=\"card-b\">");
        if (canWrite) {
            sb.append("<form class=\"inline-form\" method=\"post\" action=\"/workbench/bid/writing/check\">")
                    .append(csrf(token)).append(hidden("projectId", pid)).append(hidden("subject", subject))
                    .append("<button class=\"btn primary\" type=\"submit\">执行一致性检查</button></form>");
        } else {
            sb.append("<p class=\"hint\">当前角色仅可查看自检结果。</p>");
        }
        if (issues.isEmpty()) {
            sb.append("<p class=\"empty\">尚未执行一致性检查。</p>");
        } else {
            sb.append("<div class=\"table-wrap\"><table><thead><tr><th>严重度</th><th>类型</th><th>问题</th><th>证据 / 位置</th></tr></thead><tbody>");
            for (Map<String, Object> issue : issues) {
                String severity = str(issue.get("severity"));
                sb.append("<tr><td><span class=\"badge ").append(writingSeverityBadgeClass(severity)).append("\">")
                        .append(esc(str(issue.get("severityLabel")))).append("</span></td><td>")
                        .append(esc(str(issue.get("typeLabel")))).append("</td><td>")
                        .append(esc(str(issue.get("issueText")))).append("</td><td class=\"muted\">")
                        .append(esc(str(issue.get("evidence")))).append("</td></tr>");
            }
            sb.append("</tbody></table></div>");
        }
        return sb.append("</div></section>").toString();
    }

    private static String writingCoverageCard(Map<String, Object> view) {
        Map<String, Object> coverage = map(view.get("coverage"));
        List<Map<String, Object>> uncovered = mapList(view.get("uncoveredClauses"));
        StringBuilder sb = new StringBuilder("<section class=\"card\"><div class=\"card-h\"><h2>招标条款覆盖率</h2>")
                .append("<span class=\"hint\">当前正文对启用招标条款关键词的命中情况（复用条款归口底账）</span></div>")
                .append("<div class=\"card-b\"><div class=\"metric-grid\">")
                .append(metricCard("条款覆盖率", str(coverage.get("pct")) + "%", "启用条款关键词命中"))
                .append(metricCard("已覆盖", str(coverage.get("covered")), "命中任一关键词"))
                .append(metricCard("启用条款", str(coverage.get("total")), "条款底账总数"))
                .append("</div>");
        if (uncovered.isEmpty()) {
            sb.append("<p class=\"empty\">全部启用招标条款均在正文命中关键词（或尚未生成正文）。</p>");
        } else {
            int limit = Math.min(uncovered.size(), 60);
            sb.append("<div class=\"table-wrap\"><table><thead><tr><th>条款号</th><th>类别</th><th>招标要求</th><th>定位</th></tr></thead><tbody>");
            for (int i = 0; i < limit; i++) {
                Map<String, Object> row = uncovered.get(i);
                sb.append("<tr><td>").append(esc(str(row.get("code")))).append("</td><td>")
                        .append(esc(str(row.get("categoryLabel")))).append("</td><td><b>")
                        .append(esc(str(row.get("title")))).append("</b><div class=\"muted\">")
                        .append(esc(str(row.get("body")))).append("</div></td><td class=\"muted\">")
                        .append(esc(str(row.get("locator")))).append("</td></tr>");
            }
            sb.append("</tbody></table></div>");
            if (uncovered.size() > limit) {
                sb.append("<p class=\"hint\">共 ").append(uncovered.size()).append(" 条未覆盖，仅展示前 ")
                        .append(limit).append(" 条；完整清单见 HTML 自检报告。</p>");
            }
        }
        return sb.append("</div></section>").toString();
    }

    private static String factBadgeClass(String status) {
        return switch (status == null ? "" : status) {
            case "confirmed" -> "ok";
            case "ignored" -> "muted";
            default -> "warn";
        };
    }

    private static String writingSeverityBadgeClass(String severity) {
        return switch (severity == null ? "" : severity) {
            case "HIGH" -> "bad";
            case "MEDIUM" -> "warn";
            default -> "muted";
        };
    }

    @GetMapping("/materials")
    public String legacyMaterialsRedirect() {
        return "redirect:/workbench/materials";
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
        if (isSupplier(user)) {
            return forbidden(new AccessDeniedException("投标工作台账号仅可访问文档准备与事前审核，不可访问招标工作台评标页面"), user, token);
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
                shell(user, token, "五档结论复核", body, pid),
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
        if (isSupplier(user)) {
            return forbidden(new AccessDeniedException("投标工作台账号仅可访问文档准备与事前审核，不可访问招标工作台评标页面"), user, token);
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
                shell(user, token, "评分测算", body, pid),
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
        if (isSupplier(user)) {
            return forbidden(new AccessDeniedException("投标工作台账号仅可访问文档准备与事前审核，不可访问招标工作台评标页面"), user, token);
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
                shell(user, token, "导出与追溯", body, pid),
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
            requireDocPrep(user);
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
            requireDocPrep(user);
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
            requireDocPrep(user);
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
            requireDocPrep(user);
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
            requireDocPrep(user);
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
                <section class="card" id="bid-upload">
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
        return documentRows(rows, actions, user, token, pid, Map.of(), false);
    }

    private static String documentRows(List<BidDocumentView> rows, boolean actions,
            PilotUserPrincipal user, CsrfToken token, String pid,
            Map<String, Map<String, Object>> analyses, boolean showAnalysis) {
        if (rows.isEmpty()) {
            int cols = (actions ? 4 : 3) + (showAnalysis ? 1 : 0);
            return "<tr><td colspan=\"" + cols + "\" class=\"empty\">暂无文件。可在上方上传并解析，解析完成后在任务看板创建 AI 分析。</td></tr>";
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
            if (showAnalysis) {
                sb.append("<td style=\"white-space:normal;min-width:300px;max-width:560px\">")
                        .append(analysisCell(doc, analyses.get(doc.documentId()), actions))
                        .append("</td>");
            }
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

    private static String analysisCell(BidDocumentView doc, Map<String, Object> analysis, boolean canAnalyze) {
        boolean eligible = analysisEligible(doc);
        StringBuilder sb = new StringBuilder("<div class=\"doc-ai\">");
        if (analysis == null) {
            sb.append("<span class=\"badge muted\">未分析</span>");
            if (canAnalyze && eligible) {
                sb.append("<div style=\"margin-top:6px\"><a class=\"btn secondary small\" href=\"")
                        .append(analysisTaskLink(doc.documentId())).append("\">发起 AI 分析</a></div>");
            }
            sb.append("</div>");
            return sb.toString();
        }
        String taskId = str(analysis.get("taskId"));
        String state = str(analysis.get("state"));
        sb.append("<span class=\"badge ").append(analysisStateClass(state)).append("\">")
                .append(WorkbenchController.esc(analysisStateLabel(state))).append("</span>");
        String summary = analysisSummary(analysis.get("result"));
        if (!summary.isEmpty()) {
            sb.append("<div class=\"evidence\" style=\"margin-top:6px\">")
                    .append(WorkbenchController.esc(cut(summary, 160))).append("</div>");
        }
        if (!taskId.isEmpty()) {
            sb.append("<div style=\"margin-top:6px\"><a class=\"btn secondary small\" href=\"/workbench/tasks/")
                    .append(enc(taskId)).append("\">查看任务</a>");
            if (canAnalyze && eligible) {
                sb.append(" <a class=\"btn secondary small\" href=\"")
                        .append(analysisTaskLink(doc.documentId())).append("\">再次分析</a>");
            }
            sb.append("</div>");
        }
        Object result = analysis.get("result");
        if (result != null) {
            sb.append("<details style=\"margin-top:8px\"><summary>查看 AI 分析结果</summary>")
                    .append("<div class=\"doc-ai-result\" style=\"margin-top:8px;overflow-x:auto\">")
                    .append(WorkbenchController.renderResultHtml(result)).append("</div></details>");
        } else {
            sb.append("<div class=\"muted\" style=\"margin-top:6px\">")
                    .append(WorkbenchController.esc(analysisStateHint(state, str(analysis.get("errorCode")))))
                    .append("</div>");
        }
        sb.append("</div>");
        return sb.toString();
    }

    private static boolean analysisEligible(BidDocumentView doc) {
        return "READY".equals(doc.status()) && "PARSED".equals(doc.parseStatus())
                && (doc.filename() == null || !doc.filename().toLowerCase().endsWith(".xlsx"));
    }

    private static String analysisTaskLink(String documentId) {
        return WorkbenchController.esc("/workbench/tasks?documentId=" + enc(documentId));
    }

    private static String analysisStateClass(String state) {
        return switch (state == null ? "" : state) {
            case "COMPLETED" -> "ok";
            case "FAILED", "TIMEOUT", "CANCELLED" -> "bad";
            case "WAITING_APPROVAL" -> "warn";
            case "RUNNING", "QUEUED", "AUTHORIZED", "CREATED" -> "run";
            default -> "muted";
        };
    }

    private static String analysisStateLabel(String state) {
        return switch (state == null ? "" : state) {
            case "CREATED", "AUTHORIZED", "QUEUED" -> "排队中";
            case "RUNNING" -> "分析中";
            case "WAITING_APPROVAL" -> "待审批";
            case "COMPLETED" -> "已完成";
            case "FAILED" -> "分析失败";
            case "CANCELLED" -> "已取消";
            case "TIMEOUT" -> "已超时";
            default -> state == null || state.isBlank() ? "未知状态" : state;
        };
    }

    private static String analysisStateHint(String state, String errorCode) {
        if ("WAITING_APPROVAL".equals(state)) {
            return "结果待审批通过后写入，请进入任务详情处理审批。";
        }
        if ("FAILED".equals(state) || "TIMEOUT".equals(state) || "CANCELLED".equals(state)) {
            String suffix = errorCode == null || errorCode.isBlank() ? "" : "（" + errorCode + "）";
            return analysisStateLabel(state) + suffix + "，可重新发起分析。";
        }
        return "分析进行中，完成后刷新本页查看结果。";
    }

    private static String analysisSummary(Object result) {
        if (!(result instanceof Map<?, ?> map)) {
            return "";
        }
        String summary = str(map.get("summary")).trim();
        if (summary.isEmpty() && map.get("data") instanceof Map<?, ?> data) {
            summary = str(data.get("summary")).trim();
        }
        return summary;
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
                + "<button class=\"btn secondary small\" type=\"submit\">归口</button></form>";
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
                + "<div class=\"filter-actions\"><button class=\"btn\" type=\"submit\">筛选</button>"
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
                + "<div class=\"filter-actions\"><button class=\"btn\" type=\"submit\">筛选</button>"
                + "<a class=\"btn secondary\" href=\"" + link("/workbench/bid/clauses", null, pid)
                + "\">重置</a></div></form>";
    }

    private static String clauseRows(List<Map<String, Object>> rows, boolean canEdit, CsrfToken token, String pid) {
        if (rows.isEmpty()) {
            return "<tr><td colspan=\"" + (canEdit ? 4 : 3)
                    + "\" class=\"empty\">暂无条款。请先在项目文件页完成解析与归口，或在任务看板运行 AI 分析后继续使用本页。</td></tr>";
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
                    .append("</div><span class=\"tag\">")
                    .append(WorkbenchController.esc(clauseMethodLabel(str(row.get("method")))))
                    .append("</span></td>");
            if (canEdit) {
                sb.append("<td>").append(clauseUpdateForm(clauseId, category, theme,
                        Boolean.TRUE.equals(row.get("enabled")), token, pid)).append("</td>");
            }
            sb.append("</tr>");
        }
        return sb.toString();
    }

    private static String clauseMethodLabel(String method) {
        return switch (method == null ? "" : method) {
            case "ai_analysis" -> "AI分析";
            case "llm_assist" -> "规则+模型";
            case "rule" -> "规则";
            case "manual" -> "人工";
            default -> method == null ? "" : method;
        };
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
                + "<button class=\"btn secondary small\" type=\"submit\">保存</button></form>";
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
                + "<div class=\"filter-actions\"><button class=\"btn\" type=\"submit\">筛选</button>"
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
                .append(metricAccent("识别满分合计", str(summary.get("totalMaxScore")),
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
                    .append("</div></td><td><span class=\"amount\">").append(scoreText(item.get("maxScore")))
                    .append("</span></td><td><span class=\"badge ").append(verdictClass(verdict)).append("\">")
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
        return metricCard(key, value, desc, "");
    }

    private static String metricAccent(String key, String value, String desc) {
        return metricCard(key, value, desc, " accent");
    }

    private static String scoreText(Object value) {
        if (!(value instanceof Number n)) {
            return "未识别";
        }
        double v = n.doubleValue();
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v);
    }

    private static String precheckForm(String pid, List<Map<String, Object>> bidders, String selected,
            String category, CsrfToken token) {
        if (bidders.isEmpty()) {
            return "<p class=\"hint\">还没有带投标人的投标文件：先在「项目文件」上传并选择类型“投标文件/报价清单”、"
                    + "填写投标人全称并完成解析，再回来运行事前审核。</p>";
        }
        StringBuilder subjects = new StringBuilder();
        for (Map<String, Object> bidder : bidders) {
            String subject = String.valueOf(bidder.get("subject"));
            subjects.append("<option value=\"").append(WorkbenchController.esc(subject)).append("\"")
                    .append(subject.equals(selected) ? " selected" : "").append(">")
                    .append(WorkbenchController.esc(subject))
                    .append("（").append(num(bidder.get("docCount"))).append(" 册，已解析 ")
                    .append(num(bidder.get("parsed"))).append(" 册）</option>");
        }
        return "<form class=\"filters\" method=\"post\" action=\"/workbench/bid/precheck/run\">"
                + csrf(token) + hidden("projectId", pid)
                + "<div><label>投标人</label><select name=\"subject\">" + subjects + "</select></div>"
                + "<div><label>要求类别</label><select name=\"category\"><option value=\"\">全部类别</option>"
                + optionsWithEmpty(BidConstants.CATEGORY_CODES, BidConstants.CATEGORY_LABELS, category)
                + "</select></div>"
                + "<div><label>重跑口径</label><label class=\"check\" style=\"margin-top:0\">"
                + "<input type=\"checkbox\" name=\"keepReviewed\" value=\"1\" checked>保留人工复核过的结论</label></div>"
                + "<div class=\"filter-actions\"><button class=\"btn primary\" type=\"submit\">运行事前审核</button></div>"
                + "</form>"
                + "<p class=\"hint\">前提：招标文件已完成条款归口且条款启用；投标文件已解析出文本层。"
                + "A05 按归口类别映射严重度（废标红线→废标阻断，资格/硬性→高风险，格式/编制/评分→一般，技术等→优化），"
                + "未解析文件生成 P01 文件可用性问题。</p>";
    }

    private static String tenderCheckDocForm(String pid, List<Map<String, Object>> docs,
            String selectedId, CsrfToken token) {
        StringBuilder sb = new StringBuilder("<form class=\"form-row\" method=\"get\" action=\"/workbench/bid/tender-check\">")
                .append(hidden("projectId", pid))
                .append("<label>招标文件</label><select name=\"documentId\" aria-label=\"招标文件\">");
        if (docs.isEmpty()) {
            sb.append("<option value=\"\">暂无招标文件</option>");
        }
        for (Map<String, Object> doc : docs) {
            String id = str(doc.get("documentId"));
            sb.append("<option value=\"").append(esc(id)).append("\"")
                    .append(id.equals(selectedId) ? " selected" : "").append(">")
                    .append(esc(str(doc.get("filename"))))
                    .append(" · ").append(esc(str(doc.get("parseStatus"))));
            if (Boolean.TRUE.equals(doc.get("checked"))) {
                sb.append(" · 已按当前清单检查");
            } else if (!str(doc.get("taskState")).isBlank()) {
                sb.append(" · 最近任务").append(esc(str(doc.get("taskState"))));
            }
            sb.append("</option>");
        }
        sb.append("</select><button class=\"btn secondary\" type=\"submit\">切换文件</button></form>");
        return sb.toString();
    }

    private static String tenderCheckRunForm(String pid, Map<String, Object> doc,
            Map<String, Object> checklist, String state, boolean canRunCheck, CsrfToken token) {
        if (doc == null) {
            return "";
        }
        String docId = str(doc.get("documentId"));
        if (checklist == null) {
            return "<p class=\"hint\">当前未启用标注清单，请先到 <a href=\"/checklists\" target=\"_blank\" rel=\"noopener\">标注清单</a> 发布并启用清单。</p>";
        }
        if (!"PARSED".equalsIgnoreCase(str(doc.get("parseStatus")))) {
            return "<p class=\"hint\">招标文件尚未解析完成，请先到「项目文件」完成解析。</p>";
        }
        if ("RUNNING".equals(state)) {
            return "<p class=\"hint\">检查任务正在执行，页面每 5 秒自动刷新；完成后展示合规结论，超时会显示未完成状态并允许重新检查。</p>";
        }
        if (!canRunCheck) {
            return "<p class=\"hint\">当前角色仅可查看检查结果；提交人、管理员可发起检查。</p>";
        }
        String label = "NEED_RUN".equals(state) ? "开始发布前检查" : "按当前清单重新检查";
        return "<form class=\"form-row\" method=\"post\" action=\"/workbench/bid/tender-check/run\">"
                + csrf(token) + hidden("projectId", pid) + hidden("documentId", docId)
                + "<button class=\"btn\" type=\"submit\">" + label + "</button>"
                + "<span class=\"hint\">将创建 AI 分析任务，按当前标注清单逐条判定，并校验分值合计、前后表述一致性等一般逻辑后回写结果。</span></form>";
    }

    private static String tenderCheckStatus(Map<String, Object> view, PilotUserPrincipal user, String pid) {
        String state = str(view.get("state"));
        String label = str(view.get("stateLabel"));
        String message = str(view.get("stateMessage"));
        Map<String, Object> conclusion = map(view.get("conclusion"));
        Map<String, Object> task = view.get("task") instanceof Map<?, ?> tm ? map(tm) : null;
        Map<String, Object> summary = view.get("summary") instanceof Map<?, ?> sm ? map(sm) : null;
        String tone = conclusion.isEmpty()
                ? switch (state) {
                    case "NO_CHECKLIST", "NO_DOCUMENT", "DOCUMENT_NOT_PARSED", "FAILED" -> "bad";
                    case "RUNNING" -> "info";
                    default -> "warn";
                }
                : str(conclusion.get("tone"));
        StringBuilder sb = new StringBuilder("<section class=\"card\"><div class=\"card-h\">")
                .append("<h2>检查结论</h2><span class=\"hint\">")
                .append("READY".equals(state) ? "AI 按标注清单逐条判定及全文一般逻辑校验结论" : esc(state))
                .append("</span></div><div class=\"card-b\">");
        sb.append("<div class=\"banner ").append(tone).append("\"><b>")
                .append(esc(label)).append("</b><span>").append(esc(message)).append("</span></div>");
        if (task != null && !str(task.get("taskId")).isBlank()) {
            sb.append("<p class=\"hint\">最近检查任务：<a href=\"")
                    .append(esc(link("/workbench/tasks/" + str(task.get("taskId")), user, pid)))
                    .append("\" target=\"_blank\" rel=\"noopener\">")
                    .append(esc(str(task.get("taskId")))).append("</a>");
            if (!str(task.get("stateLabel")).isBlank()) {
                sb.append(" · ").append(esc(str(task.get("stateLabel"))));
            }
            if (!str(task.get("errorCode")).isBlank()) {
                sb.append(" · ").append(esc(str(task.get("errorCode"))));
            }
            sb.append("</p>");
        }
        if (summary != null) {
            List<Map<String, Object>> logicList = mapList(view.get("logicIssues"));
            int logicTotal = num(summary.get("logicTotal"));
            int logicSevere = num(summary.get("logicBlocker")) + num(summary.get("logicHigh"));
            if (logicTotal == 0 && !logicList.isEmpty()) {
                logicTotal = logicList.size();
                for (Map<String, Object> row : logicList) {
                    if (num(row.get("severityRank")) >= 3) {
                        logicSevere++;
                    }
                }
            }
            sb.append("<div class=\"metric-grid\">")
                    .append(metricCard("清单条目", summary.get("total"),
                            "未发现 " + str(summary.get("compliant")) + " · 不适用 " + str(summary.get("notApplicable"))))
                    .append(metricCard("违规 / 风险", summary.get("violations"), "判定为存在的禁止或风险情形"))
                    .append(metricCard("一般逻辑问题", logicTotal, "致命 / 严重 " + logicSevere + " 项"))
                    .append(metricCard("待人工复核", summary.get("unjudged"), "模型未判定条目"))
                    .append("</div><div class=\"metric-grid\">");
            for (Map<String, Object> row : mapList(summary.get("bySeverity"))) {
                sb.append(metricCard(str(row.get("label")), row.get("count"), "违规项风险等级"));
            }
            sb.append("</div>");
            if (logicTotal > 0) {
                sb.append("<p class=\"hint\">一般逻辑问题：致命 ").append(num(summary.get("logicBlocker")))
                        .append(" / 严重 ").append(num(summary.get("logicHigh")))
                        .append(" / 一般 ").append(num(summary.get("logicMedium")))
                        .append(" / 建议 ").append(num(summary.get("logicLow")))
                        .append("，已纳入发布前检查结论。</p>");
            }
        }
        return sb.append("</div></section>").toString();
    }

    private static String tenderCheckReport(Map<String, Object> view) {
        Map<String, Object> summary = map(view.get("summary"));
        Map<String, Object> tenderProfile = map(view.get("tenderProfile"));
        List<Map<String, Object>> skippedItems = mapList(view.get("skippedItems"));
        List<Map<String, Object>> violations = mapList(view.get("violations"));
        List<Map<String, Object>> unjudged = mapList(view.get("unjudged"));
        List<Map<String, Object>> compliant = mapList(view.get("compliant"));
        List<Map<String, Object>> notApplicable = mapList(view.get("notApplicable"));
        List<Map<String, Object>> logicIssues = mapList(view.get("logicIssues"));
        Map<String, Object> logicSummary = map(view.get("logicSummary"));
        List<Map<String, Object>> byCategory = mapList(view.get("byCategory"));
        StringBuilder sb = new StringBuilder();
        if (!tenderProfile.isEmpty()) {
            sb.append("<section class=\"card\"><div class=\"card-h\"><h2>招标文件关键信息与清单匹配</h2>")
                    .append("<span class=\"hint\">先按招标类型等关键信息筛选，只核验相关清单项</span></div>")
                    .append("<div class=\"card-b\">");
            appendTenderProfileTag(sb, "招标类型", str(tenderProfile.get("tenderType")));
            appendTenderProfileTag(sb, "采购类别", str(tenderProfile.get("procurementCategory")));
            appendTenderProfileTag(sb, "评审方法", str(tenderProfile.get("evaluationMethod")));
            appendTenderProfileTag(sb, "项目名称", str(tenderProfile.get("projectName")));
            appendTenderProfileTag(sb, "预算/限价", str(tenderProfile.get("budget")));
            sb.append("<p class=\"hint\">共匹配 ").append(esc(str(summary.get("total"))))
                    .append(" 条相关清单项进行核验；未纳入 ").append(esc(str(summary.get("skipped"))))
                    .append(" 条不相关清单项，不参与判定");
            int sourceTotal = num(summary.get("sourceTotal"));
            if (sourceTotal > 0) {
                sb.append("（清单全集 ").append(sourceTotal).append(" 条）");
            }
            sb.append("。</p>");
            if (!str(tenderProfile.get("matchingBasis")).isBlank()) {
                sb.append("<p class=\"muted\">匹配依据：").append(esc(str(tenderProfile.get("matchingBasis"))))
                        .append("</p>");
            }
            sb.append("</div></section>");
        }
        if (!byCategory.isEmpty()) {
            sb.append("<section class=\"card\"><div class=\"card-h\"><h2>清单分组概况</h2>")
                    .append("<span class=\"hint\">按标注清单审核维度统计</span></div><div class=\"card-b\">");
            for (Map<String, Object> row : byCategory) {
                sb.append("<span class=\"tag\">").append(esc(str(row.get("label"))))
                        .append(" · 违规 ").append(esc(str(row.get("violations"))))
                        .append(" / 待判 ").append(esc(str(row.get("unjudged"))))
                        .append(" / 共 ").append(esc(str(row.get("total")))).append("</span> ");
            }
            sb.append("</div></section>");
        }
        sb.append("<section class=\"card\"><div class=\"card-h\"><h2>违规 / 风险项（")
                .append(violations.size()).append("）</h2><span class=\"hint\">")
                .append("按风险等级排序，原文定位可追溯招标文件证据</span></div>");
        if (violations.isEmpty()) {
            sb.append("<div class=\"card-b\"><p class=\"empty\">未发现标注清单中的禁止或风险情形。</p></div>");
        } else {
            sb.append("<div class=\"table-wrap\"><table><thead><tr><th>风险等级</th><th>分组 / 条款</th>")
                    .append("<th>问题与判定依据</th><th>原文定位</th><th>整改建议</th></tr></thead><tbody>");
            for (Map<String, Object> row : violations) {
                sb.append("<tr><td><span class=\"badge ")
                        .append(severityBadgeClass(str(row.get("severity")))).append("\">")
                        .append(esc(str(row.get("severityLabel")))).append("</span></td>")
                        .append("<td><span class=\"tag\">").append(esc(str(row.get("clause"))))
                        .append("</span><div class=\"muted\">").append(esc(str(row.get("group"))))
                        .append("</div><div class=\"muted\">").append(esc(str(row.get("categoryLabel"))))
                        .append("</div></td><td style=\"white-space:normal;max-width:360px\"><b>")
                        .append(esc(str(row.get("issue")))).append("</b>");
                if (!str(row.get("basis")).isBlank()) {
                    sb.append("<div class=\"muted\">").append(esc(str(row.get("basis")))).append("</div>");
                }
                if (!str(row.get("note")).isBlank()) {
                    sb.append("<div class=\"evidence\">").append(esc(str(row.get("note")))).append("</div>");
                }
                sb.append("</td><td style=\"white-space:normal;max-width:300px\">");
                if (!str(row.get("evidenceText")).isBlank()) {
                    sb.append("<div class=\"evidence\">").append(esc(str(row.get("evidenceText")))).append("</div>");
                } else {
                    sb.append("<span class=\"muted\">未提供原文定位</span>");
                }
                sb.append("</td><td style=\"white-space:normal;max-width:320px\">");
                if (!str(row.get("advice")).isBlank()) {
                    sb.append(esc(str(row.get("advice"))));
                } else {
                    sb.append("<span class=\"muted\">—</span>");
                }
                sb.append("</td></tr>");
            }
            sb.append("</tbody></table></div>");
        }
        sb.append("</section>");
        sb.append("<section class=\"card\"><div class=\"card-h\"><h2>一般逻辑校验（")
                .append(logicIssues.size()).append("）</h2><span class=\"hint\">")
                .append("独立于标注清单，交叉比对全文的分值合计、前后表述、日期金额、程序评审与引用定义")
                .append("</span></div>");
        if (logicIssues.isEmpty()) {
            sb.append("<div class=\"card-b\"><p class=\"empty\">已完成全文一般逻辑校验，未发现分值合计错误、前后表述矛盾等明显逻辑问题。</p></div>");
        } else {
            int logicSevere = num(logicSummary.get("blocker")) + num(logicSummary.get("high"));
            sb.append("<div class=\"card-b\"><p class=\"hint\">共发现 ").append(logicIssues.size())
                    .append(" 项一般逻辑问题，其中致命/严重 ").append(logicSevere)
                    .append(" 项，已纳入发布前检查结论；请对照多处原文证据核实。</p></div>")
                    .append("<div class=\"table-wrap\"><table><thead><tr><th>风险等级</th><th>问题类型</th>")
                    .append("<th>逻辑问题与判断依据</th><th>原文证据（多处比对）</th><th>修改建议</th></tr></thead><tbody>");
            for (Map<String, Object> row : logicIssues) {
                String title = str(row.get("title"));
                String description = str(row.get("description"));
                sb.append("<tr><td><span class=\"badge ")
                        .append(severityBadgeClass(str(row.get("severity")))).append("\">")
                        .append(esc(str(row.get("severityLabel")))).append("</span></td><td><span class=\"tag\">")
                        .append(esc(str(row.get("type")))).append("</span><div class=\"muted\">")
                        .append(esc(str(row.get("issueId")))).append("</div></td>")
                        .append("<td style=\"white-space:normal;max-width:360px\"><b>").append(esc(title)).append("</b>");
                if (!description.isBlank() && !description.equals(title)) {
                    sb.append("<div class=\"muted\">").append(esc(description)).append("</div>");
                }
                if (!str(row.get("basis")).isBlank()) {
                    sb.append("<div class=\"muted\">判断依据：").append(esc(str(row.get("basis")))).append("</div>");
                }
                sb.append("</td><td style=\"white-space:normal;max-width:340px\">");
                List<Map<String, Object>> evidence = mapList(row.get("evidence"));
                if (!evidence.isEmpty()) {
                    for (Map<String, Object> ev : evidence) {
                        String evidenceText = str(ev.get("text"));
                        if (evidenceText.isBlank()) {
                            StringBuilder built = new StringBuilder();
                            if (!str(ev.get("section")).isBlank()) {
                                built.append(str(ev.get("section")));
                            }
                            if (!str(ev.get("page")).isBlank()) {
                                built.append(built.length() > 0 ? " · " : "").append("P")
                                        .append(str(ev.get("page")));
                            }
                            if (!str(ev.get("quote")).isBlank()) {
                                built.append(built.length() > 0 ? "：" : "").append(str(ev.get("quote")));
                            }
                            evidenceText = built.toString();
                        }
                        if (!evidenceText.isBlank()) {
                            sb.append("<div class=\"evidence\">").append(esc(evidenceText)).append("</div>");
                        }
                    }
                } else if (!str(row.get("evidenceText")).isBlank()) {
                    sb.append("<div class=\"evidence\">").append(esc(str(row.get("evidenceText")))).append("</div>");
                } else {
                    sb.append("<span class=\"muted\">未提供原文定位</span>");
                }
                sb.append("</td><td style=\"white-space:normal;max-width:300px\">");
                if (!str(row.get("suggestion")).isBlank()) {
                    sb.append(esc(str(row.get("suggestion"))));
                } else {
                    sb.append("<span class=\"muted\">—</span>");
                }
                sb.append("</td></tr>");
            }
            sb.append("</tbody></table></div>");
        }
        sb.append("</section>");
        if (!unjudged.isEmpty()) {
            sb.append("<section class=\"card\"><div class=\"card-h\"><h2>未判定条目（")
                    .append(unjudged.size()).append("）</h2><span class=\"hint\">模型未给出结论，需人工复核</span>")
                    .append("</div><div class=\"table-wrap\"><table><thead><tr><th>分组 / 条款</th>")
                    .append("<th>清单条目内容</th><th>判定</th><th>说明</th></tr></thead><tbody>");
            for (Map<String, Object> row : unjudged) {
                sb.append("<tr><td><span class=\"tag\">").append(esc(str(row.get("clause"))))
                        .append("</span><div class=\"muted\">").append(esc(str(row.get("group"))))
                        .append("</div></td><td style=\"white-space:normal;max-width:480px\">")
                        .append(esc(str(row.get("content")))).append("</td><td>")
                        .append("<span class=\"badge warn\">未判定</span></td><td>")
                        .append(esc(str(row.get("note")))).append("</td></tr>");
            }
            sb.append("</tbody></table></div></section>");
        }
        if (!compliant.isEmpty() || !notApplicable.isEmpty()) {
            sb.append("<section class=\"card\"><details><summary style=\"cursor:pointer;font-weight:600\">")
                    .append("未发现 / 不适用明细（未发现 ").append(compliant.size())
                    .append("，不适用 ").append(notApplicable.size()).append("）</summary>")
                    .append("<div class=\"table-wrap\" style=\"margin-top:12px\"><table><thead><tr>")
                    .append("<th>分组 / 条款</th><th>清单条目内容</th><th>判定</th><th>说明</th>")
                    .append("</tr></thead><tbody>");
            for (Map<String, Object> row : compliant) {
                sb.append(tenderCheckPassiveRow(row));
            }
            for (Map<String, Object> row : notApplicable) {
                sb.append(tenderCheckPassiveRow(row));
            }
            sb.append("</tbody></table></div></details></section>");
        }
        if (!skippedItems.isEmpty()) {
            sb.append("<section class=\"card\"><details><summary style=\"cursor:pointer;font-weight:600\">")
                    .append("未纳入本次检查的清单项（").append(skippedItems.size()).append("）</summary>")
                    .append("<div class=\"table-wrap\" style=\"margin-top:12px\"><table><thead><tr>")
                    .append("<th>分组 / 条款</th><th>清单条目内容</th><th>说明</th></tr></thead><tbody>");
            for (Map<String, Object> row : skippedItems) {
                sb.append("<tr><td><span class=\"tag\">").append(esc(str(row.get("clause"))))
                        .append("</span><div class=\"muted\">").append(esc(str(row.get("group"))))
                        .append("</div></td><td style=\"white-space:normal;max-width:520px\">")
                        .append(esc(str(row.get("content"))))
                        .append("</td><td><span class=\"badge muted\">未纳入（不相关）</span></td></tr>");
            }
            sb.append("</tbody></table></div></details></section>");
        }
        int sourceTotal = num(summary.get("sourceTotal"));
        int skipped = num(summary.get("skipped"));
        sb.append("<p class=\"hint\">").append("共判定 ").append(esc(str(summary.get("judged"))))
                .append(" / ").append(esc(str(summary.get("total")))).append(" 条（判定率 ")
                .append(esc(percentText(doubleValue(summary.get("judgedRate")) * 100)))
                .append("）");
        if (sourceTotal > 0) {
            sb.append("；清单全集 ").append(sourceTotal).append(" 条，未纳入 ").append(skipped)
                    .append(" 条不相关项");
        }
        sb.append("；一般逻辑问题 ").append(logicIssues.size()).append(" 项");
        sb.append("。AI 判定结论仅供参考，发布前仍需业务/合规人员复核。</p>");
        return sb.toString();
    }

    private static void appendTenderProfileTag(StringBuilder sb, String label, String value) {
        if (!value.isBlank()) {
            sb.append("<span class=\"tag\">").append(esc(label)).append("：").append(esc(value))
                    .append("</span> ");
        }
    }

    private static String tenderCheckPassiveRow(Map<String, Object> row) {
        String verdict = str(row.get("verdict"));
        String badge = switch (verdict) {
            case "na" -> "<span class=\"badge muted\">不适用</span>";
            default -> "<span class=\"badge ok\">未发现</span>";
        };
        return "<tr><td><span class=\"tag\">" + esc(str(row.get("clause"))) + "</span><div class=\"muted\">"
                + esc(str(row.get("group"))) + "</div></td><td style=\"white-space:normal;max-width:500px\">"
                + esc(str(row.get("content"))) + "</td><td>" + badge + "</td><td>"
                + esc(str(row.get("note"))) + "</td></tr>";
    }

    private static String percentText(double percent) {
        return new java.text.DecimalFormat("0.0").format(percent) + "%";
    }

    private static double doubleValue(Object value) {
        if (value instanceof Number n) {
            return n.doubleValue();
        }
        try {
            return value == null ? 0 : Double.parseDouble(String.valueOf(value));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String precheckSummary(Map<String, Object> matrix) {
        Map<String, Object> summary = map(matrix.get("summary"));
        Object bySeverity = matrix.get("bySeverity");
        StringBuilder sb = new StringBuilder("<div class=\"metric-grid\">")
                .append(metricCard("要求条款", summary.get("clausesTotal"), "统一条款归口底账"))
                .append(metricCard("已检查", summary.get("checked"), "已有 A05 条款结论"))
                .append(metricCard("待检查", summary.get("pending"), "尚未覆盖的启用条款"))
                .append(metricCard("待复核", summary.get("pendingReview"), "open 状态结论"))
                .append("</div><div class=\"metric-grid\">");
        String[][] sevMeta = {
                {"BLOCKER", "废标红线类问题，优先处理"},
                {"HIGH", "资格/硬性响应/文件可用性"},
                {"MEDIUM", "格式/编制/评分项覆盖"},
                {"LOW", "技术建议与优化项"}};
        for (String[] meta : sevMeta) {
            sb.append(metricCard(BidConstants.SEVERITY_LABELS.get(meta[0]),
                    String.valueOf(BidPrecheckPolicy.severityCount(bySeverity, meta[0])), meta[1]));
        }
        sb.append("</div>");
        return sb.toString();
    }

    private static String precheckMatrixCard(Map<String, Object> matrix, boolean canReview,
            CsrfToken token, String pid, String subject) {
        List<Map<String, Object>> rows = mapList(matrix.get("rows"));
        int cols = canReview ? 7 : 6;
        StringBuilder sb = new StringBuilder("<section class=\"card\"><div class=\"card-h\">")
                .append("<h2>投标响应矩阵（招标要求 × 响应结论）</h2><span class=\"hint\">")
                .append(esc(str(matrix.get("method")))).append("</span></div>")
                .append("<div class=\"table-wrap\"><table><thead><tr><th>招标要求</th><th>归口 / 主题</th>")
                .append("<th>响应结论</th><th>严重度</th><th>响应证据 / 修改建议</th><th>状态</th>")
                .append(canReview ? "<th>复核</th>" : "").append("</tr></thead><tbody>");
        if (rows.isEmpty()) {
            sb.append("<tr><td colspan=\"").append(cols)
                    .append("\" class=\"empty\">暂无启用招标条款：请先在「项目文件」解析招标文件并完成条款归口。</td></tr>");
        }
        for (Map<String, Object> row : rows) {
            String verdict = str(row.get("verdict"));
            String findingId = str(row.get("findingId"));
            String status = str(row.get("status"));
            sb.append("<tr><td style=\"white-space:normal;max-width:340px\"><div>");
            if (!str(row.get("code")).isBlank()) {
                sb.append("<span class=\"tag\">").append(esc(str(row.get("code")))).append("</span> ");
            }
            sb.append("<b>").append(esc(str(row.get("title")))).append("</b></div>")
                    .append("<div class=\"evidence\">").append(esc(str(row.get("body")))).append("</div>")
                    .append("<div class=\"muted\">").append(esc(str(row.get("locator")))).append("</div></td><td>")
                    .append("<span class=\"badge run\">").append(esc(str(row.get("categoryLabel")))).append("</span>")
                    .append("<div class=\"muted\">").append(esc(str(row.get("themeLabel")))).append("</div></td><td>")
                    .append("<span class=\"badge ").append(verdictClass(verdict)).append("\">")
                    .append(esc(str(row.get("verdictLabel")))).append("</span>");
            if (!findingId.isBlank()) {
                sb.append("<div class=\"muted\"><span class=\"tag\">")
                        .append(esc(str(row.get("checkCode")))).append("</span></div>");
            }
            sb.append("</td><td><span class=\"badge ").append(severityBadgeClass(str(row.get("severity"))))
                    .append("\">").append(esc(str(row.get("severityLabel")))).append("</span></td>")
                    .append("<td style=\"white-space:normal;max-width:440px\">");
            if (!str(row.get("evidence")).isBlank()) {
                sb.append("<div class=\"evidence\">").append(esc(str(row.get("evidence")))).append("</div>");
            }
            if (!str(row.get("limitation")).isBlank()) {
                sb.append("<div class=\"muted\">").append(esc(str(row.get("limitation")))).append("</div>");
            }
            if (!str(row.get("suggestion")).isBlank()) {
                sb.append("<div><b>修改建议：</b>").append(esc(str(row.get("suggestion")))).append("</div>");
            }
            sb.append("</td><td>");
            if (findingId.isBlank()) {
                sb.append("<span class=\"badge muted\">").append(esc(str(row.get("statusLabel"))))
                        .append("</span>");
            } else {
                sb.append(findingStatus(status));
            }
            sb.append("</td>");
            if (canReview) {
                sb.append("<td>");
                if (!findingId.isBlank()) {
                    sb.append(precheckReviewForm(findingId, status, token, pid, subject));
                }
                sb.append("</td>");
            }
            sb.append("</tr>");
        }
        sb.append("</tbody></table></div></section>");
        return sb.toString();
    }

    private static String precheckDocIssuesCard(List<Map<String, Object>> docIssues, boolean canReview,
            CsrfToken token, String pid, String subject) {
        if (docIssues.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("<section class=\"card\"><div class=\"card-h\">")
                .append("<h2>文件可用性问题（P01）</h2><span class=\"hint\">未解析成功的投标/报价文件未进入 A05 证据池</span>")
                .append("</div><div class=\"table-wrap\"><table><thead><tr><th>文件</th><th>结论 / 严重度</th>")
                .append("<th>证据</th><th>修改建议</th><th>状态</th>")
                .append(canReview ? "<th>复核</th>" : "").append("</tr></thead><tbody>");
        for (Map<String, Object> row : docIssues) {
            String findingId = str(row.get("findingId"));
            String status = str(row.get("status"));
            sb.append("<tr><td><span class=\"tag\">").append(esc(shortId(str(row.get("documentId")))))
                    .append("</span></td><td><span class=\"badge ").append(verdictClass(str(row.get("verdict"))))
                    .append("\">").append(esc(str(row.get("verdictLabel")))).append("</span> <span class=\"badge ")
                    .append(severityBadgeClass(str(row.get("severity")))).append("\">")
                    .append(esc(str(row.get("severityLabel")))).append("</span></td><td style=\"white-space:normal;max-width:420px\">")
                    .append(esc(str(row.get("evidence")))).append("</td><td style=\"white-space:normal;max-width:340px\">")
                    .append(esc(str(row.get("suggestion")))).append("</td><td>")
                    .append(findingStatus(status)).append("</td>");
            if (canReview) {
                sb.append("<td>").append(findingId.isBlank() ? ""
                        : precheckReviewForm(findingId, status, token, pid, subject)).append("</td>");
            }
            sb.append("</tr>");
        }
        sb.append("</tbody></table></div></section>");
        return sb.toString();
    }

    private static String precheckReviewForm(String findingId, String status, CsrfToken token,
            String pid, String subject) {
        return "<form class=\"form-row\" method=\"post\" action=\"/workbench/bid/precheck/findings/"
                + enc(findingId) + "/review\">" + csrf(token) + hidden("projectId", pid)
                + hidden("subject", subject)
                + "<select name=\"status\" aria-label=\"复核状态\">" + statusOptions(status) + "</select>"
                + "<input type=\"text\" name=\"note\" placeholder=\"复核意见\" style=\"width:110px\">"
                + "<button class=\"btn secondary small\" type=\"submit\">记录</button></form>";
    }

    private static String severityBadgeClass(String severity) {
        return switch (severity == null ? "" : severity) {
            case "BLOCKER" -> "bad";
            case "HIGH" -> "warn";
            case "MEDIUM" -> "run";
            case "LOW" -> "muted";
            default -> "muted";
        };
    }

    private static String writingSeveritySummaryText(Object bySeverity) {
        Map<?, ?> counts = bySeverity instanceof Map<?, ?> m ? m : Map.of();
        return "高 " + writingSeverityCount(counts.get("HIGH")) + " / 中 "
                + writingSeverityCount(counts.get("MEDIUM")) + " / 低 "
                + writingSeverityCount(counts.get("LOW"));
    }

    private static int writingSeverityCount(Object value) {
        return value instanceof Number n ? n.intValue() : 0;
    }

    private static String severitySummaryText(Object bySeverity) {
        StringBuilder sb = new StringBuilder();
        for (String sev : BidConstants.SEVERITIES) {
            if (sb.length() > 0) {
                sb.append(" / ");
            }
            sb.append(BidConstants.SEVERITY_LABELS.get(sev)).append(" ")
                    .append(BidPrecheckPolicy.severityCount(bySeverity, sev));
        }
        return sb.toString();
    }

    private static String precheckNotice(Map<String, Object> result) {
        return "事前审核完成：条款 " + num(result.get("clausesChecked")) + " 条，文件可用性问题 "
                + num(result.get("documentIssues")) + " 条（"
                + severitySummaryText(result.get("bySeverity")) + "）";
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
                + "<button class=\"btn secondary small\" type=\"submit\">记录</button></form>";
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
                + "<button class=\"btn secondary small\" type=\"submit\">重建索引</button></form>";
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

    @GetMapping("/workflow")
    public ResponseEntity<String> workflowPage(
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam(value = "flowId", required = false) String flowId,
            @AuthenticationPrincipal PilotUserPrincipal user, CsrfToken token, Model model) {
        String pid;
        try {
            pid = requireProject(user, projectId);
        } catch (AccessDeniedException e) {
            return forbidden(e, user, token);
        }
        if (isSupplier(user)) {
            return forbidden(new AccessDeniedException("投标工作台账号仅可访问文档准备与事前审核，不可访问招标工作台评标页面"), user, token);
        }
        List<String> subjects = new ArrayList<>();
        for (Map<String, Object> row : mapList(reviews.bidderList(user.tenantId(), pid).get("bidders"))) {
            if (num(row.get("parsed")) > 0 && num(row.get("blocks")) > 0) {
                String subject = trim(str(row.get("subject")));
                if (subject != null && !subjects.contains(subject)) {
                    subjects.add(subject);
                }
            }
        }
        List<Map<String, Object>> flowRows = mapList(flows.list(user, pid, 100).get("flows"));
        List<Map<String, Object>> templates = new ArrayList<>();
        Map<String, Object> templateListResp = flows.listTemplates(user);
        if (templateListResp != null) {
            templates = mapList(templateListResp.get("templates"));
        }
        String selectedId = trim(flowId);
        if (selectedId == null && !flowRows.isEmpty()) {
            selectedId = trim(str(flowRows.get(0).get("flowId")));
        }
        Map<String, Object> detail = null;
        String detailError = null;
        if (selectedId != null) {
            try {
                Map<String, Object> loaded = flows.get(user, selectedId);
                if (!pid.equals(str(loaded.get("projectId")))) {
                    detailError = "该评标流程不属于当前项目";
                } else {
                    detail = loaded;
                }
            } catch (RuntimeException e) {
                detailError = WorkbenchController.message(e);
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append("<div class=\"page-head\"><div><h1>评标流程</h1>")
                .append("<p class=\"sub\">参照 BBMG 九个数字员工五阶段编排：extract → tender → bid_parse → scoring → report；tender 完成后暂停等待人工确认评分表。</p></div>")
                .append("<div class=\"right\"><a class=\"btn\" href=\"")
                .append(esc(link("/workbench/bid/workflow", user, pid))).append("\">刷新</a>")
                .append("<a class=\"btn secondary\" href=\"")
                .append(esc(link("/workbench/bid/documents", user, pid))).append("\">项目文件</a></div></div>")
                .append(WorkbenchController.banners(model))
                .append(tabs("workflow", user, pid));

        int activeCount = 0;
        int awaitingCount = 0;
        int completedCount = 0;
        for (Map<String, Object> row : flowRows) {
            String st = str(row.get("status"));
            if (BidEvalFlow.RUNNING.equals(st)) {
                activeCount++;
            } else if (BidEvalFlow.AWAITING_RUBRIC.equals(st)) {
                awaitingCount++;
            } else if (BidEvalFlow.COMPLETED.equals(st)) {
                completedCount++;
            }
        }
        sb.append("<div class=\"metric-grid\">")
                .append(metricCard("评标流程", flowRows.size(), "当前项目全部流程"))
                .append(metricCard("执行中 / 待确认", activeCount + awaitingCount,
                        "执行中 " + activeCount + " · 待确认 " + awaitingCount))
                .append(metricCard("已完成", completedCount, "已生成评标报告"))
                .append(metricCard("可评投标人", subjects.size(), "已解析投标文件的投标人"))
                .append("</div>");

        sb.append("<div class=\"banner info\"><span>流程模板（五阶段骨架、数字员工启停、单步超时、评分项上限）由管理端维护");
        if ("ADMIN".equals(user.role())) {
            sb.append("：<a href=\"/workbench/settings/flow-templates\">前往管理端 › 流程模板</a>");
        } else {
            sb.append("，如需调整请联系管理员");
        }
        sb.append("；发起流程时可在下方选择模板，创建时会快照模板配置。</span></div>");
        if (canPrep(user)) {
            sb.append(workflowCreateCard(pid, user, subjects, token, templates));
        }
        sb.append(workflowListCard(flowRows, selectedId, user, pid));
        if (detailError != null) {
            sb.append("<div class=\"banner bad\">").append(esc(detailError)).append("</div>");
        }
        if (detail != null) {
            sb.append(workflowDetail(pid, detail, user, token));
        }
        sb.append("<script src=\"/workbench-flow.js\" defer></script>");
        return WorkbenchController.html(WorkbenchController.page(
                shell(user, token, "评标流程", sb.toString(), pid),
                WorkbenchController.values()));
    }

    @PostMapping("/workflow")
    public String createWorkflow(
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam(value = "name", required = false) String name,
            @RequestParam(value = "subject", required = false) String subject,
            @RequestParam(value = "maxItems", required = false) String maxItems,
            @RequestParam(value = "templateId", required = false) String templateId,
            @AuthenticationPrincipal PilotUserPrincipal user,
            RedirectAttributes redirect) {
        String pid = null;
        try {
            pid = requireProject(user, projectId);
            requirePrep(user);
            Integer max = null;
            String maxText = trim(maxItems);
            if (maxText != null) {
                try {
                    max = Integer.valueOf(maxText);
                } catch (NumberFormatException e) {
                    throw BidEvalFlowException.badRequest("FLOW_RUBRIC_INVALID", "评分项上限须为 1-30 的整数");
                }
                if (max < 1 || max > 30) {
                    throw BidEvalFlowException.badRequest("FLOW_RUBRIC_INVALID", "评分项上限须为 1-30 的整数");
                }
            }
            String subjectText = trim(subject);
            List<String> subjects = subjectText == null ? null : List.of(subjectText);
            Map<String, Object> created = flows.create(user,
                    new CreateFlowRequest(pid, trim(name), subjects, max, trim(templateId)));
            redirect.addFlashAttribute("notice", "评标流程已创建并开始执行：" + created.get("flowId"));
            return "redirect:" + redirectPath(
                    "/workbench/bid/workflow?flowId=" + enc(str(created.get("flowId"))), user, pid);
        } catch (RuntimeException e) {
            redirect.addFlashAttribute("error", WorkbenchController.message(e));
            return "redirect:" + redirectPath("/workbench/bid/workflow", user, pid);
        }
    }

    @PostMapping("/workflow/{flowId}/rubric")
    public String confirmWorkflowRubric(
            @PathVariable String flowId,
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam(value = "itemId", required = false) List<String> itemIds,
            @RequestParam(value = "itemName", required = false) List<String> itemNames,
            @RequestParam(value = "itemCriteria", required = false) List<String> itemCriterias,
            @RequestParam(value = "itemMaxScore", required = false) List<String> itemScores,
            @RequestParam(value = "itemKind", required = false) List<String> itemKinds,
            @RequestParam(value = "gateClauseId", required = false) List<String> gateIds,
            @RequestParam(value = "gateText", required = false) List<String> gateTexts,
            @RequestParam(value = "gateCategory", required = false) List<String> gateCategories,
            @AuthenticationPrincipal PilotUserPrincipal user,
            RedirectAttributes redirect) {
        String pid = null;
        try {
            pid = requireProject(user, projectId);
            requireInternal(user);
            List<RubricItemInput> items = new ArrayList<>();
            int itemCount = maxSize(itemIds, itemNames, itemCriterias, itemScores, itemKinds);
            for (int i = 0; i < itemCount; i++) {
                String id = trim(at(itemIds, i));
                String itemName = trim(at(itemNames, i));
                String criteria = trim(at(itemCriterias, i));
                String scoreText = trim(at(itemScores, i));
                String kind = trim(at(itemKinds, i));
                if (id == null && itemName == null && criteria == null && scoreText == null && kind == null) {
                    continue;
                }
                Double score = null;
                if (scoreText != null) {
                    try {
                        score = Double.valueOf(scoreText);
                    } catch (NumberFormatException e) {
                        throw BidEvalFlowException.badRequest("FLOW_RUBRIC_INVALID",
                                "第 " + (items.size() + 1) + " 个评分项的满分须为数字");
                    }
                }
                items.add(new RubricItemInput(id, itemName, criteria, kind, score, null));
            }
            List<GateClauseInput> gates = new ArrayList<>();
            int gateCount = maxSize(gateIds, gateTexts, gateCategories);
            for (int i = 0; i < gateCount; i++) {
                String id = trim(at(gateIds, i));
                String text = trim(at(gateTexts, i));
                String category = trim(at(gateCategories, i));
                if (id == null && text == null && category == null) {
                    continue;
                }
                gates.add(new GateClauseInput(id, text, category));
            }
            flows.confirmRubric(user, flowId, new ConfirmRubricRequest(items, gates));
            redirect.addFlashAttribute("notice", "评分表已确认，流程继续执行 bid_parse → scoring → report");
        } catch (RuntimeException e) {
            redirect.addFlashAttribute("error", WorkbenchController.message(e));
        }
        return "redirect:" + redirectPath("/workbench/bid/workflow?flowId=" + enc(flowId), user, pid);
    }

    @PostMapping("/workflow/{flowId}/cancel")
    public String cancelWorkflow(
            @PathVariable String flowId,
            @RequestParam(value = "projectId", required = false) String projectId,
            @AuthenticationPrincipal PilotUserPrincipal user,
            RedirectAttributes redirect) {
        String pid = null;
        try {
            pid = requireProject(user, projectId);
            requireInternal(user);
            flows.cancel(user, flowId);
            redirect.addFlashAttribute("notice", "评标流程已取消：" + flowId);
        } catch (RuntimeException e) {
            redirect.addFlashAttribute("error", WorkbenchController.message(e));
        }
        return "redirect:" + redirectPath("/workbench/bid/workflow?flowId=" + enc(flowId), user, pid);
    }

    private static String esc(String value) {
        return WorkbenchController.esc(value);
    }

    private static String metricCard(String label, Object value, String hint) {
        return metricCard(label, value, hint, "");
    }

    private static String metricCard(String label, Object value, String hint, String valueClass) {
        return "<div class=\"metric\"><div class=\"k\">" + esc(label) + "</div><div class=\"v"
                + valueClass + "\">" + esc(str(value)) + "</div><div class=\"d\">" + esc(hint) + "</div></div>";
    }

    private static String workflowCreateCard(String pid, PilotUserPrincipal user,
            List<String> subjects, CsrfToken token, List<Map<String, Object>> templates) {
        StringBuilder opts = new StringBuilder();
        opts.append("<option value=\"\">全部已解析投标人</option>");
        for (String subject : subjects) {
            opts.append("<option value=\"").append(esc(subject)).append("\">")
                    .append(esc(subject)).append("</option>");
        }
        StringBuilder tplOpts = new StringBuilder();
        tplOpts.append("<option value=\"default\">BBMG 标准五阶段（默认）</option>");
        for (Map<String, Object> tpl : templates) {
            String id = str(tpl.get("templateId"));
            if (id == null || id.isBlank() || "default".equals(id)) {
                continue;
            }
            tplOpts.append("<option value=\"").append(esc(id)).append("\">")
                    .append(esc(str(tpl.get("name")))).append("</option>");
        }
        return "<section class=\"card\"><div class=\"card-h\"><h2>发起评标流程</h2>"
                + "<span class=\"hint\">按所选流程模板快照执行：创建时锁定启停的数字员工、单步超时与评分项上限，后续修改模板不影响已创建流程</span></div>"
                + "<div class=\"card-b\"><form class=\"inline-form\" method=\"post\" action=\"/workbench/bid/workflow\">"
                + csrf(token) + hidden("projectId", pid)
                + "<label for=\"wf-name\">流程名称</label><input id=\"wf-name\" type=\"text\" name=\"name\" placeholder=\"留空默认：标书评标流程 · 项目名\">"
                + "<label for=\"wf-subject\">参评投标人</label><select id=\"wf-subject\" name=\"subject\">"
                + opts + "</select>"
                + "<label for=\"wf-template\">流程模板</label><select id=\"wf-template\" name=\"templateId\">"
                + tplOpts + "</select>"
                + "<label for=\"wf-max\">评分项上限</label><input id=\"wf-max\" type=\"text\" name=\"maxItems\" placeholder=\"跟随模板\" style=\"max-width:110px\">"
                + "<button class=\"btn primary\" type=\"submit\">创建并开始评标</button></form>"
                + "<p class=\"hint\">创建后立即异步执行；extract 与 tender 完成后流程进入“待确认评分表”，由提交人 / 审批人 / 管理员确认或编辑评分表后继续评分。</p>"
                + "</div></section>";
    }

    private static String workflowListCard(List<Map<String, Object>> rows, String selectedId,
            PilotUserPrincipal user, String pid) {
        StringBuilder sb = new StringBuilder();
        sb.append("<section class=\"card\"><div class=\"card-h\"><h2>流程列表</h2>")
                .append("<span class=\"hint\">按创建时间倒序；点击“查看”在下方展开阶段进度、评分表、评分结果与事件</span></div>")
                .append("<div class=\"table-wrap\"><table><thead><tr><th>流程</th><th>状态</th><th>当前阶段</th>")
                .append("<th>评分表</th><th>创建人</th><th>创建时间</th><th>操作</th></tr></thead><tbody>");
        if (rows.isEmpty()) {
            sb.append("<tr><td colspan=\"7\" class=\"empty\">当前项目还没有评标流程</td></tr>");
        }
        for (Map<String, Object> row : rows) {
            String id = str(row.get("flowId"));
            boolean active = id.equals(selectedId);
            String tplName = trim(str(row.get("templateName")));
            sb.append("<tr><td><b>").append(esc(str(row.get("name")))).append("</b><div class=\"hint\">")
                    .append(esc(id))
                    .append(tplName == null ? "" : " · 模板：" + esc(tplName))
                    .append("</div></td><td><span class=\"badge ")
                    .append(workflowStatusClass(str(row.get("status")))).append("\">")
                    .append(esc(str(row.get("statusLabel")))).append("</span></td><td>")
                    .append(esc(str(row.get("stageLabel")))).append("</td><td>")
                    .append(rubricStatusLabel(str(row.get("rubricStatus")))).append("</td><td>")
                    .append(esc(str(row.get("createdByName")))).append("</td><td class=\"hint\">")
                    .append(esc(timeText(row.get("createdAt")))).append("</td><td>")
                    .append("<a class=\"btn secondary small\" href=\"")
                    .append(esc(link("/workbench/bid/workflow?flowId=" + enc(id), user, pid))).append("\">")
                    .append(active ? "当前查看" : "查看").append("</a></td></tr>");
        }
        sb.append("</tbody></table></div></section>");
        return sb.toString();
    }

    private static String workflowDetail(String pid, Map<String, Object> detail,
            PilotUserPrincipal user, CsrfToken token) {
        String flowId = str(detail.get("flowId"));
        String status = str(detail.get("status"));
        Map<String, Object> rubric = map(detail.get("rubric"));
        Map<String, Object> scoring = map(detail.get("scoring"));
        Map<String, Object> report = map(detail.get("report"));
        boolean cancellable = (BidEvalFlow.RUNNING.equals(status) || BidEvalFlow.AWAITING_RUBRIC.equals(status))
                && ("ADMIN".equals(user.role()) || str(detail.get("createdBy")).equals(user.userId()));
        boolean canConfirm = BidEvalFlow.AWAITING_RUBRIC.equals(status)
                && ("ADMIN".equals(user.role()) || "SUBMITTER".equals(user.role())
                        || "APPROVER".equals(user.role()));

        StringBuilder sb = new StringBuilder();
        sb.append("<div id=\"flow-live\" data-flow-id=\"").append(esc(flowId))
                .append("\" data-flow-status=\"").append(esc(status)).append("\">");
        sb.append("<section class=\"card\"><div class=\"card-h\"><h2>")
                .append(esc(str(detail.get("name")))).append("</h2>")
                .append("<span class=\"badge ").append(workflowStatusClass(status)).append("\">")
                .append(esc(str(detail.get("statusLabel")))).append("</span>")
                .append("<span class=\"hint\">").append(esc(flowId)).append(" · 当前阶段：")
                .append(esc(str(detail.get("stageLabel")))).append(" · 评分表：")
                .append(rubricStatusLabel(str(detail.get("rubricStatus")))).append(" · 创建人：")
                .append(esc(str(detail.get("createdByName")))).append(" · 创建时间：")
                .append(esc(timeText(detail.get("createdAt"))))
                .append(trim(str(detail.get("templateName"))) == null ? ""
                        : " · 模板：" + esc(str(detail.get("templateName"))))
                .append("</span><div class=\"acts\">");
        if (!report.isEmpty()) {
            sb.append("<a class=\"btn secondary small\" target=\"_blank\" rel=\"noopener\" href=\"/api/bid-eval-flows/")
                    .append(esc(enc(flowId))).append("/report?format=html\">评标报告 HTML</a>")
                    .append("<a class=\"btn secondary small\" target=\"_blank\" rel=\"noopener\" href=\"/api/bid-eval-flows/")
                    .append(esc(enc(flowId))).append("/report?format=json\">报告 JSON</a>");
        }
        if (cancellable) {
            sb.append("<form class=\"inline-form\" method=\"post\" action=\"/workbench/bid/workflow/")
                    .append(esc(enc(flowId))).append("/cancel\">").append(csrf(token))
                    .append(hidden("projectId", pid))
                    .append("<button class=\"btn danger small\" type=\"submit\">取消流程</button></form>");
        }
        sb.append("</div></div><div class=\"card-b\">");
        if (!str(detail.get("errorCode")).isBlank() || !str(detail.get("errorMessage")).isBlank()) {
            sb.append("<div class=\"banner bad\">").append(esc(str(detail.get("errorCode"))))
                    .append("：").append(esc(str(detail.get("errorMessage")))).append("</div>");
        }
        sb.append("<div class=\"metric-grid\">");
        for (Map<String, Object> stage : mapList(detail.get("stages"))) {
            List<String> empLabels = new ArrayList<>();
            for (Map<String, Object> emp : mapList(stage.get("employees"))) {
                empLabels.add(str(emp.get("label")));
            }
            sb.append("<div class=\"metric\"><div class=\"k\">").append(esc(str(stage.get("label"))))
                    .append("</div><div class=\"v\"><span class=\"badge ")
                    .append(stageStatusClass(str(stage.get("status")))).append("\">")
                    .append(esc(str(stage.get("statusLabel")))).append("</span></div><div class=\"d\">")
                    .append(esc(str(stage.get("summary")))).append("</div><div class=\"hint\">")
                    .append(esc(empLabels.isEmpty() ? "本地汇总" : String.join("、", empLabels)))
                    .append("</div></div>");
        }
        sb.append("</div></div></section>");

        if (BidEvalFlow.AWAITING_RUBRIC.equals(status)) {
            sb.append("<div class=\"banner warn\">流程暂停在 tender 阶段：请核对评分表草稿；可修改评分项与门槛条款（留空的新增行会被忽略），确认后自动继续 bid_parse → scoring → report。</div>");
        }
        sb.append(workflowRubricCard(pid, flowId, rubric, canConfirm, token));
        sb.append(workflowRequirementsCard(detail));
        sb.append(workflowDocumentsCard(detail));
        if (!scoring.isEmpty()) {
            sb.append(workflowScoringCard(scoring));
        }
        if (!report.isEmpty()) {
            sb.append(workflowReportCard(report, flowId));
        }
        sb.append(workflowEventsCard(detail));
        sb.append("</div>");
        return sb.toString();
    }

    private static String workflowRubricCard(String pid, String flowId, Map<String, Object> rubric,
            boolean canConfirm, CsrfToken token) {
        List<Map<String, Object>> items = mapList(rubric.get("items"));
        List<Map<String, Object>> gates = mapList(rubric.get("gateClauses"));
        boolean confirmed = Boolean.TRUE.equals(rubric.get("confirmed"));
        StringBuilder sb = new StringBuilder();
        sb.append("<section class=\"card\"><div class=\"card-h\"><h2>评分表")
                .append(confirmed ? "（已确认）" : "（待确认草稿）").append("</h2>")
                .append("<span class=\"hint\">来源：").append(esc(rubricSourceLabel(str(rubric.get("source")))))
                .append(" · 满分：").append(esc(fmtNum(dbl(rubric.get("totalMaxScore")))));
        if (confirmed) {
            sb.append(" · 确认人：").append(esc(str(rubric.get("confirmedByName"))))
                    .append(" · 确认时间：").append(esc(timeText(rubric.get("confirmedAt"))));
        }
        sb.append("</span></div><div class=\"card-b\">");
        if (rubric.isEmpty()) {
            sb.append("<p class=\"hint\">评分表尚未生成（tender 阶段完成后出现）。</p></div></section>");
            return sb.toString();
        }
        if (canConfirm) {
            sb.append("<form method=\"post\" action=\"/workbench/bid/workflow/")
                    .append(esc(enc(flowId))).append("/rubric\">")
                    .append(csrf(token)).append(hidden("projectId", pid));
        }
        sb.append("<h3>评分项（").append(items.size()).append("）</h3>")
                .append("<div class=\"table-wrap\"><table><thead><tr><th>#</th><th>编号</th><th>评分项</th>")
                .append("<th>评分标准</th><th>满分</th><th>类型</th>")
                .append(canConfirm ? "" : "<th>来源</th>").append("</tr></thead><tbody>");
        if (canConfirm) {
            int idx = 0;
            for (Map<String, Object> item : items) {
                idx++;
                sb.append("<tr><td>").append(idx).append("</td>")
                        .append("<td><input type=\"text\" name=\"itemId\" value=\"")
                        .append(esc(str(item.get("itemId")))).append("\" style=\"max-width:78px\"></td>")
                        .append("<td><input type=\"text\" name=\"itemName\" value=\"")
                        .append(esc(str(item.get("name")))).append("\"></td>")
                        .append("<td><textarea name=\"itemCriteria\" rows=\"2\">")
                        .append(esc(str(item.get("criteria")))).append("</textarea></td>")
                        .append("<td><input type=\"text\" name=\"itemMaxScore\" value=\"")
                        .append(esc(fmtNum(dbl(item.get("maxScore"))))).append("\" style=\"max-width:64px\"></td>")
                        .append("<td><input type=\"text\" name=\"itemKind\" value=\"")
                        .append(esc(str(item.get("kind")))).append("\" style=\"max-width:88px\"></td></tr>");
            }
            sb.append("<tr><td>+</td><td><input type=\"text\" name=\"itemId\" placeholder=\"R99\" style=\"max-width:78px\"></td>")
                    .append("<td><input type=\"text\" name=\"itemName\" placeholder=\"新增评分项名称\"></td>")
                    .append("<td><textarea name=\"itemCriteria\" rows=\"2\" placeholder=\"评分标准\"></textarea></td>")
                    .append("<td><input type=\"text\" name=\"itemMaxScore\" placeholder=\"10\" style=\"max-width:64px\"></td>")
                    .append("<td><input type=\"text\" name=\"itemKind\" placeholder=\"scoring\" style=\"max-width:88px\"></td></tr>");
        } else {
            if (items.isEmpty()) {
                sb.append("<tr><td colspan=\"7\" class=\"empty\">暂无评分项</td></tr>");
            }
            int idx = 0;
            for (Map<String, Object> item : items) {
                idx++;
                sb.append("<tr><td>").append(idx).append("</td><td>")
                        .append(esc(str(item.get("itemId")))).append("</td><td><b>")
                        .append(esc(str(item.get("name")))).append("</b></td><td>")
                        .append(esc(str(item.get("criteria")))).append("</td><td>")
                        .append(esc(fmtNum(dbl(item.get("maxScore"))))).append("</td><td>")
                        .append(esc(str(item.get("kind")))).append("</td><td class=\"hint\">")
                        .append(esc(rubricSourceLabel(str(item.get("source"))))).append("</td></tr>");
            }
        }
        sb.append("</tbody></table></div>");
        sb.append("<h3>门槛条款（").append(gates.size()).append("）</h3>")
                .append("<div class=\"table-wrap\"><table><thead><tr><th>#</th><th>编号</th><th>条款内容</th><th>类别</th>")
                .append(canConfirm ? "" : "<th>来源</th>").append("</tr></thead><tbody>");
        if (canConfirm) {
            int idx = 0;
            for (Map<String, Object> gate : gates) {
                idx++;
                sb.append("<tr><td>").append(idx).append("</td>")
                        .append("<td><input type=\"text\" name=\"gateClauseId\" value=\"")
                        .append(esc(str(gate.get("clauseId")))).append("\" style=\"max-width:78px\"></td>")
                        .append("<td><textarea name=\"gateText\" rows=\"2\">")
                        .append(esc(str(gate.get("text")))).append("</textarea></td>")
                        .append("<td><input type=\"text\" name=\"gateCategory\" value=\"")
                        .append(esc(str(gate.get("category")))).append("\" style=\"max-width:120px\"></td></tr>");
            }
            sb.append("<tr><td>+</td><td><input type=\"text\" name=\"gateClauseId\" placeholder=\"G99\" style=\"max-width:78px\"></td>")
                    .append("<td><textarea name=\"gateText\" rows=\"2\" placeholder=\"新增门槛条款内容\"></textarea></td>")
                    .append("<td><input type=\"text\" name=\"gateCategory\" placeholder=\"qualification\" style=\"max-width:120px\"></td></tr>");
        } else {
            if (gates.isEmpty()) {
                sb.append("<tr><td colspan=\"5\" class=\"empty\">暂无门槛条款</td></tr>");
            }
            int idx = 0;
            for (Map<String, Object> gate : gates) {
                idx++;
                sb.append("<tr><td>").append(idx).append("</td><td>")
                        .append(esc(str(gate.get("clauseId")))).append("</td><td>")
                        .append(esc(str(gate.get("text")))).append("</td><td>")
                        .append(esc(categoryLabel(str(gate.get("category"))))).append("</td><td class=\"hint\">")
                        .append(esc(rubricSourceLabel(str(gate.get("source"))))).append("</td></tr>");
            }
        }
        sb.append("</tbody></table></div>");
        if (canConfirm) {
            sb.append("<div class=\"acts\"><button class=\"btn primary\" type=\"submit\">确认评分表并继续执行</button>")
                    .append("<span class=\"hint\">确认后立即调用数字员工执行 bid_parse → scoring → report</span></div></form>");
        }
        sb.append("</div></section>");
        return sb.toString();
    }

    private static String workflowRequirementsCard(Map<String, Object> detail) {
        List<Map<String, Object>> points = mapList(detail.get("requirements"));
        if (points.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("<section class=\"card\"><div class=\"card-h\"><h2>技术 / 评审需求拆解</h2>")
                .append("<span class=\"hint\">来自 bbmg-bid-req-decompose，作为逐项判分的对照要点</span></div>")
                .append("<div class=\"table-wrap\"><table><thead><tr><th>编号</th><th>需求要点</th><th>类别</th></tr></thead><tbody>");
        for (Map<String, Object> point : points) {
            sb.append("<tr><td>").append(esc(str(point.get("pointId")))).append("</td><td>")
                    .append(esc(str(point.get("text")))).append("</td><td>")
                    .append(esc(categoryLabel(str(point.get("category"))))).append("</td></tr>");
        }
        sb.append("</tbody></table></div></section>");
        return sb.toString();
    }

    private static String workflowDocumentsCard(Map<String, Object> detail) {
        List<Map<String, Object>> docs = mapList(detail.get("documents"));
        if (docs.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("<section class=\"card\"><div class=\"card-h\"><h2>OCR 文字底稿（extract）</h2>")
                .append("<span class=\"hint\">每份文档经 bbmg-bid-page-ocr 识别后的块数；网关不可用时回退本地解析块</span></div>")
                .append("<div class=\"table-wrap\"><table><thead><tr><th>文件</th><th>类型</th><th>投标人</th>")
                .append("<th>页数</th><th>解析块</th><th>OCR 块</th><th>兜底</th><th>任务</th></tr></thead><tbody>");
        for (Map<String, Object> doc : docs) {
            sb.append("<tr><td>").append(esc(str(doc.get("filename")))).append("</td><td>")
                    .append(esc(kindLabel(str(doc.get("kind"))))).append("</td><td>")
                    .append(esc(str(doc.get("subject")))).append("</td><td>")
                    .append(esc(str(doc.get("pageCount")))).append("</td><td>")
                    .append(esc(str(doc.get("blockCount")))).append("</td><td>")
                    .append(esc(str(doc.get("ocrBlockCount")))).append("</td><td>")
                    .append(Boolean.TRUE.equals(doc.get("fallback")) ? "<span class=\"badge warn\">本地兜底</span>"
                            : "<span class=\"badge ok\">数字员工</span>")
                    .append("</td><td class=\"hint\">").append(esc(shortId(str(doc.get("taskId")))))
                    .append("</td></tr>");
        }
        sb.append("</tbody></table></div></section>");
        return sb.toString();
    }

    private static String workflowScoringCard(Map<String, Object> scoring) {
        List<Map<String, Object>> bidders = mapList(scoring.get("bidders"));
        if (bidders.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> bidder : bidders) {
            String gateStatus = str(bidder.get("gateStatus"));
            sb.append("<section class=\"card\"><div class=\"card-h\"><h2>评分结果 · ")
                    .append(esc(str(bidder.get("subject")))).append("</h2>")
                    .append("<span class=\"badge ").append(verdictBadgeClass(gateStatus)).append("\">")
                    .append(esc(str(bidder.get("gateStatusLabel")))).append("</span>")
                    .append("<span class=\"hint\">标书类型：").append(esc(str(bidder.get("kind"))))
                    .append(" · AI 建议总分：<b>").append(esc(fmtNum(dbl(bidder.get("aiScore"))))).append("</b> / ")
                    .append(esc(fmtNum(dbl(bidder.get("maxScore")))))
                    .append(" · 评分项 ").append(esc(str(bidder.get("itemCount"))))
                    .append(" · 待复核 ").append(esc(str(bidder.get("needsReviewCount"))))
                    .append("</span></div><div class=\"card-b\">");
            List<Map<String, Object>> gates = mapList(bidder.get("gateResults"));
            sb.append("<h3>门槛核查（").append(gates.size()).append("）</h3>")
                    .append("<div class=\"table-wrap\"><table><thead><tr><th>门槛条款</th><th>结论</th><th>说明</th><th>证据块</th></tr></thead><tbody>");
            if (gates.isEmpty()) {
                sb.append("<tr><td colspan=\"4\" class=\"empty\">暂无门槛条款</td></tr>");
            }
            for (Map<String, Object> gate : gates) {
                sb.append("<tr><td><b>").append(esc(str(gate.get("clauseId")))).append("</b> ")
                        .append(esc(str(gate.get("clauseText")))).append("</td><td><span class=\"badge ")
                        .append(verdictBadgeClass(str(gate.get("verdict")))).append("\">")
                        .append(esc(str(gate.get("verdictLabel")))).append("</span>")
                        .append(Boolean.TRUE.equals(gate.get("needsReview")) ? " <span class=\"badge warn\">待复核</span>" : "")
                        .append("</td><td>").append(esc(str(gate.get("reason")))).append("</td><td class=\"hint\">")
                        .append(esc(joinText(gate.get("evidenceBlockIds"), "、"))).append("</td></tr>");
            }
            sb.append("</tbody></table></div>");
            List<Map<String, Object>> items = mapList(bidder.get("items"));
            sb.append("<h3>逐项判分（").append(items.size()).append("）</h3>")
                    .append("<div class=\"table-wrap\"><table><thead><tr><th>评分项</th><th>满分</th><th>结论</th>")
                    .append("<th>建议分</th><th>说明</th><th>证据块 / 引文</th></tr></thead><tbody>");
            if (items.isEmpty()) {
                sb.append("<tr><td colspan=\"6\" class=\"empty\">暂无评分项结果</td></tr>");
            }
            for (Map<String, Object> item : items) {
                sb.append("<tr><td><b>").append(esc(str(item.get("name")))).append("</b><div class=\"hint\">")
                        .append(esc(str(item.get("itemId")))).append("</div></td><td>")
                        .append(esc(fmtNum(dbl(item.get("maxScore"))))).append("</td><td><span class=\"badge ")
                        .append(verdictBadgeClass(str(item.get("verdict")))).append("\">")
                        .append(esc(str(item.get("verdictLabel")))).append("</span>")
                        .append(Boolean.TRUE.equals(item.get("needsReview")) ? " <span class=\"badge warn\">待复核</span>" : "")
                        .append("</td><td><b>").append(esc(fmtNum(dbl(item.get("suggestedScore")))))
                        .append("</b></td><td>").append(esc(str(item.get("reason"))));
                String missing = joinText(item.get("missing"), "；");
                if (!missing.isBlank()) {
                    sb.append("<div class=\"hint\">缺失：").append(esc(missing)).append("</div>");
                }
                sb.append("</td><td class=\"hint\">")
                        .append(esc(joinText(item.get("evidenceBlockIds"), "、")))
                        .append("</td></tr>");
            }
            sb.append("</tbody></table></div>");
            Map<String, Object> verification = map(bidder.get("verification"));
            if (!verification.isEmpty()) {
                sb.append("<p class=\"hint\">引文与印章核验：<span class=\"badge ")
                        .append(verdictBadgeClass(str(verification.get("verdict")))).append("\">")
                        .append(esc(str(verification.get("verdictLabel")))).append("</span> 已核验 ")
                        .append(esc(str(verification.get("verifiedCount")))).append(" 条 · ")
                        .append(esc(str(verification.get("reason")))).append("</p>");
            }
            sb.append("</div></section>");
        }
        return sb.toString();
    }

    private static String workflowReportCard(Map<String, Object> report, String flowId) {
        StringBuilder sb = new StringBuilder();
        sb.append("<section class=\"card\"><div class=\"card-h\"><h2>评标报告汇总</h2>")
                .append("<span class=\"hint\">生成时间：").append(esc(timeText(report.get("generatedAt"))))
                .append(" · 方法：").append(esc(str(report.get("method")))).append("</span>")
                .append("<div class=\"acts\"><a class=\"btn secondary small\" target=\"_blank\" rel=\"noopener\" href=\"/api/bid-eval-flows/")
                .append(esc(enc(flowId))).append("/report?format=html\">完整报告 HTML</a></div></div><div class=\"card-b\">");
        String disclaimer = str(report.get("disclaimer"));
        if (!disclaimer.isBlank()) {
            sb.append("<div class=\"banner warn\">").append(esc(disclaimer)).append("</div>");
        }
        sb.append("<h3>投标人排名与 AI 建议总分</h3><div class=\"table-wrap\"><table><thead><tr>")
                .append("<th>排名</th><th>投标人</th><th>标书类型</th><th>门槛核查</th><th>AI 建议总分</th>")
                .append("<th>满分</th><th>待复核</th></tr></thead><tbody>");
        List<Map<String, Object>> bidders = mapList(report.get("bidders"));
        if (bidders.isEmpty()) {
            sb.append("<tr><td colspan=\"7\" class=\"empty\">暂无投标人评分结果</td></tr>");
        }
        for (Map<String, Object> bidder : bidders) {
            sb.append("<tr><td>").append(esc(str(bidder.get("rank")))).append("</td><td><b>")
                    .append(esc(str(bidder.get("subject")))).append("</b></td><td>")
                    .append(esc(str(bidder.get("kind")))).append("</td><td><span class=\"badge ")
                    .append(verdictBadgeClass(str(bidder.get("gateStatus")))).append("\">")
                    .append(esc(str(bidder.get("gateStatusLabel")))).append("</span></td><td><b>")
                    .append(esc(fmtNum(dbl(bidder.get("aiScore"))))).append("</b> / ")
                    .append(esc(fmtNum(dbl(bidder.get("maxScore"))))).append("</td><td>")
                    .append(esc(str(bidder.get("needsReviewCount")))).append("</td><td>")
                    .append(esc(str(bidder.get("itemCount")))).append("</td></tr>");
        }
        sb.append("</tbody></table></div>");
        List<Map<String, Object>> pending = mapList(report.get("pendingReview"));
        sb.append("<h3>待人工复核清单（").append(pending.size()).append("）</h3>")
                .append("<div class=\"table-wrap\"><table><thead><tr><th>投标人</th><th>类型</th>")
                .append("<th>评分项 / 门槛</th><th>结论</th><th>说明</th></tr></thead><tbody>");
        if (pending.isEmpty()) {
            sb.append("<tr><td colspan=\"5\" class=\"empty\">无待复核项</td></tr>");
        }
        for (Map<String, Object> item : pending) {
            sb.append("<tr><td>").append(esc(str(item.get("subject")))).append("</td><td>")
                    .append("gate".equals(str(item.get("type"))) ? "门槛" : "评分项").append("</td><td>")
                    .append(esc(str(item.get("name")))).append("</td><td><span class=\"badge ")
                    .append(verdictBadgeClass(str(item.get("verdict")))).append("\">")
                    .append(esc(str(item.get("verdictLabel")))).append("</span></td><td class=\"hint\">")
                    .append(esc(str(item.get("reason")))).append("</td></tr>");
        }
        sb.append("</tbody></table></div></div></section>");
        return sb.toString();
    }

    private static String workflowEventsCard(Map<String, Object> detail) {
        List<Map<String, Object>> events = mapList(detail.get("events"));
        int from = Math.max(0, events.size() - 80);
        StringBuilder sb = new StringBuilder();
        sb.append("<section class=\"card\"><div class=\"card-h\"><h2>执行事件</h2>")
                .append("<span class=\"hint\">最近 ").append(events.size() - from).append(" 条 / 共 ")
                .append(events.size()).append(" 条</span></div>")
                .append("<div class=\"table-wrap\"><table><thead><tr><th>时间</th><th>阶段</th><th>步骤</th>")
                .append("<th>数字员工</th><th>任务</th><th>状态</th><th>消息</th></tr></thead><tbody>");
        if (events.isEmpty()) {
            sb.append("<tr><td colspan=\"7\" class=\"empty\">暂无执行事件</td></tr>");
        }
        for (int i = from; i < events.size(); i++) {
            Map<String, Object> event = events.get(i);
            String stageKey = str(event.get("stage"));
            String agent = str(event.get("agentLabel"));
            if (agent.isBlank()) {
                agent = str(event.get("agentProfile"));
            }
            sb.append("<tr><td class=\"hint\">").append(esc(timeText(event.get("at")))).append("</td><td>")
                    .append(esc(eventStageLabel(stageKey))).append("</td><td>")
                    .append(esc(str(event.get("step")))).append("</td><td>")
                    .append(esc(agent)).append("</td><td class=\"hint\">")
                    .append(esc(shortId(str(event.get("taskId"))))).append("</td><td><span class=\"badge ")
                    .append(eventStatusClass(str(event.get("status")))).append("\">")
                    .append(esc(str(event.get("type")))).append("</span></td><td>")
                    .append(esc(cut(str(event.get("message")), 240))).append("</td></tr>");
        }
        sb.append("</tbody></table></div></section>");
        return sb.toString();
    }

    private static String workflowStatusClass(String status) {
        return switch (status == null ? "" : status) {
            case BidEvalFlow.RUNNING -> "run";
            case BidEvalFlow.AWAITING_RUBRIC -> "warn";
            case BidEvalFlow.COMPLETED -> "ok";
            case BidEvalFlow.FAILED -> "bad";
            default -> "muted";
        };
    }

    private static String stageStatusClass(String status) {
        return switch (status == null ? "" : status) {
            case "completed" -> "ok";
            case "running" -> "run";
            case "awaiting_confirm" -> "warn";
            case "failed" -> "bad";
            default -> "muted";
        };
    }

    private static String verdictBadgeClass(String verdict) {
        return switch (verdict == null ? "" : verdict) {
            case "met", "pass", "verified" -> "ok";
            case "partial", "uncertain" -> "warn";
            case "not_met", "not_found", "fail", "failed" -> "bad";
            default -> "muted";
        };
    }

    private static String eventStatusClass(String status) {
        return switch (status == null ? "" : status) {
            case "ok" -> "ok";
            case "warn" -> "warn";
            case "failed", "error" -> "bad";
            default -> "run";
        };
    }

    private static String rubricStatusLabel(String status) {
        return switch (status == null ? "" : status) {
            case "confirmed" -> "已确认";
            case "pending" -> "待确认";
            default -> status == null || status.isBlank() ? "—" : esc(status);
        };
    }

    private static String rubricSourceLabel(String source) {
        return switch (source == null ? "" : source) {
            case BidEvalFlowDefinition.PROFILE_RUBRIC_EXTRACT -> "数字员工提取";
            case BidEvalFlowDefinition.PROFILE_RUBRIC_DRAFT -> "数字员工起草";
            case "clause-fallback" -> "条款本地兜底";
            case "human" -> "人工编辑";
            default -> source == null || source.isBlank() ? "—" : source;
        };
    }

    private static String eventStageLabel(String stage) {
        if (stage == null || stage.isBlank()) {
            return "—";
        }
        for (String key : BidEvalFlowDefinition.stageKeys()) {
            if (key.equals(stage)) {
                return BidEvalFlowDefinition.stageLabel(key);
            }
        }
        return "flow".equals(stage) ? "流程" : stage;
    }

    private static String timeText(Object value) {
        if (value == null) {
            return "";
        }
        String text = String.valueOf(value);
        return (text.length() > 19 ? text.substring(0, 19) : text).replace('T', ' ');
    }

    private static String joinText(Object value, String separator) {
        if (value instanceof List<?> list) {
            StringBuilder sb = new StringBuilder();
            for (Object item : list) {
                if (item == null) {
                    continue;
                }
                if (sb.length() > 0) {
                    sb.append(separator);
                }
                sb.append(String.valueOf(item));
            }
            return sb.toString();
        }
        return value == null ? "" : String.valueOf(value);
    }

    private static String at(List<String> values, int index) {
        return values != null && index < values.size() ? values.get(index) : null;
    }

    @SafeVarargs
    private static int maxSize(List<String>... lists) {
        int max = 0;
        for (List<String> list : lists) {
            if (list != null && list.size() > max) {
                max = list.size();
            }
        }
        return max;
    }

    private static String fmtNum(double value) {
        if (value == Math.rint(value)) {
            return String.valueOf((long) value);
        }
        return String.valueOf(Math.round(value * 10) / 10.0);
    }

    private static double dbl(Object value) {
        if (value instanceof Number n) {
            return n.doubleValue();
        }
        if (value instanceof String s) {
            try {
                return Double.parseDouble(s.trim());
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }

    // ==================== 三阶段 AI 工作台 ====================

    private Map<String, Object> safeTenderCheckView(String tenantId, String pid) {
        try {
            Map<String, Object> view = tenderCheck.view(tenantId, pid, null);
            return view == null ? Map.of() : view;
        } catch (RuntimeException e) {
            return Map.of();
        }
    }

    private Map<String, Object> safeCollusionView(String tenantId, String pid) {
        try {
            Map<String, Object> view = collusion.scan(tenantId, pid);
            return view == null ? Map.of() : view;
        } catch (RuntimeException e) {
            return Map.of();
        }
    }

    private List<Map<String, Object>> safeBidders(String tenantId, String pid) {
        try {
            Map<String, Object> info = reviews.bidderList(tenantId, pid);
            return info == null ? List.of() : mapList(info.get("bidders"));
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    private List<Map<String, Object>> safeFlowRows(PilotUserPrincipal user, String pid) {
        try {
            Map<String, Object> info = flows.list(user, pid, 100);
            return info == null ? List.of() : mapList(info.get("flows"));
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    private Map<String, Object> safeFindingSummary(String tenantId, String pid) {
        try {
            Map<String, Object> result = reviews.listFindings(tenantId, pid,
                    null, null, null, null, null, null, null, 1);
            return result != null && result.get("summary") instanceof Map<?, ?> m ? cast(m) : Map.of();
        } catch (RuntimeException e) {
            return Map.of();
        }
    }

    private static String stageRail(int current, PilotUserPrincipal user, String pid) {
        String[][] steps = {
                {"1", "招标文件审查", "发布前 AI 合规审查 · 项目文件 · 条款归口与分布", "/workbench/bid/stage/tender"},
                {"2", "响应与围串标", "投标响应核验（A05/P01）· 跨投标人围串标线索扫描", "/workbench/bid/stage/bidders"},
                {"3", "供应商评标", "五阶段 AI 评标流程 · 评分测算 · 报告导出追溯", "/workbench/bid/stage/evaluation"},
        };
        StringBuilder sb = new StringBuilder("<nav class=\"stage-rail\" aria-label=\"三阶段 AI 工作台\">");
        for (int i = 0; i < steps.length; i++) {
            int no = i + 1;
            sb.append("<a class=\"stage-step").append(no == current ? " on" : "")
                    .append("\" href=\"").append(esc(link(steps[i][3], user, pid))).append("\">")
                    .append("<span class=\"stage-step-no\">").append(steps[i][0]).append("</span>")
                    .append("<span class=\"stage-step-tx\"><b>").append(esc(steps[i][1])).append("</b>")
                    .append("<span>").append(esc(steps[i][2])).append("</span></span></a>");
        }
        return sb.append("</nav>").toString();
    }

    private static String stageKpi(String label, Object value, String hint) {
        return "<div class=\"stage-kpi\"><div class=\"k\">" + esc(label) + "</div><div class=\"v\">"
                + esc(str(value)) + "</div><div class=\"d\">" + esc(hint) + "</div></div>";
    }

    private static String stageLinks(PilotUserPrincipal user, String pid, String[][] links) {
        StringBuilder sb = new StringBuilder();
        for (String[] pair : links) {
            sb.append("<a href=\"").append(esc(link(pair[1], user, pid))).append("\">")
                    .append(esc(pair[0])).append(" ›</a>");
        }
        return sb.toString();
    }

    private static String stageCard(String no, String title, String subtitle, String badgeTone, String badgeLabel,
            String aiHtml, String kpiHtml, String actionsHtml, String linksHtml) {
        return "<article class=\"stage-card\">"
                + "<div class=\"stage-head\"><span class=\"stage-no\">" + esc(no) + "</span>"
                + "<div class=\"stage-title\"><h2>" + esc(title) + "</h2><p>" + esc(subtitle) + "</p></div>"
                + badge(badgeTone, badgeLabel) + "</div>"
                + "<div class=\"stage-ai\"><div class=\"stage-ai-h\">AI 分析</div>" + aiHtml + "</div>"
                + "<div class=\"stage-kpis\">" + kpiHtml + "</div>"
                + (actionsHtml == null || actionsHtml.isBlank() ? "" : "<div class=\"stage-acts\">" + actionsHtml + "</div>")
                + "<div class=\"stage-links\">" + linksHtml + "</div>"
                + "</article>";
    }

    private static String badge(String tone, String label) {
        String t = switch (tone == null ? "" : tone) {
            case "ok" -> "ok";
            case "warn" -> "warn";
            case "bad" -> "bad";
            case "muted" -> "muted";
            default -> "run";
        };
        return "<span class=\"badge " + t + "\">" + esc(label == null || label.isBlank() ? "待检查" : label) + "</span>";
    }

    private static String bannerTone(String tone, String fallback) {
        String t = switch (tone == null ? "" : tone) {
            case "ok" -> "ok";
            case "warn" -> "warn";
            case "bad" -> "bad";
            case "info" -> "info";
            case "run" -> "info";
            default -> fallback;
        };
        return t;
    }

    private static String statusTag(String label, String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        return "<span class=\"tag\">" + esc(label) + "：" + esc(value) + "</span>";
    }

    private String renderStageOverview(PilotUserPrincipal user, CsrfToken token, String pid,
            List<BidDocumentView> recentDocs, List<BidDocumentView> allDocs, long documentTotal,
            Map<String, Object> matrix, Map<String, Object> findingSummary, int artifactCount,
            Map<String, Object> tenderView, Map<String, Object> collusionView,
            List<Map<String, Object>> bidderRows, List<Map<String, Object>> flowRows,
            String banners, String projectSwitch) {
        long tenderDocCount = 0;
        long parsedTender = 0;
        for (BidDocumentView doc : allDocs) {
            if ("tender".equals(doc.kind())) {
                tenderDocCount++;
                if ("PARSED".equalsIgnoreCase(doc.parseStatus())) {
                    parsedTender++;
                }
            }
        }
        int parsedBidders = 0;
        for (Map<String, Object> row : bidderRows) {
            if (num(row.get("parsed")) > 0) {
                parsedBidders++;
            }
        }

        // ---------- 阶段一：招标文件审查 ----------
        Map<String, Object> tcSummary = map(tenderView.get("summary"));
        Map<String, Object> tcConclusion = map(tenderView.get("conclusion"));
        Map<String, Object> tcProfile = map(tenderView.get("tenderProfile"));
        Map<String, Object> tcDoc = map(tenderView.get("selectedDocument"));
        String tcState = str(tenderView.get("state"));
        boolean tcReady = "READY".equals(tcState);
        boolean tcRunning = "RUNNING".equals(tcState);
        String tcBadgeLabel = tcReady ? str(tcConclusion.get("label")) : str(tenderView.get("stateLabel"));
        if (tcBadgeLabel.isBlank()) {
            tcBadgeLabel = tcRunning ? "检查中" : "待检查";
        }
        String tcBadgeTone = tcReady ? str(tcConclusion.get("tone"))
                : (tcRunning ? "run" : ("NO_DOCUMENT".equals(tcState) || "NO_CHECKLIST".equals(tcState) ? "warn" : "warn"));
        StringBuilder tcAi = new StringBuilder();
        if (!tenderView.isEmpty()) {
            String tcMsg = tcReady ? str(tcConclusion.get("message")) : str(tenderView.get("stateMessage"));
            tcAi.append("<div class=\"banner ").append(bannerTone(tcReady ? tcBadgeTone : "warn", "warn"))
                    .append("\"><b>").append(esc(tcBadgeLabel)).append("</b><span>")
                    .append(esc(tcMsg.isBlank() ? "尚未完成招标文件合规审查" : tcMsg)).append("</span></div>");
            if (tcReady) {
                List<String> bits = new ArrayList<>();
                if (!str(tcProfile.get("tenderType")).isBlank()) {
                    bits.add("招标类型 " + str(tcProfile.get("tenderType")));
                }
                if (!str(tcProfile.get("procurementCategory")).isBlank()) {
                    bits.add("采购类别 " + str(tcProfile.get("procurementCategory")));
                }
                if (!str(tcProfile.get("evaluationMethod")).isBlank()) {
                    bits.add("评审方法 " + str(tcProfile.get("evaluationMethod")));
                }
                if (!bits.isEmpty()) {
                    tcAi.append("<p class=\"stage-note\">").append(esc(String.join(" · ", bits))).append("</p>");
                }
                List<Map<String, Object>> violations = mapList(tenderView.get("violations"));
                if (!violations.isEmpty()) {
                    tcAi.append("<div class=\"stage-mini-list\">");
                    for (int i = 0; i < Math.min(2, violations.size()); i++) {
                        Map<String, Object> row = violations.get(i);
                        tcAi.append("<div class=\"stage-mini\"><span class=\"badge ")
                                .append(severityBadgeClass(str(row.get("severity")))).append("\">")
                                .append(esc(str(row.get("severityLabel")))).append("</span> ")
                                .append(esc(str(row.get("issue")))).append("</div>");
                    }
                    tcAi.append("</div>");
                }
                List<Map<String, Object>> tcLogic = mapList(tenderView.get("logicIssues"));
                if (!tcLogic.isEmpty()) {
                    int logicSevere = 0;
                    for (Map<String, Object> row : tcLogic) {
                        if (num(row.get("severityRank")) >= 3) {
                            logicSevere++;
                        }
                    }
                    tcAi.append("<div class=\"stage-mini-list\">");
                    for (int i = 0; i < Math.min(2, tcLogic.size()); i++) {
                        Map<String, Object> row = tcLogic.get(i);
                        tcAi.append("<div class=\"stage-mini\"><span class=\"badge ")
                                .append(severityBadgeClass(str(row.get("severity")))).append("\">")
                                .append(esc(str(row.get("severityLabel")))).append("</span> 一般逻辑：")
                                .append(esc(str(row.get("title")))).append("</div>");
                    }
                    tcAi.append("</div>");
                    tcAi.append("<p class=\"stage-note\">一般逻辑问题 ").append(tcLogic.size())
                            .append(" 项（致命/严重 ").append(logicSevere)
                            .append(" 项），已纳入检查结论。</p>");
                }
                if (num(tcSummary.get("unjudged")) > 0) {
                    tcAi.append("<p class=\"stage-note\">另有 ").append(num(tcSummary.get("unjudged")))
                            .append(" 条待人工复核；违规 ").append(num(tcSummary.get("violations")))
                            .append(" 条 · 未发现 ").append(num(tcSummary.get("compliant")))
                            .append(" 条 · 不相关未纳入 ").append(num(tcSummary.get("skipped"))).append(" 条。</p>");
                }
            } else if ("NO_DOCUMENT".equals(tcState)) {
                tcAi.append("<p class=\"stage-note\">请先在「项目文件」上传招标文件并完成解析。</p>");
            } else if ("NEED_RUN".equals(tcState)) {
                tcAi.append("<p class=\"stage-note\">点击下方「AI 合规审查」按标注清单核验并校验一般逻辑；不相关清单项自动跳过。</p>");
            } else if (tcRunning) {
                tcAi.append("<p class=\"stage-note\">AI 正在按标注清单审查招标文件并校验一般逻辑，完成后刷新本页查看结论。</p>");
            }
        } else {
            tcAi.append("<div class=\"banner warn\"><b>待检查</b><span>AI 合规审查服务暂无结果，请稍后刷新或进入发布前检查。</span></div>");
        }
        StringBuilder tcActions = new StringBuilder();
        String selectedDocId = str(tcDoc.get("documentId"));
        boolean selectedDocParsed = "PARSED".equalsIgnoreCase(str(tcDoc.get("parseStatus")));
        if (canPrep(user) && !selectedDocId.isBlank() && selectedDocParsed && !tcRunning) {
            tcActions.append("<form class=\"inline-form\" method=\"post\" action=\"/workbench/bid/tender-check/run\">")
                    .append(csrf(token)).append(hidden("projectId", pid)).append(hidden("documentId", selectedDocId))
                    .append("<button class=\"btn primary small\" type=\"submit\">")
                    .append(tcReady ? "重新 AI 合规审查" : "AI 合规审查").append("</button></form>");
        } else if (tcRunning) {
            tcActions.append("<span class=\"hint\">AI 审查执行中，完成后刷新查看结果</span>");
        } else if (!canPrep(user)) {
            tcActions.append("<span class=\"hint\">当前角色只读查看阶段结果</span>");
        } else if (selectedDocId.isBlank()) {
            tcActions.append("<span class=\"hint\">上传并解析招标文件后可发起 AI 合规审查</span>");
        } else {
            tcActions.append("<span class=\"hint\">项目当前招标文件尚未解析完成，请先到「项目文件」完成解析后再发起 AI 合规审查</span>");
        }
        String tcCard = stageCard("1", "招标文件审查",
                "审查项目招标文件是否合规：发布前标注清单 AI 合规审查 + 分值合计/前后表述等一般逻辑校验 + 文件解析与条款归口",
                tcBadgeTone, tcBadgeLabel, tcAi.toString(),
                stageKpi("招标文件", tenderDocCount, "已解析 " + parsedTender + " 份")
                        + stageKpi("归口条款", num(matrix.get("grandTotal")), "启用条款合计")
                        + stageKpi("违规 / 逻辑问题",
                                num(tcSummary.get("violations")) + mapList(tenderView.get("logicIssues")).size(),
                                "违规 " + num(tcSummary.get("violations"))
                                        + " · 逻辑 " + mapList(tenderView.get("logicIssues")).size()
                                        + " · 待复核 " + num(tcSummary.get("unjudged")))
                        + stageKpi("待复核结论", num(findingSummary.get("pendingReview")), "共 " + num(findingSummary.get("total")) + " 条结论"),
                tcActions.toString(),
                stageLinks(user, pid, new String[][] {
                        {"进入阶段一", "/workbench/bid/stage/tender"},
                        {"发起审查", "/workbench/reviews/new?projectId=" + pid},
                        {"审查与发布", "/workbench/reviews?projectId=" + pid},
                        {"发布前检查", "/workbench/bid/tender-check"},
                        {"项目文件", "/workbench/bid/documents"},
                        {"条款归口", "/workbench/bid/clauses"},
                        {"条款分布", "/workbench/bid/matrix"},
                }));

        // ---------- 阶段二：投标方响应与围串标检查 ----------
        String cState = str(collusionView.get("state"));
        int signalCount = num(collusionView.get("signalCount"));
        int aiFindingCount = num(collusionView.get("aiFindingCount"));
        String s2Tone;
        String s2Label;
        if (bidderRows.isEmpty()) {
            s2Tone = "warn";
            s2Label = "待登记投标文件";
        } else if (parsedBidders < 2) {
            s2Tone = "warn";
            s2Label = "投标人不足";
        } else if ("READY".equals(cState)) {
            String riskLevel = str(collusionView.get("riskLevel"));
            s2Tone = switch (riskLevel) {
                case "HIGH" -> "bad";
                case "MEDIUM", "LOW" -> "warn";
                default -> aiFindingCount > 0 ? "warn" : "ok";
            };
            s2Label = str(collusionView.get("riskLabel"));
            if (s2Label.isBlank()) {
                s2Label = signalCount > 0 ? "存在待复核线索" : "未发现明显线索";
            }
        } else {
            s2Tone = "warn";
            s2Label = str(collusionView.get("stateLabel"));
            if (s2Label.isBlank()) {
                s2Label = "待检查";
            }
        }
        StringBuilder s2Ai = new StringBuilder();
        if (bidderRows.isEmpty()) {
            s2Ai.append("<div class=\"banner info\"><b>等待投标文件</b><span>项目里还没有带投标人全称的投标文件/报价清单。请先在「项目文件」登记并解析，再运行阶段二 AI 核验。</span></div>");
        } else if (parsedBidders < 2) {
            s2Ai.append("<div class=\"banner warn\"><b>").append(esc(s2Label)).append("</b><span>")
                    .append(esc(str(collusionView.get("stateMessage")).isBlank()
                            ? "围串标检查至少需要 2 家已解析投标人；当前已解析 " + parsedBidders + " 家。"
                            : str(collusionView.get("stateMessage"))))
                    .append("</span></div>");
        } else if ("READY".equals(cState)) {
            s2Ai.append("<div class=\"banner ").append(bannerTone(str(collusionView.get("tone")), "warn"))
                    .append("\"><b>").append(esc(s2Label)).append("</b><span>")
                    .append(esc(str(collusionView.get("summary")))).append("</span></div>");
            StringBuilder levelTags = new StringBuilder();
            for (Map<String, Object> level : mapList(collusionView.get("byLevel"))) {
                if (num(level.get("count")) > 0) {
                    levelTags.append("<span class=\"tag\">").append(esc(str(level.get("label"))))
                            .append(" ").append(num(level.get("count"))).append("</span> ");
                }
            }
            if (levelTags.length() > 0) {
                s2Ai.append("<p class=\"stage-note\">").append(levelTags).append("</p>");
            }
            List<Map<String, Object>> overviewSignals = mapList(collusionView.get("signals"));
            if (!overviewSignals.isEmpty()) {
                s2Ai.append("<div class=\"stage-mini-list\">");
                for (int i = 0; i < Math.min(2, overviewSignals.size()); i++) {
                    Map<String, Object> signal = overviewSignals.get(i);
                    s2Ai.append("<div class=\"stage-mini\"><span class=\"badge ")
                            .append(severityBadgeClass("HIGH".equals(str(signal.get("level"))) ? "HIGH" : "MEDIUM"))
                            .append("\">").append(esc(str(signal.get("code")))).append("</span> ")
                            .append(esc(str(signal.get("title"))));
                    if (!str(signal.get("evidence")).isBlank()) {
                        s2Ai.append("<span class=\"hint\"> · ").append(esc(str(signal.get("evidence")))).append("</span>");
                    }
                    s2Ai.append("</div>");
                }
                s2Ai.append("</div>");
            }
            if (aiFindingCount > 0) {
                s2Ai.append("<p class=\"stage-note\">另有 ").append(aiFindingCount)
                        .append(" 条 D 类 AI 围串标结论待核对。</p>");
            }
            s2Ai.append("<p class=\"stage-note\">AI 辅助核验与线索扫描基于规则和已解析文本层，结果仅供人工复核。</p>");
        } else {
            s2Ai.append("<div class=\"banner info\"><b>").append(esc(s2Label)).append("</b><span>")
                    .append(esc(str(collusionView.get("stateMessage")))).append("</span></div>")
                    .append("<p class=\"stage-note\">点击下方按钮运行响应核验与围串标线索扫描。</p>");
        }
        StringBuilder s2Actions = new StringBuilder();
        if (canPrecheck(user) && !bidderRows.isEmpty() && !isSupplier(user)) {
            s2Actions.append("<form class=\"inline-form\" method=\"post\" action=\"/workbench/bid/stage2/run\">")
                    .append(csrf(token)).append(hidden("projectId", pid))
                    .append("<button class=\"btn primary small\" type=\"submit\">AI 核验响应与围串标</button></form>")
                    .append("<span class=\"hint\">按投标人核验 A05/P01 响应，再扫描跨投标人围串标线索</span>");
        } else if (bidderRows.isEmpty()) {
            s2Actions.append("<span class=\"hint\">登记并解析投标文件后可运行阶段二 AI 核验</span>");
        } else if (!canPrecheck(user)) {
            s2Actions.append("<span class=\"hint\">当前角色只读查看阶段结果</span>");
        }
        String s2Card = stageCard("2", "投标方响应与围串标检查",
                "核验投标人对招标要求的响应情况，并检查跨投标人围串标线索",
                s2Tone, s2Label, s2Ai.toString(),
                stageKpi("投标人", bidderRows.size(), "已解析 " + parsedBidders + " 家")
                        + stageKpi("响应核验", num(findingSummary.get("total")), "待复核 " + num(findingSummary.get("pendingReview")))
                        + stageKpi("围串标线索", signalCount, "D 类 AI 结论 " + aiFindingCount)
                        + stageKpi("扫描文本块", num(collusionView.get("scannedBlocks")), "已解析投标文本层"),
                s2Actions.toString(),
                stageLinks(user, pid, new String[][] {
                        {"进入阶段二", "/workbench/bid/stage/bidders"},
                        {"事前审核", "/workbench/bid/precheck"},
                        {"围串标检查", "/workbench/bid/collusion"},
                        {"结论复核", "/workbench/bid/findings"},
                }));

        // ---------- 阶段三：供应商评标 ----------
        int flowTotal = flowRows.size();
        int runningFlows = 0;
        int awaitingFlows = 0;
        int completedFlows = 0;
        int failedFlows = 0;
        for (Map<String, Object> row : flowRows) {
            String st = str(row.get("status"));
            if (BidEvalFlow.RUNNING.equals(st)) {
                runningFlows++;
            } else if (BidEvalFlow.AWAITING_RUBRIC.equals(st)) {
                awaitingFlows++;
            } else if (BidEvalFlow.COMPLETED.equals(st)) {
                completedFlows++;
            } else if (BidEvalFlow.FAILED.equals(st)) {
                failedFlows++;
            }
        }
        Map<String, Object> latestFlow = flowRows.isEmpty() ? Map.of() : flowRows.get(0);
        String latestStatus = str(latestFlow.get("status"));
        String s3Tone;
        String s3Label;
        if (parsedBidders == 0) {
            s3Tone = "warn";
            s3Label = "待投标文件";
        } else if (flowTotal == 0) {
            s3Tone = "warn";
            s3Label = "待发起 AI 评标";
        } else {
            s3Tone = switch (latestStatus) {
                case "COMPLETED" -> "ok";
                case "RUNNING" -> "run";
                case "FAILED" -> "bad";
                case "CANCELLED" -> "muted";
                default -> "warn";
            };
            s3Label = str(latestFlow.get("statusLabel"));
            if (s3Label.isBlank()) {
                s3Label = "评标流程";
            }
        }
        StringBuilder s3Ai = new StringBuilder();
        if (parsedBidders == 0) {
            s3Ai.append("<div class=\"banner info\"><b>等待可评投标人</b><span>阶段三 AI 评标需要至少 1 家已解析投标人；请先完成阶段二投标文件登记与解析。</span></div>");
        } else if (flowTotal == 0) {
            s3Ai.append("<div class=\"banner info\"><b>已具备 ").append(parsedBidders)
                    .append(" 家已解析投标人</b><span>尚未发起 AI 评标流程。前往「评标流程」按 extract → tender → bid_parse → scoring → report 五阶段发起评标，tender 完成后可人工确认评分表。</span></div>");
        } else {
            String flowId = str(latestFlow.get("flowId"));
            s3Ai.append("<div class=\"banner ").append(bannerTone(s3Tone, "warn")).append("\"><b>")
                    .append(esc(str(latestFlow.get("name")).isBlank() ? "最新评标流程" : str(latestFlow.get("name"))))
                    .append("</b><span>").append(esc(s3Label)).append(" · 当前阶段：")
                    .append(esc(str(latestFlow.get("stageLabel")))).append(" · 评分表：")
                    .append(esc(rubricStatusLabel(str(latestFlow.get("rubricStatus"))))).append("</span></div>");
            s3Ai.append("<p class=\"stage-note\">执行中 ").append(runningFlows)
                    .append(" · 待确认评分表 ").append(awaitingFlows)
                    .append(" · 已完成 ").append(completedFlows)
                    .append(" · 失败 ").append(failedFlows).append("。</p>");
            if (BidEvalFlow.COMPLETED.equals(latestStatus) && !flowId.isBlank()) {
                s3Ai.append("<p class=\"stage-note\">评标报告：<a href=\"/api/bid-eval-flows/")
                        .append(esc(enc(flowId))).append("/report?format=html\" target=\"_blank\" rel=\"noopener\">HTML</a> · ")
                        .append("<a href=\"/api/bid-eval-flows/").append(esc(enc(flowId)))
                        .append("/report?format=json\" target=\"_blank\" rel=\"noopener\">JSON</a></p>");
            }
        }
        StringBuilder s3Actions = new StringBuilder();
        if (canPrep(user) && parsedBidders > 0) {
            s3Actions.append("<a class=\"btn primary small\" href=\"")
                    .append(esc(link("/workbench/bid/workflow", user, pid))).append("\">")
                    .append(flowTotal > 0 ? "查看 / 发起 AI 评标" : "发起 AI 评标").append("</a>");
        }
        String s3Card = stageCard("3", "供应商评标",
                "评分测算与 BBMG 五阶段 AI 评标流程：extract → tender → bid_parse → scoring → report",
                s3Tone, s3Label, s3Ai.toString(),
                stageKpi("已解析投标人", parsedBidders, "可参与 AI 评标")
                        + stageKpi("评标流程", flowTotal, "执行中 " + runningFlows)
                        + stageKpi("待确认评分表", awaitingFlows, "tender 完成后人工确认")
                        + stageKpi("已完成", completedFlows, "已生成评标报告"),
                s3Actions.toString(),
                stageLinks(user, pid, new String[][] {
                        {"进入阶段三", "/workbench/bid/stage/evaluation"},
                        {"评分测算", "/workbench/bid/scoring"},
                        {"评标流程", "/workbench/bid/workflow"},
                        {"导出与追溯", "/workbench/bid/artifacts"},
                }));

        StringBuilder sb = new StringBuilder();
        sb.append("<div class=\"page-head\"><div><h1>").append(esc(workbenchTitle(user))).append("</h1>")
                .append("<p class=\"sub\">项目：").append(esc(projectLabel(user, pid)))
                .append("。按三阶段推进 AI 分析与展示：① 招标文件审查 → ② 投标方响应与围串标检查 → ③ 供应商评标。</p></div>")
                .append("<div class=\"right\"><a class=\"btn\" href=\"").append(esc(link("/workbench/bid", user, pid)))
                .append("\">刷新</a><a class=\"btn secondary\" href=\"")
                .append(esc(link("/workbench/bid/documents", user, pid))).append("\">项目文件</a>")
                .append("<a class=\"btn secondary\" href=\"").append(esc(link("/workbench/bid/precheck", user, pid)))
                .append("\">事前审核</a>");
        if (canAccessWriting(user)) {
            sb.append("<a class=\"btn secondary\" href=\"").append(esc(link("/workbench/bid/writing", user, pid)))
                    .append("\">标书撰写</a>");
        }
        sb.append("<a class=\"btn secondary\" href=\"").append(esc(link("/workbench/bid/artifacts", user, pid)))
                .append("\">导出</a></div></div>")
                .append(banners)
                .append(tabs("overview", user, pid))
                .append("<div class=\"metric-grid\">")
                .append(metricCard("项目文件", documentTotal, "最近更新 " + recentDocs.size() + " 份"))
                .append(metricCard("归口条款", num(matrix.get("grandTotal")), "启用条款合计"))
                .append(metricCard("待复核结论", num(findingSummary.get("pendingReview")),
                        "共 " + num(findingSummary.get("total")) + " 条结论"))
                .append(metricCard("导出产物", artifactCount, "可下载清单与报告"))
                .append("</div>")
                .append("<div class=\"stage-grid\">").append(tcCard).append(s2Card).append(s3Card).append("</div>")
                .append(projectSwitch)
                .append("<div class=\"grid\"><section class=\"card\"><div class=\"card-h\"><h2>最近文件</h2>")
                .append("<span class=\"hint\">点击进入文档页完成解析与归口</span><div class=\"acts\">")
                .append("<a class=\"btn secondary small\" href=\"").append(esc(link("/workbench/bid/documents", user, pid)))
                .append("\">全部</a></div></div><div class=\"table-wrap\"><table><thead><tr><th>文件</th><th>类型</th><th>解析</th></tr></thead><tbody>")
                .append(documentRows(recentDocs, false, user, token, pid))
                .append("</tbody></table></div></section>")
                .append("<section class=\"card\"><div class=\"card-h\"><h2>归口分布</h2><span class=\"hint\">仅启用条款</span>")
                .append("<div class=\"acts\"><a class=\"btn secondary small\" href=\"")
                .append(esc(link("/workbench/bid/clauses", user, pid)))
                .append("\">条款清单</a></div></div><div class=\"card-b\">")
                .append(categoryBars(matrix)).append("</div></section></div>");
        return sb.toString();
    }

    private static String stageBidderRows(List<Map<String, Object>> bidderRows, PilotUserPrincipal user, String pid) {
        if (bidderRows.isEmpty()) {
            return "<tr><td colspan=\"6\" class=\"empty\">还没有带投标人全称的投标文件（bid/boq）。请先到「项目文件」上传、填写投标人全称并解析。</td></tr>";
        }
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> row : bidderRows) {
            String subject = str(row.get("subject"));
            long parsed = num(row.get("parsed"));
            long failed = num(row.get("failed"));
            boolean ready = parsed > 0;
            sb.append("<tr><td><b>").append(esc(subject)).append("</b></td>")
                    .append("<td>").append(num(row.get("docCount"))).append("</td>")
                    .append("<td>").append(ready ? badge("ok", "已解析 " + parsed) : badge("warn", failed > 0 ? "解析失败" : "待解析"))
                    .append("</td><td>").append(num(row.get("blocks"))).append("</td>")
                    .append("<td>").append(ready
                            ? "<a class=\"btn secondary small\" href=\""
                                    + esc(link("/workbench/bid/precheck?subject=" + enc(subject), user, pid))
                                    + "\">事前审核</a> <a class=\"btn secondary small\" href=\""
                                    + esc(link("/workbench/bid/findings?subject=" + enc(subject), user, pid))
                                    + "\">响应结论</a> <a class=\"btn secondary small\" href=\""
                                    + esc(link("/workbench/bid/scoring?subject=" + enc(subject), user, pid))
                                    + "\">评分测算</a>"
                            : "<span class=\"hint\">解析完成后可核验响应</span>")
                    .append("</td></tr>");
        }
        return sb.toString();
    }

    private static String stageSignalList(List<Map<String, Object>> signals, int limit) {
        if (signals.isEmpty()) {
            return "<p class=\"empty\">未发现跨投标人联系信息、人员、文件指纹、文本重合或相互引用层面的明显围串标线索。</p>";
        }
        StringBuilder sb = new StringBuilder("<div class=\"stage-signal-list\">");
        int count = Math.min(limit <= 0 ? signals.size() : limit, signals.size());
        for (int i = 0; i < count; i++) {
            Map<String, Object> row = signals.get(i);
            sb.append("<div class=\"stage-signal\"><div class=\"stage-signal-h\">")
                    .append(badge("Level-1".equals(str(row.get("level"))) || "Level-2".equals(str(row.get("level"))) ? "bad"
                            : ("Level-3".equals(str(row.get("level"))) ? "warn" : "muted"), str(row.get("levelLabel"))))
                    .append(" <span class=\"tag\">").append(esc(str(row.get("code")))).append("</span> ")
                    .append("<b>").append(esc(str(row.get("title")))).append("</b></div>")
                    .append("<p>").append(esc(str(row.get("summary")))).append("</p>");
            if (!str(row.get("evidence")).isBlank()) {
                sb.append("<div class=\"evidence\">").append(esc(str(row.get("evidence")))).append("</div>");
            }
            if (!str(row.get("suggestion")).isBlank()) {
                sb.append("<p class=\"stage-note\">建议：").append(esc(str(row.get("suggestion")))).append("</p>");
            }
            sb.append("</div>");
        }
        if (signals.size() > count) {
            sb.append("<p class=\"hint\">仅展示前 ").append(count).append(" 条，共 ").append(signals.size())
                    .append(" 条；前往「围串标检查」查看全部。</p>");
        }
        return sb.append("</div>").toString();
    }

    private static Map<String, Object> map(Object value) {
        return value instanceof Map<?, ?> m ? cast(m) : Map.of();
    }

    private static List<Map<String, Object>> mapList(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> m) {
                out.add(cast(m));
            }
        }
        return out;
    }

    private static String tabs(String active, PilotUserPrincipal user, String pid) {
        if (isSupplier(user)) {
            StringBuilder sb = new StringBuilder("<div class=\"tabs\">");
            sb.append(tab("overview", "/workbench/bid", "总览", active, user, pid));
            sb.append(tab("documents", "/workbench/bid/documents", "项目文件", active, user, pid));
            sb.append(tab("clauses", "/workbench/bid/clauses", "条款归口", active, user, pid));
            sb.append(tab("matrix", "/workbench/bid/matrix", "条款分布", active, user, pid));
            sb.append(tab("precheck", "/workbench/bid/precheck", "事前审核", active, user, pid));
            sb.append(tab("writing", "/workbench/bid/writing", "标书撰写", active, user, pid));
            return sb.append("</div>").toString();
        }
        String activeTop = switch (active) {
            case "tender", "stage-tender", "tender-check", "documents", "clauses", "matrix" -> "stage-tender";
            case "bidders", "stage-bidders", "collusion", "precheck", "findings" -> "stage-bidders";
            case "evaluation", "stage-evaluation", "scoring", "workflow", "artifacts", "writing" -> "stage-evaluation";
            default -> "overview";
        };
        StringBuilder sb = new StringBuilder("<div class=\"tabs stage-tabs\">");
        sb.append(tab("overview", "/workbench/bid", "总览", active, user, pid));
        sb.append(tab("stage-tender", "/workbench/bid/stage/tender", "① 招标文件审查", active, user, pid));
        sb.append(tab("stage-bidders", "/workbench/bid/stage/bidders", "② 响应与围串标", active, user, pid));
        sb.append(tab("stage-evaluation", "/workbench/bid/stage/evaluation", "③ 供应商评标", active, user, pid));
        sb.append("</div><div class=\"tabs sub-tabs\">");
        switch (activeTop) {
            case "stage-tender" -> {
                sb.append(tab("stage-tender", "/workbench/bid/stage/tender", "阶段工作台", active, user, pid));
                sb.append(tab("tender-check", "/workbench/bid/tender-check", "发布前检查", active, user, pid));
                sb.append(tab("documents", "/workbench/bid/documents", "项目文件", active, user, pid));
                sb.append(tab("clauses", "/workbench/bid/clauses", "条款归口", active, user, pid));
                sb.append(tab("matrix", "/workbench/bid/matrix", "条款分布", active, user, pid));
            }
            case "stage-bidders" -> {
                sb.append(tab("stage-bidders", "/workbench/bid/stage/bidders", "阶段工作台", active, user, pid));
                sb.append(tab("precheck", "/workbench/bid/precheck", "事前审核", active, user, pid));
                sb.append(tab("collusion", "/workbench/bid/collusion", "围串标检查", active, user, pid));
                sb.append(tab("findings", "/workbench/bid/findings", "结论复核", active, user, pid));
            }
            case "stage-evaluation" -> {
                sb.append(tab("stage-evaluation", "/workbench/bid/stage/evaluation", "阶段工作台", active, user, pid));
                sb.append(tab("scoring", "/workbench/bid/scoring", "评分测算", active, user, pid));
                sb.append(tab("workflow", "/workbench/bid/workflow", "评标流程", active, user, pid));
                sb.append(tab("artifacts", "/workbench/bid/artifacts", "导出与追溯", active, user, pid));
                if (canAccessWriting(user)) {
                    sb.append(tab("writing", "/workbench/bid/writing", "标书撰写", active, user, pid));
                }
            }
            default -> { }
        }
        if (activeTop.equals("overview")) {
            sb.append(tab("overview", "/workbench/bid", "三阶段总览", active, user, pid));
        }
        return sb.append("</div>").toString();
    }

    private static String tab(String key, String path, String label, String active,
            PilotUserPrincipal user, String pid) {
        return "<a class=\"tab" + (key.equals(active) ? " on" : "") + "\" href=\""
                + link(path, user, pid) + "\">" + label + "</a>";
    }

    private static String link(String path, PilotUserPrincipal user, String pid) {
        if (pid == null || pid.isBlank()) {
            return path;
        }
        if (path.contains("projectId=")) {
            return path;
        }
        String bound = user == null ? null : user.projectId();
        boolean needProject = user != null && ("ADMIN".equals(user.role()) || bound == null
                || bound.isBlank() || !bound.equals(pid));
        if (needProject) {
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
        if (isSupplier(user)) {
            String bound = user.projectId() == null ? "" : user.projectId().trim();
            if (bound.isEmpty()) {
                throw new AccessDeniedException("投标工作台账号未绑定投标项目，请联系管理员在用户管理中绑定");
            }
            if (!bound.equals(pid)) {
                throw new AccessDeniedException("投标工作台账号只能访问绑定的投标项目");
            }
            if (project.orgId() == null || !orgScope.canSeeData(user, project.orgId())) {
                throw new AccessDeniedException("无权访问该投标项目");
            }
            if (!"BIDDER".equalsIgnoreCase(project.bidderRole())) {
                throw new AccessDeniedException("投标工作台账号只能访问投标人项目");
            }
        }
        return pid;
    }

    private static String fallbackProject(PilotUserPrincipal user, String requested) {
        if (requested != null && !requested.isBlank()) {
            return requested.trim();
        }
        return user.projectId();
    }

    private static boolean isSupplier(PilotUserPrincipal user) {
        return user != null && "SUPPLIER".equals(user.role());
    }

    private static boolean canAccessWriting(PilotUserPrincipal user) {
        return isSupplier(user) || (user != null && "ADMIN".equals(user.role()));
    }

    private static boolean canWriteWriting(PilotUserPrincipal user) {
        return isSupplier(user);
    }

    private static void requireWritingAccess(PilotUserPrincipal user) {
        if (!canAccessWriting(user)) {
            throw new AccessDeniedException("标书撰写仅对供应商投标工作台开放；管理员只读，招标侧角色不可访问");
        }
    }

    private static void requireWritingWrite(PilotUserPrincipal user) {
        if (!canWriteWriting(user)) {
            throw new AccessDeniedException("标书撰写仅供应商可编辑，管理员与其他角色只读");
        }
    }

    private static String workbenchTitle(PilotUserPrincipal user) {
        return isSupplier(user) ? "投标工作台" : "招标工作台";
    }

    private static void requireInternal(PilotUserPrincipal user) {
        if (isSupplier(user)) {
            throw new AccessDeniedException("投标工作台账号仅可访问文档准备与事前审核，不可访问招标工作台评标页面");
        }
    }

    private static void requirePrep(PilotUserPrincipal user) {
        if (!"ADMIN".equals(user.role()) && !"SUBMITTER".equals(user.role())) {
            throw new AccessDeniedException("仅提交人与管理员可执行评标侧对照评判、评分测算与流程编排");
        }
    }

    private static boolean canPrep(PilotUserPrincipal user) {
        return "ADMIN".equals(user.role()) || "SUBMITTER".equals(user.role());
    }

    private static void requireDocPrep(PilotUserPrincipal user) {
        if (!canDocPrep(user)) {
            throw new AccessDeniedException("仅提交人、供应商与管理员可执行文件登记、解析与归口");
        }
    }

    private static boolean canDocPrep(PilotUserPrincipal user) {
        return "ADMIN".equals(user.role()) || "SUBMITTER".equals(user.role()) || isSupplier(user);
    }

    private static void requirePrecheck(PilotUserPrincipal user) {
        if (!canPrecheck(user)) {
            throw new AccessDeniedException("仅提交人、供应商与管理员可运行事前审核");
        }
    }

    private static boolean canPrecheck(PilotUserPrincipal user) {
        return "ADMIN".equals(user.role()) || "SUBMITTER".equals(user.role()) || isSupplier(user);
    }

    private static void requirePrecheckReview(PilotUserPrincipal user) {
        if (!canPrecheckReview(user)) {
            throw new AccessDeniedException("仅提交人、审批人与管理员可复核事前审核结论，供应商仅可查看自检结果");
        }
    }

    private static boolean canPrecheckReview(PilotUserPrincipal user) {
        return !isSupplier(user) && (canPrecheck(user) || "APPROVER".equals(user.role()));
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

    private String shell(PilotUserPrincipal user, CsrfToken token, String crumb, String body, String pid) {
        return WorkbenchController.shell(user, token, "bid", crumb, body, pid, projectLabel(user, pid));
    }

    @PostMapping("/projects/create")
    public String createProject(
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam(value = "name", required = false) String name,
            @RequestParam(value = "code", required = false) String code,
            @RequestParam(value = "buyer", required = false) String buyer,
            @RequestParam(value = "stage", required = false) String stage,
            @RequestParam(value = "note", required = false) String note,
            @AuthenticationPrincipal PilotUserPrincipal user,
            RedirectAttributes redirect) {
        String pid = user.projectId();
        try {
            pid = requireProject(user, projectId);
            if (!"ADMIN".equals(user.role())) {
                throw new AccessDeniedException("仅管理员可新建项目");
            }
            String normalizedName = trim(name);
            if (normalizedName == null) {
                throw new IllegalArgumentException("项目名称不能为空");
            }
            if (normalizedName.length() > 255) {
                throw new IllegalArgumentException("项目名称不能超过 255 个字符");
            }
            String normalizedCode = trim(code);
            if (normalizedCode != null && normalizedCode.length() > 64) {
                throw new IllegalArgumentException("项目编号不能超过 64 个字符");
            }
            String normalizedBuyer = trim(buyer);
            if (normalizedBuyer != null && normalizedBuyer.length() > 255) {
                throw new IllegalArgumentException("招标人不能超过 255 个字符");
            }
            String normalizedNote = trim(note);
            if (normalizedNote != null && normalizedNote.length() > 1000) {
                throw new IllegalArgumentException("备注不能超过 1000 个字符");
            }
            String normalizedStage = trim(stage);
            if (normalizedStage == null) {
                normalizedStage = BidConstants.PROJECT_STAGES.get(0);
            }
            if (!BidConstants.PROJECT_STAGES.contains(normalizedStage)) {
                throw new IllegalArgumentException("项目阶段须为："
                        + String.join("/", BidConstants.PROJECT_STAGES));
            }
            String orgId = orgScope.primaryOrgId(user);
            BidProject created = projects.create(user.tenantId(), orgId, normalizedName, normalizedCode,
                    normalizedBuyer, normalizedStage, normalizedNote);
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("name", created.name());
            detail.put("stage", created.stage());
            if (created.code() != null) {
                detail.put("code", created.code());
            }
            if (orgId != null) {
                detail.put("orgId", orgId);
            }
            audit(user, "BID_PROJECT_CREATE", created.projectId(), detail);
            redirect.addFlashAttribute("notice", "项目已创建：" + created.name());
            return "redirect:" + redirectPath("/workbench/bid", user, created.projectId());
        } catch (Exception e) {
            redirect.addFlashAttribute("error", WorkbenchController.message(e));
            return "redirect:" + redirectPath("/workbench/bid", user, pid);
        }
    }

    /** 只列出当前用户组织范围内可切换的项目；管理员可在此新建项目。 */
    private String projectSwitcher(PilotUserPrincipal user, String current, CsrfToken token) {
        List<BidProjectSummary> rows = projects.listSummaries(
                user.tenantId(), orgScope.scopeFor(user).filter(), 50);
        boolean admin = "ADMIN".equals(user.role());
        if (rows.isEmpty() && !admin) {
            return "";
        }
        StringBuilder body = new StringBuilder();
        if (rows.isEmpty()) {
            body.append("<tr><td colspan=\"5\" class=\"empty\">暂无项目，点击上方「新建项目」创建第一个项目。</td></tr>");
        }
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
        String createForm = admin ? projectCreateForm(current, token) : "";
        return "<section class=\"card\"><div class=\"card-h\"><h2>项目列表</h2>"
                + "<span class=\"hint\">按组织范围展示可访问项目</span></div>"
                + "<div class=\"card-b\">" + createForm + "</div>"
                + "<div class=\"table-wrap\"><table><thead><tr><th>项目</th><th>阶段</th>"
                + "<th>文件</th><th>条款</th><th>结论</th></tr></thead><tbody>"
                + body + "</tbody></table></div></section>";
    }

    private static String projectCreateForm(String current, CsrfToken token) {
        StringBuilder stageOptions = new StringBuilder();
        for (String stage : BidConstants.PROJECT_STAGES) {
            stageOptions.append("<option value=\"").append(WorkbenchController.esc(stage)).append("\">")
                    .append(WorkbenchController.esc(BidConstants.PROJECT_STAGE_LABELS.getOrDefault(stage, stage)))
                    .append("</option>");
        }
        return "<details class=\"more\" style=\"margin:0;padding-top:0;border-top:0\">"
                + "<summary><span class=\"lbl-open\">新建项目</span>"
                + "<span class=\"lbl-close\">收起新建项目</span></summary>"
                + "<form class=\"filters\" method=\"post\" action=\"/workbench/bid/projects/create\">"
                + csrf(token) + hidden("projectId", current)
                + "<div><label for=\"newProjectName\">项目名称 <span class=\"hint\">必填</span></label>"
                + "<input id=\"newProjectName\" name=\"name\" type=\"text\" maxlength=\"255\" required"
                + " placeholder=\"如：滨江污水厂提标改造\"></div>"
                + "<div><label for=\"newProjectCode\">项目编号 <span class=\"hint\">可选</span></label>"
                + "<input id=\"newProjectCode\" name=\"code\" type=\"text\" maxlength=\"64\""
                + " placeholder=\"如：BBMG-2026-001\"></div>"
                + "<div><label for=\"newProjectBuyer\">招标人 <span class=\"hint\">可选</span></label>"
                + "<input id=\"newProjectBuyer\" name=\"buyer\" type=\"text\" maxlength=\"255\""
                + " placeholder=\"如：金隅集团\"></div>"
                + "<div><label for=\"newProjectStage\">阶段</label>"
                + "<select id=\"newProjectStage\" name=\"stage\">" + stageOptions + "</select></div>"
                + "<div><label for=\"newProjectNote\">备注 <span class=\"hint\">可选</span></label>"
                + "<input id=\"newProjectNote\" name=\"note\" type=\"text\" maxlength=\"1000\""
                + " placeholder=\"项目说明\"></div>"
                + "<div class=\"filter-actions\"><button class=\"btn primary small\" type=\"submit\">"
                + "创建项目</button><span class=\"hint\">创建后自动进入新项目</span></div>"
                + "</form></details>";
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
