package com.inloe.poc.app;

import com.inloe.poc.bid.tools.BidTool;
import com.inloe.poc.bid.tools.BidToolContext;
import com.inloe.poc.bid.tools.BidToolException;
import com.inloe.poc.bid.tools.BidToolLevel;
import com.inloe.poc.bid.tools.BidToolParam;
import com.inloe.poc.bid.tools.BidToolSpec;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Function;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 应用工坊 DSH 工具：通过 /internal/bid/tools/{name} 与任务令牌调用，
 * 身份（租户、创建人）全部来自令牌，工具本身只做参数收敛与服务调用。
 */
@Configuration
public class AppBidToolsConfig {

    private static final String P_APP_ID = "appId";
    private static final String P_ACCESS_MODE = "accessMode";
    private static final String P_ACCESS_ROLES = "accessRoles";
    private static final String P_ACCESS_USERS = "accessUsers";

    @Bean
    public BidTool inloeAppListTool(AppService service) {
        BidToolSpec spec = new BidToolSpec("inloe_app_list", "我的应用列表", BidToolLevel.T1,
                "列出当前账号在应用工坊创建的应用（ID、名称、slug、状态、访问方式、当前版本），可按关键词过滤。只读。",
                List.of(BidToolParam.string("keyword", false, "按名称/访问标识/描述模糊过滤")));
        return tool(spec, (actor, params) -> {
            List<Map<String, Object>> items = service.listApps(actor, str(params.get("keyword")), true);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("total", items.size());
            result.put("items", items);
            return result;
        });
    }

    @Bean
    public BidTool inloeAppStatusTool(AppService service) {
        BidToolSpec spec = new BidToolSpec("inloe_app_status", "应用状态详情", BidToolLevel.T1,
                "读取应用详情：名称、访问方式、当前/已部署版本、文件版本列表、运行时状态、访问 URL 与清单。只读。",
                List.of(BidToolParam.integer(P_APP_ID, true, "应用 ID（inloe_app_spec_save 返回的 appId）")));
        return tool(spec, (actor, params) -> service.status(appId(params), actor, true));
    }

    @Bean
    public BidTool inloeAppSpecSaveTool(AppService service) {
        BidToolSpec spec = new BidToolSpec("inloe_app_spec_save", "保存应用规格", BidToolLevel.T1,
                "创建应用草稿或更新已有应用的规格（名称、描述、访问标识、访问方式）。"
                        + "accessMode 默认 AUTH（授权登录访问），用户要求免登录直接访问时传 PUBLIC。",
                List.of(
                        BidToolParam.integer(P_APP_ID, false, "已有应用 ID；不传则新建应用"),
                        BidToolParam.string("name", false, "应用名称（新建时必填）"),
                        BidToolParam.string("description", false, "应用简介（一句话说明用途）"),
                        BidToolParam.string("slug", false, "访问标识，3-41 位小写字母/数字/连字符；不传自动生成"),
                        BidToolParam.string(P_ACCESS_MODE, false, "访问方式：AUTH（授权登录访问，默认）或 PUBLIC（免登录公开访问）"),
                        BidToolParam.string(P_ACCESS_ROLES, false, "授权角色，英文逗号分隔（ADMIN,APPROVER,ANALYST,SUBMITTER）；留空表示所有登录用户"),
                        BidToolParam.string(P_ACCESS_USERS, false, "指定授权用户 ID，英文逗号分隔；留空表示不限制用户")));
        return tool(spec, (actor, params) -> service.saveSpec(actor, optionalAppId(params),
                str(params.get("name")), str(params.get("description")), str(params.get("slug")),
                str(params.get(P_ACCESS_MODE)), optionalCsv(params.get(P_ACCESS_ROLES)),
                optionalCsv(params.get(P_ACCESS_USERS))));
    }

