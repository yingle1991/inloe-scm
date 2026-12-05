---
title: INLOE AI 招投标数字员工平台 · 基于 DeepSeek Harness（DSH）的技术架构与实施设计 V2.0
author: INLOE 技术团队
keywords: [INLOE, DeepSeek Harness, DSH, Cordis, Spring Boot, 数字员工, 招投标, 技术实施方案]
docx:
  cover: {enabled: true}
  toc: {enabled: true, depth: 3, title: 目录, dynamic: false}
  page: {size: A4, margin: {top: 2.4cm, bottom: 2.4cm, left: 2.4cm, right: 2.4cm}}
  font: {body: {eastAsia: 宋体, latin: Times New Roman, size: 10.5pt}}
  heading: {h1: {color: "0F2E5C"}, h2: {color: "123A78"}, h3: {color: "1F4E79"}}
  table: {style: grid, alignment: center, cellAlignment: left, verticalAlignment: center, headerFill: "DCE6F7", headerBold: true}
---

# 文档信息

| 项目 | 内容 |
| --- | --- |
| 文档名称 | 基于 DeepSeek Harness（DSH）的技术架构与实施设计 |
| 文档版本 | V2.0 |
| 文档状态 | 研发实施蓝图，可作为排期与技术验收依据 |
| 适用范围 | INLOE AI 招投标数字员工平台首期建设 |
| 前置文档 | 《INLOE AI 招投标数字员工平台系统技术架构设计说明书 V1.0》 |
| 技术路线 | DSH 负责 Agent 运行，Java 负责业务主系统，插件扩展形成专业数字员工 |
| 读者对象 | 研发负责人、后端与前端工程师、测试、运维、技术评审人 |

> 本文档的口径：能写进接口、表结构、排期和验收标准的，按可执行标准写；尚需与所选 DSH 版本核对的，明确标注「待版本核对」，不作既成事实陈述。附录 B 汇总了全部事实核对结果。

# 1 导读与范围

## 1.1 这份文档要解决什么

V1.0 回答的是「这个平台由哪些层次、哪些组件、哪些流程构成」，属于架构基线。V2.0 要回答的是另一类问题：研发第一周该建哪些工程、Java 和 DSH 之间到底用什么协议说话、任务状态由谁负责推进、插件放在哪里、哪些表今天就要建出来。

判断一份实施设计是否合格，本文档采用四条标准：接口能否被第三方按文档实现、状态机是否封闭且无歧义、表结构能否直接建表、验收标准能否被测试用例判定。达不到的条目，本文档不写成结论。

## 1.2 四条原则及其落地约束

| 原则 | 落地约束 | 违反时的判定信号 |
| --- | --- | --- |
| DSH 负责 Agent 核心运行，不重复造轮子 | 不实现 Agent Loop、模型适配、会话日志、工具注册表；这些由 DSH 通过 Cordis 插件提供 | 出现自研的对话循环或消息存储格式 |
| Java 负责业务主系统 | 项目、权限、审批、知识、审计、报表全部落在 Spring Boot | Java 侧出现 Agent 提示词或模型调用代码 |
| 通过插件扩展形成专业数字员工 | 数字员工等于「Agent 定义 + 专属工具 + 业务知识 + 执行规则」四件套，不是独立应用 | 每新增一个员工就新增一套服务与数据库 |
| 企业数据、权限、审批、审计由 INLOE 掌控 | 浏览器永不直连 DSH；DSH 永不直连业务库 | DSH 进程里出现数据库账号或业务 SQL |

## 1.3 与 V1.0 的关系

V1.0 的六层结构（业务应用、数字员工协作、Harness 运行治理、知识与规则、工具与集成、基础设施）在 V2.0 收敛为五层，核心变化是「Harness 运行治理层」从自建改为复用 DSH，INLOE 只保留治理的决策权，不再实现运行时。术语延续不变：五档可信结论、工具分级 T1–T4、围串标八维 D01–D08、六个知识域继续沿用。完整对照见附录 A。

## 1.4 不在本文档范围内

以下内容不在 V2.0 的交付范围，排期时不得计入：招标业务规则库的全量内容编撰、历史标书迁移清洗、移动端应用、评标专家库外部对接、多语言界面。这些属于独立工作项。

# 2 总体技术架构

## 2.1 分层结构

采用五层加一个门户的结构，避免把所有能力堆进 DSH：

```text
INLOE 产品门户
  Web 工作台 · 项目管理 · 数字员工 · 运营管理
────────────────────────────────────────────
第一层  业务应用层
  招标解读 · 资信匹配 · 技术标编制 · 报价分析 · 合规审查 · 风险分析
────────────────────────────────────────────
第二层  INLOE 业务中台（Java / Spring Boot）
  项目中心 · 任务中心 · 流程审批 · 企业权限 · 知识服务
  文件服务 · 审计中心 · 报表中心
  SDK / JSON-RPC / 事件回传
────────────────────────────────────────────
第三层  DSH Harness 运行时（开源复用）
  DeepSeek Harness + Cordis
  Agent Loop · Session 管理 · 模型适配 · 工具执行
  插件组合 · Sandbox / Approval · Telemetry · 运行事件
────────────────────────────────────────────
第四层  INLOE 专属插件与工具
  招投标领域插件 · 企业资信插件 · 知识检索插件
  文档处理插件 · 风险规则插件 · 外部数据 MCP
────────────────────────────────────────────
第五层  基础设施
  MySQL 8 · Redis · 对象存储 · 向量检索 · 全文检索 · Docker
```

## 2.2 分层职责与边界

| 层 | 核心职责 | 明确不做的事 | 主要技术 |
| --- | --- | --- | --- |
| 业务应用层 | 承载具体业务的页面、状态、审批和结果管理 | 不直接调用 DSH，不持有模型凭据 | Vue 3 + TypeScript |
| 业务中台 | 租户与项目权限、任务编排、知识服务、审批流、审计、文件 | 不实现 Agent 逻辑与提示词 | JDK 17 + Spring Boot |
| DSH 运行时 | Agent Loop、Session 日志、工具执行、模型适配、沙箱与审批原语 | 不访问业务库，不做业务判定 | Node.js + TypeScript + Cordis |
| 插件与工具 | 把 INLOE 的专业能力以受控工具形式暴露给 Agent | 不写业务库，不绕过工具网关 | TypeScript 插件 + MCP |
| 基础设施 | 数据、缓存、文件、检索、容器 | 不承载业务规则 | MySQL 8 / Redis / S3 / 向量库 |

## 2.3 层间四条例不可越的约定

- 业务应用层只与 Spring Boot 通信，任何页面都不持有 DSH 地址。
- 业务中台不把 Agent 提示词、上下文拼装逻辑写进 Java，只下发任务参数与权限范围。
- DSH 运行时与插件不持有数据库连接，所有数据读写通过 INLOE 工具接口完成。
- 插件不得绕过工具网关直连外部系统；外部访问统一走 MCP 与工具权限校验。

这四条是后面所有接口、表结构与部署设计的共同前提。任何一条被打破，第三方的安全边界就不再成立。

