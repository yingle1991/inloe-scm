# INLOE × DSH POC（INLOE-DSH-POC）

对应《基于 DeepSeek Harness（DSH）的技术架构与实施设计 V2.0》第 12 章。项目最初目标是打通
**用户上传一份招标文件 → Java 创建任务 → DSH 调度数字员工 → 调用文件解析工具 → 返回结构化招标分析结果**；
现已扩展为 INLOE 招采平台试点工程：统一承载招标文件分析、企业标注清单、标书评标流程与标书撰写、招采问数、千帆知识库、视频知识与 HR 数字员工等能力。

> 文档版本：2026-12-20。当前 K8s `inloe-poc` 运行镜像：`inloe-api:k8s-general1`、`inloe-gateway:k8s-general1`、`inloe-web:k8s-general1`；当前 K8s 数据库 54 张表（迁移至 `20261230_annotation_amount_scope.sql`）；仓库新增 `20261231_ledger_contract.sql`（履约台账）与 `20261232_datahub.sql`（轻量只读数据中台 5 张表及 `ledger_contract` 数据集元数据），共 60 张表，待部署。
> 本文第 4 节按模块保留完整功能与实测记录；第 0 节给出面向新人的整体架构速览。

## 0. 整体架构总览（2026-12-20）

### 0.1 系统定位与组成

| 组件 | 技术栈 | 角色与边界 |
| --- | --- | --- |
| `inloe-web`（独立仓库 `../inloe-web`） | Vue 3 + Vite 6 + Element Plus + nginx | 管理端 SPA：标注清单、覆盖率看板、数字员工、知识库、视频知识；静态资源由 nginx 托管，同源反代 `/api`、`/logout`、`/workbench` 到 Java API |
| `inloe-api` | Spring Boot 3.2 / JDK 17 / JdbcTemplate | 业务主系统：登录与会话、组织级数据权限、任务编排与投影、审批、审计、标注清单、标书域、问数、知识库、视频知识、HR 工具、模型服务商配置、对象存储预签名 |
| `inloe-gateway` | Node 24（`mysql2` + `node:test`） | DSH 集成适配网关：内部 API、九态任务状态机、事件/SSE、审批等待、模型配置注入、进程池与看门狗、结果归一化与抢救、能力目录与技能管理 |
| `dsh-runtime` + `plugins` | `@deepseek-ai/dsh@0.2.2-rc.5` + cordis 插件 | 每任务一个 DSH 子进程；`plugins/inloe-dsh-plugin` 按 profile 白名单挂载工具，`plugins/inloe-demo-plugin` 提供本地工具与 scope 沙箱 |
| 基础设施 | MySQL 8 / Redis 7 / MinIO | MySQL 存业务表 + 网关任务/审批/事件/执行表；Redis 仅做多副本 Pub/Sub 广播与控制通知；MinIO 提供 S3 兼容预签名直传 |
| 外部能力 | 模型服务商、千帆 OpenAPI、zc-mcp-gateway、宿主机桥接 | OpenAI 兼容/DeepSeek 模型；千帆知识库与 xiaoe OCR（8847）；招采数仓 MCP（8710）；宿主机 `hr-bridge`（18710）与 `video-provider`（18100） |

### 0.2 总体架构图

```text
浏览器
 ├─ 管理端 SPA（inloe-web：/checklists /coverage /agents /knowledge /videos）
 └─ 服务端渲染工作台（inloe-api：/、/workbench/**）
        │ 同源 Cookie 会话 + CSRF
        ▼
inloe-web（nginx :80，2 副本）
 ├─ /                         → 静态 SPA（try_files 回退 index.html）
 └─ /api /workbench /logout   → inloe-api :8080（SSE 路径关闭缓冲、长读超时）
        │
        ▼
inloe-api（Spring Boot :8080，业务主系统）
 ├─ auth/org/model           登录/角色/组织树权限/模型服务商与备用模型/审计脱敏
 ├─ web/gateway/persistence  任务编排、审批投影、SSE、网关客户端、任务/审计查询
 ├─ annotation               企业标注清单、版本快照、金额区间与项目绑定（W4）
 ├─ bid                      文档解析/条款/事前审核/评标流程编排/模板画布/标书撰写/导出
 ├─ ask/data/knowledge       招采问数、zc 数仓 MCP、千帆知识库
 ├─ video                    视频解析管线、切片、检索/问答、千帆同步
 ├─ hr/files/storage         HR 工具调用、对象存储预签名、Tika 抽取
 └─ 依赖调用
     ├─ inloe-gateway :8090（/internal/agent/*、/internal/files）
     ├─ MySQL 8（60 张业务/网关表）
     ├─ MinIO（inloe-poc-results 桶；浏览器经预签名直传）
     ├─ 千帆 OpenAPI 8847（知识库 / xiaoe OCR；Pod 经宿主机 18084 转发）
     ├─ zc-mcp-gateway（Streamable HTTP MCP，组织绑定令牌与范围头）
     ├─ 宿主机 hr-bridge :18710（EvoOntology 语义层 + HR 只读库 + 人才脚本）
     └─ 宿主机 video-provider :18100（faster-whisper ASR / xiaoe OCR）
        │
        ▼
inloe-gateway（Node 24，:8090）
 ├─ server.mjs/tasks.mjs/stateMachine.mjs/events.mjs   内部 API、九态状态机、事件回放
 ├─ store/{memory,mysql,skillStore}                    MySQL 状态仓储（任务/审批/结果/事件）
 ├─ broadcast/redis.mjs                                Redis Pub/Sub 跨副本通知
 ├─ runtime/dsh.mjs                                    DSH 编排、模型重试/备用切换、结果落盘
 ├─ runtime/dshPool.mjs + dshProcess.mjs               进程池（全局/租户上限、排队、超时、取消）
 ├─ runtime/dshWatchdog*.mjs + orphanReaper.mjs        子进程看门狗与孤儿回收
 ├─ modelSettings.mjs + modelPatch.mjs                 租户模型配置 → cordis.patch.yml
 ├─ profiles/ + prompts/ + results/ + checklist.mjs    26 个数字员工、提示词、结果归一化/抢救
 └─ 每任务一个子进程
     └─ DSH runtime（@deepseek-ai/dsh） + plugins/inloe-dsh-plugin 工具树
         ├─ 本地只读/写工具（scope 沙箱；T3 写操作走审批）
         ├─ Java 工具回调 /internal/bid/tools（HMAC 内部令牌 + org/tenant 收敛）
         └─ 模型服务商（OpenAI 兼容 / DeepSeek 官方；默认 + 备用）
```

### 0.3 分层与模块职责

| 分层 | 主要模块 | 关键位置 |
| --- | --- | --- |
| 接入层 | 管理端 SPA、SSR 工作台、nginx 同源反代与 SSE 透传 | `../inloe-web/src`、`api/src/main/java/com/inloe/poc/web/PageController.java`、`deploy/nginx.inloe-web.conf` |
| 业务编排层 | 任务创建/审批/取消/投影/审计；标书评标流程编排；模板画布；标书撰写；视频管道；问数与外部能力 | `TaskService`、`AgentGatewayClient`、`BidEvalFlowEngine`、`BidWritingService`、`VideoPipeline`、`AskService`、`DataMcpClient`、`HrBridgeClient` |
| 数字员工执行层 | 网关内部 API、九态状态机、事件回放、审批、进程池、模型配置、提示词与结果归一化 | `gateway/src/server.mjs`、`tasks.mjs`、`stateMachine.mjs`、`runtime/`、`profiles/`、`prompts/`、`results/` |
| 工具与运行时层 | DSH 子进程与插件树；本地工具与 Java 内部工具回调；scope 沙箱 | `plugins/inloe-dsh-plugin`、`plugins/inloe-demo-plugin`、`api/.../web/InternalBidToolController.java`、`gateway/src/scope.mjs` |
| 数据与基础设施层 | MySQL 业务/网关表、Redis 广播、MinIO 对象存储、网关 PVC | `db/schema.sql`、`db/migrations/`、`deploy/k8s/`、`deploy/poc/` |

功能模块与入口：

| 模块 | 入口 | 核心能力 |
| --- | --- | --- |
| 招标文件分析与审批任务 | SSR `/`、`/workbench/tasks/{taskId}`；SPA `/agents` | 上传文件 → 建任务 → DSH 执行 → 审批 → `tender-analysis/v1.1` 结果；见第 4 节与 5.1 |
| 企业标注清单（W4） | SPA `/checklists`、`/coverage`；`/api/annotations` | 清单 CRUD、条目、版本、导入导出、集团审核、默认清单、覆盖率看板；W4-A6 价格区间规则（5 档左闭右开，限价 > 预算 > 报价合计） |
| 数字员工与技能 | SPA `/agents`；`/api/digital-employees` | 网关能力目录 26 个 profile（标准 6 + BBMG 9 + 行业方案 11），技能查看/编辑/导入导出/版本/用量 |
| 标书评标流程与模板 | SSR `/workbench/bid/workflow`、`/workbench/settings/flow-templates` | BBMG 五阶段/九员工、人工确认评分表、模板启停/超时/兜底、流程状态与报告 |
| 投标工作台与事前审核 | SSR `/workbench/bid/documents`、`clauses`、`matrix`、`precheck` | 条款归口、条款分布、响应矩阵、A05/P01 事前审核与报告；`SUPPLIER` 只读结论/流程/评分 |
| 标书撰写 | SSR `/workbench/bid/writing` | 格式优先目录、事实门禁、证据包、章节生成/改写/版本还原、一致性检查、Markdown/DOCX 导出 |
| 智能助手（招采问数） | SSR `/api/ask`、`/api/ask/context`、`/ask-widget.js`；`bid-ask` 数字员工 | 多轮会话、限流、引用校验；按角色裁剪 27 个只读工具与 8 个内置技能（数仓、千帆知识库、项目证据、视频知识、本体、企业资料、人资、任务）；受控白名单 actions 页面跳转，支持知识库辅助入口与办理指引；页面上下文感知（服务端页面键白名单）、按页面/角色的主动推荐追问、跨会话能力标签（由 usedTools 与 citations 派生） |
| 知识库 | SPA `/knowledge`；`/api/knowledge-bases` | 千帆知识库列表与混合/语义/全文检索，审计留痕 |
| 视频知识 | SPA `/videos`；`/api/videos` | 预签名上传、解析管线（ASR/OCR/LLM 抽取式降级）、切片、检索/带时间点问答、人工复核、千帆写入/同步包 |
| HR 数字员工与人资工作台 | SSR `/workbench/hr`；`sol-hr-employee-service-assistant` | 人资工作台按权限（仅 `ADMIN`/`ANALYST`）提供人才画像、岗位人才推荐、岗位人才储备三场景流程界面，复用数字员工 T1 只读 HR 工具；数字员工侧保留 4 个制度技能 + 4 个 HR 数据技能（本体语义、人才画像/推荐/储备、只读 SQL），经宿主机桥接访问 |
| 模型服务商 | SSR `/workbench/settings/models`；`/api/model-providers` | OpenAI 兼容/DeepSeek 配置、AES-256-GCM 加密、默认/备用模型、任务级覆盖与连通性测试 |
| 组织与用户 | SSR `/workbench/settings/orgs`、`/users` | 组织树（物化路径）+ 例外授权、角色、组织数仓凭证、供应商项目绑定 |
| 审计与可观测 | SSR `/workbench/audit`；`/metrics`、`/actuator/*` | 审计脱敏/查询/CSV 导出/留存脚本；网关 Prometheus 指标与 Java Micrometer |
| 对象存储与文件 | `/api/files/*` | S3 SigV4 预签名直传、完成校验（大小/类型/SHA-256）、Task 桥接 |

### 0.4 核心数据流与状态

**通用任务链路（数字员工 / 招标分析 / 问数）**

1. 浏览器经 `inloe-web` 或 Java SSR 工作台上传文件并 `POST /api/tasks`；Java 做登录态、角色、组织范围与项目绑定校验。
2. `TaskService` 解析任务上下文：显式 `checklistProfileId` 优先，其次项目绑定、企业金额区间清单、租户默认清单（金额口径 `controlPrice > budgetAmount > quoteAmount`）；同时解析模型服务商/模型覆盖与组织 `x-inloe-org`。
3. Java 调用网关 `POST /internal/agent/tasks`（携带 `x-inloe-tenant`、`x-inloe-org`、`x-inloe-creator`）；网关落 `gw_task`、`gw_task_event`、`gw_task_execution`，创建 scope 文件并认领任务归属。
4. 进程池为任务拉起独立 DSH 子进程，加载 profile 提示词、Skills、知识库/方案上下文与挂载的工具白名单；模型凭据通过环境变量注入，不进入配置文件或日志。
5. DSH 工具调用分两类：本地文件工具在 scope 沙箱内读写；业务数据/知识/HR/视频工具由插件回调 Java `/internal/bid/tools/{name}`（HMAC 任务令牌携带租户/组织/项目/任务声明）。T3 写操作（如 `inloe_result_submit`）通过 `APPROVAL_REQUIRED` 事件进入审批等待。
6. 审批人经工作台或 `/api/approvals` 批准/拒绝；审批、取消、超时竞争由 MySQL 行锁 + 版本条件收敛。任务终态后结果写入结果目录，网关归一化为 `tender-analysis/v1.1` 或其他信封（行业方案/BBMG），必要时执行缺闭合括号修复与重试，并广播 `RESULT_READY`。
7. Java 消费/回放事件与结果，落 `bid_task`、`bid_task_event`、审批与审计；SSR 工作台通过 SSE 实时展示，管理端 `/coverage` 等读取投影与结果。

**状态机与容错**

- 九态：`CREATED → AUTHORIZED → QUEUED → RUNNING → (WAITING_APPROVAL → RUNNING) → COMPLETED`，终态 `FAILED / CANCELLED / TIMEOUT`。
- 多副本：`gw_task.owner_instance_id` + 心跳租约；Redis 只广播 `{eventId, origin}`，订阅方按 `seq` 从 MySQL 补拉；审批/取消可落在任意副本并通过控制频道通知持有副本。
- 超时/取消：到 `timeoutAt` 或人工取消时先自动拒绝未决审批、落终态，再 `SIGTERM`（3 秒后 `SIGKILL`）终止该任务子进程；排队任务直接出队。
- 模型稳定性：模型配置支持流空闲超时、上游重试（`upstream-retry`）与备用模型（`fallback`，resume 优先、安全 fresh 重跑）；任务时间线会展示“结果修复”“自动重试”“备用模型”等事件。当前环境仅配置 `baidu/qwen38-27b`，接入第二个服务商后启用真实降级（见 `docs/待用户决定事项.md` X1）。
- 启动恢复与孤儿回收：启动扫描未终结任务（`AUTHORIZED/QUEUED` 重新入队、`RUNNING` 转 `FAILED/GW_RECOVERED_ORPHAN`、`WAITING_APPROVAL` 按落库审批超时继续等待或拒绝）；detached watchdog 登记 DSH 子进程，网关被强杀时回收孤儿进程。

**标书评标流程（BBMG）**

- 固定五阶段：`extract（OCR）→ tender（评分表提取/补全/需求拆解）→ bid_parse（大纲/分类）→ scoring（门槛/逐项评分/证据核验）→ report（汇总与报告）`。
- 在 `tender` 结束后强制人工确认评分表（`AWAITING_RUBRIC`）；确认后继续后续阶段；模板画布可启停非核心员工、设置单步超时与评分项上限，禁用员工按兜底语义记 `STEP_SKIPPED` 或本地回退。

**投标工作台与标书撰写**

- 事前审核复用 `bid_clause`（启用招标条款）与 `bid_finding`（A05 响应评判 + P01 文件可用性），响应矩阵由条款左连接结论实时派生，不另建表。
- 标书撰写以“格式优先目录 + 事实门禁”为前提：初始化目录与待确认事实，确认后才能生成章节；证据包融合启用条款、事前结论与千帆知识库（失败降级记录）；章节生成/改写/人工编辑/还原均追加不可变版本，支持一致性检查与 Markdown/DOCX/HTML 导出。

**外部能力边界**

- 千帆：知识库 `DescribeKnowledgeBases/QueryKnowledge/DescribeDocuments` 与切片写入 `CreateChunk/DeleteChunk` 走同一 OpenAPI 网关（POC 经 `18084` 转发）；`QIANFAN` 视频写入要求目标知识库存在文档，空库返回 409 `VIDEO_KB_QIANFAN_DOCUMENT_REQUIRED`，不伪造写入。
- 招采数仓：`DataMcpClient` 通过 Streamable HTTP 调用 `zc-mcp-gateway`，优先使用组织级加密凭证（组织 → 租户 → 全局，已配置无效则失败关闭），发送公司/组织范围头；数据工具按绑定范围过滤并审计。
- 视频：`VideoPipeline` 阶段 `INGEST → TRANSCODE → TRANSCRIBE → VISION → ANALYZE → INDEX`；ffmpeg/ffprobe、ASR、OCR、默认 LLM 任一不可用时显式标注 `MOCK/EXTRACTIVE/DEGRADED` 来源并继续，不静默伪造真实结果。
- HR：`sol-hr-employee-service-assistant` 的 8 个 T1 只读工具经 Java 调宿主机 `hr-bridge`（仅绑定 `127.0.0.1:18710`，Bearer 令牌；SQL 仅允许单条 `SELECT/WITH` 且最多 200 行）。

### 0.5 数据与权限模型

