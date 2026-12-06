# W3 可执行 Ticket 清单

依据：`docs/工程化排期建议.md`（W3 业务主系统与权限）、`docs/M0-决策记录.md`、`docs/W2-Tickets.md` 已交付基座。
范围：W3 主系统补全拆成 4 个 Epic、10 张 ticket，估算合计 24pd（理想人日，不含评审、等待和返工）。
使用方式：每张 ticket 可直接作为 Issue 标题与正文；建议标签 `w3`、`p0/p1/p2`、`java/gateway/qa`。

W3 只做业务查询、权限与审计收口；M1 出口中的 staging 桶策略、30min 长稳压测、真实 DSH Key 冒烟属于环境验证，与 W3 并行推进，不占本清单。

## 总览

| ID | Ticket | 主责 | 估算 | 优先级 | 依赖 |
| --- | --- | --- | --- | --- | --- |
| W3-F1 | 任务列表查询与查询索引迁移 | Java | 3.5pd | P0 | 无 |
| W3-E1 | 权限矩阵固化与负向用例 | Java/QA | 2pd | P0 | F1 |
| W3-E2 | 审计事件补齐与审计查询接口 | Java | 3pd | P0 | F1 |
| W3-G1 | 审批待办查询（网关内部接口 + Java 代理） | Gateway/Java | 2.5pd | P0 | F1 |
| W3-F2 | 任务详情本地投影与网关降级 | Java | 3pd | P0 | F1、E2 |
| W3-G2 | 审批超时策略与自动收敛 | Gateway | 2.5pd | P1 | G1 |
| W3-H1 | 工作台升级：分页、待办与审计视图 | Java | 3pd | P1 | F1、E2、G1、F2 |
| W3-F3 | 结果投影接口与导出 | Java | 2pd | P1 | F2 |
| W3-H2 | OpenAPI v1 冻结与契约回归脚本 | Java/QA | 1.5pd | P1 | 全部接口票 |
| W3-E3 | 审计留存、脱敏与导出 | Java | 1.5pd | P2 | E2 |

合计 24pd；关键路径 F1 → F2 → H1，E/G 两线并行。

## 执行顺序

1. 第 1 周：F1（含索引迁移）→ E1 → E2 起手。
2. 第 2 周：G1 → F2 → G2 起手；E2 收口。
3. 第 3 周：F3、H1、H2 收口；E3 按 P2 有余量再做。

## 通用 Definition of Done

- 代码合并前通过既有回归：网关 `npm test`（当前 118 项：104 通过 + 14 项 MySQL/Redis 默认跳过；开启门控后全量通过，Redis/MinIO 环境项跳过）、Java `mvn test`（当前 108 项：104 通过 + 4 项 MinIO 冒烟默认跳过）、OpenAPI 漂移检查（9/9）。
- 新增或变更接口必须同步 `docs/openapi.json` 与 `gateway/test/openapi.test.mjs` 的 `EXPECTED_OPERATIONS`，不得只改代码。
- 涉及 MySQL 的 ticket 同时覆盖全新库（`db/schema.sql`）和已有库迁移（`db/migrations/*.sql`），迁移必须可重复执行。
- 查询类接口必须明确数据范围（租户/项目/角色/本人）、分页上限与排序，禁止拼接 SQL。
- 新增审计动作必须写清 actor、object、action、detail 字段，且不得写入文件正文、模型输入原文或任何密钥。
- 每张 ticket 附验证命令、测试数据清理说明和回滚方式。

---

## Epic F：任务查询与结果投影

### W3-F1 任务列表查询与查询索引迁移

**主责**：Java　**估算**：3.5pd　**优先级**：P0　**依赖**：无　**状态**：已完成

**目标**：业务端获得稳定、可分页的任务列表查询，只读本地 `bid_task` 投影，不依赖网关在线。

**实施内容**

