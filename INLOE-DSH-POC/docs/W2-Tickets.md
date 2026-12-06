# W2 可执行 Ticket 清单

依据：`docs/M0-决策记录.md`、`docs/工程化排期建议.md`。
范围：W2 四项工作拆成 4 个 Epic、15 张 ticket。估算为理想人日，不含评审、等待和返工。
使用方式：每张 ticket 可直接作为 Issue 标题与正文；建议标签 `w2`、`p0/p1`、`gateway/api/qa/sre`、`m1-gate`。

## 总览

| ID | Ticket | 主责 | 估算 | 优先级 | 依赖 |
| --- | --- | --- | --- | --- | --- |
| W2-A1 | 建立网关运行态表与迁移 | Node | 2pd | P0 | 无 |
| W2-A2 | TaskStore 切换为 MySQL 仓储与原子状态迁移 | Node | 4pd | P0 | A1 |
| W2-A3 | 事件持久化、SSE 断点补拉与跨副本广播 | Node | 4pd | P0 | A1、A2 |
| W2-A4 | 启动恢复、超时与审批状态重建 | Node | 3pd | P0 | A2、A3 |
| W2-A5 | 状态外置回归与故障注入 | QA/Node | 2pd | P1 | A2–A4 |
| W2-B1 | 每任务独立 DSH 进程与有界进程池 | Node | 4pd | P0 | A2 |
| W2-B2 | 取消链路：SIGTERM→3s→SIGKILL 与迟到帧隔离 | Node | 3pd | P0 | B1 |
| W2-B3 | 超时、排队与共享配额 | Node | 2pd | P1 | A2、B1 |
| W2-B4 | 进程崩溃隔离与并发压测 | Node/QA | 4pd | P1 | B1–B3 |
| W2-C1 | 网关无状态化与双副本共享状态 | Node/SRE | 3pd | P0 | A2、A3、B1 |
| W2-C2 | 跨副本幂等与并发控制 | Node | 2pd | P0 | A2、C1 |
| W2-C3 | 滚动发布、摘流与双副本故障演练 | SRE/QA | 3pd | P1 | C1、C2 |
| W2-D1 | staging 对象存储环境与桶策略 | SRE | 1pd | P1 | 无 |
| W2-D2 | Java 对象存储适配与上传校验 PoC | Java | 3pd | P1 | D1 |
| W2-D3 | 压测环境、脚本与成本基线 | QA/SRE | 2pd | P1 | 无 |

合计 42pd。核心 A+B+C 为 36pd，按 2.5 FTE 约 3 周；D 组并行，平台资源未就绪时可顺延到 W4，不阻塞 M1。

## 执行顺序

1. 第 1 周：A1 → A2；B1 做进程模型 spike；D1 准备对象存储。
2. 第 2 周：A3 → A4；B1/B2 落地；C1 搭双副本骨架。
3. 第 3 周：B3/B4；C2/C3；A5；D2/D3 并行收口。

关键路径：A1 → A2 → A3 → A4 → C1 → C2 → C3。B 组可与 A 组并行，但 B1 的合并依赖 A2 的任务仓储。

## 通用 Definition of Done

- 代码合并前通过既有回归：网关 `npm test`（当前 95 项：83 通过 + 12 项 MySQL/Redis 默认跳过；开启门控后 95/95）、Java `mvn test`（当前 8 项）、OpenAPI 漂移检查。
- 新增能力必须有自动化测试；涉及 MySQL 的 ticket 同时覆盖全新库和已有库迁移。
- 新增错误码、状态或事件必须同步 `docs/openapi.json`，不得只改代码。
- 涉及进程、密钥、租户、文件的改动必须写清失败路径和清理路径；禁止把密钥写入仓库。
- 每张 ticket 附验证命令、测试数据清理说明和回滚方式。
- 压测、故障演练数据写入 `docs/W2-压测报告.md`，测试数据用后清理。

---

## Epic A：运行态外置与重启恢复

### W2-A1 建立网关运行态表与迁移

**主责**：Node　**估算**：2pd　**优先级**：P0　**依赖**：无

**目标**：让任务、审批、事件、执行记录脱离网关进程内存，为重启恢复和多副本提供事实源。

**实施内容**

- 新增 `db/migrations/20261205_runtime_state.sql`，并同步更新 `db/schema.sql` 供全新库初始化。
- 建四张运行态表，统一 `gw_` 前缀，避免与 Java 业务投影 `bid_*` 混写：
  - `gw_task`：task_id、tenant_id、project_id、task_type、agent_profile、client_request_id、state、state_changed_at、approval_required、tool_allowlist、knowledge_scope、deadline_at、timeout_at、tool_call_count、input、result、error_code、session_ref、version、created_at、updated_at。
  - `gw_task_approval`：approval_id、task_id、tool、level、reason、status、decision、reviewer_id、reason_text、requested_at、resolved_at、version。
  - `gw_task_event`：event_id、task_id、seq、type、payload、at，唯一键 `(task_id, seq)`。
  - `gw_task_execution`：execution_id、task_id、session_ref、runtime、pid、started_at、ended_at、exit_code、cancel_requested_at、process_exited_at。
- 唯一键：`(tenant_id, client_request_id)` 保证幂等；状态索引 `(state, updated_at)` 供恢复扫描。
- 运行态表由网关写；Java 继续写 `bid_task`、`bid_task_event` 投影，两者以 taskId 关联，不互相覆盖。

**验收标准**

- MySQL 8 全新库执行 `db/schema.sql` 成功；已有库执行迁移可重复执行不报错。
- `SHOW CREATE TABLE` 确认唯一键、索引和 JSON 字段符合上述定义。
- 插入/查询/更新 smoke 测试通过；仓库内无数据库口令。

**不做**：本票不切换现有 `TaskStore`，只建表和迁移。

### W2-A2 TaskStore 切换为 MySQL 仓储与原子状态迁移

**主责**：Node　**估算**：4pd　**优先级**：P0　**依赖**：A1　**状态**：已完成

**目标**：任务状态、审批和结果以 MySQL 为准，网关重启后 `GET /internal/agent/tasks/{id}` 仍可查。

**实施内容**

