package com.inloe.poc.bid.tools;

import com.inloe.poc.bid.BidConstants;
import com.inloe.poc.bid.BidExportService;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 产物列表（T1）：已导出的分派清单/解读报告句柄与校验值，供下载与版本核对。 */
@Component
public class BidArtifactListTool implements BidTool {

    private final BidExportService exports;
    private final BidToolSpec spec;

    public BidArtifactListTool(BidExportService exports) {
        this.exports = exports;
        this.spec = new BidToolSpec("inloe_bid_artifact_list", "产物列表", BidToolLevel.T1,
                "读取项目已导出的产物（分派清单/解读报告）句柄与校验值；只返回 artifactId 与 sha256，"
                        + "真实存储键不出参，下载走 download 字段。",
                List.of(
                        BidToolParam.enumOf("kind", false, "按类型过滤", BidConstants.ARTIFACT_KINDS),
                        BidToolParam.integer("limit", false, "返回条数，默认 20，上限 200")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        return exports.listArtifacts(context.tenantId(), BidDocumentListTool.requireProject(context),
                BidDocumentListTool.str(params.get("kind")),
                BidDocumentListTool.clamp(params.get("limit"), 20, 1, 200));
    }
}