- 新增 `GET /api/tasks`，查询参数：
  - `page`（从 1 开始，默认 1）、`size`（默认 20，上限 100）；
  - `state`（可重复或逗号分隔，取值限于九态，非法值 400）；
  - `projectId`、`from`/`to`（`yyyy-MM-dd`，按 `created_at` 区间，右开）；
  - `keyword`（taskId 前缀匹配，转义 `%`/`_`/`\`）。
- 数据范围在服务端收敛，不信任客户端传参：
  - ADMIN：本租户全部项目；
  - APPROVER：本租户 + 本项目的全部创建人；
  - SUBMITTER：本租户 + 本项目 + 本人创建；
  - 非管理员且未绑定项目返回 403，不返回空列表。
- 返回 `{items, page, size, total, hasMore}`；`TaskSummary` 扩展 `agentId`、`stateChangedAt`、`errorCode`、`approvalRequired`、`resultAvailable`，工作台现有字段不变。
- 排序固定 `created_at DESC, task_id DESC`；分页用参数化 `LIMIT/OFFSET`，总数单独 `COUNT(*)`。
- 新增 `db/migrations/20261206_w3_query_indexes.sql` 并同步 `db/schema.sql`：
  - `bid_task (tenant_id, created_by, created_at)`；
  - `bid_task (tenant_id, project_id, created_at)`；
  - `sys_audit_log (tenant_id, action, at)`；
  - `sys_audit_log (tenant_id, object, at)`。
  使用 `information_schema.STATISTICS` 判断，可重复执行。
- 更新 `docs/openapi.json`（operationId `listBusinessTasks`、参数、`TaskListResponse`）与契约测试。

**验收标准**

- 三种角色的数据范围符合上表；跨租户、跨项目查询不可见；非法 state、page/size、日期返回 400。
- 分页 `total` 与 `hasMore` 正确；关键字含 `%`、`_` 不会放大匹配。
- 迁移在全新库和已有库各执行两次成功，索引 `SHOW INDEX` 可见。
- 新增 Java 单测覆盖角色范围、参数校验与 SQL 条件拼装；OpenAPI 契约测试通过。

**不做**：不做全文检索、跨租户聚合、导出；不改 HTML 工作台（H1）。

**验证记录（2026-12-05）**

```bash
cd api
~/tools/apache-maven-3.9.16/bin/mvn -o -q test     # 33 项：29 通过 + 4 MinIO 冒烟跳过
cd ../gateway && npm test                         # 95 项：83 通过 + 12 项 MySQL/Redis 跳过（含 OpenAPI 契约）

# 在本地 MySQL（deploy-mysql-1 / inloe 库）各执行两次
docker exec -i deploy-mysql-1 mysql -uroot -p*** inloe < db/migrations/20261206_w3_query_indexes.sql
docker exec -i deploy-mysql-1 mysql -uroot -p*** inloe < db/schema.sql
# 结果：0 错误；SHOW INDEX 可见 idx_task_creator_time / idx_task_project_time / idx_audit_action_time / idx_audit_object_time
```

- 真实接口（18080 实例 + 本地 MySQL + 三个试点账号）：管理员 total=4、审批人 total=4、提交人 total=3；`state=TIMEOUT` → 0，`keyword=task_4e4` → 1，`page=2&size=2` → 2 条且 `hasMore=false`；管理员 `projectId=project_002` → 200/0，审批人跨项目 → 403，非法状态/`size=101`/`from>to`/非法 keyword → 400，未登录 → 401。
- 实现：`TaskQuery/TaskPage`、`TaskQueryParser`（参数校验）、`JdbcTaskPersistence#queryTasks`（动态 WHERE + COUNT + 参数化 LIMIT/OFFSET，keyword 用 `ESCAPE '!'`），`TaskService` 按角色收敛租户/项目/创建人。
- 清理：测试仅新增 3 条登录审计，已按时间删除；`bid_task` 仍为 4 条、`bid_task_event` 96 条；`sys_user.password_hash` 已还原；18080 实例已停止。
- 回滚：删除四个索引与列表查询代码即可；不影响任务写链路与网关。

### W3-E1 权限矩阵固化与负向用例

**主责**：Java/QA　**估算**：2pd　**优先级**：P0　**依赖**：F1　**状态**：已完成

**目标**：把现有分散在 `TaskAccessGuard`、控制器和登录链路中的规则固化为一张可评审矩阵，并用自动化用例锁住。

**实施内容**

- 产出 `docs/W3-权限矩阵.md`：角色（SUBMITTER/APPROVER/ADMIN）× 资源动作（建任务、看列表、看详情、审批、取消、读结果、文件直传、审计查询）× 数据范围 × 约束（提交人 ≠ 审批人、租户绑定、项目绑定、CSRF、会话超时）。
- 对照矩阵补齐代码缺口：例如审批人未绑定项目、结果读取权限、文件 `complete` 的管理员跨项目边界，逐项确认或修正。
- 新增 `api/src/test/java/com/inloe/poc/auth/PermissionMatrixTest.java`，覆盖每个格子的允许/拒绝；登录锁定、CSRF、会话超时的既有用例在文档中建立映射。
- 越权统一返回 403，不泄露任务是否存在（未投影任务与无权任务表现一致）。