- 新增 `gateway/src/store/mysql.mjs`（`MySqlTaskRepository`）与 `gateway/src/store/memory.mjs`，提供 `create/get/transition/setResult/addApproval/resolveApproval/list`。
- 保留 `MemoryTaskRepository` 供单元测试和 mock 模式使用；生产通过 `INLOE_STATE_STORE=mysql` 切换，mysql2 动态加载。
- `TaskStore` 改为依赖仓储接口，路由和运行时不再直接访问 `store.tasks`；相关调用改为异步。
- 状态迁移事务内执行：锁定任务行 → 校验状态机 → 更新 `state/version`；版本冲突返回 409，并发迁移只有一个赢家。
- 建任务由 `(tenant_id, client_request_id)` 唯一键兜底幂等；冲突时返回已有任务，不重复入队。
- 审批新增/解决使用行锁 + 条件更新，保证同一 approvalId 只生效一次。
- 事件 seq 分配、`gw_task_event` 同事务写入与 SSE 回放属于 A3，本 ticket 不处理。

**验收标准**

- 建任务 → 停止网关 → 启动网关 → 查询详情，状态、审批、结果均可恢复。
- 同一 `clientRequestId` 重复建任务返回同一 taskId，`replayed=true`。
- 两个并发请求推进同一任务，只有一个成功，另一个得到当前状态或冲突错误，不出现非法迁移。
- 新增 `gateway/test/persistence.test.mjs`，覆盖创建、迁移、审批、结果、幂等；默认跳过，`INLOE_TEST_MYSQL=1` 启用。

**不做**：不改变对外 API 路径和状态枚举。

**验证记录（2026-12-05）**

```bash
cd gateway
npm test                                   # 42 通过 + MySQL 用例跳过
INLOE_TEST_MYSQL=1 INLOE_DB_PASSWORD=... node --test test/persistence.test.mjs
INLOE_STATE_STORE=mysql INLOE_DB_PASSWORD=... npm run e2e
```

- MySQL 持久化用例自带清理；E2E 产生的 `gw_task*` 行已按 taskId 删除。
- 回滚：去掉 `INLOE_STATE_STORE=mysql` 即回内存仓储；运行态表可保留，不影响旧链路。

### W2-A3 事件持久化、SSE 断点补拉与跨副本广播

**主责**：Node　**估算**：4pd　**优先级**：P0　**依赖**：A1、A2　**状态**：已完成

**目标**：事件 seq 连续、可回放；SSE 断线重连不丢事件、不重复；任务在 A 副本产生的事件，B 副本的 SSE 连接也能收到。

**实施内容**

- `gw_task_event` 作为事件事实源；事件写入与状态/审批变更同事务提交，提交成功后再广播。
- 同一任务 seq 在事务内分配：锁 `gw_task` 行后取当前最大 seq + 1，唯一键 `(task_id, seq)` 兜底；冲突时重试一次。
- `events.mjs` 的 `history/lastSeq/subscribe` 改为读仓储；SSE 的 `Last-Event-ID` 和 `afterSeq` 均从 MySQL 回放。
- Redis Pub/Sub 频道 `gw:task:{taskId}` 只做实时通知；通知内容只带 eventId，订阅方按 eventId 从 MySQL 取事件后推送，避免消息丢失造成空洞。
- 订阅建立时先回放 DB 中 `seq > lastSeq` 的事件，再接收 Pub/Sub；收到重复 eventId 直接丢弃。
- 终态后仍保留补拉路径，确保 `COMPLETED` 后的 `RESULT_READY` 不丢。

**验收标准**

- SSE 收到 seq 1..N 后断开，带 `Last-Event-ID=evt_..._N` 重连，恰好收到 N+1..M，无重复、无缺口。
- 两个网关实例接同一 MySQL/Redis：A 实例执行任务，B 实例 SSE 收到全部事件；反向同样成立。
- 8 个并发任务各自 seq 连续，不串任务。
- 新增 `gateway/test/event-replay.test.mjs` 和跨实例集成测试。

**不做**：不新增事件类型；不把模型思维链写入事件。

**验证记录（2026-12-05）**

```bash
cd gateway
npm test
# 46 通过 / 4 跳过（MySQL、Redis 用例默认跳过）

INLOE_TEST_MYSQL=1 INLOE_DB_PASSWORD=... node --test test/persistence.test.mjs test/event-replay.test.mjs
# 6 通过 / 2 跳过；覆盖事件同事务写入、跨仓储实例回放

INLOE_TEST_MYSQL=1 INLOE_TEST_REDIS_URL=redis://127.0.0.1:6380 INLOE_DB_PASSWORD=... \
  node --test test/event-replay.test.mjs
# 7 通过 / 0 跳过；两个网关实例共享 MySQL + Redis，双向 SSE 全量收到

INLOE_STATE_STORE=mysql INLOE_DB_PASSWORD=... npm run e2e
# PASS：25 个事件、5 条条款，测试任务与事件行已清理（残留计数 0）
```

实现说明：Redis 频道 `gw:task:{taskId}` 通知只带 `{eventId, origin}`；订阅方收到通知后按自己的 `seq` 游标从 `gw_task_event` 补拉再推送，因此重复通知天然去重、通知丢失也能靠下次补拉收敛。SSE 同时支持请求头 `Last-Event-ID` 与查询参数 `afterSeq`；`format=json&afterSeq=N` 返回补拉快照。终态后事件保留，`RESULT_READY` 仍可回放。

### W2-A4 启动恢复、超时与审批状态重建

**主责**：Node　**估算**：3pd　**优先级**：P0　**依赖**：A2、A3　**状态**：已完成

**目标**：网关重启后，非终态任务不会永久卡住；超时与待审批状态可被明确处理。

**实施内容**

- 启动时扫描 `gw_task` 中 `AUTHORIZED/QUEUED/RUNNING/WAITING_APPROVAL`：
  - `AUTHORIZED/QUEUED`：未过截止时间则重新入队；已过则转 `TIMEOUT`。
  - `RUNNING`：重启后原 DSH 进程已不存在，首版明确转 `FAILED`，错误码 `GW_RECOVERED_ORPHAN`，不自动重跑，避免重复计费。
  - `WAITING_APPROVAL`：自动拒绝未决审批，转 `FAILED`，错误码 `GW_RECOVERED_ORPHAN`；需要重跑时由用户新建任务。
- 重建未终结任务的超时定时器；已过期任务直接按超时处理。
- 启动时清理遗留子进程和 `${INLOE_RESULT_ROOT}` 下未归属的临时文件；`gw_task_execution` 记录退出原因。
- 恢复动作写 `ERROR_RAISED` 或 `TASK_STATE_CHANGED` 事件，Java SSE 投影可追溯。

