package com.inloe.poc.menu;

import com.inloe.poc.auth.PilotUserPrincipal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

/**
 * 菜单显隐管理员配置（看板#64）：管理员开关各菜单显示/隐藏，落 sys_menu_visibility
 * 持久化；前端按角色过滤后再叠加本配置（隐藏即不渲染，路由直达不拦截、后端权限不变）。
 * 公开公示（爬虫未启用）默认隐藏，管理员可在菜单管理打开；菜单管理本身不可隐藏防锁死。
 */
@Service
public class MenuVisibilityService {
    private final JdbcTemplate jdbc;
    public MenuVisibilityService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public record MenuDef(String key, String label, String group, String path,
                          boolean defaultVisible, boolean lockable) {}

    /** 与前端菜单目录一一对应（#61 四组结构）；新增菜单在此登记即可被配置。 */
    public static final List<MenuDef> MENUS = List.of(
            new MenuDef("workbench-home", "工作台首页", "招标审查", "/workbench", true, false),
            new MenuDef("my-reviews", "我的审查", "招标审查", "/workbench/reviews", true, false),
            new MenuDef("new-review", "新建审查", "招标审查", "/workbench/reviews/new", true, false),
            new MenuDef("issuer-rules", "审查规则库", "招标审查", "/issuer/rules", true, false),
            new MenuDef("issuer-audit", "审查轨迹", "招标审查", "/issuer/audit", true, false),
            new MenuDef("checklists", "标注清单", "招标审查", "/checklists", true, false),
            new MenuDef("coverage", "覆盖率看板", "招标审查", "/coverage", true, false),
            new MenuDef("price-match", "清单匹配", "投标报价", "/workbench/price-match", true, false),
            new MenuDef("price-list", "价格清单", "投标报价", "/workbench/price-list", true, false),
            new MenuDef("ingest-preview", "入库预览", "投标报价", "/workbench/ingest-preview", true, false),
            new MenuDef("ontology", "物料本体", "投标报价", "/workbench/ontology", true, false),
            new MenuDef("knowledge", "文档知识库", "知识资产", "/knowledge", true, false),
            new MenuDef("videos", "视频知识", "知识资产", "/videos", true, false),
            new MenuDef("agents", "数字员工", "知识资产", "/agents", true, false),
            new MenuDef("app-workshop", "应用工坊", "知识资产", "/app-workshop", true, false),
            new MenuDef("notice-sites", "公开公示", "知识资产", "/notice-sites", false, false),
            new MenuDef("orgs", "组织管理", "系统管理", "/orgs", true, false),
            new MenuDef("users", "用户管理", "系统管理", "/users", true, false),
            new MenuDef("models", "模型配置", "系统管理", "/models", true, false),
            new MenuDef("flow-templates", "流程模板", "系统管理", "/flow-templates", true, false),
            new MenuDef("usage", "用量统计", "系统管理", "/usage", true, false),
            new MenuDef("branding", "品牌设置", "系统管理", "/branding", true, false),
            new MenuDef("menu-admin", "菜单管理", "系统管理", "/menu-admin", true, true),
            new MenuDef("audit", "审计日志", "系统管理", "/audit", true, false));

    void ensureTable() {
        jdbc.execute("CREATE TABLE IF NOT EXISTS sys_menu_visibility ("
                + "tenant_id VARCHAR(64) NOT NULL, menu_key VARCHAR(64) NOT NULL,"
                + "visible TINYINT NOT NULL DEFAULT 1, updated_by VARCHAR(64),"
                + "updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP"
                + " ON UPDATE CURRENT_TIMESTAMP,"
                + "PRIMARY KEY (tenant_id, menu_key)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
    }

    /** 全员可读：返回全部菜单及当前显隐（未配置走默认）。表未迁移时回默认不阻断。 */
    public List<Map<String, Object>> list(PilotUserPrincipal u) {
        Map<String, Boolean> saved = new LinkedHashMap<>();
        try {
            ensureTable();
            for (var row : jdbc.queryForList(
                    "SELECT menu_key, visible FROM sys_menu_visibility WHERE tenant_id=?",
                    u.tenantId())) {
                saved.put(String.valueOf(row.get("menu_key")),
                        ((Number) row.get("visible")).intValue() != 0);
            }
        } catch (Exception e) {
            System.err.println("[menu] 显隐表读取跳过，用默认: " + e.getMessage());
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (MenuDef m : MENUS) {
            boolean visible = m.lockable() || saved.getOrDefault(m.key(), m.defaultVisible());
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("key", m.key()); v.put("label", m.label()); v.put("group", m.group());
            v.put("path", m.path()); v.put("visible", visible);
            v.put("defaultVisible", m.defaultVisible()); v.put("lockable", m.lockable());
            v.put("configured", saved.containsKey(m.key()));
            out.add(v);
        }
        return out;
    }

    /** 仅管理员：开关单个菜单显隐并持久化。 */
    public Map<String, Object> setVisible(PilotUserPrincipal u, String key, boolean visible) {
        if (u == null || !"ADMIN".equals(u.role()))
            throw new AccessDeniedException("仅管理员可配置菜单显隐");
        MenuDef def = MENUS.stream().filter(m -> m.key().equals(key)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("未知菜单: " + key));
        if (def.lockable() && !visible)
            throw new IllegalArgumentException("菜单管理不可隐藏，避免管理员锁死");
        ensureTable();
        jdbc.update("INSERT INTO sys_menu_visibility (tenant_id, menu_key, visible, updated_by)"
                        + " VALUES (?,?,?,?) ON DUPLICATE KEY UPDATE visible=VALUES(visible),"
                        + " updated_by=VALUES(updated_by)",
                u.tenantId(), key, visible ? 1 : 0, u.username());
        return Map.of("key", key, "visible", visible, "updated", true);
    }
}
