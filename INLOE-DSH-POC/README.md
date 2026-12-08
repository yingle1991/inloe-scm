# INLOE × DSH POC（INLOE-DSH-POC）

对应《基于 DeepSeek Harness（DSH）的技术架构与实施设计 V2.0》第 12 章。目标只有一条：
**用户上传一份招标文件 → Java 创建任务 → DSH 调度数字员工 → 调用文件解析工具 → 返回结构化招标分析结果。**

## 1. 工程结构

```text
INLOE-DSH-POC/
├── gateway/                  DSH 集成适配网关（Node，默认内存仓储，mysql 模式动态加载 mysql2）
│   ├── src/server.mjs        六个内部 API + SSE + 审批应答 + 超时/配额
│   ├── src/tasks.mjs         任务存储与九态推进
│   ├── src/stateMachine.mjs  九态封闭状态机
│   ├── src/events.mjs        事件总线（仓储回放 + 游标补拉 + Last-Event-ID/afterSeq）
│   ├── src/store/            内存/MySQL 任务仓储（状态、审批、结果、事件同事务）
│   ├── src/broadcast/redis.mjs 零依赖 Redis Pub/Sub 广播（多副本）
│   ├── src/runtime/mock.mjs  确定性模拟运行时（无凭据也能跑通）
│   ├── src/runtime/dsh.mjs   真实 DSH 运行时编排（取槽位 → 握手 → 轮次 → 结果 → 退出）
│   ├── src/results/tenderAnalysis.mjs 招标解析结果归一化（tender-analysis/v1）
│   ├── src/prompts/bid-review.mjs     招标评审提示词（bid-review/v2）
│   ├── src/runtime/dshProcess.mjs 单任务 DSH 子进程（stdio JSON-RPC、审批/事件单路由）
│   ├── src/runtime/dshPool.mjs 有界进程池（全局/租户上限、排队、超时、取消）
│   ├── src/scope.mjs         任务文件作用域（scope 文件 + 入队前文件校验）
│   ├── test/                 契约 + 沙箱 + 超时/配额 + 取消链路 + 多副本归属/控制面 + 事件回放 + OpenAPI 漂移测试（UDS 真实 HTTP 层）
│   └── scripts/e2e.mjs       端到端链路脚本（probe-tool.mjs 验证插件树工具）
├── plugins/inloe-demo-plugin/ 演示插件（T1/T1/T3 三个工具 + src/sandbox.mjs 路径围栏）
├── plugins/inloe-dsh-plugin/  DSH 插件树挂载版（cordis 插件，真实轮次调用）
├── api/                      Spring Boot 业务主系统（JDK 17，Tika 抽取 PDF/Word）
├── dsh-runtime/              官方 @deepseek-ai/dsh 安装目录（已安装 0.2.2-rc.5）
├── db/schema.sql             POC 表集（MySQL 8.0）
├── db/migrations/            增量迁移（运行态表、任务归属）
├── deploy/                   Docker Compose（含隔离测试栈 docker-compose.test.yml）、Dockerfile 与 k8s/ 双副本骨架
├── docs/openapi.json         OpenAPI 3.0.3 契约（网关内部 API + Java 对外 API）
└── docs/POC-验证报告.md       实测记录与验收对照
```

## 2. 前置条件

| 组件 | 版本要求 | 说明 |
| --- | --- | --- |
| Node.js（gateway，mock 模式） | ≥ 18 | 网关与插件零依赖，`node:test` 直接跑 |
| Node.js（DSH 运行时） | ≥ 24.9.0 | `@deepseek-ai/dsh` 的 engines 硬要求，低于此版本二进制静默退出；真实模式下网关用 `process.execPath` 拉起 DSH，因此网关自身也必须用 ≥ 24.9 启动 |
| JDK | 17 | `api/` 需要编译 |
| Maven | 3.9+ | 构建 Spring Boot |
| MySQL | 8.0 | 状态/事件外置时需要，POC 单机内存模式不依赖 |
| Redis | 7 | 仅多副本实时广播需要；单副本不配也能从 MySQL 回放 |

## 3. 快速开始（不需要模型凭据）

```bash
cd gateway
npm install       # mysql2（默认内存模式不加载）
npm test          # 全量测试；MySQL/Redis 集成用例默认跳过
npm run openapi:check  # 契约回归（v1.1 冻结检查），合并前必跑
# MySQL/事件用例（可选）：INLOE_TEST_MYSQL=1 INLOE_DB_PASSWORD=... node --test test/persistence.test.mjs test/event-replay.test.mjs
# 再加 Redis 跨副本：INLOE_TEST_REDIS_URL=redis://127.0.0.1:6379 ...
npm run e2e       # 端到端链路（UDS）：上传 → 建任务 → SSE → 审批 → 结果
npm run e2e:tcp   # 同上，走 TCP 回环（本机/生产形态）
npm start         # 启动网关，默认 8090
```

E2E 默认使用 Unix Domain Socket，兼容 TCP 回环被隔离的环境；`npm run e2e:tcp` 走 TCP 回环，两条链路都经过真实 http.Server 与 SSE。

### 3.1 本地隔离测试栈（Docker Compose）

`deploy/docker-compose.test.yml` 用独立 compose 项目名与端口起一套全栈环境，不影响本机 8080 开发实例：

| 入口 | 地址 | 说明 |
| --- | --- | --- |
| Web 管理端 | http://127.0.0.1:8082 | inloe-web 构建产物 + nginx 反代 `/api`、`/workbench` |
| Java API / SSR 工作台 | http://127.0.0.1:8081 | 也可直接访问 `/workbench/tasks` |
| 网关（mock） | http://127.0.0.1:8092 | 确定性模拟运行时，默认启用 |
| 网关（真实 DSH） | http://127.0.0.1:8093 | 需追加 `--profile dsh` |
| MySQL / Redis | 3307 / 6380 | 首次启动自动执行 `db/schema.sql` 与全部迁移 |
| MinIO | 9102（S3）/ 9103（Console） | 桶 `inloe-staging`，用于对象存储直传 |

账号口令与密钥放 `deploy/.env.test`（已 gitignore，不入库）。启动前先构建 jar：

```bash
cd api && mvn -o -q -DskipTests package && cd ..   # 任意 Maven 3.9+；测试栈镜像直接取 api/target 的 jar
docker compose -f deploy/docker-compose.test.yml --env-file deploy/.env.test up -d --build
# 真实模型：追加 --profile dsh，仅起 gateway-dsh
docker compose -f deploy/docker-compose.test.yml --env-file deploy/.env.test --profile dsh up -d --no-deps gateway-dsh
```

两个容易踩的坑：