## 2.4 一个必须说清的技术事实

DSH 本身是 Cordis 上的插件树：模型适配器、工具注册表、会话日志和 Agent Loop 全部是插件，通过 Cordis Context、类型化事件和可逆副作用组合，不存在需要打补丁的特权内核。因此 INLOE 扩展能力的正确方式是**挂载插件到插件树旁边**，而不是修改 DSH 源码。这条事实决定了第 6 章插件规范的全部写法。

# 3 DSH 的部署方式

## 3.1 第一版采用独立进程部署

不要把 DSH 与 Java 打包成一个应用。两者运行时不同、发布节奏不同、故障域也不同，混在一起会让一次模型或插件的升级变成业务停机。

| 服务 | 技术 | 职责 | 首期副本 |
| --- | --- | --- | --- |
| inloe-web | Vue 3 / TypeScript | 产品界面 | 1 |
| inloe-api | Java 17 / Spring Boot | 业务 API、权限、审批、审计 | 1 至 2 |
| inloe-dsh-gateway | Node.js / TypeScript | DSH 进程池、协议适配、事件转发 | 1 |
| inloe-dsh-worker | Node.js / DSH | Agent 执行，按并发扩容 | 2 |
| inloe-mysql | MySQL 8 | 业务数据 | 1 |
| inloe-redis | Redis | 缓存、任务协调、限流 | 1 |
| inloe-storage | S3 兼容对象存储 | 文件与产物 | 1 |
| inloe-search | 向量检索 + 全文检索 | 知识查询 | 1 |

## 3.2 进程关系

```text
            用户浏览器
                |
                v
          INLOE Web（Vue）
                |
                v
        Spring Boot API
                |
     +----------+----------+
     |          |          |
     v          v          v
   MySQL      Redis    文件存储
                |
                v
        DSH Gateway（INLOE 自建）
                |
        会话映射 / 进程池 / 事件转发
                |
     +----------+----------+
     |                     |
     v                     v
 DSH Worker 01         DSH Worker 02
 dsh --profile sdk     dsh --profile sdk
 DSH_HOME=/var/dsh/w1  DSH_HOME=/var/dsh/w2
     |                     |
  Agent / Tools / Models  |
     +----------+----------+
                |
            执行结果与事件
                |
                v
        Spring Boot API
                |
            业务审核
```

DSH Gateway 是 INLOE 建议增加的集成适配服务，**不是 DSH 官方自带的独立产品模块**。这一点在技术评审与对外表述中都不得混淆。

## 3.3 为什么不让浏览器直接访问 DSH

五条理由，前四条是业务理由，第五条是技术事实：

- 企业业务必须先经过 INLOE 才能确定用户对当前项目的访问权限。
- 必须由 INLOE 决定本次任务的可用知识范围，DSH 无从判断知识域的密级。
- 必须由 INLOE 决定数字员工可用哪些工具，工具白名单属于业务配置。
- 必须由 INLOE 保存任务、结果与操作记录，用于审计与复盘。
- 技术事实：DSH 的 `sdk` profile 是 stdio 形态的 JSON-RPC 运行时，标准输出专用于换行分隔的 JSON-RPC 帧，SDK 形态不启动 Web 服务器。把它直接暴露给浏览器既无路径也无意义。

## 3.4 Worker 的部署粒度

| 维度 | 建议 | 理由 |
| --- | --- | --- |
| 进程粒度 | 一个 Worker 进程服务一个 DSH Home | SDK 的插件变更影响整个 Home，隔离 Home 才能隔离插件升级 |
| 租户隔离 | 首期按进程隔离；同一进程内不混跑不同租户任务 | 与第 8 章租户隔离要求对齐 |
| 并发模型 | 单进程内串行执行任务，靠多进程扩并发 | stdio 单通道，串行最稳，避免帧交错 |
| 扩缩容 | 按队列积压扩 Worker，最小 2 个 | 留出一个进程做升级与故障切换 |
| 超时 | 初始化 5 秒（对应 `startupWaitMs`），任务级 30 分钟 | 初始化过短会在 MCP 服务器首次连接时失败 |

## 3.5 故障与恢复

| 故障 | 现象 | 处理 |
| --- | --- | --- |
| Worker 进程崩溃 | Gateway 读到 stdio EOF，进程退出 | 任务置 FAILED 或按策略重试一次，换 Worker 重建 |
| Worker 无响应 | 心跳超时 | 先取消任务，再发终止信号，最后强杀并重建 |
| 插件加载失败 | 初始化失败，进程退出 | 滚动回上一插件版本，任务不重派直到版本回退完成 |
| Gateway 自身重启 | Java 侧连接中断 | Java 按任务 ID 重连并拉取历史事件，任务不重跑 |
| 模型侧限流 | 工具链中断 | 由 DSH 内部重试，超过阈值上报任务级错误 |

注意 SDK 形态不启用 HMR：配置与插件变更在下一个进程生效，所以恢复手段是「换进程」而不是「热更新」。

# 4 Java 与 DSH 的集成接口设计

这是整套方案最值得认真设计的地方。集成设计一旦含糊，后面所有业务都会在「状态到底由谁推进」这个问题上打架。

## 4.1 两种集成方案

DSH 官方提供 SDK Profile、SDK JSON-RPC Server 与 TypeScript、Python 两种 SDK，官方架构另有 headless 运行形态。一个容易误解的细节是：官方 SDK Server 走的是标准输入输出流，并不天然是一个 HTTP 服务。

| 方案 | 形态 | 优点 | 缺点 | 结论 |
| --- | --- | --- | --- | --- |
| 方案 A：Java 直接管理 DSH 进程 | Java 启动子进程，通过标准输入输出交互 | 组件少，一天内可打通 | 进程管理、并发隔离、故障恢复、流式输出全要 Java 自己写 | 仅用于 POC 验证 |
| 方案 B：增加 DSH Gateway | Java 调 Gateway 内部 HTTP API，Gateway 管理 DSH 进程与 JSON-RPC 通信 | 运行时隔离、统一流式处理、会话映射、重试与恢复集中在网关 | 多一个需要运维的服务 | 生产正式方向 |

选择方案 B 的三条决定性理由：

- INLOE 后续是多企业、多项目、多数字员工同时运行，进程池与队列必须集中管理。
- stdio 的单通道特性要求把「进程」与「HTTP 会话」解耦，这层映射放 Java 里会把网络与进程逻辑混进业务代码。
- 官方 SDK 形态不启动 Web 服务器，也禁用 HMR，意味着重启与路由必须由外部统一编排。

## 4.2 内部 API 契约

以下是 INLOE 自己的接口契约，不是声称 DSH 官方提供这些 HTTP 地址。统一前缀 `/internal/agent`，仅在内网暴露，调用方是 Spring Boot。

