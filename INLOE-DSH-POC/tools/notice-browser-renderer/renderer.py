#!/usr/bin/env python3
"""通知公示网站爬虫的浏览器渲染兜底服务（最后手段）。

用法（宿主机，需 python3 + playwright + Chromium）：
  RENDER_PORT=19090 /tmp/pwvenv/bin/python tools/notice-browser-renderer/renderer.py

接口：
  GET  /ping   -> {"ok": true}
  POST /render -> {"url": "...", "waitMs": 6000, "timeoutMs": 25000}
                 返回 {"status": 200, "finalUrl": "...", "html": "...", "challengePassed": true}
后端通过 inloe.notice-site.browser-renderer-url 指向 http://host.docker.internal:19090 。
"""
import glob
import ipaddress
import json
import os
import queue
import re
import sys
import threading
import time
import urllib.parse
from concurrent.futures import Future
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

DEFAULT_UA = (
    "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
)
RENDER_TOKEN = os.environ.get("RENDER_TOKEN", "").strip()
RENDER_WORKERS = max(1, min(int(os.environ.get("RENDER_WORKERS", "4") or 4), 8))
RENDER_PROXY = os.environ.get("RENDER_PROXY", "").strip()
JOBS = queue.Queue()


def parse_proxy(raw):
    if not raw:
        return None
    parsed = urllib.parse.urlparse(raw if "://" in raw else f"http://{raw}")
    if not parsed.hostname:
        return None
    server = f"{parsed.scheme or 'http'}://{parsed.hostname}"
    if parsed.port:
        server += f":{parsed.port}"
    config = {"server": server}
    if parsed.username:
        config["username"] = urllib.parse.unquote(parsed.username)
    if parsed.password:
        config["password"] = urllib.parse.unquote(parsed.password)
    return config


RENDER_PROXY_CONFIG = parse_proxy(RENDER_PROXY)


def error_message(exc):
    text = str(exc).strip()
    if not text:
        return type(exc).__name__
    return f"{type(exc).__name__}: {text.splitlines()[0][:200]}"


def find_chrome():
    custom = os.environ.get("CHROME_PATH", "").strip()
    if custom and os.path.exists(custom):
        return custom
    patterns = [
        os.path.expanduser("~/Library/Caches/ms-playwright/chromium-*/chrome-mac-arm64/Google Chrome for Testing.app/Contents/MacOS/Google Chrome for Testing"),
        os.path.expanduser("~/Library/Caches/ms-playwright/chromium-*/chrome-mac-x64/Google Chrome for Testing.app/Contents/MacOS/Google Chrome for Testing"),
        os.path.expanduser("~/Library/Caches/ms-playwright/chromium-*/chrome-linux/chrome"),
        os.path.expanduser("~/.cache/ms-playwright/chromium-*/chrome-linux/chrome"),
    ]
    for pattern in patterns:
        matches = sorted(glob.glob(pattern))
        if matches:
            return matches[-1]
    return None


def validate_url(url):
    if not isinstance(url, str) or not url.strip():
        raise ValueError("url 不能为空")
    parsed = urllib.parse.urlparse(url.strip())
    if parsed.scheme not in ("http", "https") or not parsed.hostname:
        raise ValueError("只支持 http/https 地址")
    host = parsed.hostname.lower()
    if host in ("localhost", "host.docker.internal") or host.endswith(".local"):
        raise ValueError("不允许渲染本机地址")
    try:
        ip = ipaddress.ip_address(host)
        if ip.is_private or ip.is_loopback or ip.is_link_local or ip.is_reserved:
            raise ValueError("不允许渲染内网地址")
    except ValueError as e:
        if "不允许" in str(e):
            raise
    return url.strip()


DATE_RE = re.compile(r"20\d{2}[-/.年]\d{1,2}[-/.月]\d{1,2}")
SCRIPT_STYLE_RE = re.compile(r"<script\b[^>]*>.*?</script>|<style\b[^>]*>.*?</style>", re.I | re.S)
ARTICLE_HREF_RE = re.compile(r'<a\b[^>]*href="([^"]*(?:20\d{6}|\b\d{5,}\b)[^"]*)"[^>]*>', re.I)


