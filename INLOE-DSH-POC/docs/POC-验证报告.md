# POC 验证报告

对应《V2.0 技术架构与实施设计》第 12 章。本报告只记录**实际执行过**的结果，未执行的项目明确标注。

## 1. 环境

| 项目 | 实测值 |
| --- | --- |
| 操作系统 | Linux（隔离沙箱，无 GUI） |
| Node（系统） | v18.19.1 |
| Node（DSH 运行时） | v24.9.0（官方二进制，临时目录，未进持久层） |
| npm | 9.2.0 |
| DSH | @deepseek-ai/dsh 0.2.2-rc.5（engines: node >= 24.9.0） |
| Cordis | 4.1.0 |
| JDK | 有 java 运行时，**无 javac、无 mvn** |
| Docker / MySQL | 均未安装 |
| TCP 回环 | 被隔离（`curl 127.0.0.1` 返回 000） |
| Unix Domain Socket | 可用（实测 200） |

环境层面有两个坑，已解决并记录：DSH 要求 Node ≥ 24.9.0，低于此版本二进制**静默退出不报错**；arm64 需要额外补装平台原生绑定，否则启动即报 native binding 缺失（Linux 补 `node-addon-require-builtin-linux-arm64-gnu`；macOS 见 1.1）。

### 1.1 本机复验环境（2026-12-04，macOS arm64）

| 项目 | 实测值 |
| --- | --- |
| 操作系统 | macOS 27.2，arm64 |
| Node | v24.14.1 |
| DSH | 0.2.2-rc.5（macOS 可运行，见 H 项） |
| JDK | Temurin 17.0.21.1（直装到 ~/Library/Java/JavaVirtualMachines） |
| Maven | 3.9.16（直装，阿里云镜像拉依赖） |
| MySQL | 通过 Docker 起 mysql:8.0 实测 |
| Docker | 29.4.3，守护进程已启动并完成 compose 验证 |
| TCP 回环 | 可用（上次沙箱环境不可用，本次已补验 TCP 形态） |

## 2. 实测结果