**验收标准**

- 在 `QUEUED`、`RUNNING`、`WAITING_APPROVAL` 三个状态分别杀网关并重启：任务分别重新入队、明确失败、明确失败，无永久非终态。
- 恢复过程不产生新的模型调用；已发生的调用不重复计费。
- 超时任务重启后不会复活；待审批任务不会悬挂。
- 新增 `gateway/test/recovery.test.mjs`。

**不做**：首版不做 RUNNING 任务的自动 `session/resume`；后续单独评估。

**验证记录（2026-12-05）**

```bash
cd gateway
npm test
# 48 通过 / 5 跳过（MySQL 2 项、Redis 等集成用例默认跳过，总计 53）

INLOE_TEST_MYSQL=1 INLOE_DB_PASSWORD=... node --test test/persistence.test.mjs
# 2 通过：持久化 + 未终结任务扫描/遗留执行记录关闭

# 真实进程重启（MySQL 仓储 + mock 运行时，端口 8091）
# kill -9 前 RUNNING → 重启后 FAILED / GW_RECOVERED_ORPHAN，执行记录 ended_at 有值、exit_code=-1
# 四状态播种：QUEUED 重新入队并完成审批闭环；过期 QUEUED → TIMEOUT；
#             RUNNING / WAITING_APPROVAL → FAILED（未决审批由 system 拒绝）
# 恢复日志：scanned=4 requeued=1 timedOut=1 failed=2
```

实现说明：恢复入口为 `server.gateway.recover()`，`src/index.mjs` 在 `listen` 前 `await ready`，默认开启、`INLOE_RECOVER_ON_START=0` 关闭。QUEUED 重新入队前会从磁盘重新加载任务 scope，避免新进程工具侧误判越界；`timeout_at` 已落库，重启不会把截止时间重新延后。`RUNNING`/待审批一律不自动重跑，只做状态收敛，恢复动作写 `TASK_STATE_CHANGED`（重新入队）或 `ERROR_RAISED`（失败/超时）。执行记录：会话建立即写 `gw_task_execution`，终态时补 `ended_at/exit_code`；重启时将遗留未关闭记录按异常退出关闭。**多副本注意**：滚动发布期间只能有一个副本开启恢复扫描；跨实例任务归属与租约由 C1/C3 处理，否则 B 副本启动会误判 A 副本在跑的任务。遗留 DSH 子进程的主动回收不在本票范围：B1 已保证任务正常结束/失败/取消时子进程退出，网关被强杀形成的孤儿进程仍不主动回收，随后续处理。

### W2-A5 状态外置回归与故障注入

**主责**：QA/Node　**估算**：2pd　**优先级**：P1　**依赖**：A2–A4　**状态**：已完成

**目标**：证明状态外置在异常条件下行为明确，不把 POC 回归打坏。

**实施内容**

- 覆盖：MySQL 不可用、Redis 不可用、SSE 断线、重复审批、并发取消/完成、迁移重复执行、网关重启。
- MySQL 不可用时建任务/查询返回明确 503，不静默成功；Redis 不可用时 SSE 降级为 DB 补拉，事件不丢。
- 回归既有网关 42 项、Java 8 项和 OpenAPI 漂移检查。
- 输出 `docs/W2-状态外置验证记录.md`，记录命令、结果和清理情况。

**验收标准**

- 新增用例全绿；既有回归全绿。
- 每个故障场景均有明确错误码或降级说明。
- 测试数据清理干净，无残留任务、事件、临时文件。

**验证记录（2026-12-05）**

```bash
cd gateway
npm test
# 52 通过 / 6 跳过 / 0 失败（总计 58；跳过项为 MySQL/Redis 集成用例）

INLOE_TEST_MYSQL=1 INLOE_TEST_REDIS_URL=redis://127.0.0.1:6380 INLOE_DB_PASSWORD=... \
  node --test test/persistence.test.mjs test/event-replay.test.mjs test/fault-injection.test.mjs
# 14 通过 / 0 跳过

mysql -uroot inloe < db/migrations/20261205_runtime_state.sql   # 连跑 2 次
mysql -uroot < db/schema.sql                                    # 连跑 2 次，均幂等
```

结果：MySQL 不可用返回 503 `GW_DB_UNAVAILABLE`（不静默成功）；Redis 不可用时 SSE 降级为 DB 回放、订阅自动重连、广播失败不阻断提交；重复审批幂等、并发取消/完成只收敛一个终态；迁移重复执行幂等；Java 8 项与 OpenAPI 漂移检查通过。完整命令、结果与清理见 [W2-状态外置验证记录](W2-状态外置验证记录.md)。临时 Redis 容器已删除，四张表计数均为 0。

---

## Epic B：每任务 DSH 进程与取消

### W2-B1 每任务独立 DSH 进程与有界进程池

**主责**：Node　**估算**：4pd　**优先级**：P0　**依赖**：A2　**状态**：已完成

**目标**：一个任务一个 DSH 子进程，进程内不再复用会话；并发受池大小约束。

**实施内容**

- 拆分 `gateway/src/runtime/dsh.mjs`：
  - `dshProcess.mjs`：单任务、单子进程、独立 JSON-RPC pending/session 状态。
  - `dshPool.mjs`：全局/租户并发上限、排队、启动超时、优雅退出、进程回收。
- `DshRuntime.start(task)` 从池中取槽位，拉起新进程，执行 `initialize → session/prompt → session/wait → 读取结果`，结束后退出进程。
- 环境变量：`INLOE_DSH_MAX_PROCESSES=8`、`INLOE_DSH_MAX_PROCESSES_PER_TENANT=4`、`INLOE_DSH_STARTUP_TIMEOUT_MS`、`INLOE_DSH_QUEUE_TIMEOUT_MS`。
- 进程退出统一处理：正常结束、启动失败、握手失败、模型错误、被杀，分别映射错误码；只影响所属任务。
- mock runtime 保持不变，测试用 fake DSH 进程验证池行为。

**验收标准**

- 提交 8 个任务出现 8 个 DSH 子进程；第 9 个排队；单租户第 5 个排队或按配置拒绝。
- 任务结束后子进程退出，无僵尸进程；进程池可继续接新任务。
- 事件和审批只回到所属任务，不串会话。
- 新增 `gateway/test/process-pool.test.mjs`。

