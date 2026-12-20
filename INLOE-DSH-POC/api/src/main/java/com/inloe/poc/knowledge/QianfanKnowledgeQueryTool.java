package com.inloe.poc.knowledge;

import com.inloe.poc.bid.tools.BidTool;
import com.inloe.poc.bid.tools.BidToolContext;
import com.inloe.poc.bid.tools.BidToolException;
import com.inloe.poc.bid.tools.BidToolLevel;
import com.inloe.poc.bid.tools.BidToolParam;
import com.inloe.poc.bid.tools.BidToolSpec;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.KnowledgeChunk;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.QueryRequest;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.QueryResponse;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 千帆知识库检索（T1）：按问题检索切片并返回来源、位置与相关度，只读。 */
@Component
public class QianfanKnowledgeQueryTool implements BidTool {

    private static final int MAX_TOP = 10;
    // 仅保留引用与定位所需元数据；coord/neighbour_chunks 等字段会把工具结果放大 5-10 倍。
    private static final Set<String> KEPT_META_KEYS = Set.of("title", "page_nums", "para_type", "word_count");

    private final QianfanKnowledgeService service;
    private final BidToolSpec spec;

    public QianfanKnowledgeQueryTool(QianfanKnowledgeService service) {
        this.service = service;
        this.spec = new BidToolSpec("inloe_kb_query", "知识库检索", BidToolLevel.T1,
                "按问题/关键词检索千帆知识库切片（RAG），返回来源文档、切片内容、位置与相关度分数。只读。",
                List.of(
                        BidToolParam.string("query", true, "检索问题/关键词，最长 1024 字符（自动截断）"),
                        BidToolParam.string("knowledgebaseIds", false,
                                "知识库 ID，多个用英文逗号分隔；缺省用服务端配置默认知识库"),
                        BidToolParam.enumOf("type", false,
                                "检索策略：hybrid 混合（默认）、semantic 语义、fulltext 全文",
                                List.of("hybrid", "semantic", "fulltext")),
                        BidToolParam.integer("top", false, "返回切片数 1..10，默认 6"),
                        BidToolParam.integer("skip", false, "跳过条数，默认 0")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        String query = params.get("query") instanceof String s ? s : null;
        List<String> knowledgebaseIds = parseKnowledgebaseIds(params.get("knowledgebaseIds"));
        String type = params.get("type") instanceof String s ? s : null;
        Integer top = asInt(params, "top");
        Integer skip = asInt(params, "skip");
        if (top != null && (top < 1 || top > MAX_TOP)) {
            throw BidToolException.badParam("inloe_kb_query.top 取值范围 1.." + MAX_TOP);
        }
        if (skip != null && skip < 0) {
            throw BidToolException.badParam("inloe_kb_query.skip 不能为负数");
        }
        List<String> kbScopeIds = context.kbScopeIds();
        if (!kbScopeIds.isEmpty()) {
            if (knowledgebaseIds == null || knowledgebaseIds.isEmpty()) {
                knowledgebaseIds = kbScopeIds;
            } else if (!kbScopeIds.containsAll(knowledgebaseIds)) {
                throw BidToolException.forbidden("任务已绑定唯一知识库，禁止查询其他知识库");
            }
        }
        QueryRequest request = new QueryRequest(null, query, knowledgebaseIds, type, top, skip,
                null, null, null, null, null, null);
        try {
            QueryResponse response = service.queryForTool(context.tenantId(), context.taskId(), request);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("source", "qianfan-knowledge-base");
            result.put("projectId", response.projectId());
            result.put("type", response.type());
            result.put("knowledgebaseIds", response.knowledgebaseIds());
            result.put("rerankModelName", response.rerankModelName());
            result.put("totalCount", response.totalCount());
            result.put("chunks", response.chunks().stream().map(QianfanKnowledgeQueryTool::chunkMap).toList());
            return result;
        } catch (QianfanKnowledgeException e) {
            throw QianfanKnowledgeListTool.toToolException(e);
        }
    }

    private static List<String> parseKnowledgebaseIds(Object value) {
        if (!(value instanceof String text) || text.isBlank()) {
            return null;
        }
        Set<String> ids = new LinkedHashSet<>();
        for (String part : text.split("[,，\\s]+")) {
            if (!part.isBlank()) {
                ids.add(part.trim());
            }
        }
        if (ids.size() > 50) {
            throw BidToolException.badParam("inloe_kb_query.knowledgebaseIds 最多 50 个");
        }
        return ids.isEmpty() ? null : new ArrayList<>(ids);
    }

    private static Map<String, Object> chunkMap(KnowledgeChunk chunk) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("chunkId", chunk.chunkId());
        map.put("knowledgebaseId", chunk.knowledgebaseId());
        map.put("documentId", chunk.documentId());
        map.put("documentName", chunk.documentName());
        map.put("chunkType", chunk.chunkType());
        map.put("content", chunk.content());
        map.put("retrievalScore", chunk.retrievalScore());
        map.put("rankScore", chunk.rankScore());
        map.put("position", chunk.position());
        map.put("meta", compactMeta(chunk.meta()));
        map.put("locations", chunk.locations());
        map.put("createTime", chunk.createTime());
        map.put("updateTime", chunk.updateTime());
        return map;
    }

    private static Map<String, Object> compactMeta(Map<String, Object> meta) {
        if (meta == null || meta.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> compact = new LinkedHashMap<>();
        KEPT_META_KEYS.forEach(key -> {
            if (meta.containsKey(key)) {
                compact.put(key, meta.get(key));
            }
        });
        return compact;
    }

    private static Integer asInt(Map<String, Object> params, String key) {
        Object value = params.get(key);
        return value instanceof Number n ? n.intValue() : null;
    }
}