def raw_list_score(html):
    if not isinstance(html, str) or not html:
        return 0
    stripped = SCRIPT_STYLE_RE.sub(" ", html)
    score = 0
    for m in ARTICLE_HREF_RE.finditer(stripped):
        if DATE_RE.search(stripped[m.start():m.start() + 500]):
            score += 1
    return score
INFO_JS = (
    "() => {"
    "  const text = document.body ? (document.body.innerText || '') : '';"
    "  const dates = (text.match(/20\\d{2}[-/年]\\d{1,2}[-/月]\\d{1,2}/g) || []).length;"
    "  let news = 0;"
    "  document.querySelectorAll('a[href]').forEach(a => {"
    "    const href = a.getAttribute('href') || '';"
    "    if (!/20\\d{6}|\\b\\d{5,}\\b/.test(href)) return;"
    "    const box = a.closest('li,tr,dd,article') || a;"
    "    const txt = box.innerText || '';"
    "    if (txt.length > 4000) return;"
    "    if (/20\\d{2}[-/.年]\\d{1,2}[-/.月]\\d{1,2}/.test(txt)) news++;"
    "  });"
    "  return {anchors: document.querySelectorAll('a').length, text: text.length, "
    "          dates: dates, news: news, title: document.title || ''};"
    "}"
)
RAW_FETCH_JS = """
async (u) => {
  try {
    const ctrl = new AbortController();
    const timer = setTimeout(() => ctrl.abort(), 8000);
    const r = await fetch(u, {cache: 'no-store', credentials: 'same-origin', signal: ctrl.signal});
    clearTimeout(timer);
    if (!r.ok) return null;
    return await r.text();
  } catch (e) {
    return null;
  }
}
"""


def render_attempt(browser, url, wait_ms, timeout_ms, block_foreign_scripts, page_host, started):
    context_args = {
        "ignore_https_errors": True,
        "locale": "zh-CN",
        "timezone_id": "Asia/Shanghai",
        "viewport": {"width": 1366, "height": 900},
        "user_agent": DEFAULT_UA,
        "extra_http_headers": {"Accept-Language": "zh-CN,zh;q=0.9,en;q=0.6"},
    }
    if RENDER_PROXY_CONFIG:
        context_args["proxy"] = RENDER_PROXY_CONFIG
    context = browser.new_context(**context_args)
    page = context.new_page()
    doc_state = {"status": None, "url": url, "firstStatus": None}

    def on_response(resp):
        try:
            if resp.request.resource_type == "document" and resp.frame == page.main_frame:
                doc_state["status"] = resp.status
                doc_state["url"] = resp.url
                if doc_state["firstStatus"] is None:
                    doc_state["firstStatus"] = resp.status
        except Exception:
            pass

    page.on("response", on_response)
    if block_foreign_scripts:
        def handler(route):
            req = route.request
            try:
                if req.resource_type == "script":
                    host = (urllib.parse.urlparse(req.url).hostname or "").lower()
                    if host and host != page_host and not host.endswith("." + page_host):
                        route.abort()
                        return
                route.continue_()
            except Exception:
                pass
        page.route("**/*", handler)

    nav_error = None
    try:
        resp = page.goto(url, wait_until="commit", timeout=min(timeout_ms, 10000))
        if resp is not None:
            doc_state["status"] = resp.status
            doc_state["url"] = resp.url
            if doc_state["firstStatus"] is None:
                doc_state["firstStatus"] = resp.status
    except Exception as e:
        nav_error = error_message(e)

    loop_started = time.time()
    wait_seconds = max(3.5, min(wait_ms, timeout_ms) / 1000.0)
    deadline = loop_started + wait_seconds
    info = {"anchors": 0, "text": 0, "dates": 0, "news": 0, "title": ""}
    last_sig = None
    stable_since = None
    while time.time() < deadline:
        page.wait_for_timeout(350)
        try:
            info = page.evaluate(INFO_JS)
            evaluated = True
        except Exception:
            evaluated = False
            continue
        status = doc_state["status"] or 0
        elapsed = time.time() - loop_started
        sig = (info["anchors"], info["text"], info["dates"], info["news"])
        if sig != last_sig:
            last_sig = sig
            stable_since = time.time()
        stable_ms = (time.time() - (stable_since or time.time())) * 1000.0
        if status and status < 400:
            loaded = info["text"] > 200 and info["anchors"] > 3
            has_list = info["news"] >= 4 and info["dates"] >= 2
            if loaded and has_list and elapsed >= 2.5 and stable_ms >= 800:
                break
            if evaluated and elapsed >= 3.0 and info["text"] < 50 and info["anchors"] < 2:
                break

    html = ""
    try:
        html = page.content()
    except Exception:
        pass
    status = doc_state["status"] or 0
    return {
        "context": context,
        "page": page,
        "status": status,
        "firstStatus": doc_state["firstStatus"] or status,
        "finalUrl": page.url or url,
        "html": html,
        "info": info,
        "navError": nav_error,
    }


