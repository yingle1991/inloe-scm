package com.inloe.poc.bid.flow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.bid.BidBlockStore;
import com.inloe.poc.bid.BidClauseStore;
import com.inloe.poc.bid.BidDocumentRepository;
import com.inloe.poc.bid.BidDocumentView;
import com.inloe.poc.bid.BidProject;
import com.inloe.poc.bid.BidProjectRepository;
import com.inloe.poc.bid.clause.BidClauseBlock;
import com.inloe.poc.bid.response.BidEvidenceBlock;
import com.inloe.poc.bid.score.BidScoreSheet;
import com.inloe.poc.persistence.TaskPersistence;
import jakarta.annotation.PreDestroy;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 标书评标五阶段编排引擎（extract → tender → bid_parse → scoring → report）。
 * 每个阶段通过 BbmgEmployeeClient 调用网关 BBMG 数字员工，state_json 每次整份落快照；
 * tender 完成后进入 AWAITING_RUBRIC 暂停，人工确认评分表后由 resume 继续后续阶段。
 */
@Service
public class BidEvalFlowEngine {

    private static final Logger log = LoggerFactory.getLogger(BidEvalFlowEngine.class);
    private static final Pattern NUMBER = Pattern.compile("-?\\d+(?:\\.\\d+)?");
    private static final Pattern SCORE_PATTERN = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*分");
    private static final Pattern HAN = Pattern.compile("[\\u4e00-\\u9fa5]{2,}");
    private static final Pattern ALNUM = Pattern.compile("[A-Za-z0-9]{2,}");
    private static final Set<String> STOP_TERMS = Set.of(
            "的", "了", "和", "与", "及", "或", "在", "对", "应", "须", "项目", "投标", "文件", "要求",
            "评分", "标准", "满足", "具有", "具备", "有效", "相关", "证明", "材料", "内容", "得分",
            "以上", "以下", "应当", "需要", "以及", "及其", "进行", "包括", "符合", "根据", "按照",
            "规定", "提供", "不少于", "不低于", "不大于", "不超过", "其中", "其他", "须提供");

    private final BidEvalFlowStore store;
    private final BidEvalFlowProperties props;
    private final BidDocumentRepository documents;
    private final BidBlockStore blocks;
    private final BidClauseStore clauses;
    private final BidProjectRepository projects;
    private final BbmgEmployeeClient employees;
    private final TaskPersistence persistence;
    private final ObjectMapper mapper;
    private final ExecutorService executor;

