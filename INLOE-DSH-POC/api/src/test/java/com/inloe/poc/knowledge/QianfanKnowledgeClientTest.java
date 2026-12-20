package com.inloe.poc.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.CreatedChunk;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.DocumentListResponse;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.KnowledgeBaseListResponse;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.KnowledgeChunk;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.QueryResponse;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class QianfanKnowledgeClientTest {

    private final ObjectMapper json = new ObjectMapper();

    private QianfanKnowledgeProperties props(String baseUrl, String ak, String sk) {
        return new QianfanKnowledgeProperties(baseUrl, ak, sk, "proj-1", "rerank-v1",
                java.util.List.of("kb-1"), 5);
    }

    private QianfanKnowledgeClient client(String baseUrl, String ak, String sk,
            QianfanKnowledgeClient.Transport transport) {
        return new QianfanKnowledgeClient(props(baseUrl, ak, sk), json, transport);
    }

    @Test
    void signMatchesDocumentedAlgorithmVector() {
        String signature = QianfanKnowledgeClient.sign(
                "{\"projectId\":\"proj-1\",\"pageNo\":1,\"pageSize\":2}",
                "secret", "rid-1", "2026-12-19 10:00:00");
        assertThat(signature)
                .isEqualTo("a1ec82081ab6c3d9a8ea1716388620a3aad073c29c04723f63bcdbf15d0675ff");
    }

    @Test
    void rejectsWhenTransportNotConfiguredWithoutCallingUpstream() {
        QianfanKnowledgeClient client = client("", "", "", (url, headers, body) -> {
            throw new AssertionError("未配置时不应发起请求");
        });

        assertThatThrownBy(() -> client.describeKnowledgeBases("proj-1", 1, 10))
                .isInstanceOfSatisfying(QianfanKnowledgeException.class, e -> {
                    assertThat(e.code()).isEqualTo(QianfanKnowledgeException.UNAVAILABLE);
                    assertThat(e.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                });
    }

    @Test
    void describeKnowledgeBasesSignsRequestAndMapsItems() {
        AtomicReference<String> seenUrl = new AtomicReference<>();
        AtomicReference<Map<String, String>> seenHeaders = new AtomicReference<>();
        AtomicReference<String> seenBody = new AtomicReference<>();
        QianfanKnowledgeClient client = client("http://qf.example:9000/", "ak-1", "sk-1",
                (url, headers, body) -> {
                    seenUrl.set(url);
                    seenHeaders.set(headers);
                    seenBody.set(body);
                    return new QianfanKnowledgeClient.Raw(200, """
                            {"requestId":"req-1","data":[
                              {"id":"kb-1","name":"招标制度","description":"制度汇编","createdAt":"2026-07-14T09:51:15Z"}
                            ],"total":12}
                            """);
                });

        KnowledgeBaseListResponse response = client.describeKnowledgeBases("proj-1", 1, 2);

        assertThat(seenUrl.get())
                .isEqualTo("http://qf.example:9000/openapi/v1/knowledgeBase?Action=DescribeKnowledgeBases");
        assertThat(seenBody.get())
                .isEqualTo("{\"projectId\":\"proj-1\",\"pageNo\":1,\"pageSize\":2}");
        Map<String, String> headers = seenHeaders.get();
        assertThat(headers.get("Content-Type")).isEqualTo("application/json");
        assertThat(headers.get("Access-Key")).isEqualTo("ak-1");
        assertThat(headers.get("X-Bce-Request-ID")).isNotBlank();
        assertThat(headers.get("Sign-Time")).matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}");
        assertThat(headers.get("Token")).isEqualTo(QianfanKnowledgeClient.sign(
                seenBody.get(), "sk-1", headers.get("X-Bce-Request-ID"), headers.get("Sign-Time")));
        assertThat(response.projectId()).isEqualTo("proj-1");
        assertThat(response.pageNo()).isEqualTo(1);
        assertThat(response.pageSize()).isEqualTo(2);
        assertThat(response.total()).isEqualTo(12);
        assertThat(response.items()).hasSize(1);
        assertThat(response.items().get(0).id()).isEqualTo("kb-1");
        assertThat(response.items().get(0).name()).isEqualTo("招标制度");
    }

    @Test
    void queryKnowledgeMapsChunksAndTruncatesLegacyChunkId() {
        AtomicReference<String> seenUrl = new AtomicReference<>();
        AtomicReference<String> seenBody = new AtomicReference<>();
        QianfanKnowledgeClient client = client("http://qf.example:9000", "ak-1", "sk-1",
                (url, headers, body) -> {
                    seenUrl.set(url);
                    seenBody.set(body);
                    return new QianfanKnowledgeClient.Raw(200, """
                            {"chunks":[{
                              "chunk_id":"legacy-prefix-11111111-1111-1111-1111-111111111111",
                              "knowledgebase_id":"kb-1","document_id":"doc-1",
                              "document_name":"招标文件.pdf","chunk_type":"paragraph",
                              "content":"投标保证金不得超过预算金额的 2%",
                              "retrieval_score":12,"rank_score":0.88,"position":3,
                              "meta":{"page_nums":[2],"title":"招标文件"},
                              "locations":{"page_num":[2],"box":[[1,2,3,4]]},
                              "children":[{"chunk_id":"child-1","content":"子切片"}],
                              "create_time":"2026-12-19T00:00:00Z",
                              "update_time":"2026-12-19T00:00:01Z"
                            }],"total_count":1}
                            """);
                });
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", "hybrid");
        body.put("query", "投标保证金比例");
        body.put("knowledgebase_ids", java.util.List.of("kb-1"));
        body.put("rerankModelName", "rerank-v1");
        body.put("top", 6);
        body.put("skip", 0);
        body.put("projectId", "proj-1");

        QueryResponse response = client.queryKnowledge(body);

        assertThat(seenUrl.get())
                .isEqualTo("http://qf.example:9000/openapi/v1/knowledgeBase?Action=QueryKnowledge");
        assertThat(seenBody.get()).contains("\"knowledgebase_ids\":[\"kb-1\"]")
                .contains("\"rerankModelName\":\"rerank-v1\"");
        assertThat(response.totalCount()).isEqualTo(1);
        assertThat(response.type()).isEqualTo("hybrid");
        assertThat(response.knowledgebaseIds()).containsExactly("kb-1");
        assertThat(response.chunks()).hasSize(1);
        KnowledgeChunk chunk = response.chunks().get(0);
        assertThat(chunk.chunkId())
                .isEqualTo("11111111-1111-1111-1111-111111111111");
        assertThat(chunk.content()).contains("投标保证金不得超过预算金额的 2%");
        assertThat(chunk.rankScore()).isEqualTo(0.88);
        assertThat(chunk.retrievalScore()).isEqualTo(12.0);
        assertThat(chunk.position()).isEqualTo(3);
        assertThat(chunk.meta()).containsKey("page_nums");
        assertThat(chunk.locations()).containsKey("box");
        assertThat(chunk.children()).hasSize(1);
    }

    @Test
    void describeDocumentsUsesGatewayFieldNamesAndMapsItems() {
        AtomicReference<String> seenUrl = new AtomicReference<>();
        AtomicReference<String> seenBody = new AtomicReference<>();
        QianfanKnowledgeClient client = client("http://qf.example:9000", "ak-1", "sk-1",
                (url, headers, body) -> {
                    seenUrl.set(url);
                    seenBody.set(body);
                    return new QianfanKnowledgeClient.Raw(200, """
                            {"requestId":"req-doc","marker":"","isTruncated":false,"totalCount":1,
                             "data":[{"id":"doc-1","name":"knowledge_base.md","data_file_type":"md",
                                      "status":"completed"}]}
                            """);
                });

        DocumentListResponse response = client.describeDocuments("kb-1", 1, 100);

        assertThat(seenUrl.get())
                .isEqualTo("http://qf.example:9000/openapi/v1/knowledgeBase?Action=DescribeDocuments");
        assertThat(seenBody.get())
                .isEqualTo("{\"KnowledgeBaseID\":\"kb-1\",\"PageNumber\":1,\"PageSize\":100}");
        assertThat(response.knowledgebaseId()).isEqualTo("kb-1");
        assertThat(response.totalCount()).isEqualTo(1);
        assertThat(response.items()).hasSize(1);
        assertThat(response.items().get(0).id()).isEqualTo("doc-1");
        assertThat(response.items().get(0).name()).isEqualTo("knowledge_base.md");
        assertThat(response.items().get(0).dataFileType()).isEqualTo("md");
    }

    @Test
    void createChunkSendsContentAndReturnsChunkId() {
        AtomicReference<String> seenUrl = new AtomicReference<>();
        AtomicReference<String> seenBody = new AtomicReference<>();
        QianfanKnowledgeClient client = client("http://qf.example:9000", "ak-1", "sk-1",
                (url, headers, body) -> {
                    seenUrl.set(url);
                    seenBody.set(body);
                    return new QianfanKnowledgeClient.Raw(200,
                            "{\"requestId\":\"req-chunk\",\"id\":\"qf-chunk-1\"}");
                });

        CreatedChunk created = client.createChunk("kb-1", "doc-1", "切片正文");

        assertThat(seenUrl.get())
                .isEqualTo("http://qf.example:9000/openapi/v1/knowledgeBase?Action=CreateChunk");
        assertThat(seenBody.get())
                .isEqualTo("{\"KnowledgeBaseID\":\"kb-1\",\"DocumentID\":\"doc-1\",\"content\":\"切片正文\"}");
        assertThat(created.chunkId()).isEqualTo("qf-chunk-1");
        assertThat(created.requestId()).isEqualTo("req-chunk");
    }

    @Test
    void createChunkFailsWhenResponseHasNoChunkId() {
        QianfanKnowledgeClient client = client("http://qf.example:9000", "ak-1", "sk-1",
                (url, headers, body) -> new QianfanKnowledgeClient.Raw(200, "{\"requestId\":\"req-x\"}"));

        assertThatThrownBy(() -> client.createChunk("kb-1", "doc-1", "切片正文"))
                .isInstanceOfSatisfying(QianfanKnowledgeException.class, e -> {
                    assertThat(e.code()).isEqualTo(QianfanKnowledgeException.ERROR);
                    assertThat(e.getMessage()).contains("缺少切片 ID");
                });
    }

    @Test
    void deleteChunkSendsKnowledgeBaseAndChunkId() {
        AtomicReference<String> seenUrl = new AtomicReference<>();
        AtomicReference<String> seenBody = new AtomicReference<>();
        QianfanKnowledgeClient client = client("http://qf.example:9000", "ak-1", "sk-1",
                (url, headers, body) -> {
                    seenUrl.set(url);
                    seenBody.set(body);
                    return new QianfanKnowledgeClient.Raw(200,
                            "{\"success\":true,\"requestId\":\"req-del\"}");
                });

        client.deleteChunk("kb-1", "qf-chunk-1");

        assertThat(seenUrl.get())
                .isEqualTo("http://qf.example:9000/openapi/v1/knowledgeBase?Action=DeleteChunk");
        assertThat(seenBody.get())
                .isEqualTo("{\"KnowledgeBaseID\":\"kb-1\",\"ChunkID\":\"qf-chunk-1\"}");
    }

    @Test
    void mapsHttpErrorsAndUpstreamErrorBody() {
        QianfanKnowledgeException unauthorized = (QianfanKnowledgeException) catchException(
                client("http://qf.example:9000", "ak", "sk",
                        (u, h, b) -> new QianfanKnowledgeClient.Raw(401, "{\"message\":\"bad token\"}")));
        assertThat(unauthorized.code()).isEqualTo(QianfanKnowledgeException.AUTH_FAILED);
        assertThat(unauthorized.status()).isEqualTo(HttpStatus.BAD_GATEWAY);

        QianfanKnowledgeException authCode = (QianfanKnowledgeException) catchException(
                client("http://qf.example:9000", "ak", "sk",
                        (u, h, b) -> new QianfanKnowledgeClient.Raw(200,
                                "{\"code\":\"AuthFailure\",\"message\":\"签名错误\"}")));
        assertThat(authCode.code()).isEqualTo(QianfanKnowledgeException.AUTH_FAILED);

        QianfanKnowledgeException rejected = (QianfanKnowledgeException) catchException(
                client("http://qf.example:9000", "ak", "sk",
                        (u, h, b) -> new QianfanKnowledgeClient.Raw(200,
                                "{\"code\":\"InvalidParameter\",\"message\":\"knowledgebase_ids 不能为空\"}")));
        assertThat(rejected.code()).isEqualTo(QianfanKnowledgeException.REJECTED);
        assertThat(rejected.status()).isEqualTo(HttpStatus.BAD_REQUEST);

        QianfanKnowledgeException noPermission = (QianfanKnowledgeException) catchException(
                client("http://qf.example:9000", "ak", "sk",
                        (u, h, b) -> new QianfanKnowledgeClient.Raw(200,
                                "{\"code\":401,\"message\":\"用户无当前接口权限,权限点是: map[ab-knowledge-base:[read admin]]\",\"result\":null}")));
        assertThat(noPermission.code()).isEqualTo(QianfanKnowledgeException.AUTH_FAILED);
        assertThat(noPermission.status()).isEqualTo(HttpStatus.BAD_GATEWAY);

        QianfanKnowledgeException rateLimited = (QianfanKnowledgeException) catchException(
                client("http://qf.example:9000", "ak", "sk",
                        (u, h, b) -> new QianfanKnowledgeClient.Raw(429, "{}")));
        assertThat(rateLimited.status()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);

        QianfanKnowledgeException serverError = (QianfanKnowledgeException) catchException(
                client("http://qf.example:9000", "ak", "sk",
                        (u, h, b) -> new QianfanKnowledgeClient.Raw(502, "bad gateway")));
        assertThat(serverError.code()).isEqualTo(QianfanKnowledgeException.ERROR);
        assertThat(serverError.status()).isEqualTo(HttpStatus.BAD_GATEWAY);

        QianfanKnowledgeException badJson = (QianfanKnowledgeException) catchException(
                client("http://qf.example:9000", "ak", "sk",
                        (u, h, b) -> new QianfanKnowledgeClient.Raw(200, "not-json")));
        assertThat(badJson.code()).isEqualTo(QianfanKnowledgeException.ERROR);
    }

    @Test
    void queryKnowledgeRetriesTransientKbce08AndSucceeds() {
        java.util.concurrent.atomic.AtomicInteger attempts = new java.util.concurrent.atomic.AtomicInteger();
        QianfanKnowledgeClient client = client("http://qf.example:9000", "ak-1", "sk-1",
                (url, headers, body) -> {
                    if (attempts.incrementAndGet() < 3) {
                        return new QianfanKnowledgeClient.Raw(200, """
                                {"code":"KBCE08","message":"[KBCE08] CE error: response handler failed: HTTP status code 500: Internal Server Error"}
                                """);
                    }
                    return new QianfanKnowledgeClient.Raw(200, """
                            {"chunks":[{"chunk_id":"chunk-1","knowledgebase_id":"kb-1",
                              "document_id":"doc-1","document_name":"经营月报.md","content":"收入同比增长"}]}
                            """);
                });
        Map<String, Object> body = Map.of("type", "hybrid", "query", "收入", "projectId", "proj-1");

        QueryResponse response = client.queryKnowledge(body);

        assertThat(attempts.get()).isEqualTo(3);
        assertThat(response.chunks()).hasSize(1);
        assertThat(response.chunks().get(0).content()).isEqualTo("收入同比增长");
    }

    @Test
    void queryKnowledgeDoesNotRetryBusinessReject() {
        java.util.concurrent.atomic.AtomicInteger attempts = new java.util.concurrent.atomic.AtomicInteger();
        QianfanKnowledgeClient client = client("http://qf.example:9000", "ak-1", "sk-1",
                (url, headers, body) -> {
                    attempts.incrementAndGet();
                    return new QianfanKnowledgeClient.Raw(200,
                            "{\"code\":\"InvalidParameter\",\"message\":\"knowledgebase_ids 不能为空\"}");
                });

        assertThatThrownBy(() -> client.queryKnowledge(Map.of("type", "hybrid", "query", "x")))
                .isInstanceOfSatisfying(QianfanKnowledgeException.class,
                        e -> assertThat(e.code()).isEqualTo(QianfanKnowledgeException.REJECTED));
        assertThat(attempts.get()).isEqualTo(1);
    }

    @Test
    void createChunkDoesNotRetryServerError() {
        java.util.concurrent.atomic.AtomicInteger attempts = new java.util.concurrent.atomic.AtomicInteger();
        QianfanKnowledgeClient client = client("http://qf.example:9000", "ak-1", "sk-1",
                (url, headers, body) -> {
                    attempts.incrementAndGet();
                    return new QianfanKnowledgeClient.Raw(502, "bad gateway");
                });

        assertThatThrownBy(() -> client.createChunk("kb-1", "doc-1", "切片正文"))
                .isInstanceOfSatisfying(QianfanKnowledgeException.class,
                        e -> assertThat(e.code()).isEqualTo(QianfanKnowledgeException.ERROR));
        assertThat(attempts.get()).isEqualTo(1);
    }

    @Test
    void mapsGatewayFailureWithBlankCodeAndRejectsMissingPayloadFields() {
        QianfanKnowledgeException authFail = (QianfanKnowledgeException) catchException(
                client("http://qf.example:9000", "ak", "sk",
                        (u, h, b) -> new QianfanKnowledgeClient.Raw(200,
                                "{\"success\":false,\"message\":\"open authorization fail, bearer token or token is empty\"}")));
        assertThat(authFail.code()).isEqualTo(QianfanKnowledgeException.AUTH_FAILED);
        assertThat(authFail.status()).isEqualTo(HttpStatus.BAD_GATEWAY);

        QianfanKnowledgeException protocolReject = (QianfanKnowledgeException) catchException(
                client("http://qf.example:9000", "ak", "sk",
                        (u, h, b) -> new QianfanKnowledgeClient.Raw(200,
                                "{\"success\":false,\"code\":\"\",\"message\":{\"global\":\"the request is not a websocket request\"}}")));
        assertThat(protocolReject.code()).isEqualTo(QianfanKnowledgeException.REJECTED);
        assertThat(protocolReject.getMessage()).contains("not a websocket");

        QianfanKnowledgeException missingData = (QianfanKnowledgeException) catchException(
                client("http://qf.example:9000", "ak", "sk",
                        (u, h, b) -> new QianfanKnowledgeClient.Raw(200, "{\"total\":0}")));
        assertThat(missingData.code()).isEqualTo(QianfanKnowledgeException.ERROR);
        assertThat(missingData.getMessage()).contains("缺少 data 数组");
    }

    @Test
    void realTransportUsesHttp11WithoutUpgradeHeaders() throws Exception {
        AtomicReference<String> upgrade = new AtomicReference<>();
        AtomicReference<String> connection = new AtomicReference<>();
        AtomicBoolean accessKeySeen = new AtomicBoolean(false);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/openapi/v1/knowledgeBase", exchange -> {
            upgrade.set(exchange.getRequestHeaders().getFirst("Upgrade"));
            connection.set(exchange.getRequestHeaders().getFirst("Connection"));
            accessKeySeen.set(exchange.getRequestHeaders().getFirst("Access-Key") != null);
            exchange.getRequestBody().readAllBytes();
            byte[] payload = ("{\"data\":[{\"id\":\"kb-1\",\"name\":\"制度库\","
                    + "\"description\":\"\",\"createdAt\":\"2026-07-14T09:51:15Z\"}],\"total\":1}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, payload.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(payload);
            }
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            QianfanKnowledgeClient client = new QianfanKnowledgeClient(
                    new QianfanKnowledgeProperties(baseUrl, "ak", "sk", "proj-1",
                            "rerank-v1", java.util.List.of("kb-1"), 5),
                    json);
            KnowledgeBaseListResponse response = client.describeKnowledgeBases("proj-1", 1, 10);
            assertThat(response.items()).hasSize(1);
            assertThat(accessKeySeen.get()).isTrue();
            assertThat(upgrade.get()).isNull();
            assertThat(connection.get() == null ? "" : connection.get()).doesNotContainIgnoringCase("upgrade");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void mapsTransportTimeoutAndUnreachable() {
        QianfanKnowledgeException timeout = (QianfanKnowledgeException) catchException(
                client("http://qf.example:9000", "ak", "sk", (u, h, b) -> {
                    throw QianfanKnowledgeException.timeout("千帆知识库请求超时（5s）");
                }));
        assertThat(timeout.code()).isEqualTo(QianfanKnowledgeException.TIMEOUT);
        assertThat(timeout.status()).isEqualTo(HttpStatus.GATEWAY_TIMEOUT);

        QianfanKnowledgeException unreachable = (QianfanKnowledgeException) catchException(
                client("http://qf.example:9000", "ak", "sk", (u, h, b) -> {
                    throw QianfanKnowledgeException.error("千帆知识库不可达");
                }));
        assertThat(unreachable.code()).isEqualTo(QianfanKnowledgeException.ERROR);
    }

    private static Throwable catchException(QianfanKnowledgeClient client) {
        try {
            client.describeKnowledgeBases("proj-1", 1, 10);
            throw new AssertionError("应当抛出异常");
        } catch (QianfanKnowledgeException e) {
            return e;
        }
    }
}
