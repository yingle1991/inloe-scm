#!/usr/bin/env python3
"""INLOE 视频能力参考服务（宿主机/独立部署均可）。

暴露与 Java VideoProviders 约定一致的两个接口：
  POST /asr   {assetId, filename, downloadUrl, durationSeconds, language}
           -> {segments:[{startMs,endMs,speaker,text}], model}
  POST /ocr   {assetId, frames:[{seq,timeMs,imageUrl}]}
           -> {frames:[{seq,ocrText,caption,sceneLabel,source:"OCR"}]}
  GET  /healthz

真实引擎：
  ASR  faster-whisper（CTranslate2，CPU int8，本地模型目录）
  OCR  千帆平台 xiaoe OCR（POST {VP_XIAOE_URL}/xiaoe-ocr，multipart 字段 img），
       未配置或单帧失败时可回退 macOS Vision（tools/video-provider/ocr.swift 编译出的 ocr-vision）
  音频解码/抽帧由 API 侧的 ffmpeg 完成，这里只对视频做 16k 单声道 WAV 提取。

环境变量：
  VP_PORT=18100  VP_HOST=0.0.0.0
  VP_MODEL_DIR      faster-whisper 模型目录（含 model.bin/config.json/tokenizer.json/vocabulary.txt）
  VP_FFMPEG         ffmpeg 可执行文件（默认 ffmpeg）
  VP_XIAOE_URL      千帆 xiaoe OCR 接口前缀（与千帆知识库同址，如 http://10.0.53.71:8847/apis/ais），默认读取 VP_XIAOE_OCR_URL
  VP_OCR_BIN        ocr-vision 可执行文件（默认与本脚本同目录的 ocr-vision，仅作兜底）
  VP_TOKEN          可选；设置后要求请求头 Authorization: Bearer <token>
"""
import json
import os
import subprocess
import sys
import tempfile
import threading
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

PORT = int(os.environ.get("VP_PORT", "18100"))
HOST = os.environ.get("VP_HOST", "0.0.0.0")
MODEL_DIR = os.environ.get("VP_MODEL_DIR", "")
FFMPEG = os.environ.get("VP_FFMPEG", "ffmpeg")
OCR_BIN = os.environ.get("VP_OCR_BIN", str(Path(__file__).resolve().parent / "ocr-vision"))
XIAOE_URL = (os.environ.get("VP_XIAOE_URL") or os.environ.get("VP_XIAOE_OCR_URL") or "").strip().rstrip("/")
TOKEN = os.environ.get("VP_TOKEN", "")
INITIAL_PROMPT = os.environ.get("VP_INITIAL_PROMPT", "以下是普通话会议内容，请使用简体中文转写。")
MAX_BODY = 4 * 1024 * 1024
MAX_DOWNLOAD = 1024 * 1024 * 1024

_model = None
_model_lock = threading.Lock()
_transcribe_lock = threading.Lock()


def log(msg):
    print(f"[video-provider] {msg}", flush=True)


def get_model():
    global _model
    if _model is None:
        from faster_whisper import WhisperModel

        if not MODEL_DIR or not Path(MODEL_DIR, "model.bin").exists():
            raise RuntimeError("VP_MODEL_DIR 未指向有效的 faster-whisper 模型目录")
        log(f"loading whisper model from {MODEL_DIR}")
        _model = WhisperModel(MODEL_DIR, device="cpu", compute_type="int8")
        log("whisper model loaded")
    return _model


def download(url, dest, timeout=120):
    req = urllib.request.Request(url, headers={"User-Agent": "inloe-video-provider/1.0"})
    total = 0
    with urllib.request.urlopen(req, timeout=timeout) as resp, open(dest, "wb") as out:
        while True:
            chunk = resp.read(1 << 20)
            if not chunk:
                break
            total += len(chunk)
            if total > MAX_DOWNLOAD:
                raise RuntimeError("下载内容超过上限")
            out.write(chunk)
    return total