| 接口 | 方法 | 功能 | 幂等 |
| --- | --- | --- | --- |
| /api/agent/tasks | POST | 创建数字员工任务 | 按 clientRequestId 幂等 |
| /api/agent/tasks/{id} | GET | 查询任务状态与结果摘要 | 是 |
| /api/agent/tasks/{id}/cancel | POST | 取消任务 | 幂等，重复调用返回当前态 |
| /api/agent/tasks/{id}/approve | POST | 提交人工审批结论 | 按 approvalId 幂等 |
| /api/agent/sessions/{id} | GET | 查询会话元信息与消息投影 | 是 |
| /api/agent/tasks/{id}/events | GET | 获取任务事件流，SSE | 支持 Last-Event-ID 续传 |

## 4.3 创建任务请求

```json
{
  "tenantId": "tenant_001",
  "projectId": "project_001",
  "taskType": "BID_DOCUMENT_ANALYSIS",
  "agentProfile": "bid-analysis",
  "clientRequestId": "req-20261204-0001",
  "input": {
    "fileIds": ["file_001"],
    "requirements": "重点识别资格条件和评分标准"
  },
  "context": {
    "knowledgeScope": "project",
    "approvalRequired": true,
    "toolAllowlist": ["parse_document", "extract_clause", "search_knowledge"],
    "deadlineAt": "2026-12-04T18:00:00+08:00"
  },
  "callback": {
    "mode": "sse",
    "resultUrl": "http://inloe-api/internal/hooks/agent-result"
  }
}
```

四个字段是安全边界的承载点，不允许省略：`tenantId` 与 `projectId` 决定数据范围，`toolAllowlist` 决定能力范围，`approvalRequired` 决定是否进入人工闸门。Gateway 必须校验这四项与调用方身份一致，而不是只信任请求体。

## 4.4 任务状态机

状态由 INLOE 管理，DSH 只上报运行事实。状态集合必须封闭。

| 状态 | 含义 | 进入条件 | 可迁移至 |
| --- | --- | --- | --- |
| CREATED | 用户创建任务 | 请求落库 | AUTHORIZED、CANCELLED |
| AUTHORIZED | 租户、项目、权限校验通过 | INLOE 鉴权通过 | QUEUED、FAILED |
| QUEUED | 等待运行资源 | 进入调度队列 | RUNNING、CANCELLED、TIMEOUT |
| RUNNING | DSH 正在执行 Agent | Worker 领取任务并完成初始化 | WAITING_APPROVAL、COMPLETED、FAILED、TIMEOUT、CANCELLED |
| WAITING_APPROVAL | 等待人工确认 | 收到 approval 请求 | RUNNING、CANCELLED、TIMEOUT |
| COMPLETED | 执行成功，待归档或审核 | 收到最终结果 | 终态 |
| FAILED | 执行失败 | 运行错误、模型错误、工具拒绝 | 终态 |
| CANCELLED | 用户或系统取消 | 取消指令生效 | 终态 |
| TIMEOUT | 超时 | 超过 deadlineAt 或任务级超时 | 终态 |

必须区分两个状态：DSH 的 Agent 与 Session 执行状态，以及 INLOE 的业务任务状态。二者不能混为一谈，也不允许把 DSH 的会话状态直接写进业务任务表。映射关系见 4.6。

## 4.5 事件流

任务事件采用 SSE 推送，事件结构与业务任务事件表同构，便于直接落库：

```json
{
  "eventId": "evt_000123",
  "taskId": "task_0001",
  "seq": 123,
  "type": "TOOL_CALL_STARTED",
  "at": "2026-12-04T17:36:04.512+08:00",
  "payload": {
    "toolName": "parse_document",
    "toolLevel": "T1",
    "caller": "bid-analysis"
  }
}
```

事件类型首期固定为九种，新增类型必须走版本升级：TASK_STATE_CHANGED、AGENT_STEP_STARTED、AGENT_STEP_ENDED、TOOL_CALL_STARTED、TOOL_CALL_ENDED、APPROVAL_REQUIRED、APPROVAL_RESOLVED、RESULT_READY、ERROR_RAISED。

三个实现约束：seq 必须单调递增且连续，断链即视为丢事件并触发全量拉取；`Last-Event-ID` 必须支持续传，Java 侧断线重连不重跑任务；事件体不得包含模型原始思维链，只保留结构化步骤与工具调用。

## 4.6 DSH 运行事实到业务事件的映射

| DSH 侧事实 | 映射为 INLOE 事件 | 备注 |
| --- | --- | --- |
| Session 会话事件日志 | 不直接映射，仅保存 sessionId 引用 | 会话日志属于运行数据，不做业务档案 |
| Agent 步骤开始与结束 | AGENT_STEP_STARTED / ENDED | 记录步骤序号与耗时 |
| 工具调用流水线事件 | TOOL_CALL_STARTED / ENDED | 附工具级别 T1–T4 与调用身份 |
| 审批请求 | APPROVAL_REQUIRED，任务转 WAITING_APPROVAL | 必须由 Gateway 提供应答方 |
| 最终消息与结构化输出 | RESULT_READY | 经 outputSchema 校验后入库 |
| 运行错误与中断 | ERROR_RAISED，任务转 FAILED | 附错误码与可重试标记 |

## 4.7 审批回合是最容易漏掉的一环

官方 SDK 说明里有一条容易被忽略的约束：默认的 workspace-write/ask 策略需要客户端提供审批应答方，没有应答方时相关操作会因 unavailable 被拒绝。这意味着 Gateway 必须实现审批应答，否则涉及文件写入或高风险工具的任务会静默失败。

完整回合如下：

```text
DSH Worker             Gateway                     Spring Boot              审批人
    |                     |                             |                     |
    |-- approval 请求 --->|                             |                     |
    |                     |-- APPROVAL_REQUIRED ------->|                     |
    |                     |                             |-- 待办通知 -------->|
    |                     |                             |<-- 同意/拒绝 -------|
    |<-- 审批结论 --------|<-- approve API -------------|                     |
    |                     |                             |                     |
    |-- 继续执行 -------->|-- APPROVAL_RESOLVED ------->|                     |
```

三条硬性要求：审批结论必须携带审批人身份、时间戳与理由；同一 approvalId 重复提交必须幂等；审批超时由 INLOE 侧定时任务判定，不得依赖 DSH 内部超时。

## 4.8 错误码约定

| 错误码 | 场景 | HTTP 状态 | 是否可重试 |
| --- | --- | --- | --- |
| GW_TENANT_MISMATCH | 租户与调用方不符 | 403 | 否 |
| GW_PROJECT_FORBIDDEN | 无项目访问权限 | 403 | 否 |
| GW_TOOL_NOT_ALLOWED | 请求了白名单外工具 | 400 | 否 |
| GW_WORKER_UNAVAILABLE | 无可用 Worker | 503 | 是 |
| GW_INIT_TIMEOUT | DSH 初始化超时 | 504 | 是 |
| GW_APPROVAL_NO_RESPONDER | 无审批应答方 | 500 | 否，需修配置 |
| GW_UPSTREAM_ERROR | DSH 运行错误 | 502 | 视错误码 |
| GW_TASK_TIMEOUT | 任务超时 | 504 | 由业务决定 |

## 4.9 超时、重试与取消

