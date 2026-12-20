#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""远程模式令牌认证：config/tokens.json（仅存 sha256，绝不落明文）。

- 铸发：python -m zc_gateway.cli token mint --role ai_agent --name harness-prod ...
- 校验：Authorization: Bearer <token> → sha256 比对 → 身份（角色/姓名/部门）写审计
- 文件 chmod 600、已加入 .gitignore；路径可用 ZC_TOKENS_FILE 覆盖。
"""
import datetime
import hashlib
import json
import os
import secrets
from pathlib import Path

from .config import PROJECT_ROOT

TOKENS_PATH = Path(os.environ.get("ZC_TOKENS_FILE") or str(PROJECT_ROOT / "config" / "tokens.json"))


def _load():
    if not TOKENS_PATH.exists():
        return {"tokens": []}
    try:
        with open(TOKENS_PATH, "r", encoding="utf-8") as f:
            data = json.load(f)
        data.setdefault("tokens", [])
        return data
    except Exception:
        return {"tokens": []}


def _save(data):
    TOKENS_PATH.parent.mkdir(parents=True, exist_ok=True)
    tmp = TOKENS_PATH.with_suffix(".tmp")
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=2)
    os.chmod(tmp, 0o600)
    tmp.replace(TOKENS_PATH)


SCOPE_FIELDS = ("org_id", "tenant_id", "company_name", "company_code")


def mint(role, name, user_id="", user_name="", dept="",
         org_id="", tenant_id="", company_name="", company_code=""):
    """铸发一枚令牌：返回 (明文令牌, 记录)。明文仅此一次展示。

    可选绑定组织数据范围：org_id/tenant_id/company_name/company_code。
    只要绑定组织/租户/公司编码，就必须同时绑定 company_name，否则 SQL 无法强制行级过滤，
    铸发直接拒绝（失败关闭）。
    """
    scope = {
        "org_id": str(org_id or "").strip(),
        "tenant_id": str(tenant_id or "").strip(),
        "company_name": str(company_name or "").strip(),
        "company_code": str(company_code or "").strip(),
    }
    if any(scope[k] for k in ("org_id", "tenant_id", "company_code")) and not scope["company_name"]:
        raise ValueError("绑定组织/租户/公司编码时，必须同时提供绑定公司名称")
    raw = "zc_" + secrets.token_urlsafe(32)
    entry = {
        "token_id": "zt-" + secrets.token_hex(4),
        "name": name,
        "role": role,
        "user_id": user_id,
        "user_name": user_name,
        "dept": dept,
        **scope,
        "sha256": hashlib.sha256(raw.encode()).hexdigest(),
        "created_at": datetime.datetime.now().isoformat(timespec="seconds"),
        "enabled": True,
    }
    data = _load()
    data["tokens"].append(entry)
    _save(data)
    return raw, entry


def verify(raw):
    """校验明文令牌；命中返回记录（含角色/身份），否则 None。"""
    if not raw:
        return None
    h = hashlib.sha256(raw.encode()).hexdigest()
    for t in _load().get("tokens", []):
        if t.get("enabled", True) and secrets.compare_digest(str(t.get("sha256", "")), h):
            return t
    return None


def list_tokens():
    fields = ("token_id", "name", "role", "user_id", "user_name", "dept",
              "created_at", "enabled") + SCOPE_FIELDS
    return [{k: t.get(k, "") if k in SCOPE_FIELDS else t.get(k) for k in fields}
            for t in _load().get("tokens", [])]


def revoke(token_id):
    data = _load()
    hit = False
    for t in data.get("tokens", []):
        if t.get("token_id") == token_id:
            t["enabled"] = False
            hit = True
    if hit:
        _save(data)
    return hit


def enable(token_id):
    data = _load()
    hit = False
    for t in data.get("tokens", []):
        if t.get("token_id") == token_id:
            t["enabled"] = True
            hit = True
    if hit:
        _save(data)
    return hit
