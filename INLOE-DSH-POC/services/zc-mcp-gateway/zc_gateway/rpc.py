#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""JSON-RPC 2.0 消息分发（stdio 与 Streamable HTTP 两种传输共用）。

支持：initialize / notifications/* / ping / tools/list / tools/call。
返回 None 表示通知类消息（无需应答）。
"""
import json

from .tools import TOOLS, json_schema

PROTOCOL_DEFAULT = "2025-06-18"
SERVER_INFO = {"name": "zc-procurement", "version": "0.3.0"}


def tools_payload():
    return [{"name": name, "description": spec["description"], "inputSchema": json_schema(name)}
            for name, spec in TOOLS.items()]


def _err(mid, code, message):
    return {"jsonrpc": "2.0", "id": mid, "error": {"code": code, "message": message}}


def handle_message(msg, gw, identity):
    """处理一条 JSON-RPC 消息；返回响应 dict，通知返回 None。"""
    if not isinstance(msg, dict):
        return _err(None, -32600, "Invalid request")
    mid = msg.get("id")
    method = msg.get("method", "")
    params = msg.get("params") or {}

    if method == "initialize":
        return {"jsonrpc": "2.0", "id": mid, "result": {
            "protocolVersion": params.get("protocolVersion") or PROTOCOL_DEFAULT,
            "capabilities": {"tools": {"listChanged": False}},
            "serverInfo": SERVER_INFO}}
    if method.startswith("notifications/"):
        return None
    if method == "ping":
        return {"jsonrpc": "2.0", "id": mid, "result": {}}
    if method == "tools/list":
        return {"jsonrpc": "2.0", "id": mid, "result": {"tools": tools_payload()}}
    if method == "tools/call":
        name = params.get("name")
        args = params.get("arguments") or {}
        if not name:
            return _err(mid, -32602, "missing params.name")
        try:
            result = gw.call(name, args, identity)
            is_err = result.get("status") != "ok"
        except Exception as e:
            result = {"status": "error", "reason": "internal error: %s" % e}
            is_err = True
        return {"jsonrpc": "2.0", "id": mid, "result": {
            "content": [{"type": "text", "text": json.dumps(result, ensure_ascii=False, default=str)}],
            "isError": is_err}}
    if mid is not None:
        return _err(mid, -32601, "Method not found: %s" % method)
    return None