**验收标准**

- 矩阵中每个“允许”有正向用例，每个“拒绝”有负向用例；`mvn test` 全绿。
- 跨租户、跨项目、自审、非角色审批、未登录、缺失 CSRF 六类拒绝路径全部覆盖。
- 文档中的规则与代码常量一一对应，无口头规则。

**不做**：不接入集团统一身份与 SSO；不做 RBAC 管理界面。

**验证记录（2026-12-05）**

```bash
cd api
~/tools/apache-maven-3.9.16/bin/mvn -o test    # 50 项：46 通过 + 4 项 MinIO 冒烟跳过
# 新增：PermissionMatrixTest 9 项、SecurityBoundaryTest 6 项、FileUploadServiceTest +2 项
```

- 代码缺口修正：管理员预签名未带项目编号原先会生成 `null` 项目路径，现返回 400 `PROJECT_REQUIRED`，并补正向用例（管理员指定项目可上传）。
- 文档：`docs/W3-权限矩阵.md`（角色 × 动作 × 范围、规则到代码/用例映射、六类拒绝路径）。
- 确认项：任务详情为“项目内可见”，列表对 SUBMITTER 收敛到本人；差异已记录，H1 若要求统一再改。
- 用例补充：管理员跨租户读文件拒绝、已登录/匿名缺 CSRF 均 403、审批人未绑定项目拒绝。

### W3-E2 审计事件补齐与审计查询接口

**主责**：Java　**估算**：3pd　**优先级**：P0　**依赖**：F1　**状态**：已完成

**目标**：登录、会话、任务与文件动作可按用户/项目/任务追溯；审计日志可被管理员查询。

**实施内容**

- 统一 `recordAudit` 约定：`detail` 固定包含 `result`（SUCCESS/DENIED/FAILED）与 `reason`（可空）；现有 `TASK_CREATED/APPROVED/CANCELLED` 与登录/登出/锁定事件补齐 `result`。
- 补齐缺失动作：`FILE_PRESIGNED`、`FILE_READY`（上传完成校验结果）、`TASK_RESULT_EXPORTED`（F3 使用）、`APPROVAL_TIMEOUT`（G2 使用，SYSTEM）。
- 新增 `GET /api/audit`：`page`、`size`、`actor`、`action`、`object`、`from`/`to`；ADMIN 查本租户全部，非管理员只能查 `actor = 本人` 的记录；返回 `{items, page, size, total}`，`detail` 原样返回 JSON。
- 查询走参数化 SQL，排序 `at DESC`；结果上限 100 条/页。
- 更新 `docs/openapi.json` 与契约测试。

**验收标准**

- 建任务、审批、取消、文件直传完成各产生一条审计，字段完整且不含文件正文。
- 管理员可查全租户；提交人/审批人查他人记录返回 403；时间与动作过滤正确。
- 新增 Java 测试覆盖事件补齐与查询数据范围；契约测试通过。

**不做**：不接外部 SIEM；不做审计导出（E3）；不记录每次页面浏览，避免日志噪声。

**验证记录（2026-12-05）**

```bash
cd api
~/tools/apache-maven-3.9.16/bin/mvn -o test           # 55 项：51 通过 + 4 项 MinIO 冒烟跳过
cd ../gateway && node --test test/openapi.test.mjs    # 5/5，含新增 get /api/audit 覆盖
```

- 审计约定：`detail` 统一带 `result`（SUCCESS/FAILED），失败带 `reason`；新增 `LOGIN_LOCKED`，登录/登出/登出成功、任务建/审/取消、文件预签名/完成均补齐。
- 新增 `FILE_PRESIGNED`、`FILE_READY`（成功与失败各一条，失败带错误码）；`TASK_RESULT_EXPORTED`、`APPROVAL_TIMEOUT` 作为 F3/G2 预留动作。
- 新增 `GET /api/audit`：`page/size/actor/action/object/from/to`；管理员本租户全部，其他角色强制 `actor=本人`，查他人 403；动作大小写不敏感；非法参数 400。
- 实测（本机 MySQL + MinIO，临时账号，验后已清理）：管理员 `LOGIN_SUCCEEDED` 可见 `result=SUCCESS`；提交人查他人 403；`page=0` 400；预签名→PUT→完成产出 `FILE_PRESIGNED`/`FILE_READY`；未上传直接完成产出 `FILE_READY(result=FAILED, reason=OBJECT_NOT_FOUND)`。
- 清理：删除临时 `sys_user`/`sys_audit_log`/`bid_document` 行，删除 MinIO 暂存对象，停测试实例。

