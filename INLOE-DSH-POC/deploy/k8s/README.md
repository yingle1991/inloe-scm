# K8s 部署清单（POC / staging 单机集群）

面向 2 副本网关 + 2 副本 API/Web 的单集群部署。数据库、Redis、MinIO 为单实例，仅用于 POC/staging；
生产化需替换为托管中间件并补齐备份、监控与网络策略。

## 清单总览

| 文件 | 内容 | 备注 |
| --- | --- | --- |
| `gateway.yaml` | 网关 ConfigMap/PVC/Deployment（2 副本）/Service/PDB | 镜像必须用 `Dockerfile.gateway-dsh` 构建（`INLOE_RUNTIME=dsh`）；`data` PVC 需 ReadWriteMany |
| `api.yaml` | API ConfigMap/Deployment（2 副本）/Service/PDB | Spring `/actuator/health` 探针 |
| `zc-mcp-gateway.yaml` | 招采数仓只读 MCP 网关 ConfigMap/PVC/Deployment（1 副本）/Service | 5 个核心工具 + 运维控制台（8711）；运行态 Seed 来自 Secret，详见第十节 |
| `web.yaml` | Web ConfigMap（nginx）/Deployment（2 副本）/Service | 静态资源在镜像内；SSE 路径已关缓冲 |
| `mysql.yaml` | MySQL 8.0 StatefulSet/Service | 空库时执行 `inloe-db-init` ConfigMap |
| `redis.yaml` | Redis 7 StatefulSet/Service | 仅集群内访问 |
| `minio.yaml` | MinIO Deployment/PVC/Service | 桶策略需在启动后单独创建（见下） |
| `ingress.yaml` | Ingress → `web:80` | 域名/TLS 为占位 |
| `hpa.yaml` | API HPA（2–4 副本） | 网关不纳入 HPA，见文件头注释 |
| `secrets.example.yaml` | 三组 Secret 结构示意 | 仅占位值，**不要 apply**，按下面命令就地创建 |
| `kustomization.yaml` | 主清单入口 | `kubectl apply -k deploy/k8s` |
| `poc/` 位于 `deploy/poc/` | POC 独立命名空间叠加层 | 切到 `inloe-poc`，改写 DB/Redis 地址与桶名；叠加层不能放在 `deploy/k8s` 内部（kustomize 循环限制） |

## 一、前置

1. 目标集群存在命名空间 `inloe`（或改用 `poc/` 叠加层自动创建 `inloe-poc`）。
2. 集群有默认 StorageClass；网关的 `inloe-gateway-data` 必须支持 `ReadWriteMany`（NFS/CephFS 等），否则双副本看不到彼此的输入/结果文件。
3. 已按集群规范准备好 nginx ingress controller（`ingressClassName: nginx`）。

## 二、构建镜像

```bash
cd INLOE-DSH-POC

# 网关（真实 DSH；DSH 必须以子进程方式与网关同容器）
docker build -f deploy/Dockerfile.gateway-dsh -t inloe-gateway:latest .

# Java API（二选一）
docker build -f deploy/Dockerfile.api -t inloe-api:latest .            # 容器内 Maven 构建
docker build -f deploy/Dockerfile.api.prebuilt -t inloe-api:latest .   # 复用 api/target 下已构建 jar

# Web（静态产物来自另一个仓库）
cd ../inloe-web && npm ci && npm run build
cd ../inloe_scm/INLOE-DSH-POC
docker build -t inloe-web:latest -f - ../../inloe-web <<'DOCKERFILE'
FROM nginx:1.27-alpine
COPY dist/ /usr/share/nginx/html
DOCKERFILE
```

镜像推送到集群可拉取的仓库后，把三个 `image:` 字段替换为实际地址并重新打标签。

> 网关镜像必须包含 dshWatchdogMain 的 PID-1 修复。容器里网关自身是 PID 1，旧版看门狗会把 `ppid===1` 当成父进程已死，DSH 子进程登记后约 1s 被 SIGKILL，任务以 `GW_DSH_PROCESS_EXITED` 失败。