**说明**：生产网关允许引入 `mysql2`、`redis` 两个依赖；mock 模式仍可零第三方依赖运行。

**验证记录（2026-12-05）**

```bash
cd gateway
node --test test/process-pool.test.mjs test/dsh-compensation.test.mjs
# 12 通过 / 0 失败

npm test
# 61 通过 / 6 跳过 / 0 失败（总计 67）

DSH_BIN=../dsh-runtime/node_modules/@deepseek-ai/dsh/lib/bin.js \
  DSH_HOME=../dsh-runtime/.dsh-home node scripts/probe-dsh.mjs
# {"ok":true,"provider":"deepseek-official","model":"deepseek-flash"}
```

结果：8 个任务起 8 个独立进程、第 9 个排队，释放后出队；单租户 4 个活跃、第 5 个排队，其他租户不受影响；任务完成/失败/取消后子进程退出且槽位归还；并发任务事件、审批与结果均不串；排队超时 `GW_DSH_QUEUE_TIMEOUT`、启动超时 `GW_DSH_STARTUP_TIMEOUT`、异常退出 `GW_DSH_PROCESS_EXITED` 均按预期失败；取消 A 不影响 B 的进程与事件。真实 DSH 握手探针通过。

实现：`src/runtime/dshProcess.mjs`（单任务单进程 JSON-RPC、审批/事件单路由、SIGTERM→3s→SIGKILL）、`src/runtime/dshPool.mjs`（全局/租户上限、FIFO 队列、排队超时、取消出队）、`src/runtime/dsh.mjs` 负责编排与结果读取；超时/取消改按 `taskId` 通知（`cancelTask`），覆盖“排队中尚无 sessionRef”的情况。测试夹具 `test/fixtures/fake-dsh.mjs` 支持 ok/hang/no-init/slow-init/exit-on-prompt 模式并记录进程生命周期。原共享进程补偿用例已按每任务进程语义重写。

### W2-B2 取消链路：SIGTERM→3s→SIGKILL 与迟到帧隔离

**主责**：Node　**估算**：3pd　**优先级**：P0　**依赖**：B1　**状态**：已完成

**目标**：取消/超时能真正停止对应模型轮次，并保证迟到事件、审批、结果不污染任务。

**实施内容**

- `cancel` 和 `timeout` 统一调用 `pool.cancel(taskId)`：
  - `QUEUED`：从队列移除，直接终态。
  - `RUNNING`：关闭会话 → `SIGTERM` → 3s 未退出 `SIGKILL`。
  - `WAITING_APPROVAL`：自动拒绝未决审批 → 终止进程。
- 记录 `cancel_requested_at` 与 `process_exited_at` 到 `gw_task_execution`，用于取消时延统计。
- 丢弃该任务的迟到 `session.event`、`approval/request`、结果文件；审批请求应答 `cancelled`。
- 取消后不再接受该任务的新工具调用、审批和结果提交。
- 不新增事件类型；取消结果仍通过现有 `TASK_STATE_CHANGED` / `ERROR_RAISED` 表达。

**验收标准**

- 8 并发任务同时取消，全部进程 5s 内退出；其他未取消任务事件不中断。
- 取消后不再产生新的模型调用；已发生调用以实际账单为准。
- 取消与审批同时到达时，终态只能有一个，迟到审批被拒绝。
- 使用 `gateway/test/fixtures/fake-dsh-runaway.mjs` 覆盖取消时延。

**不做**：不依赖上游 `session/cancel`；上游就绪后另行评估。

**验证记录（2026-12-05）**

```bash
cd gateway
node --test test/cancel-chain.test.mjs
# 3 通过：优雅 SIGTERM 退出 <1.5s；忽略 SIGTERM 时 3s 后 SIGKILL（实测 ~3.4s）；
#          8 并发取消 <5s 且第 9 个任务事件不断流、取消后无迟到事件

node --test test/timeout-quota.test.mjs
# 9 通过：新增审批取消、并发单一终态、进程退出回调收口与迟到结果清理

INLOE_TEST_MYSQL=1 INLOE_DB_PASSWORD=... INLOE_TEST_REDIS_URL=... npm test
# 74 通过 / 0 跳过 / 0 失败（含 gw_task_execution 取消/退出时间落库用例）

node scripts/probe-dsh.mjs
# {"ok":true,"provider":"deepseek-official","model":"deepseek-flash"}
```

结果：取消/超时先在终态落库前自动拒绝未决审批（`reviewer=system`），再中止进程；运行中任务 `SIGTERM`，3s 未退出升级 `SIGKILL`，批量取消无僵尸进程；迟到事件、审批帧与结果文件被丢弃，终态后审批返回 409 `GW_TASK_TERMINAL`。`gw_task_execution` 记录 `cancel_requested_at`（首次写入不覆盖）、`process_exited_at` 与 `exit_code`。

实现：`server.mjs` 统一 `rejectPendingApprovals`（终态落库后再唤醒等待者，避免运行时抢先写失败结果）、取消路由自动拒绝审批、审批路由终态保护与最新状态复核；终态迁移时若 DSH 进程仍存活则只记 `cancel_requested_at`，由 `runtime.onProcessExit` 在进程真正退出后补 `process_exited_at/exit_code` 并清理迟到结果文件；`dshProcess.mjs` 在 `abort()`/进程退出时记录时间戳；`memory.mjs`/`mysql.mjs` 新增 `markCancelRequested` / `markProcessExited` / `getExecution`。测试夹具 `fake-dsh-runaway.mjs` 支持 `FAKE_DSH_IGNORE_TERM=1` 与周期性事件。

### W2-B3 超时、排队与共享配额

**主责**：Node　**估算**：2pd　**优先级**：P1　**依赖**：A2、B1　**状态**：已完成

**目标**：并发、排队、超时和配额在多副本下口径一致，不因进程或实例重启失效。

**实施内容**

- 租户活跃任务计数改为查询 `gw_task` 非终态数量，不再依赖单实例内存 Map。
- 全局并发由进程池控制；单租户并发按 M0 推荐值默认 4；超限返回 429 `GW_QUOTA_EXCEEDED`。
- 排队超时返回明确错误码（新增 `GW_QUEUE_TIMEOUT` 并同步 OpenAPI）。
- 任务级 `deadlineAt` 与默认超时在恢复时重建；超时走 B2 的取消路径。
- 日任务量、工具调用、单文件大小、token 预算保留配置位；W2 先落并发、超时和工具调用。