### W3-F2 任务详情本地投影与网关降级

**主责**：Java　**估算**：3pd　**优先级**：P0　**依赖**：F1、E2　**状态**：已完成

**目标**：网关短暂不可用时，任务详情仍可查看状态、事件与已决审批，并明确标注降级。

**实施内容**

- `GET /api/tasks/{taskId}` 改为本地投影优先：`bid_task` + `bid_task_event` 最近 50 条 + `bid_review` 已决审批 + `result_json`。
- 非终态任务先尝试网关刷新（连接/读取超时 2s）：成功则同步快照后返回；失败返回本地数据并带 `degraded=true`、`degradedReason`，HTTP 仍为 200。
- 本地与网关状态冲突时，以 `state_changed_at` 较新者为准并记录 warn 日志，不反向覆盖网关运行态。
- 待审批明细以 G1 的内部接口获取；网关不可达时 `approvalsAvailable=false`，已决审批仍从本地返回。
- 工作台详情页复用新响应字段，保持“刷新状态/取消/审批”行为不变。

**验收标准**

- 停网关后详情可查（状态、最近事件、已决审批、结果），`degraded=true`；网关恢复后自动回到实时数据。
- 终态任务不再触发网关刷新，查询只读本地。
- 跨租户/跨项目仍 403；未投影任务 404。
- 新增 Java 测试覆盖降级、冲突取舍与终态短路。

**不做**：Java 不直读 `gw_*` 运行态表；不缓存结果；不自动重跑任务。

**验证记录（2026-12-05）**

```bash
cd gateway && npm test                                  # 99 项：86 通过 + 13 项门控跳过
cd gateway && INLOE_TEST_MYSQL=1 INLOE_DB_PASSWORD=... npm test   # 99 项：96 通过 + 3 项门控跳过
cd api && ~/tools/apache-maven-3.9.16/bin/mvn -o test   # 70 项：66 通过 + 4 项 MinIO 跳过
```

- 网关审批接口新增 `taskId` 过滤（内存与 MySQL 门控用例、参数校验）；Java 网关客户端新增 2s 详情超时客户端与按任务查询待审批。
- Java `GET /api/tasks/{taskId}`：未投影 404 `TASK_NOT_FOUND`；终态只读本地且不启动事件流；非终态以 2s 超时刷新网关，`stateChangedAt` 较新者生效（本地较新时仅告警、不覆盖网关运行态）；网关失败返回 200 + `degraded=true`/`GATEWAY_UNREACHABLE`；返回最近 50 条事件、待审批（网关可用时）与本地已决审批；待审批查询失败仅降级为 `approvalsAvailable=false`。
- 实测（mock 网关 18090 + Java 18081，临时账号，验后已清理）：在线详情 `degraded=false`、待审批 1 条、事件 16 条；审批通过后终态详情含本地已决审批与结果；停网关后非终态详情 `degraded=true`、`approvalsAvailable=false`，状态与事件仍可查；网关（MySQL 存储）重启后同一任务自动恢复 `degraded=false`；跨项目 403、未投影 404；工作台展示降级横幅、审批不可查提示与最近事件。
- 清理：删除临时 `sys_user`/`sys_audit_log`/`bid_task*`/`gw_task*` 行，移除 `/tmp` 测试目录与实例。

### W3-F3 结果投影接口与导出

**主责**：Java　**估算**：2pd　**优先级**：P1　**依赖**：F2　**状态**：已完成

**目标**：结果脱离网关可读、可下载，为业务系统对接提供稳定契约。

**实施内容**

- 新增 `GET /api/tasks/{taskId}/result`：仅终态且 `result_json` 非空返回 `application/json`，附 `Content-Disposition: attachment; filename="task_{taskId}_result.json"`；未终态 409 `RESULT_NOT_READY`，无结果 404 `RESULT_NOT_FOUND`。
- 读取权限复用 `TaskAccessGuard.requireView`；导出写审计 `TASK_RESULT_EXPORTED`（result=SUCCESS）。
- `bid_task` 增加 `result_schema_version INT NOT NULL DEFAULT 1`，随迁移文件补齐；响应头 `X-Result-Schema-Version` 输出。
- 更新 `docs/openapi.json` 与契约测试。

