#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""应用受管设置存储（config/managed_settings.json，供 Inloe 等服务端分发配置）。

- 数据口：GET /managed/v1/get?app=<app>（Bearer 会话，需该应用权限）
- 管理端：GET /admin/api/managed（脱敏）、POST /admin/api/managed/set（写）
- 结构：{"apps": {"inloe": {"updated_at", "models": {"managed", "label",
  "settings": [{"ns", "patch"}], "credentials": [{"ref", "value"}],
  "hidden_sections": [...]}}}}
- credentials[].value 为明文密钥（服务端分发的必然要求），文件 chmod 600、
  已加入 .gitignore；管理端读取一律脱敏（mask）。
"""
import datetime
import json
import os
import time
import urllib.parse
import urllib.request
from pathlib import Path

from .config import PROJECT_ROOT

MANAGED_PATH = Path(os.environ.get("ZC_MANAGED_FILE") or str(PROJECT_ROOT / "config" / "managed_settings.json"))

MAX_BODY_FIELDS = 100
MAX_PATCH_BYTES = 64 * 1024
MAX_CREDENTIAL_BYTES = 4096

# Inloe 插件模型段统一由 INLOE 管理端「模型配置」派生；zc 管理端不再接受 model 段编辑。
MODEL_SECTION = "model"
BACKEND_CACHE_TTL_SECONDS = 10.0
_backend_cache = {"at": 0.0, "base_url": "", "value": None}


def _load():
    if not MANAGED_PATH.exists():
        return {"apps": {}}
    try:
        with open(MANAGED_PATH, "r", encoding="utf-8") as f:
            data = json.load(f)
        data.setdefault("apps", {})
        return data
    except Exception:
        return {"apps": {}}


def _save(data):
    MANAGED_PATH.parent.mkdir(parents=True, exist_ok=True)
    tmp = MANAGED_PATH.with_suffix(".tmp")
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=2)
    os.chmod(tmp, 0o600)
    tmp.replace(MANAGED_PATH)


def _now():
    return datetime.datetime.now().isoformat(timespec="seconds")


def _validate(app, payload):
    """校验受管设置负载；非法输入抛 ValueError。返回规范化后的 apps 条目。"""
    app = str(app or "").strip()
    if not app or len(app) > 64 or not app.replace("-", "").replace("_", "").isalnum():
        raise ValueError("应用名无效")
    if not isinstance(payload, dict):
        raise ValueError("payload 应为对象")
    if len(payload) > MAX_BODY_FIELDS:
        raise ValueError("配置段数量超限")
    entry = {}
    for section, spec in payload.items():
        if not isinstance(spec, dict) or "managed" not in spec:
            raise ValueError("配置段 %s 格式无效（缺 managed）" % section)
        managed = bool(spec.get("managed"))
        if not managed:
            entry[section] = {"managed": False}
            continue
        label = str(spec.get("label") or "").strip()[:120]
        settings = spec.get("settings") or []
        if not isinstance(settings, list):
            raise ValueError("配置段 %s 的 settings 应为列表" % section)
        cleaned_settings = []
        for item in settings:
            if not isinstance(item, dict):
                raise ValueError("配置段 %s 的 settings 项格式无效" % section)
            ns = str(item.get("ns") or "").strip()
            patch = item.get("patch")
            if not ns or not isinstance(patch, dict):
                raise ValueError("配置段 %s 的 settings 项需含 ns 与 patch 对象" % section)
            if len(json.dumps(patch, ensure_ascii=False)) > MAX_PATCH_BYTES:
                raise ValueError("配置段 %s 的 patch 过大" % section)
            cleaned_settings.append({"ns": ns, "patch": patch})
        credentials = spec.get("credentials") or []
        if not isinstance(credentials, list):
            raise ValueError("配置段 %s 的 credentials 应为列表" % section)
        cleaned_credentials = []
        for item in credentials:
            if not isinstance(item, dict):
                raise ValueError("配置段 %s 的 credentials 项格式无效" % section)
            ref = str(item.get("ref") or "").strip()
            value = str(item.get("value") or "")
            if not ref or len(ref) > 64 or not ref.replace("_", "").isalnum():
                raise ValueError("配置段 %s 的凭据引用名无效" % section)
            if not value or len(value) > MAX_CREDENTIAL_BYTES:
                raise ValueError("配置段 %s 的凭据值无效或过长" % section)
            cleaned_credentials.append({"ref": ref, "value": value})
        hidden = spec.get("hidden_sections") or []
        if not isinstance(hidden, list) or not all(isinstance(x, str) for x in hidden):
            raise ValueError("配置段 %s 的 hidden_sections 应为字符串列表" % section)
        entry[section] = {
            "managed": True,
            "label": label,
            "settings": cleaned_settings,
            "credentials": cleaned_credentials,
            "hidden_sections": [str(x).strip()[:64] for x in hidden if str(x).strip()],
        }
    return entry


def get_managed(app):
    """完整受管设置（含凭据明文，仅限应用侧数据口）。"""
    return _load().get("apps", {}).get(app) or {}


def get_managed_masked(app):
    """管理端视图：凭据值脱敏。"""
    result = {}
    for section, spec in get_managed(app).items():
        if not isinstance(spec, dict):
            continue
        masked = {k: v for k, v in spec.items() if k != "credentials"}
        creds = spec.get("credentials") or []
        if creds:
            masked["credentials"] = [
                {"ref": c.get("ref", ""), "value": mask_value(str(c.get("value") or ""))}
                for c in creds
            ]
        result[section] = masked
    return result


def admin_view(app):
    """管理端可编辑视图：inloe 的 model 段由 INLOE 管理端「模型配置」统一派生，不在此展示/编辑。"""
    result = get_managed_masked(app)
    if app == "inloe":
        result.pop(MODEL_SECTION, None)
    return result


def _backend_base_url():
    return (os.environ.get("INLOE_API_BASE_URL") or "").strip().rstrip("/")


def fetch_platform_model_section():
    """从 INLOE API 拉取由「模型配置」派生的插件受管模型段；不可用时返回 None（回退静态段）。"""
    base = _backend_base_url()
    secret = (os.environ.get("INLOE_INTERNAL_TOKEN_SECRET") or "").strip()
    if not base or not secret:
        return None
    now = time.time()
    if (_backend_cache["base_url"] == base
            and now - _backend_cache["at"] < BACKEND_CACHE_TTL_SECONDS):
        return _backend_cache["value"]
    tenant = (os.environ.get("INLOE_TENANT") or "tenant_001").strip()
    query = urllib.parse.urlencode({"app": "inloe", "tenant": tenant})
    request = urllib.request.Request(
        "%s/internal/model-providers/managed?%s" % (base, query),
        headers={"X-Internal-Token": secret, "Accept": "application/json"},
        method="GET",
    )
    value = None
    try:
        with urllib.request.urlopen(request, timeout=3) as response:
            body = json.loads(response.read().decode("utf-8"))
        section = ((body.get("sections") or {}).get(MODEL_SECTION)
                   if isinstance(body, dict) else None)
        if isinstance(section, dict) and "managed" in section:
            value = {
                "managed": bool(section.get("managed")),
                "label": str(section.get("label") or ""),
                "settings": section.get("settings") or [],
                "credentials": section.get("credentials") or [],
                "hidden_sections": section.get("hidden_sections") or [],
            }
    except Exception:
        value = None
    _backend_cache.update({"at": now, "base_url": base, "value": value})
    return value


def get_managed_for_app(app):
    """数据口下发视图：inloe 的 model 段优先取 INLOE 管理端「模型配置」派生结果。"""
    data = dict(get_managed(app))
    if app == "inloe":
        derived = fetch_platform_model_section()
        if derived is not None:
            data[MODEL_SECTION] = derived
    return data


def set_managed(app, payload):
    """整体替换某应用的受管设置；返回保存后的完整条目（明文）。

    管理端回读的凭据是掩码值，若保存时未改动（仍含掩码星号），
    则保留存储中的明文原值，避免脱敏值覆盖真密钥。
    """
    if app == "inloe" and isinstance(payload, dict) and MODEL_SECTION in payload:
        raise ValueError("模型配置已统一至 INLOE 管理端「模型配置」，此处不再接受 model 段")
    entry = _validate(app, payload)
    data = _load()
    apps = data.setdefault("apps", {})
    previous = apps.get(app) or {}
    for section, spec in entry.items():
        if not spec.get("managed"):
            continue
        prev_section = previous.get(section) or {}
        prev_creds = {c.get("ref"): c.get("value")
                      for c in (prev_section.get("credentials") or [])}
        for cred in spec.get("credentials", []):
            if "*" in cred["value"] and prev_creds.get(cred["ref"]):
                cred["value"] = prev_creds[cred["ref"]]
    saved = {"updated_at": _now(), **entry}
    if app == "inloe" and isinstance(previous.get(MODEL_SECTION), dict):
        # 兼容保留静态旧段，INLOE API 不可达时仍可回退；数据口优先下发管理端派生结果
        saved[MODEL_SECTION] = previous[MODEL_SECTION]
    apps[app] = saved
    _save(data)
    return apps[app]


def mask_value(value):
    """密钥脱敏：保留前 4 后 4，中间以 * 代替。"""
    if len(value) <= 8:
        return "*" * len(value)
    return value[:4] + "*" * 8 + value[-4:]
