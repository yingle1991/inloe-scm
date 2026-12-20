package com.inloe.poc.knowledge;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.KnowledgeBaseListResponse;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.QueryRequest;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.QueryResponse;
import com.inloe.poc.persistence.TaskPersistence;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

/**
 * 千帆知识库业务编排：角色校验、默认配置回退、query 截断与审计。
 * 与问数一致，仅 ANALYST / ADMIN 可使用；AK/SK 由客户端从环境变量读取，不经业务侧落库。
 */
@Service
public class QianfanKnowledgeService {

    private static final Set<String> ALLOWED_TYPES = Set.of("fulltext", "semantic", "hybrid");
    private static final int MAX_QUERY_CHARS = 1024;
    private static final int DEFAULT_PAGE_SIZE = 10;
    private static final int MAX_PAGE_SIZE = 100;
    private static final int DEFAULT_TOP = 6;

    private final QianfanKnowledgeClient client;
    private final QianfanKnowledgeProperties props;
    private final TaskPersistence persistence;

    public QianfanKnowledgeService(
            QianfanKnowledgeClient client,
            QianfanKnowledgeProperties props,
            TaskPersistence persistence) {
        this.client = client;
        this.props = props;
        this.persistence = persistence;
    }

    public KnowledgeBaseListResponse list(PilotUserPrincipal user, String projectId,
            Integer pageNo, Integer pageSize) {
        requireAccess(user);
        return listInternal(projectId, pageNo, pageSize);
    }

    /** 内部数字员工工具入口：角色由内部令牌与工具分级控制，调用审计由工具分发层负责。 */
    public KnowledgeBaseListResponse listForTool(String projectId, Integer pageNo, Integer pageSize) {
        return listInternal(projectId, pageNo, pageSize);
    }

    private KnowledgeBaseListResponse listInternal(String projectId, Integer pageNo, Integer pageSize) {
        String resolvedProject = resolveProject(projectId);
        int page = pageNo == null ? 1 : Math.max(1, pageNo);
        int size = pageSize == null
                ? DEFAULT_PAGE_SIZE
                : Math.min(MAX_PAGE_SIZE, Math.max(1, pageSize));
        return client.describeKnowledgeBases(resolvedProject, page, size);
    }

    public QueryResponse query(PilotUserPrincipal user, QueryRequest request) {
        requireAccess(user);
        return queryInternal(user.tenantId(), user.userId(), "HUMAN", request);
    }

    /** 内部数字员工工具入口：审计 actor 为任务标识，actorType=AGENT；不记录 query 原文与切片内容。 */
    public QueryResponse queryForTool(String tenantId, String taskId, QueryRequest request) {
        String actor = taskId == null || taskId.isBlank() ? "gateway" : taskId;
        return queryInternal(tenantId, actor, "AGENT", request);
    }