| 编号 | 验证项 | 方法 | 结果 |
| --- | --- | --- | --- |
| A | DSH 可运行 | `dsh --version` | 通过，输出 `0.2.2-rc.5` |
| B | SDK 形态是 stdio JSON-RPC | `dsh --profile sdk --help` | 通过，官方帮助原文 "Serve DeepSeek Harness SDK clients over stdio JSON-RPC" |
| C | stdio 帧通道成立 | 向 stdin 写 initialize 帧，读 stdout | 通过，收到标准 JSON-RPC 错误帧（说明通道正常，仅参数不足） |
| D | initialize 参数形态 | 四种参数组合探测 | 部分：`cwd` 被接受；缺 provider 时报 `no adapter registered`；无凭据无法继续 |
| E | 网关契约测试 | `node --test test/` | 通过，9/9，exit 0 |
| F | 端到端链路 | `node scripts/e2e.mjs` | 通过，PASS |
| G | 事件 seq 连续性 | 测试内 `assertSeqContinuous` + E2E 事件序列 | 通过，1..25 连续无断链 |
| H | 审批往返 | 任务转 WAITING_APPROVAL → approve → 继续执行 | 通过 |
| I | 幂等 | 同 clientRequestId / 同 approvalId 重复提交 | 通过，`replayed: true` 且任务不重复推进 |
| J | 边界拒绝 | 跨租户 / 越项目 / 白名单外工具 | 通过，403 / 403 / 400，错误码与文档一致 |
| K | 失败路径 | 文件缺失 | 通过，任务转 FAILED 且产生 ERROR_RAISED |
| L | 终态保护 | 取消后迟到结果 | 通过，结果被丢弃，不触发非法迁移 |
| M | provider 名约束 | 源码核对 + 两种取值实测 | 通过：`deepseek` → `no adapter registered`；`deepseek-official` → initialize 成功返回 serverInfo |
| N | 凭据通路是否打通 | 带 `DEEPSEEK_API_KEY=sk-test` 启动会话 | 通过：stderr 输出 `model listing from https://api.deepseek.com/models failed (HTTP 401)`，证明 key 已被读取且请求已发出 |
| O | 真实方法名与审批帧 | 源码 + 双帧实测 | 客户端方法 `initialize/session/prompt/session/query/session/resume/session/wait/shutdown`；通知 `session.event`、`session.status`；审批为服务端请求 `approval/request`，取值 `allowed-once/rejected/cancelled` |
| P | 会话跨进程持久化 | 同一 sessionId 在第二次启动时重放 | 通过：返回 `session "sess_probe" already exists`，说明会话已落盘并被复用 |
| Q | Node 24 下契约测试 | `npm test`（修正脚本后） | 通过，8/8；原 `node --test test/` 在 Node 24 把目录当模块入口，已改为 `test/*.test.mjs` |
| R | TCP 回环 E2E | `npm run e2e:tcp` | 通过，链路与 UDS 完全一致（25 事件、审批、幂等复验） |
| S | TCP 形态 SSE | `curl -N` 直连网关 `/events` | 通过，逐帧流式输出，`: connected` 注释帧正常 |
| T | Last-Event-ID 续传（TCP） | 带 `Last-Event-ID: ..._000010` 重连 | 通过，从 seq 11 起补发，无断链 |
| U | macOS 原生绑定 | 安装 darwin 版 require-builtin / system 两个包 | 通过：`dsh --version`、握手探针与真实轮次均可启动 |
| V | DSH 真实会话生命周期 | `INLOE_RUNTIME=dsh` 跑任务 | 通过：`turn/start` 收到（seq 4），无凭据时轮次以 `no API key` 结束，任务转 FAILED 并产生 ERROR_RAISED（失败原因原样上报）。2026-12-04 注入 `sk-` 形态官方 key 后模型目录列出 2 个模型，真实轮次完整跑通（见 AC） |
| W | Java 编译与启动 | `mvn package` + `java -jar` | 通过，BUILD SUCCESS；`/actuator/health` 返回 `{"status":"UP"}` |
| X | Java → 网关全链路 | 经 `/api/tasks` 建任务 → 审批 → 查询 | 通过：QUEUED → WAITING_APPROVAL → COMPLETED，结果含 4 条条款 |
| Y | Java 错误码透传 | 跨租户请求经 Java 转发 | 通过：返回 403 `GW_TENANT_MISMATCH`；任务不存在返回 404 `GW_TASK_NOT_FOUND`（修复前均被吞成 500） |
| Z | MySQL 建表 | compose 起 mysql:8.0，挂载 `db/schema.sql` 初始化 | 通过：10 张表全部创建，`sys_tenant` / `bid_project` 种子各 1 行 |
| AA | compose 跨容器全链路 | mysql+redis+gateway+api 四容器 | 通过：宿主机上传 → Java 容器建任务 → 网关容器 SSE（16 事件）→ 审批 → COMPLETED（25 事件、4 条条款），卷内文件读写一致 |
| AB | 容器健康检查 | compose healthcheck | 通过：mysql/redis/gateway 均 healthy，api `/actuator/health` 为 `UP` |
| AC | 真实模型端到端闭环 | 有效 `sk-` key + `INLOE_RUNTIME=dsh`（deepseek-flash） | 通过：上传招标文件片段 → 建任务 → 审批 → 轮次结束 → COMPLETED（约 15~20s）。模型按提示仅依据注入的原文作答，正确识别资格条件 1 条（第 2.1 条 市政公用工程施工总承包一级资质），并将 3.1 智慧水务对接（8 分）归为评分因素而非资格条件；全文检索确认未访问工作区其他文件（引用旧样例/README 计数为 0） |
| AD | DSH 插件树挂载 | sdk profile patch 层 insert 本地路径插件，真实轮次 | 通过：`plugins/inloe-dsh-plugin` 在 `--profile sdk` 下加载，`inloe_project_query` / `inloe_document_parse` / `inloe_result_submit` 三条工具注册成功；真实轮次 `tool/call` 事件确认模型直接调用插件工具（不再是网关进程内实现），工具结果原样返回 |
| AE | T3 审批与结果落盘 | 插件内 `ctx.approval.request` + SDK 客户端应答 | 通过：`inloe_result_submit` 触发 `approval/request` 通知，应答 `allowed-once` 后结果写入 `INLOE_RESULT_ROOT/<taskId>.json`，文件内容与模型提交一致（`status/summary/clauses`） |
| AF | 受限 agent profile | patch 层关闭 `tool-bash/pwsh/fs/fs-search/web` 后复跑 | 通过：模型明确表示"没有 shell 工具"，自定义工具仍可见可调用；仅剩只读 `working_directory` 等无害工具 |
| AG | 网关真实任务全链路（插件树提交） | `INLOE_RUNTIME=dsh` + Java `/api/tasks` 建任务 → 模型调用 `inloe_result_submit` → 审批 → 结果读回 | 通过：任务 COMPLETED，`bid_task.result_json` 中 `clauses` 长度为 1（2.1 条资质要求），16 事件含 `RESULT_READY`，审批行 `APPROVE` 落库；结果文件由插件写入 `INLOE_RESULT_ROOT/<taskId>.json` |
| AH | 会话恢复（session/resume） | 新进程 `session/resume` 恢复历史会话后追问上一条要求 | 通过：模型准确复述上一轮用户消息（"只回复两个字：收到。不要调用任何工具。"），回放事件含完整 user/assistant 消息；脚本 `gateway/scripts/probe-resume.mjs` |
| AI | 提示词版本化 | 模板抽到 `gateway/src/prompts/bid-review.mjs`（`bid-review/v1`），结果落盘前补齐 `promptVersion` | 通过：网关测试 8/8；`#buildPrompt` 统一走 `buildBidReviewPrompt`，`ctx.setResult` 前写入 `promptVersion` |
| AJ | gateway-dsh 镜像与容器化 E2E | `docker build -f deploy/Dockerfile.gateway-dsh`（node:24-slim + DSH 0.2.2-rc.5 + 内置 profile patch）→ 起容器 → `probe-dsh` 握手 → `scripts/e2e-remote.mjs` 全链路 | 通过：镜像构建成功（2.39GB）；容器内模型目录列出 2 个模型；E2E 任务 COMPLETED，`clauses` 2 条、`promptVersion=bid-review/v1`、16 事件含 `RESULT_READY`，脚本结论 PASS |
| AK | 文件沙箱策略 | 建任务时校验文件并落 scope 白名单；工具按 `sess_<taskId>` 取 scope，只允许根目录直接子文件，拒绝绝对路径/`..`/子目录/符号链接，读限 10MB/写限 1MB/结果原子写；DSH `sandbox-policy` 默认 `read-only` | 通过：`test/*.test.mjs` 42/42（12 项沙箱专项：跨项目/租户、白名单外文件、符号链接、超限、非法任务 ID、未审批写入等）；mock E2E、真实模型本地链路与容器 E2E 均 PASS（沙箱生效后结果仍正常落盘读回） |
| AL | 任务级超时 | `context.deadlineAt`（须晚于当前、上限 `INLOE_MAX_DEADLINE_MS`，默认 24h）或 `INLOE_TASK_TIMEOUT_MS`（默认 300s）；QUEUED/RUNNING/WAITING_APPROVAL 到期转 TIMEOUT，发 `ERROR_RAISED(GW_TASK_TIMEOUT)`；在途审批自动拒绝；只中止对应会话的 `session/wait`，同进程其他任务不受影响；迟到结果与迟到审批帧均丢弃（W2-B1 起改为终止所属进程，见 AU） | 通过：超时/竞态/审批等待中超时 3 项测试；本地与容器真实模型跑 3s 截止任务均转 TIMEOUT（`errorCode=GW_TASK_TIMEOUT`），同一容器内后续任务正常 COMPLETED |
| AM | 配额 | 租户活跃任务上限 `INLOE_MAX_ACTIVE_TASKS_PER_TENANT`（默认 8，超限 429 `GW_QUOTA_EXCEEDED`）；每任务工具调用上限 `INLOE_MAX_TOOL_CALLS_PER_TASK`（默认 16，网关 ctx 与 DSH 插件树 WeakMap 双处计数，超限 `GW_TOOL_QUOTA_EXCEEDED`） | 通过：配额 2 项测试（429 拒建、工具超限任务 FAILED 且事件带错误码）；终态任务释放额度 |
| AN | OpenAPI 契约 | `docs/openapi.json`（OpenAPI 3.0.3）：网关 8 个内部接口 + Java 4 个对外接口，含九态/九事件枚举、错误码、SSE 帧格式、请求响应示例；Java 建任务补 `context.deadlineAt` 与网关对齐 | 通过：swagger-cli 校验 `valid`；`test/openapi.test.mjs` 5 项漂移检查（路由全覆盖、枚举与实现一致、`$ref` 可解析、路径参数、示例符合 schema），全套测试 42/42；Java `mvn package` 通过 |
| AO | 上传文件租户归属 | 上传必须带 `x-inloe-tenant`；归属元数据落 `INLOE_FILE_OWNER_ROOT`（默认 `data/file-owners`），与内容分离；建任务校验每个 fileId 归属租户与任务租户一致；缺失/损坏元数据 fail closed | 通过：新增 4 项测试（缺租户头 403、请求体租户不一致 403、跨租户引用 403 `GW_FILE_FORBIDDEN`、无归属元数据存量文件 403）；OpenAPI 同步补 `security`、403 与错误码；全套 42/42 |
| AP | 超时/取消补偿 | 会话一建立即登记 sessionRef，超时/取消可立即生效；中止时关闭会话，丢弃迟到事件/审批/结果；进程内无其他活跃任务时终止 DSH 进程以停止模型轮次（`INLOE_DSH_ABORT_REAP=never` 可关闭）；多任务时只中止目标会话，不误杀同进程其他任务；后续任务自动拉起新进程（W2-B1 起改为每任务独立进程，见 AU） | 通过：新增 3 项测试（单任务超时后进程回收且迟到帧不进入事件流、双任务只中止目标会话、`never` 策略保留进程但仍丢帧）；全套 42/42；mock E2E PASS |
| AQ | 任务状态 MySQL 仓储（W2-A2） | `INLOE_STATE_STORE=mysql` 切换 `MySqlTaskRepository`；任务/审批/结果落 `gw_task`、`gw_task_approval`；状态迁移行锁 + `version` 乐观锁；`clientRequestId` 唯一键幂等 | 通过：`node --test test/persistence.test.mjs`（幂等建任务、并发迁移单赢家、审批/结果落库、新仓储实例恢复）；MySQL 模式 E2E 完成 QUEUED → WAITING_APPROVAL → COMPLETED，25 事件、5 条条款、幂等复验 `replayed=true`；默认内存模式回归 42 通过 + 1 项 MySQL 用例跳过 |
| AR | 事件持久化、SSE 断点补拉与跨副本广播（W2-A3） | `gw_task_event` 作为事实源，状态/审批/结果与事件同事务写入；事务内锁任务行分配 seq；SSE 支持 `Last-Event-ID`/`afterSeq` 从 MySQL 回放；Redis `gw:task:{id}` 只广播 eventId，订阅方按 seq 游标补拉；新增 `test/event-replay.test.mjs` | 通过：默认回归 46 通过 + 4 跳过；MySQL 事件事实源用例跨仓储实例回放 seq 连续；临时 Redis 容器下两网关共享 MySQL/Redis 双向 SSE 全量收到；MySQL 模式 E2E 25 事件、`RESULT_READY` 可回放，测试数据已清理 |
| AS | 启动恢复、超时与审批状态重建（W2-A4） | 启动扫描 `AUTHORIZED/QUEUED/RUNNING/WAITING_APPROVAL`：未过期待办重新入队并重建超时定时器，已过期转 `TIMEOUT`；`RUNNING` 与待审批任务明确转 `FAILED`（`GW_RECOVERED_ORPHAN`），未决审批由系统拒绝；`gw_task_execution` 遗留记录按异常退出关闭；结果目录残留 `.tmp` 清理；`INLOE_RECOVER_ON_START=0` 可关闭 | 通过：`test/recovery.test.mjs` 2 项 + MySQL 仓储扫描/执行记录用例；真实进程验证 kill -9 后重启，原 RUNNING 任务转 `FAILED/GW_RECOVERED_ORPHAN`、执行记录 `exit_code=-1`；四状态播种重启：QUEUED 重新入队并完成审批闭环、过期 QUEUED 转 `TIMEOUT`、RUNNING/待审批转 `FAILED`，恢复事件均可回放；测试任务与临时目录已清理 |
| AT | 状态外置回归与故障注入（W2-A5） | MySQL 不可用统一映射 503 `GW_DB_UNAVAILABLE`（不静默成功）；Redis 不可用时订阅降级为 MySQL 回放并按 1s 退避重连，广播失败不阻断事件提交；重复审批幂等；取消/完成并发只收敛一个终态；迁移重复执行幂等；新增 `test/fault-injection.test.mjs` | 通过：全量 58 项（52 通过 / 6 跳过 / 0 失败），MySQL+Redis 集成 14/14；MySQL 断连返回 503、Redis 断连回放 seq 无缺口、重复审批只写一条、并发终态唯一；迁移与 schema 各连跑 2 次幂等；Java 8 项与 OpenAPI 漂移检查通过；临时 Redis 已删除、四张表计数 0。详见 `docs/W2-状态外置验证记录.md` |
| AU | 每任务 DSH 进程与有界进程池（W2-B1） | 拆分 `dshProcess.mjs`（单任务单进程 JSON-RPC、审批/事件单路由、关闭后丢迟到帧）与 `dshPool.mjs`（全局/租户并发上限、FIFO 排队、排队超时、取消出队）；`DshRuntime.start` 取槽位→initialize→prompt→wait→读结果→退出进程；超时/取消按 taskId 通知；新增 `test/process-pool.test.mjs` 与 fake DSH 夹具 | 通过：池用例 12/12（8 进程上限、租户 4 上限、完成回收、事件与审批隔离、排队/启动超时、异常退出、排队取消）；全量 67 项（61 通过 / 6 跳过 / 0 失败）；真实 DSH 握手探针 `ok`。取消只终止所属进程，迟到事件不进入已中止任务。详见 W2-Tickets B1 验证记录 |
| AV | 取消链路与迟到帧隔离（W2-B2） | 取消/超时先自动拒绝未决审批并落终态，再中止所属进程：排队直接出队，运行中 `SIGTERM`，3s 未退出升级 `SIGKILL`；进程退出后迟到事件、审批帧与结果文件全部丢弃；`gw_task_execution` 记录 `cancel_requested_at/process_exited_at/exit_code`；终态后审批返回 409 `GW_TASK_TERMINAL`；新增 `test/cancel-chain.test.mjs` 与 ignore-SIGTERM 夹具模式 | 通过：取消链路 3/3（优雅退出 <1.5s；顽固进程约 3.4s 被 SIGKILL 且 pid 消失；8 并发取消 <5s、第 9 个任务事件不断流、取消后无迟到事件）；审批取消/竞态用例 2/2（自动拒绝 reviewer=system，并发只产生一个终态）；全量 74 项（默认 67 通过 / 7 跳过；MySQL+Redis 集成 74/74）；MySQL 取消时间按序落库且首次值不被覆盖；mock E2E PASS；真实 DSH 握手 `ok`。测试行与临时 Redis 已清理 |
| AW | 网关无状态化与双副本共享状态（W2-C1） | `gw_task` 增加归属/心跳列与索引，创建/接管原子认领、周期心跳续约，启动恢复与孤儿扫描只接管无主或过期任务；`gw:control` 控制频道跨副本唤醒审批与取消；任意副本可查询/审批/取消，SSE 由 Redis 通知 + MySQL 回放补齐；`/readyz` 检查恢复、MySQL、Redis、进程池，SIGTERM 先 draining；`/healthz` 输出实例 ID、Pod 名与进程数；新增 `deploy/k8s/gateway.yaml` 双副本骨架 | 通过：默认全量 81 项（72 通过 / 9 跳过 / 0 失败）；MySQL+Redis 集成 81/81（含真实跨副本审批用例）；`test/multi-replica.test.mjs` 覆盖 B 查询/审批/取消 A 任务、A 继续执行、B SSE 完整收事件、恢复跳过远端新鲜任务、副本退出后 B 继续服务并接管残留任务、readyz/draining 与 healthz 字段；迁移后 `SHOW COLUMNS` 确认归属列与索引；测试行计数 0，临时 Redis 已停止删除；mock E2E PASS，真实 DSH 握手 `ok` |