- `api` 服务用 `deploy/Dockerfile.api.prebuilt` 直接拷贝 `api/target` 里的 jar。改完 Java 代码必须先重新 `mvn package` 再 `--build`，否则容器跑的还是旧 jar。
- `web` 服务挂载仓库外的 `../../inloe-web/dist`，改前端需先在该目录 `npm run build`；只改 SSR 工作台可直接访问 8081，不依赖前端构建。

## 4. 切到真实 DSH 运行时

```bash
cd dsh-runtime
npm i @deepseek-ai/dsh@0.2.2-rc.5
npm i node-addon-require-builtin-linux-arm64-gnu   # linux-arm64 需补该可选原生绑定
# macOS arm64 需换装 darwin 绑定（linux 绑定在 darwin 上会报 Cannot find module）：
#   node-addon-require-builtin-darwin-arm64@0.1.10
#   @deepseek-ai/node-addon-system-darwin-arm64@0.1.2
# 可选包带 os 校验，npm 直接装会被拒；用 npm i --force 或按同名包解压到 node_modules

export DSH_BIN="$PWD/node_modules/@deepseek-ai/dsh/lib/bin.js"
export DSH_HOME="$PWD/.dsh-home"
export DSH_PROVIDER=deepseek-official   # 实测只接受这个值：写 deepseek 会 no adapter registered
export DSH_MODEL=deepseek-flash         # 内置目录：deepseek-flash / deepseek-v4-pro
export DEEPSEEK_API_KEY=sk-xxxxxxxx     # 凭据：环境变量 或 <DSH_HOME>/.credentials.yaml

cd ../gateway
INLOE_RUNTIME=dsh npm start
```

注意两点：必须用 Node ≥ 24.9.0 启动；`initialize` 需要 `cwd` 与**已注册的模型 provider**，未注册时返回 `-32603 no adapter registered for provider`。

进程模型：每个任务一个独立 DSH 子进程（`src/runtime/dshProcess.mjs`），由进程池（`src/runtime/dshPool.mjs`）约束并发；任务完成、失败或取消后子进程退出。池参数：

```bash
export INLOE_DSH_MAX_PROCESSES=8              # 全局并发进程上限
export INLOE_DSH_MAX_PROCESSES_PER_TENANT=4   # 单租户并发上限，超出排队
export INLOE_DSH_STARTUP_TIMEOUT_MS=8000      # initialize 握手超时
export INLOE_DSH_QUEUE_TIMEOUT_MS=30000       # 排队等待上限，超时任务失败 GW_DSH_QUEUE_TIMEOUT
```

启动失败、握手失败、进程异常退出分别映射 `GW_DSH_SPAWN_FAILED` / `GW_DSH_STARTUP_TIMEOUT` / `GW_DSH_HANDSHAKE_FAILED` / `GW_DSH_PROCESS_EXITED`，只影响所属任务。

取消链路（W2-B2）：取消/超时先自动拒绝未决审批并落终态，再中止所属子进程——排队任务直接出队；运行中任务发 `SIGTERM`，3s 内未退出升级 `SIGKILL`。进程退出后的迟到 `session.event`、`approval/request`（统一应答 `cancelled`）与结果文件全部丢弃；执行记录的 `cancel_requested_at` / `process_exited_at` / `exit_code` 由 `gw_task_execution` 记录，可据此统计取消时延。

### 4.1 任务状态落 MySQL

默认 `INLOE_STATE_STORE=memory`，测试与单机演示不依赖数据库。切到 MySQL：

```bash
export INLOE_STATE_STORE=mysql
export INLOE_DB_HOST=127.0.0.1 INLOE_DB_PORT=3306 INLOE_DB_NAME=inloe
export INLOE_DB_USER=root INLOE_DB_PASSWORD='<数据库口令>'
cd gateway && npm start
```

任务、审批、结果与事件写入 `gw_task` / `gw_task_approval` / `gw_task_event`；状态迁移与事件同事务提交，使用行锁 + `version` 乐观锁，同一迁移并发只有一个赢家。`clientRequestId` 幂等由 `(tenant_id, client_request_id)` 唯一键兜底，事件 `(task_id, seq)` 唯一键兜底 seq 连续。

多副本实时通知加 Redis：

```bash
export INLOE_REDIS_URL=redis://127.0.0.1:6379
export INLOE_INSTANCE_ID=gateway-a   # 每个副本不同，用于过滤自身广播
```

Redis 只广播 `{eventId, origin}`，订阅方按 `seq` 从 MySQL 补拉后推送；广播丢失不会造成事件空洞，`Last-Event-ID` 与 `afterSeq` 都从 `gw_task_event` 回放。

故障降级：`INLOE_STATE_STORE=mysql` 时数据库不可用，建任务/查询/审批等写读接口返回 503 `GW_DB_UNAVAILABLE`，不会静默成功；Redis 不可用时订阅自动降级为纯 MySQL 回放并按 1s 退避重连，事件不丢、不阻塞请求。

### 4.2 启动恢复

网关启动时（默认开启，`INLOE_RECOVER_ON_START=0` 关闭）扫描未终结任务，`src/index.mjs` 在 `listen` 前等待恢复完成：

- `AUTHORIZED/QUEUED`：未到 `timeout_at` 则重新入队并重建超时定时器（沿用落库截止时间，不重新计时）；已过期转 `TIMEOUT`。
- `RUNNING`：原进程已随网关退出，明确转 `FAILED`，错误码 `GW_RECOVERED_ORPHAN`，不自动重跑，避免重复调用模型。
- `WAITING_APPROVAL`：`INLOE_APPROVAL_TIMEOUT_MINUTES` 开启时沿用落库的 `approval_timeout_at` 继续等待（不按重启时刻重新计时），到期自动拒绝并转 `TIMEOUT/GW_APPROVAL_TIMEOUT`；关闭时保持原行为，由 `system` 自动拒绝未决审批并转 `FAILED`（`GW_RECOVERED_ORPHAN`）。
- 遗留 `gw_task_execution` 未关闭记录按异常退出关闭（`exit_code=-1`）；`INLOE_RESULT_ROOT` 下原子写残留的 `.<name>.<pid>.<hex>.tmp` 会被清理。

恢复动作写 `TASK_STATE_CHANGED`（重新入队 `reason=GATEWAY_RESTART_REQUEUED`，审批超时重建计时 `reason=APPROVAL_TIMEOUT_REARMED`）或 `ERROR_RAISED`，可经 SSE/`format=json` 回放。

### 4.3 多副本（W2-C1）

`gw_task` 记录 `owner_instance_id` / `owner_heartbeat_at`。副本创建或接管任务时原子认领，运行期间按 `INLOE_OWNER_LEASE_MS`（默认 30s）心跳续约；启动恢复与周期扫描只接管无主或心跳过期的任务，心跳新鲜的远端任务直接跳过，因此两个副本可以同时开启恢复而不会互抢。

