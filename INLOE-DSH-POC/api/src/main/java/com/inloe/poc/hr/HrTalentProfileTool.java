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

/** HR 员工人才画像（T1）：按姓名或工号返回 Markdown 全景画像，只读。 */
@Component
public class HrTalentProfileTool implements BidTool {

    private final HrBridgeClient bridge;
    private final BidToolSpec spec;

    public HrTalentProfileTool(HrBridgeClient bridge) {
        this.bridge = bridge;
        this.spec = new BidToolSpec("inloe_hr_talent_profile", "HR人才画像", BidToolLevel.T1,
                "按姓名或工号查询员工人才画像/全景档案（任职、岗位、教育、职称、技能、绩效、九宫格、"
                        + "H/B/D、R/S 储备分层等）。重名时会返回候选工号列表，需用工号重查。只读。",
                List.of(
                        BidToolParam.string("key", true, "员工姓名或工号（工号可消除重名歧义），最长 64 字符"),
                        BidToolParam.enumOf("kind", false,
                                "画像视角：tech 技术序列、mgmt 管理序列、campus 校招；缺省为通用画像",
                                List.of("tech", "mgmt", "campus"))));
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        String key = HrToolSupport.noLeadingDash(HrToolSupport.requiredText(params, "key", 64), "key");
        String kind = HrToolSupport.text(params, "kind");
        if (kind != null && !kind.isEmpty() && !List.of("tech", "mgmt", "campus").contains(kind)) {
            throw BidToolException.badParam("kind 取值须为 tech/mgmt/campus");
        }
        return bridge.post("/hr/talent/profile", HrBridgeClient.body(
                "key", key,
                "kind", kind == null || kind.isEmpty() ? null : kind));
    }
}
