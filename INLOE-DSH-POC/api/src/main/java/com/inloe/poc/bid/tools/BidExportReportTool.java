package com.inloe.poc.bid.tools;

import com.inloe.poc.bid.BidExportService;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 导出 Word 解读报告（T4）：概况 → 十类 → 红线/资格/评分/格式/技术/复核 → 矩阵 → 证据局限。 */
@Component
public class BidExportReportTool implements BidTool {

    private final BidExportService exports;
    private final BidToolSpec spec;

    public BidExportReportTool(BidExportService exports) {
        this.exports = exports;
        this.spec = new BidToolSpec("inloe_bid_export_report", "导出解读报告", BidToolLevel.T4,
                "导出 Word 招标文件解读报告。某类为 0 条时报告会明写「未识别到该类要求」，"
                        + "不留空让读者以为漏写；报告固定声明证据局限：不含 OCR、页码来自目录、"
                        + "正文可能截断需按定位回查。",
                List.of(
                        BidToolParam.string("documentId", false, "限定某文档版本（可选）"),
                        BidToolParam.bool("includeDisabled", false, "把低信号条目写进报告，默认 false"),
                        BidToolParam.integer("limit", false, "条款条数上限，默认 1500，上限 3000")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        return exports.exportReport(context.tenantId(), BidDocumentListTool.requireProject(context),
                BidDocumentListTool.str(params.get("documentId")),
                Boolean.TRUE.equals(params.get("includeDisabled")),
                BidDocumentListTool.clamp(params.get("limit"), 1500, 1, 3000),
                context.taskId());
    }
}