审批/取消可落在任意副本：状态、审批与事件先写 MySQL，再由 `gw:control` 控制频道通知任务持有副本，唤醒其本地审批等待或终止其 DSH 子进程。SSE 仍由 Redis 任务频道触发、按 `seq` 从 MySQL 回放，断线重连无空洞。

- `/readyz`：检查恢复完成、MySQL、Redis 与进程池；`SIGTERM` 先置 draining，就绪立即失败，再关闭监听与运行进程。
- `/healthz`：返回 `instanceId`、Pod 名、运行时进程数（active/queued/max）与存储模式。
- `deploy/k8s/gateway.yaml`：2 副本 Deployment、Service、ConfigMap、Secret 引用、PDB、readiness/liveness 与滚动更新策略；`data` 卷需 ReadWriteMany。
- 完整部署清单与顺序：`deploy/k8s/README.md`（`kubectl apply -k deploy/k8s`；POC 独立边界用 `deploy/poc` 叠加层切到 `inloe-poc`）。

```bash
export INLOE_INSTANCE_ID=gateway-a       # 每副本唯一；K8s 用 Pod 名注入
export INLOE_OWNER_LEASE_MS=30000        # 归属租约
export INLOE_RECOVER_ON_START=1          # 启动接管 + 周期孤儿扫描
export INLOE_DRAIN_TIMEOUT_MS=30000      # SIGTERM 后等待在途任务的上限
```

注意：内存仓储只适合单副本；多副本必须 `INLOE_STATE_STORE=mysql` 并配置 `INLOE_REDIS_URL`。

### 4.4 幂等与并发控制（W2-C2）

- 状态迁移统一走行锁（`SELECT ... FOR UPDATE`）+ `version` 条件更新；冲突返回 409 `GW_STATE_CONFLICT` 或当前状态，不覆盖已落库终态。
- 同一 `approvalId` 并发提交只生效一次：审批行锁保证只有首个请求写入决策与事件，其余返回 `replayed: true`；任务已终态时未决审批返回 409 `GW_TASK_TERMINAL`，已决审批仍按幂等回放。
- 审批与取消/完成竞争：先到者决定终态；后到的取消返回当前状态（`conflict: true`），后到的审批返回 409 或当前状态，不会出现 `COMPLETED → CANCELLED`。
- 并发建任务由 `uk_gw_task_request (tenant_id, client_request_id)` 兜底：只有一个请求真正入队，其余读取已有任务返回 `replayed: true`，且不在非持有副本重复挂超时。
- 测试：`test/concurrency.test.mjs` 覆盖双副本 100 并发重复审批、审批/取消竞争、同幂等键并发建任务；真实 MySQL 用例验证 50 并发审批与双仓储建任务只生效一次。

### 4.5 滚动发布与摘流（W2-C3）

- `SIGTERM`/`SIGINT` 后先置 draining：`/readyz` 立即失败，新建任务返回 503 `GW_DRAINING`；`/healthz` 仍 200 并标记 `draining`。
- 排空不取消任务：`waitForIdle` 等待本副本持有的未终结任务，超时（`INLOE_DRAIN_TIMEOUT_MS`，默认 20000ms）后终止本地运行进程；排队任务留在 MySQL 由其他副本按租约接管。
- 随后关闭 SSE 长连接并 `server.close()`，有强制退出兜底；持有副本失联超过 `INLOE_OWNER_LEASE_MS` 的任务由恢复扫描收敛为 `FAILED`/`GW_RECOVERED_ORPHAN`。
- K8s：`deploy/k8s/gateway.yaml` 配 `maxUnavailable: 0`/`maxSurge: 1`、`terminationGracePeriodSeconds: 60`、`preStop`、`/readyz` 探针、PDB `minAvailable: 1` 与 `INLOE_DRAIN_TIMEOUT_MS=30000`。
- 演练：`npm run drill:c3` 起双副本跑 8 并发任务，期间 SIGTERM 滚动重启、SSE 断线重连、`kill -9` 持有副本；实测丢任务 0、重复审批 0、SSE 缺口 0、接管 4.8s。报告见 [docs/W2-C3-演练报告.md](docs/W2-C3-演练报告.md)。

### 4.6 超时、排队与共享配额（W2-B3）

- 租户活跃数改为 `gw_task` 非终态计数（`countActive`），不再依赖实例内存；双副本看到同一口径，不出现双倍配额。
- 单租户并发默认 4（M0 推荐值）：建任务时活跃数达上限返回 429 `GW_QUOTA_EXCEEDED`；全局与单租户进程并发仍由进程池控制，超出 FIFO 排队。
- 进程池排队超时（`INLOE_DSH_QUEUE_TIMEOUT_MS`，默认 30s）对外统一为 `GW_QUEUE_TIMEOUT`：任务 `FAILED`，`ERROR_RAISED` 携带该码，不泄漏内部 `GW_DSH_QUEUE_TIMEOUT`。
- 任务级 `deadlineAt` 与默认超时随 `timeoutAt` 落库，重启恢复时按原截止时间重建，超时走 B2 的取消链路。
- 测试：`test/quota-shared.test.mjs` 覆盖双副本共享计数、默认上限、排队超时映射与真实 MySQL 双仓储用例。

### 4.7 崩溃隔离与并发压测（W2-B4）

- 子进程 `SIGKILL` 只把所属任务置 `FAILED GW_DSH_PROCESS_EXITED`，进程池补位，其他任务继续；测试见 `test/crash-isolation.test.mjs`。
- 压测脚本：`npm run load-test -- --concurrency=16 --duration=30m --cancel-ratio=0.1 --tenants=2 --per-tenant=4`，拉起真实网关 + fake DSH，输出成功率、P50/P95、取消时延、网关/子进程 RSS、僵尸进程与冷启动。
- 本地 45s 冒烟：8 并发 0 失败、P95 368ms、取消 P95 52ms；16 并发双租户 0 失败、P95 1035ms、取消 P95 52ms、僵尸 0；单子进程约 46MB，网关 105–120MB。
- 报告（含 30min 命令、池与内存建议、成本测算模板）见 [docs/W2-压测报告.md](docs/W2-压测报告.md)。真实 DSH 冒烟需运行环境注入 `DEEPSEEK_API_KEY`，不落盘。

### 4.8 对象存储直传 PoC（W2-D2）