- 租户是企业边界（跨租户一律拒绝）；租户内数据可见范围 = 所属组织子树（`sys_org` 物化路径 `path`）+ 例外授权子树（`sys_user_org_grant`）；管理员看全租户。`SUPPLIER` 额外要求 `bid_project.bidder_role=BIDDER` 且用户绑定项目一致。
- 角色：`ADMIN`、`SUBMITTER`、`APPROVER`、`ANALYST`、`SUPPLIER`；审批人不能审批自己创建的任务；写操作需会话 + CSRF；登录失败锁定、闲置/绝对会话超时；审计统一脱敏并限制单条 detail 16KB。
- MySQL 60 张表按域划分：
  - 身份/组织/配置：`sys_tenant`、`sys_user`、`sys_org`、`sys_user_org_grant`、`inloe_model_provider`、`inloe_data_credential`、`inloe_org_data_credential`、`inloe_solution_skill*`；
  - 任务与网关运行态：`bid_task`、`bid_task_event`、`bid_evidence`、`bid_agent_execution`、`bid_tool_call`、`gw_task`、`gw_task_approval`、`gw_task_event`、`gw_task_execution`、`sys_audit_log`；
  - 标注清单：`bid_annotation_profile/version/item/project_binding`；
  - 标书域：`bid_project`、`bid_document`、`bid_block`、`bid_clause`、`bid_finding`、`bid_artifact`、`bid_review`、`bid_eval_flow*`、`bid_eval_flow_template`、`bid_writing_*`、`supplier_material_*`；
  - 问数与知识：`ask_conversation`、`ask_message`；
  - 视频知识：`video_asset/job/transcript_segment/keyframe/analysis/review/knowledge_chunk/kb_sync/kb_chunk_map`；
  - 经营台账：`inloe_ledger_contract`（信息公司/数科履约统一台账只读明细，`ledger_contract` 数据集首期迁移）；
  - 轻量数据中台：`dh_dataset`、`dh_dataset_field`、`dh_metric`、`dh_import_job`、`dh_dataset_quality`（数据集/字段/指标语义元数据，导入任务与质量记录）。
- 迁移入口：`db/schema.sql`（新库）与 `db/migrations/20261205~20261232`（存量幂等；最新 `20261232_datahub.sql`）。

### 0.6 部署拓扑（当前 POC 环境）

| 资源 | 当前状态（`inloe-poc`，docker-desktop / arm64） |
| --- | --- |
| `inloe-api` | Deployment 1 副本 `inloe-api:k8s-ann1`；Service `api:8080`；ConfigMap `inloe-api-config`；Secret `inloe-api-secrets`（账号初始口令、千帆 AK/SK、HR 桥接令牌、数仓令牌等）与 `inloe-gateway-secrets`/`inloe-minio-secrets` 引用 |
| `inloe-gateway` | Deployment 1 副本 `inloe-gateway:k8s-ann1`；Service `inloe-gateway:8090`；PVC `inloe-gateway-data` 2Gi 挂 `/data`；ConfigMap `inloe-gateway-config` |
| `inloe-web` | Deployment 2 副本 `inloe-web:k8s-ann1`；Service `web:80`；ConfigMap `inloe-web-nginx` 挂载 `/etc/nginx/conf.d/default.conf`；Ingress `inloe.example.com`（占位域名/TLS） |
| 基础设施 | MySQL StatefulSet `mysql-0`（20Gi）、Redis StatefulSet `redis-0`（5Gi）、MinIO Deployment（20Gi）；命名空间配额 PVC=4 |
| 数据库状态 | 54 张表；`20261229_model_fallback.sql`、`20261230_annotation_amount_scope.sql` 已执行；仓库新增 `20261231_ledger_contract.sql`（履约台账）与 `20261232_datahub.sql`（轻量数据中台 5 张表），共 60 张表，尚未部署到当前 K8s |
| 宿主机/容器转发 | `18081 → svc/api:8080`（业务 API）、`18082 → svc/web:80`（管理端）、`19000 → svc/minio:9000`、`18084 → 10.0.53.71:8847`（千帆）、`18080 → 10.0.53.71:8080`（模型网关）、`18710`（hr-bridge）、`18100`（video-provider）、`8710`（zc-mcp-gateway MCP） |
| 本地隔离测试栈 | `deploy/docker-compose.test.yml`：Web 8082 / API 8081 / 网关 mock 8092 / 网关 DSH 8093 / MySQL 3307 / Redis 6380 / MinIO 9102、9103（见 3.1） |

> 部署清单面向 2 副本网关（要求网关 PVC 支持 ReadWriteMany）；当前 `inloe-poc` 实测为 1 副本 + `standard` RWO 卷。扩容到 2 副本前需先提供 RWX 共享卷并确认恢复扫描/归属租约配置。部署与回滚步骤见 `deploy/k8s/README.md`。

### 0.7 架构约束与已知边界

- 网关与 Java 契约保持 additive（OpenAPI 3.0.3，当前 v1.8.0）；合并前跑 `npm run openapi:check`。对外契约不破坏既有 `tender-analysis/v1`，`v1.1` 以可选字段新增 `checklist`。
- 网关不信任请求体中的租户/项目：`x-inloe-tenant` 与请求体不一致 403，`PROJECT_ACL` 限制项目；Java 调用网关携带组织 `x-inloe-org`，任务级内部令牌（HMAC）把组织声明传给工具与数仓客户端，令牌不落库、不打印。
- 文件沙箱为纵深防御：scope 文件白名单、仅允许存储根下直接子文件、拒绝绝对路径/`..`/符号链接；工作台上传 PDF/Word/文本（≤10MB），提示词注入原文默认上限 256KB（超出显式标注截断）；视频上限 512MB。
- 不伪造外部能力结果：模型/OCR/ASR/千帆不可用或未配置时显式返回错误码或标注降级来源（`MOCK`/`EXTRACTIVE`/`DEGRADED`）；千帆写入必须目标文档存在。
- POC 限制：MySQL/Redis/MinIO 为单实例，无备份与高可用；`hr-bridge`、`video-provider`、模型/千帆外网依赖仍依托宿主机转发，未容器化；当前仅配置单个模型服务商（备用模型代码已上线、待配置第二家并做真机切换）；组织树当前由管理端手工维护；`zc-mcp-gateway` 组织绑定令牌/新网关部署与视频知识千帆写入测试仍待确认。待决策事项汇总见 [docs/待用户决定事项.md](docs/待用户决定事项.md)。

## 1. 工程结构

```text
INLOE-DSH-POC/
├── api/                      Spring Boot 3 业务主系统（JDK 17，8080）
│   └── src/main/java/com/inloe/poc/
│       ├── auth/ org/ model/            登录/会话、组织树权限、模型服务商与密钥加密
│       ├── web/ gateway/ persistence/   任务编排、审批/SSE、审计、网关客户端、任务投影
│       ├── annotation/                  企业标注清单、版本、金额区间与项目绑定（W4）
│       ├── bid/                         标书域：解析/条款/事前审核/评标流程/模板/撰写/工具/导出
│       ├── ask/ data/ knowledge/        招采问数、zc 数仓 MCP 客户端、千帆知识库客户端
│       ├── video/ hr/                   视频知识与多模态管线、HR 桥接工具
│       ├── files/ storage/ document/    对象存储预签名直传、S3 SigV4、Tika 文本抽取
│       └── metrics/ config/             指标与配置
├── gateway/                  DSH 集成适配网关（Node ≥24，8090，默认内存仓储，mysql 模式加载 mysql2）
│   ├── src/server.mjs        内部 API、审批、SSE、数字员工目录与技能管理
│   ├── src/tasks.mjs         任务存储与九态推进
│   ├── src/stateMachine.mjs  九态封闭状态机
│   ├── src/events.mjs        事件总线（仓储回放 + 游标补拉 + Last-Event-ID/afterSeq）
│   ├── src/store/            内存/MySQL 任务仓储与技能仓储（状态、审批、结果、事件同事务）
│   ├── src/broadcast/redis.mjs 零依赖 Redis Pub/Sub 广播（多副本）
│   ├── src/runtime/          mock 与真实 DSH：dsh.mjs 编排、dshProcess/dshPool、watchdog/orphanReaper、toolCallMeta
│   ├── src/modelSettings.mjs + modelPatch.mjs 租户模型配置、备用模型与 cordis.patch.yml 生成
│   ├── src/profiles/         bbmg.mjs（9）、solutions.mjs（11）、bidAskProfile.mjs、solutionSkills.mjs
│   ├── src/prompts/          bid-review/v5、bid-domain-review、bid-ask
│   ├── src/results/          tender-analysis/v1.1 归一化、salvage 修复、evidence
│   ├── src/checklist.mjs     清单入参校验与注入辅助
│   ├── solutions/            10 套 router_agent 迁移方案包 + 1 套单库经营分析方案包（共 11 套）
│   ├── ontology/             招采本体口径与工具目录数据
│   ├── test/                 node:test 契约、状态机、多副本、OpenAPI 漂移等（230 项）
│   └── scripts/              e2e、probe、drill、load-test 等脚本
├── plugins/
│   ├── inloe-demo-plugin/    本地工具实现、bid-catalog 工具目录、scope 沙箱
│   └── inloe-dsh-plugin/     DSH 插件树挂载版（按 profile 白名单动态注册工具）
├── dsh-runtime/              官方 @deepseek-ai/dsh 安装目录（0.2.2-rc.5）
├── tools/video-provider/     宿主机视频能力参考服务（ASR/OCR，18100）
├── scripts/                  HR 只读桥接（scripts/hr-bridge/）、标注导入、评测与迁移脚本
├── db/schema.sql             POC 表集（MySQL 8.0，60 张表）
├── db/migrations/            增量迁移（20261205 ~ 20261232，幂等可重复执行）
├── deploy/                   Docker Compose（含隔离测试栈）、Dockerfile、k8s/ 主清单、poc/ 叠加层、observability/
├── docs/openapi.json         OpenAPI 3.0.3 契约（网关内部 API + Java 对外 API，v1.8.0）
├── docs/                     设计、验收、部署、压测与待决策文档
└── ../inloe-web/             独立管理端仓库（Vue 3 + Vite 6 + Element Plus + nginx 部署包）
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
- 对外 API（仅 ADMIN）：`GET /api/model-providers`、`PUT /api/model-providers/{providerId}`、`DELETE /api/model-providers/{providerId}`、`POST /api/model-providers/{providerId}/default`、`POST /api/model-providers/{providerId}/fallback`（设置/取消备用模型）、`POST /api/model-providers/test`（请求 `{baseUrl}/models` 验证连通性）。
- 迁移：`db/migrations/20261206_model_settings.sql`（可重复执行，含 `gw_task.model_provider_id/model_name`）与 `20261229_model_fallback.sql`（备用模型标记与索引）；新库由 `db/schema.sql` 直接创建。部署时 `api` 与 `gateway-dsh` 必须注入同一个 `INLOE_SECRET_KEY`（K8s 为 `inloe-gateway-secrets/inloe-secret-key`），未配置时页面会提示且拒绝保存 Key。
- 备用模型与上游稳定性：支持标记 `is_fallback` 备用服务商；`gateway/src/modelPatch.mjs` 生成流空闲超时与重试策略，`runtime/dsh.mjs` 对上游流中断做重试（`upstream-retry`）及备用模型切换（`fallback`，优先 resume，必要时安全 fresh 重跑），Java 任务时间线同步展示“自动重试/备用模型/结果修复”。当前 POC 环境仅配置了单个服务商，接入第二个可用服务商后生效（见 `docs/待用户决定事项.md` X1）。

### 4.18 组织机构与用户管理（组织级数据权限）

- 权限模型：租户仍是企业边界（跨租户一律拒绝），租户内的查询范围改为“所属组织及其全部下级 + 例外授权组织及其下级”；管理员看整个租户。项目不再是可见性边界，仅作筛选条件。
- `/workbench/settings/orgs`（仅 ADMIN）：树形维护组织，支持新增、改名、换父级、排序、启停、删除；组织编码租户内唯一；物化路径 `path` 一次查出子树，禁止把组织挂到自己的下级。存量账号未绑组织时回退到租户根组织（`ensureRoot` 按租户 ID 哈希生成稳定 ID，不会重复建根）。
- 同页维护组织级数仓凭证（`inloe_org_data_credential`）：每组织一条（公司全称/公司编码/令牌/地址），解析顺序为 组织 → 租户 → 全局；组织级凭证已配置但无效时失败关闭、不回退。令牌 AES-256-GCM 加密存储，页面只显示是否已配置。
- `/workbench/settings/users`（仅 ADMIN）：新建用户（用户名/显示名/初始口令/角色/所属组织；角色含 ADMIN/SUBMITTER/APPROVER/ANALYST/SUPPLIER），编辑资料、角色与组织，启停账号，重置口令，维护例外授权（多选组织子树）。停用/降级自己会被拒绝；单独切换启停不会清空例外授权。
- 生效范围：任务看板与详情/取消、审批待办与审批动作、审计与导出、企业标注清单、项目与问数（数仓 MCP）查询统一按组织范围过滤；审批人仍不能审批自己创建的任务。
- 组织令牌传播：Java 调网关时带 `x-inloe-org` → 网关任务落 `gw_task.org_id` → 任务级内部令牌（`INLOE_BID_TOKEN`）的 `orgId` 声明 → 工具上下文 → 数仓客户端。内部令牌由网关拉起任务时签发，不写入任务记录或日志。
- 迁移：存量库执行 `db/migrations/20261213_org_permission.sql`（可重复执行：建 `sys_org` / `sys_user_org_grant` / `inloe_org_data_credential`，业务表补 `org_id` 并回填根组织）；新库由 `db/schema.sql` 创建；Docker 测试栈已挂载为 `13-org-permission.sql`。
- 批量初始化组织树：`node api/scripts/import-orgs.mjs --file <组织.csv|组织部门树.xlsx>` 默认只预览；加 `--apply` 写入（`--container/--db/--user` 指定目标，密码读 `MYSQL_PASSWORD`/`MYSQL_ROOT_PASSWORD`）。CSV 支持 UTF-8/GB18030 并补全上级单位与所属公司；OA xlsx 只导入组织节点、跳过部门行；`--clean` 先清掉根组织下旧的数字编码节点再导入。org_id 由租户+编码哈希生成，可重复执行。
- 数仓隔离：`zc-mcp-gateway` 已支持按组织签发绑定令牌（`token mint --org-id --tenant-id --company-name --company-code`）及请求头 `X-Inloe-Org-Id/X-Inloe-Tenant-Id/X-Inloe-Company-Code/X-Inloe-Company-Name`（UTF-8 百分号编码）；五个招采数据工具强制按公司范围过滤，越权返回 `BLOCKED`，结果 `meta.scope` 与审计 `scope` 同步留痕。Java `DataMcpClient` 组织凭证优先并发送范围请求头，组织凭证与当前租户不一致时 403 失败关闭。旧令牌未绑定范围时保持原策略行为且请求头只能收紧不能扩权；新令牌/网关需部署并重启生效，详见 `docs/多企业问数配置.md`。

### 4.19 千帆知识库 / RAG 检索对接

- 接口：`GET /api/knowledge-bases`（千帆 `Action=DescribeKnowledgeBases`）、`POST /api/knowledge-bases/query`（千帆 `Action=QueryKnowledge`）；仅 ANALYST/ADMIN 可访问，POST 需登录态与 CSRF 令牌。
- 配置（AK/SK 只从环境变量/Secret 注入，仓库无默认值）：
  - `INLOE_QIANFAN_KB_BASE_URL`：千帆 OpenAPI 网关 `http(s)://{host}:{port}`，不是文档站点地址（实测文档站 `10.0.53.71:8080/openapi/v1/knowledgeBase` 返回 nginx 405；`http://10.0.53.71:8847` 为可用 OpenAPI 网关，未带 Token 时返回 `open authorization fail, bearer token or token is empty`）；
  - `INLOE_QIANFAN_ACCESS_KEY` / `INLOE_QIANFAN_SECRET_KEY`：千帆 OpenAPI AK/SK；
  - `INLOE_QIANFAN_PROJECT_ID`、`INLOE_QIANFAN_RERANK_MODEL`、`INLOE_QIANFAN_KNOWLEDGEBASE_IDS`（英文逗号分隔）、`INLOE_QIANFAN_KB_TIMEOUT_SECONDS`（默认 20）。
