# W4 Ticket 清单：企业标注内容维护

依据：2026-12-06 用户确认——“产品要包含企业的不同标注内容维护”。需求定义见 `docs/PRD-企业标注维护.md`。
定位：把“计数口径与条款清单”从提示词里解耦出来，做成按“默认模板/企业/项目”维护的产品能力；AI 任务按启用清单逐条判定命中，条数与覆盖率由清单驱动，不再依赖模型自由枚举。

## 背景与动机

- 同一集团内不同企业、不同代理机构共用或分用多套投标须知模板，风险触发情形集合不同。
- 实测：`bid-review/v4` 自由枚举同一份招标文件风险为 41 条，人工按条款位置清单为 36 条；v3 为 32 条。差异来自模型增删与拆分，不是抽取能力。
- 结论：计数要对齐，必须由企业清单决定“应有哪些条”，模型只负责“逐条命中/未命中 + 证据”。

## 产品形态

### 1. 管理端“企业标注”模块（inloe-web）

- 按范围列出标注清单；支持新建、复制、停用、启停范围（默认模板/企业/项目）。
- 审核分级：企业清单本企业自审发布；集团级默认模板清单由集团负责人审核发布。
- 清单条目按组维护：组名、条款号、原文、后果类型、匹配关键词、是否启用。
- 版本化：每次发布生成不可变版本；任务结果绑定 `profileId + version`。
- 导入/导出：支持现有 Markdown 表格与 CSV（`准确率基线-风险36条检查清单.md` 可直接导入）。
- 展示效果：最近任务的清单覆盖率、未命中条目、模型新增但清单外的条目。

### 2. 运行时

- 建任务时可指定 `checklistProfileId`；未指定时按租户默认启用清单。
- 提示词注入启用条目（含 ID），要求模型对每条输出命中/未命中与证据，并允许补充清单外风险。
- 网关汇总：`total / covered / missed[] / extra[]`，随结果返回。

### 3. 契约影响

- `tender-analysis/v1` 已冻结；覆盖率以**可选字段**加入 `v1.1`（additive，旧客户端不受影响），或先落独立投影表。变更走 `docs/API-变更规则.md`。

## Ticket

| ID | Ticket | 主责 | 估算 | 优先级 | 依赖 |
| --- | --- | --- | --- | --- | --- |
| W4-A1 | 标注清单数据模型与迁移（profile / version / items，JSON 快照） | Java | 2pd | P0 | 无 |
| W4-A2 | 标注清单 CRUD、版本发布、Markdown/CSV 导入导出 API，含权限与审计 | Java | 3pd | P0 | A1 |
| W4-A3 | 网关清单注入、逐条命中回填与覆盖计算；契约 v1.1 可选字段；提示词 v5 | Gateway | 3pd | P0 | A1 |
| W4-A4 | 管理端“企业标注”页面（清单列表、条目编辑、版本、导入导出、启用范围） | inloe-web | 3pd | P1 | A2；仓库与负责人待定 |
| W4-A5 | 准确率评测联动：按清单覆盖率出指标，替代条数对比 | QA/脚本 | 1.5pd | P1 | A3 |
| W4-A6 | 询价清单按价格区间适用规则（不按品类；区间边界、优先级、金额口径） | 产品/Java | 1.5pd | P2（已交付 2026-12-20） | A2 |

合计 14pd。

## 交付状态（2026-12-06）