- Java 侧新增 `storage/` 包：`ObjectStorageClient` / `S3ObjectStorageClient`（自研 SigV4，零新依赖）/ `ObjectStorageService`（租户范围与大小、类型、SHA-256 校验，失败删除）/ `ObjectKeys`；默认关闭，`INLOE_OBJECT_STORAGE_ENABLED=true` 才装配。
- 业务入口：`POST /api/files/presign` 鉴权后签发 PUT URL，`POST /api/files/{fileId}/complete` 做 HEAD/SHA-256 校验；`GET /api/files/{fileId}` 查询元数据。仅提交人/管理员可上传，项目边界在服务端收紧。
- 元数据：`bid_document` 落 `storage_key / size_bytes / content_type / etag / task_id / runtime_file_id`；全新库用 `db/schema.sql`，存量库执行 `db/migrations/20261205_object_storage.sql`（可重复执行）。
- 建任务桥接：`/api/tasks` 的 `fileIds` 可直接引用 READY 文件，Java 下载对象、Tika 转文本后交网关，并回写 `task_id / runtime_file_id`。
- 对象键 `{tenantId}/{projectId}/{taskId}/{fileId}`，未建任务用 `_incoming`；跨租户、`..`、前导 `/` 一律拒绝。
- 本地 MinIO：`docker compose -f deploy/docker-compose.object-storage.yml up -d`（凭据走环境变量），冒烟 `api/scripts/object-storage-smoke.sh`；实测 2MB/20MB 预签名直传、下载、HEAD 与 hash/类型校验，异常自动删除，过期 URL 403；Java 测试 21 项（17 通过 / 4 项 MinIO 门控）。
- 说明与限制见 [docs/W2-D2-对象存储PoC.md](docs/W2-D2-对象存储PoC.md)。

### 4.9 任务列表查询（W3-F1）

- `GET /api/tasks`：分页查询本地 `bid_task` 投影，不依赖网关在线；支持 `page/size/state/projectId/from/to/keyword`，`size` 上限 100。
- 数据范围在服务端收敛：管理员本租户全部；审批人本租户本项目；提交人本租户本项目且仅本人创建；非管理员未绑定项目或指定其他项目返回 403。
- 存量库执行 `db/migrations/20261206_w3_query_indexes.sql`（可重复执行）补任务/审计查询索引；契约与分页用例见 `docs/W3-Tickets.md` 的 W3-F1 验证记录。
- 角色 × 动作 × 数据范围的完整规则见 [docs/W3-权限矩阵.md](docs/W3-权限矩阵.md)；越权统一 403，未投影任务与无权任务表现一致。

### 4.10 审计查询（W3-E2）

- 所有审计 `detail` 固定包含 `result`（`SUCCESS`/`FAILED`），失败附带 `reason`；动作覆盖登录成功/失败/锁定/登出、任务创建/审批/取消、文件预签名与上传校验。
- `GET /api/audit`：`page/size/actor/action/object/from/to`；管理员查本租户全部，其他角色只能查本人（传他人 `actor` 返回 403）；`action` 大小写不敏感，非法参数 400。
- 审计不含文件正文、模型输入原文或密钥；查询走参数化 SQL，按 `at DESC` 排序，每页上限 100。契约见 `docs/openapi.json` 的 `listAuditLogs`。

### 4.11 审批待办（W3-G1）

- `GET /api/approvals`：APPROVER 固定本人项目且排除本人创建的任务；ADMIN 可跨项目（可选 `projectId`）；`limit` 上限 100，`cursor` 翻页。网关内部接口另支持 `status`、`excludeCreator`、`requestedAfter`。
- 待办直读网关 `GET /internal/agent/approvals`，Java 不做本地缓存或双写；网关不可达返回 502 `GW_UNREACHABLE`，不会用空列表冒充“无待办”。`waitingMinutes` 由 Java 按 `requestedAt` 计算。
- 返回字段：`approvalId/taskId/projectId/taskType/taskState/tool/level/reason/requestedAt/waitingMinutes`。
- 存量库执行 `db/migrations/20261207_w3_approvals.sql`（可重复执行）补 `gw_task.created_by` 与待办索引；建任务可选请求头 `x-inloe-creator` 记录创建人。角色范围见 [docs/W3-权限矩阵.md](docs/W3-权限矩阵.md)。

### 4.12 任务详情降级（W3-F2）

- `GET /api/tasks/{taskId}` 以本地投影为准：`bid_task` + 最近 50 条 `bid_task_event` + 本地已决审批 + `result_json`；未投影返回 404 `TASK_NOT_FOUND`。
- 终态任务只读本地，不访问网关；非终态以 2s 超时刷新网关快照，按 `stateChangedAt` 较新者同步，本地较新时只记 warn、不反向覆盖网关运行态。
- 网关不可达时 HTTP 仍为 200，响应带 `degraded=true`、`degradedReason=GATEWAY_UNREACHABLE`、`approvalsAvailable=false`；待审批明细经内部审批接口按 `taskId` 获取，已决审批始终来自本地。
- 工作台详情展示降级横幅、审批不可查提示与最近事件；“刷新状态/取消/审批”行为不变。

### 4.13 结果导出（W3-F3）

- `GET /api/tasks/{taskId}/result`：仅 `COMPLETED` 且 `result_json` 非空时返回 `application/json` 原文，附 `Content-Disposition: attachment; filename="task_{taskId}_result.json"` 与 `X-Result-Schema-Version`。
- 未终态返回 409 `RESULT_NOT_READY`；失败/取消/超时或完成但无结果返回 404 `RESULT_NOT_FOUND`；未投影 404 `TASK_NOT_FOUND`；权限复用 `TaskAccessGuard.requireView`，跨租户/跨项目 403。
- 每次成功导出写审计 `TASK_RESULT_EXPORTED`，detail 仅含 `state`、`schemaVersion` 与 `result=SUCCESS`，不写结果正文。
- 存量库执行 `db/migrations/20261209_w3_result_export.sql`（可重复执行）补 `bid_task.result_schema_version INT NOT NULL DEFAULT 1`；新库由 `db/schema.sql` 直接创建。

### 4.14 工作台视图（W3-H1）

- 任务看板 `/`（与 `/workbench/tasks` 同页）复用 `GET /api/tasks` 查询链路，支持 `page`、`size`、`state`、`projectId`（仅管理员）筛选。状态筛选按组映射：`ACTIVE` = CREATED/AUTHORIZED/QUEUED/RUNNING/WAITING_APPROVAL，`DONE` = COMPLETED，`ERROR` = FAILED/TIMEOUT；也可直接传单个状态值。
- 分页为数字页码：总页数按总条数计算，`hasMore` 时至少保留下一页；页码窗口超出时折叠为省略号，首尾页始终可点；筛选条件在翻页与页签切换后保持。
- 看板视觉按 `inloe_task_board.html` 原型升级（v0.2）：252px 渐变侧栏 + 54px 透明顶栏、`#F4F7FD` 页底、18px 圆角卡片、`#2864F0` 品牌色、胶囊状态标签与分段式状态页签；顶部为任务看板 hero，建任务表单为三列栅格，低频选项（模型服务商 / 模型名称）收进原生 `<details>` 展开器。登录页与其余工作台页面同一套视觉。
- `/workbench/approvals`：审批人/管理员待办列表（直读网关，游标翻页），行内进入任务详情审批；提交人访问返回 403 页内提示；网关不可达显示降级提示。
- `/workbench/audit`：仅管理员，按 `actor/action/from/to` 筛选并分页，只读；其他角色返回 403 页内提示。
- 所有视图均为服务端渲染、无内联脚本（CSP `default-src 'self'`）；写操作仍为表单 + CSRF，无前端构建链。历史截图见 [docs/screenshots/w3-h1](docs/screenshots/w3-h1)。