- 实现：按千帆鉴权说明计算 `Token=SHA-256(body+SK+X-Bce-Request-ID+Sign-Time)`；HTTP 客户端固定使用 HTTP/1.1，避免默认 h2c 升级头被千帆网关误判为 WebSocket 请求（`the request is not a websocket request`）；网关返回 `success=false`（即使 `code` 为空）或缺少 `data`/`chunks` 时严格报错，不再静默返回空结果；请求未传时使用配置默认的 projectId / knowledgebaseIds / rerankModelName；`query` 超过 1024 字自动截断，默认 `hybrid`、`top=6`；历史 `chunk_id` 超过 36 位截取最后 36 位；`metadataFilters`、`pipelineConfig` 原样透传为 `metadata_filters`、`pipeline_config`（可用 `pipelineConfig.pipeline=[{name:"step1",type:"elastic_search"}]` 做不重排检索）。
- 错误：统一 `{error:{code,message}}`，`QIANFAN_KB_UNAVAILABLE`(503 未配置)、`QIANFAN_KB_INVALID`(400)、`QIANFAN_KB_AUTH_FAILED`(502)、`QIANFAN_KB_TIMEOUT`(504)、`QIANFAN_KB_REJECTED`(400/429)、`QIANFAN_KB_ERROR`(502)。
- 审计：每次检索写 `QIANFAN_KB_QUERY`，仅记录 `result/queryLength/knowledgebaseIds/top/chunkCount/elapsedMs/errorCode`，不记录检索正文与切片内容；失败同样留痕。
- 数字员工工具：`inloe_kb_list` / `inloe_kb_query`、轻量数据中台工具 `inloe_data_describe` / `inloe_data_query` 与经营分析明细下钻工具 `inloe_ledger_query`（台账兼容适配器，优先）/ `inloe_db_query`（千帆应用，可选兜底）均为 T1 只读，复用 `/internal/bid/tools` 内部通道与任务令牌；`inloe_kb_list` / `inloe_kb_query` 纳入 `bid-ask`（17 个只读工具）与 `bid-domain-review`（18 个工具）白名单，`inloe_ledger_query` 与 `inloe_db_query` 仅对绑定单一千帆知识库的经营分析方案开放（知识库优先、汇总不足时下钻，排除在问数/域审查白名单之外）；`inloe_data_describe` / `inloe_data_query` 已注册到工具目录并纳入 DSH 插件知识库范围校验，Phase 1 暂未加入 OPS 模板默认白名单；提示词列出工具用法，知识库引用类型为 `knowledge`（id 用 chunkId）；工具调用审计写 `BID_TOOL_INVOKED`、`DATAHUB_QUERY`（台账兼容查询与数据中台查询）、`QIANFAN_KB_QUERY` 与 `QIANFAN_DB_APP_QUERY`（actorType=AGENT），只记录参数键与脱敏摘要，不落 query 原文、切片内容、筛选值、明细行或数据库回答正文。
- 管理端页面：`inloe-web` 新增 `/knowledge`（“知识库”菜单，仅 ADMIN/ANALYST 可见）与 `src/views/KnowledgeView.vue`，支持知识库列表刷新、多选检索范围、策略（hybrid/semantic/fulltext）与 top 选择、切片结果卡片（文档名、重排/召回分数、页码、切片 ID、原文）及 403/503 错误提示；已完成 `npm run build`，测试栈 8082 与 K8s `inloe-poc`（`inloe-web:k8s-kb1`）均通过浏览器真实检索验证。
- 测试：`QianfanKnowledgeClientTest` / `QianfanKnowledgeServiceTest` / `QianfanKnowledgeControllerTest` / `QianfanKnowledgeToolsTest` 共 26 项（含 HTTP/1.1 无升级头回归用例与工具通道/审计用例）；契约 `docs/openapi.json` v1.5.0 新增 `business-knowledge`。
- 已联调环境（2026-12-19）：OpenAPI 网关 `http://10.0.53.71:8847`，项目 `proj-yk5xau4gpor5y921`，知识库 `招采问答知识库`（`83c56e86-7007-4ca4-a84d-22810ed78e7d`），rerank 模型 `lzw-vl-rerank-2b`；`DescribeKnowledgeBases` 返回 1 个知识库，`QueryKnowledge`（hybrid, top=3）返回 3 个切片；已通过测试栈 REST 端到端验证（`GET /api/knowledge-bases`、`POST /api/knowledge-bases/query`）并确认 `QIANFAN_KB_QUERY` 审计成功落库。K8s `inloe-poc` 的 `inloe-api-config` / `inloe-api-secrets` 已写入千帆配置并完成滚动更新：`inloe-api:k8s-bid9`（含 `inloe_kb_list`/`inloe_kb_query` 工具）、`inloe-gateway:k8s-kb3`（能力目录含知识库白名单）、`inloe-web:k8s-kb1`（知识库页面）；测试栈 `api`/`gateway`/`gateway-dsh` 镜像也已重建为当前代码，测试栈 8082 与 K8s Web 均通过浏览器真实检索验证。本地 `deploy/.env`、`deploy/.env.test` 已持久化同名变量（被 `.gitignore` 忽略）。

### 4.19.1 轻量只读数据中台与履约台账数据集（inloe_data_describe / inloe_data_query / inloe_ledger_query）

- 目标：在现有 Java API 内新增 `com.inloe.poc.datahub` 模块（不新建微服务/数据库，复用 MySQL、内部任务令牌、DSH 工具通道与审计），以“数据集/字段/指标语义元数据 + 结构化只读 DSL”统一承接问数；首期将履约台账迁移为 `ledger_contract` 数据集，保留 `inloe_ledger_query` 作为兼容适配器。
- 数据与迁移：`db/migrations/20261231_ledger_contract.sql` 与 `db/schema.sql` 创建 `inloe_ledger_contract`（主键 `company + contract_no`）；`db/migrations/20261232_datahub.sql` 与 `db/schema.sql` 创建 `dh_dataset`、`dh_dataset_field`、`dh_metric`、`dh_import_job`、`dh_dataset_quality`，并幂等登记 `ledger_contract` 数据集（行级范围列 `company`，允许知识库 `133ce878-2fc0-41ca-925e-5f26cb40b1c9`，44 个逻辑字段 + `keyword`/`category` 虚拟检索字段、4 个指标；不重置既有 `row_count`/`freshness_at`）。
- 导入：`python3 scripts/import-ledger.py --info-csv "<信息公司CSV>" --digital-csv "<数科CSV>" --output /tmp/ledger-import.sql`，再以 `mysql --default-character-set=utf8mb4 ... < /tmp/ledger-import.sql` 执行；或加 `--execute` 由脚本调用 `mysql`（口令仅从 `MYSQL_PWD` 读取）。脚本仅用 Python 标准库、校验重复合同编号与金额/日期/布尔值、规范公司名（`信息公司` / `数科`）、按 50 行分批幂等 upsert，不删除存量行；同一事务登记 `dh_import_job`（RUNNING→SUCCEEDED）、`dh_dataset_quality`（主键重复/空值/金额汇总校验）并更新 `dh_dataset.row_count`/`freshness_at`。本地测试库实测导入信息公司 1365 行 + 数科 212 行 = 1577 行，重复执行新增 0、更新 1577，质量记录 PASS。
- 数据中台工具：`inloe_data_describe` 返回数据集逻辑字段、允许操作符、指标口径与新鲜度（不返回物理表名、物理列名或检索列映射）；`inloe_data_query` 仅接受结构化 DSL：`dataset`、`filters`（最多 20 个，操作符 `eq|in|contains|gte|lte|between`，`in` 最多 50 项）、可选 `groupBy`（最多 3 个）、`metrics`、`sort`、`limit`（默认 20，最大 100）、`offset`（默认 0，最大 10000）；禁止 SQL、物理表/列名与聚合表达式，查询必须命中数据集行级范围字段（`ledger_contract` 为 `company` 的 `eq`/`in`）；执行超时 5 秒，错误映射 `DATAHUB_INVALID` 400、`DATAHUB_FORBIDDEN` 403、`DATAHUB_UNAVAILABLE` 503、`DATAHUB_TIMEOUT` 504。两工具为 T1 只读，仅绑定该数据集允许知识库范围的任务可调用（DSH 插件 `INLOE_KB_SCOPE_IDS` 校验 + Java `BidToolDispatcher` `kbScopeIds` 校验）。
- 台账兼容工具：`inloe_ledger_query`（`LedgerQueryTool`，T1 只读，不进入 `bid-ask` / `bid-domain-review` 白名单）保持原结构化参数（`company` 必填、`status` 逗号多值、`keyword`/`handler`/`counterparty`/`category`/`signingType`/`incomeExpenseType`/`openClosedType`/`relatedTransaction`/金额与日期区间、`sortBy`/`sortOrder`/`limit`/`offset`）与旧返回结构（`source=inloe-ledger`、`total`、`returned`、`summary` 含 `statusCounts`、`rows`）；内部通过 `QueryPlanner` 参数化 `?` 生成明细与状态分组两次数据中台查询，`DATAHUB_INVALID`→400 `BID_TOOL_PARAM_INVALID`，数据库异常/表未初始化→503 `LEDGER_UNAVAILABLE`。
- 返回与审计：`inloe_data_query` 返回 `source=datahub`、`total`、`returned`、`offset`/`limit`、`summary`（含 `totalCount` 与请求指标）、`groups`/`rows` 与 `freshness`；`LedgerQueryService` 将明细与 `contractStatus` 分组结果拼装为旧台账结构，空状态归为 `未填写`。查询链路 `DatasetRegistry → QueryValidator → QueryPlanner → DatasetConnector（5 秒超时，参数化 SQL）→ DatahubAuditService`，每次查询写 `DATAHUB_QUERY` 审计，仅记录模式、逻辑筛选字段名、分组、指标、排序、分页、行数、耗时与错误码，不记录筛选值与明细行；本地真实库核对 `inloe_ledger_query` 与 `inloe_data_query` 的 1365 条信息公司数据总数、金额汇总、状态计数与明细行完全一致。
- OPS 数字员工：知识库仍为唯一业务知识来源；仅在知识库汇总/口径不足以回答具体明细时，完成至少一次 `inloe_kb_query` 后优先调用 `inloe_ledger_query`（单次任务最多 3 次），仅在其返回 `LEDGER_UNAVAILABLE`、无结果或超出结构化字段范围时才可调用 `inloe_db_query` 兜底（最多 1 次）；回答必须区分“知识库汇总/口径”与“数据库下钻明细”，引用标注为 `inloe-ledger-contract` 或 `qianfan-database-app`。

### 4.20 数字员工能力目录与直接使用页面

- 业务接口：`GET /api/digital-employees`（需登录）代理网关 `GET /internal/agent/profiles`，按当前用户租户头 `x-inloe-tenant` 拉取能力目录并原样返回 `{profiles:[...]}`；网关响应缺少 `profiles` 或不可达时统一返回 502 `GW_BAD_RESPONSE` / `GW_UNREACHABLE`。
- 管理端页面：`inloe-web` 新增 `/agents`（“数字员工”菜单，所有登录角色可见）与 `src/views/DigitalEmployeesView.vue`：
  - 页头展示已注册/行业方案/标书审查数量与刷新目录；支持“行业方案（默认）/标书审查/标准员工/全部”分组与关键词搜索（名称、行业、能力、ID）。
  - 卡片展示头像、名称、family 标签、`agentProfile`、描述、行业/难度、Skills 与示例问题数量；详情弹窗展示 Skills、示例问题 chips（点击填入输入框）、工具白名单（非方案员工），以及直接提问区与任务面板。
  - 提交调用 `POST /api/tasks`（`taskType` 对行业方案/BBMG 等于 `agentProfile`，标准员工按既有映射；行业方案属于通用域不传 `projectId`，`context.approvalRequired=false`），随后每 1.2 秒轮询 `GET /api/tasks/{id}`（最长 5 分钟），展示进度事件、状态、错误码与审批提示；`COMPLETED` 时按方案结果信封渲染摘要、建议结论、下一步、风险提示、引用来源、问题与不确定项，并可展开原始 JSON；仅 ADMIN/SUBMITTER 可发起任务，取消调用 `POST /api/tasks/{id}/cancel`，`onBeforeUnmount` 停止轮询；任务面板提供“在业务工作台查看”链接。
- 测试：`DigitalEmployeeControllerTest` 4 项（登录列表 200、未登录 401、响应缺少 profiles 502 `GW_BAD_RESPONSE`、网关异常 502 `GW_UNREACHABLE`）；前端 `npm run build` 通过。
- Inloe 插件侧（`inloe` 0.5.10）：服务端实现 `GET /api/inloe/capabilities`（沿用 `authorizeApi` 登录校验），读取 `INLOE_DSH_GATEWAY_URL`（如 `http://127.0.0.1:8090`）与可选 `INLOE_DSH_TENANT_ID`（默认 `tenant_001`）代理网关 `GET /internal/agent/profiles`，5 秒超时；响应 `{configured,gatewayUrl,profiles}`，未配置时返回 `configured=false` 且不发起请求；网关地址非法返回 500，网络失败/非 JSON/缺少 `profiles` 返回 502，网关非 2xx 透传状态码与 `error` 消息。`profiles` 归一化 `family`、`domain`、`toolAllowlist`、`demoQuestions`、`skills[].dshName`、`knowledgeBase` 等字段。客户端侧栏“数字员工能力”面板按标准数字员工 / BBMG 标书审查 / 行业方案分组展示数量、`agentProfile`、名称、通用任务标记、`promptVersion`、行业/角色/难度/Skills/知识库/示例问题与工具白名单，支持加载、失败提示与刷新；插件侧不重复维护能力清单。插件测试 67 项通过（含 `tests/capabilities.test.ts` 与 `tests/routes.test.ts` 的认证、目录代理、缺少 `profiles` 用例）。
- 已联调环境（2026-12-19）：测试栈与 K8s `inloe-poc` 均完成滚动更新，K8s 镜像为 `inloe-api:k8s-bid10`、`inloe-web:k8s-kb2`；浏览器验证 25 个数字员工、10 个行业方案卡片与详情弹窗正常，K8s 环境用“电商售后客服助手”示例问题发起任务（`runtime dsh`，模型 `qwen38-27b`）约 64 秒完成并展示结构化结果（摘要/建议结论/下一步/风险提示/引用来源），无页面脚本错误。访问入口：测试栈 `http://127.0.0.1:8082/agents`，K8s 转发 `http://127.0.0.1:18082/agents`。

### 4.21 标书评标流程编排（BBMG 五阶段 / 九数字员工）

- 目标：在 Java API 侧参照 BBMG 标书审查内容，把标书评标从单点数字员工能力升级为可发起、可追踪、可人工确认、可出报告的流程编排；契约 `bbmg-dsh-workflow/v1`。
- 五阶段与九数字员工（`BidEvalFlowDefinition`，`GET /api/bid-eval-flows/definition` 返回完整定义）：
  - `extract` 文档解析与 OCR：`bbmg-bid-page-ocr`；
  - `tender` 招标评分表提取：`bbmg-bid-rubric-extract` → 缺评分项时回退 `bbmg-bid-rubric-draft` → `bbmg-bid-req-decompose`；本阶段完成后暂停为 `AWAITING_RUBRIC`；
  - `bid_parse` 投标文件解析：`bbmg-bid-outline`、`bbmg-bid-classify`；
  - `scoring` 门槛核查与逐项评分：`bbmg-bid-gate-check`、`bbmg-bid-score-item`、`bbmg-bid-evidence-verify`；
  - `report` 评标报告汇总：聚合得分、门槛状态与待复核项，生成 JSON/HTML 报告。
- 状态机：`RUNNING → AWAITING_RUBRIC → RUNNING → COMPLETED`，异常分支 `FAILED` / `CANCELLED`；阶段、事件（info/ok/warn/failed）、评分表确认（`rubricStatus=pending/confirmed`，记录确认人与时间）与结果均落库。表结构与迁移见 `db/migrations/20261219_bid_eval_flow.sql`。
- 人工确认评分表：tender 阶段输出的评分项/门槛条款可在工作台或确认接口中人工修正（名称、满分、权重、门槛文本），确认时校验非空与分数范围，并以其作为后续评分依据；确认后异步续跑 `bid_parse → scoring → report`。
- REST 接口（`BidEvalFlowController`，需登录，写接口需 CSRF；`docs/openapi.json` v1.7.0 `business-bid-flow`）：
  - `GET /api/bid-eval-flows/definition`：五阶段、九数字员工、状态与评分表表闸说明；
  - `GET /api/bid-eval-flows?projectId=&limit=`：流程列表（按租户与组织可见范围过滤）；
  - `POST /api/bid-eval-flows`：创建并启动流程（仅 ADMIN/SUBMITTER，返回 202）；
  - `GET /api/bid-eval-flows/{flowId}`：流程详情（阶段进度、评分表、需求、文档、评分结果、事件）；
  - `POST /api/bid-eval-flows/{flowId}/rubric/confirm`：确认（或修正）评分表并继续执行（ADMIN/SUBMITTER/APPROVER）；
  - `POST /api/bid-eval-flows/{flowId}/cancel`：取消流程（创建人或 ADMIN）；
  - `GET /api/bid-eval-flows/{flowId}/report?format=json|html`：评标报告（排名、评分项矩阵、门槛矩阵、待复核项；HTML 全字段转义）。
- 工作台：`/workbench/bid/workflow?projectId=<id>` 提供发起表单（选择已解析招标/投标文件齐全的项目，输入流程名称）、流程列表、阶段进度条、评分表在线编辑确认、评分/报告预览、取消与报告下载；`workbench-flow.js` 在 `RUNNING`/`AWAITING_RUBRIC` 时每 2 秒轮询详情，状态变化自动刷新页面。
- 网关调用与容错：`BbmgEmployeeClient` 通过 `POST /internal/agent/tasks` 调用 BBMG 员工并轮询至终态，超时/失败/取消转为 `FAILED` 并记录错误码；请求项目 ID 不在网关 ACL 白名单（`project_*` 以外的真实项目 ID）时自动使用 `inloe.bid-flow.gateway-project-id`（默认 `project_001`），403 时回退重试。
- 配置（`inloe.bid-flow.*`）：`INLOE_BID_FLOW_STEP_TIMEOUT_SECONDS`（默认 300）、`INLOE_BID_FLOW_POLL_INTERVAL_MS`（400）、`INLOE_BID_FLOW_MAX_DOCUMENTS`（8）、`INLOE_BID_FLOW_MAX_RUBRIC_ITEMS`（10）、`INLOE_BID_FLOW_MAX_BIDDERS`（5）、`INLOE_BID_FLOW_GATEWAY_PROJECT`（`project_001`）、`INLOE_BID_FLOW_WORKER_THREADS`（2）。
- 测试：`BidEvalFlowEngineTest` 9 项（含模板停用员工兜底、自定义超时、核心员工不可停用）、`BidEvalFlowControllerTest` 12 项（含模板列表/详情/保存与错误码）、`BidWorkbenchControllerTest` 31 项（含模板画布渲染、只读、保存、带模板创建、投标工作台事前审核与角色隔离）；全量 Java 测试 457 项通过（0 失败、4 跳过）；网关契约 `gateway/test/openapi.test.mjs` 9 项与 `bbmg.test.mjs` 8 项通过。
- 已联调环境（2026-12-19）：本地 18081（Java 业务 API，显式指向 3307 测试库与 8092 mock 网关）使用演示项目 `prj_65c87e90dff4eb6b264807` 完成真实浏览器全流程：创建流程 → 自动停在 `AWAITING_RUBRIC` → 将首个评分项满分改为 12 并确认 → 自动完成 `COMPLETED`；报告含 1 个投标人（“众聘帮（天津）人力资源有限公司”）、10 个评分项、12 条门槛、满分 102、AI 建议分 82、4 项待复核，详情 API 返回 34 条事件，页面无脚本错误。演示流程 `flw_9ec61824860d4e299613c6` 留在 3307 测试库。切换真实 DSH 时只需将网关运行时配置为 `runtime dsh` 并部署新的 `gateway/src/runtime/mock.mjs`（mock 结果生成已适配九员工参数）。

