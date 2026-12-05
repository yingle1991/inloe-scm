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
├── deploy/                   Docker Compose、Dockerfile 与 k8s/ 双副本骨架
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
npm test          # 83 项通过；MySQL/Redis 集成用例默认跳过（总计 95）
# MySQL/事件用例（可选）：INLOE_TEST_MYSQL=1 INLOE_DB_PASSWORD=... node --test test/persistence.test.mjs test/event-replay.test.mjs
# 再加 Redis 跨副本：INLOE_TEST_REDIS_URL=redis://127.0.0.1:6379 ...
npm run e2e       # 端到端链路（UDS）：上传 → 建任务 → SSE → 审批 → 结果
npm run e2e:tcp   # 同上，走 TCP 回环（本机/生产形态）
npm start         # 启动网关，默认 8090
```

E2E 默认使用 Unix Domain Socket，兼容 TCP 回环被隔离的环境；`npm run e2e:tcp` 走 TCP 回环，两条链路都经过真实 http.Server 与 SSE。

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
- `WAITING_APPROVAL`：未决审批由 `system` 自动拒绝，任务转 `FAILED`（`GW_RECOVERED_ORPHAN`）；需要时由用户新建任务。
- 遗留 `gw_task_execution` 未关闭记录按异常退出关闭（`exit_code=-1`）；`INLOE_RESULT_ROOT` 下原子写残留的 `.<name>.<pid>.<hex>.tmp` 会被清理。

恢复动作写 `TASK_STATE_CHANGED`（重新入队，`reason=GATEWAY_RESTART_REQUEUED`）或 `ERROR_RAISED`，可经 SSE/`format=json` 回放。

### 4.3 多副本（W2-C1）

`gw_task` 记录 `owner_instance_id` / `owner_heartbeat_at`。副本创建或接管任务时原子认领，运行期间按 `INLOE_OWNER_LEASE_MS`（默认 30s）心跳续约；启动恢复与周期扫描只接管无主或心跳过期的任务，心跳新鲜的远端任务直接跳过，因此两个副本可以同时开启恢复而不会互抢。

审批/取消可落在任意副本：状态、审批与事件先写 MySQL，再由 `gw:control` 控制频道通知任务持有副本，唤醒其本地审批等待或终止其 DSH 子进程。SSE 仍由 Redis 任务频道触发、按 `seq` 从 MySQL 回放，断线重连无空洞。

- `/readyz`：检查恢复完成、MySQL、Redis 与进程池；`SIGTERM` 先置 draining，就绪立即失败，再关闭监听与运行进程。
- `/healthz`：返回 `instanceId`、Pod 名、运行时进程数（active/queued/max）与存储模式。
- `deploy/k8s/gateway.yaml`：2 副本 Deployment、Service、ConfigMap、Secret 引用、PDB、readiness/liveness 与滚动更新策略；`data` 卷需 ReadWriteMany。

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
| /healthz | GET | 存活检查：实例 ID、Pod 名、进程数 |
| /readyz | GET | 就绪检查：恢复完成、MySQL、Redis、进程池、draining |
| /internal/agent/tasks/{id}/events | GET | SSE 事件流，支持 `Last-Event-ID`/`afterSeq`；`format=json&afterSeq=N` 返回补拉快照 |

调用方身份通过 `x-inloe-tenant` 头传递，与请求体 `tenantId` 不一致直接 403。

完整契约见 [docs/openapi.json](docs/openapi.json)：OpenAPI 3.0.3，覆盖上述网关内部 API 与 Java `/api/tasks` 对外 API（含错误码、九态枚举、九种事件、SSE 帧格式与请求/响应示例）。`npm test` 内含契约漂移检查：路由覆盖、状态/事件枚举、`$ref` 可解析、示例符合 schema。

## 6. 状态与事件

九态：`CREATED → AUTHORIZED → QUEUED → RUNNING → (WAITING_APPROVAL → RUNNING) → COMPLETED`，另有 `FAILED / CANCELLED / TIMEOUT` 终态。终态不可迁出，迟到结果被丢弃。

九种事件：`TASK_STATE_CHANGED`、`AGENT_STEP_STARTED/ENDED`、`TOOL_CALL_STARTED/ENDED`、`APPROVAL_REQUIRED/RESOLVED`、`RESULT_READY`、`ERROR_RAISED`。

任务级超时：建任务可传 `context.deadlineAt`（必须是未来时间、距当前不超过 `INLOE_MAX_DEADLINE_MS`，默认 24h），未传则按 `INLOE_TASK_TIMEOUT_MS`（默认 300s）计时。到期后 `QUEUED/RUNNING/WAITING_APPROVAL` 均可转 `TIMEOUT`，在途审批自动拒绝；W2-B1 起每任务独立进程，超时只终止该任务的子进程（排队中的任务直接出队），迟到结果与迟到审批帧被丢弃。

配额：租户未终结任务数超过 `INLOE_MAX_ACTIVE_TASKS_PER_TENANT`（默认 4，M0 推荐值）时建任务返回 429 `GW_QUOTA_EXCEEDED`；活跃数按 `gw_task` 非终态计数，多副本口径一致、不翻倍。单任务工具调用超过 `INLOE_MAX_TOOL_CALLS_PER_TASK`（默认 16）时报 `GW_TOOL_QUOTA_EXCEEDED`（网关 ctx 与 DSH 插件树双处计数）。进程池排队超过 `INLOE_DSH_QUEUE_TIMEOUT_MS` 的任务失败并标记 `GW_QUEUE_TIMEOUT`。

## 7. 业务侧与数据库

```bash
# 试点账号口令只放环境变量，不写仓库；未设置的账号会跳过初始化
export INLOE_ADMIN_PASSWORD='<至少10位>'
export INLOE_SUBMITTER_PASSWORD='<至少10位>'
export INLOE_APPROVER_PASSWORD='<至少10位>'