| AX | 跨副本幂等与并发控制（W2-C2） | 状态迁移行锁 + `version` 条件更新，冲突返回 409 `GW_STATE_CONFLICT` 或当前状态；同一 `approvalId` 并发审批只生效一次，重复请求 `replayed=true`，终态后未决审批 409 `GW_TASK_TERMINAL`；审批与取消/完成竞争先到者决定终态，不覆盖已落库终态；`clientRequestId` 唯一键兜底并发建任务，幂等重放只在持有副本续挂超时；事务内读取复用当前连接，修复连接池自锁 | 通过：默认全量 86 项（75 通过 / 11 跳过 / 0 失败）；MySQL+Redis 86/86；`test/concurrency.test.mjs` 覆盖双副本 100 并发重复审批、审批/取消竞争、同幂等键并发建任务与真实 MySQL 并发用例；mock E2E PASS；测试行与临时 Redis 已清理 |
| AY | 滚动发布、摘流与双副本故障演练（W2-C3） | `SIGTERM`/`SIGINT` 异步排空：置 draining（`/readyz` 失败、新建任务 503 `GW_DRAINING`）→ `waitForIdle` 等待本副本持有的未终结任务 → `closeSse` → `server.close` + 强制退出兜底；排队任务保留、由其他副本按租约接管；K8s 配 `maxUnavailable: 0`/`maxSurge: 1`、`terminationGracePeriodSeconds: 60`、`preStop`、`/readyz` 探针、PDB 与 `INLOE_DRAIN_TIMEOUT_MS`；新增 `test/draining.test.mjs` 与 `scripts/drill-c3.mjs` | 通过：默认全量 89 项（78 通过 / 11 跳过 / 0 失败）；MySQL+Redis 89/89；`npm run drill:c3` 双副本 8 并发任务，SIGTERM 排空 414ms、新副本就绪 518ms、完成 8/8、丢任务 0、重复审批 0；SSE 重连 B 回放 19 条、`seq` 无缺口；`kill -9` 持有副本后 4.8s 接管为 `FAILED`/`GW_RECOVERED_ORPHAN`；报告见 `docs/W2-C3-演练报告.md`，演练数据与临时 Redis 已清理 |
| AZ | 超时、排队与共享配额（W2-B3） | 租户活跃数改为仓储 `countActive`（`gw_task` 非终态计数），双副本同口径；单租户并发默认 4（M0 推荐值，超限 429 `GW_QUOTA_EXCEEDED`）；进程池排队超时对外统一为 `GW_QUEUE_TIMEOUT`，不泄漏内部 `GW_DSH_QUEUE_TIMEOUT`；任务级 `deadlineAt`/默认超时按已落库 `timeoutAt` 在恢复时重建，超时走取消链路 | 通过：`test/quota-shared.test.mjs` 4/4（双副本共享计数、默认上限 4、排队超时映射、真实 MySQL 双仓储配额不翻倍）；默认全量 93 项（81 通过 / 12 跳过 / 0 失败）；MySQL+Redis 93/93；mock E2E PASS；C3 演练复跑 pass=true；测试行计数 0，临时 Redis 已删除 |
| BA | 进程崩溃隔离与并发压测（W2-B4） | 新增 `test/crash-isolation.test.mjs`：SIGKILL 单个 DSH 子进程只使所属任务 `FAILED GW_DSH_PROCESS_EXITED`，池补位、其他任务完成；新增 `scripts/load-test.mjs`（真实网关 + fake DSH，可调并发/时长/取消比例/池上限/租户数，支持真实 DSH 冒烟），采集成功率、P50/P95、取消时延、网关/子进程 RSS、僵尸与冷启动，输出 JSON；fake DSH 增加 `FAKE_DSH_DELAY_MS` 模拟工作时长 | 通过：崩溃隔离 2/2（3 任务杀 1 个，其余完成；16 并发 1033 任务结果归属校验无串扰、子进程 100% 退出无僵尸）；8 并发 45s：969 完成/137 取消/0 失败，P95 368ms，取消 P95 52ms，网关峰值 105MB、8 子进程合计 367MB；16 并发双租户（池 8/租户 4）：1030 完成/147 取消/0 失败，P95 1035ms，取消 P95 52ms，网关峰值 120MB，僵尸 0；全量 95/95（默认 83 通过 / 12 跳过）；真实 DSH 握手 `ok`，轮次因环境缺 `DEEPSEEK_API_KEY` 未完成；报告见 `docs/W2-压测报告.md`，测试数据与临时 Redis 已清理 |
| BB | 对象存储预签名直传与元数据归集（W2-D2） | Java 新增 `ObjectStorageClient`/`S3ObjectStorageClient`（自研 SigV4，零新依赖）/`ObjectStorageService`（范围与大小、类型、SHA-256 校验，失败删除）/`ObjectKeys`；`FileController` 提供 `/api/files/presign`、`/{fileId}/complete`、`/{fileId}`；`DocumentStore` 将 `storage_key/size_bytes/content_type/etag/task_id/runtime_file_id` 落入 `bid_document`；`DocumentBridge` 建任务时下载对象、Tika 转文本交网关并回填关联；迁移 `db/migrations/20261205_object_storage.sql` 与 `db/schema.sql` 同步；凭据仅走环境变量 | 通过：本地 MinIO `inloe-staging-smoke` 实测 2MB、20MB 预签名 PUT/GET、HEAD、SHA-256 校验；hash/类型不符自动删除并置 FAILED，过期 URL 403，跨租户/穿越/他人文件拒绝；Java 全量 21 项（17 通过 / 4 项 MinIO 门控跳过），门控后 21/21；迁移与 schema 各连跑 2 次 0 错误；OpenAPI 契约 5/5 覆盖新接口。staging 桶加密/版本/生命周期仍待 D1 平台侧 |
| BC | 招标文件智能解析（业务切片） | 结果契约 `tender-analysis/v1`（概况/资格/评分/关键条款/风险/澄清 + 原文证据 + 置信度），网关 `normalizeTenderAnalysis` 落库前归一化并兼容旧 `clauses`；提示词升级 `bid-review/v2`；DSH 兜底解析助手消息 JSON；工作台详情页分区渲染，分值合计不一致给出提示，非结构化结果回退 JSON；`docs/openapi.json` 新增 `TenderAnalysis` 等 schema，`TaskDetail`/`BusinessTaskDetail.result` 以 `$ref` 引用，旧 `AgentResult` 标记 deprecated | 通过（mock 全链路）：两份真实招标文件经 Java 工作台上传 → 审批 → COMPLETED，金隅文件资格 10 条/评分 1 项/风险 10 条，Token 文件资格 2 条/风险 3 条，均带章节定位与置信度，截图 `docs/screenshots/tender-analysis/`；`test/tender-analysis.test.mjs` 5/5；OpenAPI 9/9（含归一化输出、ErrorResponse 统一、源码路由扫描与反向用例）；网关 114 项（100 通过 / 14 跳过）、Java 79 项（75 通过 / 4 跳过） |
| BD | 招标解析真实模型复验 | `INLOE_RUNTIME=dsh`，key 从 DSH Desktop 凭据文件注入网关进程环境；Java 工作台上传两份真实文件 → T3 审批 → `tender-analysis/v1` 读回；网关补齐工具提交结果缺失的 `generatedBy`/`elapsedMs` | 通过：Token 文件 `deepseek-flash` COMPLETED（3 资格/0 评分/15 条款/11 风险/12 澄清，正确识别为草案并指出缺评标办法）；金隅文件 `deepseek-v4-pro` COMPLETED（14 资格/6 评分项，技术标 70+商务标 30=100/10 条款/10 风险/5 澄清）。金隅文件用 `deepseek-flash` 两次在结果提交时返回 `MALFORMED_RESPONSE: tool input is invalid JSON`，判定为长结构化输出的模型稳定性问题。截图 `03-jinyu-real-v4-pro.png`、`04-token-real-flash.png` |

