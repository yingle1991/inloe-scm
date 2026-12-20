package com.inloe.poc.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.KnowledgeBaseListResponse;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.KnowledgeBaseView;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.QueryRequest;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.QueryResponse;
import com.inloe.poc.persistence.TaskPersistence;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;

class QianfanKnowledgeServiceTest {

    private static PilotUserPrincipal principal(String role) {
        return new PilotUserPrincipal("usr_test", "tester", "hash", "测试用户",
                "tenant_001", "project_001", role, true, (Instant) null);
    }

    private static QianfanKnowledgeProperties props(
            String projectId, String rerankModel, List<String> kbIds) {
        return new QianfanKnowledgeProperties("http://qf.example:9000", "ak", "sk",
                projectId, rerankModel, kbIds, 5);
    }

    @Test
    void listRejectsSubmittersAndUsesDefaultsForAnalysts() {
        QianfanKnowledgeClient client = mock(QianfanKnowledgeClient.class);
        TaskPersistence persistence = mock(TaskPersistence.class);
        QianfanKnowledgeService service = new QianfanKnowledgeService(
                client, props("proj-default", "rerank-v1", List.of("kb-1")), persistence);
        when(client.describeKnowledgeBases("proj-default", 1, 100)).thenReturn(
                new KnowledgeBaseListResponse("proj-default", 1, 100, 1,
                        List.of(new KnowledgeBaseView("kb-1", "制度库", "描述", "2026-07-14T09:51:15Z"))));

        assertThatThrownBy(() -> service.list(principal("SUBMITTER"), null, 1, 10))
                .isInstanceOf(AccessDeniedException.class);

        KnowledgeBaseListResponse response = service.list(principal("ANALYST"), null, 0, 500);

        assertThat(response.items()).hasSize(1);
        assertThat(response.items().get(0).id()).isEqualTo("kb-1");
        verify(client).describeKnowledgeBases("proj-default", 1, 100);
        verify(persistence, never()).recordAudit(anyString(), anyString(), anyString(),
                anyString(), anyString(), any());
    }

    @Test
    void listRequiresProjectIdWhenNeitherRequestNorDefaultConfigured() {
        QianfanKnowledgeService service = new QianfanKnowledgeService(
                mock(QianfanKnowledgeClient.class),
                props("", "rerank-v1", List.of("kb-1")),
                mock(TaskPersistence.class));

        assertThatThrownBy(() -> service.list(principal("ANALYST"), "  ", 1, 10))
                .isInstanceOfSatisfying(QianfanKnowledgeException.class, e -> {
                    assertThat(e.code()).isEqualTo(QianfanKnowledgeException.INVALID);
                    assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                });
    }

    @Test
    void queryAppliesDefaultsTruncatesQueryAndAuditsSuccess() {
        QianfanKnowledgeClient client = mock(QianfanKnowledgeClient.class);
        TaskPersistence persistence = mock(TaskPersistence.class);
        QianfanKnowledgeService service = new QianfanKnowledgeService(
                client, props("proj-default", "rerank-v1", List.of("kb-1", "kb-2")), persistence);
        when(client.queryKnowledge(any())).thenReturn(new QueryResponse(
                "proj-default", "hybrid", List.of("kb-1", "kb-2"), "rerank-v1", 1, List.of()));

        String longQuery = "甲".repeat(1500);
        QueryRequest request = new QueryRequest(null, longQuery, null, null, null, null,
                null, null, null, null, null, null);

        QueryResponse response = service.query(principal("ADMIN"), request);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> body = ArgumentCaptor.forClass(Map.class);
        verify(client).queryKnowledge(body.capture());
        Map<String, Object> sent = body.getValue();
        assertThat(sent.get("query")).asString().hasSize(1024);
        assertThat(sent.get("type")).isEqualTo("hybrid");
        assertThat(sent.get("knowledgebase_ids")).isEqualTo(List.of("kb-1", "kb-2"));
        assertThat(sent.get("rerankModelName")).isEqualTo("rerank-v1");
        assertThat(sent.get("top")).isEqualTo(6);
        assertThat(sent.get("skip")).isEqualTo(0);
        assertThat(sent.get("projectId")).isEqualTo("proj-default");
        assertThat(response.totalCount()).isEqualTo(1);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> detail = ArgumentCaptor.forClass(Map.class);
        verify(persistence).recordAudit(eq("tenant_001"), eq("usr_test"), eq("HUMAN"),
                eq("QIANFAN_KB_QUERY"), eq("qianfan-knowledge-base"), detail.capture());
        assertThat(detail.getValue()).containsEntry("result", "SUCCESS")
                .containsEntry("queryLength", 1024)
                .containsEntry("knowledgebaseIds", List.of("kb-1", "kb-2"))
                .containsEntry("top", 6)
                .containsEntry("chunkCount", 0)
                .doesNotContainKey("query");
    }