| ID | 状态 | 交付内容与验证 |
| --- | --- | --- |
| W4-A1 | 已交付 | 迁移 `db/migrations/20261210_w4_annotation.sql`：`bid_annotation_profile/version/item` + `bid_task.checklist_profile_id/checklist_version`；本机存量库连跑两次幂等通过 |
| W4-A2 | 已交付 | `/api/annotations` 15 条路由（CRUD、条目、状态、发布、集团审核、恢复、导入导出）；ADMIN 写 / ADMIN+APPROVER 读；Markdown/CSV 导入与导出；审计 10 类动作。测试：`AnnotationImportParserTest` 3 项、`AnnotationControllerTest` 4 项 |
| W4-A3 | 已交付 | 网关 `checklist.mjs` 入参校验；提示词 `bid-review/v5` 注入条目；结果 `tender-analysis/v1.1` 增 `checklist`（findings/覆盖率/阈值 0.9/needsManualReview）；Java `TaskService` 按“显式/默认”解析快照并防伪造。测试：`checklist.test.mjs` 4 项、`bid-review-prompt.test.mjs` 4 项（含 113 条完整注入）、覆盖率用例 3 项、OpenAPI 漂移 9 项。端到端：45K 招标文件 + 113 条清单，抢救修复后 COMPLETED，判定率 99.1%（112/113） |
| W4-A4 | 已实现（本地仓库，待提交） | `inloe-web` 仓库（2026-12-06 获取）新建 Vue 3 + Vite + Element Plus 管理端：登录、清单列表/新建/复制/导入、条目编辑与排序、启用停用、发布（企业直发/集团送审）、版本快照/恢复/审核、默认清单、导出 CSV/MD、覆盖率看板入口；后端补 `POST /api/auth/login`（JSON 登录，复用锁定与审计）与 `POST/DELETE /api/annotations/{profileId}/default`。API 全链路 18 项通过（经 Vite 代理）；前端构建通过 |
| W4-A5 | 已交付 | `scripts/coverage-report.mjs`：归一化结果直取或原始结果按快照归一化，输出判定率/命中率/未命中 Top 与逐份 CSV；`gateway/test/coverage-report.test.mjs` 4 项通过；真实 7 份结果（113 条清单）实测判定率 85.1%、4/7 份无未判定条目，口径见 `docs/准确率基线-说明.md` §7 |
| W4-A6 | 已实现（本地仓库，待迁移/部署） | 按 D1 推荐档落地：金额口径取最高限价 > 预算 > 报价合计（元，不含税）；profile 增 `min_amount/max_amount`，区间左闭右开，可配置 5 档 `<50 万 / 50–200 万 / 200–1000 万 / 1000–5000 万 / ≥5000 万`；解析优先级“显式指定 > 项目绑定 > 企业区间清单 > 租户默认”。迁移 `db/migrations/20261230_annotation_amount_scope.sql` 新增两列与项目绑定表 `bid_annotation_project_binding`；API 增 `GET/PUT/DELETE /api/annotations/project-bindings/{projectId}` 与金额字段；任务 `Context` 增 `budgetAmount/controlPrice/quoteAmount`。A4 管理端补金额区间录入/展示（万元）。验证：Java `AnnotationStoreResolveTest` 5、`AnnotationControllerTest` 7、`TaskServiceAmountTest` 1 通过；OpenAPI 漂移 9/9；inloe-web `npm run build` 通过。待用户确认后执行 DB 迁移并部署 API/前端 |

端到端验证（mock 网关 + 本地 MySQL）：创建 ENTERPRISE 清单 3 条 → 设为租户默认 → 发布 v1 → 提交任务 → `bid_task` 记录 `checklist_profile_id/version` → 审批通过 → 结果 `checklist.total=3, unjudged=3, needsManualReview=true`（mock 不产出 findings）；CSV/Markdown 导出可再次导入。

集团默认清单落地（2026-12-06）：用 `scripts/negative-checklist-to-csv.py` 将《采购文件审核负面清单（企业版 V2.0）》映射为 16 组 113 条（合规 50 / 完整性 18 / 逻辑一致性 23 / 风险性 22），导入为 GROUP 清单、发布 v1 并经集团审核（POC 由 ADMIN 代）；任务实测 `checklist.total=113、unjudged=113`，提示词注入约 15k 字符（预算 24k）。当前映射把风险等级写入 `consequence`、法规依据与整改建议并入 `content`；等级加权与 `legal_basis/risk_level/check_type` 等独立字段待 schema 扩展。


## 结果展示（FR-28 ~ FR-30，已交付 2026-12-06）