def run_asr(payload):
    url = payload.get("downloadUrl")
    if not url:
        raise RuntimeError("缺少 downloadUrl")
    lang = (payload.get("language") or "zh").strip().lower()
    if "-" in lang:
        lang = lang.split("-")[0]
    workdir = tempfile.mkdtemp(prefix="vp-asr-")
    try:
        video = os.path.join(workdir, "input.bin")
        wav = os.path.join(workdir, "audio.wav")
        download(url, video)
        proc = subprocess.run(
            [FFMPEG, "-y", "-hide_banner", "-loglevel", "error", "-i", video, "-vn",
             "-ac", "1", "-ar", "16000", "-f", "wav", wav],
            capture_output=True, text=True, timeout=300)
        if proc.returncode != 0 or not os.path.exists(wav) or os.path.getsize(wav) <= 44:
            raise RuntimeError("ffmpeg 提取音频失败：" + (proc.stderr or "").strip()[:200])
        model = get_model()
        with _transcribe_lock:
            kwargs = dict(language=lang, beam_size=5, vad_filter=False,
                          condition_on_previous_text=False,
                          no_repeat_ngram_size=3, repetition_penalty=1.1,
                          compression_ratio_threshold=2.0,
                          temperature=[0.0, 0.2, 0.4])
            if lang == "zh" and INITIAL_PROMPT:
                kwargs["initial_prompt"] = INITIAL_PROMPT
            segments_iter, info = model.transcribe(wav, **kwargs)
            segments = []
            for seg in segments_iter:
                text = (seg.text or "").strip()
                if not text:
                    continue
                start_ms = max(0, int(round(seg.start * 1000)))
                end_ms = max(start_ms + 200, int(round(seg.end * 1000)))
                segments.append({"startMs": start_ms, "endMs": end_ms, "speaker": None, "text": text})
        log(f"asr asset={payload.get('assetId')} segments={len(segments)} lang={getattr(info, 'language', lang)}")
        return {"segments": segments, "model": "faster-whisper", "language": lang}
    finally:
        for name in os.listdir(workdir):
            try:
                os.remove(os.path.join(workdir, name))
            except OSError:
                pass
        try:
            os.rmdir(workdir)
        except OSError:
            pass


def xiaoe_ocr(image_path, timeout=30):
    """调千帆 xiaoe OCR：multipart 字段 img → data.result[{box_text_conf:[文字,置信度], box_pos:[[x,y],...]}]。"""
    with open(image_path, "rb") as f:
        image = f.read()
    boundary = "----inloe-xiaoe-" + os.urandom(8).hex()
    head = (f"--{boundary}\r\nContent-Disposition: form-data; name=\"img\"; filename=\"frame.jpg\"\r\n"
            "Content-Type: image/jpeg\r\n\r\n").encode("utf-8")
    body = head + image + f"\r\n--{boundary}--\r\n".encode("utf-8")
    req = urllib.request.Request(XIAOE_URL + "/xiaoe-ocr", data=body, method="POST",
                                 headers={"Content-Type": f"multipart/form-data; boundary={boundary}",
                                          "Accept": "application/json", "User-Agent": "inloe-video-provider/1.0"})
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        payload = json.loads(resp.read().decode("utf-8"))
    if payload.get("isSuccess") is False:
        raise RuntimeError("xiaoe 返回失败：" + str(payload)[:200])
    items = []
    for item in ((payload.get("data") or {}).get("result") or []):
        if not isinstance(item, dict):
            continue
        try:
            text = str(item["box_text_conf"][0]).strip()
            score = float(item["box_text_conf"][1])
            pts = item["box_pos"]
            xs = [float(p[0]) for p in pts]
            ys = [float(p[1]) for p in pts]
        except (KeyError, IndexError, TypeError, ValueError):
            continue
        if text and len(xs) >= 2 and len(ys) >= 2 and score >= 0.3:
            items.append({"text": text, "score": score, "box": [min(xs), min(ys), max(xs), max(ys)]})
    # 阅读顺序：先按顶边分行（中心落在行首块高度一半内算同一行），行内自左向右
    items.sort(key=lambda it: (it["box"][1], it["box"][0]))
    rows = []
    for it in items:
        box = it["box"]
        cy = (box[1] + box[3]) / 2.0
        if rows:
            first = rows[-1][0]["box"]
            half = 0.5 * max(1.0, min(box[3] - box[1], first[3] - first[1]))
            if abs(cy - (first[1] + first[3]) / 2.0) <= half:
                rows[-1].append(it)
                continue
        rows.append([it])
    lines = []
    for row in rows:
        row.sort(key=lambda it: it["box"][0])
        lines.append(" ".join(it["text"] for it in row))
    return "\n".join(lines).strip()


def vision_ocr(paths, timeout=120):
    if not os.path.exists(OCR_BIN):
        raise RuntimeError("OCR 可执行文件不存在：" + OCR_BIN)
    proc = subprocess.run([OCR_BIN] + paths, capture_output=True, text=True, timeout=timeout)
    if proc.returncode != 0:
        raise RuntimeError("ocr-vision 执行失败：" + (proc.stderr or "").strip()[:200])
    return json.loads(proc.stdout.strip() or "[]")