    @Bean
    public BidTool inloeAppFilesWriteTool(AppService service) {
        BidToolSpec spec = new BidToolSpec("inloe_app_files_write", "写入应用文件版本", BidToolLevel.T2,
                "把应用静态文件写入新版本。推荐传 blueprint 紧凑蓝图对象，由服务端生成 index.html/styles.css/app.js"
                        + "（含增删改查、localStorage、搜索筛选、统计、CSV 导出）；也可直接传 files 静态文件数组"
                        + "（需含 index.html，平铺根目录，总计约 480KB）。两种方式二选一，服务端会自动生成 inloe-app.json 清单。",
                List.of(
                        BidToolParam.integer(P_APP_ID, true, "应用 ID"),
                        BidToolParam.object("blueprint", false,
                                "紧凑应用蓝图：{title,desc,layout(list|table|cards|dashboard),itemLabel,"
                                        + "fields:'title:text,done:checkbox,priority:select:高|中|低,due:date',"
                                        + "features:'add,edit,delete,search,filter,stats,export'}；"
                                        + "fields 类型支持 text/textarea/number/date/checkbox/select:选项1|选项2"),
                        BidToolParam.array("files", false, "静态文件数组：[{path:'index.html',content:'完整HTML文本'},...]"),
                        BidToolParam.string("note", false, "版本说明")));
        return tool(spec, (actor, params) -> {
            Object files = params.get("files");
            Object blueprint = params.get("blueprint");
            List<?> list = files instanceof List<?> raw ? raw : List.of();
            return service.saveFiles(actor, appId(params), list, blueprint, str(params.get("note")));
        });
    }

    @Bean
    public BidTool inloeAppPreviewTool(AppService service) {
        BidToolSpec spec = new BidToolSpec("inloe_app_preview", "预览应用", BidToolLevel.T1,
                "检查当前版本是否可预览，返回预览地址、入口 URL、文件大小与清单。不部署、只读。",
                List.of(BidToolParam.integer(P_APP_ID, true, "应用 ID")));
        return tool(spec, (actor, params) -> service.preview(actor, appId(params)));
    }

    @Bean
    public BidTool inloeAppDeployTool(AppService service) {
        BidToolSpec spec = new BidToolSpec("inloe_app_deploy", "部署应用", BidToolLevel.T3,
                "把指定版本（默认当前版本）部署到 inloe-apps 容器命名空间，生成独立 Deployment + Service，"
                        + "返回访问 URL 与运行时状态。T3 操作，执行前需要用户审批。",
                List.of(
                        BidToolParam.integer(P_APP_ID, true, "应用 ID"),
                        BidToolParam.integer("version", false, "要部署的版本号；不传部署当前最新版本"),
                        BidToolParam.string(P_ACCESS_MODE, false, "同时设置访问方式：AUTH（默认）或 PUBLIC"),
                        BidToolParam.string(P_ACCESS_ROLES, false, "同时设置授权角色，英文逗号分隔"),
                        BidToolParam.string(P_ACCESS_USERS, false, "同时设置授权用户 ID，英文逗号分隔")));
        return tool(spec, (actor, params) -> service.deploy(actor, appId(params), optionalInt(params.get("version")),
                str(params.get(P_ACCESS_MODE)), optionalCsv(params.get(P_ACCESS_ROLES)),
                optionalCsv(params.get(P_ACCESS_USERS))));
    }

    @Bean
    public BidTool inloeAppAccessSetTool(AppService service) {
        BidToolSpec spec = new BidToolSpec("inloe_app_access_set", "设置应用访问方式", BidToolLevel.T3,
                "修改应用访问方式：PUBLIC 免登录公开访问；AUTH 需要 Inloe 登录，可进一步限制角色或用户名单。"
                        + "T3 操作，执行前需要用户审批。",
                List.of(
                        BidToolParam.integer(P_APP_ID, true, "应用 ID"),
                        BidToolParam.string(P_ACCESS_MODE, true, "访问方式：PUBLIC 或 AUTH"),
                        BidToolParam.string(P_ACCESS_ROLES, false, "授权角色，英文逗号分隔；留空表示所有登录用户"),
                        BidToolParam.string(P_ACCESS_USERS, false, "授权用户 ID，英文逗号分隔；留空表示不限制用户")));
        return tool(spec, (actor, params) -> service.setAccess(actor, appId(params),
                str(params.get(P_ACCESS_MODE)), optionalCsv(params.get(P_ACCESS_ROLES)),
                optionalCsv(params.get(P_ACCESS_USERS))));
    }

