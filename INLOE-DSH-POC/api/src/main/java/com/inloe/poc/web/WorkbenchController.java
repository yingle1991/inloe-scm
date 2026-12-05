package com.inloe.poc.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.document.DocumentTextExtractor;
import com.inloe.poc.persistence.TaskAccess;
import com.inloe.poc.persistence.TaskPersistence;
import com.inloe.poc.persistence.TaskSummary;
import jakarta.servlet.http.HttpServletResponse;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.HtmlUtils;

/**
 * 试点业务工作台：服务端渲染，无内联脚本；写操作全部走表单 + CSRF。
 */
@Controller
public class WorkbenchController {

    private static final Set<String> TERMINAL = Set.of("COMPLETED", "FAILED", "CANCELLED", "TIMEOUT");

    private static final String STYLE = """
            :root { color-scheme: light; }
            * { box-sizing: border-box; }
            body { margin: 0; font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", "PingFang SC", "Microsoft YaHei", sans-serif;
              background: #f3f6f5; color: #17322d; }
            header { background: #0f5c4d; color: #fff; padding: 16px 28px; display: flex; justify-content: space-between;
              align-items: center; gap: 16px; flex-wrap: wrap; }
            header strong { letter-spacing: .04em; }
            header .who { font-size: 13px; color: #d7ebe5; }
            header form { margin: 0; }
            header button { background: rgba(255,255,255,.14); color: #fff; border: 1px solid rgba(255,255,255,.35);
              border-radius: 8px; padding: 7px 14px; cursor: pointer; font-size: 13px; }
            main { max-width: 1080px; margin: 28px auto; padding: 0 20px; display: grid; gap: 18px; }
            .card { background: #fff; border: 1px solid #dbe5e2; border-radius: 14px; padding: 22px 24px; }
            h1 { margin: 0 0 14px; font-size: 20px; }
            h2 { margin: 0 0 14px; font-size: 16px; }
            .grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 14px 20px; }
            label { display: block; font-size: 13px; color: #38544e; margin-bottom: 6px; }
            input[type=text], input[type=file], textarea { width: 100%; border: 1px solid #cfdad7; border-radius: 9px;
              padding: 9px 11px; font-size: 14px; color: #17322d; background: #fbfcfc; outline: none; font-family: inherit; }
            input[type=text]:focus, textarea:focus { border-color: #12a37f; box-shadow: 0 0 0 3px rgba(18,163,127,.14); background: #fff; }
            textarea { min-height: 78px; resize: vertical; }
            .check { display: flex; align-items: center; gap: 8px; margin-top: 23px; font-size: 14px; color: #38544e; }
            .check input { width: 16px; height: 16px; }
            .btn { display: inline-block; border: 0; border-radius: 9px; padding: 10px 18px; cursor: pointer;
              background: #0f5c4d; color: #fff; font-size: 14px; font-weight: 600; }
            .btn:hover { background: #0b4a3e; }
            .btn.secondary { background: #eaf1ef; color: #26564b; }
            .btn.danger { background: #a3281d; }
            .btn.small { padding: 7px 12px; font-size: 13px; }
            .actions { display: flex; gap: 10px; flex-wrap: wrap; margin-top: 16px; align-items: center; }
            .msg { padding: 11px 14px; border-radius: 9px; font-size: 13px; line-height: 1.5; }
            .msg.error { background: #fff1f0; color: #a3281d; border: 1px solid #f3ceca; }
            .msg.ok { background: #eefaf5; color: #12664f; border: 1px solid #c9ecdf; }
            .msg.warn { background: #fff5e0; color: #8a5a00; border: 1px solid #f0dcb4; }
            table { width: 100%; border-collapse: collapse; font-size: 14px; }
            th, td { text-align: left; padding: 10px 8px; border-bottom: 1px solid #edf2f0; vertical-align: middle; }
            th { color: #6b817c; font-weight: 500; font-size: 13px; }
            th:last-child, td:last-child { white-space: nowrap; }
            td a { color: #0f5c4d; font-weight: 600; text-decoration: none; }
            td a:hover { text-decoration: underline; }
            .empty { color: #7c918c; text-align: center; padding: 22px 0; }
            .badge { display: inline-block; padding: 3px 9px; border-radius: 999px; font-size: 12px; font-weight: 600; white-space: nowrap; }
            .badge.ok { background: #e6f7ef; color: #12664f; }
            .badge.warn { background: #fff5e0; color: #8a5a00; }
            .badge.bad { background: #fff1f0; color: #a3281d; }
            .badge.run { background: #e8f1ff; color: #1d4f91; }
            .badge.muted { background: #eef2f1; color: #5d736e; }
            dl { display: grid; grid-template-columns: 130px 1fr; gap: 9px 16px; margin: 0; font-size: 14px; }
            dt { color: #6b817c; }
            dd { margin: 0; font-weight: 600; word-break: break-all; }
            .hint { color: #6b817c; font-size: 13px; line-height: 1.7; margin: 10px 0 0; }
            .event { padding: 7px 0; border-bottom: 1px dashed #e3ece9; font-size: 13px; }
            .event:last-child { border-bottom: 0; }
            .approval { border: 1px solid #e3ebe8; border-radius: 11px; padding: 14px 16px; margin-top: 12px; }
            .approval p { margin: 6px 0; font-size: 14px; }
            .tag { display: inline-block; background: #eef2f1; color: #4f6a64; border-radius: 6px; padding: 1px 7px; font-size: 12px; }
            pre { background: #f6f9f8; border: 1px solid #e3ebe8; border-radius: 10px; padding: 14px; overflow: auto;
              font-size: 12.5px; line-height: 1.55; color: #21463f; white-space: pre-wrap; word-break: break-word; }
            .inline-form { display: inline; }
            @media (max-width: 760px) { .grid { grid-template-columns: 1fr; } table { font-size: 13px; } th:nth-child(3), td:nth-child(3) { display: none; } }
            """;

