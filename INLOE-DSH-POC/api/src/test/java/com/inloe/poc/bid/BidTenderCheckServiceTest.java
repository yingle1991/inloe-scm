package com.inloe.poc.bid;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.inloe.poc.annotation.AnnotationStore;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.web.ApiDtos;
import com.inloe.poc.web.TaskService;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class BidTenderCheckServiceTest {

    private final BidDocumentRepository documents = mock(BidDocumentRepository.class);
    private final BidDocumentTaskRepository documentTasks = mock(BidDocumentTaskRepository.class);
    private final AnnotationStore annotations = mock(AnnotationStore.class);
    private final TaskService taskService = mock(TaskService.class);
    private final BidTenderCheckService service = new BidTenderCheckService(
            documents, documentTasks, annotations, taskService);

    @Test
    void viewReturnsNoDocumentWhenProjectHasNoTender() {
        when(documents.list("t1", "p1", "tender", null, 50)).thenReturn(List.of());
        when(annotations.resolveForTask("t1", "p1", null, null, null)).thenReturn(snapshot("ann_1", 2, 3));

        Map<String, Object> view = service.view("t1", "p1", null);

        assertThat(view.get("state")).isEqualTo("NO_DOCUMENT");
        assertThat(view.get("selectedDocument")).isNull();
        assertThat(mapList(view.get("documents"))).isEmpty();
    }

    @Test
    void viewRequiresEnabledChecklist() {
        when(documents.list("t1", "p1", "tender", null, 50)).thenReturn(List.of(tender("doc_1")));
        when(annotations.resolveForTask("t1", "p1", null, null, null)).thenReturn(null);
        when(documentTasks.latestForTenderCheck("t1", "p1", List.of("doc_1"))).thenReturn(Map.of());

        Map<String, Object> view = service.view("t1", "p1", "doc_1");

        assertThat(view.get("state")).isEqualTo("NO_CHECKLIST");
        assertThat(view.get("checklist")).isNull();
        assertThat(view.get("selectedDocument")).isNotNull();
    }

    @Test
    void viewNeedsRunWhenCompletedTaskHasNoCurrentChecklistFindings() {
        when(documents.list("t1", "p1", "tender", null, 50)).thenReturn(List.of(tender("doc_1")));
        when(annotations.resolveForTask("t1", "p1", null, null, null)).thenReturn(snapshot("ann_1", 2, 3));
        when(annotations.get("t1", "ann_1")).thenReturn(Map.of("name", "企业负面清单"));
        when(documentTasks.latestForTenderCheck("t1", "p1", List.of("doc_1"))).thenReturn(Map.of("doc_1",
                Map.of("taskId", "task_1", "state", "COMPLETED",
                        "result", Map.of("checklist", Map.of("profileId", "ann_old", "version", 1)))));

        Map<String, Object> view = service.view("t1", "p1", "doc_1");

        assertThat(view.get("state")).isEqualTo("NEED_RUN");
        assertThat(String.valueOf(view.get("stateMessage"))).contains("重新检查");
        assertThat(view.get("ready")).isEqualTo(false);
    }

    @Test
    void viewReportsRunningAndFailedLatestTasks() {
        when(documents.list("t1", "p1", "tender", null, 50)).thenReturn(List.of(tender("doc_1")));
        when(annotations.resolveForTask("t1", "p1", null, null, null)).thenReturn(snapshot("ann_1", 2, 3));
        when(annotations.get("t1", "ann_1")).thenReturn(Map.of("name", "企业负面清单"));

        when(documentTasks.latestForTenderCheck("t1", "p1", List.of("doc_1")))
                .thenReturn(Map.of("doc_1", Map.of("taskId", "task_1", "state", "RUNNING")));
        assertThat(service.view("t1", "p1", "doc_1").get("state")).isEqualTo("RUNNING");

        when(documentTasks.latestForTenderCheck("t1", "p1", List.of("doc_1")))
                .thenReturn(Map.of("doc_1", Map.of("taskId", "task_1", "state", "FAILED",
                        "errorCode", "MODEL_TIMEOUT")));
        Map<String, Object> failed = service.view("t1", "p1", "doc_1");
        assertThat(failed.get("state")).isEqualTo("FAILED");
        assertThat(String.valueOf(failed.get("stateMessage"))).contains("MODEL_TIMEOUT");
    }

    @Test
    void viewAggregatesViolationsUnjudgedAndConclusion() {
        when(documents.list("t1", "p1", "tender", null, 50)).thenReturn(List.of(tender("doc_1")));
        when(annotations.resolveForTask("t1", "p1", null, null, null)).thenReturn(snapshot("ann_1", 2, 3));
        when(annotations.get("t1", "ann_1")).thenReturn(Map.of("name", "采购文件审核负面清单"));
        Map<String, Object> checklistResult = new LinkedHashMap<>();
        checklistResult.put("profileId", "ann_1");
        checklistResult.put("version", 2);
        checklistResult.put("findings", List.of(
                finding("itm_1", "风险-倾向性/排他性", "风险-01", "🔴致命",
                        "不得设置特定品牌；判定：使用特定品牌条款；依据：《招标投标法实施条例》第三十二条；整改：删除品牌指定",
                        "hit", "指定品牌A", Map.of("section", "第一章", "page", "12", "quote", "必须采用品牌A")),
                finding("itm_2", "合规-保证金", "合规-02", "🟠严重",
                        "投标保证金不得超过估算价2%", "unjudged", "原文未说明比例", null),
                finding("itm_3", "完整性-项目名称", "完整性-01", "🟡一般",
                        "是否载明项目名称", "miss", "已载明", null)));
        when(documentTasks.latestForTenderCheck("t1", "p1", List.of("doc_1"))).thenReturn(Map.of("doc_1",
                Map.of("taskId", "task_1", "state", "COMPLETED",
                        "result", Map.of("checklist", checklistResult, "logicIssues", List.of()))));

        Map<String, Object> view = service.view("t1", "p1", "doc_1");

        assertThat(view.get("state")).isEqualTo("READY");
        assertThat(view.get("ready")).isEqualTo(true);
        Map<String, Object> conclusion = map(view.get("conclusion"));
        assertThat(conclusion.get("code")).isEqualTo("FAIL");
        assertThat(conclusion.get("label")).isEqualTo("不通过");
        assertThat(conclusion.get("tone")).isEqualTo("bad");
        assertThat(String.valueOf(conclusion.get("message")))
                .contains("存在 1 项致命/严重违规").contains("另有 1 条未判定");
        Map<String, Object> summary = map(view.get("summary"));
        assertThat(summary.get("total")).isEqualTo(3);
        assertThat(summary.get("violations")).isEqualTo(1);
        assertThat(summary.get("unjudged")).isEqualTo(1);
        assertThat(summary.get("compliant")).isEqualTo(1);
        assertThat(summary.get("judged")).isEqualTo(2);

        List<Map<String, Object>> violations = mapList(view.get("violations"));
        assertThat(violations).hasSize(1);
        Map<String, Object> violation = violations.get(0);
        assertThat(violation.get("severity")).isEqualTo("BLOCKER");
        assertThat(violation.get("issue")).isEqualTo("不得设置特定品牌");
        assertThat(String.valueOf(violation.get("basis"))).contains("使用特定品牌条款").contains("招标投标法实施条例");
        assertThat(violation.get("advice")).isEqualTo("整改：删除品牌指定");
        assertThat(String.valueOf(violation.get("evidenceText"))).contains("第一章").contains("P12").contains("必须采用品牌A");
        assertThat(mapList(view.get("unjudged"))).hasSize(1);
        assertThat(mapList(view.get("compliant"))).hasSize(1);
        assertThat(mapList(view.get("byCategory"))).hasSize(3);
    }

    @Test
    void viewExposesTenderProfileAndExcludesSkippedChecklistItems() {
        when(documents.list("t1", "p1", "tender", null, 50)).thenReturn(List.of(tender("doc_1")));
        when(annotations.resolveForTask("t1", "p1", null, null, null)).thenReturn(snapshot("ann_1", 2, 4));
        when(annotations.get("t1", "ann_1")).thenReturn(Map.of("name", "采购文件审核负面清单"));
        Map<String, Object> checklistResult = new LinkedHashMap<>();
        checklistResult.put("profileId", "ann_1");
        checklistResult.put("version", 2);
        checklistResult.put("total", 3);
        checklistResult.put("sourceTotal", 4);
        checklistResult.put("skipped", 1);
        checklistResult.put("skippedItemIds", List.of("itm_4"));
        checklistResult.put("tenderProfile", Map.of(
                "tenderType", "公开招标",
                "procurementCategory", "服务",
                "evaluationMethod", "综合评分法",
                "matchingBasis", "按公开招标服务类项目匹配清单"));
        checklistResult.put("findings", List.of(
                finding("itm_1", "风险-倾向性/排他性", "风险-01", "🔴致命",
                        "不得设置特定品牌", "hit", "指定品牌A", null),
                finding("itm_2", "合规-保证金", "合规-02", "🟠严重",
                        "投标保证金不得超过估算价2%", "miss", "", null),
                finding("itm_3", "完整性-项目名称", "完整性-01", "🟡一般",
                        "是否载明项目名称", "miss", "已载明", null)));
        when(documentTasks.latestForTenderCheck("t1", "p1", List.of("doc_1"))).thenReturn(Map.of("doc_1",
                Map.of("taskId", "task_1", "state", "COMPLETED",
                        "result", Map.of("checklist", checklistResult, "logicIssues", List.of()))));

        Map<String, Object> view = service.view("t1", "p1", "doc_1");

        assertThat(view.get("state")).isEqualTo("READY");
        Map<String, Object> summary = map(view.get("summary"));
        assertThat(summary.get("total")).isEqualTo(3);
        assertThat(summary.get("matched")).isEqualTo(3);
        assertThat(summary.get("skipped")).isEqualTo(1);
        assertThat(summary.get("sourceTotal")).isEqualTo(4);
        assertThat(summary.get("compliant")).isEqualTo(2);
        assertThat(summary.get("unjudged")).isEqualTo(0);
        Map<String, Object> tenderProfile = map(view.get("tenderProfile"));
        assertThat(tenderProfile.get("tenderType")).isEqualTo("公开招标");
        assertThat(tenderProfile.get("procurementCategory")).isEqualTo("服务");
        assertThat(tenderProfile.get("matchingBasis")).isEqualTo("按公开招标服务类项目匹配清单");
        List<Map<String, Object>> skippedItems = mapList(view.get("skippedItems"));
        assertThat(skippedItems).hasSize(1);
        assertThat(skippedItems.get(0).get("itemId")).isEqualTo("itm_4");
    }

    @Test
    void viewAcceptsAllSkippedChecklistAndKeepsSkippedItemsOutOfFindings() {
        when(documents.list("t1", "p1", "tender", null, 50)).thenReturn(List.of(tender("doc_1")));
        when(annotations.resolveForTask("t1", "p1", null, null, null)).thenReturn(snapshot("ann_1", 2, 2));
        when(annotations.get("t1", "ann_1")).thenReturn(Map.of("name", "清单"));
        Map<String, Object> skippedResult = new LinkedHashMap<>();
        skippedResult.put("profileId", "ann_1");
        skippedResult.put("version", 2);
        skippedResult.put("total", 0);
        skippedResult.put("sourceTotal", 2);
        skippedResult.put("skipped", 2);
        skippedResult.put("skippedItemIds", List.of("itm_1", "itm_2"));
        skippedResult.put("findings", List.of());
        when(documentTasks.latestForTenderCheck("t1", "p1", List.of("doc_1"))).thenReturn(Map.of("doc_1",
                Map.of("taskId", "task_1", "state", "COMPLETED",
                        "result", Map.of("checklist", skippedResult, "logicIssues", List.of()))));

        Map<String, Object> view = service.view("t1", "p1", "doc_1");

        assertThat(view.get("state")).isEqualTo("READY");
        Map<String, Object> summary = map(view.get("summary"));
        assertThat(summary.get("total")).isEqualTo(0);
        assertThat(summary.get("matched")).isEqualTo(0);
        assertThat(summary.get("skipped")).isEqualTo(2);
        assertThat(summary.get("sourceTotal")).isEqualTo(2);
        assertThat(mapList(view.get("findings"))).isEmpty();
        assertThat(mapList(view.get("skippedItems"))).hasSize(2);
        assertThat(map(view.get("conclusion")).get("code")).isEqualTo("REVIEW");
    }

    @Test
    void viewWarnsForMediumViolationAndReviewsOnlyUnjudged() {
        when(documents.list("t1", "p1", "tender", null, 50)).thenReturn(List.of(tender("doc_1")));
        when(annotations.resolveForTask("t1", "p1", null, null, null)).thenReturn(snapshot("ann_1", 2, 3));
        when(annotations.get("t1", "ann_1")).thenReturn(Map.of("name", "清单"));

        Map<String, Object> medium = new LinkedHashMap<>();
        medium.put("profileId", "ann_1");
        medium.put("version", 2);
        medium.put("findings", List.of(
                finding("itm_1", "风险-01", "风险-01", "🟡一般", "建议明确付款方式", "hit", "未明确", null)));
        when(documentTasks.latestForTenderCheck("t1", "p1", List.of("doc_1"))).thenReturn(Map.of("doc_1",
                Map.of("taskId", "task_1", "state", "COMPLETED",
                        "result", Map.of("checklist", medium, "logicIssues", List.of()))));
        assertThat(map(service.view("t1", "p1", "doc_1").get("conclusion")).get("code")).isEqualTo("WARN");

        Map<String, Object> review = new LinkedHashMap<>();
        review.put("profileId", "ann_1");
        review.put("version", 2);
        review.put("findings", List.of(
                finding("itm_1", "合规-01", "合规-01", "🟢建议", "核查资质", "unjudged", "缺章节", null)));
        when(documentTasks.latestForTenderCheck("t1", "p1", List.of("doc_1"))).thenReturn(Map.of("doc_1",
                Map.of("taskId", "task_1", "state", "COMPLETED",
                        "result", Map.of("checklist", review, "logicIssues", List.of()))));
        assertThat(map(service.view("t1", "p1", "doc_1").get("conclusion")).get("code")).isEqualTo("REVIEW");

        Map<String, Object> pass = new LinkedHashMap<>();
        pass.put("profileId", "ann_1");
        pass.put("version", 2);
        pass.put("findings", List.of(
                finding("itm_1", "合规-01", "合规-01", "🟢建议", "核查资质", "miss", "已核查", null)));
        when(documentTasks.latestForTenderCheck("t1", "p1", List.of("doc_1"))).thenReturn(Map.of("doc_1",
                Map.of("taskId", "task_1", "state", "COMPLETED",
                        "result", Map.of("checklist", pass, "logicIssues", List.of()))));
        assertThat(map(service.view("t1", "p1", "doc_1").get("conclusion")).get("code")).isEqualTo("PASS");
    }

    @Test
    void viewNeedsRunWhenLegacyResultLacksGeneralLogicIssues() {
        when(documents.list("t1", "p1", "tender", null, 50)).thenReturn(List.of(tender("doc_1")));
        when(annotations.resolveForTask("t1", "p1", null, null, null)).thenReturn(snapshot("ann_1", 2, 3));
        when(annotations.get("t1", "ann_1")).thenReturn(Map.of("name", "清单"));
        Map<String, Object> checklistResult = new LinkedHashMap<>();
        checklistResult.put("profileId", "ann_1");
        checklistResult.put("version", 2);
        checklistResult.put("findings", List.of(
                finding("itm_1", "合规-01", "合规-01", "🟢建议", "核查资质", "miss", "已核查", null)));
        when(documentTasks.latestForTenderCheck("t1", "p1", List.of("doc_1"))).thenReturn(Map.of("doc_1",
                Map.of("taskId", "task_1", "state", "COMPLETED",
                        "result", Map.of("checklist", checklistResult))));

        Map<String, Object> view = service.view("t1", "p1", "doc_1");

        assertThat(view.get("state")).isEqualTo("NEED_RUN");
        assertThat(String.valueOf(view.get("stateMessage"))).contains("一般逻辑校验").contains("重新检查");
        assertThat(view.get("ready")).isEqualTo(false);
    }

    @Test
    void viewAggregatesLogicIssuesAndFailsOnSevereGeneralLogicIssue() {
        when(documents.list("t1", "p1", "tender", null, 50)).thenReturn(List.of(tender("doc_1")));
        when(annotations.resolveForTask("t1", "p1", null, null, null)).thenReturn(snapshot("ann_1", 2, 3));
        when(annotations.get("t1", "ann_1")).thenReturn(Map.of("name", "清单"));
        Map<String, Object> checklistResult = new LinkedHashMap<>();
        checklistResult.put("profileId", "ann_1");
        checklistResult.put("version", 2);
        checklistResult.put("findings", List.of(
                finding("itm_1", "合规-01", "合规-01", "🟢建议", "核查资质", "miss", "已核查", null)));
        List<Map<String, Object>> logicIssues = List.of(
                Map.of(
                        "id", "L2",
                        "type", "前后矛盾",
                        "severity", "🟡一般",
                        "title", "工期前后不一致",
                        "description", "投标人须知写30日历天，合同条款写60日历天",
                        "basis", "同一事项前后应一致",
                        "suggestion", "统一工期表述",
                        "evidence", List.of(
                                Map.of("section", "投标人须知", "page", "5", "quote", "工期30日历天"),
                                Map.of("section", "合同条款", "page", "25", "quote", "工期60日历天"))),
                Map.of(
                        "id", "L1",
                        "type", "分值合计",
                        "severity", "🟠严重",
                        "title", "商务分与技术分合计不足100分",
                        "description", "商务分30分、技术分50分，合计80分，与总分100分差20分",
                        "basis", "各分项满分之和应等于总分100分",
                        "suggestion", "核对并补足分值",
                        "evidence", List.of(
                                Map.of("section", "第三章 评分办法", "page", "18", "quote", "商务分30分、技术分50分，满分100分"))));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("checklist", checklistResult);
        result.put("logicIssues", logicIssues);
        when(documentTasks.latestForTenderCheck("t1", "p1", List.of("doc_1"))).thenReturn(Map.of("doc_1",
                Map.of("taskId", "task_1", "state", "COMPLETED", "result", result)));

        Map<String, Object> view = service.view("t1", "p1", "doc_1");

        assertThat(view.get("state")).isEqualTo("READY");
        Map<String, Object> conclusion = map(view.get("conclusion"));
        assertThat(conclusion.get("code")).isEqualTo("FAIL");
        assertThat(conclusion.get("label")).isEqualTo("不通过");
        assertThat(String.valueOf(conclusion.get("message")))
                .contains("1 项致命/严重一般逻辑问题（致命 0、严重 1）");
        List<Map<String, Object>> logic = mapList(view.get("logicIssues"));
        assertThat(logic).hasSize(2);
        assertThat(logic.get(0).get("issueId")).isEqualTo("L1");
        assertThat(logic.get(0).get("type")).isEqualTo("分值合计");
        assertThat(logic.get(0).get("severity")).isEqualTo("HIGH");
        assertThat(logic.get(0).get("severityLabel")).isEqualTo("🟠 严重");
        assertThat(String.valueOf(logic.get(0).get("evidenceText")))
                .contains("第三章 评分办法").contains("P18").contains("满分100分");
        assertThat(mapList(logic.get(1).get("evidence"))).hasSize(2);

        Map<String, Object> logicSummary = map(view.get("logicSummary"));
        assertThat(logicSummary.get("total")).isEqualTo(2);
        assertThat(logicSummary.get("high")).isEqualTo(1);
        assertThat(logicSummary.get("medium")).isEqualTo(1);
        Map<String, Object> summary = map(view.get("summary"));
        assertThat(summary.get("logicTotal")).isEqualTo(2);
        assertThat(summary.get("logicHigh")).isEqualTo(1);
        assertThat(summary.get("logicMedium")).isEqualTo(1);
        assertThat(summary.get("violations")).isEqualTo(0);
    }

    @Test
    void viewWarnsOnMediumLogicIssueAndPassesWhenLogicEmpty() {
        when(documents.list("t1", "p1", "tender", null, 50)).thenReturn(List.of(tender("doc_1")));
        when(annotations.resolveForTask("t1", "p1", null, null, null)).thenReturn(snapshot("ann_1", 2, 3));
        when(annotations.get("t1", "ann_1")).thenReturn(Map.of("name", "清单"));
        Map<String, Object> checklistResult = new LinkedHashMap<>();
        checklistResult.put("profileId", "ann_1");
        checklistResult.put("version", 2);
        checklistResult.put("findings", List.of(
                finding("itm_1", "合规-01", "合规-01", "🟢建议", "核查资质", "miss", "已核查", null)));

        Map<String, Object> withMedium = new LinkedHashMap<>();
        withMedium.put("checklist", checklistResult);
        withMedium.put("logicIssues", List.of(Map.of(
                "type", "引用定义",
                "severity", "🟡一般",
                "title", "附件章节引用错误",
                "description", "正文引用第六章评分表，实际附件只有五章")));
        when(documentTasks.latestForTenderCheck("t1", "p1", List.of("doc_1"))).thenReturn(Map.of("doc_1",
                Map.of("taskId", "task_1", "state", "COMPLETED", "result", withMedium)));
        Map<String, Object> warnView = service.view("t1", "p1", "doc_1");
        assertThat(map(warnView.get("conclusion")).get("code")).isEqualTo("WARN");
        assertThat(String.valueOf(map(warnView.get("conclusion")).get("message")))
                .contains("1 项一般逻辑问题");

        Map<String, Object> withoutLogic = new LinkedHashMap<>();
        withoutLogic.put("checklist", checklistResult);
        withoutLogic.put("logicIssues", List.of());
        when(documentTasks.latestForTenderCheck("t1", "p1", List.of("doc_1"))).thenReturn(Map.of("doc_1",
                Map.of("taskId", "task_1", "state", "COMPLETED", "result", withoutLogic)));
        Map<String, Object> passView = service.view("t1", "p1", "doc_1");
        assertThat(map(passView.get("conclusion")).get("code")).isEqualTo("PASS");
        assertThat(mapList(passView.get("logicIssues"))).isEmpty();
        assertThat(map(passView.get("logicSummary")).get("total")).isEqualTo(0);
    }

    @Test
    void startCreatesLightweightTenderCheckTaskWithChecklistVersion() {
        when(documents.findInTenant("t1", "doc_1")).thenReturn(Optional.of(tender("doc_1")));
        when(annotations.resolveForTask("t1", "p1", null, null, null)).thenReturn(snapshot("ann_1", 2, 3));
        when(taskService.create(any(), any())).thenReturn(Map.of("taskId", "task_new"));

        Map<String, Object> result = service.start("t1", "p1", "doc_1", subtitleUser());

        assertThat(result).containsEntry("taskId", "task_new")
                .containsEntry("documentId", "doc_1")
                .containsEntry("profileId", "ann_1")
                .containsEntry("version", 2);
        ArgumentCaptor<ApiDtos.CreateTaskRequest> captor = ArgumentCaptor.forClass(ApiDtos.CreateTaskRequest.class);
        verify(taskService).create(captor.capture(), any());
        ApiDtos.CreateTaskRequest request = captor.getValue();
        assertThat(request.tenantId()).isEqualTo("t1");
        assertThat(request.projectId()).isEqualTo("p1");
        assertThat(request.taskType()).isEqualTo("BID_TENDER_CHECK");
        assertThat(request.agentProfile()).isEqualTo("bid-analysis");
        assertThat(request.input().documentId()).isEqualTo("doc_1");
        assertThat(request.input().fileIds()).containsExactly("doc_1");
        assertThat(request.input().requirements()).contains("一般逻辑");
        assertThat(request.context().checklistProfileId()).isEqualTo("ann_1");
        assertThat(request.context().checklistVersion()).isEqualTo(2);
    }

    @Test
    void viewDefaultsToLatestTenderDocumentWhenNotSpecified() {
        when(documents.list("t1", "p1", "tender", null, 50))
                .thenReturn(List.of(tender("doc_new"), tender("doc_old")));
        when(annotations.resolveForTask("t1", "p1", null, null, null)).thenReturn(null);
        when(documentTasks.latestForTenderCheck("t1", "p1", List.of("doc_new", "doc_old")))
                .thenReturn(Map.of());

        Map<String, Object> view = service.view("t1", "p1", null);

        assertThat(view.get("state")).isEqualTo("NO_CHECKLIST");
        assertThat(map(view.get("selectedDocument")).get("documentId")).isEqualTo("doc_new");
    }

    @Test
    void viewDefaultsToLatestAndReportsUnparsedDocument() {
        when(documents.list("t1", "p1", "tender", null, 50)).thenReturn(List.of(
                new BidDocumentView("doc_new", "t1", "p1", "招标文件.pdf", "tender", null, "V2.0",
                        "application/pdf", 100L, "hash", "key", "READY", "PARSING", 0, null,
                        LocalDateTime.of(2026, 12, 31, 9, 0)),
                tender("doc_old")));

        Map<String, Object> view = service.view("t1", "p1", null);

        assertThat(view.get("state")).isEqualTo("DOCUMENT_NOT_PARSED");
        assertThat(map(view.get("selectedDocument")).get("documentId")).isEqualTo("doc_new");
    }

    @Test
    void viewRejectsRequestedDocumentOutsideProject() {
        when(documents.list("t1", "p1", "tender", null, 50)).thenReturn(List.of(tender("doc_1")));

        assertThatThrownBy(() -> service.view("t1", "p1", "doc_x"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不在当前项目");
    }

    @Test
    void startRejectsUnparsedOrForeignDocument() {
        when(documents.findInTenant("t1", "doc_1")).thenReturn(Optional.of(new BidDocumentView(
                "doc_1", "t1", "p1", "招标文件.pdf", "tender", null, "V1.0", "application/pdf",
                100L, "hash", "key", "READY", "FAILED", 0, null, LocalDateTime.now())));
        assertThatThrownBy(() -> service.start("t1", "p1", "doc_1", subtitleUser()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("解析");
        verify(taskService, never()).create(any(), any());

        when(documents.findInTenant("t1", "doc_2")).thenReturn(Optional.of(new BidDocumentView(
                "doc_2", "t1", "p_other", "招标文件.pdf", "tender", null, "V1.0", "application/pdf",
                100L, "hash", "key", "READY", "PARSED", 1, null, LocalDateTime.now())));
        assertThatThrownBy(() -> service.start("t1", "p1", "doc_2", subtitleUser()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不属于当前项目");
    }

    private static BidDocumentView tender(String id) {
        return new BidDocumentView(id, "t1", "p1", "招标文件.pdf", "tender", null, "V1.0",
                "application/pdf", 100L, "hash", "key", "READY", "PARSED", 10, null,
                LocalDateTime.of(2026, 12, 1, 9, 0));
    }

    private static Map<String, Object> snapshot(String profileId, int version, int items) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("profileId", profileId);
        snapshot.put("version", version);
        snapshot.put("matchedBy", "DEFAULT");
        snapshot.put("items", java.util.stream.IntStream.rangeClosed(1, items)
                .mapToObj(i -> Map.<String, Object>of("itemId", "itm_" + i, "clause", "C-" + i))
                .toList());
        return snapshot;
    }

    private static Map<String, Object> finding(String itemId, String group, String clause,
            String consequence, String content, String verdict, String note, Map<String, Object> evidence) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("itemId", itemId);
        row.put("group", group);
        row.put("clause", clause);
        row.put("consequence", consequence);
        row.put("content", content);
        row.put("verdict", verdict);
        row.put("note", note);
        if (evidence != null) {
            row.put("evidence", evidence);
        }
        return row;
    }

    private static PilotUserPrincipal subtitleUser() {
        return new PilotUserPrincipal("u_1", "submitter", "hash", "提交人", "t1",
                "p1", "SUBMITTER", true, null);
    }

    private static Map<String, Object> map(Object value) {
        if (value instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            m.forEach((k, v) -> out.put(String.valueOf(k), v));
            return out;
        }
        return Map.of();
    }

    private static List<Map<String, Object>> mapList(Object value) {
        if (value instanceof List<?> list) {
            return list.stream().filter(Map.class::isInstance).map(BidTenderCheckServiceTest::map).toList();
        }
        return List.of();
    }
}