### 4.22 轻量流程模板画布

- 目标：在固定五阶段骨架（`extract → tender → bid_parse → scoring → report`）上提供轻量可视化模板画布，不开放自由拖拽任意 DAG；画布中按数字员工启停、配置单步超时与评分项上限，“人工确认评分表”作为合规关卡锁定不可关闭（`humanGate.locked=true`，状态 `AWAITING_RUBRIC`）。
- 模板模型（`bid_eval_flow_template`，迁移 `db/migrations/20261220_bid_eval_flow_template.sql`，`db/schema.sql` 与 `deploy/docker-compose.test.yml` 已同步）：
  - 按租户隔离，PK `(tenant_id, template_id)`，`config_json` 存 `{maxItems, steps:{agentProfile:{enabled, timeoutSeconds}}}`；
  - 内置默认模板 `templateId=default`（`BBMG 标准五阶段（默认）`）为虚拟模板不出库，只读不可直接修改，可“保存为自定义模板（副本）”；
  - 自定义模板 ID 为 `tpl_` + 22 位 hex，按租户保存并记录创建/更新人与时间。
- 校验与约束：仅 ADMIN 可保存模板（管理端维护）；`bbmg-bid-score-item`（评分项逐项判分）为核心必选员工不可停用（`FLOW_REQUIRED_STEP`）；未知/重复员工、单步超时不在 5..1800、评分项上限不在 1..30 时返回 400 `FLOW_TEMPLATE_INVALID`；模板不存在返回 404 `FLOW_TEMPLATE_NOT_FOUND`；保存模板写审计 `BID_EVAL_FLOW_TEMPLATE_SAVED`。
- REST 接口（`docs/openapi.json` v1.7.0）：
  - `GET /api/bid-eval-flows/templates`：当前租户可用模板（默认 + 自定义，含员工启停/超时/兜底说明与锁定关卡）；
  - `GET /api/bid-eval-flows/templates/{templateId}`：模板详情；
  - `POST /api/bid-eval-flows/templates`：保存自定义模板（传已有 `templateId` 为更新，不传为新建）；
  - `POST /api/bid-eval-flows` 新增可选 `templateId`：创建流程时把模板配置快照写入 `flow.input.template`（`templateId/name/builtIn/maxItems/steps`），请求未指定 `maxItems` 时跟随模板上限；已创建流程独立于模板后续修改。
- 停用员工的兜底语义（流程引擎 `BidEvalFlowEngine`，跳过步骤记 `STEP_SKIPPED` 事件与 `status=skipped` 任务记录，不调用网关）：
  - `bbmg-bid-page-ocr`：使用本地解析块，`fallback/skipped=true`；
  - `bbmg-bid-rubric-extract` / `rubric-draft` / `req-decompose`：评分项为空时回退本地条款（`clause-fallback`），模板 `maxItems` 仍生效；
  - `bbmg-bid-outline` / `classify`：回退现有本地标题树与关键词判章；
  - `bbmg-bid-gate-check`：门槛结果记为 `uncertain` 并标 `needsReview=true`（来源 `disabled`），转人工复核；
  - `bbmg-bid-evidence-verify`：核验结果记为“未启用（skipped）”，建议人工复核引文；
  - 自定义单步超时通过 `BbmgEmployeeClient` 6 参重载按模板值生效；旧流程无模板快照时保持全部启用与全局默认超时。
- 管理端（模板定义）：侧边栏 ADMIN 新增“流程模板”入口 `GET /workbench/settings/flow-templates`（仅管理员，非管理员 403）：顶部切换模板（`?templateId=`），五阶段横向画布节点显示员工启停复选框（必选员工显示“必选”徽标）、单步超时输入、停用兜底提示，`tender` 阶段渲染锁定的“人工确认评分表”关卡，`report` 阶段渲染本地汇总节点；表单 `POST /workbench/settings/flow-templates` 保存或另存自定义模板；下方“模板清单”列出内置默认与自定义模板（类型、评分项上限、启用员工数、最近更新）。内置默认模板只读可另存，自定义模板可编辑更新。
- 招标工作台：`/workbench/bid/workflow?projectId=<id>` 不再承载模板定义，仅保留顶部“由管理端维护”提示（ADMIN 显示跳转链接）与发起流程表单的模板下拉（`#wf-template`，默认跟随模板）；流程列表与详情显示所用模板名，报告 `method` 追加 ` · 模板：<名称>`。
- 测试：`BidEvalFlowEngineTest` 新增 4 项模板语义测试，`BidEvalFlowServiceTest` 5 项模板权限/校验/快照读取测试，`BidEvalFlowControllerTest` 新增 3 项模板接口测试，`WorkbenchControllerTest` 新增 6 项管理端画布/只读权限/保存/校验测试，`BidWorkbenchControllerTest` 2 项招标工作台模板选择与提示测试；全量 Java 测试结果见第 7 节；网关 OpenAPI 契约测试通过。

### 4.23 投标工作台与招标工作台：事前审核（条款归口 / 条款分布 / 响应矩阵合并）

- 合并口径：不新建“审核条款表”，事前审核统一复用 `bid_clause`（启用且来自招标/补遗/澄清文件的条款）作为需求底账，结论统一写入 `bid_finding`；结论表新增 `severity`（BLOCKER/HIGH/MEDIUM/LOW）与 `suggestion`（修改建议）及索引 `idx_finding_severity`，迁移 `db/migrations/20261221_bid_finding_precheck.sql`（可重复执行，`db/schema.sql` 与测试栈初始化均已同步）。
- 名称与职责拆分：原“双维矩阵”正式改名为“条款分布矩阵”（工作台页签“条款分布”），只表示“内容主题 × 归口类别”的条款分布统计；新增真正的投标工作台“投标响应矩阵”（`/workbench/bid/precheck`）——由启用招标条款左连接投标人统一结论（`bid_finding`）实时派生，未覆盖条款显示“待检查”，不另建表。
- 检查集合（`BidPrecheckService` / `BidPrecheckPolicy`）：`A05` 复用 `BidResponseJudge` 条款响应评判并补归口类别、严重度与修改建议；`P01` 文件可用性检查对未解析成功（非 `PARSED`）的投标/报价文件写入疑似问题并说明未进入证据池。严重度映射：废标红线→废标阻断，资格要求/硬性响应→高风险，格式/编制/评分项→一般，技术及其他→优化；重跑保留人工复核过的结论（可选不保留）。
- 统一结论与报告：`bid_finding` 写入 `check_code=A05/P01`、`severity`、`suggestion`，汇总 `bySeverity` 四档；`/workbench/bid/precheck?projectId=<id>&subject=<投标人>` 提供服务端渲染的响应矩阵、严重度指标卡、P01 文件可用性问题表与人工复核表单（仅 ADMIN/SUBMITTER/APPROVER 可复核，投标工作台账号只读）；`GET /workbench/bid/precheck/report?subject=<投标人>` 输出全字段转义的审核报告 HTML（可另存或打印 PDF）。运行/复核写审计 `BID_PRECHECK_RUN` / `BID_PRECHECK_REVIEW`。
- 工作台命名与隔离（`SUPPLIER` 角色）：对外统一称“招标工作台”（非 SUPPLIER 角色，含评标侧）与“投标工作台”（`SUPPLIER` 角色，含文档准备、条款归口、条款分布、事前审核与标书撰写）；角色代码 `SUPPLIER` 与权限逻辑不变。`sys_user.role` 支持 `SUPPLIER`，侧边栏仅显示“投标工作台”且隐藏新建任务；项目访问要求 `bidder_role=BIDDER`、项目有 `org_id` 且在组织可见范围内，账号必须绑定 `projectId` 且与请求项目一致（管理员在 `/workbench/settings/users` 创建/编辑供应商角色时选择“绑定投标项目”），未绑定或访问其他项目返回 403。投标工作台账号可访问文档准备（上传/登记/解析/归口/索引）与事前审核/报告；访问结论复核 `/findings`、评分测算 `/scoring`、评标流程 `/workflow`、导出与追溯 `/artifacts` 及其写操作返回 403；跳转与页面链接在未绑定项目或项目与账号绑定不一致时自动保留 `projectId`。修复组织子树查询 `path LIKE ?` 缺少 `ESCAPE '!'` 导致非管理员（含投标工作台账号）组织范围为空的缺陷。
- 测试：`BidPrecheckPolicyTest` 4 项、`BidPrecheckServiceTest` 6 项、`BidPrecheckReportTest` 1 项，`BidReviewServiceTest` / `BidFindingStoreTest` 适配新增字段与 P01；`BidWorkbenchControllerTest` 新增 7 项（投标工作台页签收敛、评标页面 403、事前审核页只读/复核表单、投标工作台复核拒绝、运行事前审核、HTML 报告）；全量 Java 测试 457 项通过（0 失败、4 跳过）。
- 已联调环境（2026-12-19）：本地 18081 真实浏览器分别以 `SUPPLIER` 与 `ADMIN` 登录演示项目 `prj_65c87e90dff4eb6b264807`，验证条款分布改名、条款 79 条事前审核、响应矩阵 79 行、严重度汇总（废标阻断 3 / 高风险 15 / 一般 21 / 优化 7）、未解析文件 P01 卡片与报告呈现、管理员复核记录、投标工作台仅 5 个页签且评标侧页面 403；页面无脚本错误，截图保存于 `/tmp/inloe-flow-shots/15..22-*.png`。

### 4.24 标书撰写（格式优先目录 / 事实门禁 / 章节生成与版本 / 自检导出）

- 入口与页面：`GET /workbench/bid/writing?projectId=<id>&subject=<投标人>`（共用路由，但入口与权限按角色隔离：仅供应商投标工作台可写；管理员可只读查看；提交人、审批人与分析岗不展示入口且直接访问返回 403）。入口采用聊天式工作台：顶部“标书撰写助手”与切换投标人，中间对话气泡 + 工具步骤条 + 折叠的确认/章节/自检/覆盖率面板，底部固定输入框；无草稿时只展示助手问候与“开始写标书”建议动作，不先铺表单。`POST /workbench/bid/writing/chat` 将自然语言指令路由到现有流程：选择投标人、开始写标书、确认/忽略全部事实、生成第 N 章/《章节标题》（可附改写要求）、执行一致性检查、导出 Word/Markdown；原有事实确认/忽略、按章节生成/按意见重写、人工编辑保存、还原旧版本为新版本、一致性检查、HTML 自检报告与 Markdown/DOCX 导出表单/接口全部保留；写操作全部表单 + CSRF + 权限校验 + 审计（`BID_WRITING_PREPARE` / `BID_WRITING_FACT_SAVE` / `BID_WRITING_FACT_CONFIRM_ALL` / `BID_WRITING_CHAPTER_GENERATE` / `BID_WRITING_CHAPTER_SAVE` / `BID_WRITING_CHAPTER_RESTORE` / `BID_WRITING_CHECK` 等），管理员只读时输入框与事实/章节/自检写操作均禁用。
- 核心流程（`BidWritingService` / `BidWritingPlanner` / `BidWritingEvidence` / `BidWritingReport` / `BidWritingDocx` / `BidWritingStore`）：
  - 目录：优先从已解析招标文件“投标文件格式/组成”章节拆分；模板章（投标函、授权书、报价表等）保留格式原文并锁定结构，扩写章按目录标题生成；识别不到目录时回退 5 章通用目录并标记待人工确认，写入 `outline_notes`。
  - 事实门禁：初始化时从招标文件提取投标人、招标人、项目名称、项目编号、截止时间等待确认事实，未全部确认/忽略前拒绝生成章节；事实状态与值落 `bid_writing_fact`。
  - 证据包：启用招标条款（`bid_clause`）、事前审核结论（`bid_finding`）与千帆知识库检索（`QianfanKnowledgeService`，失败时记录降级原因并继续生成），每次生成落 `evidence_json`。
  - 生成与版本：章节正文与历史版本写入 `bid_writing_chapter` / `bid_writing_chapter_version`，版本类型含模型生成、按意见改写、人工编辑、版本还原；每次生成/保存/还原追加新版本，不覆盖历史。
  - 自检与导出：`BidWritingReport` 输出条款关键词覆盖率、缺失章节、占位符/禁用词/过度自称等问题与严重度；HTML 报告全字段转义；`/workbench/bid/writing/report?subject=<投标人>&format=html|md|docx` 导出报告或标书（DOCX 用零新增依赖的 OOXML 生成）。
- 模型通道（`BidWritingModel`）：复用平台默认模型服务商（管理端 `/workbench/settings/models` 的 `is_default=1`，OpenAI 兼容 `/chat/completions`），API Key 只在内存解密使用、不入库不落日志；`inloe.bid-writing.*` 控制开关、超时（默认 240s）、`max-tokens`（默认 2048）与 `disable-thinking`（默认 true）。推理模型默认可能把 token 全耗在 `reasoning_content` 导致空正文，因此默认向兼容网关发送 `enable_thinking=false`；空正文且 `finish_reason=length` 时返回明确诊断。
- 千帆工作流/Agent 边界：当前环境只配置了千帆知识库 OpenAPI（`INLOE_QIANFAN_KB_*`），没有千帆 Agent/工作流应用的 appId、凭据与发布接口，因此未伪造或新建千帆 Agent 调用；写作模型走平台默认模型服务商，知识库检索走 `QianfanKnowledgeService`，检索请求使用配置的千帆 `projectId`，鉴权失败或调用异常时记录降级原因并继续生成。后续接入千帆 Agent/工作流时，替换 `BidWritingEvidence` 检索与 `BidWritingService` 章节生成两个扩展点即可，其余目录、事实门禁、版本与自检逻辑不变。
- 迁移与配置：`db/migrations/20261222_bid_writing.sql`（`bid_writing_draft` / `bid_writing_fact` / `bid_writing_chapter` / `bid_writing_chapter_version` / `bid_writing_issue`，可重复执行），`db/schema.sql` 与 `deploy/docker-compose.test.yml` 已同步；新增环境变量 `INLOE_BID_WRITING_ENABLED`、`INLOE_BID_WRITING_TIMEOUT_SECONDS`、`INLOE_BID_WRITING_MAX_TOKENS`、`INLOE_BID_WRITING_DISABLE_THINKING` 等。
- 权限修复：投标工作台账号必须绑定 `sys_user.project_id` 且只能访问该项目，未绑定或跨项目请求（含标书撰写、报告、导出及工作台其他页面）返回 403；用户管理页新增供应商“绑定投标项目”选择。
- 标书撰写角色隔离（2026-12-19）：仅 `SUPPLIER` 可执行初始化、事实确认、章节生成/重写、人工编辑、还原与自检；`ADMIN` 可只读查看标书页、自检报告与导出，页面不渲染写表单且所有写接口拒绝；`SUBMITTER`/`APPROVER`/`ANALYST` 不展示“标书撰写”总览按钮与页签，直接访问 `/workbench/bid/writing*`（页面、报告、导出）返回 403，所有写 POST 拒绝并返回“无权执行该操作”。
- 测试与验证（2026-12-19）：`BidWritingPlannerTest`、`BidWritingServiceTest`、`BidWritingReportTest`、`BidWritingDocxTest`、`BidWritingEvidenceTest` 等覆盖目录规划、事实门禁、版本/还原、自检、导出与千帆检索参数；`BidWorkbenchControllerTest` 覆盖 `/writing/chat` 指令路由（选择投标人、开始写标书、确认全部事实、按章生成）及角色矩阵（供应商可写、管理员只读且写接口拒绝、提交人/审批人/分析岗入口隐藏且页面/报告/导出 403、写接口不触达服务）。本地 18081 真实浏览器联调演示项目 `prj_65c87e90dff4eb6b264807`：初始化 4 章（资格审查部分/商务部分/技术部分/其他内容）、5 项事实门禁、真实默认模型 `baidu/qwen38-27b` 生成 v1（2262 字，约 51 秒）、按意见改写 v2（2524 字，约 57 秒，千帆 KB 401 降级记录在证据包）、人工编辑 v3、还原为 v4、自检问题从 18 项降至 15 项、HTML 报告与 Markdown/DOCX 导出、审批人只读与供应商跨项目 403 均已浏览器验证，截图/产物保存于 `/tmp/inloe-flow-shots/23..32-*`；聊天式入口另行浏览器验证未初始化投标人页（仅问候 + “开始写标书”按钮 + 输入框）、已有草稿页（步骤条 + 折叠面板 + 快捷回复）及输入“执行一致性检查”后的用户/助手气泡对话，截图保存于 `/tmp/inloe-flow-shots/33..36-*`；角色隔离另验证供应商可写、管理员只读（无写表单、禁用输入框）、提交人/审批人总览无入口且标书页/报告/导出均为 403，截图保存于 `/tmp/inloe-flow-shots/37..39-*`。修复 `BidWritingEvidence` 误把内部投标项目 ID 作为千帆 `projectId` 传入的问题后，供应商重新生成第 1 章得到 v6（2377 字），`evidence_json` 中 `kbChunks=4`、`degradedReasons=[]`。

### 4.25 视频知识模块（视频解析与多模态知识管理）

