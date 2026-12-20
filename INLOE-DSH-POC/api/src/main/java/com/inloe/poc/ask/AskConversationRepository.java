package com.inloe.poc.ask;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 问数会话与消息读写：所有查询按 tenant_id + user_id 收口，跨用户会话视为不存在。
 */
@Repository
public class AskConversationRepository {

    private static final TypeReference<List<Map<String, Object>>> MAP_LIST = new TypeReference<>() {
    };
    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {
    };

    private static final String CONVERSATION_COLUMNS = """
            c.conversation_id, c.tenant_id, c.project_id, c.org_id, c.user_id, c.title, c.status,
            c.last_message_at, c.created_at,
            (SELECT COUNT(*) FROM ask_message m WHERE m.conversation_id = c.conversation_id) AS message_count
            """;

    private static final String MESSAGE_COLUMNS = """
            message_id, conversation_id, role, content, status, task_id, client_request_id,
            citations, data_meta, used_tools, limits_json, actions_json, error_code, created_at
            """;

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public AskConversationRepository(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    public record Conversation(
            String conversationId,
            String tenantId,
            String projectId,
            String userId,
            String title,
            String status,
            Instant lastMessageAt,
            Instant createdAt,
            int messageCount,
            String orgId) {

        public Conversation(String conversationId, String tenantId, String projectId, String userId,
                String title, String status, Instant lastMessageAt, Instant createdAt, int messageCount) {
            this(conversationId, tenantId, projectId, userId, title, status, lastMessageAt, createdAt,
                    messageCount, null);
        }
    }

    public record CapabilityTrace(List<String> usedTools, List<String> citationKinds) {
    }

    public record Message(
            String messageId,
            String conversationId,
            String role,
            String content,
            String status,
            String taskId,
            String clientRequestId,
            List<Map<String, Object>> citations,
            List<Map<String, Object>> dataMeta,
            List<String> usedTools,
            List<String> limits,
            List<Map<String, Object>> actions,
            String errorCode,
            Instant createdAt) {

        public Message(String messageId, String conversationId, String role, String content,
                String status, String taskId, String clientRequestId,
                List<Map<String, Object>> citations, List<Map<String, Object>> dataMeta,
                List<String> usedTools, List<String> limits, String errorCode, Instant createdAt) {
            this(messageId, conversationId, role, content, status, taskId, clientRequestId,
                    citations, dataMeta, usedTools, limits, List.of(), errorCode, createdAt);
        }
    }

    public void insertConversation(String conversationId, String tenantId, String projectId,
            String userId, String title, Instant now) {
        insertConversation(conversationId, tenantId, projectId, null, userId, title, now);
    }

    public void insertConversation(String conversationId, String tenantId, String projectId, String orgId,
            String userId, String title, Instant now) {
        jdbc.update("""
                INSERT INTO ask_conversation
                  (conversation_id, tenant_id, project_id, org_id, user_id, title, status,
                   last_message_at, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, 'ACTIVE', ?, ?, ?)
                """, conversationId, tenantId, projectId, orgId, userId, title, Timestamp.from(now),
                Timestamp.from(now), Timestamp.from(now));
    }

    /** 管理员未绑定项目时，用租户下第一个项目作为会话归属；普通账号不允许跨项目。 */
    public Optional<String> defaultProject(String tenantId) {
        return jdbc.query(
                "SELECT project_id FROM bid_project WHERE tenant_id = ? ORDER BY project_id LIMIT 1",
                (rs, rowNum) -> rs.getString("project_id"), tenantId).stream().findFirst();
    }

    public Optional<Conversation> findConversation(String tenantId, String userId, String conversationId) {        return jdbc.query(
                "SELECT " + CONVERSATION_COLUMNS
                        + " FROM ask_conversation c"
                        + " WHERE c.conversation_id = ? AND c.tenant_id = ? AND c.user_id = ?",
                (rs, rowNum) -> mapConversation(rs), conversationId, tenantId, userId).stream().findFirst();
    }

    public List<Conversation> listConversations(String tenantId, String userId, int limit) {
        return jdbc.query(
                "SELECT " + CONVERSATION_COLUMNS
                        + " FROM ask_conversation c"
                        + " WHERE c.tenant_id = ? AND c.user_id = ? AND c.status = 'ACTIVE'"
                        + " ORDER BY COALESCE(c.last_message_at, c.created_at) DESC LIMIT ?",
                (rs, rowNum) -> mapConversation(rs), tenantId, userId, limit);
    }

    /** 一次查询汇总当前用户全部活跃会话的已用工具与引用类型，用于派生跨会话能力标签。 */
    public Map<String, List<CapabilityTrace>> conversationCapabilities(String tenantId, String userId) {
        Map<String, List<CapabilityTrace>> traces = new LinkedHashMap<>();
        jdbc.query("""
                SELECT m.conversation_id, m.used_tools, m.citations
                  FROM ask_message m
                  JOIN ask_conversation c ON c.conversation_id = m.conversation_id
                 WHERE c.tenant_id = ? AND c.user_id = ? AND c.status = 'ACTIVE'
                   AND m.role = 'assistant' AND m.status = 'DONE'
                 ORDER BY m.created_at ASC
                """, rs -> {
            List<String> tools = readStrings(rs.getString("used_tools"));
            List<String> kinds = new ArrayList<>();
            for (Map<String, Object> citation : readMaps(rs.getString("citations"))) {
                Object kind = citation.get("kind");
                if (kind != null && !String.valueOf(kind).isBlank()) {
                    kinds.add(String.valueOf(kind));
                }
            }
            traces.computeIfAbsent(rs.getString("conversation_id"), key -> new ArrayList<>())
                    .add(new CapabilityTrace(tools, kinds));
        }, tenantId, userId);
        return traces;
    }

    public int softDelete(String tenantId, String userId, String conversationId) {
        return jdbc.update(
                "UPDATE ask_conversation SET status = 'DELETED'"
                        + " WHERE conversation_id = ? AND tenant_id = ? AND user_id = ? AND status = 'ACTIVE'",
                conversationId, tenantId, userId);
    }

    public void touch(String conversationId, Instant at) {
        jdbc.update("UPDATE ask_conversation SET last_message_at = ? WHERE conversation_id = ?",
                Timestamp.from(at), conversationId);
    }

    public void renameIfDefault(String conversationId, String title) {
        jdbc.update("UPDATE ask_conversation SET title = ? WHERE conversation_id = ? AND title = '新对话'",
                title, conversationId);
    }

    public void insertMessage(String tenantId, String userId, Message message, String clientRequestId) {
        jdbc.update("""
                INSERT INTO ask_message
                  (message_id, conversation_id, tenant_id, user_id, role, content, status, task_id,
                   client_request_id, citations, data_meta, used_tools, limits_json, actions_json,
                   error_code, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                message.messageId(), message.conversationId(), tenantId, userId, message.role(),
                message.content(), message.status(), message.taskId(), clientRequestId,
                json(message.citations()), json(message.dataMeta()), json(message.usedTools()),
                json(message.limits()), json(message.actions()), message.errorCode(),
                Timestamp.from(message.createdAt()), Timestamp.from(message.createdAt()));
    }

    public Optional<Message> findMessageByRequest(String conversationId, String clientRequestId) {
        return jdbc.query(
                "SELECT " + MESSAGE_COLUMNS + " FROM ask_message"
                        + " WHERE conversation_id = ? AND client_request_id = ?",
                (rs, rowNum) -> mapMessage(rs), conversationId, clientRequestId).stream().findFirst();
    }

    public Optional<Message> findAssistantByTask(String conversationId, String taskId) {
        return jdbc.query(
                "SELECT " + MESSAGE_COLUMNS + " FROM ask_message"
                        + " WHERE conversation_id = ? AND task_id = ? AND role = 'assistant'"
                        + " ORDER BY created_at ASC LIMIT 1",
                (rs, rowNum) -> mapMessage(rs), conversationId, taskId).stream().findFirst();
    }

    /** 同一轮问答的 user/assistant 共享 created_at，按角色兜底保证问在前、答在后。 */
    public List<Message> listMessages(String conversationId, int limit) {
        return jdbc.query(
                "SELECT " + MESSAGE_COLUMNS + " FROM ask_message"
                        + " WHERE conversation_id = ?"
                        + " ORDER BY created_at ASC, CASE role WHEN 'user' THEN 0 ELSE 1 END ASC, message_id ASC LIMIT ?",
                (rs, rowNum) -> mapMessage(rs), conversationId, limit);
    }

    /** 最近若干条已完成消息（倒序返回，由调用方翻转），用于拼多轮上下文。 */
    public List<Message> recentCompletedMessages(String conversationId, int limit) {
        List<Message> recent = new ArrayList<>(jdbc.query(
                "SELECT " + MESSAGE_COLUMNS + " FROM ask_message"
                        + " WHERE conversation_id = ? AND status = 'DONE' AND content IS NOT NULL"
                        + " ORDER BY created_at DESC, CASE role WHEN 'assistant' THEN 0 ELSE 1 END ASC, message_id DESC LIMIT ?",
                (rs, rowNum) -> mapMessage(rs), conversationId, limit));
        Collections.reverse(recent);
        return recent;
    }

    public List<Message> runningAssistantMessages(String conversationId) {
        return jdbc.query(
                "SELECT " + MESSAGE_COLUMNS + " FROM ask_message"
                        + " WHERE conversation_id = ? AND role = 'assistant' AND status = 'RUNNING' AND task_id IS NOT NULL"
                        + " ORDER BY created_at ASC LIMIT 20",
                (rs, rowNum) -> mapMessage(rs), conversationId);
    }

    public void attachTask(String messageId, String taskId) {
        jdbc.update("UPDATE ask_message SET task_id = ? WHERE message_id = ?",
                taskId, messageId);
    }

    /** 只允许 RUNNING → 终态一次；返回 0 表示已被其他轮询收口。 */
    public int completeAssistant(String messageId, String content, String status,
            List<Map<String, Object>> citations, List<Map<String, Object>> dataMeta,
            List<String> usedTools, List<String> limits, List<Map<String, Object>> actions,
            String errorCode) {
        return jdbc.update("""
                UPDATE ask_message
                   SET content = ?, status = ?, citations = ?, data_meta = ?, used_tools = ?,
                       limits_json = ?, actions_json = ?, error_code = ?
                 WHERE message_id = ? AND status = 'RUNNING'
                """, content, status, json(citations), json(dataMeta), json(usedTools),
                json(limits), json(actions), errorCode, messageId);
    }

    public int completeAssistant(String messageId, String content, String status,
            List<Map<String, Object>> citations, List<Map<String, Object>> dataMeta,
            List<String> usedTools, List<String> limits, String errorCode) {
        return completeAssistant(messageId, content, status, citations, dataMeta, usedTools,
                limits, List.of(), errorCode);
    }

    public int failAssistant(String messageId, String errorCode, List<String> limits) {
        return jdbc.update(
                "UPDATE ask_message SET status = 'FAILED', error_code = ?, limits_json = ?"
                        + " WHERE message_id = ? AND status = 'RUNNING'",
                errorCode, json(limits), messageId);
    }

    private Conversation mapConversation(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Conversation(
                rs.getString("conversation_id"),
                rs.getString("tenant_id"),
                rs.getString("project_id"),
                rs.getString("user_id"),
                rs.getString("title"),
                rs.getString("status"),
                instant(rs.getTimestamp("last_message_at")),
                instant(rs.getTimestamp("created_at")),
                rs.getInt("message_count"),
                rs.getString("org_id"));
    }

    private Message mapMessage(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Message(
                rs.getString("message_id"),
                rs.getString("conversation_id"),
                rs.getString("role"),
                rs.getString("content"),
                rs.getString("status"),
                rs.getString("task_id"),
                rs.getString("client_request_id"),
                readMaps(rs.getString("citations")),
                readMaps(rs.getString("data_meta")),
                readStrings(rs.getString("used_tools")),
                readStrings(rs.getString("limits_json")),
                readMaps(rs.getString("actions_json")),
                rs.getString("error_code"),
                instant(rs.getTimestamp("created_at")));
    }

    private String json(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return mapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("问数 JSON 序列化失败", e);
        }
    }

    private List<Map<String, Object>> readMaps(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            return mapper.readValue(raw, MAP_LIST);
        } catch (Exception e) {
            return List.of();
        }
    }

    private List<String> readStrings(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            return mapper.readValue(raw, STRING_LIST);
        } catch (Exception e) {
            return List.of();
        }
    }

    private static Instant instant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}