**验收标准**

- 完成态任务可下载 JSON；失败/取消/超时任务返回 404；执行中返回 409。
- 跨租户/跨项目 403；导出产生审计且不含结果正文。
- 迁移可重复执行；Java 测试与契约测试通过。

**不做**：不做 PDF/Word 报告渲染；不做对象存储结果外置（后续单独评估）。

**验证记录（2026-12-05）**

```bash
cd api && ~/tools/apache-maven-3.9.16/bin/mvn -o test        # 85 项：81 通过 + 4 项 MinIO 跳过
cd gateway && npm run openapi:check                         # 9/9
cd gateway && npm test                                      # 114 项：100 通过 + 14 项门控跳过
docker exec -i -e MYSQL_PWD=... deploy-mysql-1 mysql -uroot inloe < db/migrations/20261209_w3_result_export.sql   # 连跑两次均成功
```

- 完成态任务 `GET /api/tasks/{taskId}/result` 返回 200，头含 `Content-Disposition: attachment; filename="task_{taskId}_result.json"` 与 `X-Result-Schema-Version: 1`，正文为 `result_json` 原样（`schemaVersion=tender-analysis/v1`）。
- 审批等待中（WAITING_APPROVAL）导出返回 409 `RESULT_NOT_READY`；FAILED 无结果返回 404 `RESULT_NOT_FOUND`；未投影任务 404 `TASK_NOT_FOUND`。
- 审批通过转 COMPLETED 后再次导出成功；`sys_audit_log` 记录 `TASK_RESULT_EXPORTED`，detail 仅 `{state, schemaVersion, result=SUCCESS}`，不含结果正文。
- 新增 `TaskServiceResultExportTest` 6 项：完成导出+审计、运行中 409、失败 404、完成无结果 404、未投影 404、无权限拒绝且不写审计。
- 迁移幂等：`information_schema` 检测 + `PREPARE`，重复执行不报错；回滚方式 `ALTER TABLE bid_task DROP COLUMN result_schema_version`。
- 实测（mock 网关 + 临时 18081 实例 + 临时账号）：测试任务、上传文件、结果文件与 `/tmp` 临时文件验后已全部清理。

---

## Epic G：审批待办与超时

### W3-G1 审批待办查询（网关内部接口 + Java 代理）

**主责**：Gateway/Java　**估算**：2.5pd　**优先级**：P0　**依赖**：F1　**状态**：已完成

**目标**：审批人可查看“待我审批”的跨任务列表，不进入单个任务也能发现待办。

**实施内容**

- 网关新增 `GET /internal/agent/approvals`：`tenantId`（必填）、`projectId`、`status`（默认 PENDING）、`requestedAfter`、`limit`（默认 20，上限 100）、`cursor`（requested_at + approval_id 游标）。
  - `gw_task_approval JOIN gw_task` 取租户/项目/创建人；按 `requested_at ASC` 返回；仅内网可达，沿用内部鉴权。
- Java 新增 `GET /api/approvals`：APPROVER/ADMIN 可调用；APPROVER 固定本人项目、排除本人创建的任务；ADMIN 可指定项目；返回 `approvalId`、`taskId`、`projectId`、`taskType`、`taskState`、`tool`、`level`、`reason`、`requestedAt`、`waitingMinutes`。
- 网关不可达返回 502 `GW_UNREACHABLE`，待办不做本地缓存，避免双写。
- 更新 `docs/openapi.json`、契约测试；网关侧补 MySQL 门控测试（待办过滤、游标分页、跨项目隔离）。

**验收标准**

- 提交人调用返回 403；审批人只看到本项目且非自己创建的待办；管理员可跨项目。
- 分页无重复、无遗漏；审批完成后从待办消失。
- 网关停机时 Java 明确返回 502，不返回空列表冒充无待办。
- 网关与 Java 测试通过。

**不做**：不在 Java 复制待审批数据；不做推送提醒（钉钉通知后置）。

**验证记录（2026-12-05）**

```bash
cd gateway && npm test                                  # 99 项：86 通过 + 13 项门控跳过（含新增审批契约与内存用例）
cd gateway && INLOE_TEST_MYSQL=1 INLOE_DB_PASSWORD=... node --test test/persistence.test.mjs   # 6/6
cd api && ~/tools/apache-maven-3.9.16/bin/mvn -o test   # 64 项：60 通过 + 4 项 MinIO 跳过
```

