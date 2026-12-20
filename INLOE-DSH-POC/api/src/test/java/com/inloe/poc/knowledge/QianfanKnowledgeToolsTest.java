package com.inloe.poc.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.bid.tools.BidTool;
import com.inloe.poc.bid.tools.BidToolContext;
import com.inloe.poc.bid.tools.BidToolDispatcher;
import com.inloe.poc.bid.tools.BidToolException;
import com.inloe.poc.bid.tools.BidToolLevel;
import com.inloe.poc.bid.tools.BidToolRegistry;
import com.inloe.poc.bid.tools.BidToolValidator;
import com.inloe.poc.bid.tools.InternalTokenService;
import com.inloe.poc.config.InternalApiProperties;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.KnowledgeBaseListResponse;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.KnowledgeBaseView;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.KnowledgeChunk;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.QueryResponse;
import com.inloe.poc.persistence.TaskPersistence;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class QianfanKnowledgeToolsTest {

    private final QianfanKnowledgeClient client = mock(QianfanKnowledgeClient.class);
    private final TaskPersistence persistence = mock(TaskPersistence.class);
    private final QianfanKnowledgeService service = new QianfanKnowledgeService(client,
            new QianfanKnowledgeProperties("http://qf.example:9000", "ak", "sk",
                    "proj-default", "rerank-v1", List.of("kb-default"), 5),
            persistence);
    private final QianfanKnowledgeListTool listTool = new QianfanKnowledgeListTool(service);
    private final QianfanKnowledgeQueryTool queryTool = new QianfanKnowledgeQueryTool(service);
    private final BidToolContext context =
            new BidToolContext("tenant_001", "project_001", "task_001", "viewer");

    @Test
    void registersTwoReadOnlyTools() {
        BidToolRegistry registry = new BidToolRegistry(new ArrayList<BidTool>(List.of(listTool, queryTool)));

        Map<String, Object> schema = registry.schema();
        assertThat(schema.get("toolCount")).isEqualTo(2);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> tools = (List<Map<String, Object>>) schema.get("tools");
        assertThat(tools).extracting(t -> t.get("name"))
                .containsExactly("inloe_kb_list", "inloe_kb_query");
        assertThat(List.of(listTool, queryTool)).allSatisfy(tool -> {
            assertThat(tool.spec().level()).isEqualTo(BidToolLevel.T1);
            assertThat(tool.spec().level().minRole()).isEqualTo("viewer");
        });
    }

    @Test
    void listUsesConfiguredProjectAndPaginationDefaults() {
        when(client.describeKnowledgeBases("proj-default", 1, 10)).thenReturn(
                new KnowledgeBaseListResponse("proj-default", 1, 10, 1,
                        List.of(new KnowledgeBaseView("kb-1", "招采问答知识库", "制度问答", "2026-07-14T09:51:15Z"))));

        Map<String, Object> result = listTool.execute(context, Map.of());

        assertThat(result).containsEntry("source", "qianfan-knowledge-base")
                .containsEntry("projectId", "proj-default")
                .containsEntry("pageNo", 1)
                .containsEntry("pageSize", 10)
                .containsEntry("total", 1);
        assertThat(result.get("items")).asList().hasSize(1);
        @SuppressWarnings("unchecked")
        Map<String, Object> item = ((List<Map<String, Object>>) result.get("items")).get(0);
        assertThat(item).containsEntry("id", "kb-1").containsEntry("name", "招采问答知识库");
        verify(client).describeKnowledgeBases("proj-default", 1, 10);
    }

    @Test
    void queryNormalizesParamsAndAuditsAsAgentWithoutQueryText() {
        when(client.queryKnowledge(any())).thenReturn(new QueryResponse(
                "proj-default", "semantic", List.of("kb-1", "kb-2"), "rerank-v1", 1,
                List.of(new KnowledgeChunk("chunk-1", "kb-1", "doc-1", "招标文件.pdf", "paragraph",
                        "投标保证金不得超过预算金额的 2%", 12.0, 0.88, 3, Map.of("page_nums", List.of(2)),
                        Map.of("page_num", List.of(2)), List.of(), "2026-12-19T00:00:00Z",
                        "2026-12-19T00:00:01Z"))));

        Map<String, Object> result = queryTool.execute(context, Map.of(
                "query", "  投标保证金比例  ",
                "knowledgebaseIds", "kb-1, kb-2",
                "type", "semantic",
                "top", 3,
                "skip", 1));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> body = ArgumentCaptor.forClass(Map.class);
        verify(client).queryKnowledge(body.capture());
        assertThat(body.getValue()).containsEntry("query", "投标保证金比例")
                .containsEntry("knowledgebase_ids", List.of("kb-1", "kb-2"))
                .containsEntry("type", "semantic")
                .containsEntry("top", 3)
                .containsEntry("skip", 1)
                .containsEntry("projectId", "proj-default")
                .containsEntry("rerankModelName", "rerank-v1");

        assertThat(result).containsEntry("source", "qianfan-knowledge-base")
                .containsEntry("totalCount", 1)
                .containsEntry("type", "semantic");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> chunks = (List<Map<String, Object>>) result.get("chunks");
        assertThat(chunks).hasSize(1);
        assertThat(chunks.get(0)).containsEntry("chunkId", "chunk-1")
                .containsEntry("documentName", "招标文件.pdf")
                .containsEntry("content", "投标保证金不得超过预算金额的 2%");

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> detail = ArgumentCaptor.forClass(Map.class);
        verify(persistence).recordAudit(eq("tenant_001"), eq("task_001"), eq("AGENT"),
                eq("QIANFAN_KB_QUERY"), eq("qianfan-knowledge-base"), detail.capture());
        assertThat(detail.getValue()).containsEntry("result", "SUCCESS")
                .containsEntry("queryLength", 7)
                .containsEntry("knowledgebaseIds", List.of("kb-1", "kb-2"))
                .containsEntry("top", 3)
                .containsEntry("chunkCount", 1)
                .doesNotContainKey("query");
    }

    @Test
    void queryDropsChildrenAndBulkyMetaToKeepToolResultSmall() {
        when(client.queryKnowledge(any())).thenReturn(new QueryResponse(
                "proj-default", "hybrid", List.of("kb-1"), "rerank-v1", 1,
                List.of(new KnowledgeChunk("chunk-1", "kb-1", "doc-1", "经营月报.md", "paragraph",
                        "收入同比增长", 12.0, 0.88, 3,
                        Map.of("title", "经营月报", "page_nums", List.of(2),
                                "coord", List.of(1, 2, 3, 4), "right_neighbors", List.of("x", "y")),
                        Map.of("page_num", List.of(2)),
                        List.of(Map.of("chunk_id", "child-1", "content", "子切片")),
                        "2026-12-19T00:00:00Z", "2026-12-19T00:00:01Z"))));

        Map<String, Object> result = queryTool.execute(context, Map.of("query", "收入"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> chunks = (List<Map<String, Object>>) result.get("chunks");
        assertThat(chunks).hasSize(1);
        Map<String, Object> chunk = chunks.get(0);
        assertThat(chunk).doesNotContainKey("children")
                .containsEntry("chunkId", "chunk-1")
                .containsEntry("documentName", "经营月报.md")
                .containsEntry("content", "收入同比增长");
        @SuppressWarnings("unchecked")
        Map<String, Object> meta = (Map<String, Object>) chunk.get("meta");
        assertThat(meta).containsOnlyKeys("title", "page_nums");
    }

    @Test
    void validatesBoundsAndMapsQianfanErrorsToToolExceptions() {
        assertThatThrownBy(() -> queryTool.execute(context, Map.of("query", "x", "top", 11)))
                .isInstanceOfSatisfying(BidToolException.class, e -> {
                    assertThat(e.code()).isEqualTo(BidToolException.PARAM_INVALID);
                    assertThat(e.status()).isEqualTo(400);
                });
        assertThatThrownBy(() -> queryTool.execute(context, Map.of("query", "x", "skip", -1)))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARAM_INVALID));
        String manyIds = java.util.stream.IntStream.rangeClosed(1, 51)
                .mapToObj(i -> "kb-" + i)
                .collect(java.util.stream.Collectors.joining(","));
        assertThatThrownBy(() -> queryTool.execute(context,
                        Map.of("query", "x", "knowledgebaseIds", manyIds)))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARAM_INVALID));

        when(client.queryKnowledge(any()))
                .thenThrow(QianfanKnowledgeException.timeout("千帆知识库请求超时（5s）"));
        assertThatThrownBy(() -> queryTool.execute(context, Map.of("query", "x")))
                .isInstanceOfSatisfying(BidToolException.class, e -> {
                    assertThat(e.code()).isEqualTo(QianfanKnowledgeException.TIMEOUT);
                    assertThat(e.status()).isEqualTo(504);
                });
    }

    @Test
    void dispatcherAllowsViewerAndAuditsInvocationWithoutParamValues() {
        when(client.queryKnowledge(any())).thenReturn(new QueryResponse(
                "proj-default", "hybrid", List.of("kb-default"), "rerank-v1", 0, List.of()));
        InternalTokenService tokens = new InternalTokenService(new ObjectMapper(),
                new InternalApiProperties("kb-tools-secret", 60));
        BidToolDispatcher dispatcher = new BidToolDispatcher(
                new BidToolRegistry(new ArrayList<BidTool>(List.of(listTool, queryTool))),
                new BidToolValidator(), tokens, persistence);
        String viewer = tokens.mint("tenant_001", "project_001", "task_001", "viewer",
                Duration.ofMinutes(5));

        Map<String, Object> response = dispatcher.invoke("Bearer " + viewer, "inloe_kb_query",
                Map.of("query", "投标保证金比例"));

        assertThat(response).containsEntry("tool", "inloe_kb_query");
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) response.get("result");
        assertThat(result).containsEntry("source", "qianfan-knowledge-base");
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> detail = ArgumentCaptor.forClass(Map.class);
        verify(persistence).recordAudit(eq("tenant_001"), eq("task_001"), eq("AGENT"),
                eq("BID_TOOL_INVOKED"), eq("inloe_kb_query"), detail.capture());
        assertThat(detail.getValue()).containsEntry("status", "OK")
                .containsEntry("level", "T1")
                .containsEntry("paramKeys", "query")
                .doesNotContainKey("query");
    }

    @Test
    void dispatcherAuditsQianfanErrorCodeAndRejectsUnknownParam() {
        when(client.queryKnowledge(any()))
                .thenThrow(QianfanKnowledgeException.timeout("千帆知识库请求超时（5s）"));
        InternalTokenService tokens = new InternalTokenService(new ObjectMapper(),
                new InternalApiProperties("kb-tools-secret", 60));
        BidToolDispatcher dispatcher = new BidToolDispatcher(
                new BidToolRegistry(new ArrayList<BidTool>(List.of(listTool, queryTool))),
                new BidToolValidator(), tokens, persistence);
        String viewer = tokens.mint("tenant_001", "project_001", "task_001", "viewer",
                Duration.ofMinutes(5));

        assertThatThrownBy(() -> dispatcher.invoke("Bearer " + viewer, "inloe_kb_query",
                Map.of("query", "x", "sql", "drop table")))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARAM_UNKNOWN));
        assertThatThrownBy(() -> dispatcher.invoke("Bearer " + viewer, "inloe_kb_query",
                Map.of("query", "x")))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(QianfanKnowledgeException.TIMEOUT));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> detail = ArgumentCaptor.forClass(Map.class);
        verify(persistence, org.mockito.Mockito.atLeastOnce()).recordAudit(eq("tenant_001"),
                eq("task_001"), eq("AGENT"), eq("BID_TOOL_INVOKED"), eq("inloe_kb_query"),
                detail.capture());
        assertThat(detail.getAllValues())
                .anySatisfy(map -> assertThat(map).containsEntry("status", "ERROR")
                        .containsEntry("errorCode", BidToolException.PARAM_UNKNOWN))
                .anySatisfy(map -> assertThat(map).containsEntry("status", "ERROR")
                        .containsEntry("errorCode", QianfanKnowledgeException.TIMEOUT));
    }

    @Test
    void scopedContextForcesSingleKnowledgeBaseAndRejectsOthersAndList() {
        when(client.queryKnowledge(any())).thenReturn(new QueryResponse(
                "proj-default", "hybrid", List.of("kb-only"), "rerank-v1", 0, List.of()));
        BidToolContext scoped = new BidToolContext("tenant_001", "org_1", "project_001", "task_ops",
                "viewer", List.of("kb-only"));

        queryTool.execute(scoped, Map.of("query", "本期经营情况"));
        queryTool.execute(scoped, Map.of("query", "经营指标口径", "knowledgebaseIds", "kb-only"));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> body = ArgumentCaptor.forClass(Map.class);
        verify(client, org.mockito.Mockito.times(2)).queryKnowledge(body.capture());
        assertThat(body.getAllValues()).allSatisfy(map ->
                assertThat(map).containsEntry("knowledgebase_ids", List.of("kb-only")));

        assertThatThrownBy(() -> queryTool.execute(scoped,
                        Map.of("query", "x", "knowledgebaseIds", "kb-other")))
                .isInstanceOfSatisfying(BidToolException.class, e -> {
                    assertThat(e.code()).isEqualTo(BidToolException.FORBIDDEN);
                    assertThat(e.status()).isEqualTo(403);
                });
        assertThatThrownBy(() -> queryTool.execute(scoped,
                        Map.of("query", "x", "knowledgebaseIds", "kb-only,kb-other")))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.FORBIDDEN));
        assertThatThrownBy(() -> listTool.execute(scoped, Map.of()))
                .isInstanceOfSatisfying(BidToolException.class, e -> {
                    assertThat(e.code()).isEqualTo(BidToolException.FORBIDDEN);
                    assertThat(e.status()).isEqualTo(403);
                });
    }

    @Test
    void dispatcherPropagatesTokenKbScopeAndRejectsListTool() {
        when(client.queryKnowledge(any())).thenReturn(new QueryResponse(
                "proj-default", "hybrid", List.of("kb-only"), "rerank-v1", 0, List.of()));
        InternalTokenService tokens = new InternalTokenService(new ObjectMapper(),
                new InternalApiProperties("kb-tools-secret", 60));
        BidToolDispatcher dispatcher = new BidToolDispatcher(
                new BidToolRegistry(new ArrayList<BidTool>(List.of(listTool, queryTool))),
                new BidToolValidator(), tokens, persistence);
        String scoped = tokens.mint("tenant_001", null, "project_001", "task_ops", "viewer",
                List.of("kb-only"), Duration.ofMinutes(5));

        Map<String, Object> response = dispatcher.invoke("Bearer " + scoped, "inloe_kb_query",
                Map.of("query", "经营情况"));

        assertThat(response).containsEntry("tool", "inloe_kb_query");
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> body = ArgumentCaptor.forClass(Map.class);
        verify(client).queryKnowledge(body.capture());
        assertThat(body.getValue()).containsEntry("knowledgebase_ids", List.of("kb-only"));

        assertThatThrownBy(() -> dispatcher.invoke("Bearer " + scoped, "inloe_kb_list", Map.of()))
                .isInstanceOfSatisfying(BidToolException.class, e -> {
                    assertThat(e.code()).isEqualTo(BidToolException.FORBIDDEN);
                    assertThat(e.status()).isEqualTo(403);
                });
    }
}