### 4.15 监控指标（平台观测）

- 网关 `GET /metrics`：Prometheus 文本（`version=0.0.4`），不鉴权；输出 `gw_up`、`gw_draining`、`gw_tasks_total{state}`、`gw_processes{kind}`、`gw_tool_calls_total`。状态存储异常时仍返回 200，以 `# store_error:` 注释暴露错误码。
- `GET /healthz` 新增 `taskStates`（按状态计数）与 `queuedOldestAgeSeconds`（最老排队任务等待秒数），与原有 `tasks` 共用一次 `store.list()`。
- Java 侧接入 Micrometer，`TaskMetrics` 埋点任务创建、结果导出与审批；指标经 actuator 暴露（不新增对外契约）。

### 4.16 审计脱敏、留存与导出（W3-E3）

- `recordAudit` 写入前统一脱敏：手机号/邮箱掩码、敏感键名（password/token/secret 等）值替换；单条 `detail` 上限 16KB，超限截断并标 `truncated=true`。
- `GET /api/audit/export`：仅管理员，CSV 下载，单次固定上限 10000 行；UTF-8 BOM + 中文表头，字段按 RFC 4180 转义；`X-Audit-Export-Rows` 返回行数；成功写 `AUDIT_EXPORTED`（不含正文）。
- 留存脚本 `api/scripts/audit-retention.sh`：默认 dry-run，仅打印 cutoff 与待删计数；`--apply` 必须同时 `--yes`，按 `--batch` 分批删除；密码只经 `MYSQL_PWD`，默认在 `deploy-mysql-1` 容器内执行。操作说明见 [docs/审计留存与导出.md](docs/审计留存与导出.md)。

### 4.17 模型服务商配置（前端可配）

- 管理员在 `/workbench/settings/models` 维护模型服务商：支持 OpenAI 兼容端点（硅基流动、火山方舟、公司网关、本地 vLLM 等）与 DeepSeek 官方直连；API Key 前端录入，经 `INLOE_SECRET_KEY` 派生的 AES-256-GCM 加密后写入 `inloe_model_provider`，页面与接口只返回是否已配置及尾号。
- 生效规则：全局默认（`is_default`）对未指定模型的新任务生效；建任务时可传 `context.modelProviderId` 与 `context.model` 做任务级覆盖，工作台提交表单已提供下拉框与模型名输入。任务覆盖随 `gw_task.model_provider_id/model_name` 持久化，网关重启/多副本接管后仍按原选择执行。
- 网关按租户读取配置（30s 缓存），把启用中的兼容端点合并写入 `$DSH_HOME/profiles/<profile>/cordis.patch.yml` 的 `llm-pi-ai` 生成区；Key 通过子进程环境变量 `INLOE_PROVIDER_KEY_<ID>`（官方为 `DEEPSEEK_API_KEY`）注入，不进入配置文件。数据库不可用时自动退回启动环境变量（`DSH_PROVIDER/DSH_MODEL`），不阻断任务。
- 对外 API（仅 ADMIN）：`GET /api/model-providers`、`PUT /api/model-providers/{providerId}`、`DELETE /api/model-providers/{providerId}`、`POST /api/model-providers/{providerId}/default`、`POST /api/model-providers/test`（请求 `{baseUrl}/models` 验证连通性）。
- 迁移：`db/migrations/20261206_model_settings.sql`（可重复执行，含 `gw_task.model_provider_id/model_name`）；新库由 `db/schema.sql` 直接创建。部署时 `api` 与 `gateway-dsh` 必须注入同一个 `INLOE_SECRET_KEY`（K8s 为 `inloe-gateway-secrets/inloe-secret-key`），未配置时页面会提示且拒绝保存 Key。

### 4.18 组织机构与用户管理（组织级数据权限）

- 权限模型：租户仍是企业边界（跨租户一律拒绝），租户内的查询范围改为“所属组织及其全部下级 + 例外授权组织及其下级”；管理员看整个租户。项目不再是可见性边界，仅作筛选条件。
- `/workbench/settings/orgs`（仅 ADMIN）：树形维护组织，支持新增、改名、换父级、排序、启停、删除；组织编码租户内唯一；物化路径 `path` 一次查出子树，禁止把组织挂到自己的下级。存量账号未绑组织时回退到租户根组织（`ensureRoot` 按租户 ID 哈希生成稳定 ID，不会重复建根）。
- 同页维护组织级数仓凭证（`inloe_org_data_credential`）：每组织一条（公司全称/公司编码/令牌/地址），解析顺序为 组织 → 租户 → 全局；组织级凭证已配置但无效时失败关闭、不回退。令牌 AES-256-GCM 加密存储，页面只显示是否已配置。
- `/workbench/settings/users`（仅 ADMIN）：新建用户（用户名/显示名/初始口令/角色/所属组织），编辑资料、角色与组织，启停账号，重置口令，维护例外授权（多选组织子树）。停用/降级自己会被拒绝；单独切换启停不会清空例外授权。
- 生效范围：任务看板与详情/取消、审批待办与审批动作、审计与导出、企业标注清单、项目与问数（数仓 MCP）查询统一按组织范围过滤；审批人仍不能审批自己创建的任务。
- 组织令牌传播：Java 调网关时带 `x-inloe-org` → 网关任务落 `gw_task.org_id` → 任务级内部令牌（`INLOE_BID_TOKEN`）的 `orgId` 声明 → 工具上下文 → 数仓客户端。内部令牌由网关拉起任务时签发，不写入任务记录或日志。
- 迁移：存量库执行 `db/migrations/20261213_org_permission.sql`（可重复执行：建 `sys_org` / `sys_user_org_grant` / `inloe_org_data_credential`，业务表补 `org_id` 并回填根组织）；新库由 `db/schema.sql` 创建；Docker 测试栈已挂载为 `13-org-permission.sql`。
- 批量初始化组织树：`node api/scripts/import-orgs.mjs --file <组织.csv|组织部门树.xlsx>` 默认只预览；加 `--apply` 写入（`--container/--db/--user` 指定目标，密码读 `MYSQL_PASSWORD`/`MYSQL_ROOT_PASSWORD`）。CSV 支持 UTF-8/GB18030 并补全上级单位与所属公司；OA xlsx 只导入组织节点、跳过部门行；`--clean` 先清掉根组织下旧的数字编码节点再导入。org_id 由租户+编码哈希生成，可重复执行。
- 说明：Java 侧查询已按组织收紧，但数仓内的真实组织隔离仍取决于 zc 侧是否按组织签发令牌/策略；本轮未改 `zc-mcp-gateway`，详见 `docs/待用户决定事项.md`。

