package com.inloe.poc.org;

import com.inloe.poc.auth.PilotUserPrincipal;
import java.util.LinkedHashSet;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 组织范围解析：管理员看整个租户；其他用户看本组织子树 + 例外授权子树。
 * 未绑定组织的存量账号回退到租户根组织，与历史数据归根策略一致。
 */
@Service
public class OrgScopeService {

    private static final Logger log = LoggerFactory.getLogger(OrgScopeService.class);

    private final OrgRepository orgs;

    public OrgScopeService(OrgRepository orgs) {
        this.orgs = orgs;
    }

    public OrgScope scopeFor(PilotUserPrincipal user) {
        if ("ADMIN".equals(user.role())) {
            return OrgScope.allOf(user.tenantId());
        }
        Set<String> ids = new LinkedHashSet<>();
        String primary = primaryOrgId(user);
        if (primary != null) {
            ids.addAll(orgs.subtreeIds(user.tenantId(), primary));
        }
        for (String granted : orgs.grantedOrgIds(user.userId())) {
            ids.addAll(orgs.subtreeIds(user.tenantId(), granted));
        }
        if (ids.isEmpty()) {
            log.warn("user {} has no org scope in tenant {}", user.userId(), user.tenantId());
        }
        return new OrgScope(user.tenantId(), false, ids);
    }

    /** 用户主组织：缺省时使用租户根组织，供任务/会话归属与数仓凭证解析。 */
    public String primaryOrgId(PilotUserPrincipal user) {
        if (user.orgId() != null && !user.orgId().isBlank()) {
            return user.orgId();
        }
        try {
            return orgs.ensureRoot(user.tenantId());
        } catch (RuntimeException e) {
            log.warn("ensure root org for tenant {} failed: {}", user.tenantId(), e.getMessage());
            return null;
        }
    }

    public boolean canSee(PilotUserPrincipal user, String orgId) {
        return scopeFor(user).canSee(orgId);
    }

    /** 存量数据 org_id 为空时按根组织处理，与迁移回填口径一致。 */
    public boolean canSeeData(PilotUserPrincipal user, String orgId) {
        OrgScope scope = scopeFor(user);
        if (scope.all()) {
            return true;
        }
        if (orgId != null && !orgId.isBlank()) {
            return scope.canSee(orgId);
        }
        String root = orgs.ensureRoot(user.tenantId());
        return scope.canSee(root);
    }

    public void requireVisible(PilotUserPrincipal user, String orgId) {
        if (!canSee(user, orgId)) {
            throw new OrgException("无权访问其他组织的数据");
        }
    }
}
