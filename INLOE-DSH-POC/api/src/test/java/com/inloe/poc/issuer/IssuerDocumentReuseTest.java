package com.inloe.poc.issuer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.bid.BidBlockStore;
import com.inloe.poc.bid.parse.BidDocumentParser;
import com.inloe.poc.issuer.IssuerDtos.CreateReviewRequest;
import com.inloe.poc.issuer.IssuerDtos.ReviewView;
import com.inloe.poc.issuer.rule.RuleReleaseService;
import com.inloe.poc.storage.ObjectStorageService;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;

/** 阶段2：审查复用项目已解析文件（不重复上传解析）+ 审查必须挂项目。 */
class IssuerDocumentReuseTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ObjectMapper mapper = new ObjectMapper();
    private final BidDocumentParser parser = mock(BidDocumentParser.class);
    private final BidBlockStore blocks = mock(BidBlockStore.class);
    private final RuleReleaseService releases = mock(RuleReleaseService.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<ObjectStorageService> storage = mock(ObjectProvider.class);
    private final IssuerReviewService service =
            new IssuerReviewService(jdbc, mapper, parser, blocks, releases, storage);
    private final PilotUserPrincipal submitter = new PilotUserPrincipal("usr_1", "submitter1", "x", "经办",
            "t1", null, "SUBMITTER", true, (Instant) null, "org1");

    @Test
    void bindDocumentReusesParsedBlocksWithoutReparsingOrUploading() {
        Map<String, Object> before = review("prj1", "draft", null, 0);
        Map<String, Object> after = review("prj1", "pending", "doc_1", 1);
        when(jdbc.queryForList(contains("FROM issuer_review WHERE"), eq("t1"), eq("rev1")))
                .thenReturn(List.of(before), List.of(after));
        when(jdbc.queryForList(contains("FROM bid_document WHERE"), eq("t1"), eq("doc_1")))
                .thenReturn(List.of(document("prj1", "tender", "PARSED")));
        when(blocks.countByDocument("t1", "prj1", "doc_1")).thenReturn(5);

        ReviewView view = service.bindDocument(submitter, "rev1", "doc_1");

        assertThat(view.currentDocumentId()).isEqualTo("doc_1");
        assertThat(view.currentVersionNo()).isEqualTo(1);
        assertThat(view.status()).isEqualTo("pending");
        verify(blocks).countByDocument("t1", "prj1", "doc_1");
        verify(blocks, never()).replaceBlocks(any(), any(), any(), any());
        verify(parser, never()).parse(any(), any(), any());
        verify(jdbc).update(contains("UPDATE issuer_review SET current_document_id"),
                eq("doc_1"), eq(1), eq("t1"), eq("rev1"));
    }

    @Test
    void bindDocumentIsIdempotentForSameCurrentVersion() {
        Map<String, Object> current = review("prj1", "pending", "doc_1", 1);
        when(jdbc.queryForList(contains("FROM issuer_review WHERE"), eq("t1"), eq("rev1")))
                .thenReturn(List.of(current));
        when(jdbc.queryForList(contains("FROM bid_document WHERE"), eq("t1"), eq("doc_1")))
                .thenReturn(List.of(document("prj1", "tender", "PARSED")));
        when(blocks.countByDocument("t1", "prj1", "doc_1")).thenReturn(5);

        ReviewView view = service.bindDocument(submitter, "rev1", "doc_1");

        assertThat(view.currentDocumentId()).isEqualTo("doc_1");
        assertThat(view.currentVersionNo()).isEqualTo(1);
        verify(jdbc, never()).update(contains("UPDATE issuer_review"), any(), any(), any(), any());
    }

    @Test
    void bindDocumentRejectsMissingProject() {
        when(jdbc.queryForList(contains("FROM issuer_review WHERE"), eq("t1"), eq("rev1")))
                .thenReturn(List.of(review(null, "draft", null, 0)));

        assertThatThrownBy(() -> service.bindDocument(submitter, "rev1", "doc_1"))
                .isInstanceOf(IssuerApiException.class)
                .hasMessageContaining("未关联招标项目");
    }

    @Test
    void bindDocumentRejectsDocumentFromAnotherProject() {
        stubReviewAndDocument(review("prj1", "draft", null, 0), document("prj2", "tender", "PARSED"));

        assertThatThrownBy(() -> service.bindDocument(submitter, "rev1", "doc_1"))
                .isInstanceOf(IssuerApiException.class)
                .hasMessageContaining("不属于该审查关联的项目");
    }

    @Test
    void bindDocumentRejectsNonTenderDocument() {
        stubReviewAndDocument(review("prj1", "draft", null, 0), document("prj1", "bid", "PARSED"));

        assertThatThrownBy(() -> service.bindDocument(submitter, "rev1", "doc_1"))
                .isInstanceOf(IssuerApiException.class)
                .hasMessageContaining("只能绑定招标文件");
    }

    @Test
    void bindDocumentRejectsUnparsedDocument() {
        stubReviewAndDocument(review("prj1", "draft", null, 0), document("prj1", "tender", "PARSING"));

        assertThatThrownBy(() -> service.bindDocument(submitter, "rev1", "doc_1"))
                .isInstanceOf(IssuerApiException.class)
                .hasMessageContaining("尚未解析完成");
    }

    @Test
    void bindDocumentRejectsDocumentWithoutBlocks() {
        stubReviewAndDocument(review("prj1", "draft", null, 0), document("prj1", "tender", "PARSED"));
        when(blocks.countByDocument("t1", "prj1", "doc_1")).thenReturn(0);

        assertThatThrownBy(() -> service.bindDocument(submitter, "rev1", "doc_1"))
                .isInstanceOf(IssuerApiException.class)
                .hasMessageContaining("未解析出文本块");
    }

    @Test
    void createReviewRequiresProjectId() {
        CreateReviewRequest request = new CreateReviewRequest(
                "采购项目", null, "公开招标", "货物", null, null, null);

        assertThatThrownBy(() -> service.createReview(submitter, request))
                .isInstanceOf(IssuerApiException.class)
                .hasMessageContaining("所属招标项目必填");
        verifyNoInteractions(jdbc);
    }

    @Test
    void createReviewRejectsUnknownProject() {
        when(jdbc.queryForObject(contains("FROM bid_project"), eq(Long.class), eq("t1"), eq("prj_missing")))
                .thenReturn(0L);
        CreateReviewRequest request = new CreateReviewRequest(
                "采购项目", "prj_missing", "公开招标", "货物", null, null, null);

        assertThatThrownBy(() -> service.createReview(submitter, request))
                .isInstanceOf(IssuerApiException.class)
                .hasMessageContaining("所属招标项目不存在");
        verify(jdbc, never()).update(anyString(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void startRunRejectsDocumentFromAnotherProject() {
        when(jdbc.queryForList(contains("FROM issuer_review WHERE"), eq("t1"), eq("rev1")))
                .thenReturn(List.of(review("prj1", "pending", "doc_2", 1)));
        when(jdbc.queryForList(contains("FROM bid_document WHERE"), eq("t1"), eq("doc_2")))
                .thenReturn(List.of(document("prj2", "tender", "PARSED")));

        assertThatThrownBy(() -> service.startRun(submitter, "rev1", null))
                .isInstanceOf(IssuerApiException.class)
                .hasMessageContaining("不属于该审查关联的项目");
    }

    @Test
    void startRunRejectsDocumentWithoutParsedBlocks() {
        when(jdbc.queryForList(contains("FROM issuer_review WHERE"), eq("t1"), eq("rev1")))
                .thenReturn(List.of(review("prj1", "pending", "doc_1", 1)));
        when(jdbc.queryForList(contains("FROM bid_document WHERE"), eq("t1"), eq("doc_1")))
                .thenReturn(List.of(document("prj1", "tender", "PARSED")));
        when(jdbc.queryForList(contains("FROM bid_block"), eq("t1"), eq("doc_1")))
                .thenReturn(List.of());

        assertThatThrownBy(() -> service.startRun(submitter, "rev1", null))
                .isInstanceOf(IssuerApiException.class)
                .hasMessageContaining("尚未解析出文本内容");
    }

    private void stubReviewAndDocument(Map<String, Object> review, Map<String, Object> document) {
        when(jdbc.queryForList(contains("FROM issuer_review WHERE"), eq("t1"), eq("rev1")))
                .thenReturn(List.of(review));
        when(jdbc.queryForList(contains("FROM bid_document WHERE"), eq("t1"), eq("doc_1")))
                .thenReturn(List.of(document));
    }

    private static Map<String, Object> review(String projectId, String status, String currentDoc, int version) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("review_id", "rev1");
        r.put("tenant_id", "t1");
        r.put("project_id", projectId);
        r.put("title", "测试采购项目");
        r.put("purchase_method", "公开招标");
        r.put("category", "货物");
        r.put("budget_amount", null);
        r.put("metadata_json", "{\"documentType\":\"TENDER\"}");
        r.put("owner_user_id", "usr_1");
        r.put("status", status);
        r.put("current_document_id", currentDoc);
        r.put("current_version_no", version);
        r.put("locked_release_id", null);
        r.put("overall_conclusion", null);
        r.put("created_at", Timestamp.valueOf(LocalDateTime.of(2026, 12, 31, 10, 0)));
        r.put("updated_at", Timestamp.valueOf(LocalDateTime.of(2026, 12, 31, 10, 0)));
        return r;
    }

    private static Map<String, Object> document(String projectId, String kind, String parseStatus) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("document_id", "doc_1");
        d.put("tenant_id", "t1");
        d.put("project_id", projectId);
        d.put("kind", kind);
        d.put("parse_status", parseStatus);
        d.put("status", "READY");
        d.put("filename", "招标文件.pdf");
        d.put("content_type", "application/pdf");
        d.put("content_hash", "hash");
        d.put("storage_key", "t1/" + projectId + "/_incoming/doc_1");
        d.put("size_bytes", 100);
        return d;
    }
}