## 5. 内部 API

| 接口 | 方法 | 说明 |
| --- | --- | --- |
| /internal/files | POST | 文件接入（须带 `x-inloe-tenant`，归属元数据落盘；POC 用 JSON 承载，生产改对象存储直传） |
| /internal/agent/tasks | POST | 创建任务，`clientRequestId` 幂等 |
| /internal/agent/tasks/{id} | GET | 查询状态、审批、结果 |
| /internal/agent/tasks/{id}/cancel | POST | 取消 |
| /internal/agent/tasks/{id}/approve | POST | 提交审批，`approvalId` 幂等 |
| /internal/agent/sessions/{id} | GET | 会话元信息 |
| /internal/agent/approvals | GET | 审批待办查询（租户必填，可选项目/状态/创建人排除/时间/游标） |
| /healthz | GET | 存活检查：实例 ID、Pod 名、进程数、按状态任务计数、最老排队时长 |
| /metrics | GET | Prometheus 指标文本（不鉴权；存储异常仍 200，注释暴露错误码） |
| /readyz | GET | 就绪检查：恢复完成、MySQL、Redis、进程池、draining |
| /internal/agent/tasks/{id}/events | GET | SSE 事件流，支持 `Last-Event-ID`/`afterSeq`；`format=json&afterSeq=N` 返回补拉快照 |

调用方身份通过 `x-inloe-tenant` 头传递，与请求体 `tenantId` 不一致直接 403。

完整契约见 [docs/openapi.json](docs/openapi.json)，变更规则见 [docs/API-变更规则.md](docs/API-变更规则.md)：OpenAPI 3.0.3，覆盖上述网关内部 API 与 Java `/api/tasks`、`/api/annotations` 对外 API（含错误码、九态枚举、九种事件、SSE 帧格式与请求/响应示例）。契约当前为 v1.1.0（`tender-analysis/v1.1` 附加 checklist 块）：`npm run openapi:check` 是合并前必跑的契约回归，检查路由全覆盖、状态/事件枚举、错误响应统一为 `ErrorResponse`、`$ref` 可解析、示例符合 schema，并含反向用例（删除路由或枚举值必须失败）。

### 5.1 招标解析结果契约（tender-analysis/v1.1）

任务结果是业务结构而不是自由文本，网关在落库前统一归一化（`gateway/src/results/tenderAnalysis.mjs`），模型输出异常不会破坏结果读取：

| 字段 | 说明 |
| --- | --- |
| `schemaVersion` | `tender-analysis/v1.1`（v1 结果仍可读，无 `checklist`） |
| `status` / `summary` | `succeeded` / `failed`；失败时清空业务分区并保留 `errorCode` |
| `overview` | 项目名称、招标人、项目背景、预算/控制价、服务周期、服务地点等 |
| `qualifications[]` | 类别、资格条件、`mandatory`、`disqualifying`、`confidence`、`evidence` |
| `scoring` | 评标办法、`totalScore`、`priceWeight`、`items[]`（分值、评分标准、证据） |
| `keyTerms[]` | 关键商务条款（付款、计价、结算、保修等） |
| `risks[]` | 废标与合规风险：类型、描述、后果；v1.1 可带 `checklistItemId` |
| `clarifications[]` | 需澄清问题及原因 |
| `checklist` | v1.1 可选：`total/covered/missed/notApplicable/unjudged/coverageRate/threshold/needsManualReview` + `findings[]`（逐条 verdict 与证据）；无清单时为 null |
| `promptVersion` | 当前 `bid-review/v5`（有清单时注入条目，旧 v2/v4 结果仍兼容） |

每条业务项都带 `evidence`（`section` 章节、`page` 页码、`quote` 原文摘录，提示词要求 ≤80 字、归一化上限 600 字，只允许来自上传文件原文）与 `confidence`（0–1）。归一化层会把旧版 `clauses` 映射为 `qualifications`、把中文置信度标签换算为数值、截断超长文本；模型漏调提交工具时，从最后一段助手消息解析 JSON 兜底。工作台详情页按分区渲染表格与原文定位，分值合计与声明总分不一致时给出明确提示；非结构化结果仍回退为 JSON 展示。样例截图见 [docs/screenshots/tender-analysis](docs/screenshots/tender-analysis)。

该结构已收进 [docs/openapi.json](docs/openapi.json)：`TenderAnalysis` 及 `TenderOverview`/`TenderEvidence`/`TenderQualification`/`TenderScoring`/`TenderScoreItem`/`TenderKeyTerm`/`TenderRisk`/`TenderClarification`，`TaskDetail` 与 `BusinessTaskDetail` 的 `result` 以 `$ref` 引用；旧 `AgentResult` 标记 deprecated，仅兼容历史数据。`test/openapi.test.mjs` 增加归一化输出与 schema 的形状漂移用例。

真实模型复验（2026-12-05）：Token 算力服务文件用 `deepseek-flash` 完成，输出 3 条资格、15 条关键条款、11 条风险、12 条澄清，并正确指出原文是需求草案、缺评标办法与分值；金隅全民营销文件用 `deepseek-v4-pro` 完成，输出 14 条资格、6 个评分项（技术标 70 + 商务标 30 = 100）、10 条关键条款、10 条风险。同一份金隅文件用 `deepseek-flash` 连续两次在提交结果时返回 `MALFORMED_RESPONSE: tool input is invalid JSON`，属长结构化输出的模型稳定性问题，长文档建议用 `deepseek-v4-pro`。截图：[金隅（v4-pro）](docs/screenshots/tender-analysis/03-jinyu-real-v4-pro.png)、[Token（flash）](docs/screenshots/tender-analysis/04-token-real-flash.png)。

## 6. 状态与事件

九态：`CREATED → AUTHORIZED → QUEUED → RUNNING → (WAITING_APPROVAL → RUNNING) → COMPLETED`，另有 `FAILED / CANCELLED / TIMEOUT` 终态。终态不可迁出，迟到结果被丢弃。

