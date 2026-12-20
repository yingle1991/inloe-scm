#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""应用用户表与登录会话（config/users.json，仅存 pbkdf2 哈希，绝不落明文）。

- 管理：python -m zc_gateway.cli user add/passwd/list/enable/disable
- 登录：POST /auth/v1/login（数据口）→ 校验用户名密码 → 签发网关会话（内存）
- 校验：POST /auth/v1/verify（Authorization: Bearer <会话令牌>）→ 会话有效 + 用户未禁用
- 权限：policy.json apps.inloe.roles 角色 → ["admin"] / ["viewer"] / []（空=拒绝登录）
- 文件 chmod 600、已加入 .gitignore；路径可用 ZC_USERS_FILE 覆盖。
"""
import datetime
import hashlib
import json
import os
import secrets
import threading
import time
from pathlib import Path

from . import audit as audit_mod
from .config import PROJECT_ROOT

USERS_PATH = Path(os.environ.get("ZC_USERS_FILE") or str(PROJECT_ROOT / "config" / "users.json"))

PBKDF2_ITERS = 120_000
SESSION_TTL = int(os.environ.get("ZC_SESSION_TTL_HOURS", "12")) * 3600
LOGIN_WINDOW = 300.0
LOGIN_MAX_FAIL = 5
MIN_PASSWORD_LEN = 8


def _load():
    if not USERS_PATH.exists():
        return {"users": []}
    try:
        with open(USERS_PATH, "r", encoding="utf-8") as f:
            data = json.load(f)
        data.setdefault("users", [])
        return data
    except Exception:
        return {"users": []}


def _save(data):
    USERS_PATH.parent.mkdir(parents=True, exist_ok=True)
    tmp = USERS_PATH.with_suffix(".tmp")
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=2)
    os.chmod(tmp, 0o600)
    tmp.replace(USERS_PATH)


def _hash_password(password):
    salt = secrets.token_hex(16)
    digest = hashlib.pbkdf2_hmac("sha256", password.encode("utf-8"),
                                 salt.encode("utf-8"), PBKDF2_ITERS).hex()
    return {"salt": salt, "pbkdf2_sha256": digest, "iterations": PBKDF2_ITERS}


def _verify_password(password, record):
    salt = record.get("salt")
    want = record.get("pbkdf2_sha256")
    if not salt or not want:
        return False
    iters = int(record.get("iterations", PBKDF2_ITERS))
    got = hashlib.pbkdf2_hmac("sha256", password.encode("utf-8"),
                              salt.encode("utf-8"), iters).hex()
    return secrets.compare_digest(got, want)


def _find(username):
    for record in _load().get("users", []):
        if record.get("username") == username:
            return record
    return None


def _update(username, mutator):
    data = _load()
    for record in data.get("users", []):
        if record.get("username") == username:
            mutator(record)
            _save(data)
            return True
    return False


def add_user(username, password, role, name="", dept="", user_id=""):
    """新增用户；用户名或密码非法、用户名已存在时抛 ValueError。"""
    username = (username or "").strip()
    if not username or len(username) > 64:
        raise ValueError("用户名长度应为 1-64 个字符")
    if len(password or "") < MIN_PASSWORD_LEN:
        raise ValueError("密码至少 %d 位" % MIN_PASSWORD_LEN)
    if _find(username):
        raise ValueError("用户已存在：%s" % username)
    record = {
        "username": username,
        "role": role,
        "name": name or username,
        "dept": dept,
        "user_id": user_id,
        "enabled": True,
        "created_at": datetime.datetime.now().isoformat(timespec="seconds"),
        "updated_at": datetime.datetime.now().isoformat(timespec="seconds"),
        **_hash_password(password),
    }
    data = _load()
    data["users"].append(record)
    _save(data)
    return record


def set_password(username, password):
    """修改用户密码；返回 False 表示用户不存在。"""
    if len(password or "") < MIN_PASSWORD_LEN:
        raise ValueError("密码至少 %d 位" % MIN_PASSWORD_LEN)

    def mutate(record):
        record.update(_hash_password(password))
        record["updated_at"] = datetime.datetime.now().isoformat(timespec="seconds")

    return _update(username, mutate)


def check_password(username, password):
    """校验用户名密码；命中且未禁用时返回记录，否则 None（不区分原因，防枚举）。"""
    record = _find((username or "").strip())
    if not record or not record.get("enabled", True):
        return None
    if not _verify_password(password or "", record):
        return None
    return record


def set_enabled(username, enabled):
    def mutate(record):
        record["enabled"] = bool(enabled)
        record["updated_at"] = datetime.datetime.now().isoformat(timespec="seconds")

    return _update(username, mutate)


def set_role(username, role):
    """修改用户角色；角色合法性由调用方（管理端）校验。返回 False 表示用户不存在。"""
    def mutate(record):
        record["role"] = role
        record["updated_at"] = datetime.datetime.now().isoformat(timespec="seconds")

    return _update(username, mutate)


def delete_user(username):
    """删除用户；返回 False 表示不存在。"""
    data = _load()
    users = data.get("users", [])
    for i, record in enumerate(users):
        if record.get("username") == username:
            del users[i]
            _save(data)
            return True
    return False


def list_users():
    return [{k: record.get(k) for k in
             ("username", "role", "name", "dept", "user_id", "enabled",
              "created_at", "updated_at")}
            for record in _load().get("users", [])]


def user_record(username):
    record = _find(username)
    if not record:
        return None
    return {k: record.get(k) for k in
            ("username", "role", "name", "dept", "user_id", "enabled")}


def inloe_permissions(policy, role):
    """policy.json apps.inloe.roles[role] → ["admin"] / ["viewer"] / []（空=拒绝）。"""
    app = (policy.get("apps") or {}).get("inloe") or {}
    roles = app.get("roles") or {}
    perms = roles.get(role) if role in roles else []
    if not isinstance(perms, list):
        return []
    return [p for p in perms if isinstance(p, str)]


# ---------------- 登录会话（内存） ----------------
_sessions = {}   # sid -> {"username", "role", "expires"}
_login_fails = {}  # ip -> [失败时间戳]
_lock = threading.Lock()


def session_new(username, role):
    sid = secrets.token_urlsafe(32)
    with _lock:
        _sessions[sid] = {"username": username, "role": role,
                          "expires": time.time() + SESSION_TTL}
    return sid


def session_identity(sid):
    """会话有效 + 用户未禁用 → 返回 (记录, 权限)；否则 (None, None)。"""
    if not sid:
        return None, None
    with _lock:
        session = _sessions.get(sid)
        if not session or session["expires"] < time.time():
            _sessions.pop(sid, None)
            return None, None
    record = user_record(session["username"])
    if not record or not record.get("enabled", True):
        session_drop(sid)
        return None, None
    return record, session


def session_drop(sid):
    with _lock:
        _sessions.pop(sid, None)


def session_drop_user(username):
    """踢掉某用户的所有活动会话（禁用/删除时调用）。"""
    with _lock:
        for sid in [k for k, v in _sessions.items() if v["username"] == username]:
            _sessions.pop(sid, None)


def session_prune():
    now = time.time()
    with _lock:
        for sid in [k for k, v in _sessions.items() if v["expires"] < now]:
            _sessions.pop(sid, None)


# ---------------- 登录限流与操作日志 ----------------
def login_limited(ip):
    now = time.time()
    with _lock:
        fails = [t for t in _login_fails.get(ip, []) if now - t < LOGIN_WINDOW]
        _login_fails[ip] = fails
        return len(fails) >= LOGIN_MAX_FAIL


def login_fail(ip):
    with _lock:
        _login_fails.setdefault(ip, []).append(time.time())


def login_clear(ip):
    with _lock:
        _login_fails.pop(ip, None)


def ops_log(policy, action, detail, ip, ok=True):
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
