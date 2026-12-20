package com.inloe.poc.bid.flow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.bid.BidBlockStore;
import com.inloe.poc.bid.BidClauseStore;
import com.inloe.poc.bid.BidDocumentRepository;
import com.inloe.poc.bid.BidDocumentView;
import com.inloe.poc.bid.BidProjectRepository;
import com.inloe.poc.bid.clause.BidClauseBlock;
import com.inloe.poc.bid.response.BidEvidenceBlock;
import com.inloe.poc.persistence.TaskPersistence;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class BidEvalFlowEngineTest {

    private static final String TENANT = "tenant_001";
    private static final String PROJECT = "project_001";
    private static final String FLOW = "flw_test";
    private static final String TENDER_DOC = "doc_tender";
    private static final String BID_DOC = "doc_bid";
    private static final String SUBJECT = "众聘帮（天津）人力资源有限公司";

    private BidEvalFlowStore store;
    private BidDocumentRepository documents;
    private BidBlockStore blocks;
    private BidClauseStore clauses;
    private BidProjectRepository projects;
    private BbmgEmployeeClient employees;
    private TaskPersistence persistence;
    private BidEvalFlowEngine engine;

    @BeforeEach
    void setUp() {
        store = mock(BidEvalFlowStore.class);
        documents = mock(BidDocumentRepository.class);
        blocks = mock(BidBlockStore.class);
        clauses = mock(BidClauseStore.class);
        projects = mock(BidProjectRepository.class);
        employees = mock(BbmgEmployeeClient.class);
        persistence = mock(TaskPersistence.class);
        engine = new BidEvalFlowEngine(store, new BidEvalFlowProperties(300, 400, 8, 10, 5, "project_001", 1),
                documents, blocks, clauses, projects, employees, persistence, new ObjectMapper());
    }

    @AfterEach
    void tearDown() {
        engine.shutdown();
    }

    @Test
    void extractAndTenderPauseAwaitingRubric() {
        stubStoreRunning(flow("extract", "pending", Map.of("contract", "bbmg-dsh-workflow/v1", "stage", "extract")));
        stubBaseData();
        stubEmployees();

        engine.runFlow(TENANT, FLOW);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> stateCaptor = ArgumentCaptor.forClass(Map.class);
        verify(store).transition(eq(TENANT), eq(FLOW), eq(BidEvalFlow.RUNNING),
                eq(BidEvalFlow.AWAITING_RUBRIC), eq("tender"), eq("pending"), stateCaptor.capture(),
                isNull(), isNull(), eq(false));
        Map<String, Object> state = stateCaptor.getValue();
        List<Map<String, Object>> extractDocs = list(map(state.get("extract")).get("documents"));
        assertEquals(2, extractDocs.size());
        Map<String, Object> tender = map(state.get("tender"));
        Map<String, Object> rubric = map(tender.get("rubric"));
        List<Map<String, Object>> items = list(rubric.get("items"));
        assertEquals(1, items.size());
        assertEquals("R01", items.get(0).get("itemId"));
        assertEquals("技术方案", items.get(0).get("name"));
        assertEquals(10.0, ((Number) items.get(0).get("maxScore")).doubleValue());
        assertEquals(BidEvalFlowDefinition.PROFILE_RUBRIC_EXTRACT, rubric.get("source"));
        assertFalse(Boolean.TRUE.equals(rubric.get("confirmed")));
        List<Map<String, Object>> gates = list(rubric.get("gateClauses"));
        assertEquals(1, gates.size());
        assertEquals("G01", gates.get(0).get("clauseId"));
        assertEquals(1, list(tender.get("requirements")).size());
        assertEquals(2, list(tender.get("tasks")).size());

        verify(employees, org.mockito.Mockito.times(2)).invoke(any(PilotUserPrincipal.class),
                eq(FLOW), eq(PROJECT), eq(BidEvalFlowDefinition.PROFILE_PAGE_OCR), any());
        verify(employees).invoke(any(PilotUserPrincipal.class), eq(FLOW), eq(PROJECT),
                eq(BidEvalFlowDefinition.PROFILE_RUBRIC_EXTRACT), any());
        verify(employees).invoke(any(PilotUserPrincipal.class), eq(FLOW), eq(PROJECT),
                eq(BidEvalFlowDefinition.PROFILE_REQ_DECOMPOSE), any());
        verify(employees, never()).invoke(any(), any(), any(), eq(BidEvalFlowDefinition.PROFILE_GATE_CHECK), any());
        verify(store, never()).transition(any(), any(), any(), eq(BidEvalFlow.COMPLETED), any(), any(), any(),
                any(), any(), anyBoolean());
    }

    @Test
    void confirmedRubricRunsBidParseScoringAndReportToCompletion() {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("contract", "bbmg-dsh-workflow/v1");
        state.put("tender", confirmedTender());
        stubStoreRunning(flow("tender", "confirmed", state));
        stubBaseData();
        when(documents.listBidders(TENANT, PROJECT)).thenReturn(List.of(
                Map.of("subject", SUBJECT, "parsed", 1, "blocks", 2)));
        when(documents.listBySubject(TENANT, PROJECT, SUBJECT, 20)).thenReturn(List.of(bidDoc()));
        stubEmployees();

        engine.runFlow(TENANT, FLOW);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> stateCaptor = ArgumentCaptor.forClass(Map.class);
        verify(store).transition(eq(TENANT), eq(FLOW), eq(BidEvalFlow.RUNNING),
                eq(BidEvalFlow.COMPLETED), eq("report"), eq("confirmed"), stateCaptor.capture(),
                isNull(), isNull(), eq(true));
        Map<String, Object> finalState = stateCaptor.getValue();
        Map<String, Object> report = map(finalState.get("report"));
        List<Map<String, Object>> bidders = list(report.get("bidders"));
        assertEquals(1, bidders.size());
        assertEquals(SUBJECT, bidders.get(0).get("subject"));
        assertEquals(1, ((Number) bidders.get(0).get("rank")).intValue());
        assertEquals(10.0, ((Number) bidders.get(0).get("aiScore")).doubleValue());
        assertEquals("pass", bidders.get(0).get("gateStatus"));
        assertEquals("技术标", bidders.get(0).get("kind"));

        List<Map<String, Object>> matrix = list(report.get("matrix"));
        assertEquals(1, matrix.size());
        Map<String, Object> cell = map(map(matrix.get(0).get("results")).get(SUBJECT));
        assertEquals("met", cell.get("verdict"));
        assertEquals(10.0, ((Number) cell.get("suggestedScore")).doubleValue());
        assertFalse(Boolean.TRUE.equals(cell.get("needsReview")));

        List<Map<String, Object>> gateMatrix = list(report.get("gateMatrix"));
        Map<String, Object> gateCell = map(map(gateMatrix.get(0).get("results")).get(SUBJECT));
        assertEquals("pass", gateCell.get("verdict"));
        assertTrue(list(report.get("pendingReview")).isEmpty());
        assertNotNull(report.get("generatedAt"));
        assertEquals("BBMG 九个数字员工五阶段编排（bbmg-dsh-workflow/v1）", report.get("method"));

        verify(employees).invoke(any(), eq(FLOW), eq(PROJECT), eq(BidEvalFlowDefinition.PROFILE_OUTLINE), any());
        verify(employees).invoke(any(), eq(FLOW), eq(PROJECT), eq(BidEvalFlowDefinition.PROFILE_CLASSIFY), any());
        verify(employees).invoke(any(), eq(FLOW), eq(PROJECT), eq(BidEvalFlowDefinition.PROFILE_GATE_CHECK), any());
        verify(employees).invoke(any(), eq(FLOW), eq(PROJECT), eq(BidEvalFlowDefinition.PROFILE_SCORE_ITEM), any());
        verify(employees).invoke(any(), eq(FLOW), eq(PROJECT), eq(BidEvalFlowDefinition.PROFILE_EVIDENCE_VERIFY), any());
        verify(persistence).recordAudit(eq(TENANT), eq("flow-engine"), eq("AGENT"),
                eq("BID_EVAL_FLOW_COMPLETED"), eq(FLOW), any());
    }

    @Test
    void cancelledFlowStopsWithoutCallingEmployees() {
        stubStoreRunning(flow("extract", "pending", Map.of("contract", "bbmg-dsh-workflow/v1")));
        when(store.status(TENANT, FLOW)).thenReturn(BidEvalFlow.CANCELLED);
        stubBaseData();

        engine.runFlow(TENANT, FLOW);

        verify(store).transition(eq(TENANT), eq(FLOW), eq(BidEvalFlow.RUNNING), eq(BidEvalFlow.CANCELLED),
                eq("extract"), eq("pending"), any(), isNull(), isNull(), eq(true));
        verify(employees, never()).invoke(any(), any(), any(), any(), any());
    }

    @Test
    void employeeFailureMarksFlowFailedWithCode() {
        stubStoreRunning(flow("extract", "pending", Map.of("contract", "bbmg-dsh-workflow/v1")));
        stubBaseData();
        when(employees.invoke(any(), any(), any(), eq(BidEvalFlowDefinition.PROFILE_PAGE_OCR), any()))
                .thenThrow(BidEvalFlowException.stepFailed("FLOW_STEP_FAILED", "网关数字员工任务失败"));

        engine.runFlow(TENANT, FLOW);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> stateCaptor = ArgumentCaptor.forClass(Map.class);
        verify(store).transition(eq(TENANT), eq(FLOW), eq(BidEvalFlow.RUNNING), eq(BidEvalFlow.FAILED),
                eq("extract"), eq("pending"), stateCaptor.capture(), eq("FLOW_STEP_FAILED"),
                eq("网关数字员工任务失败"), eq(true));
        Map<String, Object> failed = map(stateCaptor.getValue().get("failedStep"));
        assertEquals("extract", failed.get("stage"));
        assertEquals("FLOW_STEP_FAILED", failed.get("code"));
        verify(store).addEvent(eq(TENANT), eq(FLOW), eq("extract"), eq("extract.documents"),
                isNull(), isNull(), eq("STAGE_STARTED"), eq("info"), any(), isNull());
        verify(store).addEvent(eq(TENANT), eq(FLOW), eq("extract"), isNull(), isNull(), isNull(),
                eq("FLOW_FAILED"), eq("failed"), any(), any());
        verify(employees, never()).invoke(any(), any(), any(), eq(BidEvalFlowDefinition.PROFILE_RUBRIC_EXTRACT), any());
    }

    @Test
    void tenderFallsBackToRubricDraftWhenExtractReturnsEmpty() {
        stubStoreRunning(flow("tender", "pending", Map.of("tender_skip", true)));
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("contract", "bbmg-dsh-workflow/v1");
        state.put("extract", Map.of("documents", List.of(Map.of(
                "documentId", TENDER_DOC, "filename", "招标文件.docx", "kind", "tender",
                "pageCount", 3, "blocks", List.of(Map.of("block_id", TENDER_DOC + ":1",
                        "page", 1, "kind", "paragraph", "text", "技术方案完整可行得 10 分"))))));
        stubStoreRunning(flow("tender", "pending", state));
        stubBaseData();
        when(employees.invoke(any(), any(), any(), eq(BidEvalFlowDefinition.PROFILE_RUBRIC_EXTRACT), any()))
                .thenReturn(invocation("tsk_extract_empty", Map.of("items", List.of(), "gate_clauses", List.of())));
        when(employees.invoke(any(), any(), any(), eq(BidEvalFlowDefinition.PROFILE_RUBRIC_DRAFT), any()))
                .thenReturn(invocation("tsk_draft", Map.of("items", List.of(Map.of(
                        "name", "技术方案", "criteria", "技术方案完整可行", "max_score", 10)))));
        when(employees.invoke(any(), any(), any(), eq(BidEvalFlowDefinition.PROFILE_REQ_DECOMPOSE), any()))
                .thenReturn(invocation("tsk_req", Map.of("points", List.of(Map.of("text", "技术方案完整可行")))));

        engine.runFlow(TENANT, FLOW);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> stateCaptor = ArgumentCaptor.forClass(Map.class);
        verify(store).transition(eq(TENANT), eq(FLOW), eq(BidEvalFlow.RUNNING),
                eq(BidEvalFlow.AWAITING_RUBRIC), eq("tender"), eq("pending"), stateCaptor.capture(),
                isNull(), isNull(), eq(false));
        Map<String, Object> rubric = map(map(stateCaptor.getValue().get("tender")).get("rubric"));
        assertEquals(BidEvalFlowDefinition.PROFILE_RUBRIC_DRAFT, rubric.get("source"));
        assertEquals(1, list(rubric.get("items")).size());
    }

    @Test
    void extractSkipsOcrWhenTemplateDisablesPageOcr() {
        Map<String, Map<String, Object>> steps = new LinkedHashMap<>();
        steps.put(BidEvalFlowDefinition.PROFILE_PAGE_OCR, step(false, 300));
        Map<String, Object> template = template("无 OCR 模板", 10, steps);
        stubStoreRunning(flow("extract", "pending",
                Map.of("contract", "bbmg-dsh-workflow/v1", "stage", "extract"), template));
        stubBaseData();
        stubEmployees();

        engine.runFlow(TENANT, FLOW);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> stateCaptor = ArgumentCaptor.forClass(Map.class);
        verify(store).transition(eq(TENANT), eq(FLOW), eq(BidEvalFlow.RUNNING),
                eq(BidEvalFlow.AWAITING_RUBRIC), eq("tender"), eq("pending"), stateCaptor.capture(),
                isNull(), isNull(), eq(false));
        Map<String, Object> state = stateCaptor.getValue();
        List<Map<String, Object>> extractDocs = list(map(state.get("extract")).get("documents"));
        assertEquals(2, extractDocs.size());
        assertTrue(Boolean.TRUE.equals(extractDocs.get(0).get("fallback")));
        assertTrue(Boolean.TRUE.equals(extractDocs.get(0).get("skipped")));
        assertEquals(null, extractDocs.get(0).get("taskId"));
        assertFalse(list(extractDocs.get(0).get("blocks")).isEmpty());

        verify(employees, never()).invoke(any(), any(), any(),
                eq(BidEvalFlowDefinition.PROFILE_PAGE_OCR), any());
        verify(employees).invoke(any(), any(), any(),
                eq(BidEvalFlowDefinition.PROFILE_RUBRIC_EXTRACT), any());
        verify(store, org.mockito.Mockito.atLeastOnce()).addEvent(eq(TENANT), eq(FLOW), eq("extract"),
                eq("extract.ocr"), eq(BidEvalFlowDefinition.PROFILE_PAGE_OCR), isNull(),
                eq("STEP_SKIPPED"), eq("info"), any(), any());
    }

    @Test
    void tenderFallsBackToLocalClausesWhenRubricEmployeesDisabled() {
        Map<String, Map<String, Object>> steps = new LinkedHashMap<>();
        steps.put(BidEvalFlowDefinition.PROFILE_RUBRIC_EXTRACT, step(false, 300));
        steps.put(BidEvalFlowDefinition.PROFILE_RUBRIC_DRAFT, step(false, 300));
        steps.put(BidEvalFlowDefinition.PROFILE_REQ_DECOMPOSE, step(false, 300));
        Map<String, Object> template = template("仅本地评分表模板", 1, steps);
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("contract", "bbmg-dsh-workflow/v1");
        state.put("extract", Map.of("documents", List.of(Map.of(
                "documentId", TENDER_DOC, "filename", "招标文件.docx", "kind", "tender",
                "pageCount", 3, "blocks", List.of(Map.of("block_id", TENDER_DOC + ":1",
                        "page", 1, "kind", "paragraph", "text", "技术方案完整可行得 10 分"))))));
        stubStoreRunning(flow("tender", "pending", state, template));
        stubBaseData();

        engine.runFlow(TENANT, FLOW);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> stateCaptor = ArgumentCaptor.forClass(Map.class);
        verify(store).transition(eq(TENANT), eq(FLOW), eq(BidEvalFlow.RUNNING),
                eq(BidEvalFlow.AWAITING_RUBRIC), eq("tender"), eq("pending"), stateCaptor.capture(),
                isNull(), isNull(), eq(false));
        Map<String, Object> tender = map(stateCaptor.getValue().get("tender"));
        Map<String, Object> rubric = map(tender.get("rubric"));
        assertEquals("clause-fallback", rubric.get("source"));
        assertEquals(1, list(rubric.get("items")).size());
        assertEquals(1, list(rubric.get("gateClauses")).size());
        assertTrue(list(tender.get("requirements")).isEmpty());
        List<Map<String, Object>> tasks = list(tender.get("tasks"));
        assertEquals(3, tasks.size());
        for (Map<String, Object> task : tasks) {
            assertEquals("skipped", task.get("status"));
        }
        verify(employees, never()).invoke(any(), any(), any(), any(), any());
    }

    @Test
    void templateDisabledOptionalEmployeesFallBackAndCustomTimeoutIsUsed() {
        Map<String, Map<String, Object>> steps = new LinkedHashMap<>();
        steps.put(BidEvalFlowDefinition.PROFILE_OUTLINE, step(false, 300));
        steps.put(BidEvalFlowDefinition.PROFILE_CLASSIFY, step(false, 300));
        steps.put(BidEvalFlowDefinition.PROFILE_GATE_CHECK, step(false, 300));
        steps.put(BidEvalFlowDefinition.PROFILE_SCORE_ITEM, step(true, 45));
        steps.put(BidEvalFlowDefinition.PROFILE_EVIDENCE_VERIFY, step(false, 300));
        Map<String, Object> template = template("精简评标模板", 8, steps);
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("contract", "bbmg-dsh-workflow/v1");
        state.put("tender", confirmedTender());
        stubStoreRunning(flow("tender", "confirmed", state, template));
        stubBaseData();
        when(documents.listBidders(TENANT, PROJECT)).thenReturn(List.of(
                Map.of("subject", SUBJECT, "parsed", 1, "blocks", 2)));
        when(documents.listBySubject(TENANT, PROJECT, SUBJECT, 20)).thenReturn(List.of(bidDoc()));
        stubEmployees();
        when(employees.invoke(any(), any(), any(), eq(BidEvalFlowDefinition.PROFILE_SCORE_ITEM),
                any(), eq(45))).thenReturn(invocation("tsk_score_45", Map.of(
                        "verdict", "met", "suggested_score", 10, "reason", "方案完整",
                        "evidence_block_ids", List.of(BID_DOC + ":1"),
                        "quotes", List.of("投标人提供技术方案完整可行并附实施计划"),
                        "confidence", 0.9, "needs_review", false)));

        engine.runFlow(TENANT, FLOW);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> stateCaptor = ArgumentCaptor.forClass(Map.class);
        verify(store).transition(eq(TENANT), eq(FLOW), eq(BidEvalFlow.RUNNING),
                eq(BidEvalFlow.COMPLETED), eq("report"), eq("confirmed"), stateCaptor.capture(),
                isNull(), isNull(), eq(true));
        Map<String, Object> finalState = stateCaptor.getValue();
        Map<String, Object> bidderParsed = list(map(finalState.get("bidParse")).get("bidders")).get(0);
        assertTrue(Boolean.TRUE.equals(bidderParsed.get("outlineFallback")));
        assertTrue(Boolean.TRUE.equals(bidderParsed.get("classifyFallback")));
        assertEquals(null, bidderParsed.get("outlineTaskId"));
        assertEquals(null, bidderParsed.get("classifyTaskId"));

        Map<String, Object> report = map(finalState.get("report"));
        assertTrue(String.valueOf(report.get("method")).contains("模板：精简评标模板"));
        Map<String, Object> bidder = list(report.get("bidders")).get(0);
        assertEquals("uncertain", bidder.get("gateStatus"));
        Map<String, Object> scoredBidder = list(map(finalState.get("scoring")).get("bidders")).get(0);
        Map<String, Object> gateResult = list(scoredBidder.get("gateResults")).get(0);
        assertEquals("uncertain", gateResult.get("verdict"));
        assertEquals("disabled", gateResult.get("source"));
        assertTrue(Boolean.TRUE.equals(gateResult.get("needsReview")));
        Map<String, Object> verification = map(scoredBidder.get("verification"));
        assertEquals("skipped", verification.get("verdict"));
        assertEquals("未启用", verification.get("verdictLabel"));
        assertEquals(0, ((Number) verification.get("verifiedCount")).intValue());
        assertEquals(null, verification.get("taskId"));
        assertFalse(list(report.get("pendingReview")).isEmpty());

        verify(employees, never()).invoke(any(), any(), any(),
                eq(BidEvalFlowDefinition.PROFILE_OUTLINE), any());
        verify(employees, never()).invoke(any(), any(), any(),
                eq(BidEvalFlowDefinition.PROFILE_CLASSIFY), any());
        verify(employees, never()).invoke(any(), any(), any(),
                eq(BidEvalFlowDefinition.PROFILE_GATE_CHECK), any());
        verify(employees, never()).invoke(any(), any(), any(),
                eq(BidEvalFlowDefinition.PROFILE_EVIDENCE_VERIFY), any());
        verify(employees).invoke(any(), any(), any(), eq(BidEvalFlowDefinition.PROFILE_SCORE_ITEM),
                any(), eq(45));
        verify(store, org.mockito.Mockito.atLeastOnce()).addEvent(eq(TENANT), eq(FLOW), eq("scoring"),
                eq("scoring.gate_check"), eq(BidEvalFlowDefinition.PROFILE_GATE_CHECK), isNull(),
                eq("STEP_SKIPPED"), eq("info"), any(), any());
    }

    @Test
    void templateCannotDisableRequiredScoreItem() {
        Map<String, Map<String, Object>> steps = new LinkedHashMap<>();
        steps.put(BidEvalFlowDefinition.PROFILE_SCORE_ITEM, step(false, 300));
        Map<String, Object> template = template("非法模板", 10, steps);
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("contract", "bbmg-dsh-workflow/v1");
        state.put("tender", confirmedTender());
        stubStoreRunning(flow("tender", "confirmed", state, template));
        stubBaseData();
        when(documents.listBidders(TENANT, PROJECT)).thenReturn(List.of(
                Map.of("subject", SUBJECT, "parsed", 1, "blocks", 2)));
        when(documents.listBySubject(TENANT, PROJECT, SUBJECT, 20)).thenReturn(List.of(bidDoc()));
        stubEmployees();

        engine.runFlow(TENANT, FLOW);

        ArgumentCaptor<String> messageCaptor = ArgumentCaptor.forClass(String.class);
        verify(store).transition(eq(TENANT), eq(FLOW), eq(BidEvalFlow.RUNNING), eq(BidEvalFlow.FAILED),
                eq("scoring"), eq("confirmed"), any(), eq("FLOW_REQUIRED_STEP_DISABLED"),
                messageCaptor.capture(), eq(true));
        assertTrue(messageCaptor.getValue().contains("评分项逐项判分"));
        verify(employees, never()).invoke(any(), any(), any(),
                eq(BidEvalFlowDefinition.PROFILE_SCORE_ITEM), any());
    }

    // ------------------------------------------------------------------ stubs

    private void stubStoreRunning(BidEvalFlow flow) {
        when(store.find(TENANT, FLOW)).thenReturn(Optional.of(flow));
        when(store.status(TENANT, FLOW)).thenReturn(BidEvalFlow.RUNNING);
        when(store.transition(anyString(), anyString(), anyString(), anyString(), anyString(), anyString(),
                any(), any(), any(), anyBoolean())).thenReturn(true);
    }

    private void stubBaseData() {
        when(documents.list(TENANT, PROJECT, null, null, 100))
                .thenReturn(List.of(bidDoc(), tenderDoc()));
        when(blocks.listForCategorize(TENANT, PROJECT, TENDER_DOC, 40)).thenReturn(List.of(
                new BidClauseBlock(1, "paragraph", "第三章 评标办法 技术方案完整可行得 10 分", "第三章", "评标办法",
                        3, null, "h1", null)));
        when(blocks.listForCategorize(TENANT, PROJECT, BID_DOC, 40)).thenReturn(List.of(
                new BidClauseBlock(1, "paragraph", "投标人提供技术方案完整可行并附实施计划", "第三章", "技术方案",
                        1, null, "h2", null)));
        when(blocks.listForCategorize(TENANT, PROJECT, BID_DOC, 120)).thenReturn(List.of(
                new BidClauseBlock(1, "heading", "第三章 技术方案", "第三章", "技术方案", 1, null, "h2", null),
                new BidClauseBlock(2, "paragraph", "投标人提供技术方案完整可行并附实施计划", "第三章", "技术方案",
                        1, null, "h3", null)));
        when(blocks.countByDocument(TENANT, PROJECT, TENDER_DOC)).thenReturn(1);
        when(blocks.countByDocument(TENANT, PROJECT, BID_DOC)).thenReturn(2);
        when(blocks.listForResponse(TENANT, PROJECT, List.of(BID_DOC), 600)).thenReturn(List.of(
                new BidEvidenceBlock(1, BID_DOC, "paragraph",
                        "投标人提供技术方案完整可行并附实施计划，具备独立法人资格", "第三章", "技术方案", 1, null, "h3")));
        when(clauses.listBaseline(TENANT, PROJECT, "scoring", 60)).thenReturn(List.of(Map.of(
                "clauseId", "clc_s1", "code", "2.2.1", "title", "技术方案",
                "body", "技术方案完整可行得 10 分", "page", 3, "locator", "第三章", "category", "scoring")));
        when(clauses.listBaseline(TENANT, PROJECT, "qualification", 30)).thenReturn(List.of(Map.of(
                "clauseId", "clc_q1", "code", "1.1", "title", "独立法人",
                "body", "须具备独立法人资格", "page", 1, "locator", "第一章", "category", "qualification")));
        when(clauses.listBaseline(TENANT, PROJECT, "disqualify", 30)).thenReturn(List.of());
        when(projects.findName(TENANT, PROJECT)).thenReturn(Optional.of("金隅试点项目"));
    }

    private void stubEmployees() {
        when(employees.invoke(any(), any(), any(), eq(BidEvalFlowDefinition.PROFILE_PAGE_OCR), any()))
                .thenAnswer(inv -> {
                    Map<String, Object> params = inv.getArgument(4);
                    String docId = str(map(params.get("document")).get("document_id"));
                    return invocation("tsk_ocr_" + docId, Map.of("blocks", List.of(Map.of(
                            "block_id", docId + ":1", "seq", 1, "page", 1, "kind", "paragraph",
                            "text", "识别文本", "confidence", 0.98))));
                });
        when(employees.invoke(any(), any(), any(), eq(BidEvalFlowDefinition.PROFILE_RUBRIC_EXTRACT), any()))
                .thenReturn(invocation("tsk_rubric", Map.of(
                        "items", List.of(Map.of("item_id", "R01", "name", "技术方案",
                                "criteria", "技术方案完整可行", "max_score", 10, "kind", "scoring")),
                        "gate_clauses", List.of(Map.of("clause_id", "G01", "text", "须具备独立法人资格",
                                "category", "qualification")))));
        when(employees.invoke(any(), any(), any(), eq(BidEvalFlowDefinition.PROFILE_REQ_DECOMPOSE), any()))
                .thenReturn(invocation("tsk_req", Map.of("points", List.of(Map.of(
                        "point_id", "P01", "text", "技术方案完整可行", "category", "technical")))));
        when(employees.invoke(any(), any(), any(), eq(BidEvalFlowDefinition.PROFILE_OUTLINE), any()))
                .thenReturn(invocation("tsk_outline", Map.of("sections", List.of(Map.of(
                        "section_id", "sec-1", "title", "技术方案", "level", 1,
                        "block_id", BID_DOC + ":1", "document_id", BID_DOC, "page", 1)))));
        when(employees.invoke(any(), any(), any(), eq(BidEvalFlowDefinition.PROFILE_CLASSIFY), any()))
                .thenReturn(invocation("tsk_classify", Map.of("results", List.of(Map.of(
                        "section_id", "sec-1", "kind", "技术标", "confidence", 0.9, "reason", "技术章节")))));
        when(employees.invoke(any(), any(), any(), eq(BidEvalFlowDefinition.PROFILE_GATE_CHECK), any()))
                .thenReturn(invocation("tsk_gate", Map.of("results", List.of(Map.of(
                        "clause_id", "G01", "verdict", "pass", "evidence_block_ids", List.of(BID_DOC + ":1"),
                        "reason", "已提供营业执照", "confidence", 0.9, "needs_review", false)))));
        when(employees.invoke(any(), any(), any(), eq(BidEvalFlowDefinition.PROFILE_SCORE_ITEM), any()))
                .thenReturn(invocation("tsk_score", Map.of(
                        "verdict", "met", "suggested_score", 10, "reason", "方案完整",
                        "evidence_block_ids", List.of(BID_DOC + ":1"),
                        "quotes", List.of("投标人提供技术方案完整可行并附实施计划"),
                        "confidence", 0.9, "needs_review", false)));
        when(employees.invoke(any(), any(), any(), eq(BidEvalFlowDefinition.PROFILE_EVIDENCE_VERIFY), any()))
                .thenReturn(invocation("tsk_verify", Map.of(
                        "verdict", "verified", "reason", "引文一致", "confidence", 0.92)));
    }

    private static BbmgEmployeeClient.Invocation invocation(String taskId, Map<String, Object> data) {
        return new BbmgEmployeeClient.Invocation(taskId, "COMPLETED", data, Map.of(), 12L, "project_001");
    }

    private static BidEvalFlow flow(String stage, String rubricStatus, Map<String, Object> state) {
        return flow(stage, rubricStatus, state, null);
    }

    private static BidEvalFlow flow(String stage, String rubricStatus, Map<String, Object> state,
            Map<String, Object> template) {
        LocalDateTime now = LocalDateTime.of(2026, 12, 19, 10, 0);
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("projectName", "金隅试点项目");
        input.put("subjects", List.of(SUBJECT));
        input.put("maxItems", 10);
        if (template != null) {
            input.put("templateId", template.get("templateId"));
            input.put("templateName", template.get("name"));
            input.put("template", template);
        }
        return new BidEvalFlow(FLOW, TENANT, PROJECT, "org_001", "标书评标流程 · 金隅试点项目",
                BidEvalFlow.RUNNING, stage, rubricStatus, input, new LinkedHashMap<>(state),
                null, null, "user_001", "SUBMITTER", "测试提交人", null, now, now, now, null);
    }

    private static Map<String, Object> template(String name, int maxItems,
            Map<String, Map<String, Object>> steps) {
        Map<String, Object> template = new LinkedHashMap<>();
        template.put("templateId", "tpl_test");
        template.put("name", name);
        template.put("builtIn", false);
        template.put("maxItems", maxItems);
        template.put("steps", new LinkedHashMap<>(steps));
        return template;
    }

    private static Map<String, Object> step(boolean enabled, int timeoutSeconds) {
        Map<String, Object> step = new LinkedHashMap<>();
        step.put("enabled", enabled);
        step.put("timeoutSeconds", timeoutSeconds);
        return step;
    }

    private static Map<String, Object> confirmedTender() {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("itemId", "R01");
        item.put("name", "技术方案");
        item.put("criteria", "技术方案完整可行");
        item.put("kind", "scoring");
        item.put("maxScore", 10.0);
        item.put("minScore", 0.0);
        item.put("source", "human");
        Map<String, Object> gate = new LinkedHashMap<>();
        gate.put("clauseId", "G01");
        gate.put("text", "须具备独立法人资格");
        gate.put("category", "qualification");
        gate.put("source", "human");
        Map<String, Object> rubric = new LinkedHashMap<>();
        rubric.put("items", List.of(item));
        rubric.put("gateClauses", List.of(gate));
        rubric.put("source", BidEvalFlowDefinition.PROFILE_RUBRIC_EXTRACT);
        rubric.put("totalMaxScore", 10.0);
        rubric.put("confirmed", true);
        rubric.put("confirmedBy", "user_002");
        rubric.put("confirmedByName", "测试审批人");
        rubric.put("confirmedAt", "2026-12-19T10:05:00Z");
        Map<String, Object> point = new LinkedHashMap<>();
        point.put("pointId", "P01");
        point.put("text", "技术方案完整可行");
        point.put("category", "technical");
        Map<String, Object> tender = new LinkedHashMap<>();
        tender.put("documents", List.of(Map.of("documentId", TENDER_DOC, "filename", "招标文件.docx", "kind", "tender")));
        tender.put("tasks", List.of());
        tender.put("rubric", rubric);
        tender.put("requirements", List.of(point));
        return tender;
    }

    private static BidDocumentView tenderDoc() {
        return doc(TENDER_DOC, "招标文件.docx", "tender", null);
    }

    private static BidDocumentView bidDoc() {
        return doc(BID_DOC, "投标文件.docx", "bid", SUBJECT);
    }

    private static BidDocumentView doc(String id, String filename, String kind, String subject) {
        return new BidDocumentView(id, TENANT, PROJECT, filename, kind, subject, "V1.0",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document", 1000L,
                "hash_" + id, "key/" + id, "UPLOADED", "PARSED", 3, null,
                LocalDateTime.of(2026, 12, 19, 9, 0));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return value instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Object value) {
        return value instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