- 目标与边界：按《企业统一视频智能解析与多模态知识管理平台建设方案》在 Java 业务侧新增独立模块 `com.inloe.poc.video`（不改动既有任务/招采/标书模块），提供视频资产统一管理、预处理与解析管线、ASR/字幕转写、关键帧 OCR/VLM 标注、会议/培训结构化解析与人工复核、混合知识切片、跨视频检索与带时间点引用的视频问答，并支持直接写入千帆知识库或输出同步包；管理端 `inloe-web` 新增 `/videos`（“视频知识”菜单）页面。
- REST 接口（`VideoController`，需登录，写接口需 CSRF；`docs/openapi.json` v1.8.0 `business-video`）：
  - `GET /api/videos?query=&category=&status=&limit=`：按租户/组织/密级过滤的资产列表，附最新作业进度；
  - `POST /api/videos/uploads`：预签名直传对象存储（校验扩展名、大小上限、SHA-256；`restricted` 密级仅 ADMIN/ANALYST），返回 `assetId/uploadUrl/method/headers/expiresAt/status=UPLOADING`；
  - `POST /api/videos/{assetId}/complete`：校验对象大小/类型/SHA-256 后转 `QUEUED` 并异步入队解析；
  - `POST /api/videos/{assetId}/reprocess`：READY/FAILED 重新入队（处理中 409 `STATE_CONFLICT`）；
  - `GET /api/videos/{assetId}`：详情（资产、播放预签名 URL、作业、`transcript`、`keyframes`、`analysis`、`reviews`、`chunks`、`kbSyncs`、`capabilities`）；
  - `PATCH /api/videos/{assetId}`：修改标题/描述/类型/标签/密级；`DELETE /api/videos/{assetId}`：仅上传人或 ADMIN，解析中拒绝；
  - `POST /api/videos/{assetId}/subtitle/uploads`、`POST /api/videos/{assetId}/subtitle/complete`：旁路字幕（SRT/VTT/TXT）直传与完成，默认触发重解析并优先采用字幕转写；
  - `PUT /api/videos/{assetId}/analysis`：人工修订结论（仅 ADMIN/ANALYST/APPROVER，缺省字段保留原值，`manualRevision` 自增并重建切片）；`POST /api/videos/{assetId}/analysis/confirm`：确认结论（仅 DRAFT 可确认），自动生成 EXPORT 同步包；
  - `GET /api/videos/search?q=&assetId=&limit=`：跨视频切片/转写/关键帧词法检索，返回带 `startMs/endMs/startTime` 的证据；
  - `POST /api/videos/{assetId}/qa`：针对单视频问答（`query/topK/useQianfan/knowledgebaseIds`），融合千帆知识库，回答带 `[MM:SS]` 引用与 `citations`（`chunk/transcript/keyframe/qianfan`，含起止时间与关键帧序号），`qianfan.status` 为 `OK/SKIPPED/NOT_CONFIGURED/DEGRADED`；
  - `POST /api/videos/{assetId}/kb-sync`、`GET /api/videos/{assetId}/kb-sync/{syncId}`：同步到千帆知识库（`QIANFAN` 直接写入 / `EXPORT` 同步包 / `REGISTER` 登记映射 / `PUSH` 自定义端点）与下载 JSONL 同步包（`application/x-ndjson` 附件）。
- 解析管线（`VideoPipeline`）：阶段 `INGEST → TRANSCODE → TRANSCRIBE → VISION → ANALYZE → INDEX`，状态 `UPLOADING/QUEUED/PROCESSING/READY/FAILED`，作业进度、阶段与错误码落库；阶段降级均显式标注来源而不静默伪造：无 ffmpeg/ffprobe 时时长与关键帧采用确定性 MOCK（`source=MOCK`）；无 ASR/字幕时生成带时间戳的模拟转写；无 OCR/VLM 时按场景标签生成关键帧标注；无可用模型时 `VideoExtractiveAnalyzer` 以抽取式规则生成摘要、主题、章节、决定、行动项（负责人/截止时间）、知识点、关键片段与测验（`generator=EXTRACTIVE`，`promptVersion=video-extract/v1`）；可用默认模型服务商时 `generator=LLM`。
- 混合知识切片（`VideoChunker`）：按章节/发言人/语义/时间边界切分（`kind=CHAPTER/SPEAKER/SEMANTIC/TIME`，非机械固定 5 分钟），切片保留 `videoId`、`startMs/endMs/startTime/endTime`、`keyframeSeq/keyframeTimeMs`、`transcriptSeq`、`modelVersion`、`manualRevision`；人工修订后按新内容重建切片并保留修订号。
- 人工复核：`analysis`（DRAFT/CONFIRMED）与 `video_review` 留存 `SAVE/CONFIRM` 快照（复核人、时间、备注、修订号）；确认前禁止同步千帆（`ANALYSIS_REQUIRED`），重复确认返回 `ANALYSIS_CONFIRMED`；动作写审计 `VIDEO_ANALYSIS_SAVE`、`VIDEO_ANALYSIS_CONFIRM`。
- 千帆知识库集成（8847 OpenAPI）：知识库列表/检索/文档列表（`DescribeKnowledgeBases` / `QueryKnowledge` / `DescribeDocuments`）与切片写入（`CreateChunk` / `DeleteChunk`）均走 `INLOE_QIANFAN_KB_BASE_URL`（宿主机/测试栈为 `http://10.0.53.71:8847`，K8s Pod 因直连内网 8847 会被中断，改经宿主机转发 `http://host.docker.internal:18084`→`10.0.53.71:8847`），不伪造写入：
  - `QIANFAN`（管理端默认模式“直接写入千帆”）：要求提供 `knowledgebaseId`；`documentId` 可留空，目标知识库恰有 1 个文档时自动匹配，空库返回 409 `KB_QIANFAN_DOCUMENT_REQUIRED` 并提示先在千帆平台上传任意占位文档（8847 OpenAPI 没有文档创建/上传接口），多文档时要求填写 `documentId`，指定文档不在知识库返回 400 `KB_QIANFAN_DOCUMENT_INVALID`。每个 INLOE 切片组装为带视频标题/视频 ID/切片 ID/类型/时间段/起止毫秒/说话人/切片标题的纯文本，经 `CreateChunk` 写入目标文档，成功状态 `SYNCED`；重同步先按 `video_kb_chunk_map` 调用 `DeleteChunk` 清理上次由本平台写入的千帆切片再重建（切片失败时回滚已创建切片并记 `FAILED`）；通道未配置 503 `KB_QIANFAN_UNCONFIGURED`，上游失败/超时 502/504 `KB_QIANFAN_SYNC_FAILED`。
  - `EXPORT`（默认仍用于确认后自动生成）：输出 JSONL 同步包，每行一条 `formatVersion=video-kb/v1` 的切片（含 `videoId/videoTitle/chunkKind/title/content/startMs/endMs/startTime/endTime/speaker/keyframeSeq/keyframeTimeMs/transcriptSeq/modelVersion/manualRevision/videoSummary`）供下载导入。
  - `REGISTER` 登记 `knowledgebaseId+documentId` 映射（缺参 400 `KB_REGISTER_INVALID`）；`PUSH` 调用已配置的 `INLOE_VIDEO_KB_PUSH_URL`（未配置 503 `KB_PUSH_UNCONFIGURED`，失败 502 `KB_PUSH_FAILED`，可选 `INLOE_VIDEO_KB_PUSH_TOKEN`）。
  - 视频问答侧通过既有 `QianfanKnowledgeService` 融合千帆检索切片，未配置或失败时降级为仅视频检索并标注状态。
- 权限与租户隔离：仅内部人员可用（`SUPPLIER` 403）；列表/检索/问答按租户 + 组织可见范围 + 密级过滤（`restricted` 仅上传人、ANALYST、ADMIN 可见）；上传/重解析/字幕为 ADMIN/ANALYST/SUBMITTER；修订/确认/删除/同步另有角色与归属校验；错误码含 `DISABLED / TYPE_UNSUPPORTED / TOO_LARGE / UPLOAD_INVALID / NOT_FOUND / ANALYSIS_NOT_READY / ANALYSIS_CONFIRMED / ANALYSIS_REQUIRED / STATE_CONFLICT / KB_REGISTER_INVALID / KB_SYNC_NOT_FOUND / KB_PUSH_UNCONFIGURED / KB_PUSH_FAILED / KB_QIANFAN_INVALID / KB_QIANFAN_DOCUMENT_REQUIRED / KB_QIANFAN_DOCUMENT_INVALID / KB_QIANFAN_UNCONFIGURED / KB_QIANFAN_SYNC_FAILED / QA_INVALID / STORAGE_UNAVAILABLE / FORBIDDEN`。
- 配置（`inloe.video.*`）：`INLOE_VIDEO_ENABLED`（true）、`INLOE_VIDEO_PROVIDER_MODE`（auto；可选 mock 或 http）、`INLOE_VIDEO_FFMPEG_PATH`、`INLOE_VIDEO_FFPROBE_PATH`、`INLOE_VIDEO_ASR_URL`、`INLOE_VIDEO_OCR_URL`、`INLOE_VIDEO_PROVIDER_TOKEN`、`INLOE_VIDEO_LLM_ENABLED`、`INLOE_VIDEO_LLM_TIMEOUT_SECONDS`、`INLOE_VIDEO_LLM_MAX_TOKENS`、`INLOE_VIDEO_DISABLE_THINKING`、`INLOE_VIDEO_MAX_VIDEO_BYTES`（536870912）、`INLOE_VIDEO_MAX_DURATION_SECONDS`（7200）、`INLOE_VIDEO_MAX_SEGMENTS`、`INLOE_VIDEO_CHUNK_MIN_CHARS` / `INLOE_VIDEO_CHUNK_MAX_CHARS` / `INLOE_VIDEO_MAX_CHUNKS`、`INLOE_VIDEO_KEYFRAME_INTERVAL_SECONDS`、`INLOE_VIDEO_MAX_KEYFRAMES`、`INLOE_VIDEO_WORKER_THREADS`、`INLOE_VIDEO_MOCK_DURATION_SECONDS`、`INLOE_VIDEO_KB_PUSH_URL`、`INLOE_VIDEO_KB_PUSH_TOKEN`。
- 数据与迁移：`db/migrations/20261224_video_knowledge.sql` 与 `20261225_video_kb_chunk_map.sql`（可重复执行；`video_asset / video_job / video_transcript_segment / video_keyframe / video_analysis / video_review / video_knowledge_chunk / video_kb_sync / video_kb_chunk_map`，`db/schema.sql` 与测试栈初始化 `22-video-knowledge.sql`、`23-video-kb-chunk-map.sql` 已同步；`db/schema.sql` 共 50 张表）。
- 数字员工工具：新增 `inloe_video_list / inloe_video_get / inloe_video_search / inloe_video_qa`（T1 只读，经 `/internal/bid/tools` 内部通道，按任务令牌租户与权限收敛），已纳入 `bid-ask`（16 个只读工具）与 `bid-domain-review`（18 个工具）白名单；提示词要求视频引用 `locator` 写“视频标题 · MM:SS · kind”并保留 `startTime`。
- 管理端页面 `/videos`（`VideoKnowledgeView.vue`）：列表筛选/刷新、跨视频检索、上传对话框（浏览器内计算 SHA-256 → 预签名 PUT → 完成校验 → 自动打开详情）、详情抽屉（视频播放器 + 解析结论/转写文本/关键帧/知识切片/视频问答/千帆知识库同步页签；转写、章节、关键帧、问答引用点击均定位播放器时间点；结论在线修订摘要与确认；千帆同步默认“直接写入千帆”，可填知识库 ID 与可选文档 ID，同步历史展示 `SYNCED` 与同步包下载；QUEUED/PROCESSING 每 1.8 秒轮询）。`npm run build` 通过。
- 测试：Java 侧 `VideoChunkerTest` 4、`VideoExtractiveAnalyzerTest` 4、`VideoKbSyncServiceTest` 14、`VideoPipelineTest` 5、`VideoQaServiceTest` 7、`VideoRetrieverTest` 5、`VideoServiceTest` 9、`VideoSubtitleParserTest` 5、`VideoToolsTest` 6、`VideoControllerTest` 10（视频模块共 69 项，全通过）；`QianfanKnowledgeClientTest` 12 项（含文档列表、CreateChunk/DeleteChunk 协议字段与响应校验）；全量 Java 测试 587 项（0 失败、4 跳过）；网关 `npm test` 198 通过 / 14 跳过 / 0 失败，其中 OpenAPI 漂移测试 9 项通过（新增 15 个 `/api/videos` 路由与 `Video*` schema 校验）。
- 已联调环境（2026-12-19，测试栈 API 8081 / Web 8082 / 网关 8092）：REST 端到端完成上传预签名 → 对象存储 PUT → 完成校验 → 解析 READY（早期容器内无 ffmpeg 且未接 ASR/OCR 时，转写 15 段、关键帧 6、切片 6 按预期降级 `source=MOCK`，MOCK 时长 180s 并显式标注）→ 视频问答（6 条带时间点引用）→ 跨视频检索 → 确认结论并自动生成 EXPORT 同步包（`PACKAGED`，6 行 `video-kb/v1` JSONL 可下载）→ 列表查询；Playwright 真实浏览器验证 `/videos` 导航、列表、跨视频检索、详情各页签、问答与引用点击定位播放器、千帆同步历史、UI 上传新视频并解析 READY，无页面脚本错误（仅登录页既有 401 探测）。验证脚本、样例视频与截图位于 `/tmp/inloe-video-e2e/`（不在仓库内）。
- K8s 部署（2026-12-19，`docker-desktop` / 命名空间 `inloe-poc`）：镜像 `inloe-api:k8s-video1`（预构建 jar）、`inloe-gateway:k8s-video1`（基于 `k8s-kb3` 覆盖更新 `gateway/src` 与 `plugins/*/src`，含 `inloe_video_*` 工具与提示词）、`inloe-web:k8s-video1`（含 `/videos` 页面），`rollout` 全部 Ready；K8s MySQL 已补执行 `db/migrations/` 中未落库的增量迁移（含 `20261219`~`20261224`，库内表数 30 → 49，修复 `sys_user` 缺 `supplier_subject` 导致登录 401 的旧库结构落后问题），`inloe-db-init` ConfigMap 已同步为最新 `db/schema.sql`；`inloe-api-config` 的 `INLOE_OBJECT_STORAGE_PUBLIC_ENDPOINT` 由占位地址改为 `http://127.0.0.1:19000`（配合 `kubectl port-forward svc/minio 19000:9000`，本地浏览器才能直传与播放，生产需改为真实可达域名）。经 `port-forward svc/web 18082:80` 验证：REST E2E（上传→解析 READY→问答→跨视频检索→确认→自动 EXPORT 同步包 6 行 `video-kb/v1`→列表）全部通过；Playwright 浏览器验证 `/videos` 列表、详情、播放器 `readyState=4` 可播放、问答 6 条引用、同步历史 1 条，无页面脚本错误。
- 真实引擎接入（2026-12-19 晚，替代演示/模拟解析）：
  - 容器内 ffmpeg/ffprobe：`deploy/Dockerfile.api.prebuilt` 从 npmmirror 安装静态 linux-arm64 `ffmpeg 4.1.4` / `ffprobe 5.2.0` 到 `/usr/local/bin`（镜像内已验证版本与抽帧、探测、转码）。
  - 视频能力服务 `tools/video-provider`（宿主机 `0.0.0.0:18100`，详见 `tools/video-provider/README.md`）：`POST /asr` 使用 faster-whisper-small（CTranslate2 CPU int8，ModelScope 本地模型目录，中文 `initial_prompt` + `condition_on_previous_text`）；`POST /ocr` 使用千帆平台 xiaoe OCR（与知识库同址：`POST http://10.0.53.71:8847/apis/ais/xiaoe-ocr`，multipart 字段 `img`，按文字行坐标还原阅读顺序；单帧失败时回退本机 macOS Vision）；`GET /healthz` 返回模型目录/xiaoe 地址/OCR 可执行文件状态；可选 `VP_TOKEN` 做 Bearer 鉴权。
  - LLM 解析与问答：复用平台默认模型服务商（`baidu/qwen38-27b`）。`VideoModelClient` 改为 `stream:true` 读取 SSE（规避网关对非流式长响应约 10 秒断连），强制 HTTP/1.1（规避 HTTP/2 升级导致上游 400），并在建连/读取异常时重试一次；仍失败时保留 `EXTRACTIVE` 降级与日志。
  - 真实样例与实测结果：样例为合成会议视频 `monthly-review-meeting.mp4`（47.92s、1280x720、约 775KB，`say -v Tingting` 语音 + ffmpeg drawtext 5 张幻灯片，脚本与产物在 `/tmp/inloe-video-e2e/`，不入库）。测试栈与 K8s `inloe-poc` 均实测：`ffprobe` 探测时长 48s / 1280x720；ASR 4 段（`source=ASR`）；ffmpeg 抽帧 6 帧（8 秒间隔）；xiaoe OCR 识别全部幻灯片文字（`source=千帆 xiaoe OCR`、`sceneLabel=幻灯片/文档`、`caption` 带对应时间窗转写上下文）；会议分析 `generator=LLM`、`model=qwen38-27b`、`kind=MEETING`（topics=3、decisions=2、actions=3、knowledgePoints=2、quiz=2，负责人/截止时间与幻灯片一致）；问答 `generator=LLM`、`model=qwen38-27b`、`qianfan=OK`，回答带 `[00:18]`/`[00:24]` 时间点并准确给出王经理/李经理与 12月31日/1月15日；确认后自动生成 EXPORT 同步包 3 行 `video-kb/v1` 且 `modelVersion=LLM:qwen38-27b`；跨视频检索命中。作业消息示例：`解析完成：4 段转写，6 个关键帧，3 个知识切片；转写来源：ASR 服务；关键帧来源：ffmpeg 抽帧（6 帧）；画面理解来源：千帆 xiaoe OCR 服务；解析生成：LLM（qwen38-27b）`。
  - K8s 真实引擎部署：镜像更新为 `inloe-api:k8s-video3`（含 ffmpeg/ffprobe 与新 jar）、`inloe-web:k8s-video2`（问答答案 Markdown 粗体安全渲染）；`inloe-api-config` 增补 `INLOE_VIDEO_ENABLED/PROVIDER_MODE/ASR_URL/OCR_URL/FFMPEG_PATH/FFPROBE_PATH/LLM_ENABLED/KEYFRAME_INTERVAL_SECONDS=8/MAX_KEYFRAMES=60`（`deploy/poc/api-env-patch.yaml` 同步）；K8s MySQL 默认模型服务商 `baidu.base_url` 指向 `http://host.docker.internal:18080/apis/v1`（宿主机 TCP 转发到 `10.0.53.71:8080`）；Pod 内可直连宿主机 `host.docker.internal:18100` 与 `:18080`。经 `port-forward svc/web 18082:80` 验证 K8s REST 真实 E2E（上传真实会议视频→解析 READY→LLM 问答→跨视频检索→确认→EXPORT 包）全部通过，Playwright 浏览器验证关键帧页签显示来源“千帆 xiaoe OCR”与幻灯片文字、问答显示“大模型回答 · qwen38-27b”并支持引用点击定位播放器，截图 `/tmp/inloe-video-e2e/ui-k8s-real-*.png`。
  - 外部依赖与边界：xiaoe OCR 与千帆知识库走同一网关 `10.0.53.71:8847`（xiaoe 路径 `/apis/ais`，知识库路径 `/openapi/v1/knowledgeBase`，仅公司内网可达）；模型对话网关 `10.0.53.71:8080/apis/v1` 在容器/Pod 内经宿主机转发 `18080` 访问；K8s Pod 访问千帆 8847 经宿主机转发 `18084`→`10.0.53.71:8847`（`deploy/poc/api-env-patch.yaml` 与 K8s `inloe-api-config` 已改为 `http://host.docker.internal:18084`）；faster-whisper 模型目录与 ASR 推理运行在宿主机；千帆分词/检索偶发超时会按 `qianfan.status=DEGRADED` 标注并继续仅用视频证据回答；生产部署应把 `tools/video-provider` 容器化/服务化并配置 `INLOE_VIDEO_ASR_URL` / `INLOE_VIDEO_OCR_URL`，模型服务商填写实际可用的 Base URL 与 API Key。
  - video-provider 集群内独立部署（2026-12-23，K8s `inloe-poc`）：新增 `tools/video-provider/Dockerfile`（`python:3.11-slim` + ffmpeg + libgomp1 + faster-whisper 1.2.1，模型权重打入 `/app/model`）与 `deploy/k8s/video-provider.yaml`（Deployment + Service `video-provider:18100`，`/healthz` 探针，非 root uid 10001）；镜像导入节点 containerd 后部署成功，`inloe-api-config` 改为 `INLOE_VIDEO_ASR_URL=http://video-provider:18100/asr`、`INLOE_VIDEO_OCR_URL=http://video-provider:18100/ocr` 并重启 API；集群内实测 `/asr` 对 48s 会议视频返回 3 段中文转写、`/ocr` 调千帆 xiaoe 正确识别幻灯片文字，`/healthz` 返回 `asrModelDir=true`。Linux 容器无 macOS Vision 兜底，OCR 依赖 `VP_XIAOE_URL`。随后发现端到端解析时 ASR/OCR 下载失败（HTTP 500）：解析管线传给 video-provider 的预签名地址按 `INLOE_OBJECT_STORAGE_PUBLIC_ENDPOINT`（`http://127.0.0.1:19000`）签名，Pod 内指向自身不可达；新增 `ObjectStorageClient.presignGetInternal`（按内网 endpoint 签名）并让 `VideoPipeline` 的 ASR 音频与关键帧地址改用该内部预签名，公网播放/界面地址仍走 `presignGet`；发布 `inloe-api:k8s-vp2` 后在 9.8 实测全新上传→解析 `SUCCEEDED`（转写来源 ASR 服务、画面理解来源千帆 xiaoe OCR 服务、解析生成 LLM qwen38-27b）。
  - 9.8 管理端直连访问与同源对象存储（2026-12-23，K8s `inloe-poc`）：旧 Compose 容器退出后 18080 无人监听，新增 `web-external` LoadBalancer Service（`18080 -> web:80`），`http://10.66.9.8:18080/` 可直接打开管理端；前端 `VideoKnowledgeView.vue` 增加非安全上下文纯 JS SHA-256 兜底并发布 `inloe-web:k8s-vp3`。浏览器上传时 `INLOE_OBJECT_STORAGE_PUBLIC_ENDPOINT` 原为 `http://127.0.0.1:19000`（用户机器无法访问 9.8 MinIO，complete 报对象不存在），改为 `http://10.66.9.8:18080` 并在 `inloe-web-nginx` 增加 `/inloe-poc-results/` 同源代理到 `http://minio:9000`（保留 `Host $http_host` 以匹配 SigV4，关闭请求/响应缓冲，512m 上传限制；`deploy/k8s/web.yaml` 与 `deploy/nginx.inloe-web.conf` 已同步）；实测 9.8:18080 非安全上下文浏览器上传成功且预签名播放地址可经同源访问。
