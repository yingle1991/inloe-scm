# W2-D2 对象存储适配 PoC（预签名直传骨架）

- 日期：2026-12-05
- 范围：S3 兼容对象存储的最小客户端与服务层骨架，验证「鉴权签发预签名 → 直传 → HEAD/SHA-256 校验 → 元数据落库 → 建任务桥接」闭环
- 存储：本地 MinIO（`minio/minio:latest`，路径风格寻址）；生产/ staging 厂商待平台确认

## 1. 设计

| 组件 | 说明 |
| --- | --- |
| `ObjectStorageClient` | `presignPut / presignGet / head / open / delete / ensureBucket` |
| `S3ObjectStorageClient` | S3 兼容实现；`SigV4Signer` 为自研零依赖 SigV4（预签名 + 头签名），不依赖官方 SDK |
| `ObjectStorageService` | 租户/项目范围校验、上传后校验（大小、Content-Type、SHA-256）、限界读取；不通过即删除对象 |
| `ObjectKeys` | 对象键规范与穿越防护 |
| `FileController` / `FileUploadService` | `/api/files` 业务入口：鉴权、项目边界、文件类型白名单、预签名签发与完成校验 |
| `DocumentStore` / `JdbcDocumentStore` | `bid_document` 元数据：预签名登记 PARSING，校验后 READY/FAILED，建任务回填 task_id 与网关 fileId |
| `DocumentBridge` | 建任务时把 READY 文件下载、Tika 转文本、交网关 `/internal/files`，替换 fileIds 并回写关联 |
| `ObjectStorageConfig` | `inloe.object-storage.enabled=true` 才装配，默认关闭，不影响既有链路 |

为什么不用 AWS SDK：本机 Maven 仓无 `software.amazon.awssdk:s3`，离线构建会被新依赖卡住；PoC 只需四个动作，自研 SigV4 可由 MinIO 实测验收。接业务前如需分片上传、STS 临时凭据，换官方 SDK 实现同一接口即可。

## 2. 对象键与校验

- 任务内文件：`{tenantId}/{projectId}/{taskId}/{fileId}`
- 未建任务：`{tenantId}/{projectId}/_incoming/{fileId}`
- 拒绝：跨租户/项目前缀、`..`、`//`、`\`、前导 `/`（`SCOPE_DENIED` / `OBJECT_KEY_INVALID`）
- 校验失败码：`OBJECT_SIZE_MISMATCH`、`OBJECT_CONTENT_TYPE_MISMATCH`、`OBJECT_HASH_MISMATCH`，失败即删除对象
- 预签名有效期默认 600s（`INLOE_OBJECT_STORAGE_PRESIGN_TTL_SECONDS`），单对象上限默认 100MB

## 3. 配置（密钥只走环境变量）

| 环境变量 | 默认 | 说明 |
| --- | --- | --- |
| `INLOE_OBJECT_STORAGE_ENABLED` | `false` | 装配开关 |
| `INLOE_OBJECT_STORAGE_ENDPOINT` | `http://127.0.0.1:9000` | S3 端点（服务端 HEAD/GET/删除与建桶走这里） |
| `INLOE_OBJECT_STORAGE_PUBLIC_ENDPOINT` | 空（回退 endpoint） | 浏览器直传地址；容器内 endpoint 是服务名时必须设置 |
| `INLOE_OBJECT_STORAGE_REGION` | `us-east-1` | 区域 |
| `INLOE_OBJECT_STORAGE_BUCKET` | `inloe-staging` | 桶名 |
| `INLOE_OBJECT_STORAGE_ACCESS_KEY` / `_SECRET_KEY` | 空 | 必填；不得写入仓库 |
| `INLOE_OBJECT_STORAGE_PATH_STYLE` | `true` | 路径风格（MinIO） |
| `INLOE_OBJECT_STORAGE_PRESIGN_TTL_SECONDS` | `600` | 预签名有效期 |
| `INLOE_OBJECT_STORAGE_MAX_BYTES` | `104857600` | 单对象上限 |

首次预签名会懒创建桶（已存在视为成功），本地 compose 无需手工建桶；staging 由 D1 预先创建并配置策略。

## 4. 起 MinIO（Docker）

```bash
export MINIO_ROOT_USER="$(openssl rand -hex 8)"
export MINIO_ROOT_PASSWORD="$(openssl rand -base64 24 | tr -d '/+=' | cut -c1-24)"
docker compose -f deploy/docker-compose.object-storage.yml up -d
curl -fsS http://127.0.0.1:9100/minio/health/live
```

国内网络拉不到 `docker.io` 时，可先用可达镜像站拉取再打本地标签（本次实测华为云 DDN 可用）：

```bash
docker pull swr.cn-north-4.myhuaweicloud.com/ddn-k8s/docker.io/minio/minio:latest
docker tag  swr.cn-north-4.myhuaweicloud.com/ddn-k8s/docker.io/minio/minio:latest minio/minio:latest
```

本地桶（PoC，非 staging 正式桶）：`inloe-staging`，端点 `http://127.0.0.1:9100`，区域 `us-east-1`，责任人为当前开发者；清理方式 `docker rm -f` + 删除数据卷。

桶策略（2026-12-06，dev 与 Docker 测试栈一致）：

| 项 | 配置 | 验证 |
| --- | --- | --- |
| 访问 | 私有，仅预签名 URL | `mc anonymous get` 返回 `private` |
| 版本控制 | 开启 | `mc version info` |
| 当前版本过期 | 90 天 | `mc ilm rule ls` Expiration 90d |
| 非当前版本过期 | 30 天，并清理过期删除标记 | NoncurrentVersionExpiration 30d |
| 预签名直传 | 端到端 PUT/complete | Docker 测试栈 11B 文件 READY，SHA-256 一致 |