- 创建任务超时 10 秒；查询 5 秒；SSE 长连接心跳 15 秒一次。
- 重试只对可重试错误开放，且最多一次；重试必须复用原 clientRequestId，避免重复落库。
- 取消采用两级：先发取消指令等待 5 秒优雅退出，超时再终止 Worker 进程并重建。
- 任务级超时统一为 30 分钟，长任务（如全量标书审查）单独配置到 90 分钟并显式声明。

# 5 数字员工设计规范

## 5.1 一个数字员工等于四件套

不要把每个数字员工开发成一个独立应用。正确形态是：

```text
数字员工 = 一个专业 Agent 定义
         + 一组专属工具（工具白名单）
         + 一套业务知识（知识域与权限）
         + 一组执行规则（策略、护栏、审批点）
```

新增一个员工的工作量应当落在配置与工具复用上，而不是新建服务、新建库、新建部署单元。

## 5.2 首期六类数字员工

| 数字员工 | 主要职责 | 主要工具 | 输出与审批点 |
| --- | --- | --- | --- |
| 招标解读员工 | 提取招标条件、评分标准、废标红线 | 文档解析、条款提取、知识检索 | 条款清单，歧义项必须人工确认 |
| 资信编制员工 | 企业资质、人员、业绩匹配 | 资信检索、证书核验、有效期校验 | 匹配结论与缺项清单，定稿需审批 |
| 技术方案员工 | 技术标目录、章节方案生成 | 知识检索、方案生成、暗标检查 | 章节草稿，定稿属高风险操作 |
| 报价分析员工 | 清单标准化、成本与报价分析 | Excel 解析、计算工具、询价检索 | 清单与差异，封标需双人复核 |
| 合规审查员工 | 响应性检查、遗漏识别 | 规则校验、差异比较 | 审查报告，废标风险必须人工判定 |
| 风险核查员工 | 异常线索分析、证据整理 | 相似性分析、关联分析 | 证据链，不得输出违法认定 |

## 5.3 Agent 定义字段

这是 INLOE 的业务定义模型，存放在 `bid_agent_definition` 表。具体映射到 DSH 的 Agent、Profile 与插件配置时，按所选版本的公开接口实现，不允许直接改 DSH 源码。

| 字段 | 类型 | 说明 | 必填 |
| --- | --- | --- | --- |
| agentId | string | 业务内唯一标识，如 bid-analysis | 是 |
| agentName | string | 展示名 | 是 |
| modelProfile | string | 模型与参数档位，指向模型配置项 | 是 |
| systemPrompt | text | 角色指令，版本化管理 | 是 |
| toolAllowlist | array | 允许调用的工具名清单 | 是 |
| knowledgeScope | object | 知识域与密级上限 | 是 |
| executionPolicy | object | 超时、重试、并发、沙箱级别 | 是 |
| outputSchema | object | 结构化输出契约，落库前校验 | 是 |
| humanApprovalPolicy | object | 哪些工具或步骤必须人工确认 | 是 |

九项均为必填。缺任何一项的 Agent 定义不允许上线，这是防止「权限写在提示词里」的第一道闸。

## 5.4 关键设计：不让 Agent 自己决定权限

以资信编制员工读取企业资质库为例，正确链路是六步，任何一步跳过都会让提示词成为权限来源：

- INLOE 判断用户是否有权访问该项目。
- INLOE 生成受限的任务上下文，只包含获准知识域。
- DSH 运行指定 Agent，加载对应工具白名单。
- Agent 只能调用本任务允许的工具，白名单外调用直接拒绝。
- 工具再次验证用户、租户与项目权限，不信任上游传递的参数。
- 结果返回 INLOE，经 outputSchema 校验后进入业务审核。

这样即使提示词被错误引导，也不会因为提示词而获得额外数据访问权。

## 5.5 工具分级与审批分层

V1.0 的 T1–T4 分级在 V2.0 继续使用，但需要与 DSH 自身的沙箱与审批机制对齐层次，避免重复审批或互相架空。

| 级别 | 含义 | 示例工具 | DSH 侧机制 | INLOE 侧机制 |
| --- | --- | --- | --- | --- |
| T1 | 只读 | 文档解析、知识检索 | 沙箱只读 | 记录审计 |
| T2 | 分析 | 相似度计算、规则校验 | 允许执行 | 记录审计 |
| T3 | 业务写入 | 保存审查结论、生成版本 | 需审批应答 | 进入业务审批流 |
| T4 | 高风险 | 定稿、封标、对外提交、归档 | 需审批且不可由 Agent 自主 | 双人复核 + 留痕 |

一句话：DSH 的审批是工具级的运行时闸门，INLOE 的审批是业务级的责任认定，两者分层存在，不能合并成一层。

## 5.6 输出契约

所有数字员工的结果必须同时满足四项，缺一不可：结论带有五档可信级别之一；每条结论附带原文来源（文件名、版本、页码或条款号）；AI 推断、原始证据与人工确认三者分字段存储；证据不足时输出「待补充」或「无法核验」，不得自行补全。

# 6 INLOE 专属插件开发规范

## 6.1 独立代码仓库

插件单独建仓或在主仓中独立目录管理，不修改 DSH 源码：

```text
inloe-platform/
├── inloe-web/                 Vue 3 前端
├── inloe-api/                 Java Spring Boot
│   ├── project/  task/  tenant/  workflow/  knowledge/  audit/
├── inloe-dsh-gateway/         DSH 适配网关
├── inloe-dsh-plugins/         INLOE 专属插件
│   ├── bid-core/              招投标核心领域模型与工具契约
│   ├── document/              文档解析、页码与表格定位
│   ├── qualification/         资质、人员、业绩检索与核验
│   ├── knowledge/             知识检索与引用装配
│   ├── risk/                  风险规则与相似度分析
│   └── audit/                 运行事件与审计回传
├── inloe-deploy/              docker / nginx / config
└── docs/                      architecture / api / development
```

## 6.2 插件清单

| 插件 | 职责 | 挂载方式 | 对外工具 |
| --- | --- | --- | --- |
| bid-core | 领域模型、术语表、输出 schema、公共错误码 | 注册服务与 schema | 无（被其他插件依赖） |
| document | 文档解析、结构切分、页码与条款定位 | 注册工具 | parse_document、extract_clause、locate_page |
| qualification | 资质与人员业绩检索、有效期校验 | 注册工具 | search_credential、verify_credential |
| knowledge | 权限过滤后的混合检索与引用装配 | 注册工具与检索服务 | search_knowledge、assemble_citation |
| risk | 相似度、规则命中、证据组织 | 注册工具 | compare_text_similarity、run_risk_rules |
| audit | 工具调用与运行事件回传 | 监听事件并上报 | 无模型可见工具 |

## 6.3 插件开发七条原则

