package com.inloe.poc.hr;

import com.inloe.poc.bid.tools.BidTool;
import com.inloe.poc.bid.tools.BidToolContext;
import com.inloe.poc.bid.tools.BidToolException;
import com.inloe.poc.bid.tools.BidToolLevel;
import com.inloe.poc.bid.tools.BidToolParam;
import com.inloe.poc.bid.tools.BidToolSpec;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** EvoOntology HR 本体语义浏览（T1）：按关键词检索术语/映射/关系/约束，只读。 */
@Component
public class HrOntologyBrowseTool implements BidTool {

    private final HrBridgeClient bridge;
    private final BidToolSpec spec;

    public HrOntologyBrowseTool(HrBridgeClient bridge) {
        this.bridge = bridge;
        this.spec = new BidToolSpec("inloe_hr_ontology_browse", "HR本体语义浏览", BidToolLevel.T1,
                "浏览 EvoOntology HR 语义层：按关键词检索术语(term)、表列映射(mapping)、关系(relation)、"
                        + "约束(constraint)或全部(all)。不支持全量枚举；每次最多返回 6 条。只读。",
                List.of(
                        BidToolParam.string("query", true, "检索关键词/业务概念（如 财务核算专员、在职、岗位说明书），最长 200 字符"),
                        BidToolParam.enumOf("kind", false,
                                "浏览类型：term 术语（默认）、mapping 映射、relation 关系、constraint 约束、all",
                                List.of("term", "mapping", "relation", "constraint", "all")),
                        BidToolParam.integer("limit", false, "返回条数 1..6，默认 6")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        String query = HrToolSupport.requiredText(params, "query", 200);
        String kind = HrToolSupport.text(params, "kind");
        Integer limit = HrToolSupport.asInt(params, "limit");
        HrToolSupport.checkRange("limit", limit, 1, 6);
        return bridge.post("/hr/ontology/browse", HrBridgeClient.body(
                "query", query,
                "kind", kind == null || kind.isEmpty() ? null : kind,
                "limit", limit));
    }
}
