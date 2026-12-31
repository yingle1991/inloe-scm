package com.inloe.poc.web;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 用户上下文记忆读写：按租户 + 用户隔离，整表覆盖式保存，与 DSH Inloe 插件的 /memory/v1 协议对齐。 */
@Repository
public class UserMemoryStore {

    private static final Logger log = LoggerFactory.getLogger(UserMemoryStore.class);
    private static final TypeReference<List<Entry>> ENTRY_LIST = new TypeReference<>() {
    };

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public UserMemoryStore(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public record Entry(
            String id,
            String text,
            String source,
            @JsonProperty("created_at") String createdAt,
            @JsonProperty("updated_at") String updatedAt) {
    }

    public record Memory(boolean enabled, List<Entry> entries) {
    }

    private record Row(boolean enabled, String entriesJson) {
    }

    public Memory get(String tenantId, String userId) {
        Row row = loadRow(tenantId, userId);
        if (row == null) {
            return new Memory(true, List.of());
        }
        return new Memory(row.enabled(), parseEntries(row.entriesJson()));
    }

    public Memory save(
            String tenantId,
            String userId,
            String username,
            boolean enabled,
            List<Entry> submitted) {
        Memory existing = get(tenantId, userId);
        Map<String, Entry> previousById = new HashMap<>();
        for (Entry entry : existing.entries()) {
            if (entry.id() != null && !entry.id().isEmpty()) {
                previousById.put(entry.id(), entry);
            }
        }
        String now = LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS).toString();
        Set<String> usedIds = new HashSet<>();
        List<Entry> saved = new ArrayList<>();
        for (Entry item : submitted) {
            if (item == null || item.text() == null || item.text().isBlank()) {
                continue;
            }
            String id = item.id() == null ? "" : item.id().trim();
            if (id.isEmpty()) {
                do {
                    id = newEntryId();
                } while (!usedIds.add(id));
            } else if (!usedIds.add(id)) {
                continue;
            }
            Entry previous = previousById.get(id);
            String source = validSource(item.source())
                    ? item.source()
                    : (previous != null && validSource(previous.source()) ? previous.source() : "manual");
            String createdAt = previous != null && previous.createdAt() != null && !previous.createdAt().isBlank()
                    ? previous.createdAt()
                    : now;
            saved.add(new Entry(id, item.text(), source, createdAt, now));
        }
        String entriesJson;
        try {
            entriesJson = json.writeValueAsString(saved);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("用户记忆序列化失败", e);
        }
        jdbc.update("""
                INSERT INTO inloe_user_memory (tenant_id, user_id, username, enabled, entries_json)
                VALUES (?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE
                  username = VALUES(username),
                  enabled = VALUES(enabled),
                  entries_json = VALUES(entries_json)
                """, tenantId, userId, username == null ? "" : username, enabled ? 1 : 0, entriesJson);
        return new Memory(enabled, saved);
    }

    public Memory clear(String tenantId, String userId) {
        Row row = loadRow(tenantId, userId);
        if (row == null) {
            return new Memory(true, List.of());
        }
        jdbc.update(
                "UPDATE inloe_user_memory SET entries_json = '[]' WHERE tenant_id = ? AND user_id = ?",
                tenantId, userId);
        return new Memory(row.enabled(), List.of());
    }

    private Row loadRow(String tenantId, String userId) {
        List<Row> rows = jdbc.query(
                "SELECT enabled, entries_json FROM inloe_user_memory WHERE tenant_id = ? AND user_id = ?",
                (rs, rowNum) -> new Row(rs.getBoolean("enabled"), rs.getString("entries_json")),
                tenantId, userId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private List<Entry> parseEntries(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            List<Entry> entries = json.readValue(raw, ENTRY_LIST);
            if (entries == null) {
                return List.of();
            }
            List<Entry> result = new ArrayList<>();
            for (Entry entry : entries) {
                if (entry == null || entry.text() == null || entry.text().isBlank()) {
                    continue;
                }
                result.add(new Entry(
                        entry.id() == null ? "" : entry.id(),
                        entry.text(),
                        "auto".equals(entry.source()) ? "auto" : "manual",
                        entry.createdAt() == null ? "" : entry.createdAt(),
                        entry.updatedAt() == null ? "" : entry.updatedAt()));
            }
            return result;
        } catch (JsonProcessingException e) {
            log.warn("用户记忆内容解析失败，按空记忆处理: {}", e.getOriginalMessage());
            return List.of();
        }
    }

    private static boolean validSource(String source) {
        return "manual".equals(source) || "auto".equals(source);
    }

    private static String newEntryId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }
}