- 千帆直连写入部署与验证（2026-12-19 晚，K8s `inloe-poc`）：`inloe-api:k8s-video4`、`inloe-web:k8s-video4`（仅打包 `dist/`，避免 nginx 模板对 ConfigMap 只读挂载执行 `envsubst` 失败）、`video_kb_chunk_map` 迁移已执行；`port-forward svc/api 18083:8080` 实测 `POST /api/videos/{assetId}/kb-sync`（`mode=QIANFAN`）对测试知识库 `0253843e-c162-4bec-aaca-e9b995ef063b`（当前 0 个文档）返回 409 `VIDEO_KB_QIANFAN_DOCUMENT_REQUIRED` 及占位文档引导，证明 Pod 经 18084 已连通千帆 8847；成功写入需先在千帆平台向“视频测试”知识库上传任意占位文档后重试。

### 4.26 HR 数字员工接入 EvoOntology 语义问答（改造既有 `HR 员工服务助手`）

- 改造对象：既有行业方案数字员工 `sol-hr-employee-service-assistant`（模板 `hr_employee_service_assistant`，显示名改为“HR 员工服务与人才数据助手”），保留原制度流程与入离职/报销等 4 个内置技能，同时新增 4 个 HR 数据技能：`hr-ontology-semantics`（HR本体语义解析）、`hr-talent-profile`（人才画像分析）、`hr-talent-recommend`（岗位人才推荐与储备）、`hr-db-query`（HR数据库只读查询）；知识库扩为 7 篇（新增 `06_EvoOntology_HR语义问答规程.md`、`07_HR数据口径与约束清单.md`），工作流更新为“识别问题类型与知识库优先判断 → 制度/口径仅知识库回答 → 需要明细时本体语义解析（resolve/browse→relations→mapping/constraints/evidence）→ 结构化只读工具优先（画像/推荐/储备）→ 仅无法覆盖或自定义统计时只读 SQL 兜底 → 核验缺口/重名/快照/脱敏 → 分层结果信封与 citations”。
- 查询模式（对齐经营分析“知识库优先 + 数据下钻”并配合本体）：
  - **知识库优先层**：本方案 7 篇本地知识文档（制度流程、数据口径与约束、EvoOntology 语义问答规程）是唯一业务知识来源；制度流程、政策解释、数据口径与汇总类问题只依据知识库回答，不调用任何 HR 数据工具，不查询其他知识库。现状核查：只读调用千帆知识库列表仅有 `数科运营分析`、`视频测试`、`招采问答知识库` 3 个，无 HR 专用知识库，因此仍采用“本地文档注入 + 本地知识库优先层”的方式，不误绑定其他知识库、不新建共享 KB。
  - **本体配合**：需要具体人才明细或统计时，下钻前必须先经 `inloe_hr_ontology_resolve`（未命中/partial 先用 `inloe_hr_ontology_browse`）解析术语、表列映射、关系、约束与证据，沿 `relations` 跟链补全映射；`severity=block` 约束必须执行并写入 `risk_notes`。
  - **结构化只读下钻优先**：按本体映射优先调用 `inloe_hr_talent_profile`（人才画像）、`inloe_hr_talent_recommend`（岗位推荐）、`inloe_hr_talent_reserve`（后备梯队/继任）。
  - **只读 SQL 兜底**：仅当结构化工具无法覆盖（如自定义统计、交叉分析、组织/学历/职称/技能分布）或返回无匹配/不可用时，才按 mapping 调用 `inloe_hr_db_tables → inloe_hr_db_describe → inloe_hr_db_query`（单条 SELECT/WITH、最多 200 行、单次问题最多尝试 2 次），不得跳过本体或结构化工具直接查库。
  - **来源分层与紧凑提交**：回答区分“知识库口径/汇总”“本体口径/约束（ontology_v1）”“数据下钻明细（结构化工具或只读 SQL）”；citations 分别标注知识库文档标题（可附小节）、ontology_v1 术语/映射/约束/证据编号、数据工具名与关键非敏感参数摘要/关键统计；最终结果提交紧凑 JSON 信封，提交成功后只回复“已提交”。
- 工具白名单：仅 `sol-hr-employee-service-assistant` 在 `inloe_result_submit` 之外额外放行 8 个 T1 只读 HR 工具 `inloe_hr_ontology_resolve / inloe_hr_ontology_browse / inloe_hr_talent_profile / inloe_hr_talent_recommend / inloe_hr_talent_reserve / inloe_hr_db_tables / inloe_hr_db_describe / inloe_hr_db_query`；其余 9 套行业方案、`bid-ask`、`bid-domain-review` 白名单不变，HR 工具经 Java `/internal/bid/tools` 内部通道执行并写 `BID_TOOL_INVOKED` 审计。
- 架构（容器无 Python/oracledb，HR 凭证与本体不进入 K8s）：新增主机侧只读桥接 `scripts/hr-bridge/server.py`（仅绑定 `127.0.0.1:18710`，POST 需 Bearer 令牌，令牌文件 `~/.config/inloe/hr-bridge-token`，日志不记录令牌/凭证），封装本机 EvoOntology HR 语义层（store `~/ai_workspace/hr-ontology/.evoontology`，当前 `ontology_v1`）、`hr-talent` 脚本（人才画像/岗位推荐/后备梯队）与 `hr-db-reader`（只读 SQL 守卫：单条 SELECT/WITH、拦截写关键字/多语句/FETCH、最多 200 行）；Java 新增 `com.inloe.poc.hr`：`HrBridgeProperties` + `HrBridgeClient` + 8 个 T1 `BidTool`（参数校验、错误码 `HR_BRIDGE_UNAVAILABLE / HR_BRIDGE_UNAUTHORIZED / HR_BRIDGE_TIMEOUT` 等），通过 `INLOE_HR_BRIDGE_URL` / `INLOE_HR_BRIDGE_TOKEN` / `INLOE_HR_BRIDGE_TIMEOUT_SECONDS` 配置；K8s 中 API Pod 通过 `host.docker.internal:18710` 访问宿主机桥接，令牌由 `inloe-api-secrets/hr-bridge-token` 注入（`deploy/k8s/api.yaml`、`deploy/poc/api-env-patch.yaml`、`deploy/k8s/secrets.example.yaml` 已同步；宿主机端口转发守护脚本已纳入 `hr-bridge` 进程）。
- 关键数据口径（写入知识库与技能指令）：在职=`JOB_Z.HR_STATUS='A'` 且一人可多任期；`EDU_Z` 字段实际含义（`DESCR` 教育形式、`DESCR1` 专业、`DESCR2` 学历、`DESCR3` 学位）；`JOB_Z.DC_JOB_LEVEL` 仅哨兵 `'0'` 不可用，岗位职级区间以岗位说明书 r6 为准；年龄/工龄/司龄为 `DC_INT_DT` 快照文本（最新 2026-10-27）非实时；绩效考核仅约 1699 条、PWE 仅 4 行，缺失标“无数据/数据不足”；岗位说明书约 2/3 岗位编码不在 `POS_Z`，不能强行 join；推荐/储备候选须在职，经验按同标准岗位 > 同子序列 > 同分类降级，缺标签不计分不猜。
- 测试：Java 全量 601 项通过（0 失败、4 跳过；含 `HrBridgeToolsTest` 4 项）；网关 `solution-templates.test.mjs` 14 项通过（含 HR 白名单隔离、7 篇知识库、8 技能、自定义指令渲染到 `SKILL.md`、提示词包含知识库优先/本体解析/结构化下钻/只读 SQL 兜底/来源分层与工具名，渲染后的技能指令同步校验分层规则）；`bid-ask-skills / bid-review-prompt / knowledge-tools / skill-package / ask` 等回归通过；另修复 OpenAPI 契约测试对 P2 技能动态路由（`skills/export|import|versions|usage|versions/{versionId}/restore`）的漏扫，`openapi.test.mjs` 9/9 通过，网关全量 209 项通过（14 跳过）。
- 实机验证（2026-12-20）：已增量发布 `inloe-api:k8s-hr1`、`inloe-gateway:k8s-hr1` 并更新 `inloe-poc` 的 ConfigMap/Secret/Deployment；`hr-bridge` 已由宿主机 LaunchAgent 端口转发守护托管（18710/18082/19000/18080/18084/8710 全部健康）。管理端 `/agents` 可见 HR 助手（8 技能、8 示例问题）；`/api/digital-employees`、技能列表/版本/观测/导出均正常；8 个 T1 HR 工具经 live `/internal/bid/tools/{name}` 实测通过（`inloe_hr_ontology_resolve` 约 64ms 解析“在职→term_employment+map_employment_job+con_hr_status”，`db_query`、`talent_recommend`、`talent_reserve`、`talent_profile`、`browse/tables/describe` 均返回预期结果，SQL 写操作/多语句/FETCH 返回 `HR_SQL_FORBIDDEN`）；真机 DSH 任务已打通 `skill → inloe_hr_ontology_resolve`（58ms，bridge 200）链路。完整端到端回答暂受既有 `qwen38-27b` 上游流式中断影响：DSH 会话日志显示多次 `llm/retry` `UND_ERR_SOCKET: terminated: other side closed`，同一时段法律方案任务亦同样超时，非 HR 改造回归。
- 应用方案：HR 数字员工的完整应用方式、查询策略、结果信封、API 示例与验证见 [docs/数字员工应用方案-人资查询.md](docs/数字员工应用方案-人资查询.md)。
- 增量发布与 18082 实机验证（2026-12-20，分层查询模式改造后）：基于 `inloe-gateway:k8s-perf4` 构建小体积增量镜像 `inloe-gateway:k8s-hr2`（仅覆盖 `gateway/src/profiles/solutions.mjs`、`gateway/solutions/template_index.json` 与 `hr_employee_service_assistant/`，镜像仅增约 264KB），滚动更新后新 Pod 内文件哈希与本地一致；因新 Pod 实测 DSH `initialize` 握手耗时约 8.6–9.2s（超过默认 8000ms 触发 `GW_DSH_STARTUP_TIMEOUT`），已在 `deployment/inloe-gateway` 增加 `INLOE_DSH_STARTUP_TIMEOUT_MS=30000`（`deploy/k8s/gateway.yaml` 与 `deploy/poc/gateway-env-patch.yaml` 已同步）。经 `http://127.0.0.1:18082` 管理员登录实测：`/api/digital-employees` 返回 26 个数字员工，HR 方案为 `family=solution`、8 个 Skill；知识库问题“年假怎么计算？”任务 `task_68fcc07e00b14f429e41` 耗时 43.4s `COMPLETED`，工具事件仅 `skill` 与 `inloe_result_submit`、未调用任何 HR 数据工具；具体人才问题“财务核算专员适合哪些推荐人选？请说明评分构成。”任务 `task_eff32774111340beac23` 耗时 75.6s `COMPLETED`，调用链为 `skill ×2 → inloe_hr_ontology_resolve (72ms) → inloe_hr_talent_recommend (27.4s) → inloe_result_submit`，未走 SQL 兜底，结果信封 `status=ok`、引用同时包含文档/本体/工具三层。验证期间另复现一次既有网关孤儿扫描竞态（15s 周期扫描对新任务“已入队未认领”窗口重复 `runTask` 导致 `GW_STATE_CONFLICT`），换幂等键重试即成功，该竞态与本次 HR 改动无关。

### 4.27 通用任务域与任务详情滚动保持（2026-12-20）