def result_payload(attempt, url, started):
    status = attempt["status"]
    return {
        "status": status,
        "firstStatus": attempt["firstStatus"] or status,
        "finalUrl": attempt["finalUrl"] or url,
        "html": attempt["html"],
        "challengePassed": (attempt["firstStatus"] or status) >= 400,
        "elapsedMs": int((time.time() - started) * 1000),
    }


def render_one(browser, url, wait_ms, timeout_ms):
    started = time.time()
    page_host = (urllib.parse.urlparse(url).hostname or "").lower()
    attempts = []
    try:
        first = render_attempt(browser, url, wait_ms, timeout_ms, False, page_host, started)
        attempts.append(first)
        print(
            f"[renderer] attempt url={url} blocked=False status={first['status']} "
            f"news={first['info']['news']} bytes={len(first['html'])} "
            f"elapsedMs={int((time.time() - started) * 1000)}",
            flush=True,
        )
        if first["status"] and first["status"] < 400 and first["info"]["news"] >= 4:
            return result_payload(first, url, started)

        def try_raw(attempt):
            if not attempt["html"]:
                return None
            fetch_url = attempt["page"].url
            if not str(fetch_url).startswith(("http://", "https://")):
                fetch_url = url
            try:
                raw = attempt["page"].evaluate(RAW_FETCH_JS, fetch_url)
            except Exception:
                return None
            if isinstance(raw, str) and raw_list_score(raw) >= 5 and \
                    raw_list_score(raw) > raw_list_score(attempt["html"]) and \
                    len(raw) > len(attempt["html"]):
                return raw
            return None

        raw = try_raw(first)
        if raw is not None:
            return {
                "status": 200,
                "firstStatus": 200,
                "finalUrl": url,
                "html": raw,
                "challengePassed": False,
                "elapsedMs": int((time.time() - started) * 1000),
            }

        second = render_attempt(browser, url, wait_ms, timeout_ms, True, page_host, started)
        attempts.append(second)
        print(
            f"[renderer] attempt url={url} blocked=True status={second['status']} "
            f"news={second['info']['news']} bytes={len(second['html'])} "
            f"elapsedMs={int((time.time() - started) * 1000)}",
            flush=True,
        )
        if second["status"] and second["status"] < 400 and second["info"]["news"] >= 4:
            return result_payload(second, url, started)

        raw = try_raw(second)
        if raw is not None:
            return {
                "status": 200,
                "firstStatus": 200,
                "finalUrl": url,
                "html": raw,
                "challengePassed": False,
                "elapsedMs": int((time.time() - started) * 1000),
            }

        ok = [a for a in attempts if a["status"] and a["status"] < 400 and a["html"]]
        if ok:
            best = max(ok, key=lambda a: (a["info"]["news"], len(a["html"])))
            return result_payload(best, url, started)
        errors = [a["navError"] for a in attempts if a["navError"]]
        raise RuntimeError("页面打开失败: " + (errors[0] if errors else "未知错误"))
    finally:
        for attempt in attempts:
            try:
                attempt["context"].close()
            except Exception:
                pass


