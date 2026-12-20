package com.inloe.poc.bid.supplier;

import com.inloe.poc.auth.AuthRepository;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.bid.tools.BidTool;
import com.inloe.poc.bid.tools.BidToolContext;
import com.inloe.poc.bid.tools.BidToolException;
import com.inloe.poc.bid.tools.BidToolLevel;
import com.inloe.poc.bid.tools.BidToolSpec;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 企业资料概览（T1 只读）：按任务创建人解析账号所属企业，复用工作台同口径资料视图。
 * 仅管理员与供应商可用，企业主体优先账号绑定的 supplierSubject，其次组织。
 */
@Component
public class AssistantMaterialsOverviewTool implements BidTool {

    private static final Set<String> ROLES = Set.of("ADMIN", "SUPPLIER");

    private final AuthRepository users;
    private final SupplierMaterialService materials;
    private final BidToolSpec spec;

    public AssistantMaterialsOverviewTool(AuthRepository users, SupplierMaterialService materials) {
        this.users = users;
        this.materials = materials;
        this.spec = new BidToolSpec("inloe_materials_overview", "企业资料概览", BidToolLevel.T1,
                "读取当前账号所属企业的内部资料清单、解析/知识库映射状态、资质台账与有效期汇总；"
                        + "按租户+当前账号所属企业隔离，只读。",
                List.of());
    }

    @Override
    public BidToolSpec spec() {
        return spec;
    }

    @Override
    public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
        String userId = context.userId();
        if (userId == null || userId.isBlank()) {
            throw BidToolException.forbidden("缺少任务创建人身份，无法定位当前账号所属企业");
        }
        PilotUserPrincipal user = users.findById(context.tenantId(), userId)
                .filter(PilotUserPrincipal::isEnabled)
                .orElseThrow(() -> BidToolException.forbidden("任务创建人不存在或已停用"));
        if (!ROLES.contains(user.role())) {
            throw BidToolException.forbidden("当前角色无权查看企业资料");
        }
        String subject = enterpriseSubject(user);
        if (subject == null) {
            throw BidToolException.forbidden("当前账号未归属企业，请联系管理员配置所属组织");
        }
        Map<String, Object> view = materials.view(context.tenantId(), subject, LocalDate.now());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enterprise", subject);
        out.putAll(view);
        return out;
    }

    private static String enterpriseSubject(PilotUserPrincipal user) {
        String bound = trim(user.supplierSubject());
        if (bound != null) {
            return bound;
        }
        String orgId = trim(user.orgId());
        if (orgId != null) {
            return orgId;
        }
        return trim(user.orgName());
    }

    private static String trim(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }
}