九种事件：`TASK_STATE_CHANGED`、`AGENT_STEP_STARTED/ENDED`、`TOOL_CALL_STARTED/ENDED`、`APPROVAL_REQUIRED/RESOLVED`、`RESULT_READY`、`ERROR_RAISED`。

任务级超时：建任务可传 `context.deadlineAt`（必须是未来时间、距当前不超过 `INLOE_MAX_DEADLINE_MS`，默认 24h），未传则按 `INLOE_TASK_TIMEOUT_MS`（默认 300s）计时。到期后 `QUEUED/RUNNING/WAITING_APPROVAL` 均可转 `TIMEOUT`，在途审批自动拒绝；W2-B1 起每任务独立进程，超时只终止该任务的子进程（排队中的任务直接出队），迟到结果与迟到审批帧被丢弃。

审批超时（W3-G2）：`INLOE_APPROVAL_TIMEOUT_MINUTES`（默认 0 关闭）开启后，进入 `WAITING_APPROVAL` 时记录 `approval_timeout_at = min(timeout_at, requested_at + N分钟)`。到期自动拒绝全部未决审批（`reviewer_id=SYSTEM`、`reason=APPROVAL_TIMEOUT`），任务转 `TIMEOUT`、`error_code=GW_APPROVAL_TIMEOUT`，写 `APPROVAL_RESOLVED` + `ERROR_RAISED` 事件及 `sys_audit_log`（`action=APPROVAL_TIMEOUT`、`actor_type=SYSTEM`）。人工审批与超时并发时首个写入者生效，后到者返回当前状态；重启沿用落库时间，已过期则立即收敛。

配额：租户未终结任务数超过 `INLOE_MAX_ACTIVE_TASKS_PER_TENANT`（默认 4，M0 推荐值）时建任务返回 429 `GW_QUOTA_EXCEEDED`；活跃数按 `gw_task` 非终态计数，多副本口径一致、不翻倍。单任务工具调用超过 `INLOE_MAX_TOOL_CALLS_PER_TASK`（默认 16）时报 `GW_TOOL_QUOTA_EXCEEDED`（网关 ctx 与 DSH 插件树双处计数）。进程池排队超过 `INLOE_DSH_QUEUE_TIMEOUT_MS` 的任务失败并标记 `GW_QUEUE_TIMEOUT`。

## 7. 业务侧与数据库

```bash
# 试点账号口令只放环境变量，不写仓库；未设置的账号会跳过初始化
export INLOE_ADMIN_PASSWORD='<至少10位>'
export INLOE_SUBMITTER_PASSWORD='<至少10位>'
export INLOE_APPROVER_PASSWORD='<至少10位>'

cd api && mvn spring-boot:run            # 8080，需 JDK 17
mysql -u root -p < db/schema.sql         # 30 张表（含组织/授权/数仓凭证）
cd deploy && docker compose up -d        # 容器编排；HTTPS 部署时设 INLOE_SESSION_COOKIE_SECURE=true
```

浏览器访问 `http://127.0.0.1:8080/login` 使用试点账号登录；账号默认 `admin` / `submitter1` / `approver1`（可用 `INLOE_*_USERNAME` 覆盖）。未登录访问 `/api/**` 返回 401，页面请求跳登录页。角色为提交人、审批人、管理员；租户是外层边界，租户内按“所属组织及下级 + 例外授权”限定可见数据（见 4.18），审批人不能审批自己创建的任务，提交人不能审批，管理员可看整个租户。登录失败 5 次锁定 15 分钟，闲置会话 30 分钟、绝对会话 8 小时。登录态用 `GET /api/auth/me` 查询；写操作需带 CSRF 令牌（`GET /api/auth/csrf`）。Java 侧只做业务：权限、任务落库、审批流、审计。不持有提示词、不直连 DSH。

登录后 `/` 是服务端渲染的业务工作台：提交人上传 PDF / Word（.doc/.docx）/ 纯文本招标文件（≤10MB）并建任务，审批人在任务详情页通过/拒绝，创建人或管理员可取消；任务看板按角色收敛（提交人只看自己、审批人看本项目、管理员看本租户），支持数字分页、项目筛选与“全部 / 进行中 / 已完成 / 异常”状态页签；审批人/管理员还可用 `/workbench/approvals` 查看待办、管理员用 `/workbench/audit` 查审计。写操作全部走表单 + CSRF；详情页把 `tender-analysis/v1` 结果渲染为项目概况、资格条件、评分办法、关键条款、风险与澄清分区，每条附原文定位与置信度，非结构化结果回退为 JSON。工作台只是 JSON API 的另一种入口，未新增对外契约。

企业标注清单（W4）：`/api/annotations` 支持清单 CRUD、草稿条目维护、Markdown/CSV 导入导出、版本发布与集团审核、历史版本恢复；ADMIN 可写、ADMIN/APPROVER 可读，动作写审计。建任务时 Java 按“显式 `checklistProfileId/version` > 租户默认清单”解析已发布快照写入 `context.checklist`，客户端传入的清单会被覆盖；`bid_task` 记录 `checklist_profile_id/checklist_version`，结果按快照计算覆盖率（阈值 0.9，未达标置 `needsManualReview`，不阻断）。设计与接口见 [docs/PRD-企业标注维护.md](docs/PRD-企业标注维护.md)。

## 8. 与设计文档的对应

| 文档章节 | 落地位置 |
| --- | --- |
| 4.2 内部 API 契约 | docs/openapi.json + gateway/src/server.mjs |
| 4.4 任务状态机 | gateway/src/stateMachine.mjs + tasks.mjs |
| 4.5 事件流 | gateway/src/events.mjs |
| 4.7 审批回合 | server.mjs `awaitApproval` + approve 路由 |
| 5.4 权限六步 | gateway/src/auth.mjs + 工具侧二次校验 |
| 6.3 插件原则 | plugins/inloe-demo-plugin/src/index.mjs + plugins/inloe-dsh-plugin/src/index.mjs（DSH 插件树） |
| 7 数据库 | db/schema.sql |
| 12.3 POC 链路 | gateway/scripts/e2e.mjs |

## 9. 测试与验收

```bash
# Java 业务侧（Spring Boot + JUnit 5 / MockMvc）
cd api && mvn test                # 当前 366 个用例：0 失败、4 跳过（MinIO/外部依赖门控）
mvn -o -q -DskipTests package     # 产出可部署 jar（测试栈与镜像使用）

# 网关（零依赖 node:test）
cd ../gateway
npm test                          # 契约、状态机、超时/配额、多副本、事件回放、OpenAPI 漂移
npm run openapi:check             # 契约回归，合并前必跑
npm run e2e                       # UDS 端到端；npm run e2e:tcp 走 TCP 回环
```