> 本地 Docker Desktop Kubernetes（arm64）实测直接运行 `node:24-slim` 基础镜像会报 `exec /bin/sh: exec format error`（即使镜像在 Docker 引擎中可运行）。变通做法：先用上面的 `Dockerfile.gateway-dsh` 构建镜像，再以 `eclipse-temurin:17-jre`（Ubuntu）为基础镜像复制 `/usr/local/bin/node`、`/usr/local/lib/node_modules`、`/opt/dsh`、`/app`，并保留原 ENV/WORKDIR/CMD/HEALTHCHECK；本次已验证该方式构建的 `inloe-gateway:k8s-kb3` Ready 且 `/internal/agent/profiles` 返回 25 个数字员工。其他集群可直接使用 `Dockerfile.gateway-dsh` 产物。

## 三、创建 Secret（口令不进仓库）

```bash
kubectl -n inloe create secret generic inloe-gateway-secrets \
  --from-literal=mysql-root-password='***' \
  --from-literal=deepseek-api-key='***' \
  --from-literal=inloe-secret-key='***' \
  --from-literal=internal-token-secret='***'

kubectl -n inloe create secret generic inloe-minio-secrets \
  --from-literal=root-user='inloe_minio' \
  --from-literal=root-password='***'

# 试点账号只在首次启动建号时使用
kubectl -n inloe create secret generic inloe-api-secrets \
  --from-literal=admin-password='***' \
  --from-literal=submitter-password='***' \
  --from-literal=approver-password='***' \
  --from-literal=qianfan-access-key='***' \
  --from-literal=qianfan-secret-key='***'
```

- `inloe-secret-key` 是模型服务商 API Key 的加密密钥，API 与网关必须一致；首次设置后不可更换。
- `internal-token-secret` 是招采工具内部通道（`/internal/bid/tools`）的 HMAC 密钥，API 与网关必须一致；网关清单已设为必需项，只 Secret 中没有该键会导致网关 Pod 无法启动。已有 Secret 可补键：
  ```bash
  kubectl -n inloe patch secret inloe-gateway-secrets \
    --type merge -p '{"stringData":{"internal-token-secret":"***"}}'
  ```
- 模型 Key 也可以在前端「模型服务商」页面录入（加密存库），此时 `deepseek-api-key` 可不配。
- 千帆知识库 AK/SK 只放 `inloe-api-secrets` 的 `qianfan-access-key` / `qianfan-secret-key`，不写入 ConfigMap、镜像或仓库；已有 Secret 可补键：
  ```bash
  kubectl -n inloe patch secret inloe-api-secrets \
    --type merge -p '{"stringData":{"qianfan-access-key":"***","qianfan-secret-key":"***"}}'
  ```