- 网关新增 `GET /internal/agent/approvals`：`tenantId` 必填；`projectId/status/excludeCreator/requestedAfter/limit/cursor` 可选；`gw_task_approval JOIN gw_task`，按 `requested_at, approval_id` 升序；`cursor` 为 `requestedAt|approvalId`。新增 `gw_task.created_by` 与索引 `idx_gw_approval_pending_time`，建任务可选请求头 `x-inloe-creator` 记录创建人；迁移 `20261207_w3_approvals.sql` 已对已有库重复执行两次，并在临时全新库验证 `db/schema.sql`。
- Java 新增 `GET /api/approvals`：APPROVER 固定本人项目且 `excludeCreator=本人`，ADMIN 可跨项目；`waitingMinutes` 由 Java 按 `requestedAt` 计算；直读网关不缓存，不可达返回 502 `GW_UNREACHABLE`。
- 实测（mock 网关 18090 + 测试实例 18081，临时账号，验后已清理）：提交人 403；审批人仅见本项目且不含本人创建项；审批人跨项目 403；管理员跨项目可见 3 条、按项目过滤 1 条；`limit=1` 游标三页无重复无遗漏；审批通过后该项从待办消失、任务 `COMPLETED`；停网关后返回 502 `GW_UNREACHABLE`。
- 清理：删除临时 `sys_user`/`sys_audit_log`/`bid_task*` 行，移除 `/tmp` 存储目录，停止测试网关与 Java 实例。

### W3-G2 审批超时策略与自动收敛

**主责**：Gateway　**估算**：2.5pd　**优先级**：P1　**依赖**：G1　**状态**：已完成

**目标**：审批长时间无处理时有明确归宿，不依赖任务级超时兜底。

**实施内容**

- 新增配置 `INLOE_APPROVAL_TIMEOUT_MINUTES`（0 表示关闭，默认 0，保持现有行为）；进入 `WAITING_APPROVAL` 时计算 `approval_timeout_at = min(task.timeout_at, requested_at + N)`。
- 到期处理：自动拒绝全部未决审批（`reviewer_id=SYSTEM`、`reason_text=APPROVAL_TIMEOUT`），任务转 `TIMEOUT`、`error_code=GW_APPROVAL_TIMEOUT`，事件 `APPROVAL_RESOLVED` + `ERROR_RAISED`，审计 `APPROVAL_TIMEOUT`（actor_type=SYSTEM）。
- 重启恢复沿用落库的超时时间，不重新计时；与人工审批、取消竞争时先到者生效，后到者返回当前状态。
- 补充 `gateway/test/approval-timeout.test.mjs`（短超时/假时钟、重启恢复、并发审批）。

**验收标准**

- 开启配置后，未处理审批到期自动拒绝并收敛任务；关闭配置行为与当前一致。
- 重启不改写已计算的超时时间；并发人工审批与超时只有一个生效。
- 事件、审批记录、任务错误码三者一致；测试默认跳过，门控 `INLOE_TEST_MYSQL=1` 后通过。

**不做**：不做多级审批链、抄送、催办通知；不改九态枚举。

**验证记录（2026-12-05）**

```bash
cd gateway
npm test                                              # 105 项：91 通过 + 14 项 MySQL/Redis 默认跳过
INLOE_TEST_MYSQL=1 INLOE_DB_PASSWORD=*** npm test     # 102 通过 / 3 跳过（Redis 2 + MinIO 1），0 失败
cd ../api && ~/tools/apache-maven-3.9.16/bin/mvn -o test  # 70 项：66 通过 + 4 项 MinIO 跳过
```

- 新增 `test/approval-timeout.test.mjs`：到期自动拒绝并转 `TIMEOUT/GW_APPROVAL_TIMEOUT`、关闭配置保持等待、重启沿用落库时间、落库时间已过期立即收敛、人工审批与超时并发只生效一次、MySQL 落库与审计回读。
- 迁移 `db/migrations/20261208_w3_approval_timeout.sql` 已对本地 `inloe` 库重复执行两次验证幂等；`db/schema.sql` 同步新增 `gw_task.approval_timeout_at` 及旧库兼容列。
- 验证数据：测试任务、审批、事件与 `sys_audit_log`（`object=taskId`）均在用例 `t.after` 清理；迁移只加列，无数据改写。回滚：`ALTER TABLE gw_task DROP COLUMN approval_timeout_at;`（需先回退代码）。

---

## Epic H：工作台与契约

### W3-H1 工作台升级：分页、待办与审计视图