说明：AA 项中 `api` 镜像因 Docker Hub 拉取 `maven` 基础镜像过慢，临时用本机已有的 JDK 17 镜像装载已构建 jar 完成验证；仓库内 `Dockerfile.api` 未改动，目标环境按原文件构建。

V 项的关键 stderr/事件原文（已脱敏）：

```text
turn/end reason: {"kind":"error","error":{"message":"llm-deepseek: no API key for provider route \"deepseek-official\"; ..."}}
events: 1..10  TASK_STATE_CHANGED ×4 → AGENT_STEP_STARTED → turn/start → turn/end → session.status → ERROR_RAISED → TASK_STATE_CHANGED(FAILED)
```

即：macOS 上真实模型轮次已经跑起来，唯一缺口是模型 API Key。

E2E 实测摘要：

```text
1 上传文件 {"status":201,"fileId":"file_...","hash":"2c9995d7a7226987","size":610}
2 创建任务 {"status":202,"taskId":"task_...","state":"QUEUED"}
3 收到审批请求 {"approvalId":"apr_...","state":"WAITING_APPROVAL","events":16}
4 提交审批 {"status":200,"state":"RUNNING"}
5 任务终态 {"state":"COMPLETED","events":25,"lastEventId":"evt_..._000025"}
6 幂等复验 {"status":200,"replayed":true,"sameTask":true}

事件序列：1 TASK_STATE_CHANGED → 2 TASK_STATE_CHANGED → 3 TASK_STATE_CHANGED → 4 TASK_STATE_CHANGED
→ 5 AGENT_STEP_STARTED → 6 AGENT_STEP_STARTED → 7 AGENT_STEP_STARTED → 8 TOOL_CALL_STARTED
→ 9 TOOL_CALL_ENDED → 10 AGENT_STEP_ENDED → 11 AGENT_STEP_STARTED → 12 TOOL_CALL_STARTED
→ 13 TOOL_CALL_ENDED → 14 AGENT_STEP_ENDED → 15 APPROVAL_REQUIRED → 16 TASK_STATE_CHANGED
→ 17 APPROVAL_RESOLVED → 18 TASK_STATE_CHANGED → 19 AGENT_STEP_ENDED → 20 AGENT_STEP_STARTED
→ 21 TOOL_CALL_STARTED → 22 TOOL_CALL_ENDED → 23 AGENT_STEP_ENDED → 24 TASK_STATE_CHANGED → 25 RESULT_READY
```