staging 集群的 MinIO 实例、持久卷、服务端加密（SSE-KMS 或卷级加密）、备份与容量规划仍待部署落地。

## 5. 冒烟与测试

```bash
cd api
# 4 个用例：直传→HEAD→下载→校验；hash 不符删除；类型不符删除；过期 URL 403
INLOE_OBJECT_STORAGE_ENDPOINT=http://127.0.0.1:9100 \
INLOE_OBJECT_STORAGE_ACCESS_KEY=... INLOE_OBJECT_STORAGE_SECRET_KEY=... \
INLOE_OBJECT_STORAGE_BUCKET=inloe-staging-smoke \
./scripts/object-storage-smoke.sh

# 或一条命令起临时 MinIO（随机凭据），跑完自动清理
./scripts/object-storage-smoke.sh --compose

# 20MB 直传
INLOE_TEST_MINIO_BYTES=20971520 ./scripts/object-storage-smoke.sh
```

实测（2026-12-05，本地 MinIO）：

- `ObjectStorageSigV4Test` 4/4：预签名结构/失效时间、键编码、跨租户与穿越拒绝、越权访问不触达存储
- `ObjectStorageMinioSmokeTest` 4/4：2MB 与 20MB 预签名 PUT/GET、HEAD 一致、SHA-256 校验通过；hash/类型不符删除对象；过期 URL 返回 403
- `FileUploadServiceTest` 5/5：预签名键与 PARSING 登记、角色/项目拒绝、完成校验置 READY、hash 不符删除并置 FAILED、他人文件与缺失对象拒绝
- Java 全量 `mvn -o test`：21 项（17 通过 / 4 项 MinIO 用例默认跳过）；门控后 21/21
- DB：`db/migrations/20261205_object_storage.sql` 连续执行 2 次均 0 错误；`db/schema.sql` 连续执行 2 次同样幂等
- OpenAPI 契约测试 5/5：新增 `/api/files/presign`、`/api/files/{fileId}/complete`、`/api/files/{fileId}` 与 schema 校验通过

实测（2026-12-06，MinIO 定案 + 容器化地址）：

- `object-storage-smoke.sh` 对 dev MinIO（9100）重跑通过（2MB）；
- `ObjectStorageSigV4Test` 新增 public-endpoint 用例：预签名 URL 使用外部地址，未配置时回退 endpoint；
- Docker 测试栈经 nginx 8082 登录 → presign（URL 主机 `127.0.0.1:9102`）→ PUT 200 → complete `READY`（11B，SHA-256 一致），MinIO 版本化对象可见，冒烟对象与 DB 记录已清理；
- 容器内服务端读取（HEAD/GET/删除）仍走 `http://minio:9000`，避免依赖宿主机地址。

## 6. 业务入口与元数据

### 6.1 接口

| 接口 | 方法 | 说明 |
| --- | --- | --- |
| `/api/files/presign` | POST | 提交人/管理员；校验项目边界、文件类型与大小，登记 `bid_document`（PARSING）并返回 PUT URL |
| `/api/files/{fileId}/complete` | POST | 上传人/管理员；HEAD + 流式 SHA-256 校验，通过置 READY，失败删除对象并置 FAILED |
| `/api/files/{fileId}` | GET | 上传人/管理员；查询元数据，不返回存储凭据 |

请求示例：

```bash
# 1) 预签名（需登录会话 + CSRF 令牌）
curl -sS -b cookie.txt -H 'X-CSRF-TOKEN: <token>' -H 'Content-Type: application/json' \
  -X POST http://127.0.0.1:8080/api/files/presign \
  -d '{"projectId":"project_001","filename":"招标文件.pdf","contentType":"application/pdf","sizeBytes":12345,"sha256":"<64位hex>"}'

# 2) 直传（不经过 Java，不接触存储凭据）
curl -sS -X PUT -H 'Content-Type: application/pdf' --data-binary @招标文件.pdf '<uploadUrl>'

# 3) 完成校验
curl -sS -b cookie.txt -H 'X-CSRF-TOKEN: <token>' \
  -X POST http://127.0.0.1:8080/api/files/<fileId>/complete
```

### 6.2 建任务桥接

`POST /api/tasks` 的 `input.fileIds` 可直接引用已 READY 的 `fileId`：`DocumentBridge` 下载对象、Tika 转文本、交网关 `/internal/files`，用返回的网关文件标识替换后建任务，并回写 `bid_document.task_id / runtime_file_id`。网关仍只接收文本与受控文件目录，对象存储留在业务侧。

### 6.3 元数据

`bid_document` 新增 `created_by / size_bytes / content_type / etag / uploaded_at / task_id / runtime_file_id / failure_reason` 与两个索引；全新库由 `db/schema.sql` 建出，存量库执行 `db/migrations/20261205_object_storage.sql`，均可重复执行。

## 7. 未做与下一步

- 分片上传、STS 临时凭据、服务端加密头未做；staging 桶策略/生命周期待 D1 平台侧确认
- 病毒扫描、OCR 未接；`_incoming` 对象在建任务后未迁移到 `{taskId}` 前缀（POC 保留原键，生产按生命周期策略归档）
- 直传大小上限仍受 Spring multipart 配置与网关侧限制约束，接入时统一口径