**验收标准**

- 第 5 个同租户任务按配置排队或 429；排队超时返回 `GW_QUEUE_TIMEOUT`。
- 两个网关实例看到同一租户活跃数，不出现双倍配额。
- 超时任务进程退出，后续任务正常执行。
- 新增 `gateway/test/quota-shared.test.mjs`。

**验证记录（2026-12-05）**

```bash
cd gateway
node --test test/quota-shared.test.mjs
# 4 项：3 通过 / 1 跳过（MySQL 用例默认跳过）

INLOE_TEST_MYSQL=1 INLOE_DB_PASSWORD=... node --test test/quota-shared.test.mjs
# 4 通过 / 0 跳过（含真实 MySQL 双仓储共享计数用例）

npm test
# 93 项：81 通过 / 12 跳过 / 0 失败

INLOE_TEST_MYSQL=1 INLOE_DB_PASSWORD=... INLOE_TEST_REDIS_URL=... npm test
# 93 通过 / 0 跳过 / 0 失败

npm run e2e    # PASS
npm run drill:c3   # pass=true（8 并发滚动重启不受默认配额调整影响）
```

实现：`store/memory.mjs`、`store/mysql.mjs` 新增 `countActive(tenantId)`（按 `gw_task` 非终态计数），`tasks.mjs` 透传；建任务配额改用该计数，默认 `INLOE_MAX_ACTIVE_TASKS_PER_TENANT` 由 8 调整为 4（M0 推荐值）。`server.mjs` 将进程池内部 `GW_DSH_QUEUE_TIMEOUT` 统一映射为对外 `GW_QUEUE_TIMEOUT`；任务级 `deadlineAt`/默认超时沿用已落库的 `timeoutAt`，恢复时重建并走 B2 取消链路。OpenAPI 同步新增 `GW_QUEUE_TIMEOUT` 与多副本配额口径说明；`scripts/drill-c3.mjs` 显式设置租户上限 16，避免演练受默认值影响。测试行已清理，临时 Redis 已删除。

### W2-B4 进程崩溃隔离与并发压测

**主责**：Node/QA　**估算**：4pd　**优先级**：P1　**依赖**：B1–B3　**状态**：已完成（本地等效冒烟；30min 长稳与真实 Key 冒烟列 M1）

**目标**：单任务崩溃不影响其他任务；给出 W2 资源与取消基线。

**实施内容**

- 子进程异常退出只将所属任务置 `FAILED`，池补位，其他任务继续。
- 网关 `SIGTERM` 时停止接单、取消排队任务、终止所有子进程；`SIGKILL` 后由 A4 恢复策略兜底。
- 新增 `gateway/scripts/load-test.mjs`：用 fake DSH 跑 8 并发 30min、16 并发 30min，记录 RSS、冷启动、P95、成功率、取消时延。
- 真实 DSH 只做 1–2 个任务 smoke，不做长时间真实模型压测，避免不可控成本。
- 输出 `docs/W2-压测报告.md`，含单进程 RSS、池上限、取消时延和成本测算模板。

**验收标准**

- 杀掉一个子进程，只有对应任务失败，其余任务完成。
- 8 并发取消 ≤5s；16 并发无跨任务串扰、无僵尸进程。
- 压测报告给出池大小与内存建议，支撑 M1 出口。

**不做**：不在 W2 消耗大量真实模型 token 做压测；完整 2 倍真实模型压测放 M3。

**验收记录（2026-12-05）**

- 崩溃隔离：`test/crash-isolation.test.mjs` 2/2 通过。SIGKILL 单个子进程 → 仅该任务 `FAILED GW_DSH_PROCESS_EXITED`，同批其余任务 COMPLETED；16 并发 1033 任务逐一校验结果归属，无串扰；子进程启动=退出、无僵尸。
- 压测脚本：`gateway/scripts/load-test.mjs`（`npm run load-test`），支持并发/时长/取消比例/池上限/租户数/真实 DSH 开关；输出 JSON。
- 本地 45s 冒烟：8 并发单租户（969 完成/137 取消/0 失败，P95 368ms，取消 P95 52ms，网关峰值 105MB、8 子进程合计 367MB）；16 并发双租户 M0 默认池 8/租户 4（1030 完成/147 取消/0 失败，P95 1035ms，取消 P95 52ms，网关峰值 120MB，僵尸 0）。
- SIGTERM：按 C3 定案——停接单（503 `GW_DRAINING`）、在途尽量完成，drain 超时才关闭池并终止本地子进程；排队任务留待其他副本租约接管（与 ticket 原文"取消排队任务"的差异已在报告中说明）。
- 真实 DSH：握手成功（deepseek-official/deepseek-flash），轮次因环境缺 `DEEPSEEK_API_KEY` 失败（`no API key for provider route`）；待 M1 注入 Key 后补 1–2 任务冒烟。
- 修复：`quota-shared.test.mjs` 的 MySQL 用例改用 `tenant_002/project_101`，避免与其他并行 MySQL 用例在 tenant_001 上互相抬升活跃计数。
- 报告：`docs/W2-压测报告.md`（方法、结果、30min 命令、成本模板、限制）。门控全量回归 95/95 通过；测试数据已清理，临时 Redis 已删除。

---

## Epic C：双副本无串扰

### W2-C1 网关无状态化与双副本共享状态

**主责**：Node/SRE　**估算**：3pd　**优先级**：P0　**依赖**：A2、A3、B1　**状态**：已完成

**目标**：两个网关副本共享任务、审批、事件；客户端不需要粘性会话。

**实施内容**

- 新增 `deploy/k8s/gateway.yaml`：Deployment 2 副本、Service、ConfigMap、Secret 引用、PodDisruptionBudget。
- 增加 `/readyz`：检查 MySQL、Redis、进程池可用；滚动发布时先置未就绪再退出。
- 去掉所有单实例假设：`taskTimeouts`、`pendingApprovals`、`executions` 只做本实例缓存，事实以 MySQL 为准。
- SSE 可落在任意副本；事件通过 Redis Pub/Sub + MySQL 回放补齐。
- `healthz` 增加实例 ID、副本名、当前进程数，便于排障。

**验收标准**

- A 副本建任务，B 副本查询、审批、取消均成功；SSE 在 B 能收到 A 产生的事件。
- 两个副本同时运行时，任务、审批、事件不串。
- 杀掉一个副本，另一个副本继续服务；重连 SSE 可补齐断档。

