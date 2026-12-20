package com.inloe.poc.hr;

import com.inloe.poc.bid.tools.BidTool;
import com.inloe.poc.bid.tools.BidToolContext;
import com.inloe.poc.bid.tools.BidToolLevel;
import com.inloe.poc.bid.tools.BidToolParam;
import com.inloe.poc.bid.tools.BidToolSpec;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** HR 岗位人才储备（T1）：按岗位关键词输出 R/S 后备梯队分层与健康度，只读。 */
@Component
public class HrTalentReserveTool implements BidTool {

    private final HrBridgeClient bridge;
    private final BidToolSpec spec;

    public HrTalentReserveTool(HrBridgeClient bridge) {
        this.bridge = bridge;
        this.spec = new BidToolSpec("inloe_hr_talent_reserve", "HR岗位人才储备", BidToolLevel.T1,
                "按岗位关键词（岗位名称/标准岗位名称/岗位编码）输出后备梯队 R/S 分层、健康度与候选依据，只读。",
                List.of(
                        BidToolParam.string("keyword", true, "岗位名称/标准岗位名称/岗位编码，最长 100 字符"),
                        BidToolParam.integer("top", false, "R/S 各层输出人数 1..20，默认 10")));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        String keyword = HrToolSupport.noLeadingDash(
                HrToolSupport.requiredText(params, "keyword", 100), "keyword");
        Integer top = HrToolSupport.asInt(params, "top");
        HrToolSupport.checkRange("top", top, 1, 20);
        return bridge.post("/hr/talent/reserve", HrBridgeClient.body(
                "keyword", keyword,
                "top", top));
    }
}