## 3. 验收对照（文档 12.4 六项）

| 验收项 | 状态 | 依据 |
| --- | --- | --- |
| JSON-RPC 通信 | 通过 | 帧通道、`initialize` 握手（返回 serverInfo）、`session/prompt` + `turn/start` 真实轮次事件往返均已实测 |
| 插件加载 | 通过 | 插件树挂载后，真实轮次由模型直接调用 `inloe_project_query` / `inloe_result_submit`（AD/AE 项）；T3 工具审批经 SDK 通道回到客户端 |
| Session 持久化 | 通过 | 同一 sessionId 跨进程复用返回 `session "..." already exists`（P 项）；新进程 `session/resume` 后模型可复述前序对话（AH 项） |
| Worker 进程管理 | 通过 | W2-B1 起每任务独立 DSH 进程 + 有界进程池：8 进程并发、租户 4 上限、排队/超时/异常退出回收均有测试（AU 项）；网关强杀后的孤儿进程回收仍待补 |
| 审批应答 | 通过 | 网关侧完整回合已跑通（E2E 第 3、4 步）；经 Java `/api/tasks/{id}/approve` 同样通过 |
| 流式事件 | 通过 | SSE 25 事件、seq 连续、Last-Event-ID 续传逻辑已实现并有测试 |

