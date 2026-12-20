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

/** HR 岗位人才推荐（T1）：按岗位名称/标准岗位/岗位编码输出五步评分推荐人选，只读。 */
@Component
public class HrTalentRecommendTool implements BidTool {

    private final HrBridgeClient bridge;
    private final BidToolSpec spec;

    public HrTalentRecommendTool(HrBridgeClient bridge) {
        this.bridge = bridge;
        this.spec = new BidToolSpec("inloe_hr_talent_recommend", "HR岗位人才推荐", BidToolLevel.T1,
                "按岗位关键词（岗位名称/标准岗位名称/岗位编码）推荐最适合人选，返回综合评分与五步评分构成"
                        + "（经验、能力、绩效、潜力等）。只读；评分口径与数据缺口需结合本体约束说明。",
                List.of(
                        BidToolParam.string("keyword", true, "岗位名称/标准岗位名称/岗位编码，最长 100 字符"),
                        BidToolParam.integer("top", false, "输出候选人数 1..20，默认 10"),
                        BidToolParam.number("minWorkYears", false, "最小工龄（年）0..60"),
                        BidToolParam.number("maxWorkYears", false, "最大工龄（年）0..60"),
                        BidToolParam.integer("pool", false, "人才池粗筛上限 50..1000，默认 300")));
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
        Integer pool = HrToolSupport.asInt(params, "pool");
        Double minWorkYears = HrToolSupport.asDouble(params, "minWorkYears");
        Double maxWorkYears = HrToolSupport.asDouble(params, "maxWorkYears");
        HrToolSupport.checkRange("top", top, 1, 20);
        HrToolSupport.checkRange("pool", pool, 50, 1000);
        HrToolSupport.checkRange("minWorkYears", minWorkYears, 0, 60);
        HrToolSupport.checkRange("maxWorkYears", maxWorkYears, 0, 60);
        if (minWorkYears != null && maxWorkYears != null && minWorkYears > maxWorkYears) {
            throw BidToolException.badParam("minWorkYears 不能大于 maxWorkYears");
        }
        return bridge.post("/hr/talent/recommend", HrBridgeClient.body(
                "keyword", keyword,
                "top", top,
                "pool", pool,
                "minWorkYears", minWorkYears,
                "maxWorkYears", maxWorkYears));
    }
}