**主责**：Java　**估算**：3pd　**优先级**：P1　**依赖**：F1、E2、G1、F2　**状态**：已完成

**目标**：试点用户在工作台内完成“看列表、看待办、查审计”的日常操作。

**实施内容**

- 任务看板接入 `GET /api/tasks`：分页、状态与项目筛选（GET 参数），空态与越权提示保持现有样式。
- 新增 `/workbench/approvals`：审批人/管理员待办列表，行内进入详情审批；提交人访问显示无权限提示。
- 新增 `/workbench/audit`：仅管理员，按 actor/action/时间筛选，只读分页。
- 详情页显示降级提示（`degraded`）与“审批明细暂不可用”（`approvalsAvailable=false`）。
- 全部服务端渲染，无内联脚本；写操作仍走表单 + CSRF；沿用现有 CSS，不引入前端构建链。

**验收标准**

- 三角色分别走查看板、待办、审计、详情的允许/拒绝路径；截图留存。
- 分页与筛选刷新后参数保持；网关宕机时详情显示降级而非报错页。
- HTML 无内联脚本；CSRF 令牌在全部写表单中存在。

**不做**：不改前端技术形态（保持服务端渲染，不引入单页应用/构建链）；不做移动端专项。

**验证记录（2026-12-05）**

```bash
cd api && ~/tools/apache-maven-3.9.16/bin/mvn -o test   # 108 项：104 通过 + 4 项 MinIO 跳过
cd api && ~/tools/apache-maven-3.9.16/bin/mvn -o -Dtest=WorkbenchControllerTest test  # 9/9
```

- 看板改为复用 `TaskService.list`（与 `GET /api/tasks` 同一条查询链路），支持 `page/size/state/projectId` GET 参数；非法状态返回页内提示且不进入仓储层，非管理员忽略项目参数并由服务层按登录主体收敛。分页链接保留状态、项目与每页条数。
- 新增 `/workbench/approvals`：审批人/管理员可看，提交人 403 页内提示；列表数据直读网关待办（游标翻页），网关不可达显示降级提示而非报错页；行内“进入审批”跳任务详情完成审批。
- 新增 `/workbench/audit`：仅管理员，按 actor/action/from/to 筛选并分页，只读；非管理员 403 页内提示。
- 页面保持服务端渲染、无内联脚本；写操作（提交/审批/取消/退出）仍为表单 + CSRF。
- 2026-12-05 视觉改造：按 `INLOE_AI招投标数字员工平台_界面原型_V0.1.html` 重建蓝色设计系统（CSS 变量、238px 侧栏 + 52px 顶栏、卡片/标签/表格/按钮/横幅），登录页与工作台统一；详情页项目取任务实际 `projectId`。截图 `docs/screenshots/w3-h1/03-login-blue.png`、`04-workbench-tasks.png`、`05-workbench-approvals.png`、`06-workbench-audit.png`、`07-workbench-detail.png`、`08-workbench-detail-waiting.png`。
- 实测（mock 网关 8090 + Java 18081，临时账号，验后清理）：看板混合展示已完成/待审批/失败/超时；审批待办 1 条并可进入详情；审计页 `LOGIN_SUCCEEDED/TASK_CREATED/TASK_APPROVED` 正常；提交人访问待办、审批人访问审计均 403；停网关后任务详情仍 200，显示 `degraded` 与“审批明细暂不可查”，无报错页。
- 清理：按 task_id 删除 `bid_task/bid_task_event/bid_review/gw_task*` 与相关 `sys_audit_log`，删除临时账号，停止 18081/8090 进程并删除 `/tmp/inloe-ui-*`。回滚：回退 `WorkbenchController`、`PageController` 与测试文件即可，无数据库结构变更。

### W3-H2 OpenAPI v1 冻结与契约回归脚本

**主责**：Java/QA　**估算**：1.5pd　**优先级**：P1　**依赖**：全部接口票　**状态**：已完成

**目标**：v1 契约冻结，接口漂移在合并前可自动发现。

**实施内容**

- `docs/openapi.json` 的 `info.version` 从 `1.0.0-poc` 升为 `1.0.0`，补齐 F1–G2 全部接口、错误码与 schema。
- 新增 `docs/API-变更规则.md`：向后兼容范围、废弃流程、错误码新增规则、`result_schema_version` 演进规则。
- 在 `gateway/package.json` 增加 `openapi:check` 脚本（复用现有漂移测试），README 写明合并前必跑。
- 核对 Java 实际返回与契约：字段名、状态码、错误体 `{error:{code,message}}` 一致。