结论：**链路骨架成立，端到端契约可执行，真实模型闭环已打通**（AC 项）；插件树挂载后结构化结果可经 `inloe_result_submit` 落盘并读回（AD/AE/AG 项），SDK 会话的通用工具已通过 profile patch 关闭（AF 项），会话恢复与提示词版本化已补验（AH/AI 项），Node 24 镜像已构建并完成容器化全链路实测（AJ 项），文件沙箱、任务级超时与配额、OpenAPI 契约、上传文件租户归属、超时/取消补偿均已落地并验证（AK/AL/AM/AN/AO/AP 项）。并发取消限制已由 W2-B1 的每任务独立进程解决：取消即终止所属子进程，不影响其他任务（AU 项）；W2-B2 补齐 SIGTERM→3s→SIGKILL 取消链路、批量取消与迟到帧/结果隔离（AV 项）；W2-C1 完成双副本共享状态：任务归属/租约、跨副本审批/取消控制面、SSE 任意副本与就绪/排空（AW 项）。W2-C2 完成跨副本幂等与并发控制：并发审批只生效一次、审批/取消竞争不覆盖终态、同幂等键并发建任务只产生一个 taskId（AX 项）；W2-C3 完成滚动发布、摘流与双副本故障演练：SIGTERM 排空不丢任务、不重复审批，SSE 跨副本重连无缺口，强杀副本后按租约接管并明确失败（AY 项）；W2-B3 完成超时、排队与共享配额：活跃数按 `gw_task` 非终态跨副本同口径、默认单租户并发 4、排队超时统一 `GW_QUEUE_TIMEOUT`（AZ 项）；W2-B4 完成崩溃隔离与并发压测：杀子进程只失败所属任务、8 并发取消耗时远低于 5s、16 并发无串扰无僵尸，并给出池/内存基线与成本模板（BA 项）。剩余限制为网关被强杀后的遗留 OS 子进程回收、真实模型 30min 长稳与真实 DSH 冒烟需 M1 环境，以及需在真实 K8s staging 复跑一次以校准 `preStop` 与排空窗口。

## 4. 过程中发现并修复的缺陷