def run_ocr(payload):
    frames = payload.get("frames") or []
    if not frames:
        return {"frames": []}
    if XIAOE_URL:
        engine = "xiaoe"
    elif os.path.exists(OCR_BIN):
        engine = "vision"
    else:
        raise RuntimeError("未配置 OCR 引擎：请设置 VP_XIAOE_URL 或提供 ocr-vision")
    workdir = tempfile.mkdtemp(prefix="vp-ocr-")
    try:
        paths = [None] * len(frames)

        def fetch(i, frame):
            dest = os.path.join(workdir, f"frame_{i:04d}.jpg")
            download(frame.get("imageUrl"), dest)
            paths[i] = dest

        with ThreadPoolExecutor(max_workers=4) as pool:
            futures = [pool.submit(fetch, i, f) for i, f in enumerate(frames)]
            for fut in futures:
                fut.result()

        texts = [None] * len(frames)
        sources = [None] * len(frames)
        if engine == "xiaoe":
            def recognize(i):
                try:
                    return i, xiaoe_ocr(paths[i]), "千帆 xiaoe OCR"
                except Exception as exc:  # noqa: BLE001
                    log(f"xiaoe ocr frame={i} failed: {exc}")
                    if not os.path.exists(OCR_BIN):
                        return i, None, None
                    try:
                        res = vision_ocr([paths[i]])
                        text = (res[0].get("text") or "").strip() if res and isinstance(res[0], dict) else ""
                        return i, text, "macOS Vision"
                    except Exception as exc2:  # noqa: BLE001
                        log(f"vision fallback frame={i} failed: {exc2}")
                        return i, None, None

            with ThreadPoolExecutor(max_workers=4) as pool:
                for i, text, source in pool.map(recognize, range(len(frames))):
                    texts[i] = text
                    sources[i] = source
            if all(t is None for t in texts):
                raise RuntimeError("xiaoe OCR 全部关键帧失败")
        else:
            results = vision_ocr(paths)
            for i in range(len(frames)):
                if i < len(results) and isinstance(results[i], dict):
                    texts[i] = (results[i].get("text") or "").strip()
                sources[i] = "macOS Vision"

        out = []
        for i, frame in enumerate(frames):
            text = (texts[i] or "").strip()
            out.append({
                "seq": int(frame.get("seq", i)),
                "ocrText": text or None,
                "caption": None,
                "sceneLabel": "幻灯片/文档" if text else "视频画面",
                "source": sources[i] or ("千帆 xiaoe OCR" if engine == "xiaoe" else "macOS Vision"),
            })
        log(f"ocr engine={engine} asset={payload.get('assetId')} frames={len(out)} "
            f"textFrames={sum(1 for f in out if f['ocrText'])}")
        return {"frames": out}
    finally:
        for name in os.listdir(workdir):
            try:
                os.remove(os.path.join(workdir, name))
            except OSError:
                pass
        try:
            os.rmdir(workdir)
        except OSError:
            pass


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        log(fmt % args)

    def send_json(self, status, body):
        data = json.dumps(body, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Connection", "close")
        self.end_headers()
        self.wfile.write(data)
        self.close_connection = True

    def authorized(self):
        if not TOKEN:
            return True
        return self.headers.get("Authorization") == "Bearer " + TOKEN

    def do_GET(self):
        if self.path.split("?")[0] == "/healthz":
            self.send_json(200, {
                "ok": True,
                "asrModelDir": bool(MODEL_DIR and Path(MODEL_DIR, "model.bin").exists()),
                "xiaoeUrl": XIAOE_URL or None,
                "ocrBin": os.path.exists(OCR_BIN),
            })
            return
        self.send_json(404, {"error": "not found"})

    def do_POST(self):
        if not self.authorized():
            self.send_json(401, {"error": "unauthorized"})
            return
        route = self.path.split("?")[0]
        if route not in ("/asr", "/ocr"):
            self.send_json(404, {"error": "not found"})
            return
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if length <= 0 or length > MAX_BODY:
                self.send_json(400, {"error": "invalid body length"})
                return
            payload = json.loads(self.rfile.read(length).decode("utf-8"))
            result = run_asr(payload) if route == "/asr" else run_ocr(payload)
            self.send_json(200, result)
        except Exception as exc:  # noqa: BLE001
            log(f"{route} failed: {exc}")
            self.send_json(500, {"error": str(exc)[:300]})


if __name__ == "__main__":
    if "--check" in sys.argv:
        from faster_whisper import WhisperModel  # noqa: F401
        print("ok")
        sys.exit(0)
    server = ThreadingHTTPServer((HOST, PORT), Handler)
    log(f"listening on {HOST}:{PORT} model={MODEL_DIR or '(unset)'} ocr={OCR_BIN}")
    server.serve_forever()