    private final TaskService tasks;
    private final TaskPersistence persistence;
    private final ObjectMapper mapper;
    private final DocumentTextExtractor extractor;

    public WorkbenchController(
            TaskService tasks,
            TaskPersistence persistence,
            ObjectMapper mapper,
            DocumentTextExtractor extractor) {
        this.tasks = tasks;
        this.persistence = persistence;
        this.mapper = mapper;
        this.extractor = extractor;
    }

    @GetMapping("/")
    public ResponseEntity<String> index(
            @AuthenticationPrincipal PilotUserPrincipal user, CsrfToken csrfToken, Model model) {
        List<TaskSummary> rows = listFor(user);
        String html = page("""
                <header>
                  <strong>INLOE × DSH 业务工作台</strong>
                  <span class="who">__DISPLAY__ · __ROLE__ · __PROJECT__</span>
                  <form method="post" action="/logout">
                    <input type="hidden" name="__CSRF_PARAM__" value="__CSRF_TOKEN__">
                    <button type="submit">退出登录</button>
                  </form>
                </header>
                <main>
                  __BANNERS__
                  __SUBMIT_CARD__
                  <section class="card">
                    <h2>任务看板</h2>
                    <table>
                      <thead><tr><th>任务</th><th>状态</th><th>类型</th><th>项目</th><th>创建人</th><th>创建时间</th></tr></thead>
                      <tbody>__TASK_ROWS__</tbody>
                    </table>
                    <p class="hint">提交人仅看到自己创建的任务；审批人看到本项目任务；管理员看到本租户任务。</p>
                  </section>
                </main>
                """,
                values(
                        "__DISPLAY__", esc(user.displayName()),
                        "__ROLE__", esc(roleLabel(user.role())),
                        "__PROJECT__", esc(projectLabel(user)),
                        "__CSRF_PARAM__", esc(csrfToken.getParameterName()),
                        "__CSRF_TOKEN__", esc(csrfToken.getToken()),
                        "__BANNERS__", banners(model),
                        "__SUBMIT_CARD__", submitCard(user, csrfToken),
                        "__TASK_ROWS__", taskRows(rows)));
        return html(html);
    }