- 千帆非敏感配置放在 `inloe-api-config`（`INLOE_QIANFAN_KB_BASE_URL`、`INLOE_QIANFAN_PROJECT_ID`、`INLOE_QIANFAN_RERANK_MODEL`、`INLOE_QIANFAN_KNOWLEDGEBASE_IDS`、`INLOE_QIANFAN_KB_TIMEOUT_SECONDS`）；POC 叠加层见 `deploy/poc/api-env-patch.yaml`，`api.yaml` 已把 `qianfan-access-key` / `qianfan-secret-key` 映射为 `INLOE_QIANFAN_ACCESS_KEY` / `INLOE_QIANFAN_SECRET_KEY`。未配置时 `/api/knowledge-bases` 返回 503 `QIANFAN_KB_UNAVAILABLE`，不影响其他功能。
- 经营分析明细下钻默认使用履约台账数据集与兼容工具 `inloe_ledger_query`：部署新版 API 前先执行迁移 `db/migrations/20261231_ledger_contract.sql` 建表 `inloe_ledger_contract`，再执行 `db/migrations/20261232_datahub.sql` 建轻量数据中台 5 张表并登记 `ledger_contract` 数据集元数据，最后用 `scripts/import-ledger.py` 将信息公司/数科履约统一台账 CSV 幂等导入（脚本登记 `dh_import_job`/`dh_dataset_quality` 并刷新 `dh_dataset` 行数与新鲜度；用法见仓库 `README.md` 4.19.1，不涉及外部凭据）。表未初始化时工具返回 `503 LEDGER_UNAVAILABLE`，不影响知识库问答。
- 可选兜底 `inloe_db_query` 需要额外在千帆平台创建并发布绑定履约台账数据库的 Agent 应用：AppID 与 APIKey 只放 `inloe-api-secrets` 的 `qianfan-app-id` / `qianfan-app-key`（`api.yaml` 映射为 `INLOE_QIANFAN_APP_ID` / `INLOE_QIANFAN_APP_KEY`，均为可选；超时由 `INLOE_QIANFAN_APP_TIMEOUT_SECONDS` 控制，默认 45 秒），绝不写入 ConfigMap、镜像或仓库。接口基地址复用 `INLOE_QIANFAN_KB_BASE_URL`（`/api/ai_apaas/v1/app/conversation` 与 `/runs`）。未配置或数据库表未就绪时工具返回 `QIANFAN_DB_UNAVAILABLE`（503），不影响知识库问答；已有 Secret 补键：
  ```bash
  kubectl -n inloe patch secret inloe-api-secrets \
    --type merge -p '{"stringData":{"qianfan-app-id":"***","qianfan-app-key":"***"}}'
  ```
- POC 命名空间需用 `-n inloe-poc` 重复创建同一组 Secret。
- 招采工具调用需在 `inloe-api-secrets` 增加 `data-mcp-token`（与 `zc-mcp-gateway` 的 `tokens.json` 中启用令牌的 sha256 对应），由 `api.yaml` 注入为 `INLOE_DATA_MCP_TOKEN`；接口地址由 `inloe-api-config` 的 `INLOE_DATA_MCP_URL` 控制。
- 公开公示资讯只读 MCP 需在 `inloe-api-secrets` 增加 `notice-mcp-token`，由 `api.yaml` 注入为 `INLOE_NOTICE_MCP_TOKEN`（未配置时 `/mcp` 返回 503 `NOTICE_MCP_UNCONFIGURED`，不影响其他功能）；已有 Secret 补键：
  ```bash
  kubectl -n inloe-poc patch secret inloe-api-secrets \
    --type merge -p '{"stringData":{"notice-mcp-token":"***"}}'
  ```

## 四、数据库初始化

MySQL 只在**空数据目录**首次启动时执行 `/docker-entrypoint-initdb.d`，因此 ConfigMap 必须在首次启动前创建：

```bash
kubectl -n inloe create configmap inloe-db-init \
  --from-file=01-schema.sql=db/schema.sql \
  --from-file=02-runtime_state.sql=db/migrations/20261205_runtime_state.sql \
  --from-file=03-cluster_owner.sql=db/migrations/20261205_cluster_owner.sql \
  --from-file=04-object_storage.sql=db/migrations/20261205_object_storage.sql \
  --from-file=05-model_settings.sql=db/migrations/20261206_model_settings.sql \
  --from-file=06-w3_query_indexes.sql=db/migrations/20261206_w3_query_indexes.sql \
  --from-file=07-w3_approvals.sql=db/migrations/20261207_w3_approvals.sql \
  --from-file=08-w3_approval_timeout.sql=db/migrations/20261208_w3_approval_timeout.sql \
  --from-file=09-w3_result_export.sql=db/migrations/20261209_w3_result_export.sql \
  --from-file=10-w4_annotation.sql=db/migrations/20261210_w4_annotation.sql \
  --from-file=11-bid_domain.sql=db/migrations/20261211_bid_domain.sql \
  --from-file=12-bid_clause_index.sql=db/migrations/20261212_bid_clause_index.sql
```

已有数据卷不会重复执行；后续迁移按顺序手工执行或另设迁移 Job。
ConfigMap 缺失时 MySQL 仍能启动，但需要手工建库。