**验证记录（2026-12-05）**

```bash
cd gateway
npm test
# 81 项：72 通过 / 9 跳过 / 0 失败

docker run --rm -d --name inloe-c1-redis -p 127.0.0.1:6379:6379 redis:7-alpine
INLOE_TEST_MYSQL=1 INLOE_DB_HOST=127.0.0.1 INLOE_DB_PASSWORD=... \
INLOE_TEST_REDIS_URL=redis://127.0.0.1:6379 npm test
# 81 通过 / 0 跳过 / 0 失败（含真实 MySQL+Redis 跨副本审批用例）

node --test test/multi-replica.test.mjs
# 6 项（默认 5 通过 / 1 跳过）：B 审批 A 执行、B 取消 A 待审批、恢复跳过远端新鲜任务、
# 副本退出后 B 继续服务并接管残留任务、/readyz 与 draining、/healthz 副本字段

node scripts/probe-dsh.mjs
# {"ok":true,"provider":"deepseek-official","model":"deepseek-flash"}
```

结果：`gw_task` 新增 `owner_instance_id/owner_heartbeat_at` 与索引，创建/接管时原子认领，`INLOE_OWNER_LEASE_MS`（默认 30s）心跳续约；启动恢复与周期扫描只接管无主/过期任务，心跳新鲜的远端任务跳过，执行记录关闭按 `taskIds` 限定，不再误伤其他副本。`gw:control` 控制频道按目标副本投递 `approval_resolved`/`cancel`，任意副本可审批/取消并唤醒持有副本；B 的 SSE 通过 Redis 通知 + MySQL 回放收到 A 产生的全部事件。`/readyz` 检查恢复、MySQL、Redis 与进程池，SIGTERM 先置 draining；`/healthz` 输出实例 ID、Pod 名与运行时进程数。`deploy/k8s/gateway.yaml` 提供 2 副本、Service、ConfigMap、Secret 引用、PDB 与探针。测试任务行与临时 Redis 已清理。

实现：`src/store/memory.mjs`/`mysql.mjs` 新增 `claimTask/touchTaskOwners/ping`，执行记录关闭支持 `taskIds`；`src/server.mjs` 增加归属心跳、孤儿扫描、控制面处理与路由远端分派；`src/broadcast/redis.mjs` 增加 `gw:control`、`subscribeControl/publishControl/ping`；`src/index.mjs` SIGTERM 先 draining。迁移 `db/migrations/20261205_cluster_owner.sql` 与 `db/schema.sql` 同步。

**不做**：滚动发布演练、preStop 等待在途请求与跨副本并发幂等归 C2/C3。

### W2-C2 跨副本幂等与并发控制

**主责**：Node　**估算**：2pd　**优先级**：P0　**依赖**：A2、C1　**状态**：已完成

**目标**：并发审批、审批与取消竞争、重复建任务在双副本下仍幂等。

**实施内容**

- 所有状态迁移使用条件更新或行锁；冲突时返回当前状态，不覆盖终态。
- 同一 `approvalId` 并发提交只生效一次；重复请求返回 `replayed=true`。
- `approve` 与 `cancel` 竞争时，先到者决定终态，后到者得到 409 或当前状态。
- `clientRequestId` 唯一键冲突时读取已有任务返回，不重复入队。
- 新增错误码同步 OpenAPI（如 `GW_STATE_CONFLICT`）。

**验收标准**

- 100 个并发重复审批只产生一条有效审批记录和一次状态迁移。
- 审批与取消同时到达，只产生一个终态，不出现 `COMPLETED → CANCELLED`。
- 并发建任务同一幂等键只产生一个 taskId。
- 集成测试覆盖两个网关实例。

**验证记录（2026-12-05）**

```bash
cd gateway
npm test
# 86 项：75 通过 / 11 跳过 / 0 失败

INLOE_TEST_MYSQL=1 INLOE_DB_HOST=127.0.0.1 INLOE_DB_PASSWORD=... \
INLOE_TEST_REDIS_URL=redis://127.0.0.1:6379 npm test
# 86 通过 / 0 跳过 / 0 失败（含真实 MySQL 并发审批与建任务用例）

INLOE_TEST_MYSQL=1 INLOE_DB_PASSWORD=... node --test test/concurrency.test.mjs
# 5 项全部通过：双副本 100 并发重复审批、审批/取消竞争、同幂等键并发建任务、
# MySQL 50 并发审批、MySQL 取消与审批竞争

npm run e2e   # PASS
```

结果：审批落库在同一事务内先锁任务行再锁审批行；同一 `approvalId` 只有首个请求写入决策与 `APPROVAL_RESOLVED` 事件，其余 `replayed=true`。任务已终态时未决审批返回 409 `GW_TASK_TERMINAL`，已决审批仍按幂等回放。状态迁移冲突统一为 409 `GW_STATE_CONFLICT`，取消与完成/超时竞争先到者生效，后到取消返回当前状态并带 `conflict: true`，不覆盖终态。`clientRequestId` 由 `uk_gw_task_request` 唯一键兜底，并发建任务只产生一个 taskId；幂等重放只在持有副本续挂超时，避免非持有副本重复计时。修复了事务内二次借连接导致的连接池自锁：事务内读取改用当前连接（`#loadTask`）。

实现：`src/stateMachine.mjs` 非法迁移改 `GW_STATE_CONFLICT`；`src/store/mysql.mjs` 新增 `#loadTask`，`resolveApproval` 加任务行锁与终态校验，重复键回查在释放连接后重试；`src/store/memory.mjs` 同步终态校验；`src/server.mjs` 审批/取消竞争返回当前状态，幂等重放仅持有副本挂超时。新增 `test/concurrency.test.mjs`；OpenAPI 同步 `GW_STATE_CONFLICT` 与 409 说明。测试行已清理，临时 Redis 已删除。

**不做**：滚动发布与故障演练归 C3。

### W2-C3 滚动发布、摘流与双副本故障演练

**主责**：SRE/QA　**估算**：3pd　**优先级**：P1　**依赖**：C1、C2　**状态**：已完成

**目标**：滚动重启和单副本故障下不丢任务、不重复审批。

**实施内容**