    @PostMapping("/workbench/tasks")
    public String create(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "requirements", required = false) String requirements,
            @RequestParam(value = "approvalRequired", required = false) String approvalRequired,
            @RequestParam(value = "projectId", required = false) String projectId,
            @AuthenticationPrincipal PilotUserPrincipal user,
            RedirectAttributes redirect) {
        try {
            String content = extractor.extract(file);
            String project = "ADMIN".equals(user.role()) ? trimToNull(projectId) : user.projectId();
            if (project == null) {
                throw new IllegalArgumentException("请填写项目编号");
            }
            Map<String, Object> upload = tasks.uploadFile(filename(file), content, user);
            Object fileId = upload.get("fileId");
            if (fileId == null) {
                throw new IllegalStateException("文件上传未返回 fileId");
            }
            ApiDtos.CreateTaskRequest request = new ApiDtos.CreateTaskRequest(
                    user.tenantId(),
                    project,
                    "BID_DOCUMENT_ANALYSIS",
                    "bid-analysis",
                    "web-" + UUID.randomUUID().toString().replace("-", "").substring(0, 20),
                    new ApiDtos.CreateTaskRequest.Input(List.of(String.valueOf(fileId)), trimToNull(requirements)),
                    new ApiDtos.CreateTaskRequest.Context("project", approvalRequired != null, null, null));
            Map<String, Object> response = tasks.create(request, user);
            redirect.addFlashAttribute("notice", "任务已提交：" + response.get("taskId"));
            return "redirect:/workbench/tasks/" + safeTaskId(String.valueOf(response.get("taskId")));
        } catch (Exception e) {
            redirect.addFlashAttribute("error", message(e));
            return "redirect:/";
        }
    }

    @GetMapping("/workbench/tasks/{taskId}")
    public ResponseEntity<String> detail(
            @PathVariable String taskId,
            @AuthenticationPrincipal PilotUserPrincipal user,
            CsrfToken csrfToken,
            Model model) {
        Map<String, Object> snapshot;
        TaskAccess access;
        try {
            snapshot = tasks.get(taskId, user);
            access = persistence.findTaskAccess(taskId).orElse(null);
        } catch (TaskNotFoundException e) {
            return html(errorPage("任务不存在", message(e), user, csrfToken), HttpServletResponse.SC_NOT_FOUND);
        } catch (Exception e) {
            return html(errorPage("任务详情加载失败", message(e), user, csrfToken), HttpServletResponse.SC_OK);
        }
        String html = page("""
                <header>
                  <strong>INLOE × DSH 业务工作台</strong>
                  <a class="who" href="/" style="color:#d7ebe5">← 返回任务看板</a>
                  <form method="post" action="/logout">
                    <input type="hidden" name="__CSRF_PARAM__" value="__CSRF_TOKEN__">
                    <button type="submit">退出登录</button>
                  </form>
                </header>
                <main>
                  __BANNERS__
                  <section class="card">
                    <h1>__TASK_ID__ <span class="badge __STATE_CLASS__">__STATE__</span></h1>
                    <dl>
                      <dt>项目</dt><dd>__PROJECT__</dd>
                      <dt>任务类型</dt><dd>__TASK_TYPE__</dd>
                      <dt>审批要求</dt><dd>__APPROVAL_REQUIRED__</dd>
                      <dt>工具调用</dt><dd>__TOOL_CALLS__</dd>
                      <dt>最后事件</dt><dd>__LAST_EVENT__</dd>
                      <dt>错误码</dt><dd>__ERROR_CODE__</dd>
                    </dl>
                    <div class="actions">
                      <a class="btn secondary small" href="/workbench/tasks/__TASK_ID__">刷新状态</a>
                      __CANCEL_FORM__
                    </div>
                    __DETAIL_MESSAGE__
                  </section>
                  <section class="card">
                    <h2>审批</h2>
                    __APPROVALS__
                  </section>
                  <section class="card">
                    <h2>最近事件</h2>
                    __EVENTS__
                  </section>
                  <section class="card">
                    <h2>分析结果</h2>
                    <pre>__RESULT__</pre>
                  </section>
                </main>
                """,
                values(
                        "__DISPLAY__", esc(user.displayName()),
                        "__ROLE__", esc(roleLabel(user.role())),
                        "__PROJECT__", esc(projectLabel(user)),
                        "__CSRF_PARAM__", esc(csrfToken.getParameterName()),
                        "__CSRF_TOKEN__", esc(csrfToken.getToken()),
                        "__BANNERS__", banners(model),
                        "__TASK_ID__", esc(taskId),
                        "__STATE_CLASS__", stateClass(str(snapshot.get("state"))),
                        "__STATE__", esc(stateLabel(str(snapshot.get("state")))),
                        "__TASK_TYPE__", esc(str(snapshot.get("taskType"))),
                        "__APPROVAL_REQUIRED__", Boolean.TRUE.equals(snapshot.get("approvalRequired")) ? "是" : "否",
                        "__TOOL_CALLS__", esc(str(snapshot.get("toolCallCount"))),
                        "__LAST_EVENT__", esc(str(snapshot.get("lastEventId"))),
                        "__ERROR_CODE__", esc(str(snapshot.get("errorCode"))),
                        "__CANCEL_FORM__", cancelForm(taskId, snapshot, access, user, csrfToken),
                        "__DETAIL_MESSAGE__", detailNotice(snapshot),
                        "__APPROVALS__", approvals(taskId, snapshot, access, user, csrfToken),
                        "__EVENTS__", events(snapshot),
                        "__RESULT__", result(snapshot)));
        return html(html);
    }

    @PostMapping("/workbench/tasks/{taskId}/approve")
    public String approve(
            @PathVariable String taskId,
            @RequestParam("approvalId") String approvalId,
            @RequestParam("decision") String decision,
            @RequestParam(value = "reason", required = false) String reason,
            @AuthenticationPrincipal PilotUserPrincipal user,
            RedirectAttributes redirect) {
        String id = safeTaskId(taskId);
        try {
            if (!"approve".equals(decision) && !"reject".equals(decision)) {
                throw new IllegalArgumentException("审批结论不合法");
            }
            tasks.approve(taskId, new ApiDtos.ApprovalRequest(approvalId, decision, null, reason), user);
            redirect.addFlashAttribute("notice", "approve".equals(decision) ? "已通过审批" : "已拒绝");
        } catch (Exception e) {
            redirect.addFlashAttribute("error", message(e));
        }
        return "redirect:/workbench/tasks/" + id;
    }

    @PostMapping("/workbench/tasks/{taskId}/cancel")
    public String cancel(
            @PathVariable String taskId,
            @AuthenticationPrincipal PilotUserPrincipal user,
            RedirectAttributes redirect) {
        String id = safeTaskId(taskId);
        try {
            tasks.cancel(taskId, user);
            redirect.addFlashAttribute("notice", "任务已取消");
        } catch (Exception e) {
            redirect.addFlashAttribute("error", message(e));
        }
        return "redirect:/workbench/tasks/" + id;
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public String tooLarge(RedirectAttributes redirect) {
        redirect.addFlashAttribute("error", "文件过大，单文件上限 10MB");
        return "redirect:/";
    }

    private List<TaskSummary> listFor(PilotUserPrincipal user) {
        String projectId = "ADMIN".equals(user.role()) ? null : user.projectId();
        if (!"ADMIN".equals(user.role()) && projectId == null) {
            return List.of();
        }
        String createdBy = "SUBMITTER".equals(user.role()) ? user.userId() : null;
        return persistence.listTasks(user.tenantId(), projectId, createdBy, 50);
    }

    private static String submitCard(PilotUserPrincipal user, CsrfToken token) {
        if (!"SUBMITTER".equals(user.role()) && !"ADMIN".equals(user.role())) {
            return """
                    <section class="card">
                      <h2>提交招标文件</h2>
                      <p class="hint">当前角色为审批人，提交任务请使用提交人账号。</p>
                    </section>
                    """;
        }
        String projectField = "ADMIN".equals(user.role())
                ? """
                  <div>
                    <label for="projectId">项目编号</label>
                    <input id="projectId" name="projectId" type="text" placeholder="如 project_001" required>
                  </div>
                  """
                : """
                  <div>
                    <label>项目</label>
                    <input type="text" value="__PROJECT__" disabled>
                  </div>
                  """.replace("__PROJECT__", esc(projectLabel(user)));
        return """
                <section class="card">
                  <h2>提交招标文件</h2>
                  <form method="post" action="/workbench/tasks" enctype="multipart/form-data">
                    <input type="hidden" name="__CSRF_PARAM__" value="__CSRF_TOKEN__">
                    <div class="grid">
                      <div>
                        <label for="file">招标文件（PDF / Word / 文本，≤ 10MB）</label>
                        <input id="file" name="file" type="file"
                          accept=".pdf,.doc,.docx,.txt,.md,application/pdf,application/msword,application/vnd.openxmlformats-officedocument.wordprocessingml.document,text/plain" required>
                      </div>
                      __PROJECT_FIELD__
                      <div>
                        <label for="requirements">分析要求（可选）</label>
                        <input id="requirements" name="requirements" type="text" placeholder="如：重点识别资格条件和评分标准">
                      </div>
                      <label class="check"><input type="checkbox" name="approvalRequired" checked> 结果写入前需要审批</label>
                    </div>
                    <div class="actions"><button class="btn" type="submit">提交分析任务</button></div>
                  </form>
                  <p class="hint">支持 PDF、Word（.doc/.docx）和纯文本（.txt/.md），单文件上限 10MB；扫描件需先 OCR。生产将改为对象存储直传与病毒扫描。</p>
                </section>
                """
                .replace("__CSRF_PARAM__", esc(token.getParameterName()))
                .replace("__CSRF_TOKEN__", esc(token.getToken()))
                .replace("__PROJECT_FIELD__", projectField);
    }

    private static String taskRows(List<TaskSummary> rows) {
        if (rows.isEmpty()) {
            return "<tr><td colspan=\"6\" class=\"empty\">暂无任务</td></tr>";
        }
        StringBuilder sb = new StringBuilder();
        for (TaskSummary row : rows) {
            sb.append("<tr><td><a href=\"/workbench/tasks/")
                    .append(esc(safeTaskId(row.taskId())))
                    .append("\">")
                    .append(esc(row.taskId()))
                    .append("</a></td><td><span class=\"badge ")
                    .append(stateClass(row.state()))
                    .append("\">")
                    .append(esc(stateLabel(row.state())))
                    .append("</span></td><td>")
                    .append(esc(row.taskType()))
                    .append("</td><td>")
                    .append(esc(row.projectId()))
                    .append("</td><td>")
                    .append(esc(row.creator() == null ? "—" : row.creator()))
                    .append("</td><td>")
                    .append(esc(row.createdAt()))
                    .append("</td></tr>");
        }
        return sb.toString();
    }

    private static String cancelForm(
            String taskId, Map<String, Object> snapshot, TaskAccess access,
            PilotUserPrincipal user, CsrfToken token) {
        if (TERMINAL.contains(str(snapshot.get("state")))) {
            return "";
        }
        boolean owner = access != null && user.userId().equals(access.createdBy());
        if (!owner && !"ADMIN".equals(user.role())) {
            return "";
        }
        return """
                <form class="inline-form" method="post" action="/workbench/tasks/__TASK_ID__/cancel">
                  <input type="hidden" name="__CSRF_PARAM__" value="__CSRF_TOKEN__">
                  <button class="btn danger small" type="submit">取消任务</button>
                </form>
                """
                .replace("__TASK_ID__", esc(safeTaskId(taskId)))
                .replace("__CSRF_PARAM__", esc(token.getParameterName()))
                .replace("__CSRF_TOKEN__", esc(token.getToken()));
    }

    private static String detailNotice(Map<String, Object> snapshot) {
        if (!Boolean.TRUE.equals(snapshot.get("degraded"))) {
            return "";
        }
        String reason = str(snapshot.get("degradedReason"));
        String label = "GATEWAY_UNREACHABLE".equals(reason) ? "网关不可达" : "网关暂不可用";
        return "<p class=\"msg warn\">" + esc(label)
                + "，当前展示本地最近投影；待审批明细暂不可查，可稍后刷新。</p>";
    }

    private static String events(Map<String, Object> snapshot) {
        if (!(snapshot.get("events") instanceof List<?> list) || list.isEmpty()) {
            return "<p class=\"hint\">暂无本地事件。</p>";
        }
        StringBuilder sb = new StringBuilder();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> event)) {
                continue;
            }
            sb.append("<div class=\"event\"><span class=\"tag\">#")
                    .append(esc(str(event.get("seq"))))
                    .append("</span> <strong>")
                    .append(esc(str(event.get("type"))))
                    .append("</strong> <span class=\"hint\">")
                    .append(esc(str(event.get("at"))))
                    .append("</span></div>");
        }
        return sb.toString();
    }

    private static String approvals(
            String taskId, Map<String, Object> snapshot, TaskAccess access,
            PilotUserPrincipal user, CsrfToken token) {
        if (!(snapshot.get("approvals") instanceof List<?> list) || list.isEmpty()) {
            boolean available = !Boolean.FALSE.equals(snapshot.get("approvalsAvailable"));
            return available
                    ? "<p class=\"hint\">暂无审批记录。</p>"
                    : "<p class=\"hint\">网关暂不可用，待审批明细暂不可查。</p>";
        }
        boolean approver = "APPROVER".equals(user.role()) || "ADMIN".equals(user.role());
        boolean notCreator = access == null || access.createdBy() == null
                || !user.userId().equals(access.createdBy());
        boolean canApprove = approver && notCreator;
        StringBuilder sb = new StringBuilder();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> approval)) {
                continue;
            }
            boolean resolved = Boolean.TRUE.equals(approval.get("resolved"));
            String decision = str(approval.get("decision"));
            sb.append("<div class=\"approval\"><p><strong>")
                    .append(esc(str(approval.get("tool"))))
                    .append("</strong> <span class=\"tag\">")
                    .append(esc(str(approval.get("level"))))
                    .append("</span></p><p class=\"hint\">")
                    .append(esc(str(approval.get("reason"))))
                    .append("</p>");
            if (!resolved) {
                sb.append("<p>待审批 · 申请时间 ").append(esc(str(approval.get("requestedAt")))).append("</p>");
                if (canApprove) {
                    sb.append("""
                            <form method="post" action="/workbench/tasks/__TASK_ID__/approve">
                              <input type="hidden" name="__CSRF_PARAM__" value="__CSRF_TOKEN__">
                              <input type="hidden" name="approvalId" value="__APPROVAL_ID__">
                              <label for="reason-__APPROVAL_ID__">审批意见（可选）</label>
                              <textarea id="reason-__APPROVAL_ID__" name="reason" placeholder="填写通过或拒绝的依据"></textarea>
                              <div class="actions">
                                <button class="btn small" type="submit" name="decision" value="approve">通过</button>
                                <button class="btn danger small" type="submit" name="decision" value="reject">拒绝</button>
                              </div>
                            </form>
                            """
                            .replace("__TASK_ID__", esc(safeTaskId(taskId)))
                            .replace("__CSRF_PARAM__", esc(token.getParameterName()))
                            .replace("__CSRF_TOKEN__", esc(token.getToken()))
                            .replace("__APPROVAL_ID__", esc(str(approval.get("approvalId")))));
                } else {
                    sb.append("<p class=\"hint\">当前账号不能审批该任务（需审批人角色，且不能审批自己创建的任务）。</p>");
                }
            } else {
                sb.append("<p>已")
                        .append("approve".equals(decision) ? "通过" : "拒绝")
                        .append(" · 审批人 ")
                        .append(esc(str(approval.get("reviewerId"))))
                        .append(" · ")
                        .append(esc(str(approval.get("resolvedAt"))))
                        .append("</p>");
            }
            sb.append("</div>");
        }
        return sb.toString();
    }

    private String result(Map<String, Object> snapshot) {
        Object result = snapshot.get("result");
        if (result == null) {
            return "任务尚未产出结果。";
        }
        try {
            return esc(mapper.writerWithDefaultPrettyPrinter().writeValueAsString(result));
        } catch (Exception e) {
            return "结果无法序列化：" + esc(e.getMessage());
        }
    }

    private static String errorPage(String title, String message, PilotUserPrincipal user, CsrfToken token) {
        return page("""
                <header>
                  <strong>INLOE × DSH 业务工作台</strong>
                  <span class="who">__DISPLAY__ · __ROLE__</span>
                  <form method="post" action="/logout">
                    <input type="hidden" name="__CSRF_PARAM__" value="__CSRF_TOKEN__">
                    <button type="submit">退出登录</button>
                  </form>
                </header>
                <main>
                  <section class="card">
                    <h1>__TITLE__</h1>
                    <p class="msg error">__MESSAGE__</p>
                    <div class="actions"><a class="btn secondary small" href="/">返回任务看板</a></div>
                  </section>
                </main>
                """,
                values(
                        "__DISPLAY__", esc(user.displayName()),
                        "__ROLE__", esc(roleLabel(user.role())),
                        "__CSRF_PARAM__", esc(token.getParameterName()),
                        "__CSRF_TOKEN__", esc(token.getToken()),
                        "__TITLE__", esc(title),
                        "__MESSAGE__", esc(message)));
    }

    private static String banners(Model model) {
        Object error = model.getAttribute("error");
        Object notice = model.getAttribute("notice");
        StringBuilder sb = new StringBuilder();
        if (notice != null) {
            sb.append("<p class=\"msg ok\">").append(esc(String.valueOf(notice))).append("</p>");
        }
        if (error != null) {
            sb.append("<p class=\"msg error\">").append(esc(String.valueOf(error))).append("</p>");
        }
        return sb.toString();
    }

    private static String page(String body, Map<String, String> values) {
        String html = """
                <!doctype html>
                <html lang="zh-CN">
                <head>
                  <meta charset="utf-8">
                  <meta name="viewport" content="width=device-width, initial-scale=1">
                  <title>业务工作台 · INLOE 试点</title>
                  <style>__STYLE__</style>
                </head>
                <body>
                __BODY__
                </body>
                </html>
                """
                .replace("__STYLE__", STYLE)
                .replace("__BODY__", body);
        for (Map.Entry<String, String> entry : values.entrySet()) {
            html = html.replace(entry.getKey(), entry.getValue() == null ? "" : entry.getValue());
        }
        return html;
    }

    private static Map<String, String> values(String... pairs) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            map.put(pairs[i], pairs[i + 1]);
        }
        return map;
    }

    private static ResponseEntity<String> html(String body) {
        return ResponseEntity.ok().contentType(MediaType.TEXT_HTML).body(body);
    }

    private static ResponseEntity<String> html(String body, int status) {
        return ResponseEntity.status(status).contentType(MediaType.TEXT_HTML).body(body);
    }

    private static String filename(MultipartFile file) {
        String original = file.getOriginalFilename();
        if (original == null || original.isBlank()) {
            return "招标文件.txt";
        }
        String normalized = original.replace('\\', '/');
        return normalized.substring(normalized.lastIndexOf('/') + 1);
    }

    private String message(Throwable error) {
        if (error instanceof AccessDeniedException) {
            return "无权执行该操作";
        }
        if (error instanceof RestClientResponseException response) {
            String body = response.getResponseBodyAsString();
            try {
                Map<?, ?> parsed = mapper.readValue(body, Map.class);
                if (parsed.get("error") instanceof Map<?, ?> detail && detail.get("message") != null) {
                    return String.valueOf(detail.get("message"));
                }
            } catch (Exception ignored) {
                // 非标准错误体，退回状态码
            }
            return "网关返回 " + response.getStatusCode().value();
        }
        if (error instanceof RestClientException) {
            return "网关暂不可用，请稍后重试";
        }
        String text = error.getMessage();
        return text == null || text.isBlank() ? "操作失败" : text;
    }

    private static String roleLabel(String role) {
        return switch (role) {
            case "ADMIN" -> "管理员";
            case "SUBMITTER" -> "提交人";
            case "APPROVER" -> "审批人";
            default -> role;
        };
    }

    private static String projectLabel(PilotUserPrincipal user) {
        return user.projectId() == null ? "全部项目" : user.projectId();
    }

    private static String stateLabel(String state) {
        return switch (state) {
            case "CREATED" -> "已创建";
            case "AUTHORIZED" -> "已授权";
            case "QUEUED" -> "排队中";
            case "RUNNING" -> "执行中";
            case "WAITING_APPROVAL" -> "待审批";
            case "COMPLETED" -> "已完成";
            case "FAILED" -> "失败";
            case "CANCELLED" -> "已取消";
            case "TIMEOUT" -> "超时";
            default -> state;
        };
    }

    private static String stateClass(String state) {
        return switch (state) {
            case "COMPLETED" -> "ok";
            case "FAILED", "TIMEOUT" -> "bad";
            case "CANCELLED" -> "muted";
            case "WAITING_APPROVAL" -> "warn";
            case "RUNNING", "QUEUED", "AUTHORIZED", "CREATED" -> "run";
            default -> "muted";
        };
    }

    private static String safeTaskId(String taskId) {
        return taskId == null ? "" : taskId.replaceAll("[^A-Za-z0-9_-]", "");
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String esc(String value) {
        return HtmlUtils.htmlEscape(value == null ? "" : value);
    }
}