- 插件之间低耦合，共享能力通过 bid-core 的 schema 与类型表达，不互相直接调用内部函数。
- 每个工具必须声明输入与输出结构，schema 会进入提示词组装，含糊的 schema 会直接降低模型表现。
- 所有业务工具必须做权限校验，且以调用身份为准，不以参数为准。
- 重要操作必须可审计，工具调用的入参、出参、耗时、调用者全部落 `bid_tool_call`。
- 文档处理必须保留来源、版本与页码，禁止只返回纯文本。
- 结果必须区分 AI 推断、原始证据与人工确认三类字段。
- 插件升级不得破坏已有项目任务，破坏性变更必须以新工具名并存的方式过渡。

## 6.4 工具定义示例

工具注册与 schema 声明示意，实际 API 以所选 DSH 版本为准：

```typescript
import type { Context } from '@deepseek-ai/cordis'
import { z } from 'zod'

export const inject = ['tools', 'inloeAuth']

export function apply(ctx: Context) {
  ctx.tools.register({
    name: 'parse_document',
    description: '解析项目内文档，返回带页码与条款定位的结构化结果',
    level: 'T1',
    input: z.object({ fileId: z.string(), projectId: z.string() }),
    output: z.object({
      documentId: z.string(),
      version: z.string(),
      blocks: z.array(z.object({
        page: z.number(),
        clause: z.string(),
        text: z.string()
      }))
    }),
    async execute({ fileId, projectId }, callCtx) {
      await callCtx.auth.assertProjectAccess(projectId)
      return ctx.inloeDocument.parse(fileId, projectId)
    }
  })
}
```

## 6.5 命名与版本

- 工具名统一采用 inloe 前缀加「域_动作」两段式，域取 document、qualification、knowledge、risk 之一，例如 inloe_document_parse、inloe_risk_compare。
- 工具 schema 变更遵循只增不改：新增字段可加，删除或改语义必须换新名并保留旧工具一个版本周期。
- 插件版本、DSH 版本、配置版本三者绑定发布，任一变化都要走第 9 章的环境锁定流程。

## 6.6 禁止项

| 禁止行为 | 后果 | 替代做法 |
| --- | --- | --- |
| 修改 DSH 内部源码 | 升级即冲突，无法跟进官方修复 | 挂载插件与 profile patch |
| 向标准输出打印日志 | 破坏 JSON-RPC 帧，进程被判失联 | 日志一律写标准错误或文件 |
| 插件内直连业务库 | 绕过权限与审计 | 通过工具接口访问 |
| 在提示词里写权限判断 | 提示词注入即可越权 | 六步链路 + 工具侧二次校验 |
| 把模型解释当作证据 | 审计不可复现 | 证据分 A/B/C 等级并标注来源 |

# 7 数据库设计

## 7.1 三条分离原则

MySQL 8.0 作为业务主数据库。DSH 自己的 Session 持久化与 INLOE 业务数据分开管理，两类数据不共表、不共库、不互相做外键。

| 数据组 | 内容 | 存储位置 | 保留策略 |
| --- | --- | --- | --- |
| 业务数据 | 项目、企业、文件、招标要求、报价、审核记录 | MySQL，业务库 | 按项目周期长期保留 |
| 运行数据 | Agent Session、执行步骤、工具调用、模型请求、运行事件 | DSH Home 与 MySQL 运行表，仅存引用 | 90 天热数据，之后归档 |
| 知识数据 | 文档切片、向量索引、知识引用、规则库、历史案例 | 向量库与全文检索 + MySQL 元数据 | 随版本与有效期管理 |

不要把所有 Agent 对话直接塞进一张业务任务表，也不要用 DSH 的 Session 记录替代企业业务档案。会话日志的格式属于运行时内部格式，随版本演进，业务档案必须自有结构。

## 7.2 首期表清单

| 表名 | 用途 | 关键字段 | 所属组 |
| --- | --- | --- | --- |
| sys_tenant | 企业租户 | tenant_id、name、status、quota | 业务 |
| sys_user | 用户 | user_id、tenant_id、name、dept、status | 业务 |
| sys_role | 角色权限 | role_id、tenant_id、code、permissions | 业务 |
| bid_project | 招投标项目 | project_id、tenant_id、name、bidder_role、deadline、stage | 业务 |
| bid_document | 项目文件 | document_id、project_id、version、type、page_count、hash、status | 业务 |
| bid_requirement | 招标要求 | requirement_id、document_id、clause_no、page、category、text、confidence | 业务 |
| bid_task | 数字员工任务 | task_id、project_id、agent_id、state、client_request_id、deadline | 业务 |
| bid_task_event | 任务事件 | event_id、task_id、seq、type、payload、at | 业务 |
| bid_agent_definition | 数字员工定义 | agent_id、model_profile、tool_allowlist、knowledge_scope、policy_version | 业务 |
| bid_agent_execution | Agent 执行记录 | execution_id、task_id、session_ref、steps、duration_ms、token_usage | 运行 |
| bid_tool_call | 工具调用记录 | call_id、execution_id、tool_name、tool_level、args_digest、result、duration_ms | 运行 |
| bid_knowledge | 知识资产 | knowledge_id、domain、version、valid_until、secrecy、status | 知识 |
| bid_evidence | 证据及来源 | evidence_id、task_id、level、source_type、document_id、page、hash | 业务 |
| bid_review | 人工审核 | review_id、task_id、reviewer_id、decision、reason、at | 业务 |
| sys_audit_log | 审计日志 | audit_id、tenant_id、actor、action、object、detail、at | 业务 |

## 7.3 关键表字段设计

bid_task 是整条链路的核心，字段设计直接决定状态机能否落地：

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| task_id | char(26) | 雪花或 ULID，主键 |
| tenant_id | char(26) | 全表必带，用于隔离与索引前缀 |
| project_id | char(26) | 所属项目 |
| agent_id | varchar(64) | 数字员工标识 |
| task_type | varchar(48) | 业务任务类型 |
| client_request_id | varchar(64) | 幂等键，唯一索引 |
| state | varchar(24) | 九态之一，见第 4 章 |
| state_changed_at | datetime(3) | 状态最后变更时间 |
| session_ref | varchar(64) | DSH 会话引用，不存内容 |
| input_digest | char(64) | 输入参数摘要，用于复现 |
| approval_required | tinyint | 是否有人工闸门 |
| deadline_at | datetime(3) | 任务级超时基准 |
| error_code | varchar(48) | 失败时的错误码 |
| result_ref | varchar(128) | 结果对象存储键 |

bid_evidence 是审计能否成立的关键，四个字段不允许为空：level（A 算法可复现、B 元数据比对、C 模型解释）、source_type（原文、元数据、计算结果）、document_id 与 page（定位）、hash（内容指纹）。

bid_review 记录的是人的判断，与 AI 结论物理分离：decision 取值 approve、reject、revise，reason 必须是结构化原因码加文字说明，禁止只存「同意」两字。

## 7.4 索引与约束

- 所有业务表带 tenant_id，联合索引以 tenant_id 打头，避免跨租户扫描。
- bid_task 上建 (tenant_id, project_id, state, state_changed_at) 联合索引，支撑工作台与看板查询。
- bid_task_event 按 (task_id, seq) 唯一索引，seq 连续性由应用层校验。
- bid_requirement 上建 (document_id, clause_no) 唯一索引，防止条款重复入库。
- bid_evidence 上建 (task_id, level) 索引，支撑按任务查证据链。
- 全表禁止物理删除，统一 status 与 deleted_at 软删除，审计要求保留历史。

