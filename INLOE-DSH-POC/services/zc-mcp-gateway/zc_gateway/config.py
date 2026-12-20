#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""配置加载：权限策略 + 数据库连接 + 调用身份。

数据库凭证优先级：ZC_DB_* 环境变量 > ZC_DB_CONF 指向的 json > db-reader 技能配置（仅本地开发便利，生产必须用环境变量/密钥管理）。
"""
import json
import os
from pathlib import Path

PROJECT_ROOT = Path(__file__).resolve().parent.parent
POLICY_PATH = Path(os.environ.get("ZC_POLICY_FILE") or str(PROJECT_ROOT / "config" / "policy.json"))

# 本地开发兜底：复用 db-reader 技能的连接配置（绝不复制到本项目，避免密码落盘到仓库）
DEV_FALLBACK_CONF = Path("~/.workbuddy/skills/db-reader/config.json").expanduser()


def load_policy(path=None):
    p = Path(path) if path else POLICY_PATH
    with open(p, "r", encoding="utf-8") as f:
        return json.load(f)


# Inloe 应用权限可选值（映射到 DSH 会话 permissions 数组）
INLOE_PERMISSION_VALUES = ("admin", "viewer")

# 持有 policy 快照的运行中服务（数据口 Server / 管理口 AdminServer）
# 写回 policy.json 后逐一刷新，实现"改映射即生效"。
_policy_holders = []


def register_policy_holder(holder):
    """holder 需实现 set_policy(policy)；重复注册会被忽略。"""
    if holder not in _policy_holders:
        _policy_holders.append(holder)


def update_running_policy(policy):
    for holder in list(_policy_holders):
        try:
            holder.set_policy(policy)
        except Exception:
            pass


def save_policy(data, path=None):
    """原子写回 policy.json（临时文件 + rename），保留 2 空格缩进与中文。"""
    p = Path(path) if path else POLICY_PATH
    p.parent.mkdir(parents=True, exist_ok=True)
    tmp = p.with_suffix(p.suffix + ".tmp")
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=2)
    tmp.replace(p)


def update_inloe_roles(roles_map, path=None):
    """整体替换 policy.json apps.inloe.roles 并热刷新运行中的服务。

    roles_map: {角色: [权限字符串]}；角色必须存在于 policy.roles，
    权限必须是 INLOE_PERMISSION_VALUES 的子集，空数组=拒绝登录。
    校验失败抛 ValueError（不落盘）。
    """
    policy = load_policy(path)
    known_roles = policy.get("roles") or {}
    for role in roles_map:
        if role not in known_roles:
            raise ValueError("未知角色：%s（可选：%s）" % (
                role, ", ".join(known_roles) or "无"))
    cleaned = {}
    for role, perms in roles_map.items():
        if not isinstance(perms, list) or any(not isinstance(p, str) for p in perms):
            raise ValueError("角色 %s 的权限必须是字符串数组" % role)
        bad = [p for p in perms if p not in INLOE_PERMISSION_VALUES]
        if bad:
            raise ValueError("角色 %s 含未知权限：%s（可选：%s）" % (
                role, ", ".join(bad), ", ".join(INLOE_PERMISSION_VALUES)))
        cleaned[role] = perms
    apps = policy.setdefault("apps", {})
    inloe = apps.setdefault("inloe", {})
    inloe["roles"] = cleaned
    save_policy(policy, path)
    updated = load_policy(path)
    update_running_policy(updated)
    return updated


def db_config():
    cfg = {}
    conf_file = os.environ.get("ZC_DB_CONF")
    conf_path = Path(conf_file) if conf_file else DEV_FALLBACK_CONF
    if conf_path.exists():
        try:
            with open(conf_path, "r", encoding="utf-8") as f:
                cfg = json.load(f)
        except Exception:
            cfg = {}
    return {
        "host": os.environ.get("ZC_DB_HOST", cfg.get("host", "172.19.11.12")),
        "port": int(os.environ.get("ZC_DB_PORT", cfg.get("port", 9030))),
        "user": os.environ.get("ZC_DB_USER", cfg.get("user", "ai_user")),
        "password": os.environ.get("ZC_DB_PASSWORD", cfg.get("password", "")),
        "database": os.environ.get("ZC_DB_NAME", cfg.get("database", "jd_data")),
        "connect_timeout": int(cfg.get("connect_timeout", 8)),
        "read_timeout": int(cfg.get("read_timeout", 30)),
    }


def identity_from_env(role=None, user=None, platform=None, session=None):
    """骨架版身份：由启动方/环境注入。生产版由授权码/SSO 解析（方案文档 §5）。"""
    return {
        "role": role or os.environ.get("ZC_ROLE", "ai_agent"),
        "user_id": os.environ.get("ZC_USER_ID", "local-dev"),
        "user_name": user or os.environ.get("ZC_USER_NAME", "本地开发"),
        "dept": os.environ.get("ZC_DEPT", ""),
        "platform": platform or os.environ.get("ZC_PLATFORM", "cli"),
        "session_id": session or os.environ.get("ZC_SESSION_ID", ""),
        "client_ip": os.environ.get("ZC_CLIENT_IP", ""),
    }
