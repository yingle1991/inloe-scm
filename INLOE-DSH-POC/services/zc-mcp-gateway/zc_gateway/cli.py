#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""CLI 入口：
  python -m zc_gateway.cli list
  python -m zc_gateway.cli --role analyst call supplier_search --param keyword=盾石 --param limit=3
  python -m zc_gateway.cli --role ai_agent call deal_query --params '{"supplier_name":"...","date_from":"2025-07-01"}'
  python -m zc_gateway.cli audit --days 3 --status BLOCKED      # 查审计（拦截明细）
  python -m zc_gateway.cli audit --token-id zt-xxxx --tail 0    # 查某令牌的全部调用
  python -m zc_gateway.cli audit --trace 5483d60f --json        # 按 trace 看完整链路（含 SQL）
  python -m zc_gateway.cli adminpass set                        # 运维控制台管理员密码
  python -m zc_gateway.cli user add --username 张三 --role analyst  # 应用用户（Inloe 登录）
  python -m zc_gateway.cli serve --port 8710 --admin-port 8711  # 数据口 + 管理口（控制台 /admin/）
  python -m zc_gateway.cli token mint --role ai_agent --name harness-prod --user-name 张三
"""
import argparse
import json
import sys

from .config import identity_from_env
from .engine import Gateway
from .tools import TOOLS


def main(argv=None):
    p = argparse.ArgumentParser(prog="zc-gateway", description="招采数据 MCP 网关 CLI（骨架）")
    p.add_argument("--role", default=None, help="调用角色（analyst/ai_agent/business_user/auditor/guest）")
    p.add_argument("--user", default=None, help="调用人姓名（审计用）")
    p.add_argument("--platform", default="cli", help="来源平台（写审计）")
    sub = p.add_subparsers(dest="cmd", required=True)
    sub.add_parser("list", help="列出已注册工具")
    c = sub.add_parser("call", help="调用工具")
    c.add_argument("tool")
    c.add_argument("--params", default="{}", help="JSON 参数对象")
    c.add_argument("--param", action="append", default=[], help="k=v 形式，可重复；v 尝试按 JSON 解析")

    s = sub.add_parser("serve", help="以 Streamable HTTP（远程）方式启动服务（含运维控制台）")
    s.add_argument("--host", default="127.0.0.1", help="数据口监听地址（对外部署用 0.0.0.0）")
    s.add_argument("--port", type=int, default=8710, help="数据口端口（默认 8710）")
    s.add_argument("--admin-host", default="127.0.0.1",
                   help="管理口监听地址（默认仅本机；对外须加网络层管控）")
    s.add_argument("--admin-port", type=int, default=8711,
                   help="管理口端口（默认 8711；0 为关闭运维控制台）")

    t = sub.add_parser("token", help="远程模式令牌管理（config/tokens.json，仅存 sha256）")
    tsub = t.add_subparsers(dest="token_cmd", required=True)
    tm = tsub.add_parser("mint", help="铸发令牌（明文仅显示一次）")
    tm.add_argument("--role", required=True, help="角色（policy.json roles 中的角色，如 analyst/ai_agent/auditor）")
    tm.add_argument("--name", required=True, help="用途名，如 harness-prod")
    tm.add_argument("--user-id", default="")
    tm.add_argument("--user-name", default="")
    tm.add_argument("--dept", default="")
    tm.add_argument("--org-id", default="", help="绑定组织 ID（可选；招采数据按该组织企业令牌范围过滤）")
    tm.add_argument("--tenant-id", default="", help="绑定租户 ID（可选）")
    tm.add_argument("--company-name", default="", help="绑定公司全称（与组织/租户/公司编码绑定时必填）")
    tm.add_argument("--company-code", default="", help="绑定公司编码（可选）")
    tsub.add_parser("list", help="列出现有令牌（不含明文）")
    tr = tsub.add_parser("revoke", help="吊销令牌")
    tr.add_argument("--token-id", required=True)

    a = sub.add_parser("audit", help="查询审计日志（logs/audit-*.jsonl，按天回溯）")
    a.add_argument("--days", type=int, default=1, help="含今天在内回溯天数（默认 1，仅今天）")
    a.add_argument("--tail", type=int, default=20, help="最多显示最近 N 条明细（0=全部）")
    a.add_argument("--status", choices=["OK", "BLOCKED", "ERROR"], help="按状态过滤")
    a.add_argument("--tool", help="按工具名过滤，如 deal_query")
    a.add_argument("--token-id", dest="token_id", help="按令牌过滤，如 zt-xxxxxxxx")
    a.add_argument("--trace", help="按 trace_id 前缀过滤")
    a.add_argument("--actor-role", dest="audit_role", help="按角色过滤（analyst/ai_agent/...）")
    a.add_argument("--json", action="store_true", help="输出完整原始条目（含 SQL 与参数，敏感）")

    ap = sub.add_parser("adminpass", help="运维控制台管理员密码（config/admin.json，pbkdf2 存储）")
    apsub = ap.add_subparsers(dest="ap_cmd", required=True)
    aps = apsub.add_parser("set", help="设置/修改管理员密码（交互输入两次）")
    aps.add_argument("--stdin", action="store_true", help="从标准输入读一行（脚本化用）")
    apsub.add_parser("status", help="查看是否已设置密码")

    u = sub.add_parser("user", help="应用用户管理（config/users.json，仅存 pbkdf2；用于 Inloe 登录）")
    usub = u.add_subparsers(dest="user_cmd", required=True)
    ua = usub.add_parser("add", help="新增用户（交互输入两次密码）")
    ua.add_argument("--username", required=True)
    ua.add_argument("--role", required=True, help="角色（policy.json roles 中的角色）")
    ua.add_argument("--name", default="", help="姓名（留空用用户名）")
    ua.add_argument("--dept", default="", help="部门")
    ua.add_argument("--user-id", default="", help="工号/ID")
    ua.add_argument("--stdin", action="store_true", help="从标准输入读一行密码（脚本化用）")
    up = usub.add_parser("passwd", help="修改用户密码")
    up.add_argument("--username", required=True)
    up.add_argument("--stdin", action="store_true", help="从标准输入读一行密码（脚本化用）")
    usub.add_parser("list", help="列出用户（不含密码哈希）")
    for verb in ("enable", "disable"):
        ue = usub.add_parser(verb, help="%s用户" % ("启用" if verb == "enable" else "禁用"))
        ue.add_argument("--username", required=True)

    args = p.parse_args(argv)

    if args.cmd == "adminpass":
        from . import admin
        if args.ap_cmd == "status":
            print("管理员密码：%s（%s）" % (
                "已设置" if admin.password_set() else "未设置", admin.ADMIN_CONF_PATH))
            return 0
        if args.stdin:
            import sys as _sys
            pw = _sys.stdin.readline().strip()
            pw2 = pw
        else:
            import getpass
            pw = getpass.getpass("新密码（至少 8 位）: ")
            pw2 = getpass.getpass("再输一次: ")
        if len(pw) < 8:
            print("密码太短（至少 8 位）", file=sys.stderr)
            return 2
        if pw != pw2:
            print("两次输入不一致", file=sys.stderr)
            return 2
        admin.set_password(pw)
        print("已设置。控制台入口：http://127.0.0.1:8711/admin/（serve 时 --admin-port 默认 8711）")
        return 0

    if args.cmd == "user":
        from . import users
        from .config import load_policy
        if args.user_cmd == "list":
            rows = users.list_users()
            if not rows:
                print("（暂无用户；用 user add 新增）")
            for x in rows:
                print("%-20s %-14s %-8s %-12s %-12s %s" % (
                    x["username"], x["role"], x.get("name", ""),
                    "启用" if x.get("enabled", True) else "已禁用",
                    x.get("dept", ""), x.get("created_at", "")))
            return 0
        if args.user_cmd in ("enable", "disable"):
            ok = users.set_enabled(args.username, args.user_cmd == "enable")
            if ok:
                print("已%s用户 %s（既有会话在下次校验时失效）" % (
                    "启用" if args.user_cmd == "enable" else "禁用", args.username))
            else:
                print("未找到用户 %s" % args.username, file=sys.stderr)
                return 2
            return 0
        if args.user_cmd == "passwd":
            if not users.user_record(args.username):
                print("未找到用户 %s" % args.username, file=sys.stderr)
                return 2
        else:
            roles = load_policy().get("roles", {})
            if args.role not in roles:
                print("未知角色 '%s'；可选：%s" % (args.role, ", ".join(roles)), file=sys.stderr)
                return 2
        if args.stdin:
            pw = sys.stdin.readline().strip()
            pw2 = pw
        else:
            import getpass
            pw = getpass.getpass("密码（至少 %d 位）: " % users.MIN_PASSWORD_LEN)
            pw2 = getpass.getpass("再输一次: ")
        if pw != pw2:
            print("两次输入不一致", file=sys.stderr)
            return 2
        try:
            if args.user_cmd == "add":
                users.add_user(args.username, pw, args.role,
                               args.name, args.dept, args.user_id)
                print("已新增用户 %s（角色 %s）" % (args.username, args.role))
            else:
                users.set_password(args.username, pw)
                print("已修改 %s 的密码" % args.username)
        except ValueError as e:
            print(str(e), file=sys.stderr)
            return 2
        return 0

    if args.cmd == "serve":
        from .http_server import serve
        if args.admin_port:
            import threading
            from . import admin
            from .config import load_policy
            admin_httpd = admin.make_server(args.admin_host, args.admin_port, load_policy())
            threading.Thread(target=admin_httpd.serve_forever, daemon=True).start()
        serve(args.host, args.port)
        return 0

    if args.cmd == "token":
        from . import auth
        from .config import load_policy
        if args.token_cmd == "mint":
            roles = load_policy().get("roles", {})
            if args.role not in roles:
                print("未知角色 '%s'；可选：%s" % (args.role, ", ".join(roles)), file=sys.stderr)
                return 2
            try:
                raw, entry = auth.mint(
                    args.role, args.name, args.user_id, args.user_name, args.dept,
                    org_id=args.org_id, tenant_id=args.tenant_id,
                    company_name=args.company_name, company_code=args.company_code)
            except ValueError as e:
                print(str(e), file=sys.stderr)
                return 2
            print("令牌（仅本次显示，请立即保存并交付使用方）：")
            print("  " + raw)
            print("token_id=%s role=%s name=%s" % (entry["token_id"], entry["role"], entry["name"]))
            scope_text = " ".join("%s=%s" % (k, entry.get(k) or "-")
                                  for k in auth.SCOPE_FIELDS)
            print("scope: " + scope_text)
            return 0
        if args.token_cmd == "list":
            rows = auth.list_tokens()
            if not rows:
                print("（暂无令牌；用 token mint 铸发）")
            for x in rows:
                scope_text = "/".join(filter(None, (
                    x.get("org_id"), x.get("tenant_id"),
                    x.get("company_name"), x.get("company_code")))) or "-"
                print("%-12s %-22s %-14s %-6s %-12s %s scope=%s" % (
                    x["token_id"], x["name"], x["role"],
                    "启用" if x.get("enabled", True) else "已吊销",
                    x.get("user_name", ""), x.get("created_at", ""), scope_text))
            return 0
        if args.token_cmd == "revoke":
            ok = auth.revoke(args.token_id)
            print("已吊销 %s" % args.token_id if ok else "未找到 %s" % args.token_id)
            return 0

    if args.cmd == "list":
        for name, spec in TOOLS.items():
            print("%-18s %s" % (name, spec["description"].split("\n")[0]))
        return 0

    if args.cmd == "audit":
        from collections import Counter

        from . import audit
        from .config import load_policy
        pol = load_policy()
        entries = audit.query(pol, days=args.days, status=args.status, tool=args.tool,
                              credential_id=args.token_id, trace=args.trace,
                              actor_role=args.audit_role)
        cnt = Counter(e.get("result", {}).get("status", "?") for e in entries)
        print("审计目录：%s" % audit._audit_dir(pol))
        print("近 %d 天：共 %d 条 ｜ OK %d / BLOCKED %d / ERROR %d" % (
            max(1, args.days), len(entries),
            cnt.get("OK", 0), cnt.get("BLOCKED", 0), cnt.get("ERROR", 0)))
        show = entries if args.tail <= 0 else entries[-args.tail:]
        if args.json:
            for e in show:
                print(json.dumps(e, ensure_ascii=False, indent=2, default=str))
            return 0
        for e in show:
            r, a_, au = e.get("result", {}), e.get("actor", {}), e.get("auth", {})
            extra = r.get("block_reason") or ("rows=%s %s" % (r.get("row_count", 0), r.get("mask_level") or ""))
            print("%s ｜ %-7s ｜ %-9s ｜ %s/%s ｜ %-15s ｜ %-14s ｜ %s ｜ %sms ｜ %s" % (
                e.get("ts", ""), r.get("status", ""), a_.get("role", "") or "-",
                au.get("method", ""), au.get("credential_id") or "-",
                e.get("network", {}).get("client_ip", "") or "-",
                e.get("request", {}).get("tool", "") or "-",
                extra, e.get("duration_ms", "?"), str(e.get("trace_id", ""))[:8]))
        return 0

    params = json.loads(args.params)
    for kv in args.param:
        k, _, v = kv.partition("=")
        try:
            params[k] = json.loads(v)
        except Exception:
            params[k] = v

    gw = Gateway()
    result = gw.call(args.tool, params, identity_from_env(
        role=args.role, user=args.user, platform=args.platform))
    print(json.dumps(result, ensure_ascii=False, indent=2, default=str))
    return 0 if result.get("status") == "ok" else 1


if __name__ == "__main__":
    sys.exit(main())
