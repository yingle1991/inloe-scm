package com.inloe.poc.notice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class NoticeArticlePushServiceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final LocalDateTime TARGET_UPDATED_AT = LocalDateTime.of(2026, 12, 28, 10, 0);
    private HttpServer server;
    private NoticeArticlePushService service;

    @AfterEach
    void tearDown() {
        if (service != null) {
            service.shutdown();
            service = null;
        }
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    @Test
    void normalizesEndpointBaseUrlAndRejectsInvalidSchemes() {
        assertEquals("http://192.168.1.252:3000/api/admin/documents/bulk",
                NoticeArticlePushService.normalizeEndpointUrl("http://192.168.1.252:3000"));
        assertEquals("http://192.168.1.252:3000/api/admin/documents/bulk",
                NoticeArticlePushService.normalizeEndpointUrl("  http://192.168.1.252:3000/  "));
        assertEquals("https://docs.example.com/custom/bulk",
                NoticeArticlePushService.normalizeEndpointUrl("https://docs.example.com/custom/bulk"));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> NoticeArticlePushService.normalizeEndpointUrl("ftp://example.com/bulk"));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> NoticeArticlePushService.normalizeEndpointUrl(" "));
    }

    @Test
    void prefersSavedPushTargetOverEnvironment() throws Exception {
        List<String> requests = new CopyOnWriteArrayList<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/admin/documents/bulk", exchange -> {
            requests.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        String savedUrl = "http://127.0.0.1:" + server.getAddress().getPort()
                + "/api/admin/documents/bulk";

        NoticeSiteRepository repository = mock(NoticeSiteRepository.class);
        when(repository.listPushTargets()).thenReturn(List.of(
                target(1L, "默认推送目标", savedUrl)));
        when(repository.listPushCandidates()).thenReturn(List.of(
                new NoticeSiteRepository.PushCandidate(41L, "https://example.com/41", "标题", "正文", "北京市",
                        LocalDate.of(2026, 12, 23), "科技项目", LocalDateTime.of(2026, 12, 24, 9, 0))));
        when(repository.listPushRecords(1L)).thenReturn(List.of());
        service = new NoticeArticlePushService(repository,
                new NoticePushProperties("http://127.0.0.1:1/unreachable", "test-token", "", 50, 5, 1, 0));

        NoticeArticlePushService.TargetPushStatus target = service.status().targets().get(0);
        assertEquals(savedUrl, target.endpointUrl());
        assertEquals("DATABASE", target.source());
        assertTrue(service.start(false));
        verify(repository, timeout(5000).times(1)).upsertPushRecord(eq(1L), eq(41L), anyString(),
                anyString(), anyString(), eq(true), isNull());
        NoticeArticlePushService.PushStatus status = waitFinished();
        assertEquals(1, status.succeeded());
        assertEquals(0, status.failed());
        assertEquals(1, requests.size());
    }

    @Test
    void buildsBulkPayloadWithCategoryArraysAndPublishTimestamps() {
        NoticeSiteRepository.PushCandidate candidate = new NoticeSiteRepository.PushCandidate(
                1L,
                "https://service.most.gov.cn/kjjh_tztg_all/20261223/5979.html",
                "关于发布国家重点研发计划通知",
                "通知正文",
                "北京市",
                LocalDate.of(2026, 12, 23),
                "新能源,建筑",
                LocalDateTime.of(2026, 12, 24, 10, 30));
        List<NoticeArticlePushService.PendingDocument> documents =
                NoticeArticlePushService.buildPendingDocuments(List.of(candidate), List.of(), false);
        assertEquals(1, documents.size());

        NoticeArticlePushService.PendingDocument first = documents.get(0);
        assertEquals("AS,AP", first.labelKey());
        assertEquals("新能源,AI建筑", first.labelValue());
        Map<String, Object> payload = first.payload();
        assertEquals(List.of("url", "title", "content", "label", "tag_name", "province",
                "last_modified", "timestamp"), List.copyOf(payload.keySet()));
        assertEquals("https://service.most.gov.cn/kjjh_tztg_all/20261223/5979.html", payload.get("url"));
        assertEquals("关于发布国家重点研发计划通知", payload.get("title"));
        assertEquals("通知正文", payload.get("content"));
        assertEquals(List.of("AS", "AP"), payload.get("label"));
        assertEquals(List.of("新能源", "AI建筑"), payload.get("tag_name"));
        assertEquals("北京市", payload.get("province"));
        assertEquals("2026-12-23T02:30:00Z", payload.get("last_modified"));
        assertEquals("2026-12-23T02:30:00Z", payload.get("timestamp"));
    }

    @Test
    void unknownOrEmptyCategoryFallsBackToOther() {
        NoticeSiteRepository.PushCandidate candidate = new NoticeSiteRepository.PushCandidate(
                2L, "https://example.com/a", "标题", "正文", "国家",
                LocalDate.of(2026, 12, 20), "", null);
        List<NoticeArticlePushService.PendingDocument> documents =
                NoticeArticlePushService.buildPendingDocuments(List.of(candidate), List.of(), false);
        assertEquals(1, documents.size());
        assertEquals("ZZ", documents.get(0).labelKey());
        assertEquals("其它", documents.get(0).labelValue());
        assertEquals(List.of("ZZ"), documents.get(0).payload().get("label"));
        assertEquals(List.of("其它"), documents.get(0).payload().get("tag_name"));
        assertEquals("其它", NoticeArticlePushService.resolveLabels("不存在, ").get(0));
        assertEquals(List.of("科技项目"), NoticeArticlePushService.resolveLabels("科技项目,通知公告"));
        assertEquals(List.of("其它"), NoticeArticlePushService.resolveLabels("工业和信息化,通知公告"));
        assertEquals(List.of("发改部门", "工信部门", "科技管理部门"),
                NoticeArticlePushService.resolveLabels("fagai,工信,科技"));
        assertEquals(List.of("新材料"), NoticeArticlePushService.resolveLabels("BA"));
        assertEquals(List.of("AI建筑"), NoticeArticlePushService.resolveLabels("建筑"));
    }

    @Test
    void skipsUnchangedSucceededDocumentsAndRetriesChangedOrFailed() {
        NoticeSiteRepository.PushCandidate candidate = new NoticeSiteRepository.PushCandidate(
                3L, "https://example.com/b", "标题", "正文", "上海市",
                LocalDate.of(2026, 12, 21), "人工智能", LocalDateTime.of(2026, 12, 22, 8, 0));
        List<NoticeArticlePushService.PendingDocument> initial =
                NoticeArticlePushService.buildPendingDocuments(List.of(candidate), List.of(), false);
        assertEquals(1, initial.size());
        NoticeArticlePushService.PendingDocument doc = initial.get(0);
        NoticeSiteRepository.PushRecord succeeded = new NoticeSiteRepository.PushRecord(
                1L, doc.articleId(), doc.labelKey(), doc.contentHash(), "SUCCEEDED", LocalDateTime.now());
        assertTrue(NoticeArticlePushService.buildPendingDocuments(
                List.of(candidate), List.of(succeeded), false).isEmpty());
        assertEquals(1, NoticeArticlePushService.buildPendingDocuments(
                List.of(candidate), List.of(succeeded), true).size());

        NoticeSiteRepository.PushRecord failed = new NoticeSiteRepository.PushRecord(
                1L, doc.articleId(), doc.labelKey(), doc.contentHash(), "FAILED", null);
        assertEquals(1, NoticeArticlePushService.buildPendingDocuments(
                List.of(candidate), List.of(failed), false).size());

        NoticeSiteRepository.PushCandidate changed = new NoticeSiteRepository.PushCandidate(
                3L, candidate.url(), "标题已更新", "正文", "上海市",
                candidate.publishDate(), "人工智能", candidate.lastCrawledAt());
        assertEquals(1, NoticeArticlePushService.buildPendingDocuments(
                List.of(changed), List.of(succeeded), false).size());

        NoticeSiteRepository.PushCandidate recrawled = new NoticeSiteRepository.PushCandidate(
                3L, candidate.url(), candidate.title(), candidate.content(), "上海市",
                candidate.publishDate(), "人工智能", candidate.lastCrawledAt().plusMinutes(5));
        assertEquals(1, NoticeArticlePushService.buildPendingDocuments(
                List.of(recrawled), List.of(succeeded), false).size());
        NoticeSiteRepository.PushCandidate republished = new NoticeSiteRepository.PushCandidate(
                3L, candidate.url(), candidate.title(), candidate.content(), "上海市",
                candidate.publishDate().plusDays(1), "人工智能", candidate.lastCrawledAt());
        assertEquals(1, NoticeArticlePushService.buildPendingDocuments(
                List.of(republished), List.of(succeeded), false).size());
    }

    @Test
    void pushesBulkDocumentsWithBearerTokenAndRecordsSuccess() throws Exception {
        List<String> requests = new CopyOnWriteArrayList<>();
        List<String> authHeaders = new CopyOnWriteArrayList<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/admin/documents/bulk", exchange -> {
            requests.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            authHeaders.add(exchange.getRequestHeaders().getFirst("Authorization"));
            assertEquals("PUT", exchange.getRequestMethod());
            byte[] body = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/api/admin/documents/bulk";

        NoticeSiteRepository repository = mock(NoticeSiteRepository.class);
        when(repository.listPushTargets()).thenReturn(List.of());
        when(repository.listPushCandidates()).thenReturn(List.of(
                new NoticeSiteRepository.PushCandidate(11L, "https://example.com/11", "标题1", "正文1", "北京市",
                        LocalDate.of(2026, 12, 23), "新能源,建筑", LocalDateTime.of(2026, 12, 24, 9, 0)),
                new NoticeSiteRepository.PushCandidate(12L, "https://example.com/12", "标题2", "正文2", "天津市",
                        LocalDate.of(2026, 12, 23), "其他", LocalDateTime.of(2026, 12, 24, 9, 30))));
        when(repository.listPushRecords(1L)).thenReturn(List.of());
        service = new NoticeArticlePushService(repository,
                new NoticePushProperties(url, "test-token", "", 50, 5, 1, 0));

        NoticeArticlePushService.TargetPushStatus target = service.status().targets().get(0);
        assertEquals(1L, target.targetId());
        assertEquals("ENVIRONMENT", target.source());
        assertTrue(service.start(false));
        verify(repository, timeout(5000).times(2)).upsertPushRecord(eq(1L), org.mockito.ArgumentMatchers.anyLong(),
                anyString(), anyString(), anyString(), eq(true), isNull());
        verify(repository, timeout(5000).times(2)).deleteStalePushRecords(eq(1L),
                org.mockito.ArgumentMatchers.anyLong(), anyString());
        NoticeArticlePushService.PushStatus status = waitFinished();
        assertEquals(2, status.total());
        assertEquals(2, status.processed());
        assertEquals(2, status.succeeded());
        assertEquals(0, status.failed());
        assertNull(status.error());
        assertFalse(status.running());
        assertTrue(status.message().contains("全部成功"));

        assertEquals(1, requests.size());
        assertEquals(List.of("Bearer test-token"), authHeaders);
        JsonNode root = MAPPER.readTree(requests.get(0));
        JsonNode docs = root.get("documents");
        assertEquals(2, docs.size());
        assertEquals(List.of("AS", "AP"),
                MAPPER.convertValue(docs.get(0).get("label"), List.class));
        assertEquals(List.of("新能源", "AI建筑"),
                MAPPER.convertValue(docs.get(0).get("tag_name"), List.class));
        assertEquals("2026-12-23T01:00:00Z", docs.get(0).get("last_modified").asText());
        assertEquals("2026-12-23T01:00:00Z", docs.get(0).get("timestamp").asText());
        assertEquals(List.of("ZZ"), MAPPER.convertValue(docs.get(1).get("label"), List.class));
        assertEquals(List.of("其它"), MAPPER.convertValue(docs.get(1).get("tag_name"), List.class));
        assertEquals("2026-12-23T01:30:00Z", docs.get(1).get("timestamp").asText());
    }

    @Test
    void filtersPushByArticleCityAndLimit() throws Exception {
        List<String> requests = new CopyOnWriteArrayList<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/admin/documents/bulk", exchange -> {
            requests.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/api/admin/documents/bulk";

        NoticeSiteRepository repository = mock(NoticeSiteRepository.class);
        when(repository.listPushTargets()).thenReturn(List.of());
        when(repository.listPushCandidates()).thenReturn(List.of(
                new NoticeSiteRepository.PushCandidate(31L, "https://example.com/31", "北京1", "正文", "北京市",
                        LocalDate.of(2026, 12, 23), "科技项目", LocalDateTime.of(2026, 12, 24, 9, 0)),
                new NoticeSiteRepository.PushCandidate(32L, "https://example.com/32", "北京2", "正文", "北京市",
                        LocalDate.of(2026, 12, 23), "科技项目", LocalDateTime.of(2026, 12, 24, 9, 0)),
                new NoticeSiteRepository.PushCandidate(33L, "https://example.com/33", "天津", "正文", "天津市",
                        LocalDate.of(2026, 12, 23), "科技项目", LocalDateTime.of(2026, 12, 24, 9, 0))));
        when(repository.listPushRecords(1L)).thenReturn(List.of());
        service = new NoticeArticlePushService(repository,
                new NoticePushProperties(url, "test-token", "", 50, 5, 1, 0));

        assertTrue(service.start(false, null, "北京", 1));
        verify(repository, timeout(5000).times(1)).upsertPushRecord(eq(1L), eq(31L), anyString(),
                anyString(), anyString(), eq(true), isNull());
        NoticeArticlePushService.PushStatus status = waitFinished();
        assertEquals(1, status.total());
        assertEquals(1, status.succeeded());
        verify(repository, never()).upsertPushRecord(eq(1L), eq(32L), anyString(), anyString(),
                anyString(), eq(true), isNull());
        verify(repository, never()).upsertPushRecord(eq(1L), eq(33L), anyString(), anyString(),
                anyString(), eq(true), isNull());
        JsonNode docs = MAPPER.readTree(requests.get(0)).get("documents");
        assertEquals(1, docs.size());
        assertEquals("https://example.com/31", docs.get(0).get("url").asText());
    }

    @Test
    void recordsFailureWithoutRetryingClientError() throws Exception {
        AtomicInteger hits = new AtomicInteger();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/admin/documents/bulk", exchange -> {
            hits.incrementAndGet();
            byte[] body = "{\"error\":\"unauthorized\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(401, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/api/admin/documents/bulk";

        NoticeSiteRepository repository = mock(NoticeSiteRepository.class);
        when(repository.listPushTargets()).thenReturn(List.of());
        when(repository.listPushCandidates()).thenReturn(List.of(
                new NoticeSiteRepository.PushCandidate(21L, "https://example.com/21", "标题", "正文", "国家",
                        LocalDate.of(2026, 12, 23), "其他", LocalDateTime.of(2026, 12, 24, 9, 0))));
        when(repository.listPushRecords(1L)).thenReturn(List.of());
        service = new NoticeArticlePushService(repository,
                new NoticePushProperties(url, "bad-token", "", 50, 5, 2, 0));

        assertTrue(service.start(false));
        verify(repository, timeout(5000).times(1)).upsertPushRecord(eq(1L), eq(21L), anyString(),
                anyString(), anyString(), eq(false), anyString());
        NoticeArticlePushService.PushStatus status = waitFinished();
        assertEquals(1, status.failed());
        assertEquals(0, status.succeeded());
        assertTrue(status.error().contains("HTTP 401"));
        assertEquals(1, hits.get());
        verify(repository, never()).upsertPushRecord(eq(1L), eq(21L), anyString(), anyString(),
                anyString(), eq(true), isNull());
        verify(repository, never()).deleteStalePushRecords(eq(1L), eq(21L), anyString());
    }

    @Test
    void pushesMultipleTargetsIndependentlyAndIncrementally() throws Exception {
        List<String> requestA = new CopyOnWriteArrayList<>();
        List<String> requestB = new CopyOnWriteArrayList<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/target-a/api/admin/documents/bulk", exchange -> {
            requestA.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.createContext("/target-b/api/admin/documents/bulk", exchange -> {
            requestB.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        String urlA = base + "/target-a/api/admin/documents/bulk";
        String urlB = base + "/target-b/api/admin/documents/bulk";
        NoticeSiteRepository.PushCandidate candidate1 = new NoticeSiteRepository.PushCandidate(
                51L, "https://example.com/51", "标题1", "正文1", "北京市",
                LocalDate.of(2026, 12, 23), "科技项目", LocalDateTime.of(2026, 12, 24, 9, 0));
        NoticeSiteRepository.PushCandidate candidate2 = new NoticeSiteRepository.PushCandidate(
                52L, "https://example.com/52", "标题2", "正文2", "天津市",
                LocalDate.of(2026, 12, 23), "科技项目", LocalDateTime.of(2026, 12, 24, 9, 30));
        NoticeArticlePushService.PendingDocument doc1 =
                NoticeArticlePushService.buildPendingDocuments(List.of(candidate1), List.of(), false).get(0);
        NoticeArticlePushService.PendingDocument doc2 =
                NoticeArticlePushService.buildPendingDocuments(List.of(candidate2), List.of(), false).get(0);
        NoticeSiteRepository.PushRecord succeeded1 = new NoticeSiteRepository.PushRecord(
                1L, 51L, doc1.labelKey(), doc1.contentHash(), "SUCCEEDED", LocalDateTime.now());

        NoticeSiteRepository repository = mock(NoticeSiteRepository.class);
        when(repository.listPushTargets()).thenReturn(List.of(
                target(1L, "目标A", urlA), target(2L, "目标B", urlB)));
        when(repository.listPushCandidates()).thenReturn(List.of(candidate1, candidate2));
        when(repository.listPushRecords(1L)).thenReturn(List.of(succeeded1));
        when(repository.listPushRecords(2L)).thenReturn(List.of());
        service = new NoticeArticlePushService(repository,
                new NoticePushProperties("http://127.0.0.1:1/unreachable", "test-token", "", 50, 5, 1, 0));

        assertTrue(service.start(false));
        NoticeArticlePushService.PushStatus status = waitFinished();
        assertEquals(3, status.total());
        assertEquals(3, status.succeeded());
        assertEquals(0, status.failed());
        assertEquals(2, status.targets().size());
        assertEquals(1, status.targets().get(0).succeeded());
        assertEquals(2, status.targets().get(1).succeeded());
        assertEquals(1, requestA.size());
        assertEquals(1, requestB.size());
        assertEquals(1, MAPPER.readTree(requestA.get(0)).get("documents").size());
        assertEquals("https://example.com/52",
                MAPPER.readTree(requestA.get(0)).get("documents").get(0).get("url").asText());
        assertEquals(2, MAPPER.readTree(requestB.get(0)).get("documents").size());
        verify(repository, timeout(5000).times(1)).upsertPushRecord(eq(1L), eq(52L), anyString(),
                anyString(), anyString(), eq(true), isNull());
        verify(repository, timeout(5000).times(1)).upsertPushRecord(eq(2L), eq(51L), anyString(),
                anyString(), anyString(), eq(true), isNull());
        verify(repository, timeout(5000).times(1)).upsertPushRecord(eq(2L), eq(52L), anyString(),
                anyString(), anyString(), eq(true), isNull());
        verify(repository, never()).upsertPushRecord(eq(1L), eq(51L), anyString(), anyString(),
                anyString(), eq(true), isNull());

        NoticeSiteRepository.PushRecord succeeded2 = new NoticeSiteRepository.PushRecord(
                2L, 52L, doc2.labelKey(), doc2.contentHash(), "SUCCEEDED", LocalDateTime.now());
        NoticeSiteRepository.PushRecord succeeded1b = new NoticeSiteRepository.PushRecord(
                1L, 52L, doc2.labelKey(), doc2.contentHash(), "SUCCEEDED", LocalDateTime.now());
        when(repository.listPushRecords(1L)).thenReturn(List.of(succeeded1, succeeded1b));
        when(repository.listPushRecords(2L)).thenReturn(List.of(
                new NoticeSiteRepository.PushRecord(2L, 51L, doc1.labelKey(), doc1.contentHash(),
                        "SUCCEEDED", LocalDateTime.now()),
                succeeded2));
        assertTrue(service.start(false));
        NoticeArticlePushService.PushStatus incremental = service.status();
        assertFalse(incremental.running());
        assertEquals(0, incremental.total());
        assertTrue(incremental.message().contains("没有待推送内容"));
        assertEquals(1, requestA.size());
        assertEquals(1, requestB.size());

        assertTrue(service.start(true));
        NoticeArticlePushService.PushStatus forced = waitFinished();
        assertEquals(4, forced.total());
        assertEquals(4, forced.succeeded());
        assertEquals(2, requestA.size());
        assertEquals(2, requestB.size());
    }

    @Test
    void pushesSelectedTargetAndIsolatesTargetFailure() throws Exception {
        List<String> goodRequests = new CopyOnWriteArrayList<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/good/api/admin/documents/bulk", exchange -> {
            goodRequests.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.createContext("/bad/api/admin/documents/bulk", exchange -> {
            byte[] body = "{\"error\":\"unauthorized\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(401, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        String goodUrl = base + "/good/api/admin/documents/bulk";
        String badUrl = base + "/bad/api/admin/documents/bulk";
        NoticeSiteRepository.PushCandidate candidate = new NoticeSiteRepository.PushCandidate(
                61L, "https://example.com/61", "标题", "正文", "北京市",
                LocalDate.of(2026, 12, 23), "科技项目", LocalDateTime.of(2026, 12, 24, 9, 0));

        NoticeSiteRepository repository = mock(NoticeSiteRepository.class);
        when(repository.listPushTargets()).thenReturn(List.of(
                target(1L, "目标A", goodUrl), target(2L, "目标B", badUrl)));
        when(repository.listPushCandidates()).thenReturn(List.of(candidate));
        when(repository.listPushRecords(1L)).thenReturn(List.of());
        when(repository.listPushRecords(2L)).thenReturn(List.of());
        service = new NoticeArticlePushService(repository,
                new NoticePushProperties(goodUrl, "test-token", "", 50, 5, 1, 0));

        assertTrue(service.start(false));
        NoticeArticlePushService.PushStatus status = waitFinished();
        assertEquals(2, status.total());
        assertEquals(1, status.succeeded());
        assertEquals(1, status.failed());
        assertEquals(1, status.targets().get(0).succeeded());
        assertEquals(0, status.targets().get(0).failed());
        assertEquals(0, status.targets().get(1).succeeded());
        assertEquals(1, status.targets().get(1).failed());
        assertTrue(status.targets().get(1).error().contains("HTTP 401"));
        verify(repository, timeout(5000).times(1)).upsertPushRecord(eq(1L), eq(61L), anyString(),
                anyString(), anyString(), eq(true), isNull());
        verify(repository, timeout(5000).times(1)).upsertPushRecord(eq(2L), eq(61L), anyString(),
                anyString(), anyString(), eq(false), anyString());

        when(repository.listPushRecords(1L)).thenReturn(List.of());
        goodRequests.clear();
        assertTrue(service.start(false, null, null, null, 1L));
        NoticeArticlePushService.PushStatus selected = waitFinished();
        assertEquals(1, selected.total());
        assertEquals(1, selected.succeeded());
        assertEquals(0, selected.failed());
        assertEquals(2, selected.targets().size());
        assertEquals(1, goodRequests.size());
        verify(repository, timeout(5000).times(2)).upsertPushRecord(eq(1L), eq(61L), anyString(),
                anyString(), anyString(), eq(true), isNull());
    }

    private static NoticeSiteRepository.PushTarget target(long id, String name, String url) {
        return new NoticeSiteRepository.PushTarget(id, name, url, true, "admin", "admin",
                TARGET_UPDATED_AT, TARGET_UPDATED_AT);
    }

    private NoticeArticlePushService.PushStatus waitFinished() throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            NoticeArticlePushService.PushStatus status = service.status();
            if (!status.running()) {
                return status;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("推送任务超时未完成");
    }
}
