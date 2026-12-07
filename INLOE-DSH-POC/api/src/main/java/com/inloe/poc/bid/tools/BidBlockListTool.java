package com.inloe.poc.bid.tools;

import com.inloe.poc.bid.BidBlockStore;
import com.inloe.poc.bid.BidConstants;
import com.inloe.poc.bid.BidDocumentRepository;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 文本块查询（T1）：按文档/块类型/章节/关键词检索，供模型按需取证。 */
@Component
public class BidBlockListTool implements BidTool {

    private static final List<String> BLOCK_KINDS = List.of("para", "heading", "table_row");

    private final BidBlockStore blocks;
    private final BidDocumentRepository documents;
    private final BidToolSpec spec;

    public BidBlockListTool(BidBlockStore blocks, BidDocumentRepository documents) {
        this.blocks = blocks;
        this.documents = documents;
        this.spec = new BidToolSpec("inloe_bid_block_list", "文本块查询", BidToolLevel.T1,
                "分页查询解析出的原文块，可按 documentId/kind/chapter 过滤并按正文关键词检索；"
                        + "返回块序号与可读定位，用于引用原文。",
                List.of(
                        BidToolParam.string("documentId", false, "文件主键；为空则查项目内全部文档"),
                        BidToolParam.enumOf("kind", false, "块类型", BLOCK_KINDS),
                        BidToolParam.string("chapter", false, "章节标题（模糊匹配）"),
                        BidToolParam.string("query", false, "正文关键词（子串匹配）"),
                        BidToolParam.integer("offset", false, "起始偏移，默认 0"),
                        BidToolParam.integer("limit", false, "返回条数，默认 100，上限 500")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        String projectId = BidDocumentListTool.requireProject(context);
        int limit = BidDocumentListTool.clamp(params.get("limit"), 100, 1, 500);
        int offset = Math.max(0, BidDocumentListTool.clamp(params.get("offset"), 0, 0, 1_000_000));
        String documentId = BidDocumentListTool.str(params.get("documentId"));
        if (documentId != null && !documentId.isBlank()) {
            documents.find(context.tenantId(), projectId, documentId)
                    .orElseThrow(() -> BidToolException.documentNotFound(documentId));
        }

        Map<String, Object> page = blocks.query(context.tenantId(), projectId,
                documentId,
                BidDocumentListTool.str(params.get("kind")),
                BidDocumentListTool.str(params.get("chapter")),
                BidDocumentListTool.str(params.get("query")),
                offset, limit);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", BidConstants.SCHEMA_VERSION);
        result.put("tenantId", context.tenantId());
        result.put("projectId", projectId);
        result.putAll(page);
        return result;
    }
}