- Deployment 配置 `preStop`、`terminationGracePeriodSeconds`、readiness 探针；先停止接单，再等待在途请求结束。
- 网关收到 `SIGTERM` 后进入 draining：`/readyz` 失败，排队任务保留，运行中任务按策略处理，超时后退出。
- 演练：8 并发任务运行中滚动重启；随机杀一个 Pod；SSE 客户端断线重连。
- 记录任务丢失数、重复审批数、SSE 断档时长、恢复时间。

**验收标准**

- 滚动重启期间无任务丢失、无重复审批；未完成任务要么完成，要么明确失败并有错误码。
- 杀一个 Pod 后另一副本接管，SSE 重连补齐事件。
- 演练报告纳入 M1 验收材料。

**验证记录（2026-12-05）**

```bash
cd gateway
npm test
# 89 项：78 通过 / 11 跳过 / 0 失败（新增 test/draining.test.mjs 3 项）

INLOE_TEST_MYSQL=1 INLOE_DB_PASSWORD=... INLOE_TEST_REDIS_URL=redis://127.0.0.1:6399 npm test
# 89 通过 / 0 跳过 / 0 失败

INLOE_DB_PASSWORD=... INLOE_TEST_REDIS_URL=redis://127.0.0.1:6399 npm run drill:c3
# pass=true，结果写入 docs/W2-C3-演练结果.json
```

实测：8 个并发任务全部完成，丢失 0、重复审批 0；SIGTERM 排空 414ms、新副本就绪 518ms；SSE 重连 B 回放 19 条事件、`seq` 无缺口；`kill -9` 持有副本后 4764ms 被接管，终态 `FAILED`/`GW_RECOVERED_ORPHAN`。报告见 `docs/W2-C3-演练报告.md`。

实现：`src/index.mjs` 的 SIGTERM/SIGINT 改为异步排空（置 draining → `waitForIdle` → `closeSse` → `server.close` + 强制退出兜底）；`src/server.mjs` 新增 `waitForIdle`、`closeSse`、draining 时创建接口返回 503 `GW_DRAINING`；`deploy/k8s/gateway.yaml` 已含 `maxUnavailable: 0`/`maxSurge: 1`、`terminationGracePeriodSeconds: 60`、`preStop`、`/readyz` 探针、PDB 与 `INLOE_DRAIN_TIMEOUT_MS=30000`。新增 `test/draining.test.mjs` 与 `scripts/drill-c3.mjs`（含按 taskId 清理并打印计数）。演练数据已清理，临时 Redis 已删除。

---

## Epic D：对象存储与压测环境准备（并行）

### W2-D1 staging 对象存储环境与桶策略

**主责**：SRE　**估算**：1pd　**优先级**：P1　**依赖**：无　**状态**：产品已定 MinIO；本地 dev 与 Docker 测试栈桶策略已完成（版本/生命周期/私有/预签名 smoke 通过）；staging 集群落盘与加密待部署

**目标**：在 staging 提供 S3 兼容对象存储，供 W4 直传链路和 W2 压测使用。

**实施内容**

- 对象存储产品明确为 MinIO（2026-12-06），S3 兼容，桶 `inloe-staging`。
- 已落地：版本控制开启；当前版本 90 天过期；非当前版本 30 天过期并清理过期删除标记；桶私有，仅预签名访问；密钥只走环境变量。
- 容器化环境增加 `INLOE_OBJECT_STORAGE_PUBLIC_ENDPOINT`：内网 endpoint 用服务名，预签名 URL 用浏览器可达地址。
- 待部署：K8s staging 的 MinIO 实例/持久卷、服务端加密（SSE-KMS 或卷级加密）、备份与容量规划。
- 提供 `deploy/docker-compose.object-storage.yml` 或平台申请单说明，包含网络与账号申请步骤。

**验收标准**

- 从 Java 运行环境可完成预签名 PUT/GET smoke。
- 桶非公开；生命周期规则可见；密钥只在环境变量或 Secret。
- 文档记录桶名、区域、端点、责任人和清理方式。

### W2-D2 Java 对象存储适配与上传校验 PoC

**主责**：Java　**估算**：3pd　**优先级**：P1　**依赖**：D1　**状态**：已完成（客户端/服务/业务接口/元数据落库/建任务桥接均实测；本地与 Docker 测试栈 MinIO 桶策略及预签名直传 E2E 通过；staging 集群待部署）

**目标**：验证“鉴权后签发预签名 URL → 直传 → HEAD 校验 → 元数据落库”的链路，不替换现有工作台上传。

**实施内容**

- 新增 `ObjectStorageClient` 接口与 S3 兼容实现；支持 `presignPut/presignGet/head/delete`。
- 对象键规范：`{tenantId}/{projectId}/{taskId}/{fileId}`；未建任务时用临时前缀，建任务后绑定。
- 上传完成后校验大小、Content-Type、hash 与归属；不通过则标记失败并删除对象。
- 文件元数据写 `bid_document` 或新增映射表，保留 `storage_key`、`content_hash`、租户/项目。
- 现有 `/internal/files` 文本链路保留为回退，不删。

**验收标准**

- 20MB 文件预签名直传成功；hash/大小不匹配被拒绝。
- 跨租户/跨项目引用返回 403；预签名 URL 过期不可用。
- 对象删除与元数据状态一致；仓库无静态密钥。
- 新增 Java 测试与一份 smoke 脚本。

### W2-D3 压测环境、脚本与成本基线

**主责**：QA/SRE　**估算**：2pd　**优先级**：P1　**依赖**：无　**状态**：脚本/指标/报告已完成；30min staging 长稳待环境

**目标**：W2 压测可重复执行，能输出容量和成本基线。

**实施内容**

- 固化 staging 压测环境：MySQL/Redis/网关/Java 可一键起；模型用 mock 或 fake DSH。
- 扩展 `gateway/scripts/load-test.mjs`：参数化并发、时长、任务类型、取消比例；输出 JSON + 摘要。
- 指标：建任务到终态 P95、成功率、取消时延、进程 RSS、冷启动、队列深度、每任务工具调用数。
- 成本模板：模型 token 单价 × 任务平均 token + 计算/存储成本，留出真实单价填写位。

**验收标准**

- 一条命令可跑 8 并发 30min 和 16 并发 30min，产出可复现报告。
- 报告包含 P95、成功率、取消时延、内存与成本测算。
- 测试数据可一键清理，不污染 staging 业务数据。

**D 组验证记录（2026-12-05）**