**验收标准**

- `npm run openapi:check` 通过；删除任一契约条目或用例后测试失败（反向验证）。
- 契约中的每个 operation 都能在代码中找到对应路由；无文档化但未实现的接口。
- 变更规则文档经评审。

**不做**：不生成客户端 SDK；不引入网关聚合层或 BFF。

**验证记录（2026-12-05）**

- `docs/openapi.json` 已升为 `1.0.0`，description 补充业务侧错误码（AUTH_REQUIRED / FORBIDDEN / BAD_REQUEST / TASK_NOT_FOUND / GW_UNREACHABLE / FILE_* / OBJECT_* 等）与冻结说明。
- `gateway/package.json` 新增 `openapi:check`；`test/openapi.test.mjs` 增加 ErrorResponse 统一校验、版本号格式校验、源码路由双向扫描与反向用例（删路由/删枚举必须失败），共 9 项。
- 实测 `npm run openapi:check` 9/9； `npm test` 114 项（100 通过 / 14 跳过）。
- Java 实际返回核对（8080 + 临时管理员）：`/api/auth/me`、`/api/tasks`、`/api/tasks/{id}`、`/api/audit`、`/api/approvals`（网关未启时 502 GW_UNREACHABLE）、404 TASK_NOT_FOUND、未登录 401 AUTH_REQUIRED、缺 CSRF 403 FORBIDDEN；据此修正契约中 Unauthorized/Forbidden/NotFound 的错误码说明（CSRF 失效归 403，非 401）。
- `docs/API-变更规则.md` 已编写：版本语义、兼容/破坏清单、错误码永久稳定、`result_schema_version` 演进、废弃并存期、合并检查单。
- 评审：2026-12-05 技术负责人确认按 v1.0.0 冻结执行，H2 验收通过。
- 遗留（不阻塞 H2）：仓库暂无 CI，`openapi:check` 先作为合并前人工必跑；配置流水线后加为必需检查。

### W3-E3 审计留存、脱敏与导出

**主责**：Java　**估算**：1.5pd　**优先级**：P2　**依赖**：E2　**状态**：已完成

**目标**：审计数据可控留存、可脱敏导出，满足试点合规检查。

**实施内容**

- 新增 `INLOE_AUDIT_RETENTION_DAYS`（默认 180）与清理脚本 `api/scripts/audit-retention.sql`（按 `at` 分批删除，默认 dry-run 计数）。
- `recordAudit` 对 `detail` 做统一脱敏与截断：手机号/邮箱掩码、单条 detail 上限 16KB，超限截断并标记 `truncated=true`。
- 新增管理员 `GET /api/audit/export`（CSV 流式，最多 10000 行），`Content-Disposition` 下载；导出动作本身写审计。
- 更新 OpenAPI 与文档。

**验收标准**

- 脱敏规则有单测覆盖；detail 超限不报错且标记截断。
- 清理脚本在测试库验证后回滚；导出文件中文表头与转义正确。
- 非管理员导出返回 403。

**不做**：不接外部审计平台；不做定时清理调度（运维按脚本执行）。

**验证记录（2026-12-05）**

```bash
cd api
~/tools/apache-maven-3.9.16/bin/mvn -o test            # 108 项：104 通过 + 4 项 MinIO 冒烟跳过
cd ../gateway && npm run openapi:check                # 9/9，含 get /api/audit/export
./scripts/audit-retention.sh --days=180 --dry-run     # cutoff=2026-06-08，待删 0 行，仅 dry-run
```

- `AuditRedactor`：邮箱/手机号掩码、敏感键名（password/token/secret 等）值替换、`detail` 超 16KB 截断并写 `truncated=true`；单测 6 项。
- `GET /api/audit/export`：仅管理员，固定上限 10000 行；CSV 带 UTF-8 BOM、表头「时间,操作人,类型,动作,对象,详情」、RFC 4180 转义；`X-Audit-Export-Rows` 返回行数；成功写 `AUDIT_EXPORTED`（detail 仅行数与 result，不含正文）。
- 留存脚本默认 dry-run，`--apply` 必须同时 `--yes`；密码只经 `MYSQL_PWD`；宿主机无 mysql 客户端时默认 `docker exec deploy-mysql-1`，可用 `MYSQL_CONTAINER` 覆盖。
- 回滚/清理：脚本不产生结构变更；测试库仅执行 dry-run，未删除数据。导出验证产生的审计行已按时间戳清理。
