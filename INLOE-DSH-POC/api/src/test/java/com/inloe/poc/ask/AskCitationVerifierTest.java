package com.inloe.poc.ask;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
                Map.of("kind", "knowledge", "id", "11111111-1111-1111-1111-111111111111"),
                Map.of("kind", "knowledge", "id", "constraint-deal-amount-dedup"),
                Map.of("kind", "knowledge", "id", "term-fake_entry"),
                Map.of("kind", "knowledge", "id", "bad"),
                Map.of("kind", "other", "id", "x")));

        assertThat(result.checked()).isEqualTo(9);
        assertThat(result.verified()).isEqualTo(4);
        assertThat(result.unverified()).isEqualTo(5);
        assertThat(result.citations()).extracting(c -> c.get("verified"))
                .containsExactly(true, false, true, false, true, true, false, false, false);
    }

    @Test
    void ontologyCatalogMatchesSharedGatewayResource() throws Exception {
        Path shared = Path.of("../gateway/ontology/procurement-ontology.json");
        JsonNode entries = new ObjectMapper().readTree(Files.readString(shared)).path("entries");
        Set<String> expected = new HashSet<>();
        for (JsonNode entry : entries) {
            expected.add(entry.path("id").asText());
        }
        assertThat(expected).hasSize(23);
        assertThat(AskCitationVerifier.ontologyEntryIds()).isEqualTo(expected);
    }
}
