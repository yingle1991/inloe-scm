package com.inloe.poc.bid.clause;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.model.ModelProviderStore;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class BidModelAssistTest {

    private final ModelProviderStore providers = mock(ModelProviderStore.class);
    private final BidAssistProperties props = new BidAssistProperties(true, 5, 30, 10, 12, 4500, 0.6);
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void acceptsCandidateAndMarksMethod() {
        when(providers.activeDefault("t1")).thenReturn(Optional.of(provider()));
        when(providers.decryptKey(any())).thenReturn("sk-test");
        BidModelAssist assist = new BidModelAssist(providers, json, props,
                call -> "[{\"seq\":0,\"is_requirement\":true,\"category\":\"qualification\","
                        + "\"title\":\"现场踏勘\",\"keywords\":[\"现场踏勘\",\"编造词\"],\"confidence\":0.82}]");

        BidModelAssist.Outcome outcome = assist.assist("t1", List.of(candidate()), "auto");

        assertThat(outcome.clauses()).hasSize(1);
        BidClauseDraft draft = outcome.clauses().get(0);
        assertThat(draft.category()).isEqualTo("qualification");
        assertThat(draft.method()).isEqualTo("llm_assist");
        assertThat(draft.keywords()).containsExactly("现场踏勘");
        assertThat(draft.ruleRef()).contains("置信 0.82").contains("待人工复核");
        assertThat(outcome.stats()).containsEntry("candidates", 1)
                .containsEntry("accepted", 1)
                .containsEntry("calls", 1);
    }

    @Test
    void lowConfidenceFallsBackToManualReview() {
        when(providers.activeDefault("t1")).thenReturn(Optional.of(provider()));
        when(providers.decryptKey(any())).thenReturn("sk-test");
        BidModelAssist assist = new BidModelAssist(providers, json, props,
                call -> "[{\"seq\":0,\"is_requirement\":true,\"category\":\"mandatory\","
                        + "\"confidence\":0.35}]");

        BidModelAssist.Outcome outcome = assist.assist("t1", List.of(candidate()), "auto");

        assertThat(outcome.clauses()).singleElement()
                .extracting(BidClauseDraft::category).isEqualTo("manual_review");
    }

    @Test
    void rejectsUnknownSeqAndCategory() {
        when(providers.activeDefault("t1")).thenReturn(Optional.of(provider()));
        when(providers.decryptKey(any())).thenReturn("sk-test");
        BidModelAssist assist = new BidModelAssist(providers, json, props,
                call -> "```json\n[{\"seq\":99,\"category\":\"qualification\",\"confidence\":0.9},"
                        + "{\"seq\":0,\"category\":\"not_a_category\",\"confidence\":0.9}]\n```");

        BidModelAssist.Outcome outcome = assist.assist("t1", List.of(candidate()), "auto");

        assertThat(outcome.clauses()).isEmpty();
        assertThat(outcome.stats()).containsEntry("rejected", 2);
    }

    @Test
    void notRequirementIsCountedSeparately() {
        when(providers.activeDefault("t1")).thenReturn(Optional.of(provider()));
        when(providers.decryptKey(any())).thenReturn("sk-test");
        BidModelAssist assist = new BidModelAssist(providers, json, props,
                call -> "[{\"seq\":0,\"is_requirement\":false,\"category\":\"qualification\"}]");

        BidModelAssist.Outcome outcome = assist.assist("t1", List.of(candidate()), "auto");

        assertThat(outcome.clauses()).isEmpty();
        assertThat(outcome.stats()).containsEntry("notRequirement", 1);
    }

    @Test
    void channelFailureFallsBackToRulesAndCoolsDown() {
        when(providers.activeDefault("t1")).thenReturn(Optional.of(provider()));
        when(providers.decryptKey(any())).thenReturn("sk-test");
        AtomicInteger calls = new AtomicInteger();
        BidModelAssist assist = new BidModelAssist(providers, json, props, call -> {
            calls.incrementAndGet();
            throw new IllegalStateException("upstream timeout");
        });

        BidModelAssist.Outcome first = assist.assist("t1", List.of(candidate()), "auto");
        BidModelAssist.Outcome second = assist.assist("t1", List.of(candidate()), "auto");

        assertThat(first.clauses()).isEmpty();
        assertThat(first.stats().get("error")).asString().contains("upstream timeout");
        assertThat(second.stats().get("skipped")).asString().contains("冷却");
        assertThat(calls).hasValue(1);
    }

    @Test
    void missingDefaultProviderSkipsWithoutCallingModel() {
        when(providers.activeDefault("t1")).thenReturn(Optional.empty());
        BidModelAssist assist = new BidModelAssist(providers, json, props,
                call -> {
                    throw new AssertionError("不应调用模型");
                });

        BidModelAssist.Outcome outcome = assist.assist("t1", List.of(candidate()), "auto");

        assertThat(outcome.stats().get("skipped")).asString().contains("默认模型服务商");
        verify(providers, never()).decryptKey(any());
    }

    @Test
    void offModeDoesNotScanCandidates() {
        BidModelAssist assist = new BidModelAssist(providers, json, props,
                call -> {
                    throw new AssertionError("不应调用模型");
                });

        BidModelAssist.Outcome outcome = assist.assist("t1", List.of(candidate()), "off");

        assertThat(outcome.stats()).containsEntry("mode", "off").containsEntry("candidates", 0);
        verify(providers, never()).activeDefault(any());
    }

    private static ModelProviderStore.Provider provider() {
        return new ModelProviderStore.Provider("deepseek-official", "官方直连", "deepseek-official",
                "https://api.deepseek.com", "cipher", List.of("deepseek-chat"), "deepseek-chat",
                true, false, true, "admin", null);
    }

    private static BidClauseBlock candidate() {
        return new BidClauseBlock(0, "para", "投标人需在开标前完成现场踏勘并签到", "第二章 投标人须知",
                "", 1, "p1", "hash", List.of());
    }
}