## 五、应用与验证

```bash
# 离线渲染（不需要 kubeconfig）
kubectl kustomize deploy/k8s >/tmp/inloe-main.yaml
kubectl kustomize deploy/poc >/tmp/inloe-poc.yaml

# 具备集群上下文后执行
kubectl apply -k deploy/k8s
kubectl -n inloe rollout status deploy/mysql
kubectl -n inloe rollout status deploy/inloe-gateway
kubectl -n inloe rollout status deploy/inloe-api
kubectl -n inloe rollout status deploy/inloe-web
```

验证顺序：

```bash
kubectl -n inloe get pods,pvc,svc,pdb,hpa
kubectl -n inloe port-forward svc/inloe-gateway 8090:8090 &
curl -s localhost:8090/readyz
curl -s localhost:8090/metrics | head
kubectl -n inloe port-forward svc/api 8080:8080 &
curl -s localhost:8080/actuator/health
```

- `/readyz` 检查恢复完成、MySQL、Redis 与进程池；网关启动会清扫遗留 DSH 子进程。
- `/metrics` 为 Prometheus 文本，抓取与告警样例见 `deploy/observability/`。
- Web 经 Ingress 访问后登录，提交一次任务确认端到端；SSE 详情页应实时刷新。

## 六、MinIO 桶与策略

MinIO 启动后需创建桶（默认 `inloe-staging`，POC 为 `inloe-poc-results`），保持私有并开启版本控制：

```bash
kubectl -n inloe exec deploy/minio -- sh -c '
  mc alias set local http://127.0.0.1:9000 "$MINIO_ROOT_USER" "$MINIO_ROOT_PASSWORD" &&
  mc mb -p local/inloe-staging &&
  mc version enable local/inloe-staging'
```

过期策略（当前版本 90 天、非当前版本 30 天）按 `docs/W2-D2-对象存储PoC.md` 执行。
浏览器直传要求 `api` ConfigMap 的 `INLOE_OBJECT_STORAGE_PUBLIC_ENDPOINT` 指向外部可达地址，
否则预签名 URL 在浏览器中打不开。

## 七、扩缩容与回滚

- 网关副本数人工调整：每副本 `INLOE_DSH_MAX_PROCESSES=8`，扩容会按副本线性放大模型并发与费用。
- 发布：`maxUnavailable: 0` + PDB 保证滚动期间至少 1 个可用副本；网关 `SIGTERM` 先摘流再排空在途任务。
- 回滚：`kubectl -n inloe rollout undo deploy/<name>`；数据库迁移不回滚，回滚前先备份。

## 八、已知限制

- MySQL/Redis/MinIO 为单实例，无高可用；POC 可接受，staging 以上需托管或主从。
- Redis 未启用密码（仅集群内 ClusterIP/headless 访问）；跨命名空间访问前应加 `requirepass`。
- Ingress 域名、TLS 与对象存储公网地址为占位，按环境替换后再上线。
- 本地 `kubectl` 无集群上下文时只能做离线渲染；真实 apply 需运维在目标集群执行。

## 九、kind 本地演练（2026-12-06）

用 kind v0.33 + `deploy/k8s` 主清单在本机演练了完整 apply 与单任务端到端（mock 运行时，不接真实模型）：

