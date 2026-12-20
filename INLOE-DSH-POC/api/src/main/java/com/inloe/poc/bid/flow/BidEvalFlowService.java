package com.inloe.poc.bid.flow;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.bid.BidDocumentRepository;
import com.inloe.poc.bid.BidDocumentView;
import com.inloe.poc.bid.BidProject;
import com.inloe.poc.bid.BidProjectRepository;
import com.inloe.poc.bid.flow.BidEvalFlowDtos.ConfirmRubricRequest;
import com.inloe.poc.bid.flow.BidEvalFlowDtos.CreateFlowRequest;
import com.inloe.poc.bid.flow.BidEvalFlowDtos.GateClauseInput;
import com.inloe.poc.bid.flow.BidEvalFlowDtos.RubricItemInput;
import com.inloe.poc.bid.flow.BidEvalFlowDtos.SaveTemplateRequest;
import com.inloe.poc.bid.flow.BidEvalFlowDtos.StepInput;
import com.inloe.poc.org.OrgScopeService;
import com.inloe.poc.persistence.TaskPersistence;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

/**
 * 评标流程业务服务：创建（校验项目/文档/投标人）→ 异步执行 → 人工确认评分表 → 取消 → 报告。
 * 表单与 REST 共用；状态机迁移全部走 Store 的条件更新，并发冲突以 409 返回。
 */
@Service
public class BidEvalFlowService {

    private static final int MAX_RUBRIC_ITEMS = 30;
    private static final int MAX_GATE_CLAUSES = 30;
    private static final int MAX_FLOW_NAME = 200;
    private static final String DEFAULT_TEMPLATE_ID = "default";
    private static final String DEFAULT_TEMPLATE_NAME = "BBMG 标准五阶段（默认）";
    private static final String DEFAULT_TEMPLATE_DESC =
            "固定五阶段骨架：文档解析 → 评分表提取（人工确认评分表关卡锁定）→ 投标解析 → 逐项评分 → 评标报告；九个 BBMG 数字员工默认全部启用。";
    private static final int MIN_STEP_TIMEOUT = 5;
    private static final int MAX_STEP_TIMEOUT = 1800;

    private final BidEvalFlowStore store;
    private final BidEvalFlowEngine engine;
    private final BidProjectRepository projects;
    private final BidDocumentRepository documents;
    private final OrgScopeService orgScope;
    private final TaskPersistence persistence;
    private final BidEvalFlowProperties props;

    public BidEvalFlowService(BidEvalFlowStore store, BidEvalFlowEngine engine,
            BidProjectRepository projects, BidDocumentRepository documents,
            OrgScopeService orgScope, TaskPersistence persistence, BidEvalFlowProperties props) {
        this.store = store;
        this.engine = engine;
        this.projects = projects;
        this.documents = documents;
        this.orgScope = orgScope;
        this.persistence = persistence;
        this.props = props;
    }

    public Map<String, Object> definition() {
        return BidEvalFlowDefinition.definition();
    }

    // ------------------------------------------------------- flow templates

