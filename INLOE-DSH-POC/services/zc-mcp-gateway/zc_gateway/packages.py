#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""应用扩展包仓库（config/packages.json 目录 + data/packages/<kind>/ 存包）。

统一管理两类可在线安装的 DSH 扩展，供 Inloe 客户端分发：
- kind=plugin：DSH 插件 bundle（tgz，含 package/package.json 且声明 dsh.bundle.patch），
  客户端经 pluginManager.installBundle 安装进 profile。
- kind=skill：DSH 技能（tgz，根目录含 SKILL.md），客户端解压到 ~/.dsh/skills/<name>/，
  filesystem provider 监听目录变更自动热刷新。

接口：
- 管理端：POST /admin/api/packages/upload?kind=&managed=（上传 tgz）、
  GET /admin/api/packages（列表）、POST /admin/api/packages/managed（受管开关）、
  POST /admin/api/packages/remove（删除）。
- 数据口：GET /packages/v1/list?kind=（Bearer 会话，目录）、
  GET /packages/v1/download?kind=&name=（Bearer 会话，tgz 字节流）。

受管（managed=true）扩展由服务端强制分发：客户端自动安装并锁定，不可卸载/禁用。
扩展包是代码而非密钥，目录与文件均不含敏感凭据；文件 chmod 644、目录已加入 .gitignore。
"""
import datetime
import hashlib
import io
import json
import os
import re
import tarfile
from pathlib import Path

from .config import PROJECT_ROOT

CATALOG_PATH = Path(os.environ.get("ZC_PACKAGES_FILE") or str(PROJECT_ROOT / "config" / "packages.json"))
PACKAGE_DIR = Path(os.environ.get("ZC_PACKAGES_DIR") or str(PROJECT_ROOT / "data" / "packages"))

KINDS = ("plugin", "skill")
MAX_PACKAGE_BYTES = 50 * 1024 * 1024  # 单个扩展包上限 50 MiB
# npm 包名：可选 @scope/，小写 URL 安全段（与 DSH install-spec 同口径）
PLUGIN_NAME_PATTERN = re.compile(r"^(?:@[a-z0-9][a-z0-9._~-]*\/)?[a-z0-9][a-z0-9._~-]*$")
# 技能名用作目录名：禁止路径分隔与 ..，防目录穿越
SKILL_NAME_PATTERN = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]*$")
VERSION_PATTERN = re.compile(r"^[0-9]+\.[0-9]+\.[0-9]+(?:[-+][0-9A-Za-z.-]+)?$")


def _load():
    if not CATALOG_PATH.exists():
        return {"packages": {}}
    try:
        with open(CATALOG_PATH, "r", encoding="utf-8") as f:
            data = json.load(f)
        data.setdefault("packages", {})
        return data
    except Exception:
        return {"packages": {}}


def _save(data):
    CATALOG_PATH.parent.mkdir(parents=True, exist_ok=True)
    tmp = CATALOG_PATH.with_suffix(".tmp")
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=2)
    os.chmod(tmp, 0o600)
    tmp.replace(CATALOG_PATH)


def _now():
    return datetime.datetime.now().isoformat(timespec="seconds")


def _key(kind, name):
    return "%s:%s" % (kind, name)


def _safe_filename(kind, name, version):
    stem = name.replace("@", "").replace("/", "__")
    return "%s-%s.tgz" % (stem, version)


def _check_kind(kind):
    kind = str(kind or "").strip()
    if kind not in KINDS:
        raise ValueError("kind 必须是 plugin 或 skill")
    return kind


def _tar_members(raw):
    try:
        tar = tarfile.open(fileobj=io.BytesIO(raw), mode="r:gz")
    except tarfile.TarError as e:
        raise ValueError("扩展包不是有效的 tgz：%s" % e)
    return tar


def _validate_plugin(raw):
    """插件 bundle：读 package/package.json，校验 dsh.bundle.patch。"""
    with _tar_members(raw) as tar:
        member = next(
            (m for m in tar.getmembers()
             if m.name in ("package/package.json", "./package/package.json") and m.isfile()),
            None,
        )
        if member is None:
            raise ValueError("插件包缺少 package/package.json")
        if member.size > 1024 * 1024:
            raise ValueError("package.json 过大")
        try:
            manifest = json.load(tar.extractfile(member))
        except (json.JSONDecodeError, UnicodeDecodeError):
            raise ValueError("package.json 解析失败")
    if not isinstance(manifest, dict):
        raise ValueError("package.json 应为对象")
    name = str(manifest.get("name") or "").strip()
    version = str(manifest.get("version") or "").strip()
    if not name or len(name) > 214 or not PLUGIN_NAME_PATTERN.match(name):
        raise ValueError("插件包名无效（需符合 npm 包名规范）")
    if not VERSION_PATTERN.match(version):
        raise ValueError("插件版本无效（需 semver，如 0.1.3）")
    dsh = manifest.get("dsh")
    if not isinstance(dsh, dict) or not isinstance(dsh.get("bundle"), dict) \
            or not dsh["bundle"].get("patch"):
        raise ValueError("不是 DSH 插件 bundle（package.json 缺 dsh.bundle.patch）")
    description = str(manifest.get("description") or "").strip()[:500]
    return name, version, description


def _parse_frontmatter(text):
    """解析 SKILL.md 顶部 YAML frontmatter 的 name/description（仅取简单键值）。"""
    if not text.startswith("---"):
        return {}
    end = text.find("\n---", 3)
    if end == -1:
        return {}
    block = text[3:end]
    result = {}
    for line in block.splitlines():
        key, sep, value = line.partition(":")
        if sep and key.strip() in ("name", "description"):
            result[key.strip()] = value.strip().strip("'\"")
    return result


def _validate_skill(raw):
    """技能：根目录须含 SKILL.md，从 frontmatter 取 name/description。"""
    with _tar_members(raw) as tar:
        member = next(
            (m for m in tar.getmembers()
             if m.name in ("SKILL.md", "./SKILL.md") and m.isfile()),
            None,
        )
        if member is None:
            raise ValueError("技能包根目录缺少 SKILL.md（请打包技能目录内容）")
        if member.size > 1024 * 1024:
            raise ValueError("SKILL.md 过大")
        try:
            text = tar.extractfile(member).read().decode("utf-8")
        except UnicodeDecodeError:
            raise ValueError("SKILL.md 编码无效")
    meta = _parse_frontmatter(text)
    name = str(meta.get("name") or "").strip()
    if not name or len(name) > 128 or not SKILL_NAME_PATTERN.match(name) or ".." in name:
        raise ValueError("技能名无效（SKILL.md frontmatter 需含合法 name）")
    description = str(meta.get("description") or "").strip()[:500]
    return name, "0.0.0", description


def register_package(kind, raw, managed=False):
    """校验并入库一个扩展包；同 kind 同名以最新上传覆盖。返回入库条目。"""
    kind = _check_kind(kind)
    if not raw:
        raise ValueError("扩展包为空")
    if len(raw) > MAX_PACKAGE_BYTES:
        raise ValueError("扩展包超过 50 MiB 上限")
    if kind == "plugin":
        name, version, description = _validate_plugin(raw)
    else:
        name, version, description = _validate_skill(raw)

    filename = _safe_filename(kind, name, version)
    dest_dir = PACKAGE_DIR / kind
    dest_dir.mkdir(parents=True, exist_ok=True)
    dest = dest_dir / filename
    tmp = dest.with_suffix(".tmp")
    with open(tmp, "wb") as f:
        f.write(raw)
    os.chmod(tmp, 0o644)
    tmp.replace(dest)

    data = _load()
    packages = data.setdefault("packages", {})
    key = _key(kind, name)
    previous = packages.get(key)
    if previous and previous.get("file") and previous["file"] != filename:
        try:
            (PACKAGE_DIR / kind / previous["file"]).unlink(missing_ok=True)
        except OSError:
            pass
    entry = {
        "kind": kind,
        "name": name,
        "version": version,
        "description": description,
        "managed": bool(managed),
        "file": filename,
        "size": len(raw),
        "sha256": hashlib.sha256(raw).hexdigest(),
        "uploaded_at": _now(),
    }
    packages[key] = entry
    _save(data)
    return entry


def list_packages(kind=None):
    """目录列表（按 kind+name 排序）；kind 为空返回全部。"""
    items = _load().get("packages", {}).values()
    if kind:
        kind = _check_kind(kind)
        items = [p for p in items if p.get("kind") == kind]
    return sorted(items, key=lambda p: (p.get("kind", ""), p.get("name", "")))


def get_package(kind, name):
    kind = _check_kind(kind)
    return _load().get("packages", {}).get(_key(kind, str(name or "").strip()))


def set_managed(kind, name, managed):
    kind = _check_kind(kind)
    data = _load()
    packages = data.setdefault("packages", {})
    entry = packages.get(_key(kind, str(name or "").strip()))
    if entry is None:
        raise ValueError("扩展不存在：%s/%s" % (kind, name))
    entry["managed"] = bool(managed)
    _save(data)
    return entry


def remove_package(kind, name):
    kind = _check_kind(kind)
    name = str(name or "").strip()
    data = _load()
    packages = data.setdefault("packages", {})
    entry = packages.pop(_key(kind, name), None)
    if entry is None:
        raise ValueError("扩展不存在：%s/%s" % (kind, name))
    if entry.get("file"):
        try:
            (PACKAGE_DIR / kind / entry["file"]).unlink(missing_ok=True)
        except OSError:
            pass
    _save(data)
    return entry


def package_bytes(kind, name):
    """读取扩展包 tgz 字节供数据口下载；不存在抛 ValueError。"""
    entry = get_package(kind, name)
    if entry is None:
        raise ValueError("扩展不存在：%s/%s" % (kind, name))
    path = PACKAGE_DIR / kind / entry["file"]
    if not path.is_file():
        raise ValueError("扩展文件缺失：%s" % entry["file"])
    return path.read_bytes()