1. 建集群并导入本机构建镜像（web/api/gateway/minio/mysql/redis）。多架构镜像直接 `kind load` 会报 content digest 缺失，改用 `docker save --platform linux/arm64` 后 `ctr -n k8s.io images import`。
2. 演练用临时渲染把网关副本设为 1、存储卷改 `ReadWriteOnce`、`INLOE_RUNTIME=mock`、`INLOE_OBJECT_STORAGE_PUBLIC_ENDPOINT` 指向本机端口转发地址；Secret 由脚本随机生成，未落仓库。
3. 结果：mysql/redis/minio/gateway/api/web 全部 Ready；`/readyz` 的 recovered/db/redis/pool 均为 true，`/metrics` 正常输出 `gw_tasks_total`；PDB 与 HPA 对象创建成功（HPA 指标依赖 metrics-server）；经端口转发完成一次任务：上传 201 → 建任务 202 → SSE 收到 `APPROVAL_REQUIRED` → 审批 → `COMPLETED`，25 个事件以 `RESULT_READY` 收尾；Web 登录页与经 nginx 代理的 `/api/auth/csrf`、`/api/auth/login` 均 200。
4. 演练中修的两处问题：MinIO `latest` 标签默认 Always 拉取，离线集群会 ImagePullBackOff，已在清单加 `imagePullPolicy: IfNotPresent`；旧网关镜像缺少 `/readyz` 会让就绪探针 404，部署前确认镜像来自当前主干。
5. `gateway/scripts/e2e-remote.mjs` 只按 DSH 结果断言 `clauses`，mock 结果为 v2 结构（risks/scoring/keyTerms），脚本结论显示 FAIL 但任务本身 COMPLETED 且结果非空；接真实 DSH 时以该脚本为准。
6. kind 无 Ingress Controller，Ingress 未实测，页面访问走 `kubectl port-forward svc/web 18082:80`。演练数据与 kind 集群随后删除。

## 十、招采数仓 MCP 网关（zc-mcp-gateway）

`zc-mcp-gateway` 默认按 `namespace: inloe` 编写，POC 通过 `kubectl kustomize deploy/poc` 渲染后应用到 `inloe-poc`。在已有业务集群上更新时只筛选 `zc-mcp-gateway*` 资源，避免覆盖现有 `inloe-api/inloe-gateway/inloe-web` 的线上镜像标签。

1. 构建镜像（仓库根目录）：
   ```bash
   docker build -f services/zc-mcp-gateway/deploy/Dockerfile \
     -t inloe-zc-mcp-gateway:k8s-1 services/zc-mcp-gateway
   ```
2. 创建运行态 Secret `zc-mcp-gateway-secrets`：包含 `policy.json`、`tokens.json`、`users.json`、`admin.json`、`memories.json`、`managed_settings.json`、`packages.json` 和 `db-password`。这些文件属于运行态配置，禁止提交到 Git；`policy.json` 可只保留 5 个核心工具和所需角色。initContainer 只会把 `/seed` 中缺失的文件复制到 PVC `/data/config`，不会覆盖已存在的运行态数据。
   ```bash
   kubectl -n inloe-poc create secret generic zc-mcp-gateway-secrets \
     --from-literal=db-password='***' \
     --from-file=policy.json=... --from-file=tokens.json=... \
     --from-file=users.json=... --from-file=admin.json=... \
     --from-file=memories.json=... --from-file=managed_settings.json=... \
     --from-file=packages.json=...
   ```
3. Doris 网络：若 Pod 无法直连 `172.19.11.12:9030`，在宿主机保持转发 `python3 scripts/tcp-forward.py 19030 172.19.11.12 9030`；清单通过 `ZC_DB_HOST=host.docker.internal`、`ZC_DB_PORT=19030` 访问 Doris（Docker Desktop 集群）。该转发进程需要随宿主机重启重新拉起。
4. PVC 配额：`zc-mcp-gateway-data` 占 1 个 PVC；`deploy/poc/namespace.yaml` 已将 `inloe-poc-quota` 的 `persistentvolumeclaims` 调整为 `5`。已存在的命名空间需同步 patch：
   ```bash
   kubectl -n inloe-poc patch resourcequota inloe-poc-quota --type merge \
     -p '{"spec":{"hard":{"persistentvolumeclaims":"5"}}}'
   ```
5. 应用与切换 API（仅应用 zc 资源，不覆盖既有业务工作负载的镜像标签）：
   ```bash
   sed 's/^  namespace: inloe$/  namespace: inloe-poc/' \
     deploy/k8s/zc-mcp-gateway.yaml | kubectl -n inloe-poc apply -f -
   kubectl -n inloe-poc patch configmap inloe-api-config --type merge \
     -p '{"data":{"INLOE_DATA_MCP_URL":"http://zc-mcp-gateway:8710/mcp"}}'
   kubectl -n inloe-poc rollout restart deploy/inloe-api
   kubectl -n inloe-poc rollout status deploy/inloe-api --timeout=180s
   ```
   应用前可先用 `kubectl kustomize deploy/poc >/tmp/inloe-poc.yaml` 做离线渲染检查。
