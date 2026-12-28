package com.inloe.poc.web;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.bid.tools.BidToolContext;
import com.inloe.poc.bid.tools.BidToolException;
import com.inloe.poc.hr.HrOntologyResolveTool;
import com.inloe.poc.hr.HrTalentProfileTool;
import com.inloe.poc.hr.HrTalentRecommendTool;
import com.inloe.poc.hr.HrTalentReserveTool;
import com.inloe.poc.persistence.TaskPersistence;
import jakarta.servlet.http.HttpServletResponse;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * 人资工作台：业务工作台内的人才洞察流程界面，复用 HR 数字员工（sol-hr-employee-service-assistant）
 * 同一套 T1 只读 HR 工具（本体语义解析 + 人才画像 / 岗位人才推荐 / 岗位人才储备）。
 * 仅 ADMIN / ANALYST 可访问；写操作（查询）走表单 + CSRF，执行结果写审计且不记录查询明文与结果正文。
 */
@Controller
@RequestMapping("/workbench/hr")
public class HrWorkbenchController {

    private static final Logger log = LoggerFactory.getLogger(HrWorkbenchController.class);

    private static final String SCENE_PROFILE = "profile";
    private static final String SCENE_RECOMMEND = "recommend";
    private static final String SCENE_RESERVE = "reserve";

    private static final String TOOL_ONTOLOGY = "inloe_hr_ontology_resolve";
    private static final String TOOL_PROFILE = "inloe_hr_talent_profile";
    private static final String TOOL_RECOMMEND = "inloe_hr_talent_recommend";
    private static final String TOOL_RESERVE = "inloe_hr_talent_reserve";

    private static final String AGENT_PROFILE = "sol-hr-employee-service-assistant";
    private static final String AGENT_LABEL = "HR 员工服务与人才数据助手";
    private static final String AUDIT_ACTION = "HR_WORKBENCH_RUN";

    private static final Set<String> KINDS = Set.of("tech", "mgmt", "campus");

    private static final Map<String, Scene> SCENES = scenes();

    private final HrOntologyResolveTool ontologyTool;
    private final HrTalentProfileTool profileTool;
    private final HrTalentRecommendTool recommendTool;
    private final HrTalentReserveTool reserveTool;
    private final TaskPersistence persistence;

    public HrWorkbenchController(HrOntologyResolveTool ontologyTool, HrTalentProfileTool profileTool,
            HrTalentRecommendTool recommendTool, HrTalentReserveTool reserveTool,
            TaskPersistence persistence) {
        this.ontologyTool = ontologyTool;
        this.profileTool = profileTool;
        this.recommendTool = recommendTool;
        this.reserveTool = reserveTool;
        this.persistence = persistence;
    }

    @GetMapping
    public ResponseEntity<String> page(
            @RequestParam(value = "scene", required = false) String sceneParam,
            @RequestParam(value = "keyword", required = false) String keyword,
            @AuthenticationPrincipal PilotUserPrincipal user, CsrfToken token) {
        if (!allowed(user)) {
            return denied(user, token);
        }
        String scene = SCENES.containsKey(trim(sceneParam)) ? trim(sceneParam) : SCENE_PROFILE;
        FormValues form = new FormValues(scene);
        if (SCENE_RECOMMEND.equals(scene) || SCENE_RESERVE.equals(scene)) {
            form.keyword = trim(keyword);
        }
        String body = renderBody(user, token, scene, form, null);
        return WorkbenchController.html(WorkbenchController.page(
                WorkbenchController.shell(user, token, "hr", "人资工作台", body), Map.of()));
    }