    @Test
    void queryPassesExplicitOverridesAndFilters() {
        QianfanKnowledgeClient client = mock(QianfanKnowledgeClient.class);
        TaskPersistence persistence = mock(TaskPersistence.class);
        QianfanKnowledgeService service = new QianfanKnowledgeService(
                client, props("proj-default", "rerank-v1", List.of("kb-1")), persistence);
        when(client.queryKnowledge(any())).thenReturn(new QueryResponse(
                "proj-x", "semantic", List.of("kb-x"), "rerank-x", 0, List.of()));

        Map<String, Object> filters = Map.of("condition", "and",
                "filters", List.of(Map.of("operator", "==", "field", "doc_id", "value", "doc-1")));
        Map<String, Object> pipeline = Map.of("pipeline", List.of(
                Map.of("name", "step1", "type", "elastic_search")));
        QueryRequest request = new QueryRequest("proj-x", " 合同付款风险 ", List.of("kb-x", "kb-x"),
                "semantic", 8, 2, 0.2, "rerank-x", filters, false, true, pipeline);

        service.query(principal("ANALYST"), request);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> body = ArgumentCaptor.forClass(Map.class);
        verify(client).queryKnowledge(body.capture());
        Map<String, Object> sent = body.getValue();
        assertThat(sent).containsEntry("query", "合同付款风险")
                .containsEntry("type", "semantic")
                .containsEntry("knowledgebase_ids", List.of("kb-x"))
                .containsEntry("rerankModelName", "rerank-x")
                .containsEntry("projectId", "proj-x")
                .containsEntry("top", 8)
                .containsEntry("skip", 2)
                .containsEntry("rank_score_threshold", 0.2)
                .containsEntry("metadata_filters", filters)
                .containsEntry("expand_chunk", false)
                .containsEntry("enable_cache", true)
                .containsEntry("pipeline_config", pipeline);
    }

    @Test
    void queryValidatesKnowledgebaseIdsRerankAndType() {
        QianfanKnowledgeClient client = mock(QianfanKnowledgeClient.class);
        QueryRequest minimal = new QueryRequest(null, "问题", null, null, null, null,
                null, null, null, null, null, null);

        QianfanKnowledgeService noKb = new QianfanKnowledgeService(client,
                props("proj-1", "rerank-v1", List.of()), mock(TaskPersistence.class));
        assertThatThrownBy(() -> noKb.query(principal("ANALYST"), minimal))
                .isInstanceOfSatisfying(QianfanKnowledgeException.class,
                        e -> assertThat(e.code()).isEqualTo(QianfanKnowledgeException.INVALID));

        QianfanKnowledgeService noRerank = new QianfanKnowledgeService(client,
                props("proj-1", "", List.of("kb-1")), mock(TaskPersistence.class));
        assertThatThrownBy(() -> noRerank.query(principal("ANALYST"), minimal))
                .isInstanceOfSatisfying(QianfanKnowledgeException.class, e -> {
                    assertThat(e.code()).isEqualTo(QianfanKnowledgeException.UNAVAILABLE);
                    assertThat(e.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                });

        QianfanKnowledgeService badType = new QianfanKnowledgeService(client,
                props("proj-1", "rerank-v1", List.of("kb-1")), mock(TaskPersistence.class));
        QueryRequest withBadType = new QueryRequest(null, "问题", null, "vector", null, null,
                null, null, null, null, null, null);
        assertThatThrownBy(() -> badType.query(principal("ANALYST"), withBadType))
                .isInstanceOfSatisfying(QianfanKnowledgeException.class,
                        e -> assertThat(e.code()).isEqualTo(QianfanKnowledgeException.INVALID));

        QueryRequest blankQuery = new QueryRequest(null, "   ", null, null, null, null,
                null, null, null, null, null, null);
        assertThatThrownBy(() -> badType.query(principal("ANALYST"), blankQuery))
                .isInstanceOfSatisfying(QianfanKnowledgeException.class,
                        e -> assertThat(e.code()).isEqualTo(QianfanKnowledgeException.INVALID));
    }

    @Test
    void queryAuditsFailureAndRethrows() {
        QianfanKnowledgeClient client = mock(QianfanKnowledgeClient.class);
        TaskPersistence persistence = mock(TaskPersistence.class);
        QianfanKnowledgeService service = new QianfanKnowledgeService(
                client, props("proj-1", "rerank-v1", List.of("kb-1")), persistence);
        when(client.queryKnowledge(any()))
                .thenThrow(QianfanKnowledgeException.timeout("千帆知识库请求超时（5s）"));
        QueryRequest request = new QueryRequest(null, "问题", null, null, null, null,
                null, null, null, null, null, null);

        assertThatThrownBy(() -> service.query(principal("ANALYST"), request))
                .isInstanceOfSatisfying(QianfanKnowledgeException.class,
                        e -> assertThat(e.code()).isEqualTo(QianfanKnowledgeException.TIMEOUT));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> detail = ArgumentCaptor.forClass(Map.class);
        verify(persistence).recordAudit(eq("tenant_001"), eq("usr_test"), eq("HUMAN"),
                eq("QIANFAN_KB_QUERY"), eq("qianfan-knowledge-base"), detail.capture());
        assertThat(detail.getValue()).containsEntry("result", "FAILED")
                .containsEntry("errorCode", QianfanKnowledgeException.TIMEOUT);
    }
}