    public Map<String, Object> listTemplates(PilotUserPrincipal user) {
        List<Map<String, Object>> templates = new ArrayList<>();
        templates.add(templateView(defaultTemplate(user.tenantId())));
        List<BidEvalFlowTemplate> custom = store.listTemplates(user.tenantId());
        if (custom != null) {
            for (BidEvalFlowTemplate tpl : custom) {
                templates.add(templateView(tpl));
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("templates", templates);
        result.put("total", templates.size());
        return result;
    }

    public Map<String, Object> getTemplate(PilotUserPrincipal user, String templateId) {
        return templateView(resolveTemplate(user.tenantId(), templateId));
    }

    public Map<String, Object> saveTemplate(PilotUserPrincipal user, SaveTemplateRequest request) {
        if (!"ADMIN".equals(user.role())) {
            throw new AccessDeniedException("流程模板仅管理员可维护");
        }
        if (request == null) {
            throw BidEvalFlowException.badRequest("FLOW_TEMPLATE_INVALID", "缺少流程模板内容");
        }
        String templateId = trimToNull(request.templateId());
        if (DEFAULT_TEMPLATE_ID.equals(templateId)) {
            throw BidEvalFlowException.badRequest("FLOW_TEMPLATE_INVALID",
                    "内置默认模板不可直接修改，请另存为自定义模板");
        }
        String name = trimToNull(request.name());
        if (name == null) {
            throw BidEvalFlowException.badRequest("FLOW_TEMPLATE_INVALID", "模板名称不能为空");
        }
        name = cut(name, 120);
        String description = trimToNull(request.description());
        description = description == null ? null : cut(description, 500);
        int maxItems = props.maxRubricItems();
        if (request.maxItems() != null) {
            if (request.maxItems() < 1 || request.maxItems() > MAX_RUBRIC_ITEMS) {
                throw BidEvalFlowException.badRequest("FLOW_TEMPLATE_INVALID",
                        "评分项上限需在 1~" + MAX_RUBRIC_ITEMS + " 之间");
            }
            maxItems = request.maxItems();
        }
        Map<String, Map<String, Object>> configSteps = validatedSteps(request.steps());
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("maxItems", maxItems);
        config.put("steps", configSteps);

        BidEvalFlowTemplate existing = null;
        if (templateId != null) {
            existing = store.findTemplate(user.tenantId(), templateId)
                    .orElseThrow(() -> BidEvalFlowException.templateNotFound("流程模板不存在：" + templateId));
        }
        String id = existing == null ? newTemplateId() : existing.templateId();
        String whoId = user.userId();
        String whoName = displayName(user);
        String createdBy = existing == null ? whoId : existing.createdBy();
        String createdByName = existing == null ? whoName : existing.createdByName();
        BidEvalFlowTemplate tpl = new BidEvalFlowTemplate(id, user.tenantId(), name, description, config,
                createdBy, createdByName, whoId, whoName, null, null);
        store.upsertTemplate(tpl);
        persistence.recordAudit(user.tenantId(), user.userId(), "USER", "BID_EVAL_FLOW_TEMPLATE_SAVED",
                id, payload("name", name, "maxItems", maxItems, "templateId", id));
        BidEvalFlowTemplate saved = store.findTemplate(user.tenantId(), id).orElse(null);
        if (saved == null) {
            // 单测桩未回填时间戳时仍返回完整视图
            saved = new BidEvalFlowTemplate(id, user.tenantId(), name, description, config,
                    createdBy, createdByName, whoId, whoName, null, null);
        }
        return templateView(saved);
    }

    private BidEvalFlowTemplate resolveTemplate(String tenantId, String templateId) {
        String id = trimToNull(templateId);
        if (id == null || DEFAULT_TEMPLATE_ID.equals(id)) {
            return defaultTemplate(tenantId);
        }
        return store.findTemplate(tenantId, id)
                .orElseThrow(() -> BidEvalFlowException.templateNotFound("流程模板不存在：" + id));
    }

    private BidEvalFlowTemplate defaultTemplate(String tenantId) {
        return new BidEvalFlowTemplate(DEFAULT_TEMPLATE_ID, tenantId, DEFAULT_TEMPLATE_NAME,
                DEFAULT_TEMPLATE_DESC, defaultTemplateConfig(), null, null, null, null, null, null);
    }

    private Map<String, Object> defaultTemplateConfig() {
        Map<String, Object> steps = new LinkedHashMap<>();
        for (Map<String, Object> emp : BidEvalFlowDefinition.employeeDefinitions()) {
            String profile = str(emp.get("agentProfile"));
            Map<String, Object> step = new LinkedHashMap<>();
            step.put("enabled", true);
            step.put("timeoutSeconds", props.stepTimeoutSeconds());
            steps.put(profile, step);
        }
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("maxItems", props.maxRubricItems());
        config.put("steps", steps);
        return config;
    }

    private Map<String, Map<String, Object>> validatedSteps(List<StepInput> inputs) {
        Map<String, StepInput> byProfile = new LinkedHashMap<>();
        Set<String> known = new HashSet<>();
        for (Map<String, Object> emp : BidEvalFlowDefinition.employeeDefinitions()) {
            known.add(str(emp.get("agentProfile")));
        }
        if (inputs != null) {
            for (StepInput input : inputs) {
                String profile = input == null ? null : trimToNull(input.agentProfile());
                if (profile == null) {
                    throw BidEvalFlowException.badRequest("FLOW_TEMPLATE_INVALID", "数字员工标识不能为空");
                }
                if (!known.contains(profile)) {
                    throw BidEvalFlowException.badRequest("FLOW_TEMPLATE_INVALID",
                            "未知的数字员工：" + profile);
                }
                if (byProfile.containsKey(profile)) {
                    throw BidEvalFlowException.badRequest("FLOW_TEMPLATE_INVALID",
                            "数字员工重复配置：" + BidEvalFlowDefinition.profileLabel(profile));
                }
                byProfile.put(profile, input);
            }
        }
        int defaultTimeout = props.stepTimeoutSeconds();
        Map<String, Map<String, Object>> steps = new LinkedHashMap<>();
        for (Map<String, Object> emp : BidEvalFlowDefinition.employeeDefinitions()) {
            String profile = str(emp.get("agentProfile"));
            boolean required = Boolean.TRUE.equals(emp.get("required"));
            StepInput input = byProfile.get(profile);
            boolean enabled = input == null || input.enabled() == null || input.enabled();
            if (required && !enabled) {
                throw BidEvalFlowException.badRequest("FLOW_REQUIRED_STEP",
                        "核心数字员工不可停用：" + BidEvalFlowDefinition.profileLabel(profile));
            }
            int timeout = defaultTimeout;
            if (input != null && input.timeoutSeconds() != null) {
                if (input.timeoutSeconds() < MIN_STEP_TIMEOUT || input.timeoutSeconds() > MAX_STEP_TIMEOUT) {
                    throw BidEvalFlowException.badRequest("FLOW_TEMPLATE_INVALID",
                            BidEvalFlowDefinition.profileLabel(profile) + " 单步超时需在 "
                                    + MIN_STEP_TIMEOUT + "~" + MAX_STEP_TIMEOUT + " 秒之间");
                }
                timeout = input.timeoutSeconds();
            }
            Map<String, Object> step = new LinkedHashMap<>();
            step.put("enabled", enabled);
            step.put("timeoutSeconds", timeout);
            steps.put(profile, step);
        }
        return steps;
    }

    private Map<String, Object> templateView(BidEvalFlowTemplate tpl) {
        Map<String, Object> config = mapOf(tpl.config());
        int maxItems = (int) Math.max(1, Math.min(MAX_RUBRIC_ITEMS,
                numVal(config.get("maxItems"), props.maxRubricItems())));
        Map<String, Object> stepsRaw = mapOf(config.get("steps"));
        int defaultTimeout = props.stepTimeoutSeconds();
        List<Map<String, Object>> steps = new ArrayList<>();
        for (Map<String, Object> emp : BidEvalFlowDefinition.employeeDefinitions()) {
            String profile = str(emp.get("agentProfile"));
            Map<String, Object> sc = mapOf(stepsRaw.get(profile));
            boolean required = Boolean.TRUE.equals(emp.get("required"));
            boolean enabled = required || (sc.isEmpty() || Boolean.TRUE.equals(sc.get("enabled"))
                    || !sc.containsKey("enabled"));
            if (sc.containsKey("enabled") && sc.get("enabled") != null) {
                enabled = required || Boolean.TRUE.equals(sc.get("enabled"))
                        || "true".equalsIgnoreCase(String.valueOf(sc.get("enabled")));
            }
            int timeout = (int) numVal(sc.get("timeoutSeconds"), defaultTimeout);
            if (timeout <= 0) {
                timeout = defaultTimeout;
            }
            Map<String, Object> step = new LinkedHashMap<>();
            step.put("agentProfile", profile);
            step.put("label", emp.get("label"));
            step.put("stage", emp.get("stage"));
            step.put("stageLabel", emp.get("stageLabel"));
            step.put("required", required);
            step.put("fallback", emp.get("fallback"));
            step.put("enabled", enabled);
            step.put("timeoutSeconds", timeout);
            step.put("timeoutMin", MIN_STEP_TIMEOUT);
            step.put("timeoutMax", MAX_STEP_TIMEOUT);
            steps.add(step);
        }
        Map<String, Object> humanGate = new LinkedHashMap<>();
        humanGate.put("stage", BidEvalFlowDefinition.STAGE_TENDER);
        humanGate.put("key", "rubric");
        humanGate.put("label", "人工确认评分表");
        humanGate.put("status", BidEvalFlow.AWAITING_RUBRIC);
        humanGate.put("locked", true);
        humanGate.put("note", "合规关卡：评分表须人工确认后才进入投标解析与评分，不可关闭");

        Map<String, Object> view = new LinkedHashMap<>();
        view.put("templateId", tpl.templateId());
        view.put("name", tpl.name());
        view.put("description", tpl.description());
        view.put("builtIn", DEFAULT_TEMPLATE_ID.equals(tpl.templateId()));
        view.put("maxItems", maxItems);
        view.put("humanGate", humanGate);
        view.put("steps", steps);
        view.put("createdBy", tpl.createdBy());
        view.put("createdByName", tpl.createdByName());
        view.put("updatedBy", tpl.updatedBy());
        view.put("updatedByName", tpl.updatedByName());
        view.put("createdAt", time(tpl.createdAt()));
        view.put("updatedAt", time(tpl.updatedAt()));
        return view;
    }

    public Map<String, Object> list(PilotUserPrincipal user, String projectId, int limit) {
        int capped = Math.max(1, Math.min(100, limit <= 0 ? 50 : limit));
        String pid = trimToNull(projectId);
        List<BidEvalFlow> rows;
        if (pid != null) {
            BidProject project = projects.find(user.tenantId(), pid)
                    .orElseThrow(() -> BidEvalFlowException.notFound("项目不存在"));
            if (!"ADMIN".equals(user.role()) && !orgScope.canSeeData(user, project.orgId())) {
                throw new AccessDeniedException("无权访问该项目");
            }
            rows = store.list(user.tenantId(), pid, capped);
        } else {
            rows = store.list(user.tenantId(), null, Math.min(500, capped * 5));
        }
        Map<String, String> projectNames = new HashMap<>();
        List<Map<String, Object>> flows = new ArrayList<>();
        for (BidEvalFlow flow : rows) {
            if (!visible(user, flow)) {
                continue;
            }
            if (flows.size() >= capped) {
                break;
            }
            String name = projectNames.computeIfAbsent(flow.projectId(),
                    key -> projects.findName(user.tenantId(), key).orElse(key == null ? "" : key));
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("flowId", flow.flowId());
            row.put("projectId", flow.projectId());
            row.put("projectName", name);
            row.put("name", flow.name());
            row.put("status", flow.status());
            row.put("statusLabel", BidEvalFlowDefinition.statusLabel(flow.status()));
            row.put("currentStage", flow.currentStage());
            row.put("stageLabel", BidEvalFlowDefinition.stageLabel(flow.currentStage()));
            row.put("rubricStatus", flow.rubricStatus());
            Map<String, Object> inputMap = mapOf(flow.input());
            Object templateId = inputMap.get("templateId");
            Object templateName = inputMap.get("templateName");
            if (templateId != null) {
                row.put("templateId", String.valueOf(templateId));
            }
            if (templateName != null) {
                row.put("templateName", String.valueOf(templateName));
            }
            Object projectName = inputMap.get("projectName");
            if (projectName != null && !String.valueOf(projectName).isBlank()) {
                row.put("projectName", String.valueOf(projectName));
            }
            row.put("createdBy", flow.createdBy());
            row.put("createdByName", flow.createdByName());
            row.put("createdAt", time(flow.createdAt()));
            row.put("updatedAt", time(flow.updatedAt()));
            row.put("finishedAt", time(flow.finishedAt()));
            row.put("errorCode", flow.errorCode());
            row.put("errorMessage", flow.errorMessage());
            flows.add(row);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("flows", flows);
        result.put("total", flows.size());
        return result;
    }

    public Map<String, Object> create(PilotUserPrincipal user, CreateFlowRequest request) {
        if (!canCreate(user)) {
            throw new AccessDeniedException("当前角色无权创建评标流程");
        }
        if (request == null) {
            throw BidEvalFlowException.badRequest("FLOW_PROJECT_REQUIRED", "缺少项目 ID");
        }
        String pid = trimToNull(request.projectId());
        if (pid == null) {
            throw BidEvalFlowException.badRequest("FLOW_PROJECT_REQUIRED", "缺少项目 ID");
        }
        BidProject project = projects.find(user.tenantId(), pid)
                .orElseThrow(() -> BidEvalFlowException.notFound("项目不存在"));
        if (!"ADMIN".equals(user.role()) && !orgScope.canSeeData(user, project.orgId())) {
            throw new AccessDeniedException("无权访问该项目");
        }

        List<BidDocumentView> parsedDocs = new ArrayList<>();
        for (BidDocumentView doc : documents.list(user.tenantId(), pid, null, null, 300)) {
            if ("PARSED".equals(doc.parseStatus())) {
                parsedDocs.add(doc);
            }
        }
        if (parsedDocs.isEmpty()) {
            throw BidEvalFlowException.badRequest("FLOW_NO_DOCUMENTS",
                    "项目还没有已解析的招标/投标文件，请先在文档页完成解析");
        }

        List<Map<String, Object>> bidderRows = documents.listBidders(user.tenantId(), pid);
        Set<String> parsedBidders = new LinkedHashSet<>();
        for (Map<String, Object> row : bidderRows) {
            String subject = trimToNull(str(row.get("subject")));
            if (subject == null) {
                continue;
            }
            if (num(row.get("parsed")) > 0 && num(row.get("blocks")) > 0) {
                parsedBidders.add(subject);
            }
        }
        if (parsedBidders.isEmpty()) {
            throw BidEvalFlowException.badRequest("FLOW_NO_BIDDERS",
                    "项目还没有已解析的投标文件（需为投标/报价文件填写投标人并完成解析）");
        }
        List<String> subjects = new ArrayList<>();
        if (request.subjects() != null) {
            for (String raw : request.subjects()) {
                String subject = trimToNull(raw);
                if (subject != null && !subjects.contains(subject)) {
                    subjects.add(subject);
                }
            }
        }
        if (!subjects.isEmpty()) {
            List<String> missing = new ArrayList<>();
            for (String subject : subjects) {
                if (!parsedBidders.contains(subject)) {
                    missing.add(subject);
                }
            }
            if (!missing.isEmpty()) {
                throw BidEvalFlowException.badRequest("FLOW_NO_BIDDERS",
                        "以下投标人暂无已解析的投标文件：" + String.join("、", missing));
            }
        }
        BidEvalFlowTemplate template = resolveTemplate(user.tenantId(), request.templateId());
        Map<String, Object> templateConfig = mapOf(template.config());
        int templateMaxItems = (int) Math.max(1, Math.min(MAX_RUBRIC_ITEMS,
                numVal(templateConfig.get("maxItems"), props.maxRubricItems())));
        int maxItems = request.maxItems() == null
                ? templateMaxItems
                : Math.max(1, Math.min(MAX_RUBRIC_ITEMS, request.maxItems()));
        Map<String, Object> templateSnapshot = new LinkedHashMap<>();
        templateSnapshot.put("templateId", template.templateId());
        templateSnapshot.put("name", template.name());
        templateSnapshot.put("builtIn", DEFAULT_TEMPLATE_ID.equals(template.templateId()));
        templateSnapshot.put("maxItems", maxItems);
        templateSnapshot.put("steps", templateConfig.get("steps"));

        String name = trimToNull(request.name());
        if (name == null) {
            name = "标书评标流程 · " + project.name();
        }
        name = cut(name, MAX_FLOW_NAME);
        String flowId = newFlowId();
        String orgId = project.orgId() != null && !project.orgId().isBlank()
                ? project.orgId()
                : orgScope.primaryOrgId(user);

        Map<String, Object> input = new LinkedHashMap<>();
        input.put("projectName", project.name());
        input.put("subjects", subjects);
        input.put("maxItems", maxItems);
        input.put("templateId", template.templateId());
        input.put("templateName", template.name());
        input.put("template", templateSnapshot);
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("contract", BidEvalFlowDefinition.CONTRACT);
        state.put("stage", BidEvalFlowDefinition.STAGE_EXTRACT);
        state.put("updatedAt", Instant.now().toString());

        BidEvalFlow flow = new BidEvalFlow(flowId, user.tenantId(), pid, orgId, name,
                BidEvalFlow.RUNNING, BidEvalFlowDefinition.STAGE_EXTRACT, "pending",
                input, state, null, null, user.userId(), user.role(), displayName(user), null,
                null, null, null, null);
        store.insert(flow);
        store.addEvent(user.tenantId(), flowId, BidEvalFlowDefinition.STAGE_EXTRACT, "flow.create",
                null, null, "FLOW_CREATED", "info",
                "评标流程已创建（模板：" + template.name() + "），开始执行 extract 阶段",
                payload("projectId", pid, "subjects", subjects, "maxItems", maxItems,
                        "templateId", template.templateId(), "templateName", template.name()));
        persistence.recordAudit(user.tenantId(), user.userId(), "USER", "BID_EVAL_FLOW_CREATED",
                flowId, payload("projectId", pid, "subjects", subjects, "maxItems", maxItems,
                        "templateId", template.templateId(), "templateName", template.name()));

        engine.start(user.tenantId(), flowId);
        return detail(store.find(user.tenantId(), flowId)
                .orElseThrow(() -> BidEvalFlowException.notFound("评标流程不存在")));
    }

    public Map<String, Object> get(PilotUserPrincipal user, String flowId) {
        BidEvalFlow flow = requireFlow(user, flowId);
        return detail(flow);
    }

    public Map<String, Object> confirmRubric(PilotUserPrincipal user, String flowId, ConfirmRubricRequest request) {
        BidEvalFlow flow = requireFlow(user, flowId);
        if (!canReview(user)) {
            throw new AccessDeniedException("当前角色无权确认评分表");
        }
        if (!BidEvalFlow.AWAITING_RUBRIC.equals(flow.status())) {
            throw BidEvalFlowException.conflict("FLOW_NOT_AWAITING_RUBRIC",
                    "当前流程状态为“" + BidEvalFlowDefinition.statusLabel(flow.status()) + "”，无需确认评分表");
        }
        Map<String, Object> state = new LinkedHashMap<>(flow.state());
        Map<String, Object> tender = new LinkedHashMap<>(mapOf(state.get("tender")));
        Map<String, Object> rubric = new LinkedHashMap<>(mapOf(tender.get("rubric")));

        Object oldItemsObj = rubric.get("items");
        Map<String, Map<String, Object>> oldById = new HashMap<>();
        if (oldItemsObj instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    Map<String, Object> old = cast(m);
                    String id = trimToNull(str(old.get("itemId")));
                    if (id != null) {
                        oldById.put(id, old);
                    }
                }
            }
        }

        if (request != null && request.items() != null) {
            if (request.items().isEmpty()) {
                throw BidEvalFlowException.badRequest("FLOW_RUBRIC_EMPTY", "评分项不能为空，至少保留 1 个评分项");
            }
            if (request.items().size() > MAX_RUBRIC_ITEMS) {
                throw BidEvalFlowException.badRequest("FLOW_RUBRIC_INVALID",
                        "评分项最多 " + MAX_RUBRIC_ITEMS + " 条");
            }
            List<Map<String, Object>> items = new ArrayList<>();
            Set<String> usedIds = new HashSet<>();
            int row = 0;
            for (RubricItemInput input : request.items()) {
                row++;
                if (input == null) {
                    continue;
                }
                String itemName = trimToNull(input.name());
                if (itemName == null) {
                    throw BidEvalFlowException.badRequest("FLOW_RUBRIC_INVALID", "第 " + row + " 个评分项缺少名称");
                }
                double maxScore = input.maxScore() == null ? 10.0 : input.maxScore();
                double minScore = input.minScore() == null ? 0.0 : input.minScore();
                if (maxScore < 0 || minScore < 0) {
                    throw BidEvalFlowException.badRequest("FLOW_RUBRIC_INVALID",
                            "第 " + row + " 个评分项的分数不能为负数");
                }
                if (minScore > maxScore) {
                    throw BidEvalFlowException.badRequest("FLOW_RUBRIC_INVALID",
                            "第 " + row + " 个评分项的最低分不能大于满分");
                }
                String itemId = trimToNull(input.itemId());
                if (itemId == null) {
                    itemId = String.format("R%02d", items.size() + 1);
                }
                String uniqueId = cut(itemId, 40);
                int seq = 2;
                while (usedIds.contains(uniqueId)) {
                    uniqueId = cut(itemId + "-" + seq, 40);
                    seq++;
                }
                usedIds.add(uniqueId);
                String criteria = trimToNull(input.criteria());
                if (criteria == null) {
                    criteria = itemName;
                }
                String kind = trimToNull(input.kind());
                if (kind == null) {
                    kind = "scoring";
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("itemId", uniqueId);
                item.put("name", cut(itemName, 200));
                item.put("criteria", cut(criteria, 1000));
                item.put("kind", cut(kind, 32));
                item.put("maxScore", round1(maxScore));
                item.put("minScore", round1(minScore));
                Map<String, Object> old = oldById.get(uniqueId);
                if (old != null && old.get("clauseId") != null) {
                    item.put("clauseId", old.get("clauseId"));
                }
                item.put("source", "human");
                items.add(item);
            }
            if (items.isEmpty()) {
                throw BidEvalFlowException.badRequest("FLOW_RUBRIC_EMPTY", "评分项不能为空，至少保留 1 个评分项");
            }
            rubric.put("items", items);
        }

        if (request != null && request.gateClauses() != null) {
            if (request.gateClauses().size() > MAX_GATE_CLAUSES) {
                throw BidEvalFlowException.badRequest("FLOW_GATE_INVALID",
                        "门槛条款最多 " + MAX_GATE_CLAUSES + " 条");
            }
            List<Map<String, Object>> gates = new ArrayList<>();
            Set<String> usedIds = new HashSet<>();
            int row = 0;
            for (GateClauseInput input : request.gateClauses()) {
                row++;
                if (input == null) {
                    continue;
                }
                String text = trimToNull(input.text());
                if (text == null) {
                    throw BidEvalFlowException.badRequest("FLOW_GATE_INVALID", "第 " + row + " 条门槛条款缺少内容");
                }
                String clauseId = trimToNull(input.clauseId());
                if (clauseId == null) {
                    clauseId = String.format("G%02d", gates.size() + 1);
                }
                String uniqueId = cut(clauseId, 40);
                int seq = 2;
                while (usedIds.contains(uniqueId)) {
                    uniqueId = cut(clauseId + "-" + seq, 40);
                    seq++;
                }
                usedIds.add(uniqueId);
                String category = trimToNull(input.category());
                if (category == null) {
                    category = "qualification";
                }
                Map<String, Object> gate = new LinkedHashMap<>();
                gate.put("clauseId", uniqueId);
                gate.put("text", cut(text, 1000));
                gate.put("category", cut(category, 32));
                gate.put("source", "human");
                gates.add(gate);
            }
            rubric.put("gateClauses", gates);
        }

        double total = 0;
        for (Map<String, Object> item : mapList(rubric.get("items"))) {
            total += dbl(item.get("maxScore"));
        }
        if (total <= 0) {
            total = 100;
        }
        rubric.put("totalMaxScore", round1(total));
        rubric.put("confirmed", true);
        rubric.put("confirmedBy", user.userId());
        rubric.put("confirmedByName", displayName(user));
        rubric.put("confirmedAt", Instant.now().toString());
        tender.put("rubric", rubric);
        state.put("tender", tender);
        state.put("stage", BidEvalFlowDefinition.STAGE_TENDER);
        state.put("updatedAt", Instant.now().toString());

        if (!store.confirmRubric(user.tenantId(), flowId, state)) {
            throw BidEvalFlowException.conflict("FLOW_CONFLICT", "流程状态已变化（可能已被取消或确认），请刷新后重试");
        }
        int itemCount = mapList(rubric.get("items")).size();
        int gateCount = mapList(rubric.get("gateClauses")).size();
        String message = "评分表已由 " + displayName(user) + " 确认（" + itemCount + " 个评分项、" + gateCount + " 条门槛）";
        store.addEvent(user.tenantId(), flowId, BidEvalFlowDefinition.STAGE_TENDER, "rubric.confirm",
                null, null, "RUBRIC_CONFIRMED", "info", message,
                payload("itemCount", itemCount, "gateCount", gateCount, "confirmedBy", user.userId()));
        persistence.recordAudit(user.tenantId(), user.userId(), "USER", "BID_EVAL_FLOW_RUBRIC_CONFIRMED",
                flowId, payload("itemCount", itemCount, "gateCount", gateCount));

        engine.resume(user.tenantId(), flowId);
        return detail(store.find(user.tenantId(), flowId)
                .orElseThrow(() -> BidEvalFlowException.notFound("评标流程不存在")));
    }

    public Map<String, Object> cancel(PilotUserPrincipal user, String flowId) {
        BidEvalFlow flow = requireFlow(user, flowId);
        boolean owner = flow.createdBy() != null && flow.createdBy().equals(user.userId());
        if (!"ADMIN".equals(user.role()) && !owner) {
            throw new AccessDeniedException("只有流程创建人或管理员可以取消评标流程");
        }
        if (!BidEvalFlow.RUNNING.equals(flow.status()) && !BidEvalFlow.AWAITING_RUBRIC.equals(flow.status())) {
            throw BidEvalFlowException.conflict("FLOW_NOT_CANCELLABLE",
                    "当前状态为“" + BidEvalFlowDefinition.statusLabel(flow.status()) + "”，不可取消");
        }
        if (!store.cancel(user.tenantId(), flowId, user.userId())) {
            throw BidEvalFlowException.conflict("FLOW_CONFLICT", "流程状态已变化，请刷新后重试");
        }
        store.addEvent(user.tenantId(), flowId, flow.currentStage(), "flow.cancel", null, null,
                "FLOW_CANCELLED", "warn", "评标流程已由 " + displayName(user) + " 取消",
                payload("cancelledBy", user.userId()));
        persistence.recordAudit(user.tenantId(), user.userId(), "USER", "BID_EVAL_FLOW_CANCELLED",
                flowId, payload("projectId", flow.projectId()));
        return detail(store.find(user.tenantId(), flowId)
                .orElseThrow(() -> BidEvalFlowException.notFound("评标流程不存在")));
    }

    public Map<String, Object> report(PilotUserPrincipal user, String flowId) {
        BidEvalFlow flow = requireFlow(user, flowId);
        Map<String, Object> report = mapOf(flow.state().get("report"));
        if (report.isEmpty()) {
            throw BidEvalFlowException.conflict("FLOW_REPORT_NOT_READY",
                    "评标报告尚未生成（流程状态：" + BidEvalFlowDefinition.statusLabel(flow.status()) + "）");
        }
        return report;
    }

    private BidEvalFlow requireFlow(PilotUserPrincipal user, String flowId) {
        String id = trimToNull(flowId);
        if (id == null) {
            throw BidEvalFlowException.notFound("评标流程不存在");
        }
        BidEvalFlow flow = store.find(user.tenantId(), id)
                .orElseThrow(() -> BidEvalFlowException.notFound("评标流程不存在"));
        if (!visible(user, flow)) {
            throw new AccessDeniedException("无权访问该评标流程");
        }
        return flow;
    }

    private boolean visible(PilotUserPrincipal user, BidEvalFlow flow) {
        if ("ADMIN".equals(user.role())) {
            return true;
        }
        if (flow.createdBy() != null && flow.createdBy().equals(user.userId())) {
            return true;
        }
        return orgScope.canSeeData(user, flow.orgId());
    }

    private Map<String, Object> detail(BidEvalFlow flow) {
        Map<String, Object> state = new LinkedHashMap<>(flow.state());
        Map<String, Object> extract = mapOf(state.get("extract"));
        Map<String, Object> tender = mapOf(state.get("tender"));
        Map<String, Object> bidParse = mapOf(state.get("bidParse"));
        Map<String, Object> scoring = mapOf(state.get("scoring"));
        Map<String, Object> report = mapOf(state.get("report"));
        Map<String, Object> rubric = mapOf(tender.get("rubric"));

        List<Map<String, Object>> storedDocs = mapList(extract.get("documents"));
        List<Map<String, Object>> docs = new ArrayList<>();
        for (Map<String, Object> doc : storedDocs) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (Map.Entry<String, Object> entry : doc.entrySet()) {
                if (!"blocks".equals(entry.getKey())) {
                    row.put(entry.getKey(), entry.getValue());
                }
            }
            docs.add(row);
        }
        List<Map<String, Object>> bidders = mapList(bidParse.get("bidders"));
        List<Map<String, Object>> requirements = mapList(tender.get("requirements"));
        List<Map<String, Object>> events = new ArrayList<>();
        for (Map<String, Object> event : store.listEvents(flow.tenantId(), flow.flowId(), 300)) {
            Map<String, Object> copy = new LinkedHashMap<>(event);
            copy.put("at", time(event.get("at")));
            events.add(copy);
        }

        Map<String, Object> tenderView = new LinkedHashMap<>();
        tenderView.put("documents", mapList(tender.get("documents")));
        tenderView.put("tasks", mapList(tender.get("tasks")));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("flowId", flow.flowId());
        out.put("tenantId", flow.tenantId());
        out.put("projectId", flow.projectId());
        String projectName = trimToNull(str(mapOf(flow.input()).get("projectName")));
        if (projectName == null) {
            projectName = projects.findName(flow.tenantId(), flow.projectId()).orElse(flow.projectId());
        }
        out.put("projectName", projectName);
        out.put("name", flow.name());
        out.put("status", flow.status());
        out.put("statusLabel", BidEvalFlowDefinition.statusLabel(flow.status()));
        out.put("currentStage", flow.currentStage());
        out.put("stageLabel", BidEvalFlowDefinition.stageLabel(flow.currentStage()));
        out.put("rubricStatus", flow.rubricStatus());
        out.put("createdBy", flow.createdBy());
        out.put("createdByName", flow.createdByName());
        out.put("createdByRole", flow.createdByRole());
        out.put("orgId", flow.orgId());
        out.put("errorCode", flow.errorCode());
        out.put("errorMessage", flow.errorMessage());
        out.put("cancelledBy", flow.cancelledBy());
        out.put("createdAt", time(flow.createdAt()));
        out.put("updatedAt", time(flow.updatedAt()));
        out.put("startedAt", time(flow.startedAt()));
        out.put("finishedAt", time(flow.finishedAt()));
        out.put("input", flow.input());
        Map<String, Object> inputMap = mapOf(flow.input());
        out.put("templateId", inputMap.get("templateId"));
        out.put("templateName", inputMap.get("templateName"));
        out.put("template", inputMap.get("template"));
        out.put("documents", docs);
        out.put("tender", tenderView);
        out.put("rubric", rubric);
        out.put("requirements", requirements);
        out.put("bidders", bidders);
        out.put("scoring", scoring);
        out.put("report", report);
        out.put("stages", stages(flow, docs, rubric, bidders, scoring, report));
        out.put("events", events);
        return out;
    }

    private List<Map<String, Object>> stages(BidEvalFlow flow, List<Map<String, Object>> docs,
            Map<String, Object> rubric, List<Map<String, Object>> bidders,
            Map<String, Object> scoring, Map<String, Object> report) {
        List<Map<String, Object>> out = new ArrayList<>();
        Object stagesObj = BidEvalFlowDefinition.definition().get("stages");
        if (!(stagesObj instanceof List<?> defs)) {
            return out;
        }
        for (Object item : defs) {
            if (!(item instanceof Map<?, ?> rawStage)) {
                continue;
            }
            Map<String, Object> def = cast(rawStage);
            String key = str(def.get("key"));
            List<Map<String, Object>> employees = new ArrayList<>();
            if (def.get("employees") instanceof List<?> profiles) {
                for (Object profile : profiles) {
                    String p = str(profile);
                    Map<String, Object> emp = new LinkedHashMap<>();
                    emp.put("agentProfile", p);
                    emp.put("label", BidEvalFlowDefinition.profileLabel(p));
                    Map<String, Object> stepCfg = stepConfig(flow, p);
                    emp.put("required", BidEvalFlowDefinition.profileRequired(p));
                    emp.put("enabled", stepCfg.get("enabled"));
                    emp.put("timeoutSeconds", stepCfg.get("timeoutSeconds"));
                    employees.add(emp);
                }
            }
            String[] stateInfo = stageState(key, flow, docs, rubric, bidders, scoring, report);
            Map<String, Object> stage = new LinkedHashMap<>();
            stage.put("key", key);
            stage.put("label", str(def.get("label")));
            stage.put("description", str(def.get("description")));
            stage.put("status", stateInfo[0]);
            stage.put("statusLabel", stateInfo[1]);
            stage.put("employees", employees);
            stage.put("summary", stageSummary(key, docs, rubric, bidders, scoring, report));
            out.add(stage);
        }
        return out;
    }

    private static String[] stageState(String key, BidEvalFlow flow, List<Map<String, Object>> docs,
            Map<String, Object> rubric, List<Map<String, Object>> bidders,
            Map<String, Object> scoring, Map<String, Object> report) {
        String status = flow.status();
        String current = flow.currentStage();
        if (BidEvalFlow.CANCELLED.equals(status) && key.equals(current)) {
            return new String[] {"cancelled", "已取消"};
        }
        if (BidEvalFlow.FAILED.equals(status) && key.equals(current)) {
            return new String[] {"failed", "失败"};
        }
        boolean runningHere = BidEvalFlow.RUNNING.equals(status) && key.equals(current);
        String[] completed = {"completed", "已完成"};
        String[] running = {"running", "执行中"};
        String[] pending = {"pending", "待执行"};
        String[] awaiting = {"awaiting_confirm", "待确认评分表"};
        return switch (key) {
            case BidEvalFlowDefinition.STAGE_EXTRACT -> {
                if (runningHere) {
                    yield running;
                }
                yield docs.isEmpty() ? pending : completed;
            }
            case BidEvalFlowDefinition.STAGE_TENDER -> {
                if (Boolean.TRUE.equals(rubric.get("confirmed"))) {
                    yield completed;
                }
                if (BidEvalFlow.AWAITING_RUBRIC.equals(status)) {
                    yield awaiting;
                }
                if (runningHere) {
                    yield running;
                }
                yield rubric.isEmpty() ? pending : awaiting;
            }
            case BidEvalFlowDefinition.STAGE_BID_PARSE -> {
                if (runningHere) {
                    yield running;
                }
                yield bidders.isEmpty() ? pending : completed;
            }
            case BidEvalFlowDefinition.STAGE_SCORING -> {
                if (runningHere) {
                    yield running;
                }
                yield !scoring.isEmpty() || BidEvalFlow.COMPLETED.equals(status) ? completed : pending;
            }
            case BidEvalFlowDefinition.STAGE_REPORT -> {
                if (BidEvalFlow.COMPLETED.equals(status)) {
                    yield completed;
                }
                if (runningHere) {
                    yield running;
                }
                yield report.isEmpty() ? pending : completed;
            }
            default -> pending;
        };
    }

    private static String stageSummary(String key, List<Map<String, Object>> docs,
            Map<String, Object> rubric, List<Map<String, Object>> bidders,
            Map<String, Object> scoring, Map<String, Object> report) {
        return switch (key) {
            case BidEvalFlowDefinition.STAGE_EXTRACT ->
                    docs.isEmpty() ? "" : docs.size() + " 份文档已生成文字底稿";
            case BidEvalFlowDefinition.STAGE_TENDER -> {
                if (rubric.isEmpty()) {
                    yield "";
                }
                yield mapList(rubric.get("items")).size() + " 个评分项 · "
                        + mapList(rubric.get("gateClauses")).size() + " 条门槛 · 满分 "
                        + fmt(dbl(rubric.get("totalMaxScore")));
            }
            case BidEvalFlowDefinition.STAGE_BID_PARSE ->
                    bidders.isEmpty() ? "" : bidders.size() + " 家投标人标题树与章节已解析";
            case BidEvalFlowDefinition.STAGE_SCORING -> {
                List<Map<String, Object>> scored = mapList(scoring.get("bidders"));
                yield scored.isEmpty() ? "" : scored.size() + " 家投标人已完成门槛核查与逐项评分";
            }
            case BidEvalFlowDefinition.STAGE_REPORT ->
                    report.isEmpty() ? "" : "评标报告已汇总（AI 建议分供人工复评）";
            default -> "";
        };
    }

    private static boolean canCreate(PilotUserPrincipal user) {
        return "ADMIN".equals(user.role()) || "SUBMITTER".equals(user.role());
    }

    private static boolean canReview(PilotUserPrincipal user) {
        return "ADMIN".equals(user.role()) || "SUBMITTER".equals(user.role()) || "APPROVER".equals(user.role());
    }

    private static String displayName(PilotUserPrincipal user) {
        String name = trimToNull(user.displayName());
        return name != null ? name : user.username();
    }

    private Map<String, Object> stepConfig(BidEvalFlow flow, String profile) {
        Map<String, Object> template = mapOf(mapOf(flow.input()).get("template"));
        Map<String, Object> sc = mapOf(mapOf(template.get("steps")).get(profile));
        boolean enabled = sc.containsKey("enabled") && sc.get("enabled") != null
                ? Boolean.TRUE.equals(sc.get("enabled")) || "true".equalsIgnoreCase(String.valueOf(sc.get("enabled")))
                : true;
        if (BidEvalFlowDefinition.profileRequired(profile)) {
            enabled = true;
        }
        int timeout = (int) numVal(sc.get("timeoutSeconds"), props.stepTimeoutSeconds());
        if (timeout <= 0) {
            timeout = props.stepTimeoutSeconds();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enabled", enabled);
        out.put("timeoutSeconds", timeout);
        return out;
    }

    private static long numVal(Object value, long fallback) {
        if (value instanceof Number n) {
            return n.longValue();
        }
        if (value instanceof String text) {
            try {
                return (long) Double.parseDouble(text.trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private static String newTemplateId() {
        String hex = UUID.randomUUID().toString().replace("-", "");
        return "tpl_" + hex.substring(0, 22);
    }

    private static String newFlowId() {
        String hex = UUID.randomUUID().toString().replace("-", "");
        return "flw_" + hex.substring(0, 22);
    }

    private static Map<String, Object> payload(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            if (pairs[i + 1] != null) {
                map.put(String.valueOf(pairs[i]), pairs[i + 1]);
            }
        }
        return map;
    }

    private static String time(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LocalDateTime ldt) {
            return ldt.toString();
        }
        return String.valueOf(value);
    }

    private static Map<String, Object> mapOf(Object value) {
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

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Map<?, ?> map) {
        return (Map<String, Object>) map;
    }

    private static long num(Object value) {
        if (value instanceof Number n) {
            return n.longValue();
        }
        if (value instanceof String s) {
            try {
                return (long) Double.parseDouble(s.trim());
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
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

    private static double round1(double value) {
        return BigDecimal.valueOf(value).setScale(1, RoundingMode.HALF_UP).doubleValue();
    }

    private static String fmt(double value) {
        if (value == Math.rint(value)) {
            return String.valueOf((long) value);
        }
        return BigDecimal.valueOf(value).setScale(1, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String cut(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