    private QueryResponse queryInternal(String tenantId, String actor, String actorType,
            QueryRequest request) {
        long started = System.nanoTime();
        List<String> kbIds = resolveKnowledgebaseIds(request.knowledgebaseIds());
        String query = normalizeQuery(request.query());
        String type = normalizeType(request.type());
        int top = request.top() == null ? DEFAULT_TOP : request.top();
        String rerankModelName = firstNonBlank(request.rerankModelName(), props.rerankModelName());
        if (rerankModelName.isEmpty()) {
            throw QianfanKnowledgeException.unavailable(
                    "未配置千帆知识库 rerank 模型（INLOE_QIANFAN_RERANK_MODEL 或请求 rerankModelName）");
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", type);
        body.put("query", query);
        body.put("knowledgebase_ids", kbIds);
        body.put("rerankModelName", rerankModelName);
        body.put("top", top);
        body.put("skip", request.skip() == null ? 0 : request.skip());
        if (request.rankScoreThreshold() != null) {
            body.put("rank_score_threshold", request.rankScoreThreshold());
        }
        String projectId = firstNonBlank(request.projectId(), props.projectId());
        if (!projectId.isEmpty()) {
            body.put("projectId", projectId);
        }
        if (request.metadataFilters() != null) {
            body.put("metadata_filters", request.metadataFilters());
        }
        if (request.expandChunk() != null) {
            body.put("expand_chunk", request.expandChunk());
        }
        if (request.enableCache() != null) {
            body.put("enable_cache", request.enableCache());
        }
        if (request.pipelineConfig() != null) {
            body.put("pipeline_config", request.pipelineConfig());
        }

        try {
            QueryResponse result = client.queryKnowledge(body);
            audit(tenantId, actor, actorType, "SUCCESS", kbIds, query.length(), top,
                    result.chunks().size(), elapsedMillis(started), null);
            return result;
        } catch (RuntimeException e) {
            String errorCode = e instanceof QianfanKnowledgeException kb ? kb.code() : "UNEXPECTED";
            audit(tenantId, actor, actorType, "FAILED", kbIds, query.length(), top, 0,
                    elapsedMillis(started), errorCode);
            throw e;
        }
    }

    private static void requireAccess(PilotUserPrincipal user) {
        if (!"ANALYST".equals(user.role()) && !"ADMIN".equals(user.role())) {
            throw new AccessDeniedException("知识库检索仅对分析岗开放");
        }
    }

    private String resolveProject(String projectId) {
        String resolved = firstNonBlank(projectId, props.projectId());
        if (resolved.isEmpty()) {
            throw QianfanKnowledgeException.invalid(
                    "缺少 projectId（请求未传且未配置 INLOE_QIANFAN_PROJECT_ID）");
        }
        return resolved;
    }

    private List<String> resolveKnowledgebaseIds(List<String> requested) {
        List<String> source = requested == null || requested.isEmpty()
                ? props.knowledgebaseIds()
                : requested;
        Set<String> ids = new LinkedHashSet<>();
        for (String item : source) {
            if (item != null && !item.trim().isEmpty()) {
                ids.add(item.trim());
            }
        }
        if (ids.isEmpty()) {
            throw QianfanKnowledgeException.invalid(
                    "至少指定一个 knowledgebaseId（或配置 INLOE_QIANFAN_KNOWLEDGEBASE_IDS）");
        }
        return new ArrayList<>(ids);
    }

    private static String normalizeQuery(String value) {
        String query = value == null ? "" : value.trim();
        if (query.isEmpty()) {
            throw QianfanKnowledgeException.invalid("检索 query 不能为空");
        }
        return query.length() <= MAX_QUERY_CHARS ? query : query.substring(0, MAX_QUERY_CHARS);
    }

    private static String normalizeType(String value) {
        if (value == null || value.isBlank()) {
            return "hybrid";
        }
        String type = value.trim().toLowerCase(Locale.ROOT);
        if (!ALLOWED_TYPES.contains(type)) {
            throw QianfanKnowledgeException.invalid("检索策略只能是 fulltext、semantic 或 hybrid");
        }
        return type;
    }

    private static String firstNonBlank(String first, String second) {
        if (first != null && !first.trim().isEmpty()) {
            return first.trim();
        }
        return second == null ? "" : second.trim();
    }

    private static long elapsedMillis(long startedNanos) {
        return Math.max(0, (System.nanoTime() - startedNanos) / 1_000_000);
    }

    private void audit(String tenantId, String actor, String actorType, String result,
            List<String> kbIds, int queryLength, int top, int chunkCount, long elapsedMs,
            String errorCode) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("result", result);
        detail.put("queryLength", queryLength);
        detail.put("knowledgebaseIds", kbIds);
        detail.put("top", top);
        detail.put("chunkCount", chunkCount);
        detail.put("elapsedMs", elapsedMs);
        if (errorCode != null) {
            detail.put("errorCode", errorCode);
        }
        persistence.recordAudit(tenantId, actor, actorType,
                "QIANFAN_KB_QUERY", "qianfan-knowledge-base", detail);
    }
}