## 7.5 与 DSH 会话存储的边界

DSH 的会话是仅追加的事件日志，格式随版本演进并带迁移机制。INLOE 只保存 session_ref 与对外的结构化投影，不解析、不依赖其内部格式。需要复盘的场景通过两个途径：运行表里的事件投影做业务复盘，必要时按 session_ref 向 DSH 取原始日志做技术复盘。

这条边界的实际意义是：DSH 升级不会破坏业务档案，业务归档也不会因为 DSH 的存储格式变化而失效。

# 8 安全与企业级治理

## 8.1 八个领域必须落地

这是 INLOE 与普通 AI Agent 演示产品拉开差距的地方。

| 领域 | 威胁 | 必须实现的机制 | 落点 |
| --- | --- | --- | --- |
| 租户隔离 | 跨企业数据泄露 | 逻辑隔离加独立 DSH Home，租户字段全链路透传 | 库表、Gateway、Worker |
| 项目隔离 | 越项目读取 | 项目级授权，工具侧二次校验 | 中台权限服务 |
| 文件安全 | 恶意文件、越权下载 | 上传校验、病毒扫描、签名下载链接 | 文件服务 |
| 工具安全 | 越权调用、参数注入 | 白名单、参数校验、调用身份绑定 | Gateway 与工具网关 |
| 模型安全 | 敏感数据外泄、提示词注入 | 上下文脱敏、模型调用审计、注入检测 | 上下文管理器 |
| 执行安全 | 资源耗尽、逃逸 | 沙箱、超时、资源限制、并发上限 | DSH 沙箱与 Worker 编排 |
| 操作安全 | 误操作、绕过审批 | 人工审批、双人复核、二次确认 | 审批流 |
| 证据安全 | 事后无法复现 | 来源、页码、版本、哈希留存 | bid_evidence 与审计 |

## 8.2 围串标类输出的四条红线

不能让 AI 输出一个风险分数就直接认定某企业违法违规。风险核查员工的结果必须同时具备：原始证据与定位、主体与时间上下文、命中的规则依据、人工复核记录。缺任何一项，输出只能是线索，不能作为处理依据。

页面与报告上的措辞也必须受约束：使用「异常线索」「相似度」「待核事项」，禁止使用「认定串标」「违规」等结论性表述。这条约束同时写入输出 schema 与前端文案规范，不靠人工自觉。

## 8.3 数据分级与控制

| 级别 | 示例 | 控制要求 |
| --- | --- | --- |
| 公开 | 公示信息、公开法规 | 正常检索 |
| 内部 | 企业资质、组织信息 | 按岗位授权，记录访问日志 |
| 敏感 | 报价成本、评审结论、专家信息 | 按商务权限隔离，禁止导出未脱敏数据 |
| 严格隔离 | 投标保证金、身份映射、法务材料 | 单独存储，双人授权，访问全量审计 |

## 8.4 审计字段基线

每条需要追溯的记录至少带七项：谁（actor 与身份类型）、何时（精确到毫秒）、对什么（对象类型与 ID）、做了什么（动作码）、依据什么（规则或模型版本）、结果如何（成功或拒绝）、为什么（审批意见或系统判定）。

这七项是后端埋点的验收标准，不是文档口号。评审时以「随便抽一条记录能否回答这七个问题」作为判定方法。

## 8.5 合规要点

- 个人信息处理需明示用途与范围，人员资质库中身份证号等字段脱敏存储。
- 等保要求下的日志留存不少于六个月，审计日志与业务库分离存储。
- 外部数据源（工商、信用）必须有接口授权与用途登记，调用留痕，禁止超范围缓存。

# 9 部署架构

## 9.1 首期拓扑

首期用 Docker Compose，业务规模扩大后再评估 Kubernetes。

```text
                 Nginx / HTTPS
          统一入口 · 反向代理 · TLS
                       |
        +--------------+--------------+
        |                             |
   Vue Web 容器                 Spring Boot 容器
                                      |
        +--------------+--------------+
                       |
        ====== DSH 独立运行环境 ======
        DSH Gateway 容器
          |                 |
     DSH Worker 01     DSH Worker 02
     DSH_HOME=/w1      DSH_HOME=/w2
     INLOE Plugins     INLOE Plugins
        ==============================
                       |
        ====== 数据与基础服务 ======
        MySQL · Redis · 对象存储
        向量检索 · 全文检索 · 日志监控
```

Worker 数量按资源与并发需求配置，不能假设每个 Agent 都需要独立容器。首期两个 Worker 即可支撑十人以内的并发使用。

## 9.2 容器与资源

| 服务 | 镜像要点 | 端口 | 建议资源 | 副本 |
| --- | --- | --- | --- | --- |
| nginx | 静态资源与反代 | 443 | 0.5C 256M | 1 |
| inloe-web | Node 构建后静态托管 | 80 | 0.5C 256M | 1 |
| inloe-api | JDK 17 运行 | 8080 | 2C 2G | 1 至 2 |
| inloe-dsh-gateway | Node 20 | 8090 | 1C 1G | 1 |
| inloe-dsh-worker | Node 20 + DSH + 插件 | 无对外 | 2C 3G | 2 |
| mysql | MySQL 8.0 | 3306 | 2C 4G | 1 |
| redis | Redis 7 | 6379 | 1C 1G | 1 |
| 对象存储 | MinIO 或云对象存储 | 9000 | 2C 2G | 1 |
| 检索 | 向量库与全文检索 | 内部 | 2C 4G | 1 |

## 9.3 三套环境与版本锁定

开发、测试、生产三套环境隔离，DSH 版本、插件版本与配置版本全部锁定并写进部署清单：

| 版本项 | 锁定方式 | 变更流程 |
| --- | --- | --- |
| DSH 版本 | package.json 精确版本，不用范围符 | 变更需回归 POC 用例全集 |
| INLOE 插件版本 | 独立版本号，与 DSH 版本组合登记 | 灰度一个 Worker 后全量 |
| 配置版本 | cordis patch 文件纳入版本库 | 与代码同仓同评审 |
| 模型与参数 | modelProfile 版本化，记录到执行记录 | 变更需对比评估集结果 |

## 9.4 容量估算方法

按「并发任务数 × 单任务资源」估算，不要拍总量。单任务经验值：单次 Agent 任务平均 4 至 6 分钟、峰值 token 约 2 万、内存占用约 600M。据此，十人并发场景需要 2 至 3 个 Worker；五十人并发场景需要 8 至 10 个 Worker，并要为 MySQL 增加读副本。

## 9.5 可观测性

| 维度 | 采集内容 | 关键指标 |
| --- | --- | --- |
| 日志 | 网关、Java、Worker 结构化日志 | 错误率、工具拒绝次数 |
| 指标 | 任务量、成功率、耗时分布、token 与成本 | P95 耗时、人工接管率、单任务成本 |
| 追踪 | 全链路 traceId 贯穿页面、API、Gateway、Worker | 断链率 |
| 审计 | 业务动作与人工操作 | 审批及时率 |

