package com.inloe.poc.bid.tools;

import com.inloe.poc.bid.BidConstants;
import com.inloe.poc.bid.BidParseService;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 文档登记（T2）：确定文件类型与投标人；bid/boq 必须给出投标人全称。 */
@Component
public class BidDocumentRegisterTool implements BidTool {

    private final BidParseService parseService;
    private final BidToolSpec spec;

    public BidDocumentRegisterTool(BidParseService parseService) {
        this.parseService = parseService;
        this.spec = new BidToolSpec("inloe_bid_document_register", "文档登记", BidToolLevel.T2,
                "登记文件类型（tender/addendum/clarify/bid/boq/other）与投标人；"
                        + "documentId 与 runtimeFileId 二选一，bid/boq 必须提供 subject。",
                List.of(
                        BidToolParam.string("documentId", false, "文件主键（与 runtimeFileId 二选一）"),
                        BidToolParam.string("runtimeFileId", false, "网关内文件标识（与 documentId 二选一）"),
                        BidToolParam.enumOf("kind", true, "文件类型", BidConstants.DOC_KINDS),
                        BidToolParam.string("subject", false, "投标人全称（kind=bid/boq 必填）"),
                        BidToolParam.string("version", false, "版本号，如 V1.0")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        String projectId = BidDocumentListTool.requireProject(context);
        return parseService.register(context.tenantId(), projectId,
                BidDocumentListTool.str(params.get("documentId")),
                BidDocumentListTool.str(params.get("runtimeFileId")),
                BidDocumentListTool.str(params.get("kind")),
                BidDocumentListTool.str(params.get("subject")),
                BidDocumentListTool.str(params.get("version")));
    }
}
