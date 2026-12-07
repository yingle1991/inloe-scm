package com.inloe.poc.bid.tools;

import com.inloe.poc.bid.BidClauseService;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 双维索引（T2）：给条款打内容主题，与十类归口交叉成矩阵；人工改判的主题保留。 */
@Component
public class BidIndexBuildTool implements BidTool {

    private final BidClauseService clauseService;
    private final BidToolSpec spec;

    public BidIndexBuildTool(BidClauseService clauseService) {
        this.clauseService = clauseService;
        this.spec = new BidToolSpec("inloe_bid_index_build", "主题索引", BidToolLevel.T2,
                "双维互索引：给项目条款打内容主题（人员/业绩/资质/财务/信誉/保证金/报价/交付…），"
                        + "与十类审查交叉成矩阵。词表锚点按真实标书实测，未命中写未归类，不硬塞主题；"
                        + "已人工改判主题的条目不被覆盖。",
                List.of(
                        BidToolParam.string("documentId", false, "限定某文档版本"),
                        BidToolParam.bool("includeDisabled", false, "是否连低信号条目一起索引（默认是）"),
                        BidToolParam.integer("limit", false, "处理条数上限，默认 500，上限 3000")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        String projectId = BidDocumentListTool.requireProject(context);
        Object includeDisabled = params.get("includeDisabled");
        boolean include = !Boolean.FALSE.equals(includeDisabled);
        return clauseService.indexBuild(context.tenantId(), projectId,
                BidDocumentListTool.str(params.get("documentId")), include,
                BidDocumentListTool.clamp(params.get("limit"), 500, 1, 3000));
    }
}