## 9.6 备份与恢复

MySQL 每日全量加增量日志，保留 30 天；对象存储开启版本化；DSH Home 内的会话数据按周快照。恢复演练每季度一次，目标 RPO 1 小时、RTO 4 小时。

# 10 研发实施计划

## 10.1 排期假设

假设 2 至 3 名研发，能够复用现有 MySQL、Redis、对象存储与容器环境，DSH 采用官方发行版本。若人力少于 2 人，第 5、6 周内容需顺延，但前四周的闭环不变。

## 10.2 六周排期

| 阶段 | 研发任务 | 交付结果 | 前置依赖 |
| --- | --- | --- | --- |
| 第 1 周 | DSH 部署、源码研究、SDK 验证 | DSH 运行环境与验证记录 | 无 |
| 第 2 周 | Gateway、Java 接口、任务管理 | 双运行时打通，任务能创建与查询 | 第 1 周环境 |
| 第 3 周 | 文件解析、知识检索、招标解读 | 第一个可用的业务数字员工 | 第 2 周接口 |
| 第 4 周 | 资信匹配、证据引用、人工审核 | 首个端到端业务闭环 | 第 3 周能力 |
| 第 5 周 | 技术标生成、合规检查 | 标书编制能力 | 第 4 周闭环 |
| 第 6 周 | 安全测试、性能优化、部署 | MVP 试用版 | 前五周成果 |

## 10.3 三个里程碑

| 里程碑 | 时点 | 判定标准 |
| --- | --- | --- |
| M1 双运行时打通 | 第 2 周末 | Java 创建任务、DSH 执行、事件回流三段全部可验证 |
| M2 首个业务闭环 | 第 4 周末 | 招标解读到资信结论到人工确认全链路可演示 |
| M3 MVP 试用 | 第 6 周末 | 三套环境部署完成，安全与性能测试通过 |

## 10.4 阶段验收标准

第一阶段以九条为验收口径，全部可测，不设「基本可用」这类模糊判定：

- Java 可以成功创建 DSH 任务，返回 taskId 与初始状态。
- DSH 可以执行指定 Agent，且只加载白名单内工具。
- 能调用 INLOE 自定义工具，返回符合 outputSchema 的结构化结果。
- 可以读取指定项目知识，越权知识检索返回拒绝而非空结果。
- 执行过程可以实时反馈，事件 seq 连续且可断线续传。
- Agent 执行结果能够保存，并通过 outputSchema 校验。
- 任务中断后可以识别与恢复，重启 Worker 不丢状态。
- 不同企业之间无法越权读取数据，跨租户请求返回 403。
- 关键业务结果能够人工审核，审批记录含身份、时间、理由。

## 10.5 风险与应对

| 风险 | 影响 | 应对 | 责任 |
| --- | --- | --- | --- |
| DSH 版本演进快，接口细节变动 | 插件与 Gateway 需返工 | 锁定版本，插件契约与 DSH 内部解耦，只依赖公开扩展点 | 架构负责人 |
| 模型输出不稳定 | 业务结论不可用 | 规则优先、结构化输出加校验、五档结论与人工确认兜底 | 业务负责人 |
| 文档解析质量不足 | 条款定位不准 | 解析与定位分离，页码由解析服务保证，模型只做解释 | 后端 |
| 报价清单格式多样 | 标准化耗时长 | 首期只支持三类主流格式，其余转人工 | 业务加后端 |
| 并发与成本失控 | 试用期费用超预期 | 任务级 token 上限、并发上限、成本看板 | 运维 |
| 排期偏紧 | M3 延期 | 第 5 周能力可裁剪，第 4 周闭环不可裁剪 | 项目负责人 |

## 10.6 范围外与后续

首期不做：评标专家库外部对接、移动端、历史标书全量迁移、多语言、报价智能组价算法。这些在第 6 周之后按业务优先级排入下一版本。

# 11 对这套方案的最终判断

## 11.1 三层分工

INLOE 不需要成为另一个 DSH，也不需要自己重写 Agent 框架。建议形成如下分工：

```text
INLOE：产品与业务能力
  企业工作台 · 业务流程 · 知识资产 · 专业数字员工
────────────────────────────────────────
DSH + Cordis：AI 运行能力
  Agent Runtime · 插件 · 模型 · 工具 · Session · 运行事件
────────────────────────────────────────
企业数据与基础设施：数据与治理能力
  企业数据 · 知识检索 · 权限 · 安全 · 审计 · 存储
```

## 11.2 INLOE 应当自己做与不应当做的事

| 应当自己做 | 不应当自己做 |
| --- | --- |
| 业务状态机与审批流 | Agent Loop 与消息编排 |
| 权限模型与数据范围判定 | 模型适配与流式处理 |
| 知识分区、版本与有效期 | 通用会话日志格式 |
| 证据链、审计与可追溯 | 沙箱与进程隔离原语 |
| 专业规则库与输出 schema | 通用工具注册表 |
| 数字员工的业务定义 | 提示词之外的能力调度 |

判断标准很简单：凡是「换个业务领域也成立」的能力，交给 DSH；凡是「只有招投标才成立」的能力，留在 INLOE。

## 11.3 这套方案的真实代价

需要正视三点：多一个 Gateway 服务，部署与排障成本上升；DSH 处于活跃演进期，版本升级需要回归纪律；插件契约必须长期维护，否则升级时会出现大量破坏性变更。这三点无法通过设计消除，只能通过版本锁定与回归用例控制。

# 12 POC 与下一步

## 12.1 不要先做六个数字员工

先做一条端到端链路。POC 的唯一目标是证明技术底座成立，不是证明功能丰富。

## 12.2 POC 工程结构

```text
INLOE-DSH-POC/
├── dsh-runtime          官方 DSH（锁定版本）
├── inloe-gateway        DSH SDK / JSON-RPC 适配
├── inloe-api            Spring Boot 17
└── inloe-demo-plugin
    ├── 项目查询工具
    ├── 招标文件解析工具
    └── 任务结果回传
```

## 12.3 唯一验收链路

用户在 INLOE 页面上传一份招标文件，Java 创建任务，Gateway 调度 DSH，数字员工调用文件解析工具，最终返回结构化招标分析结果。

```text
浏览器         Java API        Gateway          Worker(DSH)        插件工具
  |               |               |                 |                 |
  |-- 上传文件 -->|               |                 |                 |
  |               |-- 创建任务 -->|                 |                 |
  |               |               |-- 初始化 ------>|                 |
  |               |               |                 |-- 加载 Agent 与工具
  |               |               |<-- 步骤事件 ----|                 |
  |               |<-- 事件流 ----|                 |-- 调用工具 ---->|
  |               |               |                 |<-- 结构化结果 --|
  |               |<-- 结果回传 ---|<-- 最终结果 ----|                 |
  |<-- 展示结果 --|               |                 |                 |
```