cd api && mvn spring-boot:run            # 8080，需 JDK 17
mysql -u root -p < db/schema.sql         # 11 张 POC 表
cd deploy && docker compose up -d        # 容器编排；HTTPS 部署时设 INLOE_SESSION_COOKIE_SECURE=true
```

浏览器访问 `http://127.0.0.1:8080/login` 使用试点账号登录；账号默认 `admin` / `submitter1` / `approver1`（可用 `INLOE_*_USERNAME` 覆盖）。未登录访问 `/api/**` 返回 401，页面请求跳登录页。角色为提交人、审批人、管理员；提交人只能操作本项目任务，审批人不能审批自己创建的任务，管理员可跨项目但不跨租户。登录失败 5 次锁定 15 分钟，闲置会话 30 分钟、绝对会话 8 小时。登录态用 `GET /api/auth/me` 查询；写操作需带 CSRF 令牌（`GET /api/auth/csrf`）。Java 侧只做业务：权限、任务落库、审批流、审计。不持有提示词、不直连 DSH。

登录后 `/` 是服务端渲染的业务工作台：提交人上传 PDF / Word（.doc/.docx）/ 纯文本招标文件（≤10MB）并建任务，审批人在任务详情页通过/拒绝，创建人或管理员可取消；任务看板按角色收敛（提交人只看自己、审批人看本项目、管理员看本租户）。写操作全部走表单 + CSRF，结果以格式化 JSON 展示。工作台只是 JSON API 的另一种入口，未新增对外契约。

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

## 9. 已知限制

