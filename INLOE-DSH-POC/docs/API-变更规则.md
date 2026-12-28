# API 变更规则（v1）

适用范围：`docs/openapi.json` 描述的契约，包括网关内部 API（`/internal/**`）与 Java 业务 API（`/api/**`），以及其中的状态、事件、错误码与结果 schema。基线为 **v1.0.0（2026-12-05 冻结）**。

本规则约束"改什么"和"怎么改"；合并前必须通过契约回归，否则不得合入。

## 1. 版本号语义

`info.version` 是契约版本，格式 `主.次.修订`：

| 变更级别 | 版本位 | 含义 | 示例 |
| --- | --- | --- | --- |
| 破坏性 | 主 | 现有调用方不改代码就会出错；必须提供并存期与迁移路径 | 1.x → 2.0 |
| 兼容新增 | 次 | 只做增量，旧调用方无需改动 | 1.0 → 1.1 |
| 文档修订 | 修订 | 只改描述、示例、备注，行为与结构不变 | 1.0.0 → 1.0.1 |

版本变更必须同时更新 `docs/openapi.json` 的 `info.version` 和发布说明。`openapi:check` 校验版本必须为 `1.x.y`，主版本升级需同步修改该断言。

## 2. 向后兼容范围

### 2.1 允许（走次版本）

- 新增接口路径或方法。
- 新增**可选**请求字段、查询参数或请求头。
- 新增响应字段（调用方必须忽略未知字段）。
- 新增错误码（调用方必须把未知错误码当通用失败处理）。
- 新增共享响应/组件 schema，且不影响既有字段。
- 放宽校验（如上限调大），前提是不改变既有合法请求的语义。

### 2.2 禁止（破坏性，走主版本并存）

- 删除或重命名字段、参数、接口、响应。
- 修改字段类型、必填性（可选改必填）、默认值语义。
- 修改状态码语义、错误体结构 `{error:{code,message}}`。
- 修改鉴权方式、Cookie/CSRF 约定、租户/项目校验语义。
- 修改九态状态机、事件类型与 SSE 帧格式（事件 `seq`/`Last-Event-ID` 语义）。
- 在封闭枚举中新增取值：`TaskState`、`EventType`、审批状态、角色等。
- 修改幂等键语义（`clientRequestId`、`approvalId`）。

### 2.3 封闭枚举

设计约定状态集合与事件类型必须封闭（首期九态、九事件）。新增状态或事件属于破坏性变更：需要主版本升级，并在新旧版本并存的过渡期内由服务端同时投影两种语义，不能只改一处。

## 3. 错误码规则

- 格式：`^[A-Z][A-Z0-9_]+$`；网关侧统一 `GW_` 前缀，Java 业务侧使用业务前缀（如 `TASK_NOT_FOUND`、`FILE_*`、`OBJECT_*`）。
- 错误码一经发布即**永久稳定**：不得删除、不得改变含义、不得复用给新场景。
- `message` 是给人看的，可随时调整；调用方不得依赖其文案。
- 新增错误码必须：写入 `docs/openapi.json` 的 `info.description` 错误码清单、在对应 operation 的响应中可返回、并在测试中覆盖至少一条负向路径。
- HTTP 状态码与错误码需保持稳定对应，不得把同一错误码改挂到不同状态码。

## 4. 结果 schema 演进

任务结果是独立版本化的数据契约，当前为 `tender-analysis/v1`，通过结果中的 `schemaVersion` 字段声明。

- **兼容新增**：新增可选字段或可选子结构，`schemaVersion` 保持不变；网关归一化层为新字段补默认值，旧数据读取时不报错。
- **破坏性变更**：字段改名/删除/类型变化/枚举语义变化，必须升为 `tender-analysis/v2`，并与 v1 并存过渡；由 `normalizeTenderAnalysis` 负责把存量 v1 数据映射到 v2 读取路径，或在投影层按版本分支。
- **旧结构下线**：先标记 deprecated（OpenAPI 与代码注释），确认无读取方且存量数据完成迁移后，才可在主版本升级中删除。`AgentResult` 即按此规则保留，仅用于历史数据兼容。
- `promptVersion`（如 `bid-review/v2`）只标识提示词版本，与结果 schema 版本相互独立；提示词调整不构成 schema 变更，但影响结果质量时需要同步评测集与验证记录。

## 5. 废弃流程

1. 在 OpenAPI 中把目标接口/字段标记 `deprecated: true`，描述写明替代方案与计划移除版本。
2. 发布说明注明废弃项、替代项与时间表，通知调用方（Java、Node、前端）。
3. 并存期不少于 **2 个发布周期且不短于 30 天**，期间监控调用量；仍有调用不得移除。
4. 只有在并存期结束、调用量为零、数据迁移完成后，才允许在主版本升级中移除。

## 6. 变更流程（合并前检查单）

1. 先改契约：`docs/openapi.json` 增加/修改路径、schema、示例、错误码与 `info.version`。
2. 同步实现：网关 `gateway/src/server.mjs` 与 Java `api/` 的路由、DTO、错误码保持一致。
3. 跑契约回归（必须全绿）：

   ```bash
   cd gateway
   npm run openapi:check   # 契约漂移 + 源码路由双向扫描 + 反向用例
   npm test                # 全量测试
   ```

4. Java 侧有接口改动时，按第 3 节的响应核对方式对运行实例复核字段名、状态码与错误体，并记录到对应 ticket 的验证记录。
5. 发布说明补充契约变更条目；破坏性变更必须写明主版本、并存期与迁移步骤。
6. 评审：契约变更需 Java 与 Node 双方负责人确认；QA 确认反向用例有效（删除契约条目或枚举值必须让 `openapi:check` 失败）。

## 7. 合并门

`npm run openapi:check` 是契约合并门：仓库配置 CI 后必须作为必需检查；当前无 CI 时，由提交者在合并前人工执行并在 PR/评审记录中附结果。任何"先合代码、后补契约"的做法都不允许——源码路由双向扫描会让未入契约的路由直接失败。

## 8. 记录

| 日期 | 版本 | 变更 | 评审 |
| --- | --- | --- | --- |
| 2026-12-20 | 1.9.0 | 兼容新增：令牌认证（Java 统一认证源）`POST /api/auth/token/login`、`/api/auth/token/verify`、`/api/auth/token/logout` 与内部校验 `POST /internal/auth/verify`（`X-Internal-Token` 调用方凭证），新增 `internal-auth` 标签、安全方案 `internalCallerToken` 与错误码 `TOKEN_INVALID` / `NO_APP_PERMISSION` / `AUTH_UNAVAILABLE` | 待评审 |
| 2026-12-19 | 1.5.0 | 兼容新增：千帆知识库对接 `GET /api/knowledge-bases` 与 `POST /api/knowledge-bases/query`，错误码 `QIANFAN_KB_*` 6 个，新增 `business-knowledge` 标签与组件响应 `GatewayTimeout`(504) | 待评审 |
| 2026-12-07 | 1.3.0 | 兼容新增：招采工具内部通道（工具清单与调用）、问数会话 5 条路由、导出产物下载；工具 schema 为 `bid-tools/v1` | 待评审 |
| 2026-12-07 | 1.2.0 | 兼容新增：`TenderAnalysis.quality`（证据核验/去重统计）、`TenderEvidence.verified/match`；`schemaVersion` 仍为 `tender-analysis/v1.1` | 待评审 |
| 2026-12-05 | 1.0.0 | 契约冻结：21 条 operation、九态/九事件、错误码清单、`tender-analysis/v1`；新增 `openapi:check` 回归与源码路由扫描 | 待评审 |