- 工作台回归：`WorkbenchControllerTest` 覆盖看板无状态筛选（回归 NPE）、筛选参数进入分页链接、页签分组、待办/审计页权限等；看板 v0.2 改版另用 Playwright 在 8082 测试栈实测登录 → 看板 → 状态页签 → 建任务表单，校验表头、页签、分页与行内“查看”链接，页面无报错。
- 容器化链路：已用 docker compose 起 MySQL/Redis/网关/Java 四容器，建表、健康检查、跨容器 SSE 与审批链路实测通过；`deploy/Dockerfile.gateway-dsh` 构建为 `inloe-gateway-dsh:test` 后通过 `gateway/scripts/e2e-remote.mjs` 跑完真实 DSH 的 COMPLETED 全链路。
- Session 恢复：同一 sessionId 跨进程复用已实测，新进程 `session/resume` 后可复述前序对话（`gateway/scripts/probe-resume.mjs`）。
- 压测与演练记录见 [docs/W2-压测报告.md](docs/W2-压测报告.md)、[docs/W2-C3-演练报告.md](docs/W2-C3-演练报告.md) 与 [docs/POC-验证报告.md](docs/POC-验证报告.md)。

## 10. 已知限制

- **状态与事件外置**：`INLOE_STATE_STORE=mysql` 已落任务、审批、结果和事件；SSE 断线重连按 `Last-Event-ID`/`afterSeq` 从 `gw_task_event` 补拉，终态后仍可回放。多副本需配 `INLOE_REDIS_URL`，Redis 只做实时通知、不存事实；未配 Redis 时单副本仍可正常回放，跨副本实时推送不可用。
- **重启恢复**：默认在启动时收敛未终结任务（见 4.2）。`RUNNING` 任务不自动续跑，转 `FAILED`（`GW_RECOVERED_ORPHAN`）；待审批任务在 `INLOE_APPROVAL_TIMEOUT_MINUTES` 关闭时同样转 `FAILED`，开启时沿用落库审批超时时间继续等待并在到期时转 `TIMEOUT/GW_APPROVAL_TIMEOUT`；`QUEUED` 会重新入队并沿用原截止时间。每任务独立 DSH 进程，正常结束/失败/取消都会退出；网关被强杀时子进程可能成为孤儿，需按执行记录中的 pid 人工清理（进程组级回收留待后续）；多副本滚动发布须只让一个副本开启恢复扫描（`INLOE_RECOVER_ON_START=0` 关闭其余副本）。
- **模型凭据**：有效 `sk-` key 下真实轮次已端到端跑通（审批→COMPLETED 约 15~30s）；最新复验直接上传 PDF/Word，经 Java/Tika 抽取后注入，模型仅依据注入的原文作答。无 key 时轮次以 `no API key` 失败、任务转 FAILED（不再悬挂）。`DEEPSEEK_API_KEY` 只通过网关进程环境变量注入；本机 key 位于 DSH Desktop 的 `~/.dsh/.credentials.yaml`，POC 的 `DSH_HOME` 不复用该目录，启动网关时需从该文件取值导出（不复制文件、不写入仓库）。`tender-analysis` 结果契约与 `bid-review` 提示词已完成真实模型复验，长文档建议 `deepseek-v4-pro`（`deepseek-flash` 在长结构化输出时可能返回畸形工具参数 JSON，见 5.1）。
- **解析质量**：mock 运行时用启发式规则生成结构，只用于打通链路与校验渲染，条款/分值抽取精度不代表真实模型水平；真实模型已跑通两份真实文件，人工标注基线与召回率/准确率统计仍待补。
- **插件树挂载**：已把 `plugins/inloe-dsh-plugin` 注册进 sdk profile（patch 层 insert 本地路径），真实轮次由模型直接调用 `inloe_project_query` / `inloe_result_submit`；T3 工具经 `approval/request` 回到客户端，`allowed-once` 后结果落盘 `INLOE_RESULT_ROOT/<taskId>.json`。
- **真实工具事件**：DSH `tool/call`、`tool/result` 已映射为 `TOOL_CALL_STARTED/ENDED` 并累加任务 `toolCallCount`；配额仍由插件树按 `INLOE_MAX_TOOL_CALLS_PER_TASK` 拒绝超限调用。
- **agent profile**：已用 profile patch 关闭 bash/pwsh/fs/web 等通用工具（`deploy/cordis.patch.sdk.yml`），仅保留业务白名单与只读 `working_directory`；提示词已版本化（`gateway/src/prompts/bid-review.mjs`，当前 `bid-review/v5` 输出 `tender-analysis/v1.1`，结果携带 `promptVersion`）。
- **文件沙箱**：DSH 自身 `sandbox-policy` 默认 `read-only`（纵深防御）；INLOE 工具走独立围栏——建任务时校验并落 `INLOE_SCOPE_ROOT/<taskId>.json` 白名单，工具按 `sess_<taskId>` 读取 scope，只允许存储根下的直接子文件，拒绝绝对路径/`..`/子目录/符号链接，读限 10MB、写限 1MB，结果原子写。相关环境变量：`INLOE_SCOPE_ROOT`、`INLOE_MAX_DOCUMENT_BYTES`、`INLOE_MAX_RESULT_BYTES`。
- **超时后轮次终止**：DSH 0.2.2-rc.5 没有 `session/cancel`。W2-B1 起每任务独立进程，中止时直接关闭该任务的子进程（`SIGTERM`，3s 未退出 `SIGKILL`），真正停止模型轮次，不影响其他任务。
- **上传归属**：上传必须携带 `x-inloe-tenant`，归属元数据落 `INLOE_FILE_OWNER_ROOT`（默认 `data/file-owners`）；建任务时校验 fileId 归属租户与任务租户一致，跨租户引用或缺失归属元数据一律 403 `GW_FILE_FORBIDDEN`。文件尚未绑定项目，生产建议改对象存储直传并在 ACL 中绑定租户+项目。
- **工作台上传**：POC 工作台接收 PDF、Word（.doc/.docx）和 UTF-8 文本（≤10MB），由 Java 用 Apache Tika 抽取纯文本后转交网关 `/internal/files`；扫描件不内置 OCR，抽取为空时提示改用含可复制文本的文件。模型提示词只注入原文前 256KB（`INLOE_PROMPT_DOC_BYTES`），超出部分显式标注截断。生产按 W4 改对象存储直传，并补病毒扫描、OCR 与内容合规。
- **Java 侧**：已验证 `mvn package`、启动、`/actuator/health` 与经 Java 的完整审批链路；MySQL 落库已启用（任务/事件/审批/审计，终态后补拉 `RESULT_READY`）。工作台链路（登录 → 上传 → 建任务 → 审批 → 结果）已用 mock 网关实测通过。