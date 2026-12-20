package com.inloe.poc.org;

import com.inloe.poc.auth.AuthRepository;
import com.inloe.poc.bid.BidProjectRepository;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/** 用户管理：账号、角色、主组织与例外授权；口令只接受明文一次性加密。 */
@Service
public class UserAdminService {

    public static final Set<String> ROLES = Set.of("ADMIN", "SUBMITTER", "APPROVER", "ANALYST", "SUPPLIER");
    private static final Set<String> STATUSES = Set.of("ACTIVE", "DISABLED");

    private final AuthRepository users;
    private final OrgRepository orgs;
    private final PasswordEncoder encoder;
    private final BidProjectRepository projects;

    public UserAdminService(AuthRepository users, OrgRepository orgs, PasswordEncoder encoder,
            BidProjectRepository projects) {
        this.users = users;
        this.orgs = orgs;
        this.encoder = encoder;
        this.projects = projects;
    }

    public record UserView(
            String userId,
            String username,
            String displayName,
            String role,
            String orgId,
            String orgName,
            String projectId,
            String status,
            String lastLoginAt,
            List<String> grants) {
    }

    public record CreateRequest(String username, String password, String displayName, String role, String orgId,
            String projectId) {
        public CreateRequest(String username, String password, String displayName, String role, String orgId) {
            this(username, password, displayName, role, orgId, null);
        }
    }

    public record UpdateRequest(String displayName, String role, String orgId, String status,
            String newPassword, List<String> grants, String projectId) {
        public UpdateRequest(String displayName, String role, String orgId, String status,
                String newPassword, List<String> grants) {
            this(displayName, role, orgId, status, newPassword, grants, null);
        }
    }

    public List<UserView> list(String tenantId) {
        Map<String, String> names = orgs.names(tenantId);
        List<UserView> views = new ArrayList<>();
        for (AuthRepository.UserRow row : users.listUsers(tenantId)) {
            views.add(new UserView(row.userId(), row.username(), row.displayName(), row.role(),
                    row.orgId(), row.orgId() == null ? "未分配" : names.getOrDefault(row.orgId(), row.orgId()),
                    row.projectId(), row.status(),
                    row.lastLoginAt() == null ? null : row.lastLoginAt().toString(),
                    orgs.grantedOrgIds(row.userId())));
        }
        return views;
    }

    public String create(String tenantId, CreateRequest request) {
        String username = required(request.username(), "用户名", 64);
        if (!username.matches("[A-Za-z0-9_.@-]{3,64}")) {
            throw new OrgException("用户名仅允许字母、数字、下划线、点、@ 和连字符，长度 3-64");
        }
        if (users.usernameExists(username)) {
            throw new OrgException("用户名已存在");
        }
        String display = required(request.displayName(), "显示名称", 128);
        String role = role(request.role());
        String orgId = requireOrg(tenantId, request.orgId());
        String password = password(request.password());
        String projectId = "SUPPLIER".equals(role) ? requireProject(tenantId, request.projectId()) : null;
        String userId = newId();
        users.insertUser(userId, username, encoder.encode(password), display, tenantId, orgId, role);
        if (projectId != null) {
            users.setProjectId(tenantId, userId, projectId);
        }
        return userId;
    }

    /** 只切换启停，保留角色、组织与例外授权。 */
    public void setStatus(String tenantId, String actorUserId, String userId, String status) {
        AuthRepository.UserRow target = users.listUsers(tenantId).stream()
                .filter(row -> row.userId().equals(userId))
                .findFirst()
                .orElseThrow(() -> new OrgException("用户不存在"));
        String value = status == null ? "" : status.trim().toUpperCase();
        if (!STATUSES.contains(value)) {
            throw new OrgException("状态只能是 ACTIVE 或 DISABLED");
        }
        if (actorUserId != null && actorUserId.equals(userId) && !"ACTIVE".equals(value)) {
            throw new OrgException("不能停用自己");
        }
        users.updateUser(tenantId, userId, target.displayName(), target.orgId(), target.role(), value);
    }

    public void update(String tenantId, String actorUserId, String userId, UpdateRequest request) {
        AuthRepository.UserRow target = users.listUsers(tenantId).stream()
                .filter(row -> row.userId().equals(userId))
                .findFirst()
                .orElseThrow(() -> new OrgException("用户不存在"));
        String display = required(request.displayName(), "显示名称", 128);        String role = role(request.role());
        String orgId = requireOrg(tenantId, request.orgId());
        String status = request.status() == null || request.status().isBlank()
                ? target.status() : request.status().trim().toUpperCase();
        if (!STATUSES.contains(status)) {
            throw new OrgException("状态只能是 ACTIVE 或 DISABLED");
        }
        if (actorUserId != null && actorUserId.equals(userId)
                && (!"ACTIVE".equals(status) || !"ADMIN".equals(role))) {
            throw new OrgException("不能停用自己或取消自己的管理员角色");
        }
        String projectId = "SUPPLIER".equals(role) ? requireProject(tenantId, request.projectId()) : null;
        users.updateUser(tenantId, userId, display, orgId, role, status);
        if (projectId != null) {
            users.setProjectId(tenantId, userId, projectId);
        }
        if (request.newPassword() != null && !request.newPassword().isBlank()) {
            users.resetPassword(tenantId, userId, encoder.encode(password(request.newPassword())));
        }
        List<String> grants = request.grants() == null ? List.of() : request.grants();
        for (String grant : grants) {
            requireOrg(tenantId, grant);
        }
        orgs.replaceGrants(userId, grants, actorUserId);
    }

    private String requireProject(String tenantId, String projectId) {
        String value = projectId == null ? "" : projectId.trim();
        if (value.isEmpty()) {
            throw new OrgException("投标工作台账号必须绑定投标项目");
        }
        projects.find(tenantId, value)
                .filter(project -> "BIDDER".equalsIgnoreCase(project.bidderRole()))
                .orElseThrow(() -> new OrgException("绑定项目不存在或不是投标项目"));
        return value;
    }

    private String requireOrg(String tenantId, String orgId) {
        String value = required(orgId, "所属组织", 32);
        orgs.find(tenantId, value).orElseThrow(() -> new OrgException("所属组织不存在"));
        return value;
    }

    private static String role(String value) {
        String role = value == null ? "" : value.trim().toUpperCase();
        if (!ROLES.contains(role)) {
            throw new OrgException("角色只能是 ADMIN / SUBMITTER / APPROVER / ANALYST / SUPPLIER");
        }
        return role;
    }

    private static String password(String value) {
        if (value == null || value.length() < 10
                || value.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new OrgException("口令至少 10 个字符且不超过 72 字节");
        }
        return value;
    }

    private static String required(String value, String label, int max) {
        String text = value == null ? "" : value.trim();
        if (text.isEmpty()) {
            throw new OrgException(label + "不能为空");
        }
        if (text.length() > max) {
            throw new OrgException(label + "过长（最多 " + max + " 字符）");
        }
        return text;
    }

    private static String newId() {
        String hex = UUID.randomUUID().toString().replace("-", "");
        return "usr_" + hex.substring(0, 22);
    }
}