| 缺陷 | 现象 | 修法 |
| --- | --- | --- |
| 终态迟到结果 | 取消后后台仍回传结果，触发 `非法状态迁移` 并冒泡成未处理拒绝 | `TaskStore.setResult` 增加终态保护，mock 侧再包一层 try |
| 测试挂起 | `server.close()` 等 keep-alive 连接归还，进程不退出 | 补 `closeAllConnections()`，并改用 `t.after` 保证清理 |
| 测试夹具缺失 | 用例未上传文件，任务走失败分支，永远到不了审批 | 用例内先上传 fixture；同时把「文件缺失转 FAILED」补成正式用例 |
| 存储根不一致 | 用例自定义 storageRoot，而插件按 `process.cwd()/data/files` 读文件 | 测试统一使用默认存储根，避免两处路径漂移 |
| 测试脚本与 Node 24 不兼容 | `node --test test/` 把目录当模块入口，测试直接失败 | 改为 `node --test test/*.test.mjs` |
| 探针默认参数过期 | `probe-dsh.mjs` 默认 `deepseek` / `deepseek-chat`，必然 `no adapter registered` | 默认值改为 `deepseek-official` / `deepseek-flash` |
| macOS 原生绑定缺失 | Linux 装出来的 node_modules 拷到 macOS 后启动即 `Cannot find module ...darwin-arm64` | 补装 `node-addon-require-builtin-darwin-arm64`、`@deepseek-ai/node-addon-system-darwin-arm64` |
| DSH 轮次失败后任务悬挂 | 轮次错误只以会话事件透出，任务停在 RUNNING 直到超时 | 运行时记录 `turn/end` 错误并抛给网关，任务转 FAILED；成功后从结果文件读回并完成闭环 |
| 未开启审批的任务挂起 T3 审批 | 真实模型 soak 中 4/8 任务在 `inloe_result_submit` 后进入 `WAITING_APPROVAL`，挂满审批窗口后 `GW_TASK_TIMEOUT`；mock 路径会自动放行，DSH 路径未判 `approvalRequired` | `ctxFor.awaitApproval` 在未开启审批时自动放行 T3，仍记录 `APPROVAL_REQUIRED/RESOLVED`（reviewerId=system）且不迁移状态；新增 `test/approval-policy.test.mjs`，修复后真实模型复跑 3/3 完成 |
| 同一失败重复上报 | ERROR_RAISED 由运行时与网关各发一条 | 收敛到网关 `runTask` 统一上报 |
| 容器内存储目录错位 | 上传写 `cwd/data/files`，插件读 `INLOE_STORAGE_ROOT`，compose 下两者不同 | 网关入口把 `INLOE_STORAGE_ROOT` 传给 `createGateway` |
| Java 超时配置未生效 | `timeoutSeconds` 声明了但 RestClient 未使用 | 用 JDK HttpClient 设置连接/读取超时 |
| Java 吞掉网关错误码 | 网关 403/404 经 Java 变成 500 | 增加 `@RestControllerAdvice`，原样透传状态码与错误体，连接失败映射 502 `GW_UNREACHABLE` |
| 多任务审批路由错乱 | 第二个任务调用 T3 工具时，审批通知被路由到已完成的任务 ctx，`COMPLETED -> WAITING_APPROVAL` 抛未处理异常，网关进程崩溃 | `DshRuntime.#dispatch` 按 `sessionId` 从 `sessions` 映射取目标 ctx，事件与审批均按会话路由 |
| 超时后迟到审批击穿网关 | 超时中止会话后，DSH 轮次仍在跑并补发 `approval/request`，`TIMEOUT -> WAITING_APPROVAL` 非法迁移在 socket 回调内抛出，容器进程退出 1 | 终态任务 `awaitApproval` 直接抛 `GW_TASK_TERMINAL`；`#dispatch` 整体 try/catch；审批回写改 `#safeWrite`，单帧异常只丢弃不回灌 |
| 审批决策值不一致 | 超时自动拒绝把决策存成 `rejected`，人工审批是 `reject`；Java 按非 `reject` 归一为 APPROVE，会把超时拒绝记成通过 | 统一为 `approve` / `reject`，测试与 OpenAPI 枚举同步约束 |
| 长标书工具参数 JSON 缺闭合括号 | 3.4~4.6 万字符标书稳定在 keyTerms 第 2 条起漏写 `}`，报 `Expected double-quoted property name`；定向重试两次仍在同一位置失败 | 新增结果抢救：从错误消息 `Received arguments:` 提取完整参数，仅修复定界符并校验业务结构后采用（T3 审批任务不启用，保留重提重试）。真实 3 例分别修复 1/12/8 处；45K/34K 标书端到端抢救成功 |
| 113 条清单被提示词预算截断 | 清单预算一度降到 8K，而 113 条约 15K 字符，后段条目模型看不到、无法逐条判定 | 预算恢复默认 24K（`INLOE_CHECKLIST_PROMPT_BUDGET` 可覆盖），并补 113 条完整注入回归测试 |
| 抢救误采用残缺结果 | 113 条清单任务中模型漏写 scoring 容器 `}`，按报错位置补括号后 JSON 合法，但 keyTerms/risks/清单判定被吞进 scoring，任务被误判成功 | 抢救改为三级策略：语法状态重写 → 按一级字段切块修复（清单段再按条目修复、坏条目丢弃）→ 定位补括号；新增语义守卫（原文出现过的字段修复后必须存在、有 itemId 不得修成空判定）。5 例真实错误样本回归，112~113 条判定可恢复 |

## 5. 未验证项与原因

| 项目 | 原因 | 补验方式 |
| --- | --- | --- |
| 网关强杀后的孤儿 DSH 子进程 | 每任务进程在正常结束/失败/取消时会退出，但网关被 `kill -9` 时子进程可能成为孤儿；当前不主动回收 | 记录 `gw_task_execution` 的 pid，启动恢复时按 pid/进程组清理；或引入 supervisor |
| `tender-analysis/v1` 准确率基线 | 真实模型已跑通两份文件，但尚无人工标注基线，召回率/准确率未量化 | 以 10~20 份已标注招标文件为基线，统计资格条件、评分项、风险条款的召回率与准确率 |

