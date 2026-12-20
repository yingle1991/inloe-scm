#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""每用户上下文记忆存储（config/memories.json，仅普通文本条目，不落任何凭据）。

- 数据口：GET /memory/v1/get、POST /memory/v1/set、POST /memory/v1/clear（Bearer 会话，仅本人）
- 结构：{"users": {"<username>": {"enabled": bool, "entries": [{"id", "text", "source", "created_at", "updated_at"}]}}}
- 条目 source 为 "manual"（面板手动）或 "auto"（自动汇总）；缺省视为 "manual"。
- 文件 chmod 600、已加入 .gitignore；路径可用 ZC_MEMORIES_FILE 覆盖。
"""
import datetime
import json
import os
import secrets
from pathlib import Path

from .config import PROJECT_ROOT

MEMORIES_PATH = Path(os.environ.get("ZC_MEMORIES_FILE") or str(PROJECT_ROOT / "config" / "memories.json"))

MAX_ENTRIES = 50
MAX_TEXT_LEN = 500
VALID_SOURCES = ("manual", "auto")


def _load():
    if not MEMORIES_PATH.exists():
        return {"users": {}}
    try:
        with open(MEMORIES_PATH, "r", encoding="utf-8") as f:
            data = json.load(f)
        data.setdefault("users", {})
        return data
    except Exception:
        return {"users": {}}


def _save(data):
    MEMORIES_PATH.parent.mkdir(parents=True, exist_ok=True)
    tmp = MEMORIES_PATH.with_suffix(".tmp")
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=2)
    os.chmod(tmp, 0o600)
    tmp.replace(MEMORIES_PATH)


def _now():
    return datetime.datetime.now().isoformat(timespec="seconds")


def _validate_entries(entries):
    """校验并规范化条目列表；非法输入抛 ValueError。"""
    if not isinstance(entries, list):
        raise ValueError("entries 应为列表")
    if len(entries) > MAX_ENTRIES:
        raise ValueError("记忆条目最多 %d 条" % MAX_ENTRIES)
    seen = set()
    cleaned = []
    for entry in entries:
        if not isinstance(entry, dict):
            raise ValueError("记忆条目格式无效")
        text = str(entry.get("text") or "").strip()
        if not text:
            continue
        if len(text) > MAX_TEXT_LEN:
            raise ValueError("单条记忆最长 %d 字" % MAX_TEXT_LEN)
        eid = str(entry.get("id") or "").strip()
        if eid and eid in seen:
            raise ValueError("记忆条目 id 重复")
        if eid:
            seen.add(eid)
        source = str(entry.get("source") or "").strip()
        if source not in VALID_SOURCES:
            source = ""
        cleaned.append({"id": eid, "text": text, "source": source})
    return cleaned


def get_memory(username):
    """读取用户记忆；不存在时返回默认形态。"""
    record = _load().get("users", {}).get(username)
    if not record:
        return {"enabled": True, "entries": []}
    return {
        "enabled": bool(record.get("enabled", True)),
        "entries": [
            {k: entry.get(k) for k in ("id", "text", "source", "created_at", "updated_at")}
            for entry in record.get("entries", [])
        ],
    }


def set_memory(username, enabled, entries):
    """整体替换用户记忆（保留既有条目的创建时间）；返回保存后的记录。"""
    if not isinstance(enabled, bool):
        raise ValueError("enabled 应为布尔值")
    cleaned = _validate_entries(entries)
    data = _load()
    users = data.setdefault("users", {})
    record = users.get(username)
    if not isinstance(record, dict):
        record = {"enabled": True, "entries": []}
    by_id = {entry.get("id"): entry for entry in record.get("entries", [])}
    now = _now()
    saved = []
    for entry in cleaned:
        previous = by_id.get(entry["id"]) if entry["id"] else None
        saved.append({
            "id": entry["id"] or secrets.token_hex(8),
            "text": entry["text"],
            "source": entry["source"]
            or (previous.get("source") if previous and previous.get("source") in VALID_SOURCES else "manual"),
            "created_at": previous.get("created_at") if previous else now,
            "updated_at": now,
        })
    record = {"enabled": enabled, "entries": saved}
    users[username] = record
    _save(data)
    return get_memory(username)


def clear_memory(username):
    """清空用户全部记忆条目（enabled 保持原值）。"""
    data = _load()
    record = data.get("users", {}).get(username)
    if not record:
        return {"enabled": True, "entries": []}
    record["entries"] = []
    _save(data)
    return get_memory(username)


def list_memories():
    """全部用户的记忆（管理端查看用，含条目内容）。"""
    rows = []
    for username, record in _load().get("users", {}).items():
        entries = [
            {k: entry.get(k) for k in ("id", "text", "source", "created_at", "updated_at")}
            for entry in record.get("entries", [])
        ]
        stamps = [e.get("updated_at") or e.get("created_at") or "" for e in entries]
        rows.append({
            "username": username,
            "enabled": bool(record.get("enabled", True)),
            "count": len(entries),
            "updated_at": max(stamps) if stamps else "",
            "entries": entries,
        })
    rows.sort(key=lambda r: r["username"])
    return rows