    public BidEvalFlowEngine(BidEvalFlowStore store, BidEvalFlowProperties props,
            BidDocumentRepository documents, BidBlockStore blocks, BidClauseStore clauses,
            BidProjectRepository projects, BbmgEmployeeClient employees, TaskPersistence persistence,
            ObjectMapper mapper) {
        this.store = store;
        this.props = props;
        this.documents = documents;
        this.blocks = blocks;
        this.clauses = clauses;
        this.projects = projects;
        this.employees = employees;
        this.persistence = persistence;
        this.mapper = mapper;
        AtomicInteger seq = new AtomicInteger();
        this.executor = Executors.newFixedThreadPool(props.workerThreads(), runnable -> {
            Thread thread = new Thread(runnable, "bid-eval-flow-" + seq.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }

    public void start(String tenantId, String flowId) {
        executor.submit(() -> runFlow(tenantId, flowId));
    }

    public void resume(String tenantId, String flowId) {
        executor.submit(() -> runFlow(tenantId, flowId));
    }

    /** 同步执行当前阶段之后的编排；单元测试可直接调用，生产由线程池驱动。 */
    void runFlow(String tenantId, String flowId) {
        Optional<BidEvalFlow> found = store.find(tenantId, flowId);
        if (found.isEmpty()) {
            return;
        }
        BidEvalFlow flow = found.get();
        if (!BidEvalFlow.RUNNING.equals(flow.status())) {
            return;
        }
        PilotUserPrincipal actor = new PilotUserPrincipal(
                flow.createdBy(), "flow-engine", "", flow.createdByName(),
                tenantId, flow.projectId(), flow.createdByRole(), true, null, flow.orgId());
        Map<String, Object> state = new LinkedHashMap<>(flow.state());
        String stage = flow.currentStage() == null ? BidEvalFlowDefinition.STAGE_EXTRACT : flow.currentStage();
        String rubricStatus = flow.rubricStatus() == null ? "pending" : flow.rubricStatus();
        try {
            if (BidEvalFlowDefinition.STAGE_EXTRACT.equals(stage)) {
                ensureRunning(flow);
                runExtract(flow, actor, state);
                stage = BidEvalFlowDefinition.STAGE_TENDER;
            }
            if (BidEvalFlowDefinition.STAGE_TENDER.equals(stage)) {
                if (!"confirmed".equals(rubricStatus)) {
                    ensureRunning(flow);
                    runTender(flow, actor, state);
                    return;
                }
                rubricStatus = "confirmed";
                stage = BidEvalFlowDefinition.STAGE_BID_PARSE;
            }
            if (BidEvalFlowDefinition.STAGE_BID_PARSE.equals(stage)) {
                ensureRunning(flow);
                runBidParse(flow, actor, state);
                stage = BidEvalFlowDefinition.STAGE_SCORING;
            }
            if (BidEvalFlowDefinition.STAGE_SCORING.equals(stage)) {
                ensureRunning(flow);
                runScoring(flow, actor, state);
                stage = BidEvalFlowDefinition.STAGE_REPORT;
            }
            if (BidEvalFlowDefinition.STAGE_REPORT.equals(stage)) {
                ensureRunning(flow);
                runReport(flow, state);
            }
        } catch (BidEvalFlowException e) {
            if ("FLOW_CANCELLED".equals(e.code())) {
                boolean changed = store.transition(tenantId, flowId, BidEvalFlow.RUNNING, BidEvalFlow.CANCELLED,
                        stage, rubricStatus, state, null, null, true);
                if (changed) {
                    event(flow, stage, null, null, null, "FLOW_CANCELLED", "info", "流程已取消执行", null);
                }
                return;
            }
            fail(flow, stage, rubricStatus, state, e.code(), e.getMessage());
        } catch (RuntimeException e) {
            log.error("评标流程 {} 编排异常", flowId, e);
            fail(flow, stage, rubricStatus, state, "FLOW_INTERNAL_ERROR",
                    e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }

    private void fail(BidEvalFlow flow, String stage, String rubricStatus, Map<String, Object> state,
            String code, String message) {
        state.put("stage", stage);
        state.put("failedStep", Map.of("stage", stage, "code", code == null ? "FLOW_FAILED" : code,
                "message", cut(message, 480)));
        boolean changed = store.transition(flow.tenantId(), flow.flowId(), BidEvalFlow.RUNNING,
                BidEvalFlow.FAILED, stage, rubricStatus, state, code, cut(message, 480), true);
        if (changed) {
            event(flow, stage, null, null, null, "FLOW_FAILED", "failed",
                    "流程失败：" + nz(message), payload("code", code));
        } else {
            log.warn("评标流程 {} 进入失败态时状态已改变（{}）", flow.flowId(), store.status(flow.tenantId(), flow.flowId()));
        }
    }

    // ---------------------------------------------------------------- extract

    private void runExtract(BidEvalFlow flow, PilotUserPrincipal actor, Map<String, Object> state) {
        String tenant = flow.tenantId();
        String pid = flow.projectId();
        event(flow, BidEvalFlowDefinition.STAGE_EXTRACT, "extract.documents", null, null,
                "STAGE_STARTED", "info", "开始文档解析与 OCR", null);
        List<BidDocumentView> parsed = new ArrayList<>();
        for (BidDocumentView doc : documents.list(tenant, pid, null, null, 100)) {
            if ("PARSED".equalsIgnoreCase(doc.parseStatus())) {
                parsed.add(doc);
            }
        }
        parsed.sort(Comparator.comparingInt(doc -> kindRank(doc.kind())));
        List<Map<String, Object>> docs = new ArrayList<>();
        int max = props.maxDocuments();
        for (BidDocumentView doc : parsed) {
            if (docs.size() >= max) {
                break;
            }
            ensureRunning(flow);
            List<BidClauseBlock> local = blocks.listForCategorize(tenant, pid, doc.documentId(), 40);
            if (local.isEmpty()) {
                continue;
            }
            List<Map<String, Object>> payloadBlocks = new ArrayList<>();
            for (BidClauseBlock block : local) {
                if (payloadBlocks.size() >= 24) {
                    break;
                }
                String text = block.text();
                if (text == null || text.isBlank()) {
                    continue;
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("block_id", doc.documentId() + ":" + block.seq());
                item.put("seq", block.seq());
                item.put("page", block.page());
                item.put("kind", block.kind());
                item.put("chapter", cut(block.chapter(), 60));
                item.put("section", cut(block.section(), 60));
                item.put("text", cut(text, 240));
                payloadBlocks.add(item);
            }
            if (payloadBlocks.isEmpty()) {
                continue;
            }
            Map<String, Object> documentParam = new LinkedHashMap<>();
            documentParam.put("document_id", doc.documentId());
            documentParam.put("filename", doc.filename());
            documentParam.put("kind", doc.kind());
            documentParam.put("subject", doc.subject());
            documentParam.put("page_count", doc.pageCount());
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("document", documentParam);
            params.put("blocks", payloadBlocks);
            params.put("max_blocks", 24);

            BbmgEmployeeClient.Invocation inv = null;
            List<Map<String, Object>> ocrBlocks = List.of();
            boolean ocrDisabled = !stepEnabled(flow, BidEvalFlowDefinition.PROFILE_PAGE_OCR);
            if (!ocrDisabled) {
                inv = invokeEmployee(flow, actor, BidEvalFlowDefinition.PROFILE_PAGE_OCR, params);
                ocrBlocks = mapList(inv.data().get("blocks"));
            }
            boolean fallback = ocrDisabled || ocrBlocks.isEmpty();
            List<Map<String, Object>> merged = new ArrayList<>();
            if (fallback) {
                for (Map<String, Object> pb : payloadBlocks) {
                    merged.add(new LinkedHashMap<>(pb));
                }
            } else {
                int seq = 0;
                for (Map<String, Object> ob : ocrBlocks) {
                    if (merged.size() >= 24) {
                        break;
                    }
                    seq++;
                    Map<String, Object> item = new LinkedHashMap<>();
                    String blockId = str(ob.get("block_id"));
                    item.put("block_id", blockId == null || blockId.isBlank()
                            ? doc.documentId() + ":" + seq : blockId);
                    item.put("seq", ob.get("seq") == null ? seq : ob.get("seq"));
                    item.put("page", ob.get("page"));
                    item.put("kind", ob.get("kind"));
                    item.put("text", cut(ob.get("text"), 240));
                    item.put("confidence", ob.get("confidence"));
                    merged.add(item);
                }
            }
            List<Map<String, Object>> stored = new ArrayList<>();
            for (Map<String, Object> m : merged) {
                if (stored.size() >= 16) {
                    break;
                }
                Map<String, Object> s = new LinkedHashMap<>(m);
                s.put("text", cut(m.get("text"), 140));
                stored.add(s);
            }
            Map<String, Object> docState = new LinkedHashMap<>();
            docState.put("documentId", doc.documentId());
            docState.put("filename", doc.filename());
            docState.put("kind", doc.kind());
            docState.put("subject", doc.subject());
            docState.put("pageCount", doc.pageCount());
            docState.put("blockCount", blocks.countByDocument(tenant, pid, doc.documentId()));
            docState.put("ocrBlockCount", merged.size());
            docState.put("fallback", fallback);
            docState.put("blocks", stored);
            docState.put("taskId", inv == null ? null : inv.taskId());
            docState.put("gatewayProjectId", inv == null ? null : inv.gatewayProjectId());
            docState.put("elapsedMs", inv == null ? 0L : inv.elapsedMs());
            docState.put("skipped", ocrDisabled);
            docs.add(docState);
            if (ocrDisabled) {
                event(flow, BidEvalFlowDefinition.STAGE_EXTRACT, "extract.ocr",
                        BidEvalFlowDefinition.PROFILE_PAGE_OCR, null, "STEP_SKIPPED", "info",
                        "已使用本地解析块（模板未启用 OCR）：" + doc.filename() + "（" + merged.size() + " 块）",
                        payload("fallback", BidEvalFlowDefinition.profileFallback(
                                BidEvalFlowDefinition.PROFILE_PAGE_OCR), "fallbackUsed", true));
            } else {
                event(flow, BidEvalFlowDefinition.STAGE_EXTRACT, "extract.ocr",
                        BidEvalFlowDefinition.PROFILE_PAGE_OCR, inv.taskId(), "STEP_COMPLETED", "ok",
                        "已识别 " + doc.filename() + "（" + merged.size() + " 块"
                                + (fallback ? "，本地兜底" : "") + "）",
                        payload("taskId", inv.taskId(), "gatewayProjectId", inv.gatewayProjectId(),
                                "elapsedMs", inv.elapsedMs(), "fallback", fallback));
            }
        }
        if (docs.isEmpty()) {
            throw BidEvalFlowException.stepFailed("FLOW_NO_DOCUMENTS",
                    "项目没有可用的已解析文档，请先上传并解析招标/投标文件");
        }
        Map<String, Object> extract = new LinkedHashMap<>();
        extract.put("documents", docs);
        state.put("extract", extract);
        if (!saveProgress(flow, BidEvalFlowDefinition.STAGE_TENDER, "pending", state)) {
            throw stateChanged(flow);
        }
        event(flow, BidEvalFlowDefinition.STAGE_EXTRACT, "extract.completed", null, null,
                "STAGE_COMPLETED", "ok", "文档解析完成，共 " + docs.size() + " 份", null);
    }

    // ----------------------------------------------------------------- tender

    private void runTender(BidEvalFlow flow, PilotUserPrincipal actor, Map<String, Object> state) {
        String tenant = flow.tenantId();
        String pid = flow.projectId();
        event(flow, BidEvalFlowDefinition.STAGE_TENDER, "tender.rubric", null, null,
                "STAGE_STARTED", "info", "开始招标评分表提取与需求拆解", null);
        List<Map<String, Object>> extractDocs = mapList(map(state.get("extract")).get("documents"));
        List<Map<String, Object>> tenderDocs = new ArrayList<>();
        for (Map<String, Object> doc : extractDocs) {
            String kind = str(doc.get("kind"));
            if ("tender".equals(kind) || "addendum".equals(kind) || "clarify".equals(kind)) {
                tenderDocs.add(doc);
            }
        }
        if (tenderDocs.isEmpty()) {
            tenderDocs.addAll(extractDocs);
        }
        String projectName = projects.findName(tenant, pid)
                .orElse(nz(str(flow.input().get("projectName"))));
        Map<String, Object> projectMeta = new LinkedHashMap<>();
        projectMeta.put("project_id", pid);
        projectMeta.put("name", projectName);

        List<Map<String, Object>> scoringClauses = clauses.listBaseline(tenant, pid, "scoring", 60);
        List<Map<String, Object>> qualification = clauses.listBaseline(tenant, pid, "qualification", 30);
        List<Map<String, Object>> disqualify = clauses.listBaseline(tenant, pid, "disqualify", 30);
        List<Map<String, Object>> candidateClauses = new ArrayList<>();
        for (Map<String, Object> clause : scoringClauses) {
            if (candidateClauses.size() >= 20) {
                break;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("clause_id", clause.get("clauseId"));
            item.put("code", cut(clause.get("code"), 40));
            item.put("title", cut(clause.get("title"), 100));
            item.put("text", cut(joinClause(clause), 300));
            item.put("page", clause.get("page"));
            item.put("locator", cut(clause.get("locator"), 80));
            candidateClauses.add(item);
        }
        List<Map<String, Object>> candidateGates = new ArrayList<>();
        for (List<Map<String, Object>> source : List.of(qualification, disqualify)) {
            for (Map<String, Object> clause : source) {
                if (candidateGates.size() >= 20) {
                    break;
                }
                String text = joinClause(clause);
                if (text.isBlank()) {
                    continue;
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("clause_id", clause.get("clauseId"));
                item.put("text", cut(text, 200));
                item.put("category", clause.get("category"));
                candidateGates.add(item);
            }
        }
        List<Map<String, Object>> tenderDocumentsParam = new ArrayList<>();
        for (Map<String, Object> doc : tenderDocs) {
            if (tenderDocumentsParam.size() >= 3) {
                break;
            }
            List<Map<String, Object>> docBlocks = new ArrayList<>();
            for (Map<String, Object> b : mapList(doc.get("blocks"))) {
                if (docBlocks.size() >= 12) {
                    break;
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("block_id", b.get("block_id"));
                item.put("page", b.get("page"));
                item.put("kind", b.get("kind"));
                item.put("text", cut(b.get("text"), 160));
                docBlocks.add(item);
            }
            if (docBlocks.isEmpty()) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("document_id", doc.get("documentId"));
            item.put("filename", doc.get("filename"));
            item.put("kind", doc.get("kind"));
            item.put("blocks", docBlocks);
            tenderDocumentsParam.add(item);
        }
        String tenderText = tenderText(tenderDocs);

        List<Map<String, Object>> taskRecords = new ArrayList<>();
        Map<String, Object> extractParams = new LinkedHashMap<>();
        extractParams.put("project", projectMeta);
        extractParams.put("tender_documents", tenderDocumentsParam);
        extractParams.put("candidate_clauses", candidateClauses);
        extractParams.put("candidate_gate_clauses", candidateGates);
        extractParams.put("candidate_tables", List.of());
        int maxRubricItems = templateMaxItems(flow);
        BbmgEmployeeClient.Invocation inv = null;
        List<Map<String, Object>> items = new ArrayList<>();
        List<Map<String, Object>> gates = new ArrayList<>();
        String rubricSource = "disabled";
        if (stepEnabled(flow, BidEvalFlowDefinition.PROFILE_RUBRIC_EXTRACT)) {
            inv = invokeAndRecord(flow, actor, taskRecords,
                    BidEvalFlowDefinition.STAGE_TENDER, "tender.rubric_extract",
                    BidEvalFlowDefinition.PROFILE_RUBRIC_EXTRACT, extractParams, "招标评分表提取完成");
            items = normalizeRubricItems(inv.data().get("items"),
                    BidEvalFlowDefinition.PROFILE_RUBRIC_EXTRACT);
            gates = normalizeGateClauses(inv.data().get("gate_clauses"),
                    BidEvalFlowDefinition.PROFILE_RUBRIC_EXTRACT);
            rubricSource = BidEvalFlowDefinition.PROFILE_RUBRIC_EXTRACT;
        } else {
            skipAndRecord(flow, taskRecords, BidEvalFlowDefinition.STAGE_TENDER, "tender.rubric_extract",
                    BidEvalFlowDefinition.PROFILE_RUBRIC_EXTRACT, "模板未启用，跳过评分表提取");
        }
        if (items.isEmpty()) {
            if (stepEnabled(flow, BidEvalFlowDefinition.PROFILE_RUBRIC_DRAFT)) {
                Map<String, Object> constraints = new LinkedHashMap<>();
                constraints.put("total_score", 100);
                constraints.put("max_items", maxRubricItems);
                Map<String, Object> draftParams = new LinkedHashMap<>();
                draftParams.put("project", projectMeta);
                draftParams.put("summary", cut(tenderText, 3000));
                draftParams.put("evaluation_factors", candidateClauses);
                draftParams.put("constraints", constraints);
                inv = invokeAndRecord(flow, actor, taskRecords, BidEvalFlowDefinition.STAGE_TENDER,
                        "tender.rubric_draft", BidEvalFlowDefinition.PROFILE_RUBRIC_DRAFT, draftParams,
                        "未提取到评分项，已调用评分表起草");
                items = normalizeRubricItems(inv.data().get("items"), BidEvalFlowDefinition.PROFILE_RUBRIC_DRAFT);
                if (!items.isEmpty()) {
                    rubricSource = BidEvalFlowDefinition.PROFILE_RUBRIC_DRAFT;
                }
            } else {
                skipAndRecord(flow, taskRecords, BidEvalFlowDefinition.STAGE_TENDER, "tender.rubric_draft",
                        BidEvalFlowDefinition.PROFILE_RUBRIC_DRAFT, "模板未启用，跳过评分表起草");
            }
        }
        List<Map<String, Object>> requirements = new ArrayList<>();
        if (stepEnabled(flow, BidEvalFlowDefinition.PROFILE_REQ_DECOMPOSE)) {
            Map<String, Object> reqParams = new LinkedHashMap<>();
            reqParams.put("project", projectMeta);
            reqParams.put("requirements_text", cut(tenderText, 3500));
            reqParams.put("candidate_clauses", candidateClauses);
            inv = invokeAndRecord(flow, actor, taskRecords, BidEvalFlowDefinition.STAGE_TENDER,
                    "tender.req_decompose", BidEvalFlowDefinition.PROFILE_REQ_DECOMPOSE, reqParams,
                    "技术/评审需求拆解完成");
            requirements = normalizePoints(inv.data().get("points"),
                    BidEvalFlowDefinition.PROFILE_REQ_DECOMPOSE);
        } else {
            skipAndRecord(flow, taskRecords, BidEvalFlowDefinition.STAGE_TENDER, "tender.req_decompose",
                    BidEvalFlowDefinition.PROFILE_REQ_DECOMPOSE, "模板未启用，跳过技术/评审需求拆解");
        }

        if (items.isEmpty()) {
            int idx = 0;
            for (Map<String, Object> clause : scoringClauses) {
                if (items.size() >= maxRubricItems) {
                    break;
                }
                String title = nz(str(clause.get("title")));
                String body = nz(str(clause.get("body")));
                String text = (title + " " + body).trim();
                if (text.isEmpty()) {
                    continue;
                }
                idx++;
                Double maxScore = BidScoreSheet.maxScore(clause);
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("itemId", String.format("R%02d", idx));
                item.put("name", cut(title.isBlank() ? text : title, 200));
                item.put("criteria", cut(text, 1000));
                item.put("kind", "scoring");
                item.put("maxScore", round1(maxScore == null || maxScore <= 0 ? 10.0 : maxScore));
                item.put("minScore", 0.0);
                item.put("clauseId", str(clause.get("clauseId")));
                item.put("source", "clause-fallback");
                items.add(item);
            }
            rubricSource = "clause-fallback";
        }
        if (items.isEmpty()) {
            throw new BidEvalFlowException("FLOW_NO_RUBRIC", 409,
                    "未能从招标文件中提取或起草评分表，请先在条款归口补充评分条款");
        }
        if (items.size() > maxRubricItems) {
            items = new ArrayList<>(items.subList(0, maxRubricItems));
        }
        if (gates.isEmpty()) {
            for (List<Map<String, Object>> source : List.of(qualification, disqualify)) {
                for (Map<String, Object> clause : source) {
                    if (gates.size() >= 12) {
                        break;
                    }
                    String text = joinClause(clause);
                    if (text.isBlank()) {
                        continue;
                    }
                    Map<String, Object> gate = new LinkedHashMap<>();
                    gate.put("clauseId", str(clause.get("clauseId")));
                    gate.put("text", cut(text, 240));
                    gate.put("category", nz(str(clause.get("category"))));
                    gate.put("source", "clause-fallback");
                    gates.add(gate);
                }
            }
        }
        if (gates.size() > 12) {
            gates = new ArrayList<>(gates.subList(0, 12));
        }
        double totalMax = 0;
        for (Map<String, Object> item : items) {
            totalMax += dbl(item.get("maxScore"), 0);
        }
        if (totalMax <= 0) {
            totalMax = 100;
        }
        Map<String, Object> rubric = new LinkedHashMap<>();
        rubric.put("items", items);
        rubric.put("gateClauses", gates);
        rubric.put("source", rubricSource);
        rubric.put("totalMaxScore", round1(totalMax));
        rubric.put("confirmed", false);
        rubric.put("confirmedBy", null);
        rubric.put("confirmedByName", null);
        rubric.put("confirmedAt", null);
        List<Map<String, Object>> tenderDocSummaries = new ArrayList<>();
        for (Map<String, Object> doc : tenderDocs) {
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("documentId", doc.get("documentId"));
            summary.put("filename", doc.get("filename"));
            summary.put("kind", doc.get("kind"));
            summary.put("pageCount", doc.get("pageCount"));
            tenderDocSummaries.add(summary);
        }
        Map<String, Object> tender = new LinkedHashMap<>();
        tender.put("documents", tenderDocSummaries);
        tender.put("tasks", taskRecords);
        tender.put("rubric", rubric);
        tender.put("requirements", requirements);
        state.put("tender", tender);
        state.put("stage", BidEvalFlowDefinition.STAGE_TENDER);
        boolean changed = store.transition(tenant, flow.flowId(), BidEvalFlow.RUNNING,
                BidEvalFlow.AWAITING_RUBRIC, BidEvalFlowDefinition.STAGE_TENDER, "pending", state,
                null, null, false);
        if (!changed) {
            throw stateChanged(flow);
        }
        event(flow, BidEvalFlowDefinition.STAGE_TENDER, "tender.rubric_awaiting", null, null,
                "RUBRIC_AWAITING_CONFIRM", "info",
                "评分表已生成（" + items.size() + " 项，满分 " + fmt(totalMax) + " 分），等待人工确认",
                payload("items", items.size(), "gates", gates.size(), "source", rubricSource));
    }

    // -------------------------------------------------------------- bid_parse

    private void runBidParse(BidEvalFlow flow, PilotUserPrincipal actor, Map<String, Object> state) {
        String tenant = flow.tenantId();
        String pid = flow.projectId();
        event(flow, BidEvalFlowDefinition.STAGE_BID_PARSE, "bid_parse.outline", null, null,
                "STAGE_STARTED", "info", "开始投标文件解析（按投标人聚合）", null);
        List<String> selected = strList(flow.input().get("subjects"));
        List<Map<String, Object>> bidders = new ArrayList<>();
        List<Map<String, Object>> parseTasks = new ArrayList<>();
        for (Map<String, Object> row : documents.listBidders(tenant, pid)) {
            if (bidders.size() >= props.maxBidders()) {
                break;
            }
            String subject = str(row.get("subject"));
            if (subject == null || subject.isBlank()) {
                continue;
            }
            if (!selected.isEmpty() && !selected.contains(subject)) {
                continue;
            }
            if (num(row.get("parsed"), 0) <= 0 || num(row.get("blocks"), 0) <= 0) {
                continue;
            }
            ensureRunning(flow);
            List<BidDocumentView> subjectDocs = new ArrayList<>();
            for (BidDocumentView doc : documents.listBySubject(tenant, pid, subject, 20)) {
                if (!"PARSED".equalsIgnoreCase(doc.parseStatus())) {
                    continue;
                }
                if (!"bid".equals(doc.kind()) && !"boq".equals(doc.kind())) {
                    continue;
                }
                subjectDocs.add(doc);
                if (subjectDocs.size() >= 4) {
                    break;
                }
            }
            if (subjectDocs.isEmpty()) {
                continue;
            }
            bidders.add(parseBidder(flow, actor, state, parseTasks, subject, subjectDocs));
            Map<String, Object> bidParse = new LinkedHashMap<>();
            bidParse.put("bidders", bidders);
            bidParse.put("tasks", parseTasks);
            state.put("bidParse", bidParse);
            if (!saveProgress(flow, BidEvalFlowDefinition.STAGE_BID_PARSE, "confirmed", state)) {
                throw stateChanged(flow);
            }
        }
        if (bidders.isEmpty()) {
            throw BidEvalFlowException.stepFailed("FLOW_NO_BIDDERS",
                    "项目没有已解析的投标文件（bid/boq 且填写投标人）");
        }
        Map<String, Object> bidParse = new LinkedHashMap<>();
        bidParse.put("bidders", bidders);
        bidParse.put("tasks", parseTasks);
        state.put("bidParse", bidParse);
        if (!saveProgress(flow, BidEvalFlowDefinition.STAGE_SCORING, "confirmed", state)) {
            throw stateChanged(flow);
        }
        event(flow, BidEvalFlowDefinition.STAGE_BID_PARSE, "bid_parse.completed", null, null,
                "STAGE_COMPLETED", "ok", "投标文件解析完成，共 " + bidders.size() + " 家投标人", null);
    }

    private Map<String, Object> parseBidder(BidEvalFlow flow, PilotUserPrincipal actor,
            Map<String, Object> state, List<Map<String, Object>> parseTasks, String subject,
            List<BidDocumentView> docs) {
        String tenant = flow.tenantId();
        String pid = flow.projectId();
        List<Map<String, Object>> flat = new ArrayList<>();
        List<Map<String, Object>> docSummaries = new ArrayList<>();
        for (BidDocumentView doc : docs) {
            List<BidClauseBlock> docBlocks = blocks.listForCategorize(tenant, pid, doc.documentId(), 120);
            int count = 0;
            for (BidClauseBlock block : docBlocks) {
                String text = block.text();
                if (text == null || text.isBlank()) {
                    continue;
                }
                count++;
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("documentId", doc.documentId());
                item.put("seq", block.seq());
                item.put("blockId", doc.documentId() + ":" + block.seq());
                item.put("kind", block.kind());
                item.put("text", text);
                item.put("chapter", nz(block.chapter()));
                item.put("page", block.page());
                flat.add(item);
            }
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("documentId", doc.documentId());
            summary.put("filename", doc.filename());
            summary.put("blockCount", count);
            docSummaries.add(summary);
        }
        List<Map<String, Object>> headings = pickHeadings(flat, 30);
        if (headings.isEmpty()) {
            headings = pickShortBlocks(flat, 12);
        }
        List<Map<String, Object>> outlineDocs = new ArrayList<>();
        for (BidDocumentView doc : docs) {
            List<Map<String, Object>> docBlocks = new ArrayList<>();
            for (Map<String, Object> h : headings) {
                if (!doc.documentId().equals(str(h.get("documentId")))) {
                    continue;
                }
                if (docBlocks.size() >= 12) {
                    break;
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("block_id", h.get("blockId"));
                item.put("text", cut(h.get("text"), 80));
                item.put("kind", h.get("kind"));
                item.put("page", h.get("page"));
                docBlocks.add(item);
            }
            if (docBlocks.isEmpty()) {
                for (Map<String, Object> b : flat) {
                    if (!doc.documentId().equals(str(b.get("documentId")))) {
                        continue;
                    }
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("block_id", b.get("blockId"));
                    item.put("text", cut(b.get("text"), 80));
                    item.put("kind", b.get("kind"));
                    item.put("page", b.get("page"));
                    docBlocks.add(item);
                    if (docBlocks.size() >= 8) {
                        break;
                    }
                }
            }
            if (docBlocks.isEmpty()) {
                continue;
            }
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("document_id", doc.documentId());
            d.put("filename", doc.filename());
            d.put("blocks", docBlocks);
            outlineDocs.add(d);
        }
        Map<String, Object> outlineParams = new LinkedHashMap<>();
        outlineParams.put("subject", subject);
        outlineParams.put("documents", outlineDocs);
        BbmgEmployeeClient.Invocation outlineInv = null;
        List<Map<String, Object>> sections = new ArrayList<>();
        if (stepEnabled(flow, BidEvalFlowDefinition.PROFILE_OUTLINE)) {
            outlineInv = invokeAndRecord(flow, actor, parseTasks,
                    BidEvalFlowDefinition.STAGE_BID_PARSE, "bid_parse.outline",
                    BidEvalFlowDefinition.PROFILE_OUTLINE, outlineParams,
                    "「" + subject + "」标题树解析完成");
        } else {
            skipAndRecord(flow, parseTasks, BidEvalFlowDefinition.STAGE_BID_PARSE, "bid_parse.outline",
                    BidEvalFlowDefinition.PROFILE_OUTLINE, "模板未启用，跳过标题树解析，改用本地标题兜底");
        }
        int secSeq = 0;
        for (Map<String, Object> raw : mapList(outlineInv == null ? null : outlineInv.data().get("sections"))) {
            if (sections.size() >= 40) {
                break;
            }
            String title = firstNonBlank(str(raw.get("title")), str(raw.get("name")), str(raw.get("heading")));
            if (title == null || title.isBlank()) {
                continue;
            }
            secSeq++;
            String sid = firstNonBlank(str(raw.get("section_id")), str(raw.get("sectionId")), str(raw.get("id")));
            if (sid == null || sid.isBlank()) {
                sid = "sec-" + secSeq;
            }
            Map<String, Object> section = new LinkedHashMap<>();
            section.put("sectionId", cut(sid, 40));
            section.put("title", cut(title, 100));
            section.put("level", Math.max(1, num(raw.get("level"), 1)));
            section.put("blockId", firstNonBlank(str(raw.get("block_id")), str(raw.get("blockId"))));
            section.put("documentId", firstNonBlank(str(raw.get("document_id")), str(raw.get("documentId"))));
            section.put("page", raw.get("page"));
            section.put("source", BidEvalFlowDefinition.PROFILE_OUTLINE);
            sections.add(section);
        }
        boolean outlineFallback = sections.isEmpty();
        if (outlineFallback) {
            int idx = 0;
            for (Map<String, Object> h : headings) {
                if (sections.size() >= 30) {
                    break;
                }
                idx++;
                Map<String, Object> section = new LinkedHashMap<>();
                section.put("sectionId", "sec-" + idx);
                section.put("title", cut(h.get("text"), 100));
                section.put("level", 1);
                section.put("blockId", h.get("blockId"));
                section.put("documentId", h.get("documentId"));
                section.put("page", h.get("page"));
                section.put("source", "local-fallback");
                sections.add(section);
            }
            if (sections.isEmpty() && !flat.isEmpty()) {
                Map<String, Object> section = new LinkedHashMap<>();
                section.put("sectionId", "sec-1");
                section.put("title", "全文");
                section.put("level", 1);
                section.put("blockId", flat.get(0).get("blockId"));
                section.put("documentId", flat.get(0).get("documentId"));
                section.put("page", flat.get(0).get("page"));
                section.put("source", "local-fallback");
                sections.add(section);
            }
        }
        Map<String, String> sectionByBlock = new LinkedHashMap<>();
        for (Map<String, Object> s : sections) {
            String bid = str(s.get("blockId"));
            if (bid != null && !bid.isBlank()) {
                sectionByBlock.put(bid, str(s.get("sectionId")));
            }
        }
        String firstSection = sections.isEmpty() ? "sec-1" : str(sections.get(0).get("sectionId"));
        List<Map<String, Object>> samples = new ArrayList<>();
        String currentSection = firstSection;
        for (Map<String, Object> b : flat) {
            String bid = str(b.get("blockId"));
            if (sectionByBlock.containsKey(bid)) {
                currentSection = sectionByBlock.get(bid);
            }
            if (samples.size() >= 12) {
                break;
            }
            String text = nz(str(b.get("text")));
            if (text.length() < 15 || "heading".equals(b.get("kind"))) {
                continue;
            }
            Map<String, Object> sample = new LinkedHashMap<>();
            sample.put("block_id", bid);
            sample.put("section_id", currentSection);
            sample.put("page", b.get("page"));
            sample.put("text", cut(text, 160));
            samples.add(sample);
        }
        if (samples.isEmpty()) {
            for (Map<String, Object> b : flat) {
                if (samples.size() >= 8) {
                    break;
                }
                Map<String, Object> sample = new LinkedHashMap<>();
                sample.put("block_id", b.get("blockId"));
                sample.put("section_id", firstSection);
                sample.put("page", b.get("page"));
                sample.put("text", cut(b.get("text"), 160));
                samples.add(sample);
            }
        }
        List<Map<String, Object>> sectionsParam = new ArrayList<>();
        for (Map<String, Object> s : sections) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("section_id", s.get("sectionId"));
            item.put("title", cut(s.get("title"), 80));
            item.put("level", s.get("level"));
            sectionsParam.add(item);
        }
        Map<String, Object> classifyParams = new LinkedHashMap<>();
        classifyParams.put("subject", subject);
        classifyParams.put("sections", sectionsParam);
        classifyParams.put("samples", samples);
        BbmgEmployeeClient.Invocation classifyInv = null;
        if (stepEnabled(flow, BidEvalFlowDefinition.PROFILE_CLASSIFY)) {
            classifyInv = invokeAndRecord(flow, actor, parseTasks,
                    BidEvalFlowDefinition.STAGE_BID_PARSE, "bid_parse.classify",
                    BidEvalFlowDefinition.PROFILE_CLASSIFY, classifyParams,
                    "「" + subject + "」章节内容判别完成");
        } else {
            skipAndRecord(flow, parseTasks, BidEvalFlowDefinition.STAGE_BID_PARSE, "bid_parse.classify",
                    BidEvalFlowDefinition.PROFILE_CLASSIFY, "模板未启用，跳过章节内容判别，改用本地关键词兜底");
        }
        List<Map<String, Object>> classify = new ArrayList<>();
        for (Map<String, Object> raw : mapList(classifyInv == null ? null : classifyInv.data().get("results"))) {
            String sid = firstNonBlank(str(raw.get("section_id")), str(raw.get("sectionId")), str(raw.get("id")));
            if (sid == null || sid.isBlank()) {
                continue;
            }
            String kind = normalizeDocKind(firstNonBlank(str(raw.get("kind")), str(raw.get("label")),
                    str(raw.get("category"))));
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("sectionId", cut(sid, 40));
            item.put("kind", kind);
            item.put("confidence", round2(dbl(raw.get("confidence"), 0.7)));
            item.put("reason", cut(raw.get("reason"), 160));
            item.put("source", BidEvalFlowDefinition.PROFILE_CLASSIFY);
            classify.add(item);
            if (classify.size() >= 40) {
                break;
            }
        }
        boolean classifyFallback = classify.isEmpty();
        if (classifyFallback) {
            for (Map<String, Object> s : sections) {
                String kind = guessDocKind(str(s.get("title")));
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("sectionId", s.get("sectionId"));
                item.put("kind", kind);
                item.put("confidence", 0.4);
                item.put("reason", "按章节标题关键词本地兜底");
                item.put("source", "local-fallback");
                classify.add(item);
            }
        }
        Set<String> kinds = new LinkedHashSet<>();
        for (Map<String, Object> c : classify) {
            kinds.add(str(c.get("kind")));
        }
        String bidderKind;
        if ((kinds.contains("技术标") && kinds.contains("商务标")) || kinds.contains("合订")) {
            bidderKind = "商务+技术合订";
        } else if (kinds.contains("技术标")) {
            bidderKind = "技术标";
        } else if (kinds.contains("商务标")) {
            bidderKind = "商务标";
        } else {
            bidderKind = "合订";
        }
        Map<String, Object> bidder = new LinkedHashMap<>();
        bidder.put("subject", subject);
        bidder.put("kind", bidderKind);
        bidder.put("documents", docSummaries);
        bidder.put("sections", sections);
        bidder.put("classify", classify);
        bidder.put("outlineTaskId", outlineInv == null ? null : outlineInv.taskId());
        bidder.put("outlineGatewayProjectId", outlineInv == null ? null : outlineInv.gatewayProjectId());
        bidder.put("outlineElapsedMs", outlineInv == null ? 0L : outlineInv.elapsedMs());
        bidder.put("outlineFallback", outlineFallback);
        bidder.put("classifyTaskId", classifyInv == null ? null : classifyInv.taskId());
        bidder.put("classifyGatewayProjectId", classifyInv == null ? null : classifyInv.gatewayProjectId());
        bidder.put("classifyElapsedMs", classifyInv == null ? 0L : classifyInv.elapsedMs());
        bidder.put("classifyFallback", classifyFallback);
        event(flow, BidEvalFlowDefinition.STAGE_BID_PARSE, "bid_parse.bidder", null, null,
                "BIDDER_PARSED", "ok",
                "已解析投标人「" + subject + "」：" + sections.size() + " 个章节，类型 "
                        + bidderKind + (outlineFallback || classifyFallback ? "（含本地兜底）" : ""),
                payload("subject", subject, "sections", sections.size(), "kind", bidderKind));
        return bidder;
    }

    // ---------------------------------------------------------------- scoring

    private void runScoring(BidEvalFlow flow, PilotUserPrincipal actor, Map<String, Object> state) {
        if (!stepEnabled(flow, BidEvalFlowDefinition.PROFILE_SCORE_ITEM)) {
            throw BidEvalFlowException.stepFailed("FLOW_REQUIRED_STEP_DISABLED",
                    "核心数字员工不可停用：" + profileLabel(BidEvalFlowDefinition.PROFILE_SCORE_ITEM));
        }
        String tenant = flow.tenantId();
        String pid = flow.projectId();
        event(flow, BidEvalFlowDefinition.STAGE_SCORING, "scoring.gate", null, null,
                "STAGE_STARTED", "info", "开始门槛核查与逐项评分", null);
        Map<String, Object> tender = map(state.get("tender"));
        Map<String, Object> rubric = map(tender.get("rubric"));
        List<Map<String, Object>> rubricItems = mapList(rubric.get("items"));
        List<Map<String, Object>> gates = mapList(rubric.get("gateClauses"));
        List<Map<String, Object>> requirements = mapList(tender.get("requirements"));
        List<Map<String, Object>> bidders = mapList(map(state.get("bidParse")).get("bidders"));
        List<Map<String, Object>> results = new ArrayList<>();
        Map<String, Object> scoringState = new LinkedHashMap<>();
        scoringState.put("rubricItemCount", rubricItems.size());
        scoringState.put("gateClauseCount", gates.size());

        for (Map<String, Object> bidder : bidders) {
            ensureRunning(flow);
            String subject = nz(str(bidder.get("subject")));
            List<String> docIds = new ArrayList<>();
            for (Map<String, Object> doc : mapList(bidder.get("documents"))) {
                String docId = str(doc.get("documentId"));
                if (docId != null && !docId.isBlank()) {
                    docIds.add(docId);
                }
            }
            List<BidEvidenceBlock> pool = blocks.listForResponse(tenant, pid, docIds, 600);
            List<Map<String, Object>> poolMaps = new ArrayList<>();
            for (BidEvidenceBlock b : pool) {
                String text = b.text();
                if (text == null || text.isBlank()) {
                    continue;
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("block_id", b.documentId() + ":" + b.seq());
                item.put("document_id", b.documentId());
                item.put("seq", b.seq());
                item.put("kind", b.kind());
                item.put("text", text);
                item.put("chapter", nz(b.chapter()));
                item.put("section", nz(b.section()));
                item.put("page", b.page());
                poolMaps.add(item);
            }
            List<Map<String, Object>> tasks = new ArrayList<>();
            event(flow, BidEvalFlowDefinition.STAGE_SCORING, "scoring.bidder", null, null,
                    "BIDDER_SCORING", "info",
                    "开始评分投标人「" + subject + "」（评分项 " + rubricItems.size() + " 条、门槛 "
                            + gates.size() + " 条）",
                    payload("subject", subject, "items", rubricItems.size(), "gates", gates.size()));

            List<Map<String, Object>> gateParams = new ArrayList<>();
            List<Map<String, Object>> gateEvidence = new ArrayList<>();
            for (Map<String, Object> gate : gates) {
                String clauseId = str(gate.get("clauseId"));
                String text = nz(str(gate.get("text")));
                Map<String, Object> clause = new LinkedHashMap<>();
                clause.put("clause_id", clauseId);
                clause.put("text", cut(text, 240));
                clause.put("category", str(gate.get("category")));
                gateParams.add(clause);
                for (Map<String, Object> ev : selectEvidence(text, poolMaps, 2)) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("clause_id", clauseId);
                    row.put("block_id", ev.get("block_id"));
                    row.put("page", ev.get("page"));
                    row.put("text", cut(ev.get("text"), 180));
                    row.put("file_id", ev.get("document_id"));
                    row.put("has_seal", hasSeal(nz(str(ev.get("text")))));
                    gateEvidence.add(row);
                }
            }
            Map<String, Map<String, Object>> gateById = new LinkedHashMap<>();
            boolean gateDisabled = !stepEnabled(flow, BidEvalFlowDefinition.PROFILE_GATE_CHECK);
            if (!gateParams.isEmpty()) {
                if (gateDisabled) {
                    skipAndRecord(flow, tasks, BidEvalFlowDefinition.STAGE_SCORING, "scoring.gate_check",
                            BidEvalFlowDefinition.PROFILE_GATE_CHECK,
                            "模板未启用，门槛条款标记为待确认并进入人工复核");
                } else {
                    Map<String, Object> gateCheckParams = new LinkedHashMap<>();
                    gateCheckParams.put("subject", subject);
                    gateCheckParams.put("clauses", gateParams);
                    gateCheckParams.put("evidence", gateEvidence);
                    gateCheckParams.put("mode", "gate");
                    BbmgEmployeeClient.Invocation gateInv = invokeAndRecord(flow, actor, tasks,
                            BidEvalFlowDefinition.STAGE_SCORING, "scoring.gate_check",
                            BidEvalFlowDefinition.PROFILE_GATE_CHECK, gateCheckParams,
                            "「" + subject + "」门槛条款核查完成");
                    for (Map<String, Object> raw : mapList(gateInv.data().get("results"))) {
                        String cid = firstNonBlank(str(raw.get("clause_id")), str(raw.get("clauseId")));
                        if (cid != null && !cid.isBlank()) {
                            gateById.put(cid, raw);
                        }
                    }
                }
            }
            List<Map<String, Object>> gateResults = new ArrayList<>();
            for (Map<String, Object> gate : gates) {
                String clauseId = str(gate.get("clauseId"));
                Map<String, Object> raw = gateById.get(clauseId);
                gateResults.add(gateDisabled && raw == null
                        ? disabledGateResult(gate) : normalizeGateResult(raw, gate));
            }
            String gateStatus;
            if (gateResults.isEmpty()) {
                gateStatus = "skipped";
            } else {
                gateStatus = "pass";
                for (Map<String, Object> gr : gateResults) {
                    String verdict = str(gr.get("verdict"));
                    if ("fail".equals(verdict)) {
                        gateStatus = "fail";
                        break;
                    }
                    if (!"pass".equals(verdict)) {
                        gateStatus = "uncertain";
                    }
                }
            }

            List<Map<String, Object>> itemResults = new ArrayList<>();
            Map<String, Integer> verdictCounts = new LinkedHashMap<>();
            for (String key : List.of("met", "partial", "not_met", "not_found", "uncertain")) {
                verdictCounts.put(key, 0);
            }
            for (Map<String, Object> item : rubricItems) {
                ensureRunning(flow);
                String itemId = nz(str(item.get("itemId")));
                String name = nz(str(item.get("name")));
                String criteria = nz(str(item.get("criteria")));
                String kind = firstNonBlank(str(item.get("kind")), "scoring");
                double maxScore = dbl(item.get("maxScore"), 10.0);
                if (maxScore <= 0) {
                    maxScore = 10.0;
                }
                double minScore = dbl(item.get("minScore"), 0.0);
                List<Map<String, Object>> matched = selectEvidence(name + " " + criteria, poolMaps, 5);
                List<Map<String, Object>> evParam = new ArrayList<>();
                List<Map<String, Object>> evRefs = new ArrayList<>();
                for (Map<String, Object> eb : matched) {
                    Map<String, Object> ev = new LinkedHashMap<>();
                    ev.put("block_id", eb.get("block_id"));
                    ev.put("page", eb.get("page"));
                    ev.put("text", cut(eb.get("text"), 220));
                    ev.put("score", eb.get("score"));
                    ev.put("document_id", eb.get("document_id"));
                    ev.put("chapter", cut(eb.get("chapter"), 60));
                    evParam.add(ev);
                    if (evRefs.size() < 3) {
                        Map<String, Object> ref = new LinkedHashMap<>();
                        ref.put("blockId", eb.get("block_id"));
                        ref.put("page", eb.get("page"));
                        ref.put("score", eb.get("score"));
                        evRefs.add(ref);
                    }
                }
                List<Map<String, Object>> pointParam = new ArrayList<>();
                for (int i = 0; i < Math.min(8, requirements.size()); i++) {
                    pointParam.add(requirements.get(i));
                }
                Map<String, Object> itemParam = new LinkedHashMap<>();
                itemParam.put("item_id", itemId);
                itemParam.put("name", cut(name, 120));
                itemParam.put("criteria", cut(criteria, 300));
                itemParam.put("kind", kind);
                itemParam.put("max_score", round1(maxScore));
                itemParam.put("min_score", round1(minScore));
                Map<String, Object> scoreParams = new LinkedHashMap<>();
                scoreParams.put("item", itemParam);
                scoreParams.put("points", pointParam);
                scoreParams.put("evidence", evParam);
                scoreParams.put("mode", kind);
                scoreParams.put("chapter_context", chapterContext(poolMaps, 3, 120));
                BbmgEmployeeClient.Invocation inv = invokeAndRecord(flow, actor, tasks,
                        BidEvalFlowDefinition.STAGE_SCORING, "scoring.item." + itemId,
                        BidEvalFlowDefinition.PROFILE_SCORE_ITEM, scoreParams,
                        "「" + subject + "」" + cut(name, 40) + " 判分完成");
                Map<String, Object> data = inv.data();
                String verdict = normalizeItemVerdict(firstNonBlank(str(data.get("verdict")), str(data.get("status"))));
                Double suggested = parseNum(firstPresent(data, "suggested_score", "suggestedScore", "score"));
                if (suggested == null) {
                    suggested = switch (verdict) {
                        case "met" -> maxScore;
                        case "partial" -> maxScore * 0.5;
                        default -> 0.0;
                    };
                }
                double clampedScore = round1(Math.max(0, Math.min(maxScore, suggested)));
                String reason = nz(firstNonBlank(str(data.get("reason")), str(data.get("explanation"))));
                List<String> missing = strList(firstPresent(data, "missing", "missing_items"));
                List<String> evidenceBlockIds = strList(firstPresent(data,
                        "evidence_block_ids", "evidenceBlockIds"));
                List<String> quotes = new ArrayList<>();
                for (String quote : strList(data.get("quotes"))) {
                    quotes.add(cut(quote, 160));
                }
                double confidence = dbl(data.get("confidence"), 0.5);
                boolean needsReview = bool(firstPresent(data, "needs_review", "needsReview"),
                        !"met".equals(verdict) || confidence < 0.7);
                Map<String, Object> itemResult = new LinkedHashMap<>();
                itemResult.put("itemId", itemId);
                itemResult.put("name", cut(name, 120));
                itemResult.put("criteria", cut(criteria, 300));
                itemResult.put("kind", kind);
                itemResult.put("maxScore", round1(maxScore));
                itemResult.put("minScore", round1(minScore));
                itemResult.put("verdict", verdict);
                itemResult.put("verdictLabel", itemVerdictLabel(verdict));
                itemResult.put("suggestedScore", clampedScore);
                itemResult.put("reason", cut(reason, 500));
                itemResult.put("missing", missing);
                itemResult.put("evidenceBlockIds", evidenceBlockIds);
                itemResult.put("quotes", quotes);
                itemResult.put("confidence", round2(confidence));
                itemResult.put("needsReview", needsReview);
                itemResult.put("evidence", evRefs);
                itemResult.put("taskId", inv.taskId());
                itemResult.put("gatewayProjectId", inv.gatewayProjectId());
                itemResult.put("elapsedMs", inv.elapsedMs());
                itemResults.add(itemResult);
                verdictCounts.merge(verdict, 1, Integer::sum);
            }

            Map<String, Map<String, Object>> blockById = new LinkedHashMap<>();
            for (Map<String, Object> b : poolMaps) {
                blockById.put(str(b.get("block_id")), b);
            }
            List<Map<String, Object>> quotesParam = new ArrayList<>();
            for (Map<String, Object> ir : itemResults) {
                List<String> qs = strList(ir.get("quotes"));
                List<String> bids = strList(ir.get("evidenceBlockIds"));
                for (int i = 0; i < Math.min(2, qs.size()); i++) {
                    if (quotesParam.size() >= 12) {
                        break;
                    }
                    Map<String, Object> q = new LinkedHashMap<>();
                    q.put("item_id", ir.get("itemId"));
                    q.put("quote", cut(qs.get(i), 160));
                    if (!bids.isEmpty()) {
                        q.put("block_id", bids.get(Math.min(i, bids.size() - 1)));
                    }
                    quotesParam.add(q);
                }
            }
            if (quotesParam.isEmpty()) {
                for (Map<String, Object> ir : itemResults) {
                    if (quotesParam.size() >= 12) {
                        break;
                    }
                    List<Map<String, Object>> refs = mapList(ir.get("evidence"));
                    if (refs.isEmpty()) {
                        continue;
                    }
                    String blockId = str(refs.get(0).get("blockId"));
                    Map<String, Object> block = blockById.get(blockId);
                    Map<String, Object> q = new LinkedHashMap<>();
                    q.put("item_id", ir.get("itemId"));
                    q.put("block_id", blockId);
                    q.put("quote", block == null ? "" : cut(block.get("text"), 160));
                    quotesParam.add(q);
                }
            }
            List<Map<String, Object>> verifyEvidence = new ArrayList<>();
            Set<String> usedBlocks = new LinkedHashSet<>();
            for (Map<String, Object> q : quotesParam) {
                String blockId = str(q.get("block_id"));
                if (blockId != null) {
                    usedBlocks.add(blockId);
                }
            }
            for (Map<String, Object> ir : itemResults) {
                for (Map<String, Object> ref : mapList(ir.get("evidence"))) {
                    String blockId = str(ref.get("blockId"));
                    if (blockId != null && usedBlocks.size() < 8) {
                        usedBlocks.add(blockId);
                    }
                }
            }
            for (String blockId : usedBlocks) {
                if (verifyEvidence.size() >= 8) {
                    break;
                }
                Map<String, Object> block = blockById.get(blockId);
                if (block == null) {
                    continue;
                }
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("block_id", blockId);
                row.put("document_id", block.get("document_id"));
                row.put("page", block.get("page"));
                row.put("text", cut(block.get("text"), 180));
                verifyEvidence.add(row);
            }
            Map<String, Object> verifyParams = new LinkedHashMap<>();
            verifyParams.put("subject", subject);
            verifyParams.put("quotes", quotesParam);
            verifyParams.put("evidence", verifyEvidence);
            Map<String, Object> verification = new LinkedHashMap<>();
            if (stepEnabled(flow, BidEvalFlowDefinition.PROFILE_EVIDENCE_VERIFY)) {
                BbmgEmployeeClient.Invocation verifyInv = invokeAndRecord(flow, actor, tasks,
                        BidEvalFlowDefinition.STAGE_SCORING, "scoring.evidence_verify",
                        BidEvalFlowDefinition.PROFILE_EVIDENCE_VERIFY, verifyParams,
                        "「" + subject + "」证据引文与印章核验完成");
                String verifyVerdict = normalizeVerifyVerdict(firstNonBlank(
                        str(verifyInv.data().get("verdict")), str(verifyInv.data().get("status"))));
                verification.put("verdict", verifyVerdict);
                verification.put("verdictLabel", verifyVerdictLabel(verifyVerdict));
                verification.put("reason", cut(verifyInv.data().get("reason"), 300));
                verification.put("verifiedCount", quotesParam.size());
                verification.put("taskId", verifyInv.taskId());
                verification.put("gatewayProjectId", verifyInv.gatewayProjectId());
                verification.put("elapsedMs", verifyInv.elapsedMs());
            } else {
                skipAndRecord(flow, tasks, BidEvalFlowDefinition.STAGE_SCORING, "scoring.evidence_verify",
                        BidEvalFlowDefinition.PROFILE_EVIDENCE_VERIFY,
                        "模板未启用，跳过证据引文与印章核验");
                verification.put("verdict", "skipped");
                verification.put("verdictLabel", verifyVerdictLabel("skipped"));
                verification.put("reason", "模板未启用证据引文与印章核验数字员工，建议人工复核引文");
                verification.put("verifiedCount", 0);
                verification.put("taskId", null);
                verification.put("gatewayProjectId", null);
                verification.put("elapsedMs", 0L);
            }
            verification.put("skipped", !stepEnabled(flow, BidEvalFlowDefinition.PROFILE_EVIDENCE_VERIFY));

            double aiScore = 0;
            double maxScoreSum = 0;
            int needsReviewCount = 0;
            for (Map<String, Object> ir : itemResults) {
                aiScore += dbl(ir.get("suggestedScore"), 0);
                maxScoreSum += dbl(ir.get("maxScore"), 0);
                if (Boolean.TRUE.equals(ir.get("needsReview"))) {
                    needsReviewCount++;
                }
            }
            Map<String, Object> bidderResult = new LinkedHashMap<>();
            bidderResult.put("subject", subject);
            bidderResult.put("kind", str(bidder.get("kind")));
            bidderResult.put("gateStatus", gateStatus);
            bidderResult.put("gateStatusLabel", gateStatusLabel(gateStatus));
            bidderResult.put("gateResults", gateResults);
            bidderResult.put("items", itemResults);
            bidderResult.put("verification", verification);
            bidderResult.put("aiScore", round1(aiScore));
            bidderResult.put("maxScore", round1(maxScoreSum));
            bidderResult.put("needsReviewCount", needsReviewCount);
            bidderResult.put("itemCount", itemResults.size());
            bidderResult.put("verdictCounts", verdictCounts);
            bidderResult.put("tasks", tasks);
            results.add(bidderResult);

            scoringState.put("bidders", new ArrayList<>(results));
            state.put("scoring", scoringState);
            if (!saveProgress(flow, BidEvalFlowDefinition.STAGE_SCORING, "confirmed", state)) {
                throw stateChanged(flow);
            }
            event(flow, BidEvalFlowDefinition.STAGE_SCORING, "scoring.bidder_done", null, null,
                    "BIDDER_SCORED", "ok",
                    "「" + subject + "」评分完成：AI 建议 " + fmt(aiScore) + "/" + fmt(maxScoreSum)
                            + " 分，门槛 " + gateStatusLabel(gateStatus) + "，待复核 " + needsReviewCount + " 项",
                    payload("subject", subject, "aiScore", round1(aiScore), "maxScore", round1(maxScoreSum),
                            "gateStatus", gateStatus, "needsReview", needsReviewCount));
        }
        List<Map<String, Object>> ranked = new ArrayList<>(results);
        ranked.sort((a, b) -> Double.compare(dbl(b.get("aiScore"), 0), dbl(a.get("aiScore"), 0)));
        for (int i = 0; i < ranked.size(); i++) {
            ranked.get(i).put("rank", i + 1);
        }
        scoringState.put("bidders", ranked);
        state.put("scoring", scoringState);
        if (!saveProgress(flow, BidEvalFlowDefinition.STAGE_REPORT, "confirmed", state)) {
            throw stateChanged(flow);
        }
        event(flow, BidEvalFlowDefinition.STAGE_SCORING, "scoring.completed", null, null,
                "STAGE_COMPLETED", "ok", "逐项评分完成，共 " + ranked.size() + " 家投标人", null);
    }

    // ----------------------------------------------------------------- report

    private void runReport(BidEvalFlow flow, Map<String, Object> state) {
        String tenant = flow.tenantId();
        String pid = flow.projectId();
        event(flow, BidEvalFlowDefinition.STAGE_REPORT, "report.finalize", null, null,
                "STAGE_STARTED", "info", "开始汇总评标报告", null);
        Map<String, Object> tender = map(state.get("tender"));
        Map<String, Object> rubric = map(tender.get("rubric"));
        List<Map<String, Object>> items = mapList(rubric.get("items"));
        List<Map<String, Object>> gates = mapList(rubric.get("gateClauses"));
        List<Map<String, Object>> bidders = mapList(map(state.get("scoring")).get("bidders"));
        String projectName = projects.findName(tenant, pid)
                .orElse(nz(str(flow.input().get("projectName"))));

        List<Map<String, Object>> ranking = new ArrayList<>();
        for (int i = 0; i < bidders.size(); i++) {
            Map<String, Object> b = bidders.get(i);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("rank", i + 1);
            row.put("subject", b.get("subject"));
            row.put("kind", b.get("kind"));
            row.put("gateStatus", b.get("gateStatus"));
            row.put("gateStatusLabel", gateStatusLabel(str(b.get("gateStatus"))));
            row.put("aiScore", dbl(b.get("aiScore"), 0));
            row.put("maxScore", dbl(b.get("maxScore"), 0));
            row.put("needsReviewCount", num(b.get("needsReviewCount"), 0));
            row.put("itemCount", num(b.get("itemCount"), 0));
            row.put("verdictCounts", b.get("verdictCounts"));
            ranking.add(row);
        }
        List<Map<String, Object>> matrix = new ArrayList<>();
        List<Map<String, Object>> pendingReview = new ArrayList<>();
        for (Map<String, Object> item : items) {
            String itemId = str(item.get("itemId"));
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("itemId", itemId);
            row.put("name", item.get("name"));
            row.put("kind", item.get("kind"));
            row.put("maxScore", dbl(item.get("maxScore"), 0));
            Map<String, Object> results = new LinkedHashMap<>();
            for (Map<String, Object> b : bidders) {
                String subject = nz(str(b.get("subject")));
                for (Map<String, Object> ir : mapList(b.get("items"))) {
                    if (!itemId.equals(str(ir.get("itemId")))) {
                        continue;
                    }
                    Map<String, Object> cell = new LinkedHashMap<>();
                    cell.put("verdict", ir.get("verdict"));
                    cell.put("verdictLabel", ir.get("verdictLabel"));
                    cell.put("suggestedScore", ir.get("suggestedScore"));
                    cell.put("reason", cut(ir.get("reason"), 200));
                    cell.put("evidenceBlockIds", ir.get("evidenceBlockIds"));
                    cell.put("needsReview", ir.get("needsReview"));
                    results.put(subject, cell);
                    if (Boolean.TRUE.equals(ir.get("needsReview"))) {
                        Map<String, Object> pending = new LinkedHashMap<>();
                        pending.put("subject", subject);
                        pending.put("type", "item");
                        pending.put("itemId", itemId);
                        pending.put("name", ir.get("name"));
                        pending.put("verdict", ir.get("verdict"));
                        pending.put("verdictLabel", ir.get("verdictLabel"));
                        pending.put("reason", cut(ir.get("reason"), 160));
                        pendingReview.add(pending);
                    }
                }
            }
            row.put("results", results);
            matrix.add(row);
        }
        List<Map<String, Object>> gateMatrix = new ArrayList<>();
        for (Map<String, Object> gate : gates) {
            String clauseId = str(gate.get("clauseId"));
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("clauseId", clauseId);
            row.put("text", gate.get("text"));
            row.put("category", gate.get("category"));
            Map<String, Object> results = new LinkedHashMap<>();
            for (Map<String, Object> b : bidders) {
                String subject = nz(str(b.get("subject")));
                for (Map<String, Object> gr : mapList(b.get("gateResults"))) {
                    if (!clauseId.equals(str(gr.get("clauseId")))) {
                        continue;
                    }
                    Map<String, Object> cell = new LinkedHashMap<>();
                    cell.put("verdict", gr.get("verdict"));
                    cell.put("verdictLabel", gr.get("verdictLabel"));
                    cell.put("reason", cut(gr.get("reason"), 200));
                    cell.put("evidenceBlockIds", gr.get("evidenceBlockIds"));
                    cell.put("needsReview", gr.get("needsReview"));
                    results.put(subject, cell);
                    if (Boolean.TRUE.equals(gr.get("needsReview"))) {
                        Map<String, Object> pending = new LinkedHashMap<>();
                        pending.put("subject", subject);
                        pending.put("type", "gate");
                        pending.put("itemId", clauseId);
                        pending.put("name", "门槛：" + cut(gate.get("text"), 60));
                        pending.put("verdict", gr.get("verdict"));
                        pending.put("verdictLabel", gr.get("verdictLabel"));
                        pending.put("reason", cut(gr.get("reason"), 160));
                        pendingReview.add(pending);
                    }
                }
            }
            row.put("results", results);
            gateMatrix.add(row);
        }
        Map<String, Object> rubricReport = new LinkedHashMap<>();
        rubricReport.put("items", items);
        rubricReport.put("gateClauses", gates);
        rubricReport.put("totalMaxScore", dbl(rubric.get("totalMaxScore"), 100));
        rubricReport.put("source", rubric.get("source"));
        rubricReport.put("confirmed", true);
        rubricReport.put("confirmedBy", rubric.get("confirmedBy"));
        rubricReport.put("confirmedByName", rubric.get("confirmedByName"));
        rubricReport.put("confirmedAt", rubric.get("confirmedAt"));
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("generatedAt", Instant.now().toString());
        report.put("projectId", pid);
        report.put("projectName", projectName);
        report.put("flowId", flow.flowId());
        report.put("flowName", flow.name());
        report.put("rubric", rubricReport);
        report.put("bidders", ranking);
        report.put("matrix", matrix);
        report.put("gateMatrix", gateMatrix);
        report.put("pendingReview", pendingReview);
        String method = "BBMG 九个数字员工五阶段编排（bbmg-dsh-workflow/v1）";
        Map<String, Object> templateSnap = map(flow.input().get("template"));
        String templateName = str(templateSnap.get("name"));
        if (templateName != null && !templateName.isBlank()) {
            method += " · 模板：" + templateName;
        }
        report.put("method", method);
        report.put("disclaimer", "AI 评分建议仅作评标辅助，须由评标委员会人工复核确认；系统不替代法定评标程序。");
        state.put("report", report);
        state.put("stage", BidEvalFlowDefinition.STAGE_REPORT);
        boolean changed = store.transition(tenant, flow.flowId(), BidEvalFlow.RUNNING,
                BidEvalFlow.COMPLETED, BidEvalFlowDefinition.STAGE_REPORT, "confirmed", state,
                null, null, true);
        if (!changed) {
            throw stateChanged(flow);
        }
        event(flow, BidEvalFlowDefinition.STAGE_REPORT, "report.finalize", null, null,
                "FLOW_COMPLETED", "ok",
                "评标报告已生成，共 " + bidders.size() + " 家投标人、待复核 " + pendingReview.size() + " 项",
                payload("bidders", bidders.size(), "pendingReview", pendingReview.size()));
        try {
            persistence.recordAudit(tenant, "flow-engine", "AGENT", "BID_EVAL_FLOW_COMPLETED",
                    flow.flowId(), payload("projectId", pid, "bidders", bidders.size(),
                            "pendingReview", pendingReview.size()));
        } catch (RuntimeException e) {
            log.warn("记录评标流程完成审计失败：{}", e.getMessage());
        }
    }

    // ---------------------------------------------------------------- helpers

    private BbmgEmployeeClient.Invocation invokeAndRecord(BidEvalFlow flow, PilotUserPrincipal actor,
            List<Map<String, Object>> taskRecords, String stage, String step, String profile,
            Map<String, Object> params, String message) {
        try {
            BbmgEmployeeClient.Invocation inv = invokeEmployee(flow, actor, profile, params);
            Map<String, Object> record = new LinkedHashMap<>();
            record.put("profile", profile);
            record.put("label", BidEvalFlowDefinition.profileLabel(profile));
            record.put("taskId", inv.taskId());
            record.put("gatewayProjectId", inv.gatewayProjectId());
            record.put("elapsedMs", inv.elapsedMs());
            record.put("status", inv.state());
            taskRecords.add(record);
            event(flow, stage, step, profile, inv.taskId(), "STEP_COMPLETED", "ok",
                    profileLabel(profile) + "：" + message,
                    payload("taskId", inv.taskId(), "gatewayProjectId", inv.gatewayProjectId(),
                            "elapsedMs", inv.elapsedMs()));
            return inv;
        } catch (BidEvalFlowException e) {
            event(flow, stage, step, profile, null, "STEP_FAILED", "failed",
                    profileLabel(profile) + " 失败：" + nz(e.getMessage()), payload("code", e.code()));
            throw e;
        }
    }

    /** 按流程创建时的模板快照执行数字员工；超时沿用全局默认时仍走 5 参调用以兼容既有桩。 */
    private BbmgEmployeeClient.Invocation invokeEmployee(BidEvalFlow flow, PilotUserPrincipal actor,
            String profile, Map<String, Object> params) {
        int timeout = stepTimeoutSeconds(flow, profile);
        if (timeout == props.stepTimeoutSeconds()) {
            return employees.invoke(actor, flow.flowId(), flow.projectId(), profile, params);
        }
        return employees.invoke(actor, flow.flowId(), flow.projectId(), profile, params, timeout);
    }

    private boolean stepEnabled(BidEvalFlow flow, String profile) {
        Map<String, Object> template = map(flow.input().get("template"));
        if (template.isEmpty()) {
            return true;
        }
        Map<String, Object> steps = map(template.get("steps"));
        if (steps.isEmpty() || !steps.containsKey(profile)) {
            return true;
        }
        Map<String, Object> sc = map(steps.get(profile));
        if (sc.isEmpty()) {
            return true;
        }
        return bool(sc.get("enabled"), true);
    }

    private int stepTimeoutSeconds(BidEvalFlow flow, String profile) {
        int fallback = props.stepTimeoutSeconds();
        Map<String, Object> template = map(flow.input().get("template"));
        if (template.isEmpty()) {
            return fallback;
        }
        Map<String, Object> steps = map(template.get("steps"));
        Map<String, Object> sc = map(steps.get(profile));
        int timeout = num(sc.get("timeoutSeconds"), fallback);
        return timeout > 0 ? timeout : fallback;
    }

    private int templateMaxItems(BidEvalFlow flow) {
        int fallback = props.maxRubricItems();
        Map<String, Object> template = map(flow.input().get("template"));
        if (template.isEmpty()) {
            return fallback;
        }
        int max = num(template.get("maxItems"), fallback);
        return max > 0 ? Math.min(max, 30) : fallback;
    }

    private void skipAndRecord(BidEvalFlow flow, List<Map<String, Object>> taskRecords, String stage,
            String step, String profile, String message) {
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("profile", profile);
        record.put("label", BidEvalFlowDefinition.profileLabel(profile));
        record.put("taskId", null);
        record.put("gatewayProjectId", null);
        record.put("elapsedMs", 0L);
        record.put("status", "skipped");
        if (taskRecords != null) {
            taskRecords.add(record);
        }
        event(flow, stage, step, profile, null, "STEP_SKIPPED", "info",
                BidEvalFlowDefinition.profileLabel(profile) + "：" + message,
                payload("fallback", BidEvalFlowDefinition.profileFallback(profile)));
    }

    private boolean saveProgress(BidEvalFlow flow, String stage, String rubricStatus, Map<String, Object> state) {
        state.put("stage", stage);
        state.put("contract", BidEvalFlowDefinition.CONTRACT);
        state.put("updatedAt", Instant.now().toString());
        return store.transition(flow.tenantId(), flow.flowId(), BidEvalFlow.RUNNING, BidEvalFlow.RUNNING,
                stage, rubricStatus, state, null, null, false);
    }

    private void ensureRunning(BidEvalFlow flow) {
        if (BidEvalFlow.CANCELLED.equals(store.status(flow.tenantId(), flow.flowId()))) {
            throw BidEvalFlowException.cancelled("评标流程已取消");
        }
    }

    private BidEvalFlowException stateChanged(BidEvalFlow flow) {
        return BidEvalFlow.CANCELLED.equals(store.status(flow.tenantId(), flow.flowId()))
                ? BidEvalFlowException.cancelled("评标流程已取消")
                : BidEvalFlowException.stepFailed("FLOW_STATE_CONFLICT", "评标流程状态已被其他操作改变");
    }

    private void event(BidEvalFlow flow, String stage, String step, String profile, String taskId,
            String type, String status, String message, Map<String, Object> payload) {
        store.addEvent(flow.tenantId(), flow.flowId(), stage, step, profile, taskId, type, status,
                message, payload);
    }

    private List<Map<String, Object>> normalizeRubricItems(Object raw, String source) {
        List<Map<String, Object>> items = new ArrayList<>();
        if (!(raw instanceof List<?> list)) {
            return items;
        }
        int idx = 0;
        for (Object entry : list) {
            if (items.size() >= 30) {
                break;
            }
            Map<String, Object> m;
            if (entry instanceof Map<?, ?> mm) {
                m = cast(mm);
            } else if (entry instanceof String s && !s.isBlank()) {
                m = new LinkedHashMap<>();
                m.put("name", s);
            } else {
                continue;
            }
            String name = firstNonBlank(str(m.get("name")), str(m.get("title")),
                    str(m.get("item")), str(m.get("factor")));
            String criteria = firstNonBlank(str(m.get("criteria")), str(m.get("description")),
                    str(m.get("standard")), name);
            if ((name == null || name.isBlank()) && (criteria == null || criteria.isBlank())) {
                continue;
            }
            if (name == null || name.isBlank()) {
                name = cut(criteria, 60);
            }
            if (criteria == null || criteria.isBlank()) {
                criteria = name;
            }
            idx++;
            String itemId = firstNonBlank(str(m.get("item_id")), str(m.get("itemId")), str(m.get("id")));
            if (itemId == null || itemId.isBlank()) {
                itemId = String.format("R%02d", idx);
            }
            Double maxScore = parseNum(firstPresent(m, "max_score", "maxScore", "score", "max",
                    "points", "weight"));
            if (maxScore == null || maxScore <= 0) {
                Double fromText = regexScore(criteria + " " + name);
                maxScore = fromText == null || fromText <= 0 ? 10.0 : fromText;
            }
            if (maxScore > 1000) {
                maxScore = 1000.0;
            }
            Double minScore = parseNum(firstPresent(m, "min_score", "minScore"));
            if (minScore == null || minScore < 0 || minScore > maxScore) {
                minScore = 0.0;
            }
            String kind = firstNonBlank(str(m.get("kind")), str(m.get("type")), "scoring");
            if (kind == null || kind.isBlank()) {
                kind = "scoring";
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("itemId", cut(itemId, 40));
            item.put("name", cut(name, 200));
            item.put("criteria", cut(criteria, 1000));
            item.put("kind", cut(kind, 32));
            item.put("maxScore", round1(maxScore));
            item.put("minScore", round1(minScore));
            item.put("clauseId", firstNonBlank(str(m.get("clause_id")), str(m.get("clauseId"))));
            item.put("source", source);
            items.add(item);
        }
        return items;
    }

    private List<Map<String, Object>> normalizeGateClauses(Object raw, String source) {
        List<Map<String, Object>> gates = new ArrayList<>();
        if (!(raw instanceof List<?> list)) {
            return gates;
        }
        int idx = 0;
        for (Object entry : list) {
            if (gates.size() >= 30) {
                break;
            }
            Map<String, Object> m;
            if (entry instanceof Map<?, ?> mm) {
                m = cast(mm);
            } else if (entry instanceof String s && !s.isBlank()) {
                m = new LinkedHashMap<>();
                m.put("text", s);
            } else {
                continue;
            }
            String text = firstNonBlank(str(m.get("text")), str(m.get("clause")),
                    str(m.get("description")), str(m.get("requirement")), str(m.get("title")));
            if (text == null || text.isBlank()) {
                continue;
            }
            idx++;
            String clauseId = firstNonBlank(str(m.get("clause_id")), str(m.get("clauseId")), str(m.get("id")));
            if (clauseId == null || clauseId.isBlank()) {
                clauseId = String.format("G%02d", idx);
            }
            String category = firstNonBlank(str(m.get("category")), "qualification");
            Map<String, Object> gate = new LinkedHashMap<>();
            gate.put("clauseId", cut(clauseId, 40));
            gate.put("text", cut(text, 240));
            gate.put("category", cut(category, 32));
            gate.put("source", source);
            gates.add(gate);
        }
        return gates;
    }

    private List<Map<String, Object>> normalizePoints(Object raw, String source) {
        List<Map<String, Object>> points = new ArrayList<>();
        if (!(raw instanceof List<?> list)) {
            return points;
        }
        int idx = 0;
        for (Object entry : list) {
            if (points.size() >= 30) {
                break;
            }
            Map<String, Object> m;
            if (entry instanceof Map<?, ?> mm) {
                m = cast(mm);
            } else if (entry instanceof String s && !s.isBlank()) {
                m = new LinkedHashMap<>();
                m.put("text", s);
            } else {
                continue;
            }
            String text = firstNonBlank(str(m.get("text")), str(m.get("requirement")),
                    str(m.get("description")), str(m.get("title")), str(m.get("point")));
            if (text == null || text.isBlank()) {
                continue;
            }
            idx++;
            String pointId = firstNonBlank(str(m.get("point_id")), str(m.get("pointId")), str(m.get("id")));
            if (pointId == null || pointId.isBlank()) {
                pointId = String.format("P%02d", idx);
            }
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("pointId", cut(pointId, 40));
            point.put("text", cut(text, 400));
            point.put("category", cut(firstNonBlank(str(m.get("category")), "requirement"), 32));
            point.put("source", source);
            points.add(point);
        }
        return points;
    }

    private Map<String, Object> disabledGateResult(Map<String, Object> clause) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("clauseId", clause.get("clauseId"));
        result.put("clauseText", cut(clause.get("text"), 240));
        result.put("category", clause.get("category"));
        result.put("verdict", "uncertain");
        result.put("verdictLabel", gateVerdictLabel("uncertain"));
        result.put("reason", "模板未启用门槛条款核查数字员工，需人工复核");
        result.put("confidence", 0.0);
        result.put("evidenceBlockIds", List.of());
        result.put("needsReview", true);
        result.put("source", "disabled");
        return result;
    }

    private Map<String, Object> normalizeGateResult(Map<String, Object> raw, Map<String, Object> clause) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("clauseId", clause.get("clauseId"));
        result.put("clauseText", cut(clause.get("text"), 240));
        result.put("category", clause.get("category"));
        if (raw == null) {
            result.put("verdict", "uncertain");
            result.put("verdictLabel", gateVerdictLabel("uncertain"));
            result.put("reason", "数字员工未返回该门槛结论");
            result.put("confidence", 0.3);
            result.put("evidenceBlockIds", List.of());
            result.put("needsReview", true);
            result.put("source", "missing");
            return result;
        }
        String verdict = normalizeGateVerdict(firstNonBlank(str(raw.get("verdict")),
                str(raw.get("status")), str(raw.get("result"))));
        result.put("verdict", verdict);
        result.put("verdictLabel", gateVerdictLabel(verdict));
        result.put("reason", cut(firstNonBlank(str(raw.get("reason")), str(raw.get("evidence"))), 400));
        result.put("confidence", round2(dbl(raw.get("confidence"), 0.5)));
        result.put("evidenceBlockIds", strList(firstPresent(raw, "evidence_block_ids", "evidenceBlockIds")));
        result.put("needsReview", bool(firstPresent(raw, "needs_review", "needsReview"),
                !"pass".equals(verdict)));
        result.put("source", BidEvalFlowDefinition.PROFILE_GATE_CHECK);
        return result;
    }

    private List<Map<String, Object>> selectEvidence(String query, List<Map<String, Object>> pool, int max) {
        if (pool == null || pool.isEmpty()) {
            return List.of();
        }
        List<String> terms = queryTerms(query);
        List<Hit> hits = new ArrayList<>();
        for (Map<String, Object> block : pool) {
            String text = nz(str(block.get("text")));
            if (text.isBlank()) {
                continue;
            }
            String lower = text.toLowerCase();
            double score = 0;
            for (String term : terms) {
                if (lower.contains(term)) {
                    score += term.length() >= 4 ? 2.0 : 1.0;
                }
            }
            hits.add(new Hit(score, block));
        }
        hits.sort((a, b) -> {
            int cmp = Double.compare(b.score, a.score);
            if (cmp != 0) {
                return cmp;
            }
            return Integer.compare(num(a.block.get("seq"), 0), num(b.block.get("seq"), 0));
        });
        List<Map<String, Object>> out = new ArrayList<>();
        for (Hit hit : hits) {
            if (out.size() >= max || hit.score <= 0) {
                break;
            }
            out.add(withScore(hit.block, hit.score));
        }
        if (out.isEmpty()) {
            for (Map<String, Object> block : pool) {
                if (out.size() >= max) {
                    break;
                }
                if ("heading".equals(block.get("kind")) || nz(str(block.get("text"))).isBlank()) {
                    continue;
                }
                out.add(withScore(block, 0));
            }
        }
        return out;
    }

    private List<String> queryTerms(String query) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        Set<String> terms = new LinkedHashSet<>();
        Matcher alnum = ALNUM.matcher(query);
        while (alnum.find()) {
            terms.add(alnum.group().toLowerCase());
        }
        Matcher han = HAN.matcher(query);
        while (han.find()) {
            String run = han.group();
            if (run.length() <= 10) {
                terms.add(run);
            }
            for (int i = 0; i + 1 < run.length(); i++) {
                String bigram = run.substring(i, i + 2);
                if (!STOP_TERMS.contains(bigram)) {
                    terms.add(bigram);
                }
            }
        }
        terms.removeIf(term -> term.length() < 2 || STOP_TERMS.contains(term));
        return new ArrayList<>(terms);
    }

    private static Map<String, Object> withScore(Map<String, Object> block, double score) {
        Map<String, Object> copy = new LinkedHashMap<>(block);
        copy.put("score", round1(score));
        return copy;
    }

    private static String chapterContext(List<Map<String, Object>> pool, int max, int len) {
        LinkedHashSet<String> chapters = new LinkedHashSet<>();
        for (Map<String, Object> block : pool) {
            String chapter = nz(str(block.get("chapter"))).trim();
            if (!chapter.isBlank()) {
                chapters.add(chapter);
            }
            if (chapters.size() >= max) {
                break;
            }
        }
        return cut(String.join(" / ", chapters), len);
    }

    private static List<Map<String, Object>> pickHeadings(List<Map<String, Object>> flat, int max) {
        List<Map<String, Object>> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Map<String, Object> block : flat) {
            String text = nz(str(block.get("text"))).trim();
            if (text.isBlank() || !hasWord(text)) {
                continue;
            }
            if ("heading".equals(block.get("kind"))) {
                String key = block.get("documentId") + "|" + text;
                if (seen.add(key)) {
                    out.add(block);
                }
            }
            if (out.size() >= max) {
                break;
            }
        }
        if (out.size() < 6) {
            for (Map<String, Object> block : pickShortBlocks(flat, 30)) {
                if (out.size() >= max) {
                    break;
                }
                String key = block.get("documentId") + "|" + block.get("text");
                if (seen.add(key)) {
                    out.add(block);
                }
            }
        }
        return out;
    }

    private static List<Map<String, Object>> pickShortBlocks(List<Map<String, Object>> flat, int max) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> block : flat) {
            if (out.size() >= max) {
                break;
            }
            String text = nz(str(block.get("text"))).trim();
            if (text.length() < 2 || text.length() > 60 || text.endsWith("。") || !hasWord(text)) {
                continue;
            }
            if ("table_row".equals(block.get("kind"))) {
                continue;
            }
            out.add(block);
        }
        return out;
    }

    private static boolean hasWord(String text) {
        return text.codePoints().anyMatch(cp ->
                (cp >= 0x4e00 && cp <= 0x9fa5) || (cp >= 'A' && cp <= 'Z') || (cp >= 'a' && cp <= 'z'));
    }

    private static boolean hasSeal(String text) {
        return text.contains("盖章") || text.contains("公章") || text.contains("印章")
                || text.contains("签章") || text.contains("骑缝章");
    }

    private static String tenderText(List<Map<String, Object>> docs) {
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> doc : docs) {
            for (Map<String, Object> block : mapList(doc.get("blocks"))) {
                String text = nz(str(block.get("text"))).trim();
                if (text.isBlank()) {
                    continue;
                }
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(text);
                if (sb.length() >= 4000) {
                    break;
                }
            }
            if (sb.length() >= 4000) {
                break;
            }
        }
        return sb.toString();
    }

    private static String joinClause(Map<String, Object> clause) {
        String title = nz(str(clause.get("title"))).trim();
        String body = nz(str(clause.get("body"))).trim();
        if (title.isEmpty()) {
            return body;
        }
        if (body.isEmpty()) {
            return title;
        }
        return title + "：" + body;
    }

    private static String normalizeDocKind(String raw) {
        if (raw == null) {
            return "合订";
        }
        String value = raw.trim().toLowerCase();
        if (value.contains("技术") || value.contains("tech")) {
            return "技术标";
        }
        if (value.contains("商务") || value.contains("business") || value.contains("commercial")) {
            return "商务标";
        }
        return "合订";
    }

    private static String guessDocKind(String title) {
        String text = nz(title);
        if (text.contains("技术") || text.contains("施工") || text.contains("方案") || text.contains("服务")) {
            return "技术标";
        }
        if (text.contains("商务") || text.contains("报价") || text.contains("资格")
                || text.contains("价格") || text.contains("财务") || text.contains("投标函")) {
            return "商务标";
        }
        return "合订";
    }

    private static String normalizeItemVerdict(String raw) {
        if (raw == null) {
            return "uncertain";
        }
        return switch (raw.trim().toLowerCase()) {
            case "met", "pass", "satisfied", "yes", "满足", "符合", "符合要求" -> "met";
            case "partial", "partially_met", "partially", "部分满足" -> "partial";
            case "not_met", "fail", "failed", "violated", "不满足", "不符合", "未满足" -> "not_met";
            case "not_found", "missing", "none", "未找到", "未找到证据", "无" -> "not_found";
            default -> "uncertain";
        };
    }

    private static String itemVerdictLabel(String verdict) {
        return switch (verdict == null ? "" : verdict) {
            case "met" -> "满足";
            case "partial" -> "部分满足";
            case "not_met" -> "不满足";
            case "not_found" -> "未找到证据";
            default -> "待复核";
        };
    }

    private static String normalizeGateVerdict(String raw) {
        if (raw == null) {
            return "uncertain";
        }
        return switch (raw.trim().toLowerCase()) {
            case "pass", "met", "satisfied", "compliant", "yes", "符合", "通过", "满足" -> "pass";
            case "fail", "failed", "violated", "not_met", "non_compliant", "不符合", "不通过", "否决", "不满足" -> "fail";
            default -> "uncertain";
        };
    }

    private static String gateVerdictLabel(String verdict) {
        return switch (verdict == null ? "" : verdict) {
            case "pass" -> "通过";
            case "fail" -> "不通过";
            default -> "待确认";
        };
    }

    private static String gateStatusLabel(String status) {
        return switch (status == null ? "" : status) {
            case "pass" -> "通过";
            case "fail" -> "不通过";
            case "skipped" -> "未配置门槛";
            default -> "待确认";
        };
    }

    private static String normalizeVerifyVerdict(String raw) {
        if (raw == null) {
            return "uncertain";
        }
        String value = raw.trim().toLowerCase();
        if (value.equals("verified") || value.equals("pass") || value.equals("ok")
                || value.contains("通过") || value.contains("已核验") || value.contains("一致")) {
            return "verified";
        }
        if (value.equals("failed") || value.equals("fail") || value.equals("rejected")
                || value.contains("不通过") || value.contains("存疑") || value.contains("不一致")) {
            return "failed";
        }
        return "uncertain";
    }

    private static String verifyVerdictLabel(String verdict) {
        return switch (verdict == null ? "" : verdict) {
            case "verified" -> "已核验";
            case "failed" -> "存疑";
            case "skipped" -> "未启用";
            default -> "待复核";
        };
    }

    private static String profileLabel(String profile) {
        return BidEvalFlowDefinition.profileLabel(profile);
    }

    private static int kindRank(String kind) {
        if (kind == null) {
            return 2;
        }
        return switch (kind) {
            case "tender", "addendum", "clarify" -> 0;
            case "bid", "boq" -> 1;
            default -> 2;
        };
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

    private static Object firstPresent(Map<String, Object> map, String... keys) {
        for (String key : keys) {
            Object value = map.get(key);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }

    private static Double parseNum(Object value) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value instanceof String text) {
            String trimmed = text.trim();
            if (trimmed.isEmpty()) {
                return null;
            }
            try {
                return Double.parseDouble(trimmed);
            } catch (NumberFormatException ignored) {
                Matcher m = NUMBER.matcher(trimmed);
                if (m.find()) {
                    try {
                        return Double.parseDouble(m.group());
                    } catch (NumberFormatException ignored2) {
                        return null;
                    }
                }
            }
        }
        return null;
    }

    private static Double regexScore(String text) {
        if (text == null) {
            return null;
        }
        Matcher m = SCORE_PATTERN.matcher(text);
        Double best = null;
        while (m.find()) {
            try {
                double value = Double.parseDouble(m.group(1));
                if (best == null || value > best) {
                    best = value;
                }
            } catch (NumberFormatException ignored) {
                // 忽略非法数字
            }
        }
        return best;
    }

    private static double dbl(Object value, double fallback) {
        Double parsed = parseNum(value);
        return parsed == null ? fallback : parsed;
    }

    private static int num(Object value, int fallback) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        Double parsed = parseNum(value);
        return parsed == null ? fallback : parsed.intValue();
    }

    private static boolean bool(Object value, boolean fallback) {
        if (value instanceof Boolean b) {
            return b;
        }
        if (value instanceof Number n) {
            return n.intValue() != 0;
        }
        if (value instanceof String s) {
            String v = s.trim().toLowerCase();
            if (v.equals("true") || v.equals("1") || v.equals("yes")) {
                return true;
            }
            if (v.equals("false") || v.equals("0") || v.equals("no")) {
                return false;
            }
        }
        return fallback;
    }

    private static List<String> strList(Object value) {
        List<String> out = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof String s) {
                    if (!s.isBlank()) {
                        out.add(s.trim());
                    }
                } else if (item instanceof Map<?, ?> map) {
                    String text = firstNonBlank(str(map.get("text")), str(map.get("value")),
                            str(map.get("quote")), str(map.get("block_id")));
                    if (text != null) {
                        out.add(text);
                    }
                } else if (item != null) {
                    String s = String.valueOf(item);
                    if (!s.isBlank()) {
                        out.add(s);
                    }
                }
            }
        } else if (value instanceof String s && !s.isBlank()) {
            out.add(s.trim());
        }
        return out;
    }

    private static Map<String, Object> map(Object value) {
        return value instanceof Map<?, ?> m ? cast(m) : new LinkedHashMap<>();
    }

    private static List<Map<String, Object>> mapList(Object value) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    out.add(cast(m));
                }
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Map<?, ?> map) {
        return (Map<String, Object>) map;
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String nz(String value) {
        return value == null ? "" : value;
    }

    private static String cut(Object value, int max) {
        if (value == null) {
            return "";
        }
        String text = String.valueOf(value);
        if (text.codePointCount(0, text.length()) <= max) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, max)) + "…";
    }

    private static double round1(double value) {
        return Math.round(value * 10.0) / 10.0;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private static String fmt(double value) {
        if (value == Math.rint(value)) {
            return String.valueOf((long) value);
        }
        return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
    }

    private record Hit(double score, Map<String, Object> block) {
    }
}
