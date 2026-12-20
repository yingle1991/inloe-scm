package com.inloe.poc.knowledge;

import com.inloe.poc.knowledge.QianfanAppDtos.AppRunResponse;
import com.inloe.poc.persistence.TaskPersistence;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * 千帆数据库问答应用业务编排：query 截断、配置检查与审计。
 * 只读下钻；不记录 query 原文、answer 内容或应用 APIKey。
 */
@Service
public class QianfanAppService {

    private static final int MAX_QUERY_CHARS = 2_000;

    private final QianfanAppClient client;
    private final TaskPersistence persistence;

    public QianfanAppService(QianfanAppClient client, TaskPersistence persistence) {
        this.client = client;
        this.persistence = persistence;
    }

    public boolean configured() {
        return client.configured();
    }

    /** 内部数字员工工具入口：审计 actor 为任务标识，actorType=AGENT。 */
    public AppRunResponse queryForTool(String tenantId, String taskId, String rawQuery) {
        long started = System.nanoTime();
        String actor = taskId == null || taskId.isBlank() ? "gateway" : taskId;
        try {
            String query = normalizeQuery(rawQuery);
            AppRunResponse response = client.ask(query);
            audit(tenantId, actor, "SUCCESS", query.length(), response.answer().length(),
                    response.events().size(), response.references().size(),
                    elapsedMillis(started), null);
            return response;
        } catch (RuntimeException e) {
            String errorCode = e instanceof QianfanAppException app ? app.code() : "UNEXPECTED";
            int queryLength = rawQuery == null ? 0 : rawQuery.trim().length();
            audit(tenantId, actor, "FAILED", Math.min(queryLength, MAX_QUERY_CHARS), 0, 0, 0,
                    elapsedMillis(started), errorCode);
            throw e;
        }
    }

    private static String normalizeQuery(String value) {
        String query = value == null ? "" : value.trim();
        if (query.isEmpty()) {
            throw QianfanAppException.invalid("数据库下钻 query 不能为空");
        }
        return query.length() <= MAX_QUERY_CHARS ? query : query.substring(0, MAX_QUERY_CHARS);
    }

    private static long elapsedMillis(long startedNanos) {
        return Math.max(0, (System.nanoTime() - startedNanos) / 1_000_000);
    }

    private void audit(String tenantId, String actor, String result, int queryLength,
            int answerLength, int eventCount, int referenceCount, long elapsedMs,
            String errorCode) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("result", result);
        detail.put("queryLength", queryLength);
        detail.put("answerLength", answerLength);
        detail.put("eventCount", eventCount);
        detail.put("referenceCount", referenceCount);
        detail.put("elapsedMs", elapsedMs);
        if (errorCode != null) {
            detail.put("errorCode", errorCode);
        }
        persistence.recordAudit(tenantId, actor, "AGENT",
                "QIANFAN_DB_APP_QUERY", "qianfan-database-app", detail);
    }
}
