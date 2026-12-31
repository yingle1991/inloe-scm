package com.inloe.poc.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class UserMemoryStoreTest {

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void missingRowReturnsEnabledEmptyMemory() {
        FakeJdbcTemplate jdbc = new FakeJdbcTemplate();
        UserMemoryStore store = new UserMemoryStore(jdbc, json);

        UserMemoryStore.Memory memory = store.get("tenant_001", "usr_admin");

        assertThat(memory.enabled()).isTrue();
        assertThat(memory.entries()).isEmpty();
    }

    @Test
    void saveGeneratesIdDefaultsSourceAndPersistsSnakeCaseJson() throws Exception {
        FakeJdbcTemplate jdbc = new FakeJdbcTemplate();
        UserMemoryStore store = new UserMemoryStore(jdbc, json);

        UserMemoryStore.Memory saved = store.save("tenant_001", "usr_admin", "admin", true, List.of(
                new UserMemoryStore.Entry("", "偏好简洁回答", "auto", null, null),
                new UserMemoryStore.Entry("", "   ", "manual", null, null)));

        assertThat(saved.enabled()).isTrue();
        assertThat(saved.entries()).hasSize(1);
        UserMemoryStore.Entry entry = saved.entries().get(0);
        assertThat(entry.id()).hasSize(16);
        assertThat(entry.text()).isEqualTo("偏好简洁回答");
        assertThat(entry.source()).isEqualTo("auto");
        assertThat(entry.createdAt()).isNotBlank().isEqualTo(entry.updatedAt());

        FakeJdbcTemplate.SavedRow row = jdbc.rows.get("tenant_001|usr_admin");
        assertThat(row.enabled()).isTrue();
        assertThat(row.username()).isEqualTo("admin");
        JsonNode stored = json.readTree(row.entriesJson());
        assertThat(stored).hasSize(1);
        assertThat(stored.get(0).get("id").asText()).isEqualTo(entry.id());
        assertThat(stored.get(0).get("source").asText()).isEqualTo("auto");
        assertThat(stored.get(0).has("created_at")).isTrue();
        assertThat(stored.get(0).has("updated_at")).isTrue();
    }

    @Test
    void saveKeepsExistingCreatedAtAndSourceWhileRefreshingUpdatedAt() {
        FakeJdbcTemplate jdbc = new FakeJdbcTemplate();
        jdbc.rows.put("tenant_001|usr_admin", new FakeJdbcTemplate.SavedRow(
                true, "admin",
                "[{\"id\":\"m1\",\"text\":\"旧内容\",\"source\":\"auto\","
                        + "\"created_at\":\"2026-01-01T00:00:00\",\"updated_at\":\"2026-01-01T00:00:00\"}]"));
        UserMemoryStore store = new UserMemoryStore(jdbc, json);

        UserMemoryStore.Memory saved = store.save("tenant_001", "usr_admin", "admin", false, List.of(
                new UserMemoryStore.Entry("m1", "新内容", "", null, null),
                new UserMemoryStore.Entry("m2", "新增条目", "bogus", null, null)));

        assertThat(saved.enabled()).isFalse();
        assertThat(saved.entries()).hasSize(2);
        UserMemoryStore.Entry kept = saved.entries().get(0);
        assertThat(kept.createdAt()).isEqualTo("2026-01-01T00:00:00");
        assertThat(kept.source()).isEqualTo("auto");
        assertThat(kept.updatedAt()).isNotEqualTo("2026-01-01T00:00:00");
        UserMemoryStore.Entry added = saved.entries().get(1);
        assertThat(added.source()).isEqualTo("manual");
        assertThat(added.createdAt()).isEqualTo(added.updatedAt());
        assertThat(jdbc.rows.get("tenant_001|usr_admin").enabled()).isFalse();
    }

    @Test
    void clearKeepsEnabledFlagAndEmptiesEntries() {
        FakeJdbcTemplate jdbc = new FakeJdbcTemplate();
        jdbc.rows.put("tenant_001|usr_admin", new FakeJdbcTemplate.SavedRow(
                false, "admin", "[{\"id\":\"m1\",\"text\":\"内容\",\"source\":\"manual\","
                        + "\"created_at\":\"2026-01-01T00:00:00\",\"updated_at\":\"2026-01-01T00:00:00\"}]"));
        UserMemoryStore store = new UserMemoryStore(jdbc, json);

        UserMemoryStore.Memory cleared = store.clear("tenant_001", "usr_admin");

        assertThat(cleared.enabled()).isFalse();
        assertThat(cleared.entries()).isEmpty();
        assertThat(jdbc.rows.get("tenant_001|usr_admin").entriesJson()).isEqualTo("[]");
        assertThat(jdbc.rows.get("tenant_001|usr_admin").enabled()).isFalse();
    }

    @Test
    void clearMissingRowReturnsDefaultWithoutUpdate() {
        FakeJdbcTemplate jdbc = new FakeJdbcTemplate();
        UserMemoryStore store = new UserMemoryStore(jdbc, json);

        UserMemoryStore.Memory cleared = store.clear("tenant_001", "usr_nobody");

        assertThat(cleared.enabled()).isTrue();
        assertThat(cleared.entries()).isEmpty();
        assertThat(jdbc.updateCount).isZero();
    }

    @Test
    void corruptStoredJsonIsTreatedAsEmpty() {
        FakeJdbcTemplate jdbc = new FakeJdbcTemplate();
        jdbc.rows.put("tenant_001|usr_admin", new FakeJdbcTemplate.SavedRow(true, "admin", "not-json"));
        UserMemoryStore store = new UserMemoryStore(jdbc, json);

        UserMemoryStore.Memory memory = store.get("tenant_001", "usr_admin");

        assertThat(memory.enabled()).isTrue();
        assertThat(memory.entries()).isEmpty();
    }

    private static class FakeJdbcTemplate extends JdbcTemplate {
        private final Map<String, SavedRow> rows = new HashMap<>();
        private int updateCount;

        record SavedRow(boolean enabled, String username, String entriesJson) {
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... args) {
            String key = args[0] + "|" + args[1];
            SavedRow row = rows.get(key);
            if (row == null) {
                return new ArrayList<>();
            }
            try {
                ResultSet rs = mock(ResultSet.class);
                when(rs.getBoolean("enabled")).thenReturn(row.enabled());
                when(rs.getString("entries_json")).thenReturn(row.entriesJson());
                List<T> result = new ArrayList<>();
                result.add(rowMapper.mapRow(rs, 0));
                return result;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public int update(String sql, Object... args) {
            updateCount++;
            String key = args[0] + "|" + args[1];
            if (sql.trim().toUpperCase().startsWith("INSERT")) {
                rows.put(key, new SavedRow(
                        ((Number) args[3]).intValue() != 0,
                        String.valueOf(args[2]),
                        String.valueOf(args[4])));
            } else if (sql.trim().toUpperCase().startsWith("UPDATE")) {
                SavedRow existing = rows.get(key);
                if (existing != null) {
                    rows.put(key, new SavedRow(existing.enabled(), existing.username(), "[]"));
                }
            }
            return 1;
        }
    }
}