6. 验证：
   ```bash
   kubectl -n inloe-poc get pods,pvc,svc
   kubectl -n inloe-poc port-forward svc/zc-mcp-gateway 18730:8710 18731:8711
   curl -s http://127.0.0.1:18730/health
   curl -s -o /dev/null -w '%{http_code}\n' http://127.0.0.1:18731/admin/
   ```
   - 管理控制台：`inloe-web` nginx 已把 `/admin/` 同源反代到 `zc-mcp-gateway:8711`，POC 环境打开 `http://127.0.0.1:18082/admin/` 即可访问（登录密码来自 `zc-mcp-gateway-secrets/admin.json`，修改用 `python -m zc_gateway.cli adminpass set`）；也可保留独立端口 `18731` 访问。
   - 数据口 `/mcp` 需要 `Authorization: Bearer <data-mcp-token>`；从 `inloe-api` Pod 内可直接验证 `http://zc-mcp-gateway:8710/health` 与 MCP `tools/list` 返回 5 个工具。

## 十一、公开公示资讯只读 MCP（inloe-notice）

`inloe-api` 内置公开公示资讯爬虫内容只读 MCP，协议为 Streamable HTTP（无状态、JSON 响应），端点为 `POST /mcp`，通过 `inloe-web` nginx 以同源 `/mcp` 暴露，也可直接访问 `http://api:8080/mcp`。认证使用独立的 `Authorization: Bearer <notice-mcp-token>`，不复用浏览器会话或普通应用用户令牌；令牌仅来自 `inloe-api-secrets/notice-mcp-token`。

1. 配置令牌并部署（本地 POC 示例，令牌不落仓库）：
   ```bash
   kubectl -n inloe-poc patch secret inloe-api-secrets --type merge \
     -p '{"stringData":{"notice-mcp-token":"***"}}'
   # 更新 inloe-api 镜像标签与清单中的 INLOE_NOTICE_MCP_TOKEN 映射后滚动更新
   kubectl -n inloe-poc rollout status deploy/inloe-api --timeout=180s
   ```
2. 工具：
   - `search_notice_articles`：按 `keyword`（标题/正文/来源/站点/机构/AI 标签/地区）、`tags`（AI 分类 key 或中文标签，支持 `tag_match=any|all`）、`publish_date_from/to`（发布日期）、`crawled_at_from/to`（最近抓取时间）、`region`、`source`、`site_id`、`limit`、`offset`、`include_content` 检索，返回命中总数、标签映射与摘要。
   - `get_notice_article`：按 `id` 返回元信息与正文全文，可用 `max_content_chars` 控制返回字数（默认 6000，上限 20000）。
   - `list_notice_tags`：返回全部关键标签的 `key`/`value` 及入库文章数量。
3. 验证（占位令牌，勿回显真实值）：
   ```bash
   curl -s http://127.0.0.1:18082/mcp/health
   curl -s -X POST http://127.0.0.1:18082/mcp \
     -H 'Authorization: Bearer <REDACTED_TOKEN>' \
     -H 'Content-Type: application/json' \
     -d '{"jsonrpc":"2.0","id":1,"method":"tools/list"}'
   ```
   可选调优环境变量（`inloe-api-config`）：`INLOE_NOTICE_MCP_DEFAULT_PAGE_SIZE`、`INLOE_NOTICE_MCP_MAX_PAGE_SIZE`、`INLOE_NOTICE_MCP_SEARCH_CONTENT_CHARS`、`INLOE_NOTICE_MCP_DETAIL_CONTENT_CHARS`、`INLOE_NOTICE_MCP_MAX_DETAIL_CONTENT_CHARS`。
