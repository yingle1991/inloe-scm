#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Streamable HTTP 远程服务（MCP 2025-06-18，单端点 /mcp，无状态）。

- 认证：Authorization: Bearer <token>（config/tokens.json 的 sha256 校验）；401 同样落审计。
- POST /mcp：JSON-RPC 请求 → application/json 应答；通知 → 202 Accepted。
- GET /mcp → 405（本服务不提供服务器推送流）；GET /health → 健康检查；其余 404。
- 启动：python -m zc_gateway.cli serve --host 0.0.0.0 --port 8710
- 生产建议：置于 nginx（TLS 终结）之后，仅放行应用区网段（见 README「远程模式」）。

零额外依赖（标准库 ThreadingHTTPServer + 既有引擎/审计）。
"""
import hashlib
import json
import os
import sys
import urllib.request
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, unquote_plus, urlsplit

from . import audit as audit_mod
from . import managed as managed_mod
from . import memory as memory_mod
from . import packages as packages_mod
from . import users as users_mod
from .auth import verify as verify_token
from .config import load_policy, register_policy_holder
from .engine import Gateway
from .rpc import handle_message

MAX_BODY = 1024 * 1024  # 1 MiB，JSON-RPC 报文上限
LOGIN_BODY = 16 * 1024  # 登录接口报文上限
MEMORY_BODY = 64 * 1024  # 记忆接口报文上限（50 条 × 500 字绰绰有余）


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    server_version = "zc-gateway/0.2"

    # ---------------- 应答工具 ----------------
    def _send_json(self, code, obj):
        body = json.dumps(obj, ensure_ascii=False, default=str).encode("utf-8")
        try:
            self.send_response(code)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        except (BrokenPipeError, ConnectionResetError):
            pass

    def _send_empty(self, code, extra_headers=None):
        try:
            self.send_response(code)
            for k, v in (extra_headers or {}).items():
                self.send_header(k, v)
            self.send_header("Content-Length", "0")
            self.end_headers()
        except (BrokenPipeError, ConnectionResetError):
            pass

    def _peer_ip(self):
        return self.client_address[0] if self.client_address else ""

    # ---------------- 认证 ----------------
    def _audit_blocked(self, reason, tool=""):
        """传输层拦截（缺令牌/无效令牌）同样写审计——方案 §7：被拦截的调用必须留痕。"""
        identity = {"role": "", "auth_method": "none", "client_ip": self._peer_ip()}
        audit_mod.write(self.server.policy, audit_mod.make_entry(
            uuid.uuid4().hex, identity, tool or "(未认证)", {}, 0, "BLOCKED",
            block_reason=reason))

    def _request_scope_headers(self):
        """读取组织数仓请求头（UTF-8 百分号编码，Java 侧 URLEncoder 编码）。"""
        def pick(name):
            raw = self.headers.get(name, "")
            return unquote_plus(raw).strip() if raw else ""

        return {
            "header_org_id": pick("X-Inloe-Org-Id"),
            "header_tenant_id": pick("X-Inloe-Tenant-Id"),
            "header_company_name": pick("X-Inloe-Company-Name"),
            "header_company_code": pick("X-Inloe-Company-Code"),
        }

    def _authenticate(self):
        """成功返回 (凭证记录, 身份 dict)；失败返回 (None, None) 并已应答。

        接受两种 Bearer 凭证：
          1. 服务令牌（config/tokens.json，zc_...）——机器身份；
          2. Inloe 登录会话令牌（/auth/v1/login 返回）——自然人身份，
             角色/脱敏/配额按该用户记录生效。
        """
        raw = ""
        authz = self.headers.get("Authorization", "")
        if authz.startswith("Bearer "):
            raw = authz[7:].strip()
        header_scope = self._request_scope_headers()
        entry = verify_token(raw) if raw else None
        if entry is not None:
            identity = {
                "role": entry.get("role", ""),
                "user_id": entry.get("user_id", ""),
                "user_name": entry.get("user_name", ""),
                "dept": entry.get("dept", ""),
                "platform": "http",
                "session_id": self.headers.get("Mcp-Session-Id", ""),
                "client_ip": self._peer_ip(),
                "auth_method": "token",
                "credential_id": entry.get("token_id", ""),
                "token_org_id": str(entry.get("org_id") or "").strip(),
                "token_tenant_id": str(entry.get("tenant_id") or "").strip(),
                "token_company_name": str(entry.get("company_name") or "").strip(),
                "token_company_code": str(entry.get("company_code") or "").strip(),
                **header_scope,
            }
            return entry, identity
        record, _session = users_mod.session_identity(raw) if raw else (None, None)
        if record is not None:
            role = record.get("role", "")
            if not users_mod.inloe_permissions(self.server.policy, role):
                reason = "登录账号无应用权限（角色 %s）" % (role or "空")
                self._audit_blocked(reason)
                self._send_json(403, {"error": "no_permission", "reason": reason})
                return None, None
            identity = {
                "role": role,
                "user_id": record.get("user_id", ""),
                "user_name": record.get("name", "") or record.get("username", ""),
                "username": record.get("username", ""),
                "dept": record.get("dept", ""),
                "platform": "http-session",
                "session_id": self.headers.get("Mcp-Session-Id", ""),
                "client_ip": self._peer_ip(),
                "auth_method": "session",
                "credential_id": "sess-" + hashlib.sha256(raw.encode()).hexdigest()[:8],
                **header_scope,
            }
            return {"role": role, "name": identity["user_name"]}, identity
        reason = "缺失或无效的服务令牌/登录会话（Authorization: Bearer <token>）"
        self._audit_blocked(reason)
        self._send_json(401, {"error": "unauthorized", "reason": reason})
        return None, None

    # ---------------- 路由 ----------------
    def do_GET(self):
        if self.path == "/health":
            self._send_json(200, {"status": "ok", "service": "zc-procurement",
                                  "transport": "streamable-http"})
        elif self.path == "/memory/v1/get":
            self._memory_get()
        elif self.path.startswith("/managed/v1/get"):
            self._managed_get()
        elif self.path == "/packages/v1/list":
            self._packages_list()
        elif self.path.startswith("/packages/v1/download"):
            self._packages_download()
        elif self.path == "/mcp":
            self._send_empty(405, {"Allow": "POST"})
        else:
            self._send_json(404, {"error": "not_found"})

    def _read_json_body(self, limit):
        """读净请求体并解析 JSON；失败时已应答，返回 None。"""
        try:
            length = int(self.headers.get("Content-Length") or 0)
        except ValueError:
            length = 0
        if length <= 0:
            self._send_json(400, {"error": "empty_body"})
            return None
        if length > limit:
            self.close_connection = True
            self._send_json(413, {"error": "body_too_large"})
            return None
        raw = self.rfile.read(length)
        try:
            return json.loads(raw.decode("utf-8"))
        except Exception:
            self._send_json(400, {"error": "bad_json"})
            return None

    def _auth_login(self):
        """应用登录（/auth/v1/login）：校验用户名密码并签发网关会话。"""
        body = self._read_json_body(LOGIN_BODY)
        if body is None:
            return
        ip = self._peer_ip()
        if users_mod.login_limited(ip):
            users_mod.ops_log(self.server.policy, "user_login_blocked",
                              "失败次数过多，已限流", ip, ok=False)
            self._send_json(429, {"error": "too_many_attempts"})
            return
        username = str(body.get("username") or "").strip()
        password = str(body.get("password") or "")
        record = users_mod.check_password(username, password) if username else None
        if record is None:
            users_mod.login_fail(ip)
            users_mod.ops_log(self.server.policy, "user_login",
                              "用户名或密码错误（%s）" % (username or "空"), ip, ok=False)
            self._send_json(401, {"error": "bad_credentials"})
            return
        role = record.get("role", "")
        permissions = users_mod.inloe_permissions(self.server.policy, role)
        if not permissions:
            users_mod.ops_log(self.server.policy, "user_login",
                              "无应用权限（%s / %s）" % (username, role), ip, ok=False)
            self._send_json(403, {"error": "no_permission",
                                  "hint": "该账号未获 Inloe 权限，请联系网关管理员"})
            return
        users_mod.login_clear(ip)
        sid = users_mod.session_new(username, role)
        users_mod.ops_log(self.server.policy, "user_login",
                          "登录成功（%s / %s）" % (username, role), ip, ok=True)
        self._send_json(200, {
            "ok": True,
            "identity": {
                "username": username,
                "user_id": record.get("user_id", ""),
                "name": record.get("name", "") or username,
                "dept": record.get("dept", ""),
                "role": role,
            },
            "permissions": permissions,
            "session": {"token": sid, "expires_in": users_mod.SESSION_TTL},
        })

    def _auth_verify(self):
        """会话校验（/auth/v1/verify）：Bearer 网关会话令牌。"""
        raw = ""
        authz = self.headers.get("Authorization", "")
        if authz.startswith("Bearer "):
            raw = authz[7:].strip()
        record, session = users_mod.session_identity(raw)
        if record is None:
            self._send_json(401, {"error": "unauthorized",
                                  "reason": "会话缺失、过期或用户已禁用"})
            return
        role = record.get("role", "")
        permissions = users_mod.inloe_permissions(self.server.policy, role)
        if not permissions:
            self._send_json(403, {"error": "no_permission",
                                  "hint": "权限已被网关回收，请重新登录"})
            return
        self._send_json(200, {
            "ok": True,
            "identity": {
                "username": record.get("username", ""),
                "user_id": record.get("user_id", ""),
                "name": record.get("name", ""),
                "dept": record.get("dept", ""),
                "role": role,
            },
            "permissions": permissions,
        })

    def _auth_logout(self):
        raw = ""
        authz = self.headers.get("Authorization", "")
        if authz.startswith("Bearer "):
            raw = authz[7:].strip()
        if raw:
            users_mod.session_drop(raw)
        self._send_json(200, {"ok": True})

    # ---------------- 用户记忆（数据口） ----------------
    def _java_token_identity(self, raw):
        """用 INLOE API 内部校验接口把 Java 令牌换成身份与权限；不可用时返回 None。"""
        base = (os.environ.get("INLOE_API_BASE_URL") or "").strip().rstrip("/")
        secret = (os.environ.get("INLOE_INTERNAL_TOKEN_SECRET") or "").strip()
        if not base or not secret or not raw:
            return None
        request = urllib.request.Request(
            base + "/internal/auth/verify",
            data=json.dumps({"token": raw}).encode("utf-8"),
            headers={
                "Content-Type": "application/json",
                "X-Internal-Token": secret,
                "Accept": "application/json",
            },
            method="POST",
        )
        try:
            with urllib.request.urlopen(request, timeout=3) as response:
                body = json.loads(response.read().decode("utf-8"))
        except Exception:
            return None
        if not isinstance(body, dict) or not body.get("ok"):
            return None
        identity = body.get("identity")
        permissions = body.get("permissions")
        if not isinstance(identity, dict) or not isinstance(permissions, list):
            return None
        perms = [p for p in permissions if isinstance(p, str)]
        if not perms:
            return None
        return {
            "username": str(identity.get("username") or ""),
            "name": str(identity.get("name") or ""),
            "dept": str(identity.get("dept") or ""),
            "role": str(identity.get("role") or ""),
            "user_id": str(identity.get("user_id") or ""),
            "tenant_id": str(identity.get("tenant_id") or ""),
            "_permissions": perms,
        }

    def _memory_user(self):
        """解析 Bearer 会话并校验 Inloe 权限；失败时已应答，返回 None。"""
        raw = ""
        authz = self.headers.get("Authorization", "")
        if authz.startswith("Bearer "):
            raw = authz[7:].strip()
        record, _session = users_mod.session_identity(raw)
        if record is None:
            record = self._java_token_identity(raw)
            if record is not None:
                return record
            self._send_json(401, {"error": "unauthorized",
                                  "reason": "会话缺失、过期或用户已禁用"})
            return None
        permissions = users_mod.inloe_permissions(self.server.policy, record.get("role", ""))
        if not permissions:
            self._send_json(403, {"error": "no_permission",
                                  "hint": "权限已被网关回收，请重新登录"})
            return None
        return record

    def _memory_get(self):
        record = self._memory_user()
        if record is None:
            return
        self._send_json(200, {"ok": True,
                              **memory_mod.get_memory(record.get("username", ""))})

    def _memory_set(self):
        record = self._memory_user()
        if record is None:
            return
        body = self._read_json_body(MEMORY_BODY)
        if body is None:
            return
        username = record.get("username", "")
        try:
            saved = memory_mod.set_memory(username,
                                          bool(body.get("enabled", True)),
                                          body.get("entries") or [])
        except ValueError as e:
            self._send_json(400, {"error": "bad_param", "hint": str(e)})
            return
        users_mod.ops_log(self.server.policy, "memory_set",
                          "%s 记忆更新（%d 条）" % (username, len(saved["entries"])),
                          self._peer_ip(), ok=True)
        self._send_json(200, {"ok": True, **saved})

    def _memory_clear(self):
        record = self._memory_user()
        if record is None:
            return
        username = record.get("username", "")
        cleared = memory_mod.clear_memory(username)
        users_mod.ops_log(self.server.policy, "memory_clear",
                          "清空 %s 的记忆" % username, self._peer_ip(), ok=True)
        self._send_json(200, {"ok": True, **cleared})

    # ---------------- 受管设置（数据口） ----------------
    def _managed_get(self):
        """GET /managed/v1/get?app=<app>：Inloe 等应用拉取服务端分发的受管配置。

        凭据明文只经由登录会话（Bearer 网关会话令牌）下发；审计只记 app 名。
        """
        record = self._memory_user()
        if record is None:
            return
        q = parse_qs(urlsplit(self.path).query)
        app = str((q.get("app") or [""])[0]).strip()
        if not app:
            self._send_json(400, {"error": "bad_param", "hint": "缺少 app 参数"})
            return
        data = managed_mod.get_managed_for_app(app)
        users_mod.ops_log(self.server.policy, "managed_get",
                          "拉取受管设置（%s）" % app, self._peer_ip(), ok=True)
        self._send_json(200, {"ok": True, "app": app, "sections": data})

    # ---------------- 扩展包仓库（数据口） ----------------
    def _packages_list(self):
        """GET /packages/v1/list?kind=：Inloe 拉取可安装扩展目录（Bearer 会话）。"""
        record = self._memory_user()
        if record is None:
            return
        q = parse_qs(urlsplit(self.path).query)
        kind = str((q.get("kind") or [""])[0]).strip()
        try:
            packages = packages_mod.list_packages(kind or None)
        except ValueError as e:
            self._send_json(400, {"error": "bad_param", "hint": str(e)})
            return
        users_mod.ops_log(self.server.policy, "packages_list",
                          "拉取扩展目录（%s，%d 个）" % (kind or "全部", len(packages)),
                          self._peer_ip(), ok=True)
        self._send_json(200, {"ok": True, "packages": packages})

    def _packages_download(self):
        """GET /packages/v1/download?kind=&name=：下载扩展 tgz（Bearer 会话）。"""
        record = self._memory_user()
        if record is None:
            return
        q = parse_qs(urlsplit(self.path).query)
        kind = str((q.get("kind") or [""])[0]).strip()
        name = str((q.get("name") or [""])[0]).strip()
        if not kind or not name:
            self._send_json(400, {"error": "bad_param", "hint": "缺少 kind 或 name 参数"})
            return
        try:
            raw = packages_mod.package_bytes(kind, name)
        except ValueError as e:
            self._send_json(404, {"error": "not_found", "hint": str(e)})
            return
        users_mod.ops_log(self.server.policy, "packages_download",
                          "下载扩展（%s/%s，%d 字节）" % (kind, name, len(raw)),
                          self._peer_ip(), ok=True)
        try:
            self.send_response(200)
            self.send_header("Content-Type", "application/gzip")
            self.send_header("Content-Disposition",
                             'attachment; filename="%s.tgz"' % name.replace("/", "_"))
            self.send_header("Content-Length", str(len(raw)))
            self.end_headers()
            self.wfile.write(raw)
        except (BrokenPipeError, ConnectionResetError):
            pass

    def do_POST(self):
        if self.path in ("/auth/v1/login", "/auth/v1/verify", "/auth/v1/logout"):
            if self.path == "/auth/v1/login":
                self._auth_login()
            elif self.path == "/auth/v1/verify":
                self._auth_verify()
            else:
                self._auth_logout()
            return
        if self.path in ("/memory/v1/set", "/memory/v1/clear"):
            if self.path == "/memory/v1/set":
                self._memory_set()
            else:
                self._memory_clear()
            return
        if self.path != "/mcp":
            self._send_json(404, {"error": "not_found"})
            return
        try:
            length = int(self.headers.get("Content-Length") or 0)
        except ValueError:
            length = 0
        if length <= 0:
            if self._authenticate()[1] is None:
                return
            self._send_json(400, {"error": "empty_body"})
            return
        if length > MAX_BODY:
            self.close_connection = True
            self._send_json(413, {"error": "body_too_large"})
            return
        # 先把请求体读干净再认证/应答：否则响应后残留字节会被 HTTP/1.1 keep-alive
        # 当成下一个请求解析（产生 400 Bad request syntax 噪音）
        raw = self.rfile.read(length)
        _, identity = self._authenticate()
        if identity is None:
            return
        try:
            msg = json.loads(raw.decode("utf-8"))
        except Exception:
            self._send_json(200, {"jsonrpc": "2.0", "id": None,
                                  "error": {"code": -32700, "message": "Parse error"}})
            return
        if isinstance(msg, list):
            # MCP 2025-06-18 已移除批量消息支持
            self._send_json(200, {"jsonrpc": "2.0", "id": None,
                                  "error": {"code": -32600, "message": "Batch not supported"}})
            return
        resp = handle_message(msg, self.server.gw, identity)
        if resp is None:
            self._send_empty(202)  # 通知类：202 Accepted，无响应体
        else:
            self._send_json(200, resp)

    def do_DELETE(self):
        if self.path == "/mcp":
            self._send_empty(405)  # 无会话，无需终止
        else:
            self._send_json(404, {"error": "not_found"})

    def log_message(self, fmt, *args):
        sys.stderr.write("[http] %s - %s\n" % (self._peer_ip(), fmt % args))


class Server(ThreadingHTTPServer):
    daemon_threads = True

    def __init__(self, addr, policy):
        self.policy = policy
        self.gw = Gateway(policy=policy)
        super().__init__(addr, Handler)
        register_policy_holder(self)

    def set_policy(self, policy):
        """管理端写回 policy.json 后热刷新：数据口与执行引擎立即用新策略。"""
        self.policy = policy
        self.gw.policy = policy


def serve(host="127.0.0.1", port=8710):
    policy = load_policy()
    try:
        httpd = Server((host, port), policy)
    except OSError as e:
        sys.stderr.write("[zc-gateway] 启动失败：%s:%d 无法监听（%s）\n" % (host, port, e))
        raise SystemExit(2)
    sys.stderr.write("[zc-gateway] Streamable HTTP 服务已启动："
                     "http://%s:%d/mcp（健康检查 /health，日志在 logs/audit-*.jsonl）\n" % (host, port))
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        httpd.server_close()