在现有 Java 工作台（`/workbench/tasks/{taskId}`）落地，不依赖 inloe-web：

- FR-28 覆盖率卡片：清单标识/版本、覆盖/总数与百分比、未命中/不适用/未判定、清单外新增计数、进度条；`needsManualReview` 时展示阈值告警。
- FR-29 条目下钻：未命中与未判定条目按「分组/条款号/内容/判定/理由/原文定位」列表展示（最多 100 条，超出提示导出）。
- FR-30 覆盖率导出：`GET /api/tasks/{taskId}/result/coverage.csv`，UTF-8 BOM + RFC4180，逐条输出判定与理由，行数见 `X-Coverage-Rows`；权限与结果导出一致，审计 `TASK_RESULT_EXPORTED`（format=COVERAGE_CSV，只记行数）。
- 验证：Java 全量 138 项（134 通过 + 4 项 MinIO 跳过）；OpenAPI 漂移 9/9；本地 18081 用真实 113 条结果任务实测页面卡片、CSV 113 行（命中 27 / 未命中 79 / 不适用 6 / 未判定 1）。

## 管理端 A4（inloe-web，已实现 2026-12-06）

仓库：`git@github.com:yingle1991/inloe-web.git`（此前为空仓）。技术栈按确认档：Vue 3 + Vite 6 + Element Plus，Vite 代理 `/api`、`/logout`、`/workbench` 到 Java API（默认 `127.0.0.1:18081`，可用 `INLOE_API` 覆盖），同源 Cookie 会话。

页面与能力：

- 登录：`POST /api/auth/login`（新增 JSON 登录，复用 `AuthenticationManager`、失败计数/锁定与 `LoginAuditListener` 审计）；CSRF 改为匿名可取（`/api/auth/csrf`）。
- 标注清单列表：层级/状态/关键字筛选、分页；新建（可复制现有清单）、导入（Markdown 表格 / CSV，支持选文件解析）；行内导出 CSV/MD；默认清单设置/取消。
- 清单详情：信息编辑、启停、默认；条目新增/编辑/删除/分组内上移下移/启用停用，整体保存草稿；发布（企业→PUBLISHED，集团→REVIEWING）；版本列表、快照查看、恢复、审核通过/驳回；草稿与指定版本导出。
- 覆盖率看板：已完成任务列表，跳转 `/workbench/tasks/{taskId}` 覆盖率卡片，直接导出覆盖率 CSV；SUBMITTER 仅见该页。
- 角色：ADMIN 全量；APPROVER 只读清单/版本；SUBMITTER 只读覆盖率看板。

验证：`npm run build` 通过；经 Vite 代理的 API 全链路脚本 18 项通过（CSRF→登录→清单→条目→发布→默认→导出→集团送审/通过→任务列表→覆盖率 CSV→登出）；登录页结构与控制台无异常（除预期的未登录 `/api/auth/me` 401）。联调产生的清单已清理；本地保留演示任务 `task_uidemo000000000000000`（113 条真实结果）供页面走查。

待办：inloe-web 代码尚未提交/推送（等确认）；生产托管方式（随现有 inloe-web 发布或独立静态部署）待定；清单范围目前仅 GROUP/ENTERPRISE，项目级范围未实现。

## 验收要点
- 导入现有 36 条清单后，同一份招标文件任务覆盖率达到 36/36 或明确列出未命中条目与原因。
- 企业 A 与 B 使用不同清单时，同一模型、同一提示词下分别按各自清单计算覆盖率，互不污染。
- 清单版本发布后不可修改；历史任务仍可追溯其使用的版本。
- 审计记录 profile/version 的创建、修改、发布、启停，不记录原文正文与密钥。

## 与当前基线的关系

- 短期（W4 未交付前）：继续用 `bid-review/v4` + 条数对比作为过渡口径，报告需注明“自由枚举存在 ±5 波动”。
- 长期：准确率主指标改为“清单覆盖率 + 未命中清单”，条数仅作辅助。