这条链路跑通，INLOE 的技术底座就真正成立；跑不通，后面六周的功能排期都没有意义。

## 12.4 POC 必须验证的六项

| 验证项 | 判定方式 | 失败时的处置 |
| --- | --- | --- |
| JSON-RPC 通信 | 握手成功，请求响应与帧序正确 | 检查传输配置与帧解析，必要时改用 SDK 封装 |
| 插件加载 | demo 插件工具出现在模型可用工具列表 | 检查 profile patch 与依赖声明 |
| Session 持久化 | 进程重启后会话与结果可查 | 检查 DSH Home 挂载与权限 |
| Worker 进程管理 | 并发两任务互不干扰，崩溃后可重建 | 调整进程粒度与健康检查 |
| 审批应答 | 触发审批时任务转入等待并可按结论继续 | Gateway 实现审批应答方，见 4.7 |
| 流式事件 | 步骤事件实时到达，断线可续传 | 检查 SSE 实现与 seq 连续性 |

## 12.5 POC 退出条件

时间盒 5 个工作日。达成 12.4 六项全部通过，进入正式工程；若「审批应答」与「插件加载」两项任一无法在时间盒内解决，则回到方案 A 做更小粒度的验证，并在第二轮再决定是否保留 Gateway。这个退出条件必须在开工前确认，避免 POC 变成无限期探索。

## 12.6 下一步动作清单

- 确认 DSH 发行版本并锁定到部署清单。
- 拉取官方仓库，跑通两种 profile：web 用于人工观察，sdk 用于集成。
- 按 4.2 实现 Gateway 的六个接口的最小版本。
- 建 POC 四张表：bid_task、bid_task_event、bid_tool_call、bid_agent_execution。
- 完成 demo 插件的两个工具与一次结果回传。
- 记录 POC 全部验证结论，回填本文档附录 B 的「待版本核对」项。

# 附录 A V1.0 到 V2.0 的变化点

| 维度 | V1.0 | V2.0 | 变化性质 |
| --- | --- | --- | --- |
| 架构分层 | 六层，含自建 Harness 治理层 | 五层，Harness 复用 DSH，治理决策留在 INLOE | 收敛 |
| Agent 运行 | 抽象描述，未定实现 | 复用 DSH 与 Cordis，明确插件扩展路径 | 定型 |
| 集成方式 | 未定义 | 自建 DSH Gateway，六个内部接口 | 新增 |
| 状态管理 | 提到任务状态但未封闭 | 九态状态机与事件映射表 | 新增 |
| 数字员工 | 七个角色，按能力描述 | 六类数字员工，四件套定义 + 九字段配置 | 收敛与细化 |
| 数据设计 | 九个业务实体 | 十五张表，三组数据分离，关键字段到字段级 | 落到可建表 |
| 工具分级 | T1–T4 | 保留，并与 DSH 审批分层对齐 | 细化 |
| 安全 | 原则与风险 | 八域矩阵、数据分级、围串标四条红线 | 落地 |
| 部署 | 逻辑分区，形态待定 | 容器清单、资源、三环境、版本锁定 | 落地 |
| 实施 | 四阶段路线 | 六周排期、三里程碑、九条验收 | 可执行 |

# 附录 B 关键事实核对表

本文档涉及的外部技术事实，均按以下口径处理。核对来源为 DSH 官方文档与官方仓库说明。

| 事实 | 结论 | 对设计的影响 |
| --- | --- | --- |
| DSH 基于 Cordis，模型适配器、工具注册表、会话日志、Agent Loop 均为插件 | 已核对 | 第 6 章确定「挂载插件」而非改源码 |
| 随发行版提供 web、headless、sdk、sdk-minimal、acp 五种 profile | 已核对 | 第 3 章选 sdk 作为集成形态 |
| sdk profile 为 stdio 应用，标准输出专用于换行分隔 JSON-RPC 帧 | 已核对 | 第 4 章方案 B 的直接依据 |
| SDK 形态不启动 Web 服务器 | 已核对 | 浏览器不可直连，需 Gateway 与 Java 中转 |
| 默认策略需客户端提供审批应答方，否则相关操作被拒 | 已核对 | 4.7 审批回合成为必做项 |
| sdk profile 禁用模块热替换，配置变更在下一进程生效 | 已核对 | 3.5 恢复手段为换进程，9.3 版本锁定 |
| 建议不同嵌入方使用独立 DSH Home | 已核对 | 3.4 一进程一 Home，租户隔离落点 |
| Session 为仅追加事件日志，格式随版本迁移 | 已核对 | 7.5 只存引用，不用会话替代业务档案 |
| DSH 存在面向自有客户端的 HTTP 服务器与 API 网关层 | 已核对 | 仍需自建 Gateway：那套 API 服务于其自有客户端，不承载租户、审批与审计语义 |
| 插件内工具注册与 schema 校验的具体 API 签名 | 待版本核对 | 第 6.4 示例仅示意，实现前以版本接口为准 |
| Session 事件字段名与事件类型的完整清单 | 待版本核对 | 4.6 映射表按语义对齐，字段名待版本确认 |
| 初始化等待时间、并发上限等运行参数默认值 | 待版本核对 | 3.4 与 4.9 的数值为建议值 |

说明：表中标注「待版本核对」的三项不会阻塞架构结论，但会阻塞具体编码。POC 阶段必须完成回填，否则第 1 周无法收尾。

# 附录 C 术语表

| 术语 | 含义 |
| --- | --- |
| DSH | DeepSeek Harness，本方案复用的 Agent 运行时 |
| Cordis | DSH 底层的插件框架，提供上下文、类型化事件与可逆副作用 |
| Profile | DSH 的具名组装，如 web、sdk，决定启动时叠加哪些组合包 |
| 组合包 Bundle | Cordis 配置项与挂载代码的分发格式 |
| Session | DSH 的仅追加会话事件日志 |
| Agent Loop | 驱动模型请求与工具调用的循环，属 DSH 内部插件 |
| Gateway | INLOE 自建的 DSH 集成适配服务，不是 DSH 官方模块 |
| T1–T4 | 工具分级：只读、分析、业务写入、高风险 |
| 五档可信结论 | 结论可信程度的分级，命名待与现有审核能力对齐 |
| D01–D08 | 围串标八维核查维度 |

# 附录 D 参考资料

- DeepSeek Harness 官方开源仓库：https://github.com/deepseek-ai/deepseek-harness
- DSH 中文架构文档：https://deepseek-harness.github.io/deepseek-harness/reference/
- DSH SDK stdio 应用组合包说明：https://github.com/deepseek-ai/deepseek-harness/blob/master/packages/bundle/sdk-app/README.zh.md
- DSH API Gateway 说明：https://deepseek-harness.github.io/deepseek-harness/reference/api-gateway
- DSH 插件扩展手册：https://deepseek-harness.github.io/deepseek-harness/reference/cookbook/extension-cookbook
- 《INLOE AI 招投标数字员工平台系统技术架构设计说明书 V1.0》（前置文档）

