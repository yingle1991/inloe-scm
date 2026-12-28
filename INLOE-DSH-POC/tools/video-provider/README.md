# 视频能力参考服务（tools/video-provider）

把 API 线管需要的真实 ASR / OCR 能力封装成与 Java `VideoProviders` 约定一致的 HTTP 服务：

| 接口 | 说明 |
| --- | --- |
| `GET /healthz` | 返回 `{ok, asrModelDir, xiaoeUrl, ocrBin}`，用于部署后自检 |
| `POST /asr` | 请求 `{assetId, filename, downloadUrl, durationSeconds, language}`；下载视频后用 ffmpeg 抽 16k 单声道 WAV，再调用 faster-whisper 转写；响应 `{segments:[{startMs,endMs,speaker,text}], model, language}` |
| `POST /ocr` | 请求 `{assetId, frames:[{seq,timeMs,imageUrl}]}`；优先调用千帆平台 xiaoe OCR，单帧失败且存在 `ocr-vision` 时回退 macOS Vision；响应 `{frames:[{seq,ocrText,caption,sceneLabel,source}]}` |

## 真实引擎

- **ASR**：faster-whisper（CTranslate2，CPU int8），模型目录需包含 `model.bin/config.json/tokenizer.json/vocabulary.txt`；中文默认使用 `initial_prompt="以下是普通话会议内容，请使用简体中文转写。"`，并关闭 `condition_on_previous_text`、启用重复惩罚与压缩比阈值，避免长音频复读；模型权重约 480MB，不入库，从 ModelScope 的 `faster-whisper-small` 目录下载后随镜像打入 `/app/model` 或挂载到 `VP_MODEL_DIR`。
- **OCR**：千帆平台 xiaoe OCR 接口 `POST {VP_XIAOE_URL}/xiaoe-ocr`，`multipart/form-data` 字段名 `img`（JPEG），响应 `data.result[].box_text_conf=[文字, 置信度]`、`box_pos=[[x,y],...]`；服务按框坐标分行并自左向右排序拼接。当前内网联调地址与千帆知识库同址，为 `http://10.0.53.71:8847/apis/ais`（`VP_XIAOE_URL` 配到 `/apis/ais` 为止；8847 根路径下的 `/xiaoe-ocr` 会 404）。
- **OCR 兜底**：`ocr.swift` 通过 macOS Vision 识别图片文字，用 `swiftc -O ocr.swift -o ocr-vision` 编译后由 `VP_OCR_BIN` 指定；仅当 `VP_XIAOE_URL` 未配置或 xiaoe 单帧失败时使用。

## 启动

```bash
# 依赖：Python 3.9+，faster-whisper，ffmpeg（VP_FFMPEG 指向可执行文件）
VP_PORT=18100 VP_HOST=0.0.0.0 \
VP_MODEL_DIR=/path/to/faster-whisper-small \
VP_FFMPEG=ffmpeg \
VP_OCR_BIN=/path/to/ocr-vision \
VP_XIAOE_URL=http://10.0.53.71:8847/apis/ais \
python tools/video-provider/server.py
```

可选环境变量：

| 变量 | 默认 | 说明 |
| --- | --- | --- |
| `VP_PORT` / `VP_HOST` | `18100` / `0.0.0.0` | 监听地址 |
| `VP_MODEL_DIR` | 空 | faster-whisper 本地模型目录 |
| `VP_FFMPEG` | `ffmpeg` | ffmpeg 可执行文件，仅用于从视频提取 WAV |
| `VP_XIAOE_URL`（或 `VP_XIAOE_OCR_URL`） | 空 | 千帆 xiaoe OCR 接口前缀，配置后优先使用 xiaoe |
| `VP_OCR_BIN` | 同目录 `ocr-vision` | macOS Vision OCR 兜底可执行文件 |
| `VP_TOKEN` | 空 | 设置后要求请求头 `Authorization: Bearer <token>`，API 侧用 `INLOE_VIDEO_PROVIDER_TOKEN` 传递 |
| `VP_INITIAL_PROMPT` | 普通话会议简体提示词 | 中文 ASR 的 `initial_prompt` |

## 容器化部署（K8s）

- 镜像构建（arm64，构建上下文需包含 `server.py` 与模型目录 `model/`）：

```bash
mkdir -p /tmp/vp-build-ctx/model
cp tools/video-provider/server.py /tmp/vp-build-ctx/
cp -R /path/to/faster-whisper-small/. /tmp/vp-build-ctx/model/
docker build --platform linux/arm64 -f tools/video-provider/Dockerfile -t inloe-video-provider:k8s-1 /tmp/vp-build-ctx
```

- 部署清单：`deploy/k8s/video-provider.yaml`（Deployment + Service，Service 名 `video-provider`，端口 `18100`；已加入 `deploy/k8s/kustomization.yaml`）。
- 9.8 集群使用 containerd，需将镜像导入节点（`docker save` 后经临时 Pod + `ctr -n k8s.io images import`），或在 Deployment 中指定 `imagePullPolicy: IfNotPresent`。
- `inloe-api-config` 中对应配置改为集群内服务地址：
  - `INLOE_VIDEO_ASR_URL=http://video-provider:18100/asr`
  - `INLOE_VIDEO_OCR_URL=http://video-provider:18100/ocr`
- Linux 容器内不提供 macOS Vision 兜底二进制，OCR 使用 `VP_XIAOE_URL` 指向的千帆 xiaoe 服务。

## 与 API 的对接

- 测试栈 `deploy/docker-compose.test.yml` 与 K8s `inloe-api-config` 配置：
  - 宿主机方式：`INLOE_VIDEO_ASR_URL=http://host.docker.internal:18100/asr` / `INLOE_VIDEO_OCR_URL=http://host.docker.internal:18100/ocr`
  - 集群内方式：`INLOE_VIDEO_ASR_URL=http://video-provider:18100/asr` / `INLOE_VIDEO_OCR_URL=http://video-provider:18100/ocr`
  - `INLOE_VIDEO_KEYFRAME_INTERVAL_SECONDS=8`（样例视频约 48 秒，可覆盖 5 张幻灯片）
- K8s Pod 内已实测可解析并访问 `host.docker.internal:18100`；生产环境请把本服务部署为独立容器/Deployment，并把上述两个 URL 改为服务地址。
- 管理端关键帧页签的来源标签来自 `/ocr` 返回的 `source`（如 `千帆 xiaoe OCR`）；未配置 ASR/OCR 时 API 侧会按 `INLOE_VIDEO_PROVIDER_MODE=auto` 降级并写入作业消息，不会静默冒充真实解析。

## 联调自检

```bash
curl -s http://127.0.0.1:18100/healthz
curl -s -X POST http://127.0.0.1:18100/ocr \
  -H 'Content-Type: application/json' \
  -d '{"assetId":"demo","frames":[{"seq":0,"timeMs":0,"imageUrl":"http://127.0.0.1:19000/..."}]}'
```