    @PostMapping("/run")
    public ResponseEntity<String> run(
            @RequestParam(value = "scene", required = false) String sceneParam,
            @RequestParam(value = "key", required = false) String key,
            @RequestParam(value = "kind", required = false) String kind,
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "top", required = false) String top,
            @RequestParam(value = "pool", required = false) String pool,
            @RequestParam(value = "minWorkYears", required = false) String minWorkYears,
            @RequestParam(value = "maxWorkYears", required = false) String maxWorkYears,
            @AuthenticationPrincipal PilotUserPrincipal user, CsrfToken token) {
        if (!allowed(user)) {
            return denied(user, token);
        }
        String scene = trim(sceneParam);
        if (!SCENES.containsKey(scene)) {
            return WorkbenchController.html(WorkbenchController.errorPage(
                    "人资工作台", "不支持的洞察场景，请从人才画像、岗位人才推荐、岗位人才储备中选择。", user, token),
                    HttpServletResponse.SC_BAD_REQUEST);
        }
        Scene def = SCENES.get(scene);
        FormValues form = new FormValues(scene);
        form.key = trim(key);
        form.kind = trim(kind);
        form.keyword = trim(keyword);
        form.top = trim(top);
        form.pool = trim(pool);
        form.minWorkYears = trim(minWorkYears);
        form.maxWorkYears = trim(maxWorkYears);
        if (SCENE_RECOMMEND.equals(scene) || SCENE_RESERVE.equals(scene)) {
            if (form.top.isEmpty()) {
                form.top = "10";
            }
        }
        if (SCENE_RECOMMEND.equals(scene) && form.pool.isEmpty()) {
            form.pool = "300";
        }

        long start = System.nanoTime();
        RunOutcome outcome = new RunOutcome();
        outcome.scene = scene;
        outcome.toolName = def.tool();

        Map<String, Object> toolParams = new LinkedHashMap<>();
        List<String> paramKeys = new ArrayList<>();
        String mentions;
        String context;
        try {
            switch (scene) {
                case SCENE_PROFILE -> {
                    validateKey(form.key);
                    validateKind(form.kind);
                    toolParams.put("key", form.key);
                    paramKeys.add("key");
                    if (!form.kind.isEmpty()) {
                        toolParams.put("kind", form.kind);
                        paramKeys.add("kind");
                    }
                    mentions = "人才画像,在职";
                    context = "人资工作台-人才画像";
                    outcome.scopeSummary = "对象 " + form.key + " · " + kindLabel(form.kind);
                }
                case SCENE_RECOMMEND -> {
                    validateKeyword(form.keyword);
                    Integer topValue = parseIntRange("top", form.top, 1, 20);
                    Integer poolValue = parseIntRange("pool", form.pool, 50, 1000);
                    Double minValue = parseDoubleRange("minWorkYears", form.minWorkYears, 0, 60);
                    Double maxValue = parseDoubleRange("maxWorkYears", form.maxWorkYears, 0, 60);
                    if (minValue != null && maxValue != null && minValue > maxValue) {
                        throw BidToolException.badParam("minWorkYears 不能大于 maxWorkYears");
                    }
                    toolParams.put("keyword", form.keyword);
                    paramKeys.add("keyword");
                    if (topValue != null) {
                        toolParams.put("top", topValue);
                        paramKeys.add("top");
                    }
                    if (poolValue != null) {
                        toolParams.put("pool", poolValue);
                        paramKeys.add("pool");
                    }
                    if (minValue != null) {
                        toolParams.put("minWorkYears", minValue);
                        paramKeys.add("minWorkYears");
                    }
                    if (maxValue != null) {
                        toolParams.put("maxWorkYears", maxValue);
                        paramKeys.add("maxWorkYears");
                    }
                    mentions = mentionText(form.keyword) + ",在职";
                    context = "人资工作台-岗位人才推荐";
                    outcome.scopeSummary = "岗位 " + form.keyword + " · Top " + form.top + " · 人才池 " + form.pool
                            + workYearsLabel(form.minWorkYears, form.maxWorkYears);
                }
                case SCENE_RESERVE -> {
                    validateKeyword(form.keyword);
                    Integer topValue = parseIntRange("top", form.top, 1, 20);
                    toolParams.put("keyword", form.keyword);
                    paramKeys.add("keyword");
                    if (topValue != null) {
                        toolParams.put("top", topValue);
                        paramKeys.add("top");
                    }
                    mentions = mentionText(form.keyword) + ",后备梯队,在职";
                    context = "人资工作台-岗位人才储备";
                    outcome.scopeSummary = "岗位 " + form.keyword + " · Top " + form.top;
                }
                default -> throw BidToolException.badParam("不支持的洞察场景");
            }
        } catch (BidToolException e) {
            outcome.paramKeys = paramKeys;
            outcome.failedStage = "validate";
            outcome.errorCode = e.code();
            outcome.errorMessage = e.getMessage();
            outcome.totalMs = elapsedMs(start);
            auditRun(user, scene, def.tool(), def.tool(), "REJECTED", outcome.totalMs, -1, -1,
                    null, false, paramKeys, e.code());
            return renderRunPage(user, token, scene, form, outcome, HttpServletResponse.SC_BAD_REQUEST);
        }
        outcome.paramKeys = paramKeys;

        long ontologyStart = System.nanoTime();
        Map<String, Object> ontologyResult;
        try {
            ontologyResult = safeMap(ontologyTool.execute(toolContext(user), Map.of(
                    "mentions", mentions,
                    "context", context)));
            outcome.ontologyMs = elapsedMs(ontologyStart);
            outcome.ontologyResult = ontologyResult.isEmpty() ? null : ontologyResult;
        } catch (BidToolException e) {
            outcome.ontologyMs = elapsedMs(ontologyStart);
            outcome.failedStage = "ontology";
            outcome.errorCode = e.code();
            outcome.errorMessage = e.getMessage();
            outcome.totalMs = elapsedMs(start);
            auditRun(user, scene, def.tool(), TOOL_ONTOLOGY, "ERROR", outcome.totalMs, outcome.ontologyMs, -1,
                    null, false, paramKeys, e.code());
            log.warn("人资工作台语义解析失败 scene={} code={} elapsedMs={}", scene, e.code(), outcome.totalMs);
            return renderRunPage(user, token, scene, form, outcome, statusFor(e));
        } catch (RuntimeException e) {
            outcome.ontologyMs = elapsedMs(ontologyStart);
            outcome.failedStage = "ontology";
            outcome.errorCode = BidToolException.EXEC_FAILED;
            outcome.errorMessage = "HR 语义口径解析失败，请稍后重试";
            outcome.totalMs = elapsedMs(start);
            auditRun(user, scene, def.tool(), TOOL_ONTOLOGY, "ERROR", outcome.totalMs, outcome.ontologyMs, -1,
                    null, false, paramKeys, outcome.errorCode);
            log.warn("人资工作台语义解析异常 scene={} elapsedMs={}", scene, outcome.totalMs, e);
            return renderRunPage(user, token, scene, form, outcome, HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
        }

        long toolStart = System.nanoTime();
        Map<String, Object> raw;
        outcome.toolAttempted = true;
        try {
            raw = switch (scene) {
                case SCENE_PROFILE -> profileTool.execute(toolContext(user), toolParams);
                case SCENE_RECOMMEND -> recommendTool.execute(toolContext(user), toolParams);
                case SCENE_RESERVE -> reserveTool.execute(toolContext(user), toolParams);
                default -> throw BidToolException.badParam("不支持的洞察场景");
            };
            outcome.toolMs = elapsedMs(toolStart);
        } catch (BidToolException e) {
            outcome.toolMs = elapsedMs(toolStart);
            outcome.failedStage = "tool";
            outcome.errorCode = e.code();
            outcome.errorMessage = e.getMessage();
            outcome.totalMs = elapsedMs(start);
            auditRun(user, scene, def.tool(), TOOL_ONTOLOGY + "," + def.tool(), "ERROR", outcome.totalMs,
                    outcome.ontologyMs, outcome.toolMs, null, false, paramKeys, e.code());
            log.warn("人资工作台工具执行失败 scene={} tool={} code={} elapsedMs={}",
                    scene, def.tool(), e.code(), outcome.totalMs);
            return renderRunPage(user, token, scene, form, outcome, statusFor(e));
        } catch (RuntimeException e) {
            outcome.toolMs = elapsedMs(toolStart);
            outcome.failedStage = "tool";
            outcome.errorCode = BidToolException.EXEC_FAILED;
            outcome.errorMessage = "HR 只读工具执行失败，请稍后重试";
            outcome.totalMs = elapsedMs(start);
            auditRun(user, scene, def.tool(), TOOL_ONTOLOGY + "," + def.tool(), "ERROR", outcome.totalMs,
                    outcome.ontologyMs, outcome.toolMs, null, false, paramKeys, outcome.errorCode);
            log.warn("人资工作台工具执行异常 scene={} tool={} elapsedMs={}", scene, def.tool(), outcome.totalMs, e);
            return renderRunPage(user, token, scene, form, outcome, HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
        }

        Map<String, Object> result = safeMap(raw);
        outcome.ok = !Boolean.FALSE.equals(result.get("ok"));
        outcome.truncated = Boolean.TRUE.equals(result.get("truncated"));
        outcome.format = result.get("format") == null ? "markdown" : String.valueOf(result.get("format"));
        outcome.content = result.get("content") == null ? "" : String.valueOf(result.get("content"));
        outcome.totalMs = elapsedMs(start);
        auditRun(user, scene, def.tool(), TOOL_ONTOLOGY + "," + def.tool(), "OK", outcome.totalMs,
                outcome.ontologyMs, outcome.toolMs, outcome.ok, outcome.truncated, paramKeys, null);
        return renderRunPage(user, token, scene, form, outcome, HttpServletResponse.SC_OK);
    }

    private static boolean allowed(PilotUserPrincipal user) {
        return WorkbenchController.canUseHrWorkbench(user);
    }

    private static ResponseEntity<String> denied(PilotUserPrincipal user, CsrfToken token) {
        return WorkbenchController.html(WorkbenchController.errorPage(
                "人资工作台", "无权访问人资工作台（仅管理员与分析员可用）", user, token),
                HttpServletResponse.SC_FORBIDDEN);
    }

    private ResponseEntity<String> renderRunPage(PilotUserPrincipal user, CsrfToken token, String scene,
            FormValues form, RunOutcome outcome, int status) {
        String body = renderBody(user, token, scene, form, outcome);
        return WorkbenchController.html(WorkbenchController.page(
                WorkbenchController.shell(user, token, "hr", "人资工作台", body), Map.of()), status);
    }

    private String renderBody(PilotUserPrincipal user, CsrfToken token, String scene, FormValues form,
            RunOutcome outcome) {
        Scene def = SCENES.get(scene);
        StringBuilder sb = new StringBuilder();
        sb.append(HR_STYLE);
        sb.append(progressPanel());
        sb.append(pageHead(user));
        sb.append(sceneCards(scene));
        sb.append(flowHtml(outcome, def));
        if (outcome == null) {
            sb.append("<div class=\"hr-layout\"><div class=\"stack\">")
                    .append(formCard(token, scene, form, false))
                    .append("</div><div class=\"stack\">")
                    .append(capabilityCard(def))
                    .append(notesCard())
                    .append("</div></div>");
        } else {
            sb.append(resultBlock(token, scene, outcome, def));
            sb.append("<details class=\"card hr-again\"");
            if (outcome.errorCode != null) {
                sb.append(" open");
            }
            sb.append("><summary>").append(outcome.errorCode != null ? "调整条件并重试" : "继续查询 / 调整条件")
                    .append("</summary><div class=\"hr-again-body\">")
                    .append(formCard(token, scene, form, true))
                    .append("</div></details>");
            sb.append("<p class=\"hint hr-foot\">本工作台复用数字员工「").append(esc(AGENT_LABEL))
                    .append("」（<code>").append(esc(AGENT_PROFILE))
                    .append("</code>）的只读 HR 工具能力，按流程确定性执行；审计仅记录场景、工具、耗时、参数键名与状态，不记录查询明文与结果正文。</p>");
        }
        sb.append("<script src=\"/workbench-hr.js\" defer></script>");
        return sb.toString();
    }

    private static String pageHead(PilotUserPrincipal user) {
        StringBuilder sb = new StringBuilder();
        sb.append("<div class=\"page-head\"><div><h1>人资工作台 · 人才洞察</h1>")
                .append("<p class=\"sub\">在业务工作台内按流程完成人才画像、岗位人才推荐与岗位人才储备；")
                .append("能力来自 HR 数字员工「").append(esc(AGENT_LABEL)).append("」的同一套 T1 只读工具。")
                .append("仅管理员（ADMIN）与分析员（ANALYST）可访问。</p></div>")
                .append("<div class=\"right\"><span class=\"badge ok\">只读查询</span>")
                .append("<span class=\"badge muted\">").append(esc(roleLabel(user))).append("</span></div></div>");
        return sb.toString();
    }

    private static String sceneCards(String active) {
        StringBuilder sb = new StringBuilder("<div class=\"hr-scenes\">");
        int index = 1;
        for (Scene scene : SCENES.values()) {
            boolean on = scene.key().equals(active);
            sb.append("<a class=\"hr-scene").append(on ? " on" : "").append("\" href=\"/workbench/hr?scene=")
                    .append(esc(scene.key())).append("\"").append(on ? " aria-current=\"page\"" : "").append(">")
                    .append("<span class=\"hr-scene-no\">0").append(index++).append("</span>")
                    .append("<span class=\"hr-scene-body\"><b>").append(esc(scene.label())).append("</b>")
                    .append("<span>").append(esc(scene.hint())).append("</span></span></a>");
        }
        return sb.append("</div>").toString();
    }

    private static String flowHtml(RunOutcome run, Scene def) {
        String[] titles = {
                "选择洞察场景", "填写对象与范围", "数字员工语义口径解析", "只读能力执行", "输出洞察与下一步"
        };
        String[] states = new String[5];
        String[] subs = new String[5];
        if (run == null) {
            states[0] = "done";
            states[1] = "active";
            for (int i = 2; i < 5; i++) {
                states[i] = "todo";
            }
            subs[0] = def.label();
            subs[1] = switch (def.key()) {
                case SCENE_PROFILE -> "输入姓名或工号与画像视角";
                case SCENE_RECOMMEND -> "输入岗位关键词、Top、人才池与工龄范围";
                default -> "输入岗位关键词与每层 Top";
            };
            subs[2] = "本体术语、映射与约束";
            subs[3] = "T1 只读工具确定性执行";
            subs[4] = "结构化结果与画像联动";
        } else {
            states[0] = "done";
            subs[0] = def.label();
            if ("validate".equals(run.failedStage)) {
                states[1] = "error";
                states[2] = "todo";
                states[3] = "todo";
                states[4] = "todo";
                subs[1] = "参数校验未通过";
                subs[2] = "待执行";
                subs[3] = "待执行";
                subs[4] = "待执行";
            } else {
                states[1] = "done";
                subs[1] = run.scopeSummary;
                if ("ontology".equals(run.failedStage)) {
                    states[2] = "error";
                    states[3] = "todo";
                    states[4] = "todo";
                    subs[2] = run.errorCode == null ? "执行失败" : run.errorCode;
                    subs[3] = "未执行";
                    subs[4] = "未执行";
                } else {
                    int processed = ontologyProcessedCount(run.ontologyResult);
                    int resolved = ontologyResolvedCount(run.ontologyResult);
                    states[2] = "done";
                    subs[2] = "ontology_v1 · 已解析 " + resolved + "/" + processed + " · " + formatMs(run.ontologyMs);
                    if ("tool".equals(run.failedStage)) {
                        states[3] = "error";
                        states[4] = "error";
                        subs[3] = def.tool() + " · " + (run.errorCode == null ? "执行失败" : run.errorCode);
                        subs[4] = "执行未完成，可调整条件重试";
                    } else {
                        states[3] = run.ok ? "done" : "warn";
                        states[4] = run.ok ? "active" : "warn";
                        subs[3] = def.tool() + " · " + formatMs(run.toolMs);
                        subs[4] = run.ok ? "洞察结果已生成" : "未找到匹配结果，可调整条件后重试";
                    }
                }
            }
        }
        StringBuilder sb = new StringBuilder("<div class=\"hr-flow\" aria-label=\"人才洞察流程\">");
        for (int i = 0; i < 5; i++) {
            sb.append("<div class=\"hr-flow-step ").append(states[i]).append("\">")
                    .append("<span class=\"hr-flow-no\">").append(i + 1).append("</span>")
                    .append("<span class=\"hr-flow-txt\"><b>").append(esc(titles[i])).append("</b>")
                    .append("<span>").append(esc(subs[i] == null ? "" : subs[i])).append("</span></span></div>");
        }
        return sb.append("</div>").toString();
    }

    private static String progressPanel() {
        return """
                <section id="hr-progress" class="card hr-progress" hidden aria-live="polite">
                  <div class="card-h"><h2 id="hr-progress-title">正在执行人才洞察流程</h2>
                    <span class="hint" id="hr-progress-elapsed">已用时 0 秒</span></div>
                  <div class="card-b">
                    <div class="hr-progress-track" aria-hidden="true"><span></span></div>
                    <p class="hint" id="hr-progress-hint">输入校验已通过，正在调用数字员工语义解析与只读能力；岗位推荐/储备通常需要 20–30 秒，请勿重复提交。</p>
                  </div>
                </section>
                """;
    }

    private static String capabilityCard(Scene def) {
        return """
                <section class="card">
                  <div class="card-h"><h2>数字员工能力</h2><span class="hint">与行业方案同源 · 只读</span></div>
                  <div class="card-b">
                    <div class="hr-agent"><b>__AGENT_LABEL__</b><span class="tag">__AGENT_PROFILE__</span></div>
                    <p class="hint">工作台直接复用该数字员工的同一套 T1 只读 HR 工具，按固定流程确定性执行并可逐步复核，不经过模型自由生成。</p>
                    <ul class="hr-rule-list">
                      <li><b>语义口径</b> <code>inloe_hr_ontology_resolve</code>：解析术语、表列映射、关系与约束（如在职口径）。</li>
                      <li><b>人才画像</b> <code>inloe_hr_talent_profile</code>：姓名/工号 → 全景档案、H/B/D 三度与九宫格。</li>
                      <li><b>岗位人才推荐</b> <code>inloe_hr_talent_recommend</code>：岗位关键词 → 五步评分模型与候选人清单。</li>
                      <li><b>岗位人才储备</b> <code>inloe_hr_talent_reserve</code>：岗位关键词 → R/S 后备梯队分层与健康度。</li>
                    </ul>
                    <p class="hint">当前场景：<b>__SCENE_LABEL__</b> → <code>__SCENE_TOOL__</code>。每次查询写审计动作 <code>HR_WORKBENCH_RUN</code>。</p>
                  </div>
                </section>
                """
                .replace("__AGENT_LABEL__", esc(AGENT_LABEL))
                .replace("__AGENT_PROFILE__", esc(AGENT_PROFILE))
                .replace("__SCENE_LABEL__", esc(def.label()))
                .replace("__SCENE_TOOL__", esc(def.tool()));
    }

    private static String notesCard() {
        return """
                <section class="card">
                  <div class="card-h"><h2>数据口径与边界</h2><span class="hint">结果复核前请阅读</span></div>
                  <div class="card-b">
                    <ul class="hr-rule-list">
                      <li>人员与岗位数据来自 HR 只读库快照（最新推送 2026-10-27）；年龄、工龄、司龄为快照文本，并非实时值。</li>
                      <li>“在职”口径受本体约束 <code>con_hr_status</code> 约束（<code>HR_STATUS='A'</code>，一人可多任期）；推荐与储备排除目标岗位现任。</li>
                      <li>绩效、技能标签等缺失时不计分、不猜测；岗位说明书与 <code>POS_Z</code> 不能强行 join。</li>
                      <li>推荐与储备采用规则计分而非人工评价，仅用于人才洞察辅助，需结合人工复核；缺口与评分口径以工具输出为准。</li>
                      <li>权限：仅 ADMIN（管理员）与 ANALYST（分析员）可访问；供应商、提交人、审批人不可见。</li>
                    </ul>
                  </div>
                </section>
                """;
    }

    private static String formCard(CsrfToken token, String scene, FormValues form, boolean compact) {
        Scene def = SCENES.get(scene);
        StringBuilder sb = new StringBuilder();
        sb.append("<section class=\"card\" id=\"hr-query\"><div class=\"card-h\"><h2>")
                .append(esc(def.label())).append("查询</h2><span class=\"hint\">")
                .append(compact ? "调整对象或范围后重新执行" : "步骤 2 / 5 · 填写对象与范围")
                .append("</span></div><div class=\"card-b\">")
                .append("<form method=\"post\" action=\"/workbench/hr/run\" class=\"hr-form\" id=\"hr-query-form\"")
                .append(" data-hr-flow data-scene=\"").append(esc(scene)).append("\" data-label=\"")
                .append(esc(def.label())).append("\">")
                .append("<input type=\"hidden\" name=\"").append(esc(token.getParameterName()))
                .append("\" value=\"").append(esc(token.getToken())).append("\">")
                .append("<input type=\"hidden\" name=\"scene\" value=\"").append(esc(scene)).append("\">")
                .append("<div class=\"hr-form-grid\">");
        switch (scene) {
            case SCENE_PROFILE -> {
                sb.append(field("姓名或工号", "key", "text", form.key,
                        "placeholder=\"如 10801120 或 姓名\" required maxlength=\"64\" autocomplete=\"off\"", true,
                        "重名时请直接使用工号；支持通用画像或指定技术/管理/校招视角"));
                sb.append("<div class=\"hr-field\"><label for=\"hr-kind\">画像视角</label>")
                        .append("<select id=\"hr-kind\" name=\"kind\">")
                        .append(option("", "通用画像", form.kind))
                        .append(option("tech", "技术序列", form.kind))
                        .append(option("mgmt", "管理序列", form.kind))
                        .append(option("campus", "校招", form.kind))
                        .append("</select><p class=\"hint\">缺省由工具按岗位分类与工龄判定画像类型。</p></div>");
            }
            case SCENE_RECOMMEND -> {
                sb.append(field("岗位名称 / 标准岗位 / 岗位编码", "keyword", "text", form.keyword,
                        "placeholder=\"如 财务核算专员\" required maxlength=\"100\" autocomplete=\"off\"", true,
                        "示例：财务核算专员、财务管理部门正职"));
                sb.append(numberField("候选人数 Top", "top", form.top, "1", "20", "1", "默认 10，范围 1..20"));
                sb.append(numberField("人才池粗筛上限", "pool", form.pool, "50", "1000", "50", "默认 300，范围 50..1000"));
                sb.append(numberField("最小工龄（年）", "minWorkYears", form.minWorkYears, "0", "60", "0.5", "可选，0..60"));
                sb.append(numberField("最大工龄（年）", "maxWorkYears", form.maxWorkYears, "0", "60", "0.5", "可选，0..60，且不小于最小工龄"));
            }
            case SCENE_RESERVE -> {
                sb.append(field("岗位名称 / 标准岗位 / 岗位编码", "keyword", "text", form.keyword,
                        "placeholder=\"如 财务管理部门正职\" required maxlength=\"100\" autocomplete=\"off\"", true,
                        "示例：财务管理部门正职"));
                sb.append(numberField("每层输出人数 Top", "top", form.top, "1", "20", "1", "默认 10，范围 1..20；R/S 各层分别取 Top"));
            }
            default -> {
                // unreachable：scene 已在调用前校验
            }
        }
        sb.append("</div><div class=\"hr-form-foot\"><button class=\"btn primary\" type=\"submit\">")
                .append(esc(def.submitLabel())).append("</button>")
                .append("<p class=\"hint\">流程：输入校验 → 数字员工语义口径解析 → 只读能力执行 → 结果洞察。")
                .append("画像通常约 5 秒，岗位推荐/储备约 20–30 秒，执行期间请勿重复提交。</p></div></form></div></section>");
        return sb.toString();
    }

    private static String field(String label, String name, String type, String value, String attrs,
            boolean full, String hint) {
        return "<div class=\"hr-field" + (full ? " full" : "") + "\"><label for=\"hr-" + esc(name) + "\">"
                + esc(label) + "</label><input id=\"hr-" + esc(name) + "\" type=\"" + esc(type)
                + "\" name=\"" + esc(name) + "\" value=\"" + esc(value) + "\" " + attrs + ">"
                + "<p class=\"hint\">" + esc(hint) + "</p></div>";
    }

    private static String numberField(String label, String name, String value, String min, String max,
            String step, String hint) {
        return "<div class=\"hr-field\"><label for=\"hr-" + esc(name) + "\">" + esc(label) + "</label>"
                + "<input id=\"hr-" + esc(name) + "\" type=\"number\" name=\"" + esc(name) + "\" value=\""
                + esc(value) + "\" min=\"" + esc(min) + "\" max=\"" + esc(max) + "\" step=\"" + esc(step)
                + "\" inputmode=\"decimal\"><p class=\"hint\">" + esc(hint) + "</p></div>";
    }

    private static String option(String value, String label, String selected) {
        return "<option value=\"" + esc(value) + "\"" + (value.equals(selected) ? " selected" : "") + ">"
                + esc(label) + "</option>";
    }

    private static String resultBlock(CsrfToken token, String scene, RunOutcome run, Scene def) {
        StringBuilder sb = new StringBuilder("<div class=\"hr-layout\"><div class=\"stack\">");
        if (run.errorCode != null) {
            sb.append("<section class=\"card\"><div class=\"card-h\"><h2>流程未完成</h2>")
                    .append("<span class=\"badge bad\">").append(esc(run.errorCode)).append("</span>")
                    .append("<span class=\"badge muted\">").append(esc(def.label())).append("</span></div>")
                    .append("<div class=\"card-b\">")
                    .append("<div class=\"banner bad\"><b>")
                    .append("validate".equals(run.failedStage) ? "参数校验未通过：" : "执行失败：")
                    .append("</b>").append(esc(run.errorMessage == null ? "请稍后重试" : run.errorMessage))
                    .append("</div>")
                    .append("<p class=\"hint\">").append(esc(errorGuidance(run.errorCode))).append("</p>")
                    .append("<div class=\"actions\"><a class=\"btn secondary\" href=\"/workbench/hr?scene=")
                    .append(esc(scene)).append("\">返回场景</a>")
                    .append("<a class=\"btn\" href=\"/workbench/hr\">场景总览</a></div>")
                    .append("</div></section>");
        } else {
            sb.append("<section class=\"card hr-result\" data-result-ready=\"true\"><div class=\"card-h\">")
                    .append("<h2>").append(esc(def.label())).append("洞察结果</h2>")
                    .append("<span class=\"badge ok\">").append(esc(def.tool())).append("</span>")
                    .append("<span class=\"badge muted\">耗时 ").append(formatMs(run.toolMs)).append("</span>")
                    .append("<div class=\"acts\"><a class=\"btn secondary small\" href=\"/workbench/hr\">返回场景</a></div>")
                    .append("</div><div class=\"card-b\">");
            if (!run.ok) {
                sb.append("<div class=\"banner warn\"><b>未找到符合条件的候选人或结果不完整：</b>")
                        .append("请查看下方工具输出，调整岗位关键词、工龄区间或 top/pool 后重试。</div>");
            }
            if (run.truncated) {
                sb.append("<div class=\"banner warn\"><b>结果已截断：</b>输出超过展示上限，请缩小查询范围或减少 top。</div>");
            }
            if (run.content.isBlank()) {
                sb.append("<p class=\"hint\">工具未返回可展示内容，请调整查询条件后重试。</p>");
            } else if ("markdown".equalsIgnoreCase(run.format)) {
                sb.append("<div class=\"hr-md\">")
                        .append(HrMarkdownRenderer.render(run.content, token.getParameterName(), token.getToken(),
                                !SCENE_PROFILE.equals(scene)))
                        .append("</div>");
            } else {
                sb.append("<pre class=\"hr-pre\">").append(esc(run.content)).append("</pre>");
            }
            sb.append("<p class=\"hr-disclaimer\">以上结果由 HR 数字员工只读能力按规则与快照数据生成，仅用于人才洞察辅助决策；")
                    .append("请结合右侧口径说明与人工复核后使用。</p>")
                    .append("</div></section>");
        }
        sb.append("</div><div class=\"stack\">").append(processCard(run, def)).append(notesCard()).append("</div></div>");
        return sb.toString();
    }

    private static String processCard(RunOutcome run, Scene def) {
        StringBuilder sb = new StringBuilder();
        sb.append("<section class=\"card\"><div class=\"card-h\"><h2>本次执行流程</h2>")
                .append("<span class=\"hint\">每一步可复核</span></div><div class=\"card-b\">");
        sb.append(traceItem("01", "场景与查询范围", run.scopeSummary.isEmpty() ? def.label() : run.scopeSummary,
                "validate".equals(run.failedStage) ? "error" : "done"));
        if ("ontology".equals(run.failedStage)) {
            sb.append(traceItem("02", "数字员工语义口径解析", TOOL_ONTOLOGY + " · " + run.errorCode
                    + " · " + formatMs(run.ontologyMs), "error"));
        } else if (run.ontologyResult != null) {
            sb.append("<div class=\"hr-trace-item\"><div class=\"hr-trace-head\">")
                    .append("<span class=\"hr-trace-no done\">02</span><b>数字员工语义口径解析</b>")
                    .append("<span class=\"badge ok\">完成</span><span class=\"hint\">")
                    .append(formatMs(run.ontologyMs)).append("</span></div>")
                    .append("<div class=\"hr-trace-body\">").append(ontologyHtml(run.ontologyResult)).append("</div></div>");
        }
        if (run.toolAttempted) {
            String toolState = "tool".equals(run.failedStage) ? "error" : (run.ok ? "done" : "warn");
            sb.append("<div class=\"hr-trace-item\"><div class=\"hr-trace-head\">")
                    .append("<span class=\"hr-trace-no ").append(toolState).append("\">03</span>")
                    .append("<b>数字员工只读能力执行</b>")
                    .append("<span class=\"badge ").append("tool".equals(run.failedStage) ? "bad" : (run.ok ? "ok" : "warn"))
                    .append("\">").append("tool".equals(run.failedStage) ? "失败" : (run.ok ? "完成" : "无匹配/不完整"))
                    .append("</span><span class=\"hint\">").append(formatMs(run.toolMs)).append("</span></div>")
                    .append("<div class=\"hr-trace-body\"><p class=\"hint\"><code>").append(esc(def.tool()))
                    .append("</code> · 参数键：<code>").append(esc(String.join(", ", run.paramKeys)))
                    .append("</code></p></div></div>");
        }
        sb.append(traceItem("04", "结果与口径", run.errorCode == null
                ? (run.ok ? "洞察结果已生成，可继续查看候选人画像或调整条件重新查询。" : "未找到匹配结果，可调整条件后重试。")
                : "执行未完成：" + run.errorCode + "，请根据提示调整后重试。",
                "validate".equals(run.failedStage) ? "error" : "done"));
        sb.append("<p class=\"hint\">数字员工：").append(esc(AGENT_LABEL)).append("（<code>")
                .append(esc(AGENT_PROFILE)).append("</code>）· 总耗时 ").append(formatMs(run.totalMs))
                .append(" · 审计动作 <code>").append(esc(AUDIT_ACTION)).append("</code>（不记录查询明文与结果正文）</p>");
        sb.append("</div></section>");
        return sb.toString();
    }

    private static String traceItem(String no, String title, String body, String state) {
        return "<div class=\"hr-trace-item\"><div class=\"hr-trace-head\">"
                + "<span class=\"hr-trace-no " + esc(state) + "\">" + esc(no) + "</span>"
                + "<b>" + esc(title) + "</b></div>"
                + "<div class=\"hr-trace-body\"><p class=\"hint\">" + esc(body) + "</p></div></div>";
    }

    private static String ontologyHtml(Map<String, Object> result) {
        if (result == null || result.isEmpty()) {
            return "<p class=\"hint\">未返回语义口径信息。</p>";
        }
        StringBuilder sb = new StringBuilder("<div class=\"hr-ont-meta\">");
        String version = str(result.get("version"));
        if (!version.isEmpty()) {
            sb.append("<span class=\"tag\">").append(esc(version)).append("</span>");
        }
        if (result.get("processed_count") != null) {
            sb.append("<span class=\"hint\">处理 ").append(esc(str(result.get("processed_count")))).append(" 个概念</span>");
        }
        sb.append("</div>");
        if (!(result.get("results") instanceof List<?> list) || list.isEmpty()) {
            return sb.append("<p class=\"hint\">未返回具体解析结果。</p>").toString();
        }
        for (Object raw : list) {
            if (!(raw instanceof Map<?, ?> item)) {
                continue;
            }
            String query = str(item.get("query"));
            String status = str(item.get("status"));
            String coverage = str(item.get("coverage_status"));
            Map<?, ?> term = item.get("term") instanceof Map<?, ?> map ? map : Map.of();
            String termName = str(term.get("name"));
            String definition = str(term.get("definition"));
            String scope = str(term.get("scope"));
            sb.append("<div class=\"hr-ont-item\"><div class=\"hr-ont-head\">")
                    .append("<span class=\"badge ").append(ontologyStatusClass(status)).append("\">")
                    .append(esc(ontologyStatusLabel(status))).append("</span>")
                    .append("<b>").append(esc(query));
            if (!termName.isEmpty()) {
                sb.append(" → ").append(esc(termName));
            }
            sb.append("</b>");
            if (!coverage.isEmpty()) {
                sb.append("<span class=\"tag\">").append(esc(coverage)).append("</span>");
            }
            sb.append("</div>");
            if (!definition.isEmpty()) {
                sb.append("<p class=\"hint\">").append(esc(definition)).append("</p>");
            }
            if (!scope.isEmpty()) {
                sb.append("<p class=\"hint\">适用：").append(esc(scope)).append("</p>");
            }
            int mappings = item.get("mappings") instanceof List<?> ml ? ml.size() : 0;
            int relations = item.get("relations") instanceof List<?> rl ? rl.size() : 0;
            int evidence = item.get("evidence") instanceof List<?> el ? el.size() : 0;
            if (mappings + relations + evidence > 0) {
                sb.append("<div class=\"hr-ont-counts\"><span>映射 ").append(mappings)
                        .append("</span><span>关系 ").append(relations)
                        .append("</span><span>证据 ").append(evidence).append("</span></div>");
            }
            if (item.get("mappings") instanceof List<?> mappingList) {
                for (Object mappingRaw : mappingList) {
                    if (!(mappingRaw instanceof Map<?, ?> mapping)) {
                        continue;
                    }
                    String table = str(mapping.get("table"));
                    String column = str(mapping.get("column"));
                    String filter = str(mapping.get("semantic_filter"));
                    sb.append("<div class=\"hr-ont-map\"><code>").append(esc(table)).append("</code>");
                    if (!column.isEmpty()) {
                        sb.append(" · ").append(esc(column));
                    }
                    if (!filter.isEmpty()) {
                        sb.append("<span class=\"hint\"> 口径：").append(esc(filter)).append("</span>");
                    }
                    sb.append("</div>");
                }
            }
            if (item.get("constraints") instanceof List<?> constraintList) {
                for (Object constraintRaw : constraintList) {
                    if (!(constraintRaw instanceof Map<?, ?> constraint)) {
                        continue;
                    }
                    String severity = str(constraint.get("severity"));
                    String description = str(constraint.get("description"));
                    if (description.isEmpty()) {
                        continue;
                    }
                    sb.append("<div class=\"hr-constraint\"><span class=\"badge ")
                            .append("block".equals(severity) ? "bad" : "warn").append("\">")
                            .append(esc(severity.isEmpty() ? "约束" : severity)).append("</span>")
                            .append("<span>").append(esc(description)).append("</span></div>");
                }
            }
            String rationale = str(item.get("match_rationale"));
            if ("unresolved".equals(status) && !rationale.isEmpty()) {
                sb.append("<p class=\"hint\">").append(esc(rationale)).append("</p>");
            }
            sb.append("</div>");
        }
        return sb.toString();
    }

    private static String errorGuidance(String code) {
        if (code == null) {
            return "请稍后重试。";
        }
        return switch (code) {
            case "HR_BRIDGE_UNAVAILABLE" -> "HR 只读桥接暂不可用，请确认宿主机 hr-bridge（127.0.0.1:18710）与配置后重试。";
            case "HR_BRIDGE_TIMEOUT" -> "执行超时，请减少 Top / 人才池或缩小工龄范围后重试。";
            case "HR_BRIDGE_UNAUTHORIZED" -> "HR 桥接令牌被拒绝，请联系管理员检查桥接配置。";
            case "HR_BRIDGE_REJECTED", "HR_BRIDGE_PARAM_INVALID", "BID_TOOL_PARAM_INVALID" ->
                    "输入参数不符合 HR 工具校验，请按页面提示修正后重试。";
            default -> "上游只读能力返回异常，请稍后重试；若持续失败请联系管理员查看服务日志。";
        };
    }

    private static String ontologyStatusLabel(String status) {
        return switch (status) {
            case "resolved" -> "已解析";
            case "partial" -> "部分解析";
            case "ambiguous" -> "待消歧";
            case "unresolved" -> "未命中";
            default -> status.isEmpty() ? "未知" : status;
        };
    }

    private static String ontologyStatusClass(String status) {
        return switch (status) {
            case "resolved" -> "ok";
            case "partial", "ambiguous" -> "warn";
            default -> "muted";
        };
    }

    private static int ontologyResolvedCount(Map<String, Object> result) {
        if (result == null || !(result.get("results") instanceof List<?> list)) {
            return 0;
        }
        int count = 0;
        for (Object item : list) {
            if (item instanceof Map<?, ?> map && "resolved".equals(str(map.get("status")))) {
                count++;
            }
        }
        return count;
    }

    private static int ontologyProcessedCount(Map<String, Object> result) {
        if (result == null) {
            return 0;
        }
        if (result.get("processed_count") instanceof Number number) {
            return number.intValue();
        }
        return result.get("results") instanceof List<?> list ? list.size() : 0;
    }

    private void auditRun(PilotUserPrincipal user, String scene, String toolName, String tools, String status,
            long totalMs, long ontologyMs, long toolMs, Boolean resultOk,
            boolean truncated, List<String> paramKeys, String errorCode) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("scene", scene);
        detail.put("tool", toolName);
        detail.put("tools", tools);
        detail.put("status", status);
        detail.put("elapsedMs", totalMs);
        if (ontologyMs >= 0) {
            detail.put("ontologyMs", ontologyMs);
        }
        if (toolMs >= 0) {
            detail.put("toolMs", toolMs);
        }
        if (resultOk != null) {
            detail.put("resultOk", resultOk);
        }
        detail.put("truncated", truncated);
        detail.put("paramKeys", String.join(",", paramKeys));
        if (errorCode != null) {
            detail.put("errorCode", errorCode);
        }
        try {
            persistence.recordAudit(user.tenantId(), user.userId(), "HUMAN", AUDIT_ACTION, toolName, detail);
        } catch (RuntimeException e) {
            log.warn("人资工作台审计写入失败：{} {}", toolName, e.getMessage());
        }
    }

    private static BidToolContext toolContext(PilotUserPrincipal user) {
        return new BidToolContext(user.tenantId(), user.orgId(), user.projectId(),
                "workbench:" + user.userId(), user.role());
    }

    private static void validateKey(String key) {
        if (key == null || key.isEmpty()) {
            throw BidToolException.badParam("请填写员工姓名或工号");
        }
        if (key.length() > 64) {
            throw BidToolException.badParam("姓名或工号超长（上限 64 字符）");
        }
        if (key.startsWith("-")) {
            throw BidToolException.badParam("姓名或工号不能以 - 开头");
        }
        if (hasControl(key)) {
            throw BidToolException.badParam("姓名或工号含非法控制字符");
        }
    }

    private static void validateKeyword(String keyword) {
        if (keyword == null || keyword.isEmpty()) {
            throw BidToolException.badParam("请填写岗位名称、标准岗位或岗位编码");
        }
        if (keyword.length() > 100) {
            throw BidToolException.badParam("岗位关键词超长（上限 100 字符）");
        }
        if (keyword.startsWith("-")) {
            throw BidToolException.badParam("岗位关键词不能以 - 开头");
        }
        if (hasControl(keyword)) {
            throw BidToolException.badParam("岗位关键词含非法控制字符");
        }
    }

    private static void validateKind(String kind) {
        if (!kind.isEmpty() && !KINDS.contains(kind)) {
            throw BidToolException.badParam("画像视角只能是 tech / mgmt / campus 或留空");
        }
    }

    private static boolean hasControl(String value) {
        return value.chars().anyMatch(ch -> (ch < 0x20 && ch != '\t' && ch != '\n' && ch != '\r') || ch == 0x7f);
    }

    private static Integer parseIntRange(String key, String raw, int min, int max) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        int value;
        try {
            value = Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            throw BidToolException.badParam(key + " 须为 " + min + ".." + max + " 的整数");
        }
        if (value < min || value > max) {
            throw BidToolException.badParam(key + " 取值范围 " + min + ".." + max);
        }
        return value;
    }

    private static Double parseDoubleRange(String key, String raw, double min, double max) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        double value;
        try {
            value = Double.parseDouble(raw);
        } catch (NumberFormatException e) {
            throw BidToolException.badParam(key + " 须为 " + formatNumber(min) + ".." + formatNumber(max) + " 的数字");
        }
        if (Double.isNaN(value) || Double.isInfinite(value) || value < min || value > max) {
            throw BidToolException.badParam(key + " 取值范围 " + formatNumber(min) + ".." + formatNumber(max));
        }
        return value;
    }

    private static String formatNumber(double value) {
        return value == Math.rint(value) ? String.valueOf((long) value) : String.valueOf(value);
    }

    private static String mentionText(String keyword) {
        String cleaned = keyword.replaceAll("[,，、;；]+", " ").trim();
        return cleaned.length() > 100 ? cleaned.substring(0, 100) : cleaned;
    }

    private static String kindLabel(String kind) {
        return switch (kind) {
            case "tech" -> "技术序列";
            case "mgmt" -> "管理序列";
            case "campus" -> "校招";
            default -> "通用画像";
        };
    }

    private static String workYearsLabel(String min, String max) {
        if ((min == null || min.isEmpty()) && (max == null || max.isEmpty())) {
            return " · 工龄不限";
        }
        if (min != null && !min.isEmpty() && max != null && !max.isEmpty()) {
            return " · 工龄 " + min + "–" + max + " 年";
        }
        if (min != null && !min.isEmpty()) {
            return " · 工龄 ≥" + min + " 年";
        }
        return " · 工龄 ≤" + max + " 年";
    }

    private static String roleLabel(PilotUserPrincipal user) {
        return switch (user.role()) {
            case "ADMIN" -> "管理员 · ADMIN";
            case "ANALYST" -> "分析员 · ANALYST";
            default -> user.role();
        };
    }

    private static String formatMs(long ms) {
        if (ms < 1000) {
            return ms + "ms";
        }
        return String.format(Locale.ROOT, "%.1fs", ms / 1000.0);
    }

    private static int statusFor(BidToolException e) {
        int status = e.status();
        return status >= 400 && status < 600 ? status : HttpServletResponse.SC_BAD_GATEWAY;
    }

    private static long elapsedMs(long startNanos) {
        return Math.max(0, (System.nanoTime() - startNanos) / 1_000_000);
    }

    private static Map<String, Object> safeMap(Map<String, Object> value) {
        if (value == null) {
            return new LinkedHashMap<>();
        }
        return value;
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    private static String esc(String value) {
        return WorkbenchController.esc(value);
    }

    private static Map<String, Scene> scenes() {
        Map<String, Scene> map = new LinkedHashMap<>();
        map.put(SCENE_PROFILE, new Scene(SCENE_PROFILE, "人才画像", TOOL_PROFILE, "生成人才画像",
                "姓名/工号 → 全景档案、H/B/D 三度与九宫格"));
        map.put(SCENE_RECOMMEND, new Scene(SCENE_RECOMMEND, "岗位人才推荐", TOOL_RECOMMEND, "运行推荐分析",
                "岗位关键词 → 五步评分模型与候选人清单"));
        map.put(SCENE_RESERVE, new Scene(SCENE_RESERVE, "岗位人才储备", TOOL_RESERVE, "运行储备分析",
                "岗位关键词 → R/S 后备梯队分层与健康度"));
        return java.util.Collections.unmodifiableMap(map);
    }

    private record Scene(String key, String label, String tool, String submitLabel, String hint) {
    }

    private static final class FormValues {
        String key = "";
        String kind = "";
        String keyword = "";
        String top = "";
        String pool = "";
        String minWorkYears = "";
        String maxWorkYears = "";

        FormValues(String scene) {
            if (SCENE_RECOMMEND.equals(scene)) {
                top = "10";
                pool = "300";
            } else if (SCENE_RESERVE.equals(scene)) {
                top = "10";
            }
        }
    }

    private static final class RunOutcome {
        String scene = "";
        String toolName = "";
        String scopeSummary = "";
        long totalMs;
        long ontologyMs;
        long toolMs;
        boolean toolAttempted;
        boolean ok;
        boolean truncated;
        String content = "";
        String format = "markdown";
        String failedStage = "";
        String errorCode;
        String errorMessage;
        Map<String, Object> ontologyResult;
        List<String> paramKeys = List.of();
    }

    private static final String HR_STYLE = """
            <style>
            .hr-scenes{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:12px;margin-bottom:16px}
            .hr-scene{display:flex;gap:12px;align-items:flex-start;background:#fff;border:1px solid #E2E7F0;border-radius:16px;
              padding:14px 16px;box-shadow:var(--shadow);transition:border-color .16s ease,box-shadow .16s ease,transform .16s ease}
            .hr-scene:hover{border-color:#D7DCE3;transform:translateY(-1px)}
            .hr-scene.on{border-color:#0F1115;background:linear-gradient(120deg,#F4F8FF,#EBEEF2);box-shadow:0 8px 22px rgba(15,17,21,.05)}
            .hr-scene-no{flex:none;width:28px;height:28px;border-radius:9px;background:#F1F3F5;color:#61666B;font-size:11.5px;
              font-weight:600;display:flex;align-items:center;justify-content:center;letter-spacing:.2px}
            .hr-scene.on .hr-scene-no{background:var(--brand);color:#fff}
            .hr-scene-body{display:flex;flex-direction:column;gap:3px;min-width:0}
            .hr-scene-body b{font-size:13.5px;font-weight:600;color:#0F1115}
            .hr-scene-body span{font-size:11.5px;font-weight:400;color:var(--ink3);line-height:1.55}
            .hr-flow{display:grid;grid-template-columns:repeat(5,minmax(0,1fr));gap:10px;margin-bottom:16px}
            .hr-flow-step{display:flex;gap:9px;align-items:flex-start;background:#fff;border:1px solid #E2E7F0;border-radius:14px;
              padding:11px 11px 10px;min-height:70px}
            .hr-flow-no{flex:none;width:24px;height:24px;border-radius:999px;background:#F1F3F5;color:#81858C;font-size:11.5px;
              font-weight:600;display:flex;align-items:center;justify-content:center}
            .hr-flow-txt{display:flex;flex-direction:column;gap:3px;min-width:0}
            .hr-flow-txt b{font-size:12.5px;font-weight:600;color:#0F1115;line-height:1.4}
            .hr-flow-txt span{font-size:11px;font-weight:400;color:var(--ink3);line-height:1.5;word-break:break-word}
            .hr-flow-step.done{border-color:#D8ECE3;background:#F8FCFA}
            .hr-flow-step.done .hr-flow-no{background:#E4F5EE;color:#15966B}
            .hr-flow-step.active{border-color:#C3C9D2;background:#F4F8FF;box-shadow:0 5px 14px rgba(15,17,21,.05)}
            .hr-flow-step.active .hr-flow-no{background:var(--brand);color:#fff}
            .hr-flow-step.warn{border-color:#F2D9A8;background:#FFFBF2}
            .hr-flow-step.warn .hr-flow-no{background:#FFF2DF;color:#B26A00}
            .hr-flow-step.error{border-color:#F2CCC8;background:#FFF7F6}
            .hr-flow-step.error .hr-flow-no{background:#FFECEC;color:#C84C48}
            .hr-flow-step.todo{opacity:.76}
            .hr-layout{display:grid;grid-template-columns:minmax(0,1.55fr) minmax(290px,.85fr);gap:16px;align-items:start}
            .hr-progress[hidden]{display:none!important}
            .hr-progress{margin-bottom:14px;border-color:#D7DCE3;background:#F9FAFB}
            .hr-progress-track{height:6px;border-radius:999px;background:#E2E7F0;overflow:hidden;margin-bottom:10px}
            .hr-progress-track span{display:block;width:38%;height:100%;border-radius:999px;
              background:linear-gradient(90deg,#0F1115,#6B6F75);animation:hr-slide 1.3s ease-in-out infinite}
            @keyframes hr-slide{0%{transform:translateX(-110%)}100%{transform:translateX(280%)}}
            @media (prefers-reduced-motion:reduce){.hr-progress-track span{animation:none;width:100%}}
            .hr-form-grid{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:16px 18px}
            .hr-field{display:flex;flex-direction:column;min-width:0}
            .hr-field.full{grid-column:1 / -1}
            .hr-field label{margin-bottom:6px}
            .hr-field .hint{margin:6px 0 0}
            .hr-form input[type=number]{width:100%;border:1px solid #D7DEEA;border-radius:11px;padding:10px 13px;font-size:13px;
              color:#3A3D42;background:#FFFFFF;outline:none;font-family:inherit;height:42px;
              transition:border-color .16s ease,box-shadow .16s ease,background-color .16s ease}
            .hr-form input[type=number]:hover{border-color:#C3C9D2}
            .hr-form input[type=number]:focus{border-color:#0F1115;background:#fff;box-shadow:var(--ring)}
            .hr-form-foot{display:flex;align-items:center;gap:14px;flex-wrap:wrap;margin-top:18px}
            .hr-form-foot .hint{margin:0;max-width:560px}
            .hr-row-form{margin:0;display:inline-flex}
            .hr-rule-list{margin:10px 0 0;padding-left:18px;color:#61666B;font-size:12px;line-height:1.8}
            .hr-rule-list li{margin-bottom:4px}
            .hr-rule-list code,.hr-foot code,.hr-trace-body code{font-family:var(--mono);font-size:11px;color:#3A3D42;
              background:#F1F3F5;border-radius:5px;padding:1px 5px}
            .hr-agent{display:flex;align-items:center;gap:8px;flex-wrap:wrap;margin-bottom:4px}
            .hr-agent b{font-size:13px;font-weight:600;color:#0F1115}
            .hr-md{font-size:13px;line-height:1.75;color:#3A3D42}
            .hr-md h2{font-size:18px;font-weight:600;margin:0 0 10px;color:#0F1115;letter-spacing:-.2px}
            .hr-md h3{font-size:14.5px;font-weight:600;margin:20px 0 8px;color:#0F1115;border-left:3px solid #D7DCE3;padding-left:9px}
            .hr-md h4{font-size:13px;font-weight:600;margin:15px 0 6px;color:#2B2E33}
            .hr-md h5{font-size:12.5px;font-weight:500;margin:12px 0 5px;color:#3A3D42}
            .hr-md p{margin:7px 0}
            .hr-md .hr-list{margin:7px 0;padding-left:20px}
            .hr-md .hr-list li{margin:3px 0}
            .hr-md code{font-family:var(--mono);font-size:11.5px;background:#F1F3F5;border-radius:5px;padding:1px 5px;color:#3A3D42}
            .hr-md hr{border:0;border-top:1px solid #E2E7F0;margin:14px 0}
            .hr-md .hr-quote{margin:8px 0;padding:8px 12px;border-left:3px solid #C3C9D2;background:#F9FAFB;
              border-radius:0 9px 9px 0;color:#61666B;font-size:12px;line-height:1.7}
            .hr-table-wrap{overflow-x:auto;margin:10px 0 4px;border:1px solid #E2E7F0;border-radius:12px}
            .hr-md-table{width:100%;border-collapse:collapse;font-size:12px;min-width:auto}
            .hr-md-table th{background:#F1F3F5;color:#61666B;font-size:11.5px;white-space:nowrap;padding:9px 11px}
            .hr-md-table td{padding:9px 11px;border-bottom:1px solid #EEF0F3;vertical-align:top;white-space:normal;line-height:1.6}
            .hr-md-table tbody tr:last-child td{border-bottom:0}
            .hr-md-table tbody tr:hover{background:#F9FAFB}
            .hr-md-table th:first-child{border-radius:0}
            .hr-md-table th:last-child{border-radius:0}
            .hr-md-table td:first-child,.hr-md-table td:last-child{white-space:normal}
            .hr-pre{white-space:pre-wrap;word-break:break-word;background:#F9FAFB;border:1px solid #E2E7F0;border-radius:12px;
              padding:12px 14px;font-size:12px;line-height:1.7;font-family:var(--mono);margin:0}
            .hr-disclaimer{margin:14px 0 0;padding:10px 12px;border-radius:10px;background:#F9FAFB;color:#81858C;
              font-size:11.5px;font-weight:400;line-height:1.65}
            .hr-ont-meta{display:flex;align-items:center;gap:8px;flex-wrap:wrap;margin-bottom:8px}
            .hr-ont-meta .hint{margin:0}
            .hr-ont-item{border:1px solid #E2E7F0;border-radius:11px;padding:9px 11px;margin-bottom:8px;background:#FFFFFF}
            .hr-ont-head{display:flex;align-items:center;gap:7px;flex-wrap:wrap;margin-bottom:4px}
            .hr-ont-head b{font-size:12px;font-weight:600;color:#0F1115}
            .hr-ont-item .hint{margin:4px 0 0;font-size:11px}
            .hr-ont-counts{display:flex;gap:10px;flex-wrap:wrap;margin-top:5px;font-size:11px;color:#81858C}
            .hr-ont-map{margin-top:5px;padding:6px 8px;border-radius:8px;background:#F1F3F5;font-size:11px;line-height:1.6;
              color:#3A3D42;word-break:break-word}
            .hr-ont-map code{font-family:var(--mono);color:#3A3D42;font-size:10.8px}
            .hr-ont-map .hint{display:block;margin-top:2px}
            .hr-constraint{display:flex;gap:7px;align-items:flex-start;margin-top:6px;padding:7px 8px;border-radius:8px;
              background:#FFF8F6;font-size:11px;line-height:1.55;color:#7A3A32}
            .hr-trace-item{padding:10px 0;border-bottom:1px solid var(--line2)}
            .hr-trace-item:first-child{padding-top:0}
            .hr-trace-item:last-of-type{border-bottom:0}
            .hr-trace-head{display:flex;align-items:center;gap:8px;flex-wrap:wrap}
            .hr-trace-head b{font-size:12.5px;font-weight:600;color:#0F1115}
            .hr-trace-head .hint{margin:0}
            .hr-trace-no{flex:none;width:24px;height:24px;border-radius:999px;background:#F1F3F5;color:#81858C;
              font-size:11px;font-weight:600;display:inline-flex;align-items:center;justify-content:center}
            .hr-trace-no.done{background:#E4F7F0;color:#15966B}
            .hr-trace-no.warn{background:#FFF4E6;color:#B26A00}
            .hr-trace-no.error{background:#FFF0F0;color:#DC6262}
            .hr-trace-body{margin-top:6px}
            .hr-trace-body > .hint{margin:0}
            .hr-again{margin-top:16px}
            .hr-again > summary{padding:14px 22px;font-size:13px;font-weight:600;color:#2B2E33;cursor:pointer;list-style:none}
            .hr-again > summary::-webkit-details-marker{display:none}
            .hr-again > summary:before{content:"+";display:inline-flex;width:18px;height:18px;margin-right:7px;
              align-items:center;justify-content:center;border-radius:6px;background:#EBEEF2;color:#0F1115;font-weight:600}
            .hr-again[open] > summary:before{content:"−"}
            .hr-again-body{padding:0 22px 20px}
            .hr-foot{margin-top:14px}
            @media (max-width:1100px){
              .hr-flow{grid-template-columns:repeat(2,minmax(0,1fr))}
              .hr-layout{grid-template-columns:1fr}
            }
            @media (max-width:760px){
              .hr-scenes{grid-template-columns:1fr}
              .hr-flow{grid-template-columns:1fr}
              .hr-form-grid{grid-template-columns:1fr}
            }

            /* dsh web 风格适配 */
            .hr-scene{border-color:var(--line);border-radius:16px;box-shadow:var(--shadow)}
            .hr-scene:hover{border-color:#C3CBD8}
            .hr-scene.on{border-color:#0F1115;background:#F9FAFB;box-shadow:var(--shadow)}
            .hr-scene-no{background:#F1F3F5;color:#61666B;border-radius:8px}
            .hr-flow-step{border-color:var(--line);border-radius:12px}
            .hr-flow-step.done{border-color:#D5EDE0;background:#F7FCF9}
            .hr-flow-step.active{border-color:#0F1115;background:#F9FAFB;box-shadow:var(--shadow)}
            .hr-flow-step.warn{border-color:#F0E0BF;background:#FFFBF2}
            .hr-flow-step.error{border-color:#F3CFD6;background:#FFF8F8}
            .hr-progress{border-color:var(--line);background:#F9FAFB}
            .hr-progress-track{background:#EBEEF2}
            .hr-progress-track span{background:linear-gradient(90deg,#0F1115,#6B6F75)}
            .hr-md-table th{background:#F9FAFB;color:#61666B}
            .hr-md .hr-quote{border-left-color:#C3CBD8;background:#F9FAFB;color:#3A3D42}
            .hr-md code,.hr-rule-list code,.hr-foot code,.hr-trace-body code{background:#F1F3F5;color:#0F1115}
            .hr-pre{background:#F9FAFB;border-color:var(--line)}
            .hr-disclaimer{background:#F9FAFB}
            .hr-ont-item{background:#fff;border-color:var(--line)}
            .hr-ont-map{background:#F1F3F5;color:#3A3D42}
            .hr-table-wrap{border-color:var(--line)}
            .hr-again > summary:before{background:#F1F3F5;color:#0F1115}
            .hr-md h3{border-left-color:#D7DCE3}
            </style>
            """;
}
