package com.inloe.poc.bid.tools;

import com.inloe.poc.bid.BidConstants;
import com.inloe.poc.bid.BidDocumentRepository;
import com.inloe.poc.bid.BidDocumentView;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 文档列表（T1）：按类型/投标人筛选项目内文件，供登记与解析前核对。 */
@Component
public class BidDocumentListTool implements BidTool {

    private final BidDocumentRepository documents;
    private final BidToolSpec spec;

    public BidDocumentListTool(BidDocumentRepository documents) {
        this.documents = documents;
        this.spec = new BidToolSpec("inloe_bid_document_list", "文档列表", BidToolLevel.T1,
                "列出项目内招采文件（文件名、类型、投标人、上传与解析状态），可按 kind/subject 过滤。",
                List.of(
                        BidToolParam.enumOf("kind", false, "文件类型", BidConstants.DOC_KINDS),
                        BidToolParam.string("subject", false, "投标人全称（模糊匹配）"),
                        BidToolParam.integer("limit", false, "返回条数，默认 50，上限 200")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        String projectId = requireProject(context);
        int limit = clamp(params.get("limit"), 50, 1, 200);
        List<BidDocumentView> found = documents.list(context.tenantId(), projectId,
                str(params.get("kind")), str(params.get("subject")), limit);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", BidConstants.SCHEMA_VERSION);
        result.put("tenantId", context.tenantId());
        result.put("projectId", projectId);
        result.put("count", found.size());
        result.put("documents", found.stream().map(BidDocumentView::toMap).toList());
        return result;
    }

    static String requireProject(BidToolContext context) {
        if (context.projectId() == null || context.projectId().isBlank()) {
            throw BidToolException.badParam("令牌未绑定项目，无法访问项目数据");
        }
        return context.projectId();
    }

    static int clamp(Object value, int fallback, int min, int max) {
        int n = value instanceof Number number ? number.intValue() : fallback;
        return Math.max(min, Math.min(max, n));
    }

    static String str(Object value) {
        if (value == null) {
            return null;
        }
        String s = String.valueOf(value).trim();
        return s.isEmpty() ? null : s;
    }
}
