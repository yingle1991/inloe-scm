package com.inloe.poc.bid.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.inloe.poc.bid.BidReviewService;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BidReviewToolsTest {

    private final BidReviewService review = mock(BidReviewService.class);

    @Test
    void bidderListAndDetectAreReadOnly() {
        when(review.bidderList("t1", "p1")).thenReturn(Map.of("bidders", java.util.List.of()));
        when(review.bidderDetect("t1", "p1", "doc_1", 1500)).thenReturn(Map.of("documents", java.util.List.of()));

        assertThat(new BidBidderListTool(review).spec().level()).isEqualTo(BidToolLevel.T1);
        assertThat(new BidBidderDetectTool(review).spec().level()).isEqualTo(BidToolLevel.T1);
        assertThat(new BidBidderListTool(review).spec().params()).isEmpty();
        assertThat(new BidBidderDetectTool(review).spec().param("documentId").required()).isFalse();

        new BidBidderListTool(review).execute(ctx("analyst"), Map.of());
        new BidBidderDetectTool(review).execute(ctx("analyst"), Map.of("documentId", "doc_1"));
        verify(review).bidderList("t1", "p1");
        verify(review).bidderDetect("t1", "p1", "doc_1", 1500);
    }

    @Test
    void subjectToolRequiresDocumentAndSubject() {
        BidDocumentSubjectTool tool = new BidDocumentSubjectTool(review);
        assertThat(tool.spec().level()).isEqualTo(BidToolLevel.T2);
        assertThat(tool.spec().param("documentId").required()).isTrue();
        assertThat(tool.spec().param("subject").required()).isTrue();
        assertThatThrownBy(() -> tool.execute(ctx("analyst"), Map.of()))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARAM_INVALID));
    }

    @Test
    void responseCheckClampsLimitAndDefaultsKeepReviewed() {
        when(review.responseCheck("t1", "p1", "北京示例科技有限公司", null, true, 3000))
                .thenReturn(Map.of("byVerdict", java.util.List.of()));
        BidResponseCheckTool tool = new BidResponseCheckTool(review);

        assertThat(tool.spec().level()).isEqualTo(BidToolLevel.T3);
        assertThat(tool.spec().param("subject").required()).isTrue();
        assertThat(tool.spec().param("category").enumValues()).contains("qualification", "disqualify");

        tool.execute(ctx("analyst"), Map.of("subject", "北京示例科技有限公司", "limit", 9999));
        verify(review).responseCheck("t1", "p1", "北京示例科技有限公司", null, true, 3000);
    }

    @Test
    void responseCheckHonorsKeepReviewedFalse() {
        when(review.responseCheck("t1", "p1", "某公司", "qualification", false, 1000))
                .thenReturn(Map.of());
        new BidResponseCheckTool(review).execute(ctx("analyst"),
                Map.of("subject", "某公司", "category", "qualification", "keepReviewed", false));
        verify(review).responseCheck("t1", "p1", "某公司", "qualification", false, 1000);
    }

    @Test
    void findingAddExposesVerdictLevelAndConfidence() {
        BidFindingAddTool tool = new BidFindingAddTool(review);
        assertThat(tool.spec().level()).isEqualTo(BidToolLevel.T2);
        assertThat(tool.spec().param("verdict").enumValues()).contains("supported", "insufficient");
        assertThat(tool.spec().param("confidence").type()).isEqualTo("number");
        assertThat(tool.spec().param("checkCode").required()).isTrue();
        assertThat(tool.spec().param("verdict").required()).isTrue();
    }

    @Test
    void findingListClampsAndReviewRequiresFindingId() {
        BidFindingListTool listTool = new BidFindingListTool(review);
        assertThat(listTool.spec().level()).isEqualTo(BidToolLevel.T1);
        assertThat(listTool.spec().param("status").enumValues()).contains("open", "confirmed");
        when(review.listFindings("t1", "p1", null, null, null, null, null, null, null, 500))
                .thenReturn(Map.of("findings", java.util.List.of()));
        listTool.execute(ctx("viewer"), Map.of("limit", 999));
        verify(review).listFindings("t1", "p1", null, null, null, null, null, null, null, 500);

        BidFindingReviewTool reviewTool = new BidFindingReviewTool(review);
        assertThat(reviewTool.spec().level()).isEqualTo(BidToolLevel.T2);
        assertThat(reviewTool.spec().param("findingId").required()).isTrue();
        assertThatThrownBy(() -> reviewTool.execute(ctx("analyst"), Map.of("status", "confirmed")))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo(BidToolException.PARAM_INVALID));
    }

    @Test
    void reviewDelegatesToService() {
        when(review.reviewFinding("t1", "fnd_1", "confirmed", "张三", "已核对原件"))
                .thenReturn(Map.of("findingId", "fnd_1", "status", "confirmed"));
        new BidFindingReviewTool(review).execute(ctx("analyst"),
                Map.of("findingId", "fnd_1", "status", "confirmed", "reviewer", "张三",
                        "reviewNote", "已核对原件"));
        verify(review).reviewFinding(eq("t1"), eq("fnd_1"), eq("confirmed"), eq("张三"), eq("已核对原件"));
    }

    private static BidToolContext ctx(String role) {
        return new BidToolContext("t1", "p1", "task_1", role);
    }
}