## 6. 下一步（按优先级）

1. ~~注入 `DEEPSEEK_API_KEY` 跑真实任务~~：已完成（AC 项），`session/wait` 语义与审批 `outcome` 取值已在真实轮次中核对。
2. ~~把 `inloe-demo-plugin` 注册进 DSH 插件树~~：已完成（AD/AE/AF 项）。插件在 `plugins/inloe-dsh-plugin`，profile patch 见 `deploy/cordis.patch.sdk.yml`，验证脚本 `gateway/scripts/probe-tool.mjs`。
3. ~~让 Java 侧接 MySQL~~：已完成（任务/事件/审批/审计落库，终态后补拉 `RESULT_READY`）。
4. ~~网关真实任务侧固化~~：已完成（AG 项）。`DshRuntime` prompt 显式要求调用 `inloe_result_submit`（带 taskId），"建任务 → 插件树提交 → 结果读回 → clauses 非空"全链路跑通；同时修复多任务审批路由 bug。
5. ~~`gateway-dsh` 镜像构建与容器化 E2E~~：已完成（AJ 项）。镜像 `inloe-gateway-dsh:test`，远程校验脚本 `gateway/scripts/e2e-remote.mjs`。
6. ~~文件沙箱策略~~：已完成（AK 项）。任务 scope + 路径围栏 + 大小上限 + 原子写，DSH 侧默认 `read-only`。
7. ~~任务级超时与配额~~：已完成（AL/AM 项）。截止时间、会话级中止、租户并发与每任务工具调用配额均已生效。
8. ~~把 POC 接口固化为 OpenAPI 契约~~：已完成（AN 项）。`docs/openapi.json` + 漂移测试，覆盖网关内部 API 与 Java 对外 API。
9. ~~上传文件租户归属校验~~：已完成（AO 项）。上传绑定租户、归属元数据落盘、建任务按租户校验，缺失归属 fail closed。
10. ~~超时/取消补偿策略~~：已完成（AP 项）。会话关闭 + 迟到帧丢弃 + 无活跃会话时进程回收；并发场景保留本地中止并记录限制。
11. ~~向 DSH 反馈 `session/cancel` 需求~~：已完成，上游 Discussion #14936（Ideas）。并发取消仍待上游能力或进程隔离方案。
12. 评审已通过（2026-12-05）；以 OpenAPI 契约为基线启动正式工程排期，排期建议见 `docs/工程化排期建议.md`。
13. ~~登录后业务工作台闭环~~：已完成（2026-12-05）。服务端渲染工作台支持登录 → 上传 → 建任务 → 审批/取消 → 结果展示；mock 与真实 DSH 均实测。真实轮次使用 `deepseek-flash`，最新复验直接上传 PDF（Tika 抽取后注入），任务 `task_7a7432546be043b0b232` 审批后 `COMPLETED`：5 条资格条件、`toolCallCount=2`、`promptVersion=bid-review/v1` 并落盘；同时补齐真实运行时 `tool/call`、`tool/result` 事件映射，工具计数与 `TOOL_CALL_*` 事件不再是 0。上传侧已支持 PDF、Word（.doc/.docx）与纯文本（≤10MB），由 Java 用 Tika 抽取文本后按原契约转交网关；PDF/DOC/DOCX 实测均可完成审批闭环，扩展名与内容不符、无文本 PDF、超限文件均返回明确提示。扫描件 OCR 不在本期范围。
14. ~~招标文件智能解析业务切片~~：已完成（2026-12-05，mock + 真实模型）。新结果契约 `tender-analysis/v1`（项目概况/资格条件/评分办法/关键条款/风险/澄清，逐项带原文证据与置信度），提示词升级 `bid-review/v2`；网关落库前统一归一化并兼容旧 `clauses`，模型漏调提交工具时从助手消息解析 JSON 兜底；工作台详情页分区渲染并提示分值合计不一致。用《金隅地产天津全民营销服务招标文件》《人工智能大模型 Token 算力服务采购项目》两份真实文件实测：mock 结果分别为资格 10/评分 1/风险 10 与资格 2/风险 3；真实模型下 Token 文件（deepseek-flash）资格 3/条款 15/风险 11/澄清 12，金隅文件（deepseek-v4-pro）资格 14/评分 6/条款 10/风险 10/澄清 5，截图见 `docs/screenshots/tender-analysis/`。金隅文件用 flash 连续两次因工具参数 JSON 畸形失败，长文档建议 v4-pro。网关 114 项测试（100 通过、14 跳过），Java 79 项测试（75 通过、4 跳过）。
15. ~~大标书稳定性与清单覆盖率评测~~：已完成（2026-12-06）。定位长文档失败在模型输出侧（keyTerms 条目漏闭合 `}`，非上下文溢出），以结果抢救解决：45K 标书单轮 104~127s 完成，修复 2~6 处后结果结构完整（7 资格/9 评分/15 关键条款/49 风险/13 澄清）；T3 审批任务不启用抢救，仍走定向重提。清单覆盖率评测脚本 `gateway/scripts/coverage-report.mjs` 输出判定率/命中率，提示词预算确保 113 条完整注入；7 份真实结果抽样判定率 85.1%，4/7 无未判定项。阈值口径：合规型清单命中率天然偏低，验收以判定率 100% 为准。

## 7. 评审结论

- 评审时间：2026-12-05
- 结论：通过，同意由 POC 进入正式工程排期。
- 评审材料：`docs/POC-评审-20261205.pptx`（11 页）。
- 遗留决策：并发取消策略、对象存储/K8s/试点容量；登录入口已明确（现有 INLOE 登录不可复用，试点本地账号已落地），集团统一身份后置，不作为本期阻塞项。