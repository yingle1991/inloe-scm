package com.inloe.poc.bid.tools;

import com.inloe.poc.bid.BidExportService;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 导出 Excel 分派清单（T4）：概览 + 全量分派 + 类别工作表 + 双维矩阵。 */
@Component
public class BidExportPlanTool implements BidTool {

    private final BidExportService exports;
    private final BidToolSpec spec;

    public BidExportPlanTool(BidExportService exports) {
        this.exports = exports;
        this.spec = new BidToolSpec("inloe_bid_export_plan", "导出分派清单", BidToolLevel.T4,
                "导出 Excel 分派清单：概览 + 全量分派表 + 类别工作表（废标红线/资格要求/评分项/格式/技术/"
                        + "待人工复核）+ 双维矩阵。每行给责任岗位、需准备材料、完成情况空列、依据定位与原文指纹，"
                        + "业务人员直接在上面回填；结论列取该条款最新一条 finding。",
                List.of(
                        BidToolParam.string("documentId", false, "限定某文档版本（可选）"),
                        BidToolParam.bool("includeDisabled", false, "连低信号条目一起导出，默认 false"),
                        BidToolParam.integer("limit", false, "条款条数上限，默认 1500，上限 3000")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        return exports.exportPlan(context.tenantId(), BidDocumentListTool.requireProject(context),
                BidDocumentListTool.str(params.get("documentId")),
                Boolean.TRUE.equals(params.get("includeDisabled")),
                BidDocumentListTool.clamp(params.get("limit"), 1500, 1, 3000),
                context.taskId());
    }
}
