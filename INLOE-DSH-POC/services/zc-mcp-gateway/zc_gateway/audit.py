#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""审计层：全链路日志（方案文档 §7 字段规范）。

JSONL 按天分文件、append-only。字段：trace_id / actor / agent / auth / scope / request / sql / result / quota / duration_ms。
scope 记录本次调用的组织/租户/公司数据范围与来源（token/header/policy），越权拦截同样留痕。
写日志失败绝不阻断查询；配额统计也直接读当日审计文件（成功记录计数）。
"""
import datetime
import json
import os
from pathlib import Path

from .config import PROJECT_ROOT


def _audit_dir(policy):
    env = os.environ.get("ZC_LOG_DIR")
    if env:
        p = Path(env)
        return p if p.is_absolute() else PROJECT_ROOT / p
    d = policy.get("audit", {}).get("log_dir", "logs")
    p = Path(d)
    return p if p.is_absolute() else PROJECT_ROOT / p


def audit_path(policy, day=None):
    day = day or datetime.date.today().isoformat()
    return _audit_dir(policy) / ("audit-%s.jsonl" % day)


def write(policy, entry):
    try:
        if not policy.get("audit", {}).get("enabled", True):
            return
        d = _audit_dir(policy)
        d.mkdir(parents=True, exist_ok=True)
        with open(audit_path(policy), "a", encoding="utf-8") as f:
            f.write(json.dumps(entry, ensure_ascii=False, default=str) + "\n")
    except Exception:
        pass


def today_usage(policy):
    """统计今日成功查询的次数与行数（用于配额闸门）。"""
    used = {"queries": 0, "rows": 0}
    p = audit_path(policy)
    if not p.exists():
        return used
    try:
        with open(p, "r", encoding="utf-8") as f:
            for line in f:
                try:
                    o = json.loads(line)
                except Exception:
                    continue
                res = o.get("result", {})
                if res.get("status") == "OK":
                    used["queries"] += 1
                    used["rows"] += int(res.get("row_count") or 0)
    except Exception:
        pass
    return used


def query(policy, days=1, status=None, tool=None, credential_id=None, trace=None, actor_role=None):
    """按天回溯读取审计条目（旧→新）。全部过滤条件均可选。"""
    out = []
    today = datetime.date.today()
    for i in range(max(1, days) - 1, -1, -1):
        day = (today - datetime.timedelta(days=i)).isoformat()
        p = audit_path(policy, day)
        if not p.exists():
            continue
        with open(p, "r", encoding="utf-8") as f:
            for line in f:
                line = line.strip()
                if not line:
                    continue
                try:
                    o = json.loads(line)
                except Exception:
                    continue
                if status and o.get("result", {}).get("status") != status:
                    continue
                if tool and o.get("request", {}).get("tool") != tool:
                    continue
                if credential_id and o.get("auth", {}).get("credential_id") != credential_id:
                    continue
                if trace and not str(o.get("trace_id", "")).startswith(trace):
                    continue
                if actor_role and o.get("actor", {}).get("role") != actor_role:
                    continue
                out.append(o)
    return out


def make_entry(trace_id, identity, tool, params, duration_ms, result_status,
               block_reason=None, template_id=None, sql_text=None, sql_params=None,
               row_count=0, mask_level=None, data_as_of=None, quota=None, scope=None):
    return {
        "trace_id": trace_id,
        "ts": datetime.datetime.now().isoformat(timespec="seconds"),
        "duration_ms": duration_ms,
        "actor": {
            "user_id": identity.get("user_id", ""),
            "user_name": identity.get("user_name", ""),
            "username": identity.get("username", ""),
            "role": identity.get("role", ""),
            "dept": identity.get("dept", ""),
        },
        "agent": {
            "platform": identity.get("platform", ""),
            "session_id": identity.get("session_id", ""),
        },
        "network": {"client_ip": identity.get("client_ip", "")},
        "auth": {"method": identity.get("auth_method") or "local_role",
                 "credential_id": identity.get("credential_id", "")},
        "scope": scope or {},
        "request": {"tool": tool, "params": params},
        "sql": {"template_id": template_id, "text": sql_text, "params": sql_params} if sql_text else None,
        "result": {
            "status": result_status,
            "block_reason": block_reason,
            "row_count": row_count,
            "mask_level": mask_level,
            "data_as_of": data_as_of,
        },
        "quota": quota or {},
    }
