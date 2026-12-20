package com.inloe.poc.bid;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class BidFindingStoreTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final BidFindingStore store = new BidFindingStore(jdbc);

    @Test
    void supportedRequiresEvidence() {
        Map<String, Object> item = item("supported");
        item.put("clauseId", "clc_1");

        assertThatThrownBy(() -> store.addFinding("t1", "p1", item))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("evidence");
        verifyNoInteractions(jdbc);
    }

    @Test
    void supportedRequiresClauseOrSourceBinding() {
        Map<String, Object> item = item("supported");
        item.put("evidence", "第 3 页营业执照复印件");

        assertThatThrownBy(() -> store.addFinding("t1", "p1", item))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("clauseId");
        verifyNoInteractions(jdbc);
    }

    @Test
    void illegalVerdictAndConfidenceAreRejected() {
        assertThatThrownBy(() -> store.addFinding("t1", "p1", item("maybe")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("非法结论档位");

        Map<String, Object> item = item("insufficient");
        item.put("confidence", 1.5);
        assertThatThrownBy(() -> store.addFinding("t1", "p1", item))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("0..1");
    }

    @Test
    void insufficientNeedsNoEvidenceAndInsertsWithOpenStatus() {
        Map<String, Object> item = item("insufficient");

        String id = store.addFinding("t1", "p1", item);

        assertThat(id).startsWith("fnd_");
        verify(jdbc).update(anyString(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());
    }

    private static Map<String, Object> item(String verdict) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("checkCode", "A05");
        item.put("verdict", verdict);
        item.put("subject", "北京示例科技有限公司");
        return item;
    }
}
