package com.inloe.poc.hr;

import com.inloe.poc.bid.tools.BidTool;
import com.inloe.poc.bid.tools.BidToolContext;
import com.inloe.poc.bid.tools.BidToolException;
import com.inloe.poc.bid.tools.BidToolLevel;
import com.inloe.poc.bid.tools.BidToolParam;
import com.inloe.poc.bid.tools.BidToolSpec;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * EvoOntology HR 语义解析（T1）：把业务概念解析到术语、表列映射、关系、约束与证据。
 * 一次最多处理前 5 个概念，其余返回在 skipped 中。只读。
 */
@Component
public class HrOntologyResolveTool implements BidTool {

    private static final int MAX_MENTIONS = 20;

    private final HrBridgeClient bridge;
    private final BidToolSpec spec;

    public HrOntologyResolveTool(HrBridgeClient bridge) {
        this.bridge = bridge;
        this.spec = new BidToolSpec("inloe_hr_ontology_resolve", "HR本体语义解析", BidToolLevel.T1,
                "解析 HR 业务概念（如 财务核算专员、在职、岗位说明书、人才画像）到术语及表列映射(mapping)、"
                        + "关系(relation)、约束(constraint)、证据(evidence)。多个概念用逗号/顿号分隔；"
                        + "单次最多处理前 5 个。未命中时改用 inloe_hr_ontology_browse 查找短概念/别名后再解析。只读。",
                List.of(
                        BidToolParam.string("mentions", true,
                                "待解析业务概念，多个用逗号/顿号分隔（最多 20 个，本体单次最多处理前 5 个），如 财务核算专员,在职"),
                        BidToolParam.string("context", false, "可选上下文，用于多候选消歧，最长 500 字符")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        String mentionsRaw = HrToolSupport.requiredText(params, "mentions", 1000);
        List<String> mentions = parseMentions(mentionsRaw);
        if (mentions.isEmpty()) {
            throw BidToolException.badParam("mentions 至少包含一个业务概念");
        }
        String contextText = HrToolSupport.text(params, "context");
        if (contextText != null && contextText.length() > 500) {
            throw BidToolException.badParam("context 超长（上限 500 字符）");
        }
        return bridge.post("/hr/ontology/resolve", HrBridgeClient.body(
                "mentions", mentions,
                "context", contextText == null || contextText.isEmpty() ? null : contextText));
    }

    private static List<String> parseMentions(String raw) {
        Set<String> unique = new LinkedHashSet<>();
        for (String part : raw.split("[,，、;；]+")) {
            String item = part.trim();
            if (item.isEmpty()) {
                continue;
            }
            if (item.length() > 100) {
                throw BidToolException.badParam("单个概念超长（上限 100 字符）：" + item.substring(0, 20) + "…");
            }
            if (item.chars().anyMatch(ch -> (ch < 0x20 && ch != '\t' && ch != '\n' && ch != '\r') || ch == 0x7f)) {
                throw BidToolException.badParam("mentions 含非法控制字符");
            }
            unique.add(item);
            if (unique.size() > MAX_MENTIONS) {
                throw BidToolException.badParam("mentions 最多 " + MAX_MENTIONS + " 个");
            }
        }
        return new ArrayList<>(unique);
    }
}