- **通用域（`domain=general`）**：全部行业方案 `sol-*` 数字员工不再绑定招采项目。网关 `gateway/src/auth.mjs` 的 `profileDomain / resolveTaskProject` 对通用域直接归一 `projectId=general` 并跳过 `assertProject`；Java `TaskDomains` + `TaskService` 在创建前归一通用域、跳过招采清单解析，详情返回 `domain=general` 且 `projectId=null`；历史 HR 任务按 `sol-*` 前缀识别。招采域（标准 6 个 + BBMG 9 个）仍要求 `projectId` 并校验 `PROJECT_ACL`，缺失返回 400。
- **页面与看板**：工作台看板列改为“项目 / 任务域”，通用任务显示“通用任务”；任务详情顶部与概况显示“通用任务（不绑定招采项目）”；管理端数字员工页对通用任务省略 `projectId`，覆盖率页对通用任务显示“查看任务详情”并隐藏覆盖率 CSV 导出。
- **结果渲染**：工作台详情将行业方案结果信封渲染为“状态 + 摘要 + 建议结论 + 下一步 + 风险提示 + 引用来源 + 问题与不确定项”，标书解析、信封、原始 JSON 与序列化错误出口统一带 `data-result-ready="true"`。
- **滚动保持**：`api/src/main/resources/static/workbench-live.js` 改为以 `[data-result-ready="true"]` 判断结果是否已渲染，避免非标书结果触发反复刷新；刷新前把 `.viewport.scrollTop` 与窗口滚动存入 `sessionStorage`（`inloe:task-scroll:<taskId>`），加载后立即恢复并设置 `history.scrollRestoration='manual'`，rAF 与 60ms 定时各补一次，`pagehide` 保存最终位置。
- **契约与文档**：`docs/openapi.json` 同步移除 `CreateTaskRequest` / `BusinessCreateTaskRequest` 对 `projectId` 的必填约束，补充 `domain` 字段与说明；HR 应用方案见 [docs/数字员工应用方案-人资查询.md](docs/数字员工应用方案-人资查询.md)。验证：网关全量 221 通过 / 14 跳过 / 0 失败、OpenAPI 9 项通过；Java `WorkbenchControllerTest` + `TaskServiceDetailTest` 通过；`inloe-web` `npm run build` 通过。
- **增量发布（2026-12-20）**：基于运行镜像增量构建并滚动发布 `inloe-api:k8s-general1`（仅覆盖最新 jar）、`inloe-gateway:k8s-general1`（基于 `k8s-hr2` 仅覆盖 `gateway/src/auth.mjs` 与 `server.mjs`）、`inloe-web:k8s-general1`（基于 `k8s-ann1` 仅覆盖 `dist/`），三组 Deployment 均 Ready、网关 `/readyz` 200。实机验证：管理员登录后 `/api/digital-employees` 返回 26 个数字员工且 11 个 `sol-*` 均为 `domain=general`、9 个 BBMG 均为 `domain=procurement`；不传 `projectId` 创建 HR 任务返回 202，详情为 `domain=general`、`projectId=null`，工作台看板与详情均显示“通用任务（不绑定招采项目）”，验证任务已取消；`/workbench-live.js` 已包含滚动保持逻辑，数据库无新增迁移。

### 4.28 人资工作台（业务工作台 · 人才洞察流程界面，2026-12-20）

- **入口与权限**：SSR `/workbench/hr`（侧栏“人资工作台”），仅 `ADMIN`（管理员）与 `ANALYST`（分析员）可见可用；`SUBMITTER` / `APPROVER` / `SUPPLIER` 不显示导航项，直接访问返回 403 页面。权限统一由 `WorkbenchController.canUseHrWorkbench(user)` 判定，与问数/知识库等分析类白名单一致；不在管理端 Vue SPA 实现。
- **三场景流程界面**：页面顶部三张场景卡（人才画像 / 岗位人才推荐 / 岗位人才储备）+ 5 步流程条（选择洞察场景 → 填写对象与范围 → 数字员工语义口径解析 → 只读能力执行 → 输出洞察与下一步），随表单、执行与结果状态高亮完成/当前/警告/失败步骤。
  - 人才画像：`key`（姓名或工号，重名重查用工号）+ 可选 `kind`（`tech/mgmt/campus`）→ `inloe_hr_talent_profile`；本体口径固定 `人才画像,在职`。
  - 岗位人才推荐：`keyword` + `top`（1..20，默认 10）+ `pool`（50..1000，默认 300）+ 可选 `minWorkYears/maxWorkYears`（0..60 且 min ≤ max）→ `inloe_hr_talent_recommend`；本体口径 `keyword + ,在职`。
  - 岗位人才储备：`keyword` + `top`（1..20，默认 10）→ `inloe_hr_talent_reserve`；本体口径 `keyword + ,后备梯队,在职`。
- **数字员工能力复用**：控制器 `HrWorkbenchController` 注入数字员工同一套 T1 只读 HR 工具 Bean（`HrOntologyResolveTool` / `HrTalentProfileTool` / `HrTalentRecommendTool` / `HrTalentReserveTool`），先做 `inloe_hr_ontology_resolve`，再调用场景工具；页面明示数字员工“HR 员工服务与人才数据助手”（`sol-hr-employee-service-assistant`）与工具名。确定性只读执行、不经过模型自由生成，无新增强制依赖。
- **结果与流程可复核**：结果区展示本体解析（术语、状态、表列映射、约束如 `con_hr_status`、映射/关系/证据计数）、工具名与耗时、步骤 trace、参数键与总耗时；候选人表（含 `EMPLID` 列）每行附带 CSRF POST 表单“人才画像”一键跳转 `scene=profile&key=<工号>`；支持“继续查询 / 调整条件”回填重试。
- **安全与体验**：`HrMarkdownRenderer` 先整体 HTML 转义再做受限 Markdown（标题、引用、列表、粗体、行内代码、表格）渲染，不信任原始 HTML；`workbench-hr.js`（CSP 外部脚本）拦截 `form[data-hr-flow]` 提交，显示进度卡与计时并禁用按钮防重复提交，无 JS 仍可原生提交；长耗时（推荐/储备约 20–30s）有明确提示。错误按 `BidToolException.status()` 返回 400/403/502/503/504，`ok=false` 返回 200 + 警告条与 warn 流程状态。
- **审计脱敏**：每次查询写 `HR_WORKBENCH_RUN`（object 为 HR 工具名），detail 仅记录 `scene/tool/tools/status/elapsedMs/ontologyMs/toolMs/resultOk/truncated/paramKeys/errorCode`，不记录查询明文、员工姓名/工号、岗位关键词或结果正文。
- **测试与文档**：新增 `HrWorkbenchControllerTest` 10 项（角色隔离、403 POST、画像/推荐/储备三场景、候选表画像联动、参数校验拒绝、本体/工具错误状态映射、`ok=false` 警告、未知场景/视角、审计不含明文与结果）与 `HrMarkdownRendererTest` 3 项（HTML 转义、表格画像表单、CSRF 门槛）；全量 Java 测试 671 项通过（0 失败、4 跳过）。完整使用说明见 [docs/数字员工应用方案-人资查询.md](docs/数字员工应用方案-人资查询.md)。
- **实机验证（2026-12-20，K8s `inloe-poc`）**：增量镜像 `inloe-api:k8s-hrwork1`（基于 `inloe-api:k8s-general1` 仅替换 jar）滚动发布后仅新 Pod 运行；经 `http://127.0.0.1:18082` nginx 实测 admin 登录后 `/workbench/hr` 200，画像（约 5.2s，6 张表格）、岗位推荐（`top=3&pool=200`，约 21.3s，3 个候选人画像按钮）、岗位储备（`top=3`，约 25.2s，6 个候选人画像按钮）均 `result_ready=1` 且无错误码；`submitter1` 访问 `/workbench/hr` 与 POST `/workbench/hr/run` 均 403，导航不显示入口。Playwright 真实浏览器验证：landing 渲染 3 张场景卡 / 5 步流程条 / 导航高亮，提交后出现进度卡（“正在执行：人才画像”），画像与推荐结果表格及流程 trace 正常，候选表“人才画像”按钮一键联动到新的画像结果；`consoleErrors` / `pageErrors` / `failedRequests` 均为空、无横向溢出。

### 4.29 招标文件发布前合规检查（按启用标注清单审核，2026-12-23）

- **入口与权限**：工作台新增页签“发布前检查”，路由 `GET /workbench/bid/tender-check?projectId=<id>&documentId=<doc>`；仅非 `SUPPLIER` 内部角色可见，供应商直接访问返回 403。发起检查 `POST /workbench/bid/tender-check/run` 额外要求 `ADMIN` / `SUBMITTER`（`requirePrep`），`APPROVER` 可只读查看报告。
- **检查口径**（`BidTenderCheckService`）：按当前租户/项目启用的默认标注清单快照（`AnnotationStore.resolveForTask`）审核指定招标文件（`kind=tender` 且解析成功 `PARSED`）的最新发布前检查任务结果 `result.checklist.findings`（兼容旧的 `BID_DOCUMENT_ANALYSIS` 任务；轻量检查任务不会覆盖项目文件页的完整 AI 分析）。判定口径：`hit` = 存在违规/风险，`miss` = 未发现，`na` = 不适用，`unjudged` = 未判定需人工复核。若最新任务未按当前清单版本生成 findings，则状态为 `NEED_RUN` 并提示重新检查。
- **结论与报告**：按清单条目后果分级（🔴致命/BLOCKER、🟠严重/HIGH、🟡一般/MEDIUM、🟢建议/LOW），汇总发布前结论：存在致命/严重违规 → `FAIL`（不通过）；其余存在违规 → `WARN`（整改后通过）；无违规但有未判定 → `REVIEW`（待人工复核）；全部未发现/不适用 → `PASS`（通过）。报告展示分组概况、违规/风险项（问题、判定标准与依据、原文定位、整改建议）、未判定条目、未发现/不适用明细及判定率；解析清单内容中的“判定/依据/整改”片段。
- **发起任务与审计**：`start` 创建轻量检查任务 `BID_TENDER_CHECK`（`agentProfile=bid-analysis`，`clientRequestId=web-<uuid20>`，上下文绑定当前清单 `profileId`/`version`）；网关按任务类型选用独立提示词 `tender-check/v4`（`gateway/src/prompts/tender-check.mjs`，按招标类型/采购类别/评审方法筛选相关清单，只输出违规与未判定项；当前已升级为 `tender-check/v5` 并增加一般逻辑校验，见 4.31），只输出 `{status, summary, checklistFindings}`，不生成完整解析大结构，`miss` 仅输出 `{itemId, verdict}`，工具白名单仅允许一次 `inloe_result_submit`（禁止额外查询/解析/待办工具），再经 `normalizeTenderAnalysis` 归一化为 `result.checklist`。写审计 `BID_TENDER_CHECK_RUN`（detail 含 `projectId/documentId/taskId/checklistProfileId/checklistVersion`），AI 结论仅作发布前参考，不替代人工复核与审批。
- **查询隔离**：`BidDocumentTaskRepository.latestByDocument` 排除 `BID_TENDER_CHECK`（项目文件 AI 分析不被轻量检查覆盖）；`latestForTenderCheck` 合并查询 `BID_DOCUMENT_ANALYSIS` 与 `BID_TENDER_CHECK`（兼容旧任务）；`latestCompletedAnalysis` 排除轻量检查任务。
- **运行状态与超时**：`RUNNING` 状态页面每 5 秒自动刷新（`<meta http-equiv="refresh" content="5">`），任务完成自动展示合规结论；任务超时/失败（如 `TIMEOUT` / `GW_TASK_TIMEOUT`）自动切换为“上次检查未完成”，展示状态与错误码并提供“按当前清单重新检查”。按百条清单逐条审核耗时较长，网关 `INLOE_TASK_TIMEOUT_MS` 默认调整为 30 分钟（`1800000`，`deploy/k8s/gateway.yaml` 与 `deploy/poc/gateway-env-patch.yaml`），仍可用 `context.deadlineAt` 覆盖。
- **测试**：新增 `BidTenderCheckServiceTest`（无文档/无清单/NEED_RUN/RUNNING/FAILED、违规与未判定聚合、FAIL/WARN/REVIEW/PASS 结论、start 请求参数与文档校验）及 `BidWorkbenchControllerTest` 新增发布前检查页面/权限/发起任务/审计/运行中自动刷新与超时展示用例；网关新增 `gateway/test/tender-check-prompt.test.mjs`（提示词版本与输出约束、工具白名单、profile 配对、普通分析任务不受影响）；相关测试与既有 `BidPrecheckServiceTest` 通过。

### 4.30 采购方招标工作台三阶段 AI 分析与展示（2026-12-23）

- **阶段划分**：内部角色访问 `/workbench/bid` 默认进入“三阶段总览”，顶部与子页签按阶段组织：① 招标文件审查（`/workbench/bid/stage/tender`：审查对象、发布前 AI 合规审查、检查结论与报告、文件/归口/条款分布入口）；② 投标方响应与围串标检查（`/workbench/bid/stage/bidders`：投标人清单、阶段二 AI 分析摘要、响应核验结论、一键运行阶段二 AI 核验；`/workbench/bid/collusion`：围串标线索全量列表、分级统计与 D 类 AI 结论）；③ 供应商评标（`/workbench/bid/stage/evaluation`：评分测算、五阶段 AI 评标流程列表与阶段进度、评分表状态、评标报告导出）。供应商角色保持原工作台，访问内部阶段页返回 403。
- **阶段一 AI 展示**：直接复用 `BidTenderCheckService.view`，总览卡片展示发布前合规结论、招标类型/采购类别/评审方法、Top 违规项与待复核数量；阶段一页面展示检查状态（含 RUNNING 自动刷新）、按清单报告、检查/未判定/GAP 统计，并保留重新 AI 合规审查（`POST /workbench/bid/tender-check/run`，`ADMIN`/`SUBMITTER`）。
- **阶段二 AI 展示与核验**：新增 `BidCollusionService.scan`（`api/src/main/java/com/inloe/poc/bid/BidCollusionService.java`），仅基于已解析投标文本层识别跨投标人线索：D01 联系电话/邮箱交叉、D02 关键人员交叉、D04 文件内容哈希一致、D05 投标文件相互提及、D03 文本高度重合（≥3 个相同文本块且 ≥200 字、重合率 ≥35%），并汇总既有 D 类 AI findings；输出 `NO_BIDDERS`/`NEED_MORE_BIDDERS`/`READY` 状态、Level-1~4 分级、风险级别、证据与局限说明；手机号在摘要与证据中统一脱敏（`maskPhones`），招标方联系方式从招标/补遗/澄清文本中提取并排除，避免误报。新增 `POST /workbench/bid/stage2/run`（`ADMIN`/`SUBMITTER`）：先对每家投标人执行 `BidPrecheckService.run`（A05 条款响应 + P01 文件问题），再执行围串标扫描，写审计 `BID_STAGE2_ANALYZE`，完成后回显核验结果与线索数量。
- **阶段三 AI 展示**：复用 `BidEvalFlowService.list/get`、`BidReviewService.scoreSheet` 与现有评分表/流程卡片，展示最新评标流程状态、当前阶段、评分表确认状态、各状态计数与 COMPLETED 报告的 HTML/JSON 链接；无投标人、无流程时给出下一步引导。
- **展示安全**：所有新增页面沿用服务端渲染与 HTML 转义、表单 CSRF 与权限校验；页面不含内联脚本，仅在已有流程详情使用外部 `/workbench-flow.js`。
- **测试与验证**：新增 `BidCollusionServiceTest`（无投标人、投标人不足、D01~D05 线索、排除招标方联系方式与手机号脱敏、无信号、D 类 AI findings 汇总）；`BidWorkbenchControllerTest` 新增三阶段总览、各阶段页、围串标页、阶段二运行与审计、角色权限（供应商 403、审批人只读）用例；后端全量 `mvn -o -q test` 通过（844 tests，0 failures）。本地 `inloe-poc` 部署镜像 `inloe-api:k8s-stage-1`，Playwright 实测 `/workbench/bid`、`/stage/tender`、`/stage/bidders`、`/stage/evaluation`、`/collusion` 均 200、无 JS 报错与横向溢出，阶段一真实 v4 检查结果正常展示。

### 4.31 招标文件一般逻辑 AI 校验（2026-12-23）

