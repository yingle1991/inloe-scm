package com.inloe.poc.knowledge;

import com.inloe.poc.bid.tools.BidTool;
import com.inloe.poc.bid.tools.BidToolContext;
import com.inloe.poc.bid.tools.BidToolException;
import com.inloe.poc.bid.tools.BidToolLevel;
import com.inloe.poc.bid.tools.BidToolParam;
import com.inloe.poc.bid.tools.BidToolSpec;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.KnowledgeBaseListResponse;
import com.inloe.poc.knowledge.QianfanKnowledgeDtos.KnowledgeBaseView;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 千帆知识库列表（T1）：供数字员工确认可检索知识库与 ID，只读。 */
@Component
public class QianfanKnowledgeListTool implements BidTool {

    private final QianfanKnowledgeService service;
    private final BidToolSpec spec;

    public QianfanKnowledgeListTool(QianfanKnowledgeService service) {
        this.service = service;
        this.spec = new BidToolSpec("inloe_kb_list", "知识库列表", BidToolLevel.T1,
                "列出千帆知识库（ID、名称、描述、创建时间），用于确认可检索的知识库 ID。只读。",
                List.of(
                        BidToolParam.string("projectId", false, "千帆项目 ID，缺省用服务端配置"),
                        BidToolParam.integer("pageNo", false, "页码，默认 1"),
                        BidToolParam.integer("pageSize", false, "每页条数 1..100，默认 10")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        if (context != null && !context.kbScopeIds().isEmpty()) {
            throw BidToolException.forbidden("任务已绑定唯一知识库，禁止列举知识库");
        }
        Integer pageNo = asInt(params, "pageNo");
        Integer pageSize = asInt(params, "pageSize");
        if (pageNo != null && pageNo < 1) {
            throw BidToolException.badParam("inloe_kb_list.pageNo 须不小于 1");
        }
        if (pageSize != null && (pageSize < 1 || pageSize > 100)) {
            throw BidToolException.badParam("inloe_kb_list.pageSize 取值范围 1..100");
        }
        String projectId = params.get("projectId") instanceof String s ? s.trim() : null;
        try {
            KnowledgeBaseListResponse response = service.listForTool(projectId, pageNo, pageSize);
            List<Map<String, Object>> items = response.items().stream()
                    .map(QianfanKnowledgeListTool::itemMap)
                    .toList();
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("source", "qianfan-knowledge-base");
            result.put("projectId", response.projectId());
            result.put("pageNo", response.pageNo());
            result.put("pageSize", response.pageSize());
            result.put("total", response.total());
            result.put("items", items);
            return result;
        } catch (QianfanKnowledgeException e) {
            throw toToolException(e);
        }
    }

    private static Map<String, Object> itemMap(KnowledgeBaseView item) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", item.id());
        map.put("name", item.name());
        map.put("description", item.description());
        map.put("createdAt", item.createdAt());
        return map;
    }

    private static Integer asInt(Map<String, Object> params, String key) {
        Object value = params.get(key);
        return value instanceof Number n ? n.intValue() : null;
    }

    static BidToolException toToolException(QianfanKnowledgeException e) {
        int status = e.status() == null ? 502 : e.status().value();
        return new BidToolException(status, e.code(), e.getMessage());
    }
}