- D1：本地用 MinIO 容器（`deploy/docker-compose.object-storage.yml`，API 9100 / Console 9101）验证桶创建与预签名访问；凭据由 `MINIO_ROOT_USER/PASSWORD` 环境变量注入，仓库无静态密钥；国内拉取使用华为云 DDN 镜像后本地打标签。staging `inloe-staging` 的加密/版本/生命周期待平台确认。
- D2：新增 `storage/` 包：`ObjectStorageClient`、`S3ObjectStorageClient`（自研 SigV4，零第三方依赖）、`ObjectStorageService`（范围与大小/类型/SHA-256 校验，失败删除）、`ObjectKeys`（键规范与穿越防护）、`ObjectStorageConfig`（默认关闭）。对象键 `{tenant}/{project}/{taskId}/{fileId}`，未建任务用 `_incoming`。新增 `api/scripts/object-storage-smoke.sh` 与 8 个测试（4 单元 + 4 MinIO 门控）。
- D2 业务入口：`FileController`/`FileUploadService` 提供 `/api/files/presign`、`/{fileId}/complete`、`/{fileId}`；`DocumentStore`/`JdbcDocumentStore` 落 `bid_document`（PARSING→READY/FAILED，含 `storage_key/size_bytes/content_type/etag/task_id/runtime_file_id/failure_reason`）；`DocumentBridge` 在建任务时把 READY 文件下载、Tika 转文本、交网关并回填 task_id；迁移 `db/migrations/20261205_object_storage.sql` 与 `db/schema.sql` 同步。
- 实测：2MB、20MB 预签名 PUT/GET/HEAD/校验通过；hash/类型不符自动删除；过期 URL 403；跨租户/穿越被拒；`FileUploadServiceTest` 5/5；`mvn -o test` 21 项（17 通过 / 4 跳过），门控 MinIO 后 21/21；迁移与 schema 各连跑 2 次 0 错误；OpenAPI 契约 5/5。文档见 `docs/W2-D2-对象存储PoC.md`。
- D3：`gateway/scripts/load-test.mjs` 已覆盖并发/时长/取消比例/租户数与 JSON 报告；30min 正式跑与队列深度指标待 staging。

**D 组验证记录（2026-12-06，MinIO 定案）**

- 对象存储产品定为 MinIO。dev 桶与 Docker 测试栈桶均开启：版本控制、当前版本 90 天过期、非当前版本 30 天过期 + 清理删除标记、私有访问。
- `object-storage-smoke.sh` 对 dev MinIO（9100）重跑通过；Docker 测试栈（9102）经 `/api/files/presign` → 直传 PUT 200 → `/complete` READY（11B，SHA-256 一致）全链路通过，冒烟对象已清理。
- 新增 `INLOE_OBJECT_STORAGE_PUBLIC_ENDPOINT`：容器内 endpoint 用 `http://minio:9000`，预签名 URL 改用 `http://127.0.0.1:9102`；服务端 HEAD/GET/删除仍走内网，避免容器内访问外部地址。
- 测试栈 `deploy/docker-compose.test.yml` 已加入 MinIO 服务（9102/9103）与桶初始化；详见 `docs/本地Docker测试环境访问清单.md`。

**M1-A1 孤儿进程回收（2026-12-06）**

- 看门狗：每个网关最多一个 detached 子进程，DSH 子进程启动时登记 pid；网关被 SIGKILL（IPC 断开）或 reparent 后 SIGKILL 登记进程，正常退出前逐个 untrack。
- 启动清扫：`INLOE_RUNTIME=dsh` 时先扫描 `ppid=1` 的 DSH 进程，读环境标记 `INLOE_GW_OWNER_PID`；owner 已死才回收，owner 存活（同机第二实例）不动；Linux 读 `/proc/<pid>/environ`，macOS 用 `ps eww`。
- 验证：`test/orphan-reaper.test.mjs` 5 项全绿，含真实网关子进程被 SIGKILL 后 fake DSH 随看门狗退出的接线测试；网关全量 162 项（148 通过 / 14 跳过）；本机 DSH 运行时启动日志 `orphan sweep scanned=650 matched=0`。

**M1-A2 可观测性（2026-12-06）**

- `/metrics` 新增：`gw_task_total{outcome}`、`gw_task_duration_seconds`、`gw_task_queue_seconds`、`gw_approval_total{decision,mode}`、`gw_approval_wait_seconds`、`gw_turn_retries_total{reason}`、`gw_result_salvage_total(_repairs_total)`、`gw_model_tokens_total{kind}`、`gw_errors_total{code}`、`gw_instance_info`、`gw_approvals_pending`、`gw_store_ok`。
- 仪表埋点：任务终态统一在 `onTransition` 计数；人工/自动/系统审批分别记 `manual/auto/system`；重试与抢救在 DSH 运行时记录；token 取自 `assistant/message.usage`。
- 日志关联：失败/超时日志带 taskId，DSH stderr 前缀 `[dsh <taskId>]`；实例标识见 `/healthz` 与 `gw_instance_info`。
- 交付物：`deploy/observability/prometheus-scrape.example.yml`、`gateway-alerts.yml`（12 条告警）、`docs/W2-A2-可观测性.md`。
- 验证：网关全量 166 项（152 通过 / 14 跳过 / 0 失败）；`metrics-module` 3 项 + `metrics` 3 项覆盖直方图分桶、终态去重、人工审批时延与存储故障。YAML 经 `ruby -ryaml` 校验通过。

---

## M1 出口检查

- [ ] 网关重启后任务详情、审批、结果可查；非终态任务有明确归宿。
- [ ] 每任务独立 DSH 进程；8 并发取消 ≤5s；单任务崩溃不影响其他任务。
- [x] 网关被 SIGKILL 后 DSH 子进程不残留（detached 看门狗 + 启动孤儿清扫，2026-12-06 验证）。
- [x] `/metrics` 覆盖任务时延、审批时延、队列、重试、token、错误码，附抓取与告警样例（2026-12-06）。
- [ ] 双副本下建任务、审批、取消、SSE 不串；滚动重启不丢任务、不重复审批。
- [ ] 8/16 并发压测报告完成，池大小与内存建议可核算。
- [ ] staging 对象存储预签名链路 smoke 通过，桶策略与生命周期就绪（本地 dev 与 Docker 测试栈已通过；K8s staging 待部署）。
- [ ] 既有网关 93 项、Java 8 项、OpenAPI 漂移检查全绿。