- **目标与口径**：发布前检查新增独立于标注清单的全文一般逻辑校验，覆盖五类明显逻辑问题：分值合计（商务分/技术分/价格分/资信分等分项之和与总分或权重合计不一致，如“商务分30分+技术分50分≠满分100分”）、前后表述矛盾（资格等级、业绩、工期/质保期、付款比例、保证金、预算/限价、数量参数、联合体/分包/进口产品等章节间不一致）、日期时限顺序（开标早于投标截止、投标有效期明显不足等）、程序与评审逻辑（评标办法与细则矛盾、评委人数/推荐数量/废标条款冲突、评分项重复或重叠）、引用与定义不一致；只报告有明确原文证据的实质矛盾，不臆测未载明内容，正常分项拆合与不同阶段合理差异不报。
- **网关提示词与归一化**：`gateway/src/prompts/tender-check.mjs` 升为 `tender-check/v6`（v5 初版后补齐采购方式专用条目过滤与分值误报约束），输出结构新增 `logicIssues[]`（`type/severity/title/description/basis/evidence[]/suggestion`，证据要求至少两处互相矛盾的原文短句与条款号/页码），并明确与清单 `violations` 去重、无问题时返回空数组 `[]`；`gateway/src/results/tenderAnalysis.mjs` 新增 `normalizeLogicIssues`（严重度归一到 🔴致命/🟠严重/🟡一般/🟢建议、证据数组裁剪最多 4 条、按标题去重、兼容 `generalLogicIssues`/`logicFindings` 别名、`status=failed` 时清空），`normalizeTenderAnalysis` 顶层恒输出 `logicIssues`；`normalizeChecklist` 增加确定性过滤：按 `tenderProfile.tenderType` 识别公开招标等采购方式，发现“竞争性谈判/磋商适用情形、单一来源适用情形、直接采购适用情形、询比价/竞价条件”与文件采购方式不匹配时强制转为 skippedItemIds，不依赖模型自觉跳过；`gateway/src/results/salvage.mjs` 支持 `logicIssues` 段抢救修复；网关默认 requirements 文案同步更新。
- **结论与报告**：`BidTenderCheckService` 读取 `result.logicIssues`（兼容 `result.checklist.logicIssues`）并装饰为 `logicIssues[]`/`logicSummary`（致命/严重/一般/建议计数、按等级排序、多处证据拼接 `evidenceText`），同步写入 `summary.logicTotal/logicBlocker/logicHigh/logicMedium/logicLow/logicBySeverity`；一般逻辑问题纳入发布前结论：含致命/严重逻辑问题 → `FAIL`，仅一般/建议逻辑问题 → `WARN`，无问题时保持原有 `PASS`/`REVIEW` 判定；缺少 `logicIssues` 字段的旧版检查结果返回 `NEED_RUN`（提示“已有检查结果未包含一般逻辑校验，请重新检查”），避免把旧结果误展示为“0 项逻辑问题”。工作台报告新增“一般逻辑校验（N）”卡片（风险等级/问题类型/问题与判断依据/多处原文证据/修改建议，无问题时显示已完成校验提示），检查结论区新增“一般逻辑问题”指标与等级分布，阶段一页面与三阶段总览同步展示一般逻辑问题摘要与 Top 问题。
- **契约与测试**：`docs/openapi.json` 的 `TenderAnalysis` 增加 `logicIssues` 属性与 `TenderLogicIssue` schema。网关新增/更新 `tender-check-prompt.test.mjs`（v6、采购方式过滤、五类校验口径、多处证据、去重、空数组）与 `tender-analysis.test.mjs`（logicIssues 归一化、严重度映射、别名兼容、失败清空、采购方式专用条目确定性跳过）；Java 新增 `BidTenderCheckServiceTest` 用例（旧结果缺 logicIssues → NEED_RUN、严重逻辑问题升级 FAIL、仅一般逻辑问题 WARN、空逻辑问题 PASS、证据数组与排序、start requirements 含一般逻辑）并扩展 `BidWorkbenchControllerTest`（报告逻辑卡片、状态指标、阶段一/总览摘要），全量 Java 测试 847 项通过（0 失败、4 跳过）。
- **本地部署与实测**：升级镜像 `inloe-api:k8s-logic-1`、`inloe-gateway:k8s-logic-2`（v6）发布至 `inloe-poc`；升级前旧 v4 结果在阶段一显示 `需重新检查`（提示未包含一般逻辑校验）。触发真实 v5 任务 `task_62812c777c5f4ec49d6a`（项目 `project_001`、招标文件 `doc_331aabb81a3941d0afa375`、标注清单 113 条）完成并输出 7 项一般逻辑问题，随后用户指出公开招标项目却把“单一来源/直接采购”等条目判为命中；v6 确定性过滤修复后，重新触发真实任务 `task_3320768113284fc4a1d8`（`promptVersion=tender-check/v6`、`COMPLETED`）：标注清单 113 条中 6 条不适用项被跳过（含 1.4.3 竞争性谈判/磋商、1.4.4 单一来源、1.4.5 直接采购、1.4.6 询比价/竞价、1.2.2、完整性-15），不再出现“公开招标却套用单一来源/直接采购条款”的判定；清单命中 7 项、未判定 82 项，`logicIssues` 7 项。Playwright 实测 `/workbench/bid/tender-check`、`/workbench/bid/stage/tender`、`/workbench/bid` 均 200、无 JS 报错与横向溢出，一般逻辑卡片、未纳入清单项与证据展示正常。已知残余问题：模型在 v6 任务中仍误报“商务部分子项分值合计41分”（原文 6+5+6+30=47），后续需继续补充确定性算式校验。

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
| /internal/agent/profiles | GET | 已注册数字员工能力目录（标准 6 + BBMG 9 + 行业方案 11；含白名单、schema/prompt 版本与方案元数据；需 `x-inloe-tenant`） |
| /healthz | GET | 存活检查：实例 ID、Pod 名、进程数、按状态任务计数、最老排队时长 |
| /metrics | GET | Prometheus 指标文本（不鉴权；存储异常仍 200，注释暴露错误码） |
| /readyz | GET | 就绪检查：恢复完成、MySQL、Redis、进程池、draining |
| /internal/agent/tasks/{id}/events | GET | SSE 事件流，支持 `Last-Event-ID`/`afterSeq`；`format=json&afterSeq=N` 返回补拉快照 |

调用方身份通过 `x-inloe-tenant` 头传递，与请求体 `tenantId` 不一致直接 403。

### 5.2 BBMG 标书审查数字员工（bbmg-bid-dsh）

标书审查业务服务 `bbmg-bid-dsh` 的九个数字员工（`bbmg-bid-page-ocr / outline / classify / rubric-extract / rubric-draft / req-decompose / gate-check / score-item / evidence-verify`）注册在本仓库网关，**本仓库 `gateway/src/profiles/bbmg.mjs` 为唯一真源**：

- 注册与配对校验：`gateway/src/auth.mjs`（工具白名单仅 `inloe_result_submit`）
- 提示词与结果兜底：`gateway/src/runtime/dsh.mjs`；结果信封校验：`gateway/src/server.mjs`
- mock 联调：`gateway/src/runtime/mock.mjs`；测试：`gateway/test/bbmg.test.mjs`
- 能力目录：`GET /internal/agent/profiles`（需 `x-inloe-tenant`），返回全部数字员工及 BBMG 九项的 `taskType/label/schemaVersion/promptVersion/app/toolAllowlist`
- 业务侧契约对应 `bbmg-bid-dsh/app/dsh/profiles.py`；业务仓库不再保存网关模块副本

### 5.3 行业方案数字员工（router_agent solution_templates 迁移）

从 `router_agent/solution_templates` 迁移的 10 套行业方案包（智能体配置 + 5 篇知识库 + 4~5 个 Skills + 工作流 + 推荐问题/校验用例）与 1 套自定义单库经营分析方案包落盘于 `gateway/solutions/**`，在网关注册为 `sol-<template_id>` 数字员工（共 11 个，含 `sol-legal-contract-assistant`、`sol-hr-employee-service-assistant`、`sol-finance-tax-compliance-assistant`、`sol-info-company-ops-manager-assistant` 等）：

- 注册与配对校验：`gateway/src/profiles/solutions.mjs` + `gateway/src/auth.mjs`；`taskType = agentProfile = sol-*`，默认工具白名单仅 `inloe_result_submit`（HR 方案额外放行 HR 只读工具，经营分析方案额外放行 `inloe_kb_query`、`inloe_ledger_query`（台账兼容优先）与可选兜底 `inloe_db_query`，且强制单一千帆知识库 `133ce878-2fc0-41ca-925e-5f26cb40b1c9`；`inloe_data_describe`/`inloe_data_query` 已纳入工具目录与 DSH 插件范围校验，Phase 1 暂未加入 OPS 模板默认白名单）
- 提示词：`buildSolutionPrompt`（角色/风格/风险边界 + Skills + 工作流 + 知识库全文或单库约束 + 用户请求/附件 + 统一结果信封）；`runtime/dsh.mjs` 注入 `input.requirements` 与最多 5 个 `fileIds` 附件（单附件 64KB 截断），并为绑定知识库的方案注入 `INLOE_KB_SCOPE_IDS` 与内部令牌 `kbScopeIds`
- 结果契约：`{status: ok|uncertain|error, data:{summary,decision,next_steps[],risk_notes[],citations[]}, issues[]}`；`server.mjs setResult` 对不合契约结果返回 `GW_RESULT_INVALID`，跳过 tender-analysis 归一化
- mock 与测试：`runtime/mock.mjs` 返回合法最小信封；`gateway/test/solution-templates.test.mjs` 覆盖注册/配对、模板完整性、能力目录、提示词、信封校验、结果落库与 mock 全链路
- 能力目录：`GET /internal/agent/profiles` 返回 `family=solution`、`domain=general` 的 `templateId/industry/role/demoQuestions/skills/knowledgeBase/schemaVersion/promptVersion`；接入方按该目录分组展示
- 任务域：行业方案任务不绑定招采项目，`POST /internal/agent/tasks` 与 Java `POST /api/tasks` 均可省略 `projectId`，服务端统一归一为 `general`；详情返回 `domain=general`、`projectId=null`
- 迁移边界与后续分期见 [docs/router-agent迁移说明.md](docs/router-agent迁移说明.md)

网关 `GET /internal/agent/profiles` 是能力目录的唯一真源；管理端已通过 `/api/digital-employees` + `inloe-web` `/agents` 页面展示并可直接发起任务（见 4.20）。Inloe 插件侧已实现“数字员工能力”面板与 `GET /api/inloe/capabilities` 代理（插件版本 `0.5.10`）：配置 `INLOE_DSH_GATEWAY_URL` 如 `http://127.0.0.1:8090`、可选 `INLOE_DSH_TENANT_ID`（默认 `tenant_001`）后，按标准 / BBMG 标书审查 / 行业方案分组展示同源能力目录；未配置时面板提示未接入且接口返回 `configured=false`。插件侧不重复维护清单。

完整契约见 [docs/openapi.json](docs/openapi.json)，变更规则见 [docs/API-变更规则.md](docs/API-变更规则.md)：OpenAPI 3.0.3，当前契约版本 v1.8.0，覆盖网关内部 API 与 Java 对外 API（任务、标注清单、数字员工/技能、模型服务商、问数、知识库、标书域、视频知识等），含统一错误码、九态枚举、九种事件、SSE 帧格式与请求/响应示例；`tender-analysis/v1.1` 附加 checklist 块：`npm run openapi:check` 是合并前必跑的契约回归，检查路由全覆盖、状态/事件枚举、错误响应统一为 `ErrorResponse`、`$ref` 可解析、示例符合 schema，并含反向用例（删除路由或枚举值必须失败）。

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
mysql -u root -p < db/schema.sql         # 60 张表（含组织/授权/数仓凭证/标书/视频知识/标注金额区间/履约台账/数据中台）
cd deploy && docker compose up -d        # 容器编排；HTTPS 部署时设 INLOE_SESSION_COOKIE_SECURE=true
```

浏览器访问 `http://127.0.0.1:8080/login` 使用试点账号登录；账号默认 `admin` / `submitter1` / `approver1`（可用 `INLOE_*_USERNAME` 覆盖）。未登录访问 `/api/**` 返回 401，页面请求跳登录页。角色含提交人、审批人、管理员、分析员与供应商；租户是外层边界，租户内按“所属组织及下级 + 例外授权”限定可见数据（见 4.18），审批人不能审批自己创建的任务，提交人不能审批，管理员可看整个租户。登录失败 5 次锁定 15 分钟，闲置会话 30 分钟、绝对会话 8 小时。登录态用 `GET /api/auth/me` 查询；写操作需带 CSRF 令牌（`GET /api/auth/csrf`）。Java 侧只做业务：权限、任务落库、审批流、审计。不持有提示词、不直连 DSH。

登录后 `/` 是服务端渲染的业务工作台：提交人上传 PDF / Word（.doc/.docx）/ 纯文本招标文件（≤10MB）并建任务，审批人在任务详情页通过/拒绝，创建人或管理员可取消；任务看板按角色收敛（提交人只看自己、审批人看本项目、管理员看本租户），支持数字分页、项目筛选与“全部 / 进行中 / 已完成 / 异常”状态页签；审批人/管理员还可用 `/workbench/approvals` 查看待办、管理员用 `/workbench/audit` 查审计。写操作全部走表单 + CSRF；详情页把 `tender-analysis/v1` 结果渲染为项目概况、资格条件、评分办法、关键条款、风险与澄清分区，每条附原文定位与置信度，非结构化结果回退为 JSON。工作台只是 JSON API 的另一种入口，未新增对外契约。

数字员工页面（`/agents`）：展示网关能力目录全部数字员工，支持按分组/关键词筛选、查看示例问题与 Skills，并直接提交问题轮询任务状态与结构化结果（见 4.20）。

企业标注清单（W4）：`/api/annotations` 支持清单 CRUD、草稿条目维护、Markdown/CSV 导入导出、版本发布与集团审核、历史版本恢复、租户默认清单、项目绑定（`GET/PUT/DELETE /api/annotations/project-bindings/{projectId}`），以及按不含税金额区间适用（W4-A6，迁移 `20261230_annotation_amount_scope.sql`，`profile.min_amount/max_amount` 左闭右开）；ADMIN 可写、ADMIN/APPROVER 可读，动作写审计。建任务时 Java 按“显式 `checklistProfileId/version` > 项目绑定 > 企业区间清单（金额取最高限价 > 预算 > 报价合计）> 租户默认清单”解析已发布快照写入 `context.checklist`，客户端传入的清单会被覆盖；`bid_task` 记录 `checklist_profile_id/checklist_version`，结果按快照计算覆盖率（阈值 0.9，未达标置 `needsManualReview`，不阻断）。设计与接口见 [docs/PRD-企业标注维护.md](docs/PRD-企业标注维护.md) 与 [docs/W4-Tickets-企业标注维护.md](docs/W4-Tickets-企业标注维护.md)。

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
cd api && mvn test                # 当前 613 个用例：0 失败、4 跳过（MinIO/外部依赖门控）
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
- **重启恢复**：默认在启动时收敛未终结任务（见 4.2）。`RUNNING` 任务不自动续跑，转 `FAILED`（`GW_RECOVERED_ORPHAN`）；待审批任务在 `INLOE_APPROVAL_TIMEOUT_MINUTES` 关闭时同样转 `FAILED`，开启时沿用落库审批超时时间继续等待并在到期时转 `TIMEOUT/GW_APPROVAL_TIMEOUT`；`QUEUED` 会重新入队并沿用原截止时间。每任务独立 DSH 进程，正常结束/失败/取消都会退出；M1-A1 起每个网关附带 detached watchdog 登记 DSH 子进程，网关被 SIGKILL 时清杀，启动时清扫 `ppid=1` 且 owner 已死的残留（同机存活实例不动）。多副本通过 `owner_instance_id` + 心跳租约识别归属，启动恢复/周期扫描跳过心跳新鲜的远端任务，可按 `INLOE_RECOVER_ON_START=0` 关闭指定副本的恢复扫描。
- **模型凭据**：模型服务商现由管理端 `/workbench/settings/models` 配置（API Key AES-256-GCM 加密入库，网关生成 cordis patch 并按子进程环境变量注入），仍支持 `DEEPSEEK_API_KEY` 环境变量兜底；真实轮次已端到端跑通（审批→COMPLETED）。`tender-analysis` 结果契约与 `bid-review/v5` 提示词已完成真实模型复验。当前 POC 环境默认模型为 `baidu/qwen38-27b`，仅配置单个服务商；长思考阶段上游流式连接中断时已实现流空闲超时、重试与备用模型切换代码，接入第二个服务商后可启用真实降级（见 `docs/待用户决定事项.md` X1）。
- **解析质量**：mock 运行时用启发式规则生成结构，只用于打通链路与校验渲染，条款/分值抽取精度不代表真实模型水平；真实模型已跑通两份真实文件，人工标注基线与召回率/准确率统计仍待补。
- **插件树挂载**：已把 `plugins/inloe-dsh-plugin` 注册进 sdk profile（patch 层 insert 本地路径），真实轮次由模型直接调用 `inloe_project_query` / `inloe_result_submit`；T3 工具经 `approval/request` 回到客户端，`allowed-once` 后结果落盘 `INLOE_RESULT_ROOT/<taskId>.json`。
- **真实工具事件**：DSH `tool/call`、`tool/result` 已映射为 `TOOL_CALL_STARTED/ENDED` 并累加任务 `toolCallCount`；配额仍由插件树按 `INLOE_MAX_TOOL_CALLS_PER_TASK` 拒绝超限调用。
- **agent profile**：已用 profile patch 关闭 bash/pwsh/fs/web 等通用工具（`deploy/cordis.patch.sdk.yml`），仅保留业务白名单与只读 `working_directory`；提示词已版本化（`gateway/src/prompts/bid-review.mjs`，当前 `bid-review/v5` 输出 `tender-analysis/v1.1`，结果携带 `promptVersion`）。
- **文件沙箱**：DSH 自身 `sandbox-policy` 默认 `read-only`（纵深防御）；INLOE 工具走独立围栏——建任务时校验并落 `INLOE_SCOPE_ROOT/<taskId>.json` 白名单，工具按 `sess_<taskId>` 读取 scope，只允许存储根下的直接子文件，拒绝绝对路径/`..`/子目录/符号链接，读限 10MB、写限 1MB，结果原子写。相关环境变量：`INLOE_SCOPE_ROOT`、`INLOE_MAX_DOCUMENT_BYTES`、`INLOE_MAX_RESULT_BYTES`。
- **超时后轮次终止**：DSH 0.2.2-rc.5 没有 `session/cancel`。W2-B1 起每任务独立进程，中止时直接关闭该任务的子进程（`SIGTERM`，3s 未退出 `SIGKILL`），真正停止模型轮次，不影响其他任务。
- **上传归属**：上传必须携带 `x-inloe-tenant`，归属元数据落 `INLOE_FILE_OWNER_ROOT`（默认 `data/file-owners`）；建任务时校验 fileId 归属租户与任务租户一致，跨租户引用或缺失归属元数据一律 403 `GW_FILE_FORBIDDEN`。文件尚未绑定项目，生产建议改对象存储直传并在 ACL 中绑定租户+项目。
- **工作台上传**：POC 工作台接收 PDF、Word（.doc/.docx）和 UTF-8 文本（≤10MB），由 Java 用 Apache Tika 抽取纯文本后转交网关 `/internal/files`；扫描件不内置 OCR，抽取为空时提示改用含可复制文本的文件。模型提示词只注入原文前 256KB（`INLOE_PROMPT_DOC_BYTES`），超出部分显式标注截断。对象存储直传链路（`/api/files/presign` + `/api/files/{fileId}/complete`）已落地，视频知识模块已使用该链路；生产仍需补病毒扫描、OCR 与内容合规。
- **Java 侧**：已验证 `mvn package`、启动、`/actuator/health` 与经 Java 的完整审批链路；MySQL 落库已启用（任务/事件/审批/审计，终态后补拉 `RESULT_READY`）。工作台链路（登录 → 上传 → 建任务 → 审批 → 结果）已用 mock 网关实测通过。