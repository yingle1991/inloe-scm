#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""运维控制台（管理口，默认仅本机 127.0.0.1:8711）。

功能：审计浏览与检索 / 令牌（凭证）管理 / 应用账号管理 / 角色与配额查看 / 服务概览。
启动：随 `cli serve` 一起拉起（--admin-port 8711，0 为关闭）。

安全设计：
- 管理口默认只绑 127.0.0.1；对外暴露须自加网络层管控（SSH 隧道 / VPN / 反代 + IP 白名单）。
- 密码登录：pbkdf2-hmac-sha256 + 随机盐，存 config/admin.json（chmod 600，已 gitignore）；
  未设置密码时管理 API 一律拒绝（先运行 `cli adminpass set`）。
- 会话：内存字典 + HttpOnly/SameSite=Strict Cookie，默认 12h 过期；同 IP 连续失败 5 次锁 5 分钟。
- 所有管理动作写操作日志 logs/admin-YYYY-MM-DD.jsonl（铸发/吊销/启用/登录/登出；不含令牌明文）。
- 写操作的 CSRF 纵深：要求自定义头 X-Requested-With: zc-admin（跨站表单无法携带）。
"""
import datetime
import hashlib
import json
import os
import secrets
import sys
import threading
import time
from collections import Counter
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlparse

from . import audit as audit_mod
from . import auth as auth_mod
from . import managed as managed_mod
from . import memory as memory_mod
from . import packages as packages_mod
from . import users as users_mod
from .config import (INLOE_PERMISSION_VALUES, PROJECT_ROOT, load_policy,
                     register_policy_holder, update_inloe_roles)
from .rpc import SERVER_INFO

ADMIN_CONF_PATH = Path(os.environ.get("ZC_ADMIN_FILE") or str(PROJECT_ROOT / "config" / "admin.json"))
UI_DIST = (PROJECT_ROOT / "admin-ui" / "dist").resolve()
UI_PATH = UI_DIST / "index.html"

_STATIC_MIME = {
    ".html": "text/html; charset=utf-8",
    ".js": "text/javascript; charset=utf-8",
    ".mjs": "text/javascript; charset=utf-8",
    ".css": "text/css; charset=utf-8",
    ".json": "application/json; charset=utf-8",
    ".map": "application/json; charset=utf-8",
    ".svg": "image/svg+xml",
    ".png": "image/png",
    ".jpg": "image/jpeg",
    ".jpeg": "image/jpeg",
    ".gif": "image/gif",
    ".ico": "image/x-icon",
    ".webp": "image/webp",
    ".woff": "font/woff",
    ".woff2": "font/woff2",
    ".ttf": "font/ttf",
    ".txt": "text/plain; charset=utf-8",
}

SESSION_TTL = 12 * 3600
LOGIN_WINDOW = 300.0
LOGIN_MAX_FAIL = 5
PBKDF2_ITERS = 120_000
MAX_BODY = 64 * 1024
AUDIT_LIMIT_MAX = 2000

_sessions = {}      # sid -> 过期时间戳
_login_fails = {}   # ip -> [失败时间戳]
_lock = threading.Lock()


# ---------------- 密码 ----------------
def password_set():
    return ADMIN_CONF_PATH.exists()


def _read_admin_conf():
    try:
        with open(ADMIN_CONF_PATH, "r", encoding="utf-8") as f:
            return json.load(f)
    except Exception:
        return {}


def set_password(password):
    salt = secrets.token_hex(16)
    digest = hashlib.pbkdf2_hmac("sha256", password.encode("utf-8"),
                                 salt.encode("utf-8"), PBKDF2_ITERS).hex()
    data = {"salt": salt, "pbkdf2_sha256": digest, "iterations": PBKDF2_ITERS,
            "set_at": datetime.datetime.now().isoformat(timespec="seconds")}
    ADMIN_CONF_PATH.parent.mkdir(parents=True, exist_ok=True)
    tmp = ADMIN_CONF_PATH.with_suffix(".tmp")
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=2)
    os.chmod(tmp, 0o600)
    tmp.replace(ADMIN_CONF_PATH)
    return data


def check_password(password):
    conf = _read_admin_conf()
    salt, want = conf.get("salt"), conf.get("pbkdf2_sha256")
    if not salt or not want:
        return False
    iters = int(conf.get("iterations", PBKDF2_ITERS))
    got = hashlib.pbkdf2_hmac("sha256", password.encode("utf-8"),
                              salt.encode("utf-8"), iters).hex()
    return secrets.compare_digest(got, want)


# ---------------- 会话与登录限流 ----------------
def _session_new():
    sid = secrets.token_urlsafe(32)
    with _lock:
        _sessions[sid] = time.time() + SESSION_TTL
    return sid


def _session_valid(sid):
    if not sid:
        return False
    with _lock:
        exp = _sessions.get(sid)
        if not exp or exp < time.time():
            _sessions.pop(sid, None)
            return False
        return True


def _session_drop(sid):
    with _lock:
        _sessions.pop(sid, None)


def _login_limited(ip):
    now = time.time()
    with _lock:
        fails = [t for t in _login_fails.get(ip, []) if now - t < LOGIN_WINDOW]
        _login_fails[ip] = fails
        return len(fails) >= LOGIN_MAX_FAIL


def _login_fail(ip):
    with _lock:
        _login_fails.setdefault(ip, []).append(time.time())


def _login_clear(ip):
    with _lock:
        _login_fails.pop(ip, None)


# ---------------- 操作日志 ----------------
def _ops_log(policy, action, detail, ip, ok=True):
    try:
        d = audit_mod._audit_dir(policy)
        d.mkdir(parents=True, exist_ok=True)
        p = d / ("admin-%s.jsonl" % datetime.date.today().isoformat())
        entry = {"ts": datetime.datetime.now().isoformat(timespec="seconds"),
                 "action": action, "detail": detail, "ip": ip, "ok": ok}
        with open(p, "a", encoding="utf-8") as f:
            f.write(json.dumps(entry, ensure_ascii=False, default=str) + "\n")
    except Exception:
        pass


# ---------------- 今日按令牌用量 ----------------
def _token_usage_today(policy):
    usage = {}
    p = audit_mod.audit_path(policy)
    if not p.exists():
        return usage
    try:
        with open(p, "r", encoding="utf-8") as f:
            for line in f:
                try:
                    o = json.loads(line)
                except Exception:
                    continue
                cred = (o.get("auth") or {}).get("credential_id") or ""
                if not cred:
                    continue
                u = usage.setdefault(cred, {"queries": 0, "rows": 0, "blocked": 0, "last_ts": ""})
                r = o.get("result", {})
                if r.get("status") == "OK":
                    u["queries"] += 1
                    u["rows"] += int(r.get("row_count") or 0)
                elif r.get("status") == "BLOCKED":
                    u["blocked"] += 1
                ts = o.get("ts", "")
                if ts > u["last_ts"]:
                    u["last_ts"] = ts
    except Exception:
        pass
    return usage


# ---------------- HTTP 处理器 ----------------
class AdminHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    server_version = "zc-gateway-admin/0.1"

    def _send_json(self, code, obj, extra_headers=None):
        body = json.dumps(obj, ensure_ascii=False, default=str).encode("utf-8")
        try:
            self.send_response(code)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Cache-Control", "no-store")
            for k, v in (extra_headers or {}).items():
                self.send_header(k, v)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        except (BrokenPipeError, ConnectionResetError):
            pass

    def _send_html(self, code, text):
        body = text.encode("utf-8")
        try:
            self.send_response(code)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Cache-Control", "no-store")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        except (BrokenPipeError, ConnectionResetError):
            pass

    def _peer_ip(self):
        return self.client_address[0] if self.client_address else ""

    def _cookie_sid(self):
        for part in (self.headers.get("Cookie") or "").split(";"):
            k, _, v = part.strip().partition("=")
            if k == "zc_admin":
                return v
        return ""

    def _authed(self):
        if not _session_valid(self._cookie_sid()):
            self._send_json(401, {"error": "unauthorized", "hint": "请先登录"})
            return False
        return True

    def _read_json(self):
        """先读净请求体再处理（keep-alive 下防止残留字节污染下一请求）。"""
        try:
            length = int(self.headers.get("Content-Length") or 0)
        except ValueError:
            length = 0
        if length > MAX_BODY:
            self.close_connection = True
            self._send_json(413, {"error": "body_too_large"})
            return None
        raw = self.rfile.read(length) if length > 0 else b""
        if not raw:
            return {}
        try:
            return json.loads(raw.decode("utf-8"))
        except Exception:
            self._send_json(400, {"error": "bad_json"})
            return None

    # -------- GET --------
    def do_GET(self):
        path = self.path.split("?", 1)[0]
        if path == "/admin/api/session":
            self._send_json(200, {"authed": _session_valid(self._cookie_sid()),
                                  "password_set": password_set()})
            return
        if path.startswith("/admin/api/"):
            if not self._authed():
                return
            self._api_get(path)
            return
        if path == "/admin" or path.startswith("/admin/"):
            self._serve_ui(path)
            return
        self._send_json(404, {"error": "not_found"})

    def _send_index(self):
        try:
            html = UI_PATH.read_text(encoding="utf-8")
        except Exception:
            self._send_json(500, {"error": "ui_missing",
                                  "hint": "缺少 admin-ui/dist/index.html，请先在 admin-ui 目录运行 pnpm build"})
            return
        self._send_html(200, html)

    def _send_file(self, target):
        ctype = _STATIC_MIME.get(target.suffix.lower(), "application/octet-stream")
        try:
            body = target.read_bytes()
        except Exception:
            self._send_json(404, {"error": "not_found"})
            return
        cache = ("public, max-age=31536000, immutable"
                 if target.parent.name == "assets" else "no-store")
        try:
            self.send_response(200)
            self.send_header("Content-Type", ctype)
            self.send_header("Cache-Control", cache)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        except (BrokenPipeError, ConnectionResetError):
            pass

    def _serve_ui(self, path):
        rel = path[len("/admin"):].lstrip("/")
        if rel == "":
            self._send_index()
            return
        target = (UI_DIST / rel).resolve()
        if not target.is_relative_to(UI_DIST):
            self._send_json(404, {"error": "not_found"})
            return
        if target.is_file():
            self._send_file(target)
        else:
            self._send_index()

    def _api_get(self, path):
        policy = self.server.policy
        if path == "/admin/api/overview":
            used = audit_mod.today_usage(policy)
            toks = auth_mod.list_tokens()
            self._send_json(200, {
                "service": {**SERVER_INFO, "transport": "streamable-http"},
                "server_time": datetime.datetime.now().isoformat(timespec="seconds"),
                "today": used,
                "tokens": {"total": len(toks),
                           "enabled": sum(1 for t in toks if t.get("enabled", True))},
                "audit_log_dir": str(audit_mod._audit_dir(policy)),
            })
            return
        if path == "/admin/api/audit":
            q = parse_qs(urlparse(self.path).query)

            def one(key):
                v = q.get(key)
                return (v[0] or None) if v else None

            try:
                days = max(1, int(one("days") or 1))
                limit = max(1, min(int(one("limit") or 200), AUDIT_LIMIT_MAX))
            except ValueError:
                self._send_json(400, {"error": "bad_param"})
                return
            entries = audit_mod.query(
                policy, days=days, status=one("status"), tool=one("tool"),
                credential_id=one("token_id"), trace=one("trace"), actor_role=one("role"))
            cnt = Counter(e.get("result", {}).get("status", "?") for e in entries)
            self._send_json(200, {
                "summary": {"total": len(entries), "ok": cnt.get("OK", 0),
                            "blocked": cnt.get("BLOCKED", 0), "error": cnt.get("ERROR", 0)},
                "truncated": len(entries) > limit,
                "entries": entries[-limit:],
            })
            return
        if path == "/admin/api/tokens":
            usage = _token_usage_today(policy)
            rows = []
            for t in auth_mod.list_tokens():
                u = usage.get(t.get("token_id") or "", {})
                rows.append({**t, "today": {"queries": u.get("queries", 0),
                                            "rows": u.get("rows", 0),
                                            "blocked": u.get("blocked", 0),
                                            "last_ts": u.get("last_ts", "")}})
            self._send_json(200, {"tokens": rows})
            return
        if path == "/admin/api/users":
            rows = []
            for u in users_mod.list_users():
                perms = users_mod.inloe_permissions(policy, u.get("role") or "")
                rows.append({**u, "permissions": perms})
            inloe_app = ((load_policy().get("apps") or {}).get("inloe") or {})
            self._send_json(200, {
                "users": rows,
                "role_permissions": {r: users_mod.inloe_permissions(policy, r)
                                     for r in (inloe_app.get("roles") or {})},
            })
            return
        if path == "/admin/api/memories":
            self._send_json(200, {"memories": memory_mod.list_memories()})
            return
        if path == "/admin/api/managed":
            self._send_json(200, {
                "apps": {app: managed_mod.get_managed_masked(app)
                         for app in ((load_policy().get("apps") or {}).keys())},
            })
            return
        if path == "/admin/api/packages":
            self._send_json(200, {"packages": packages_mod.list_packages()})
            return
        if path == "/admin/api/policy":
            p = load_policy()
            self._send_json(200, {"version": p.get("version"), "roles": p.get("roles", {}),
                                  "audit": p.get("audit", {}),
                                  "allowed_databases": p.get("allowed_databases", []),
                                  "permission_values": list(INLOE_PERMISSION_VALUES),
                                  "apps": {"inloe": ((p.get("apps") or {}).get("inloe") or {})}})
            return
        self._send_json(404, {"error": "not_found"})

    # -------- POST --------
    def do_POST(self):
        path = self.path.split("?", 1)[0]
        if not path.startswith("/admin/api/"):
            self._send_json(404, {"error": "not_found"})
            return
        if path == "/admin/api/packages/upload":
            self._packages_upload()
            return
        body = self._read_json()
        if body is None:
            return
        ip = self._peer_ip()
        policy = self.server.policy

        if path == "/admin/api/login":
            if not password_set():
                self._send_json(409, {"error": "password_not_set",
                                      "hint": "服务器未设置管理员密码：先运行 "
                                              "python -m zc_gateway.cli adminpass set"})
                return
            if _login_limited(ip):
                _ops_log(policy, "login_blocked", "失败次数过多，已限流", ip, ok=False)
                self._send_json(429, {"error": "too_many_attempts",
                                      "hint": "失败次数过多，请 5 分钟后再试"})
                return
            if check_password(str(body.get("password") or "")):
                _login_clear(ip)
                sid = _session_new()
                _ops_log(policy, "login", "管理员登录", ip, ok=True)
                self._send_json(200, {"ok": True}, {
                    "Set-Cookie": "zc_admin=%s; HttpOnly; SameSite=Strict; Path=/; Max-Age=%d"
                                  % (sid, SESSION_TTL)})
            else:
                _login_fail(ip)
                _ops_log(policy, "login", "密码错误", ip, ok=False)
                self._send_json(401, {"error": "bad_password"})
            return

        # 其余写操作：会话 + 自定义请求头（CSRF 纵深）
        if self.headers.get("X-Requested-With") != "zc-admin":
            self._send_json(400, {"error": "missing_header",
                                  "hint": "需要请求头 X-Requested-With: zc-admin"})
            return
        if not self._authed():
            return

        if path == "/admin/api/logout":
            _session_drop(self._cookie_sid())
            _ops_log(policy, "logout", "管理员登出", ip, ok=True)
            self._send_json(200, {"ok": True}, {
                "Set-Cookie": "zc_admin=; HttpOnly; SameSite=Strict; Path=/; Max-Age=0"})
            return

        if path == "/admin/api/users/add":
            roles = load_policy().get("roles", {})
            role = str(body.get("role") or "")
            username = str(body.get("username") or "").strip()
            if role not in roles:
                self._send_json(400, {"error": "bad_role",
                                      "hint": "可选角色：%s" % ", ".join(roles)})
                return
            try:
                entry = users_mod.add_user(username, str(body.get("password") or ""),
                                           role, str(body.get("name") or ""),
                                           str(body.get("dept") or ""),
                                           str(body.get("user_id") or ""))
            except ValueError as e:
                self._send_json(400, {"error": "bad_param", "hint": str(e)})
                return
            _ops_log(policy, "user_add", "新增 %s（%s）" % (username, role), ip, ok=True)
            self._send_json(200, {"ok": True, "user": {k: entry.get(k) for k in
                             ("username", "role", "name", "dept", "user_id",
                              "enabled", "created_at")}})
            return

        if path == "/admin/api/users/passwd":
            username = str(body.get("username") or "")
            try:
                ok = users_mod.set_password(username, str(body.get("password") or ""))
            except ValueError as e:
                self._send_json(400, {"error": "bad_param", "hint": str(e)})
                return
            _ops_log(policy, "user_passwd", "重置密码 %s" % username, ip, ok=ok)
            self._send_json(200 if ok else 404, {"ok": ok, "username": username})
            return

        if path == "/admin/api/users/role":
            username = str(body.get("username") or "")
            role = str(body.get("role") or "")
            roles = load_policy().get("roles", {})
            if role not in roles:
                self._send_json(400, {"error": "bad_role",
                                      "hint": "可选角色：%s" % ", ".join(roles)})
                return
            ok = users_mod.set_role(username, role)
            if not ok:
                self._send_json(404, {"error": "not_found", "hint": "用户不存在"})
                return
            _ops_log(policy, "user_role", "%s 角色改为 %s" % (username, role),
                     ip, ok=True)
            self._send_json(200, {
                "ok": True,
                "username": username,
                "role": role,
                "permissions": users_mod.inloe_permissions(policy, role),
            })
            return

        if path in ("/admin/api/users/disable", "/admin/api/users/enable"):
            username = str(body.get("username") or "")
            if not username:
                self._send_json(400, {"error": "bad_username"})
                return
            if path.endswith("disable"):
                ok, action, verb = users_mod.set_enabled(username, False), "user_disable", "禁用"
                if ok:
                    users_mod.session_drop_user(username)
            else:
                ok, action, verb = users_mod.set_enabled(username, True), "user_enable", "启用"
            _ops_log(policy, action, "%s %s" % (verb, username), ip, ok=ok)
            self._send_json(200 if ok else 404, {"ok": ok, "username": username})
            return

        if path == "/admin/api/users/delete":
            username = str(body.get("username") or "")
            if not username:
                self._send_json(400, {"error": "bad_username"})
                return
            ok = users_mod.delete_user(username)
            if ok:
                users_mod.session_drop_user(username)
            _ops_log(policy, "user_delete", "删除 %s" % username, ip, ok=ok)
            self._send_json(200 if ok else 404, {"ok": ok, "username": username})
            return

        if path == "/admin/api/tokens/mint":
            roles = load_policy().get("roles", {})
            role = str(body.get("role") or "")
            name = str(body.get("name") or "").strip()
            if role not in roles:
                self._send_json(400, {"error": "bad_role",
                                      "hint": "可选角色：%s" % ", ".join(roles)})
                return
            if not name:
                self._send_json(400, {"error": "bad_name", "hint": "名称必填"})
                return
            raw, entry = auth_mod.mint(role, name, str(body.get("user_id") or ""),
                                       str(body.get("user_name") or ""),
                                       str(body.get("dept") or ""))
            _ops_log(policy, "token_mint",
                     "铸发 %s（%s / %s）" % (entry["token_id"], role, name), ip, ok=True)
            self._send_json(200, {
                "raw_token": raw,
                "entry": {k: entry.get(k) for k in
                          ("token_id", "name", "role", "user_id", "user_name",
                           "dept", "created_at", "enabled")}})
            return

        if path in ("/admin/api/tokens/revoke", "/admin/api/tokens/enable"):
            tid = str(body.get("token_id") or "")
            if not tid:
                self._send_json(400, {"error": "bad_token_id"})
                return
            if path.endswith("revoke"):
                ok, action, verb = auth_mod.revoke(tid), "token_revoke", "吊销"
            else:
                ok, action, verb = auth_mod.enable(tid), "token_enable", "恢复"
            _ops_log(policy, action, "%s %s" % (verb, tid), ip, ok=ok)
            self._send_json(200 if ok else 404, {"ok": ok, "token_id": tid})
            return

        if path == "/admin/api/memories/clear":
            username = str(body.get("username") or "").strip()
            if not username:
                self._send_json(400, {"error": "bad_username"})
                return
            result = memory_mod.clear_memory(username)
            _ops_log(policy, "memory_admin_clear",
                     "管理端清空 %s 的记忆" % username, ip, ok=True)
            self._send_json(200, {"ok": True, "username": username,
                                  "memory": result})
            return

        if path == "/admin/api/policy/inloe-roles":
            raw = body.get("roles")
            if not isinstance(raw, dict):
                self._send_json(400, {"error": "bad_param",
                                      "hint": "roles 必须是 {角色: [权限]} 对象"})
                return
            try:
                updated = update_inloe_roles(raw)
            except ValueError as e:
                self._send_json(400, {"error": "bad_param", "hint": str(e)})
                return
            inloe_app = (updated.get("apps") or {}).get("inloe") or {}
            _ops_log(policy, "policy_inloe_roles", "更新 Inloe 权限映射：%s"
                     % json.dumps(inloe_app.get("roles") or {}, ensure_ascii=False),
                     ip, ok=True)
            self._send_json(200, {
                "ok": True,
                "roles": inloe_app.get("roles") or {},
                "permissions": {r: users_mod.inloe_permissions(updated, r)
                                for r in (inloe_app.get("roles") or {})},
            })
            return

        if path == "/admin/api/managed/set":
            app = str(body.get("app") or "").strip()
            payload = body.get("sections")
            try:
                saved = managed_mod.set_managed(app, payload)
            except ValueError as e:
                self._send_json(400, {"error": "bad_param", "hint": str(e)})
                return
            _ops_log(policy, "managed_set", "更新受管设置（%s，%d 段）"
                     % (app, len(saved) - 1), ip, ok=True)
            self._send_json(200, {"ok": True, "app": app,
                                  "sections": managed_mod.get_managed_masked(app)})
            return

        if path == "/admin/api/packages/managed":
            kind = str(body.get("kind") or "").strip()
            name = str(body.get("name") or "").strip()
            try:
                entry = packages_mod.set_managed(kind, name, body.get("managed"))
            except ValueError as e:
                self._send_json(400, {"error": "bad_param", "hint": str(e)})
                return
            _ops_log(policy, "package_managed", "扩展受管开关（%s/%s → %s）"
                     % (kind, name, entry["managed"]), ip, ok=True)
            self._send_json(200, {"ok": True, "package": entry})
            return

        if path == "/admin/api/packages/remove":
            kind = str(body.get("kind") or "").strip()
            name = str(body.get("name") or "").strip()
            try:
                entry = packages_mod.remove_package(kind, name)
            except ValueError as e:
                self._send_json(400, {"error": "bad_param", "hint": str(e)})
                return
            _ops_log(policy, "package_remove", "删除扩展（%s/%s）"
                     % (kind, name), ip, ok=True)
            self._send_json(200, {"ok": True, "removed": entry})
            return

        self._send_json(404, {"error": "not_found"})

    def _packages_upload(self):
        """POST /admin/api/packages/upload?kind=&managed=：body 为扩展 tgz 原始字节。"""
        if self.headers.get("X-Requested-With") != "zc-admin":
            self._send_json(400, {"error": "missing_header",
                                  "hint": "需要请求头 X-Requested-With: zc-admin"})
            return
        if not self._authed():
            return
        q = parse_qs(urlparse(self.path).query)
        kind = str((q.get("kind") or [""])[0]).strip()
        managed = str((q.get("managed") or ["0"])[0]).strip() in ("1", "true", "yes")
        try:
            length = int(self.headers.get("Content-Length") or 0)
        except ValueError:
            length = 0
        if length <= 0:
            self._send_json(400, {"error": "empty_body"})
            return
        if length > packages_mod.MAX_PACKAGE_BYTES:
            self.close_connection = True
            self._send_json(413, {"error": "body_too_large",
                                  "hint": "扩展包超过 50 MiB 上限"})
            return
        raw = self.rfile.read(length)
        try:
            entry = packages_mod.register_package(kind, raw, managed)
        except ValueError as e:
            self._send_json(400, {"error": "bad_package", "hint": str(e)})
            return
        _ops_log(self.server.policy, "package_upload", "上传扩展（%s/%s@%s，%d 字节）"
                 % (entry["kind"], entry["name"], entry["version"], entry["size"]),
                 self._peer_ip(), ok=True)
        self._send_json(200, {"ok": True, "package": entry})

    def log_message(self, fmt, *args):
        sys.stderr.write("[admin] %s - %s\n" % (self._peer_ip(), fmt % args))


class AdminServer(ThreadingHTTPServer):
    daemon_threads = True

    def __init__(self, addr, policy):
        self.policy = policy
        super().__init__(addr, AdminHandler)
        register_policy_holder(self)

    def set_policy(self, policy):
        """管理端写回 policy.json 后热刷新管理口自身的策略快照。"""
        self.policy = policy


def make_server(host="127.0.0.1", port=8711, policy=None):
    policy = policy or load_policy()
    try:
        httpd = AdminServer((host, port), policy)
    except OSError as e:
        sys.stderr.write("[zc-admin] 启动失败：%s:%d 无法监听（%s）\n" % (host, port, e))
        raise SystemExit(2)
    state = "已设置密码" if password_set() else "未设置密码（先运行 cli adminpass set）"
    sys.stderr.write("[zc-admin] 运维控制台已启动：http://%s:%d/admin/"
                     "（默认仅本机绑定；%s）\n" % (host, port, state))
    return httpd