    @Bean
    public BidTool inloeAppRollbackTool(AppService service) {
        BidToolSpec spec = new BidToolSpec("inloe_app_rollback", "回滚应用版本", BidToolLevel.T3,
                "把已部署应用回滚到指定历史版本。T3 操作，执行前需要用户审批。",
                List.of(
                        BidToolParam.integer(P_APP_ID, true, "应用 ID"),
                        BidToolParam.integer("version", true, "目标历史版本号")));
        return tool(spec, (actor, params) -> {
            Integer version = optionalInt(params.get("version"));
            if (version == null) {
                throw BidToolException.badParam("version 必填");
            }
            return service.rollback(actor, appId(params), version);
        });
    }

    @Bean
    public BidTool inloeAppStopTool(AppService service) {
        BidToolSpec spec = new BidToolSpec("inloe_app_stop", "停止应用", BidToolLevel.T3,
                "停止应用运行时（副本数缩为 0，访问入口返回 503），数据与版本保留。T3，需要审批。",
                List.of(BidToolParam.integer(P_APP_ID, true, "应用 ID")));
        return tool(spec, (actor, params) -> service.stop(actor, appId(params)));
    }

    @Bean
    public BidTool inloeAppRestartTool(AppService service) {
        BidToolSpec spec = new BidToolSpec("inloe_app_restart", "重启应用", BidToolLevel.T3,
                "重新启动已部署应用（副本数恢复为 1）。T3，需要审批。",
                List.of(BidToolParam.integer(P_APP_ID, true, "应用 ID")));
        return tool(spec, (actor, params) -> service.restart(actor, appId(params)));
    }

    @Bean
    public BidTool inloeAppDeleteTool(AppService service) {
        BidToolSpec spec = new BidToolSpec("inloe_app_delete", "删除应用", BidToolLevel.T3,
                "删除应用及其全部容器运行时资源、版本与绑定，不可恢复。T3，需要审批。",
                List.of(BidToolParam.integer(P_APP_ID, true, "应用 ID")));
        return tool(spec, (actor, params) -> service.delete(actor, appId(params)));
    }

    private static BidTool tool(BidToolSpec spec, BiFunction<AppService.Actor, Map<String, Object>, Map<String, Object>> handler) {
        return new LambdaBidTool(spec, handler);
    }

    private static long appId(Map<String, Object> params) {
        Object raw = params.get(P_APP_ID);
        if (raw instanceof Number number) {
            return number.longValue();
        }
        if (raw instanceof String text && !text.isBlank()) {
            try {
                return Long.parseLong(text.trim());
            } catch (NumberFormatException ignored) {
                // 落到统一参数错误
            }
        }
        throw BidToolException.badParam("appId 必填且必须是应用 ID 数字");
    }

    private static Long optionalAppId(Map<String, Object> params) {
        if (params.get(P_APP_ID) == null || String.valueOf(params.get(P_APP_ID)).isBlank()) {
            return null;
        }
        return appId(params);
    }

    private static Integer optionalInt(Object raw) {
        if (raw instanceof Number number) {
            return number.intValue();
        }
        if (raw instanceof String text && !text.isBlank()) {
            try {
                return Integer.parseInt(text.trim());
            } catch (NumberFormatException ignored) {
                throw BidToolException.badParam("version 必须是整数");
            }
        }
        return null;
    }

    private static String str(Object raw) {
        return raw == null ? null : String.valueOf(raw);
    }

    private static List<String> optionalCsv(Object raw) {
        if (raw == null) {
            return null;
        }
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) {
            return List.of();
        }
        List<String> values = new ArrayList<>();
        for (String part : text.split("[,，\\s]+")) {
            if (!part.isBlank()) {
                values.add(part.trim());
            }
        }
        return values;
    }

    /** 统一把领域异常转成工具契约错误码，保留状态码。 */
    private static final class LambdaBidTool implements BidTool {
        private final BidToolSpec spec;
        private final BiFunction<AppService.Actor, Map<String, Object>, Map<String, Object>> handler;

        private LambdaBidTool(BidToolSpec spec,
                BiFunction<AppService.Actor, Map<String, Object>, Map<String, Object>> handler) {
            this.spec = spec;
            this.handler = handler;
        }

        @Override
        public BidToolSpec spec() {
            return spec;
        }

        @Override
        public Map<String, Object> execute(BidToolContext context, Map<String, Object> params) {
            try {
                return handler.apply(AppService.Actor.ofTool(context), params == null ? Map.of() : params);
            } catch (AppException e) {
                throw new BidToolException(e.status(), e.code(), e.getMessage());
            }
        }
    }
}
