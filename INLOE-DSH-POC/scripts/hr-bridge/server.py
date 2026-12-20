#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""INLOE HR 只读桥接服务。

本机封装：
- EvoOntology SemanticLayer（browse/resolve，HR92GP6 本体 store）
- hr-talent 技能脚本（profile/recommend/reserve）
- hr-db-reader 技能脚本（tables/describe/query，只读 SQL 守卫）

只绑定 127.0.0.1，POST 接口要求 Bearer 令牌；不返回/打印任何凭证配置。
"""
import argparse
import hmac
import importlib.util
import json
import os
import re
import subprocess
import sys
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HOME = os.path.expanduser("~")


def _env(name, default):
    value = os.environ.get(name)
    return value.strip() if value and value.strip() else default


EVO_IMPORT_DIR = _env("INLOE_EVOONTOLOGY_PATH", os.path.join(
    HOME, "ai_workspace", "EvoOntology", "plugins", "claude-code"))
HR_STORE = _env("INLOE_HR_ONTOLOGY_STORE", os.path.join(
    HOME, "ai_workspace", "hr-ontology", ".evoontology"))
HR_TALENT_DIR = _env("INLOE_HR_TALENT_SKILL_DIR", os.path.join(
    HOME, ".qoder-cn", "skills", "hr-talent"))
HR_DB_DIR = _env("INLOE_HR_DB_SKILL_DIR", os.path.join(
    HOME, ".qoder-cn", "skills", "hr-db-reader"))
PYTHON_BIN = _env("INLOE_HR_PYTHON", sys.executable)
TOKEN_FILE = _env("INLOE_HR_BRIDGE_TOKEN_FILE", os.path.join(
    HOME, ".config", "inloe", "hr-bridge-token"))
DEFAULT_TIMEOUT = float(_env("INLOE_HR_BRIDGE_TIMEOUT_SECONDS", "55"))
MAX_BODY_BYTES = 64 * 1024
MAX_CONTENT_CHARS = int(_env("INLOE_HR_BRIDGE_MAX_CONTENT_CHARS", "60000"))

CONTROL_RE = re.compile(r"[\x00-\x08\x0b\x0c\x0e-\x1f\x7f]")
TABLE_RE = re.compile(r"^[A-Za-z][A-Za-z0-9_$#]{0,63}$")
PATTERN_RE = re.compile(r"^[A-Za-z0-9_%]{1,64}$")


def load_token():
    env_token = os.environ.get("INLOE_HR_BRIDGE_TOKEN", "").strip()
    if env_token:
        return env_token
    try:
        with open(TOKEN_FILE, "r", encoding="utf-8") as f:
            return f.read().strip()
    except OSError:
        return ""


TOKEN = load_token()

_semantic_lock = threading.Lock()
_readonly_lock = threading.Lock()
_readonly_guard = None


class BridgeError(Exception):
    def __init__(self, status, code, message):
        super().__init__(message)
        self.status = status
        self.code = code
        self.message = message


def active_version():
    try:
        with open(os.path.join(HR_STORE, "active.json"), "r", encoding="utf-8") as f:
            return json.load(f).get("active_version")
    except (OSError, ValueError):
        return None


def load_semantic_layer():
    if EVO_IMPORT_DIR not in sys.path:
        sys.path.insert(0, EVO_IMPORT_DIR)
    from evoontology.runtime.runtime import SemanticLayer
    return SemanticLayer.load(HR_STORE)


def readonly_guard():
    global _readonly_guard
    with _readonly_lock:
        if _readonly_guard is not None:
            return _readonly_guard
        script = os.path.join(HR_DB_DIR, "scripts", "query.py")
        spec = importlib.util.spec_from_file_location("inloe_hr_db_reader_query", script)
        if spec is None or spec.loader is None:
            raise BridgeError(503, "HR_BRIDGE_UNAVAILABLE", "hr-db-reader 脚本缺失")
        module = importlib.util.module_from_spec(spec)
        try:
            spec.loader.exec_module(module)
        except SystemExit as e:
            raise BridgeError(503, "HR_BRIDGE_UNAVAILABLE", "hr-db-reader 依赖不可用") from e
        _readonly_guard = module
        return module


def clean_text(value, name, max_len, required=True):
    if value is None:
        if required:
            raise BridgeError(400, "HR_BRIDGE_PARAM_INVALID", "缺少必填参数：" + name)
        return None
    if not isinstance(value, str):
        raise BridgeError(400, "HR_BRIDGE_PARAM_INVALID", name + " 应为字符串")
    text = value.strip()
    if not text:
        if required:
            raise BridgeError(400, "HR_BRIDGE_PARAM_INVALID", "缺少必填参数：" + name)
        return None
    if len(text) > max_len:
        raise BridgeError(400, "HR_BRIDGE_PARAM_INVALID", name + " 超长（上限 %d 字符）" % max_len)
    if CONTROL_RE.search(text):
        raise BridgeError(400, "HR_BRIDGE_PARAM_INVALID", name + " 含非法控制字符")
    return text


def optional_int(body, name, min_value, max_value, default):
    value = body.get(name)
    if value is None or value == "":
        return default
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        raise BridgeError(400, "HR_BRIDGE_PARAM_INVALID", name + " 应为整数")
    if isinstance(value, float) and not value.is_integer():
        raise BridgeError(400, "HR_BRIDGE_PARAM_INVALID", name + " 应为整数")
    number = int(value)
    if number < min_value or number > max_value:
        raise BridgeError(400, "HR_BRIDGE_PARAM_INVALID",
                          "%s 取值范围 %d..%d" % (name, min_value, max_value))
    return number


def optional_float(body, name, min_value, max_value, default):
    value = body.get(name)
    if value is None or value == "":
        return default
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        raise BridgeError(400, "HR_BRIDGE_PARAM_INVALID", name + " 应为数字")
    number = float(value)
    if number < min_value or number > max_value:
        raise BridgeError(400, "HR_BRIDGE_PARAM_INVALID",
                          "%s 取值范围 %s..%s" % (name, min_value, max_value))
    return number


def clamp_content(text):
    if len(text) > MAX_CONTENT_CHARS:
        return text[:MAX_CONTENT_CHARS] + "\n\n…（输出超长已截断）", True
    return text, False


def run_script(skill_dir, script, args, timeout=None):
    path = os.path.join(skill_dir, "scripts", script)
    if not os.path.isfile(path):
        raise BridgeError(503, "HR_BRIDGE_UNAVAILABLE", "技能脚本缺失：" + script)
    try:
        proc = subprocess.run(
            [PYTHON_BIN, path, *args],
            cwd=skill_dir,
            capture_output=True,
            text=True,
            timeout=timeout or DEFAULT_TIMEOUT,
            check=False,
        )
    except subprocess.TimeoutExpired as e:
        raise BridgeError(504, "HR_BRIDGE_TIMEOUT", "HR 技能执行超时：" + script) from e
    except OSError as e:
        raise BridgeError(503, "HR_BRIDGE_UNAVAILABLE", "无法启动 HR 技能：" + script) from e
    out = (proc.stdout or "").strip()
    err = (proc.stderr or "").strip()
    text = out if out else err
    if not text and proc.returncode != 0:
        text = "技能执行失败（exit=%d）" % proc.returncode
    content, truncated = clamp_content(text)
    ok = proc.returncode == 0 and not content.lstrip().startswith("❌")
    return {
        "ok": ok,
        "format": "markdown",
        "content": content,
        "truncated": truncated,
        "exitCode": proc.returncode,
    }


def ontology_browse(body):
    query = clean_text(body.get("query"), "query", 200)
    kind = body.get("kind") or "term"
    if kind not in ("term", "mapping", "relation", "constraint", "all"):
        raise BridgeError(400, "HR_BRIDGE_PARAM_INVALID",
                          "kind 取值须为 term/mapping/relation/constraint/all")
    limit = optional_int(body, "limit", 1, 6, 6)
    with _semantic_lock:
        layer = load_semantic_layer()
        return layer.browse(query=query, kind=kind, limit=limit)


def ontology_resolve(body):
    mentions = body.get("mentions")
    if isinstance(mentions, str):
        parts = [p.strip() for p in re.split(r"[,，、;；]+", mentions)]
        mentions = [p for p in parts if p]
    if not isinstance(mentions, list) or not mentions:
        raise BridgeError(400, "HR_BRIDGE_PARAM_INVALID", "mentions 须为非空字符串列表或用逗号/顿号分隔的字符串")
    cleaned = []
    for item in mentions:
        text = clean_text(item, "mentions", 100)
        if text not in cleaned:
            cleaned.append(text)
    if len(cleaned) > 20:
        raise BridgeError(400, "HR_BRIDGE_PARAM_INVALID", "mentions 最多 20 个（本体单次最多解析前 5 个）")
    context = clean_text(body.get("context"), "context", 500, required=False)
    with _semantic_lock:
        layer = load_semantic_layer()
        return layer.resolve(mentions=cleaned, context=context)


def talent_profile(body):
    key = clean_text(body.get("key"), "key", 64)
    if key.startswith("-"):
        raise BridgeError(400, "HR_BRIDGE_PARAM_INVALID", "key 不能以 - 开头")
    kind = clean_text(body.get("kind"), "kind", 16, required=False)
    args = [key]
    if kind:
        if kind not in ("tech", "mgmt", "campus"):
            raise BridgeError(400, "HR_BRIDGE_PARAM_INVALID", "kind 取值须为 tech/mgmt/campus")
        args += ["--kind", kind]
    return run_script(HR_TALENT_DIR, "profile.py", args)


def talent_recommend(body):
    keyword = clean_text(body.get("keyword"), "keyword", 100)
    if keyword.startswith("-"):
        raise BridgeError(400, "HR_BRIDGE_PARAM_INVALID", "keyword 不能以 - 开头")
    top = optional_int(body, "top", 1, 20, 10)
    pool = optional_int(body, "pool", 50, 1000, 300)
    min_wy = optional_float(body, "minWorkYears", 0, 60, None)
    max_wy = optional_float(body, "maxWorkYears", 0, 60, None)
    if min_wy is not None and max_wy is not None and min_wy > max_wy:
        raise BridgeError(400, "HR_BRIDGE_PARAM_INVALID", "minWorkYears 不能大于 maxWorkYears")
    args = [keyword, "--top", str(top), "--pool", str(pool)]
    if min_wy is not None:
        args += ["--min-wy", str(min_wy)]
    if max_wy is not None:
        args += ["--max-wy", str(max_wy)]
    return run_script(HR_TALENT_DIR, "recommend.py", args)


def talent_reserve(body):
    keyword = clean_text(body.get("keyword"), "keyword", 100)
    if keyword.startswith("-"):
        raise BridgeError(400, "HR_BRIDGE_PARAM_INVALID", "keyword 不能以 - 开头")
    top = optional_int(body, "top", 1, 20, 10)
    return run_script(HR_TALENT_DIR, "reserve.py", [keyword, "--top", str(top)])


def db_tables(body):
    pattern = clean_text(body.get("pattern"), "pattern", 64, required=False) or "PS_DC_INT_AI%"
    if not PATTERN_RE.match(pattern):
        raise BridgeError(400, "HR_BRIDGE_PARAM_INVALID", "pattern 仅允许字母/数字/下划线/%")
    sql = ("SELECT TABLE_NAME FROM USER_TABLES WHERE TABLE_NAME LIKE '%s' "
           "ORDER BY TABLE_NAME" % pattern)
    guard = readonly_guard()
    ok, reason = guard.is_readonly(sql)
    if not ok:
        raise BridgeError(400, "HR_BRIDGE_PARAM_INVALID", "表清单查询未通过只读校验：" + reason)
    res = run_script(HR_DB_DIR, "query.py",
                     ["query", sql, "--limit", "200", "--format", "json"])
    if not res["ok"]:
        return {"ok": False, "format": "text", "content": res["content"], "exitCode": res.get("exitCode")}
    try:
        rows = json.loads(res["content"])
    except ValueError:
        return {"ok": True, "format": "text", "content": res["content"]}
    tables = [row.get("TABLE_NAME") for row in rows if isinstance(row, dict) and row.get("TABLE_NAME")]
    return {"ok": True, "tables": tables, "count": len(tables), "truncated": len(tables) >= 200}


def db_describe(body):
    table = clean_text(body.get("table"), "table", 64)
    if not TABLE_RE.match(table):
        raise BridgeError(400, "HR_BRIDGE_PARAM_INVALID", "table 名称不合法")
    return run_script(HR_DB_DIR, "query.py", ["describe", table.upper()])


def db_query(body):
    sql = clean_text(body.get("sql"), "sql", 4000)
    max_rows = optional_int(body, "maxRows", 1, 200, 200)
    guard = readonly_guard()
    ok, reason = guard.is_readonly(sql)
    if not ok:
        raise BridgeError(400, "HR_SQL_FORBIDDEN", "安全拦截：" + reason + "（仅允许只读查询）")
    res = run_script(HR_DB_DIR, "query.py",
                     ["query", sql, "--limit", str(max_rows), "--format", "json"])
    content = res["content"]
    if not res["ok"]:
        return {"ok": False, "format": "text", "content": content, "exitCode": res.get("exitCode")}
    try:
        rows = json.loads(content)
    except ValueError:
        return {"ok": True, "format": "text", "content": content}
    if not isinstance(rows, list):
        return {"ok": True, "format": "text", "content": content}
    return {
        "ok": True,
        "format": "json",
        "rows": rows,
        "rowCount": len(rows),
        "maxRows": max_rows,
        "possiblyTruncated": len(rows) >= max_rows,
    }


ROUTES = {
    "/hr/ontology/browse": ontology_browse,
    "/hr/ontology/resolve": ontology_resolve,
    "/hr/talent/profile": talent_profile,
    "/hr/talent/recommend": talent_recommend,
    "/hr/talent/reserve": talent_reserve,
    "/hr/db/tables": db_tables,
    "/hr/db/describe": db_describe,
    "/hr/db/query": db_query,
}


class Handler(BaseHTTPRequestHandler):
    server_version = "inloe-hr-bridge"
    sys_version = ""

    def log_message(self, fmt, *args):
        sys.stderr.write("[hr-bridge] %s %s\n" % (self.log_date_time_string(), fmt % args))

    def send_json(self, status, payload):
        data = json.dumps(payload, ensure_ascii=False, default=str).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(data)

    def authorized(self):
        if not TOKEN:
            return False
        header = self.headers.get("Authorization", "")
        if not header.startswith("Bearer "):
            return False
        return hmac.compare_digest(header[7:].strip(), TOKEN)

    def do_GET(self):
        if self.path.split("?", 1)[0] == "/health":
            self.send_json(200, {
                "ok": True,
                "service": "inloe-hr-bridge",
                "ontologyVersion": active_version(),
                "authConfigured": bool(TOKEN),
                "timeoutSeconds": DEFAULT_TIMEOUT,
            })
            return
        self.send_json(404, {"error": {"code": "HR_BRIDGE_NOT_FOUND", "message": "接口不存在"}})

    def do_POST(self):
        path = self.path.split("?", 1)[0]
        handler = ROUTES.get(path)
        if handler is None:
            self.send_json(404, {"error": {"code": "HR_BRIDGE_NOT_FOUND", "message": "接口不存在"}})
            return
        if not self.authorized():
            self.send_json(401, {"error": {"code": "HR_BRIDGE_UNAUTHORIZED", "message": "桥接令牌无效"}})
            return
        length_raw = self.headers.get("Content-Length", "0")
        try:
            length = int(length_raw)
        except ValueError:
            length = -1
        if length < 0 or length > MAX_BODY_BYTES:
            self.send_json(413, {"error": {"code": "HR_BRIDGE_TOO_LARGE", "message": "请求体过大"}})
            return
        raw = self.rfile.read(length) if length else b"{}"
        try:
            body = json.loads(raw.decode("utf-8") or "{}")
        except (UnicodeDecodeError, ValueError):
            self.send_json(400, {"error": {"code": "HR_BRIDGE_BAD_JSON", "message": "请求体不是合法 JSON"}})
            return
        if not isinstance(body, dict):
            self.send_json(400, {"error": {"code": "HR_BRIDGE_BAD_JSON", "message": "请求体应为 JSON 对象"}})
            return
        try:
            result = handler(body)
            self.send_json(200, result)
        except BridgeError as e:
            self.send_json(e.status, {"error": {"code": e.code, "message": e.message}})
        except Exception as e:  # noqa: BLE001 - 统一桥接错误，避免泄露堆栈细节
            sys.stderr.write("[hr-bridge] unexpected error on %s: %s\n" % (path, type(e).__name__))
            self.send_json(502, {"error": {
                "code": "HR_BRIDGE_ERROR",
                "message": "HR 桥接服务处理失败：" + type(e).__name__,
            }})


def main():
    parser = argparse.ArgumentParser(description="INLOE HR 只读桥接服务")
    parser.add_argument("--host", default=_env("INLOE_HR_BRIDGE_HOST", "127.0.0.1"))
    parser.add_argument("--port", type=int, default=int(_env("INLOE_HR_BRIDGE_PORT", "18710")))
    args = parser.parse_args()
    if args.host not in ("127.0.0.1", "localhost", "::1"):
        sys.stderr.write("hr-bridge 仅允许绑定回环地址\n")
        sys.exit(2)
    if not TOKEN:
        sys.stderr.write("缺少桥接令牌：请配置 INLOE_HR_BRIDGE_TOKEN 或令牌文件\n")
        sys.exit(2)
    server = ThreadingHTTPServer((args.host, args.port), Handler)
    sys.stderr.write("[hr-bridge] listening on %s:%d version=%s\n" % (
        args.host, args.port, active_version() or "unknown"))
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
