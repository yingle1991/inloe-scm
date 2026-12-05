# INLOE × DSH POC（INLOE-DSH-POC）

对应《基于 DeepSeek Harness（DSH）的技术架构与实施设计 V2.0》第 12 章。目标只有一条：
**用户上传一份招标文件 → Java 创建任务 → DSH 调度数字员工 → 调用文件解析工具 → 返回结构化招标分析结果。**

## 1. 工程结构

```text
INLOE-DSH-POC/
├── gateway/                  DSH 集成适配网关（Node，零第三方依赖）
│   ├── src/server.mjs        六个内部 API + SSE + 审批应答 + 超时/配额
│   ├── src/tasks.mjs         任务存储与九态推进
│   ├── src/stateMachine.mjs  九态封闭状态机
│   ├── src/events.mjs        事件总线（seq 连续 + Last-Event-ID 续传）
│   ├── src/runtime/mock.mjs  确定性模拟运行时（无凭据也能跑通）
│   ├── src/runtime/dsh.mjs   真实 DSH stdio JSON-RPC 适配
│   ├── src/scope.mjs         任务文件作用域（scope 文件 + 入队前文件校验）
│   ├── test/                 契约 + 沙箱 + 超时/配额 + 上传归属 + 超时/取消补偿 + OpenAPI 漂移测试（UDS 真实 HTTP 层）
│   └── scripts/e2e.mjs       端到端链路脚本（probe-tool.mjs 验证插件树工具）
├── plugins/inloe-demo-plugin/ 演示插件（T1/T1/T3 三个工具 + src/sandbox.mjs 路径围栏）
├── plugins/inloe-dsh-plugin/  DSH 插件树挂载版（cordis 插件，真实轮次调用）
├── api/                      Spring Boot 业务主系统（JDK 17）
├── dsh-runtime/              官方 @deepseek-ai/dsh 安装目录（已安装 0.2.2-rc.5）
├── db/schema.sql             POC 表集（MySQL 8.0）
├── deploy/                   Docker Compose 与 Dockerfile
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
| MySQL | 8.0 | 仅正式链路需要，POC 单机跑通不依赖 |

## 3. 快速开始（不需要模型凭据）

```bash
cd gateway
npm test          # 契约 + 沙箱 + 超时/配额 + 上传归属 + 补偿 + OpenAPI：42 项，全绿预期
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

## 5. 内部 API

| 接口 | 方法 | 说明 |
| --- | --- | --- |
| /internal/files | POST | 文件接入（须带 `x-inloe-tenant`，归属元数据落盘；POC 用 JSON 承载，生产改对象存储直传） |
| /internal/agent/tasks | POST | 创建任务，`clientRequestId` 幂等 |
| /internal/agent/tasks/{id} | GET | 查询状态、审批、结果 |
| /internal/agent/tasks/{id}/cancel | POST | 取消 |
| /internal/agent/tasks/{id}/approve | POST | 提交审批，`approvalId` 幂等 |
| /internal/agent/sessions/{id} | GET | 会话元信息 |
| /internal/agent/tasks/{id}/events | GET | SSE 事件流，支持 `Last-Event-ID` |

调用方身份通过 `x-inloe-tenant` 头传递，与请求体 `tenantId` 不一致直接 403。

完整契约见 [docs/openapi.json](docs/openapi.json)：OpenAPI 3.0.3，覆盖上述网关内部 API 与 Java `/api/tasks` 对外 API（含错误码、九态枚举、九种事件、SSE 帧格式与请求/响应示例）。`npm test` 内含契约漂移检查：路由覆盖、状态/事件枚举、`$ref` 可解析、示例符合 schema。

## 6. 状态与事件

九态：`CREATED → AUTHORIZED → QUEUED → RUNNING → (WAITING_APPROVAL → RUNNING) → COMPLETED`，另有 `FAILED / CANCELLED / TIMEOUT` 终态。终态不可迁出，迟到结果被丢弃。

九种事件：`TASK_STATE_CHANGED`、`AGENT_STEP_STARTED/ENDED`、`TOOL_CALL_STARTED/ENDED`、`APPROVAL_REQUIRED/RESOLVED`、`RESULT_READY`、`ERROR_RAISED`。

任务级超时：建任务可传 `context.deadlineAt`（必须是未来时间、距当前不超过 `INLOE_MAX_DEADLINE_MS`，默认 24h），未传则按 `INLOE_TASK_TIMEOUT_MS`（默认 300s）计时。到期后 `QUEUED/RUNNING/WAITING_APPROVAL` 均可转 `TIMEOUT`，在途审批自动拒绝，只中止对应会话的等待，同进程其他任务继续运行；迟到结果与迟到审批帧被丢弃。补偿策略：超时/取消会关闭会话并丢弃该会话全部迟到帧；若进程内已无其他活跃会话，则终止 DSH 进程以真正停掉模型轮次（`INLOE_DSH_ABORT_REAP=never` 可关闭，默认 `idle`）。

