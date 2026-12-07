package com.inloe.poc.bid.tools;

import com.inloe.poc.bid.BidParseService;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 文档解析（T3）：读取原件并整篇重建文本块，可重复执行。 */
@Component
public class BidDocumentParseTool implements BidTool {

    private final BidParseService parseService;
    private final BidToolSpec spec;

    public BidDocumentParseTool(BidParseService parseService) {
        this.parseService = parseService;
        this.spec = new BidToolSpec("inloe_bid_document_parse", "文档解析", BidToolLevel.T3,
                "解析已上传完成的文件，生成段落/标题/表格行文本块并回填章节与定位；"
                        + "同文档重解析会整篇替换旧块。",
                List.of(BidToolParam.string("documentId", true, "文件主键")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        String projectId = BidDocumentListTool.requireProject(context);
        String documentId = BidDocumentListTool.str(params.get("documentId"));
        if (documentId == null) {
            throw BidToolException.badParam("缺少必填参数：documentId");
        }
        return parseService.parse(context.tenantId(), projectId, documentId);
    }
}