def worker_loop(index):
    from playwright.sync_api import sync_playwright

    chrome = find_chrome()
    print(f"[renderer] worker={index} chromium={chrome or 'playwright-default'}", flush=True)
    with sync_playwright() as p:
        launch_args = {
            "headless": True,
            "args": [
                "--no-sandbox",
                "--disable-dev-shm-usage",
                "--ignore-certificate-errors",
                "--disable-blink-features=AutomationControlled",
            ],
        }
        if chrome:
            launch_args["executable_path"] = chrome
        browser = p.chromium.launch(**launch_args)
        while True:
            url, wait_ms, timeout_ms, future = JOBS.get()
            try:
                if future.cancelled():
                    continue
                result = render_one(browser, url, wait_ms, timeout_ms)
                if not future.cancelled():
                    future.set_result(result)
            except Exception as e:
                if not future.cancelled():
                    future.set_exception(e)
            finally:
                JOBS.task_done()


class Handler(BaseHTTPRequestHandler):
    server_version = "NoticeBrowserRenderer/1.0"

    def _json(self, code, payload):
        raw = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def do_GET(self):
        if self.path.startswith("/ping"):
            self._json(200, {"ok": True})
            return
        self._json(404, {"error": "not found"})

    def do_POST(self):
        if not self.path.startswith("/render"):
            self._json(404, {"error": "not found"})
            return
        if RENDER_TOKEN and self.headers.get("X-Render-Token", "") != RENDER_TOKEN:
            self._json(403, {"error": "invalid render token"})
            return
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if length <= 0 or length > 65536:
                raise ValueError("请求体大小非法")
            body = json.loads(self.rfile.read(length).decode("utf-8"))
            url = validate_url(body.get("url"))
            wait_ms = max(1000, min(int(body.get("waitMs", 6000) or 6000), 15000))
            timeout_ms = max(5000, min(int(body.get("timeoutMs", 25000) or 25000), 60000))
        except Exception as e:
            self._json(400, {"error": str(e)})
            return
        started = time.time()
        future = Future()
        JOBS.put((url, wait_ms, timeout_ms, future))
        try:
            result = future.result(timeout=(timeout_ms + 20000) / 1000.0)
            print(
                f"[renderer] {url} -> status={result.get('status')} "
                f"challengePassed={result.get('challengePassed')} bytes={len(result.get('html') or '')} "
                f"elapsedMs={int((time.time() - started) * 1000)}",
                flush=True,
            )
            self._json(200, result)
        except Exception as e:
            future.cancel()
            message = error_message(e)
            print(f"[renderer] {url} -> ERROR {message}", flush=True)
            self._json(200, {"error": message})


class DualStackServer(ThreadingHTTPServer):
    allow_reuse_address = True
    daemon_threads = True
    address_family = __import__("socket").AF_INET6

    def server_bind(self):
        try:
            self.socket.setsockopt(__import__("socket").IPPROTO_IPV6, __import__("socket").IPV6_V6ONLY, 0)
        except Exception:
            pass
        super().server_bind()


def main():
    port = int(os.environ.get("RENDER_PORT", "19090"))
    for i in range(RENDER_WORKERS):
        worker = threading.Thread(target=worker_loop, args=(i + 1,), name=f"render-worker-{i + 1}", daemon=True)
        worker.start()
    server = DualStackServer(("::", port), Handler)
    print(
        f"[renderer] listening on :{port} token={'on' if RENDER_TOKEN else 'off'} "
        f"proxy={'on' if RENDER_PROXY_CONFIG else 'off'} workers={RENDER_WORKERS}",
        flush=True,
    )
    server.serve_forever()


if __name__ == "__main__":
    main()
