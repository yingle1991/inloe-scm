package com.inloe.poc.ask;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class AskCitationVerifierTest {

    @Test
    void verifiesAgainstProjectTablesAndTraceShape() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Integer.class), any(), any(), any()))
                .thenReturn(1, 0);
        AskCitationVerifier verifier = new AskCitationVerifier(jdbc);

        AskCitationVerifier.Result result = verifier.verify("tenant_001", "project_001", List.of(
                Map.of("kind", "clause", "id", "cl_1"),
                Map.of("kind", "finding", "id", "fd_1"),
                Map.of("kind", "data", "id", "a393de5eda264c13a7993dfce209e3f2"),
                Map.of("kind", "data", "id", "bad"),
                Map.of("kind", "other", "id", "x")));

        assertThat(result.checked()).isEqualTo(5);
        assertThat(result.verified()).isEqualTo(2);
        assertThat(result.unverified()).isEqualTo(3);
        assertThat(result.citations()).extracting(c -> c.get("verified"))
                .containsExactly(true, false, true, false, false);
    }
}