配额：租户未终结任务数超过 `INLOE_MAX_ACTIVE_TASKS_PER_TENANT`（默认 8）时建任务返回 429 `GW_QUOTA_EXCEEDED`；单任务工具调用超过 `INLOE_MAX_TOOL_CALLS_PER_TASK`（默认 16）时报 `GW_TOOL_QUOTA_EXCEEDED`（网关 ctx 与 DSH 插件树双处计数）。

## 7. 业务侧与数据库

```bash
cd api && mvn spring-boot:run            # 8080，需 JDK 17
mysql -u root -p < db/schema.sql         # 10 张 POC 表
cd deploy && docker compose up -d        # 容器编排
```

Java 侧只做业务：权限、任务落库、审批流、审计。不持有提示词、不直连 DSH。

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

- **模型凭据**：有效 `sk-` key 下真实轮次已端到端跑通（deepseek-flash，审批→COMPLETED 约 15~20s），模型仅依据注入的原文作答。无 key 时轮次以 `no API key` 失败、任务转 FAILED（不再悬挂）。
- **插件树挂载**：已把 `plugins/inloe-dsh-plugin` 注册进 sdk profile（patch 层 insert 本地路径），真实轮次由模型直接调用 `inloe_project_query` / `inloe_result_submit`；T3 工具经 `approval/request` 回到客户端，`allowed-once` 后结果落盘 `INLOE_RESULT_ROOT/<taskId>.json`。
- **agent profile**：已用 profile patch 关闭 bash/pwsh/fs/web 等通用工具（`deploy/cordis.patch.sdk.yml`），仅保留业务白名单与只读 `working_directory`；提示词已版本化（`gateway/src/prompts/bid-review.mjs`，`bid-review/v1`，结果携带 `promptVersion`）。
- **文件沙箱**：DSH 自身 `sandbox-policy` 默认 `read-only`（纵深防御）；INLOE 工具走独立围栏——建任务时校验并落 `INLOE_SCOPE_ROOT/<taskId>.json` 白名单，工具按 `sess_<taskId>` 读取 scope，只允许存储根下的直接子文件，拒绝绝对路径/`..`/子目录/符号链接，读限 2MB、写限 1MB，结果原子写。相关环境变量：`INLOE_SCOPE_ROOT`、`INLOE_MAX_DOCUMENT_BYTES`、`INLOE_MAX_RESULT_BYTES`。
- **超时后轮次终止**：DSH 0.2.2-rc.5 没有 `session/cancel`。补偿策略：中止时关闭该会话（迟到事件、审批与结果全部丢弃），且当进程内无其他活跃会话时终止 DSH 进程，实际停止模型轮次、避免继续计费；有并发任务时只能本地中止，轮次可能跑完（`INLOE_DSH_ABORT_REAP=never` 可关闭进程回收）。后续任务会自动拉起新进程。
- **上传归属**：上传必须携带 `x-inloe-tenant`，归属元数据落 `INLOE_FILE_OWNER_ROOT`（默认 `data/file-owners`）；建任务时校验 fileId 归属租户与任务租户一致，跨租户引用或缺失归属元数据一律 403 `GW_FILE_FORBIDDEN`。文件尚未绑定项目，生产建议改对象存储直传并在 ACL 中绑定租户+项目。
- **Java 侧**：已验证 `mvn package`、启动、`/actuator/health` 与经 Java 的完整审批链路；MySQL 落库已启用（任务/事件/审批/审计，终态后补拉 `RESULT_READY`）。
- **容器编排**：已用 docker compose 起 MySQL/Redis/网关/Java 四容器，建表、健康检查、跨容器 SSE 与审批链路均实测通过（验证时 api 镜像用本机 JDK17 基座装载已构建 jar，仓库 Dockerfile 未改）。
- **Session 恢复**：同一 sessionId 跨进程复用已实测；新进程 `session/resume` 后可复述前序对话（`gateway/scripts/probe-resume.mjs`）。
- **镜像构建**：`deploy/Dockerfile.gateway-dsh`（node:24-slim + 官方 DSH + profile patch）已构建为 `inloe-gateway-dsh:test` 并通过容器化 E2E（`gateway/scripts/e2e-remote.mjs`：COMPLETED、2 条条款、`promptVersion=bid-review/v1`）。