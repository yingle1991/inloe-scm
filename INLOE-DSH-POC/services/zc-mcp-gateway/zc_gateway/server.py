#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""MCP stdio 服务：换行分隔 JSON-RPC 2.0（单机本地客户端/调试用）。

集中部署请用远程模式：python -m zc_gateway.cli serve（见 README「远程模式」）。
消息处理逻辑与 HTTP 模式共用 zc_gateway.rpc；身份来源为环境变量 ZC_ROLE / ZC_USER_NAME 等。
"""
import json
import sys

from .config import identity_from_env
from .engine import Gateway
from .rpc import handle_message


def _reply(obj):
    sys.stdout.write(json.dumps(obj, ensure_ascii=False, default=str) + "\n")
    sys.stdout.flush()


def main():
    identity = identity_from_env()
    gw = Gateway()
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        try:
            msg = json.loads(line)
        except Exception:
            _reply({"jsonrpc": "2.0", "id": None, "error": {"code": -32700, "message": "Parse error"}})
            continue
        resp = handle_message(msg, gw, identity)
        if resp is not None:
            _reply(resp)


if __name__ == "__main__":
    main()