- **状态与事件外置**：`INLOE_STATE_STORE=mysql` 已落任务、审批、结果和事件；SSE 断线重连按 `Last-Event-ID`/`afterSeq` 从 `gw_task_event` 补拉，终态后仍可回放。多副本需配 `INLOE_REDIS_URL`，Redis 只做实时通知、不存事实；未配 Redis 时单副本仍可正常回放，跨副本实时推送不可用。
- **重启恢复**：默认在启动时收敛未终结任务（见 4.2）。`RUNNING`/待审批任务不会自动续跑，统一转 `FAILED`（`GW_RECOVERED_ORPHAN`），需要重跑时新建任务；`QUEUED` 会重新入队并沿用原截止时间。每任务独立 DSH 进程，正常结束/失败/取消都会退出；网关被强杀时子进程可能成为孤儿，需按执行记录中的 pid 人工清理（进程组级回收留待后续）；多副本滚动发布须只让一个副本开启恢复扫描（`INLOE_RECOVER_ON_START=0` 关闭其余副本）。
- **模型凭据**：有效 `sk-` key 下真实轮次已端到端跑通（deepseek-flash，审批→COMPLETED 约 15~20s）；最新复验直接上传 PDF，经 Java/Tika 抽取后注入，模型仅依据注入的原文作答。无 key 时轮次以 `no API key` 失败、任务转 FAILED（不再悬挂）。
- **插件树挂载**：已把 `plugins/inloe-dsh-plugin` 注册进 sdk profile（patch 层 insert 本地路径），真实轮次由模型直接调用 `inloe_project_query` / `inloe_result_submit`；T3 工具经 `approval/request` 回到客户端，`allowed-once` 后结果落盘 `INLOE_RESULT_ROOT/<taskId>.json`。
- **真实工具事件**：DSH `tool/call`、`tool/result` 已映射为 `TOOL_CALL_STARTED/ENDED` 并累加任务 `toolCallCount`；配额仍由插件树按 `INLOE_MAX_TOOL_CALLS_PER_TASK` 拒绝超限调用。
- **agent profile**：已用 profile patch 关闭 bash/pwsh/fs/web 等通用工具（`deploy/cordis.patch.sdk.yml`），仅保留业务白名单与只读 `working_directory`；提示词已版本化（`gateway/src/prompts/bid-review.mjs`，`bid-review/v1`，结果携带 `promptVersion`）。
- **文件沙箱**：DSH 自身 `sandbox-policy` 默认 `read-only`（纵深防御）；INLOE 工具走独立围栏——建任务时校验并落 `INLOE_SCOPE_ROOT/<taskId>.json` 白名单，工具按 `sess_<taskId>` 读取 scope，只允许存储根下的直接子文件，拒绝绝对路径/`..`/子目录/符号链接，读限 10MB、写限 1MB，结果原子写。相关环境变量：`INLOE_SCOPE_ROOT`、`INLOE_MAX_DOCUMENT_BYTES`、`INLOE_MAX_RESULT_BYTES`。
- **超时后轮次终止**：DSH 0.2.2-rc.5 没有 `session/cancel`。W2-B1 起每任务独立进程，中止时直接关闭该任务的子进程（`SIGTERM`，3s 未退出 `SIGKILL`），真正停止模型轮次，不影响其他任务。
- **上传归属**：上传必须携带 `x-inloe-tenant`，归属元数据落 `INLOE_FILE_OWNER_ROOT`（默认 `data/file-owners`）；建任务时校验 fileId 归属租户与任务租户一致，跨租户引用或缺失归属元数据一律 403 `GW_FILE_FORBIDDEN`。文件尚未绑定项目，生产建议改对象存储直传并在 ACL 中绑定租户+项目。
- **工作台上传**：POC 工作台接收 PDF、Word（.doc/.docx）和 UTF-8 文本（≤10MB），由 Java 用 Apache Tika 抽取纯文本后转交网关 `/internal/files`；扫描件不内置 OCR，抽取为空时提示改用含可复制文本的文件。模型提示词只注入原文前 256KB（`INLOE_PROMPT_DOC_BYTES`），超出部分显式标注截断。生产按 W4 改对象存储直传，并补病毒扫描、OCR 与内容合规。
- **Java 侧**：已验证 `mvn package`、启动、`/actuator/health` 与经 Java 的完整审批链路；MySQL 落库已启用（任务/事件/审批/审计，终态后补拉 `RESULT_READY`）。工作台链路（登录 → 上传 → 建任务 → 审批 → 结果）已用 mock 网关实测通过。
- **容器编排**：已用 docker compose 起 MySQL/Redis/网关/Java 四容器，建表、健康检查、跨容器 SSE 与审批链路均实测通过（验证时 api 镜像用本机 JDK17 基座装载已构建 jar，仓库 Dockerfile 未改）。
- **Session 恢复**：同一 sessionId 跨进程复用已实测；新进程 `session/resume` 后可复述前序对话（`gateway/scripts/probe-resume.mjs`）。
- **镜像构建**：`deploy/Dockerfile.gateway-dsh`（node:24-slim + 官方 DSH + profile patch）已构建为 `inloe-gateway-dsh:test` 并通过容器化 E2E（`gateway/scripts/e2e-remote.mjs`：COMPLETED、2 条条款、`promptVersion=bid-review/v1`）。