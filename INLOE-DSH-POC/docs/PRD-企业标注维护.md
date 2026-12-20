# PRD：企业标注内容维护（Enterprise Annotation）

| 项 | 内容 |
| --- | --- |
| 文档版本 | v1.1（2026-12-06，按已实现契约校准） |
| 状态 | A1–A5 已交付；结果展示 FR-28~30 在工作台落地；A4 管理端已在 inloe-web 实现（本地待提交）；A6（询价价格区间）已按推荐档实现（本地待迁移/部署） |
| 关联 | `docs/W4-Tickets-企业标注维护.md`、`docs/准确率基线-风险36条检查清单.md`、`docs/API-变更规则.md` |
| 适用阶段 | POC / M1 |

## 1. 背景与问题

不同企业、不同代理机构使用各自的招标文件模板，“应有哪些风险条款、资格条目、关键约定”并不相同。当前 AI 任务由提示词自由枚举，计数不稳定：

- 同一份招标文件（BBMG-DSXX-2026-0012）：人工按条款位置清单为 36 条，`bid-review/v3` 输出 32 条，`bid-review/v4` 输出 41 条；其他招标件 v4 在 41–52 条之间波动。
- 差异来自模型增删与拆分（如“拒收/逾期/未密封”被拆成 3 条，“初步评审不符合”被额外加入），不是抽取能力不足。
- 企业差异无法通过修改提示词解决；每换一家企业就要改代码或提示词，不可运营。

结论：把“企业标注内容（条款清单 + 计数口径）”从提示词中解耦，做成按企业维护、版本化发布的产品数据；AI 只负责逐条判定命中并给出证据，条数与覆盖率由清单决定。

## 2. 目标与非目标

### 2.1 目标

1. 集团/企业管理员可在产品内维护本企业的标注清单，无需改代码或提示词。
2. 任务执行时按启用清单逐条判定，输出“命中/未命中/清单外新增”，条数稳定可复现。
3. 清单版本化、可追溯；历史任务能回看所用清单版本。
4. 默认模板清单 + 各企业清单分层生效、互不污染；同一模型与提示词即可支撑。
5. 准确率评测从“条数对比”升级为“清单覆盖率 + 未命中明细”。

### 2.2 非目标

- 不做从任意招标文件自动生成清单（后续增强，不在本期）。
- 不做跨企业共享清单的实时同步（仅支持复制）。
- 不改变 `tender-analysis/v1` 既有字段语义；覆盖率以 v1.1 可选字段追加。
- 不替代人工复核；覆盖率用于定位差异，不直接作为废标结论。

## 3. 用户与场景

| 角色 | 场景 |
| --- | --- |
| 集团管理员（ADMIN） | 新建企业清单、从 Markdown/CSV 导入、发布版本、调整启用范围 |
| 企业招采负责人（ADMIN/APPROVER） | 维护本企业条款口径、核对未命中条目、导出清单 |
| 业务提交人（SUBMITTER） | 查看任务覆盖率与未命中项，不编辑清单 |
| 审核/评测人员 | 按清单版本复评任务，比较不同企业清单下的覆盖率 |

## 4. 产品方案总览

```
企业管理员维护清单（草稿 → 发布版本）
        │  按 默认模板 / 企业 / 项目 启用
        ▼
Java 业务侧：建任务时解析启用清单，随 context.checklist 快照下发
        ▼
Gateway：提示词注入清单条目 ID → 模型逐条判定命中 + 证据
        ▼
结果：risks（含 checklistItemId）+ checklist 覆盖汇总（v1.1 可选字段）
        ▼
工作台：覆盖率卡片、未命中列表、清单外新增；评测脚本按覆盖率出指标
```

关键设计：清单以**快照**随任务下发，网关不依赖外部配置服务，任务可重放、版本可追溯。

## 5. 功能需求

优先级：P0 为 POC/M1 必须；P1 为试点完善；P2 后续。

### 5.1 清单管理（FR-01 ~ FR-05，P0）

- FR-01 列表：按范围（默认模板/企业/项目）、企业/租户、状态、关键字筛选；展示名称、当前版本、条目数、启用范围、更新时间、操作人。
- FR-02 新建/复制：可从空白新建，或复制现有清单作为新企业起点。
- FR-03 停用/启用：停用后不再被新任务选用，历史任务不受影响。
- FR-04 删除：仅允许删除从未发布的草稿；已发布清单只能停用。
- FR-05 默认清单：集团维护一份“默认模板清单”（首发即 36 条清单）；企业可选配企业清单；任务未指定时按“项目 > 企业 > 默认模板”取用。

### 5.2 条目编辑（FR-06 ~ FR-10，P0）

- FR-06 分组：条目按组维护（如“禁止情形”“符合性审查”“保证金不退”），组内排序。
- FR-07 字段：条款号、原文/要点、后果类型、匹配关键词（可选）、是否启用、备注。
- FR-08 批量操作：批量启用/停用、批量移动分组、行内排序。
- FR-09 校验：原文必填；单条 ≤2000 字；重复（组 + 条款号 + 原文）给出警告但不阻止。
- FR-10 草稿自动保存：编辑中的草稿定期保存，不生成版本。

### 5.3 版本与发布（FR-11 ~ FR-15，P0）

- FR-11 草稿/已发布/已停用三态；发布时生成不可变版本号（自增）。
- FR-12 发布必须填写变更说明；发布后条目不可修改，需新建版本。
- FR-12a 审核分级：企业清单由本企业审核人自行审核发布（自审即可）；集团级清单（默认模板）须集团负责人审核后发布。审核记录写入版本与审计。
- FR-13 版本对比：展示两版条目的新增/修改/删除。
- FR-14 回滚：以历史版本快照创建新草稿，再发布；不修改历史版本。
- FR-15 任务绑定：任务结果记录 `profileId + version`，历史任务可追溯。

### 5.4 导入导出（FR-16 ~ FR-19，P0）

- FR-16 Markdown 导入：识别 `## 第 N 组：组名` 与 `| # | 条款 | 原文 | 后果类型 |` 表格；`#` 作为排序；支持现有 36 条清单直接导入。
- FR-17 CSV 导入：列 `group,clause,content,consequence,keywords`，UTF-8（含 BOM）。
- FR-18 导入校验：逐行错误报告（行号 + 原因）；导入结果进入草稿，不自动发布；预览条目数与分组数。
- FR-19 导出：导出当前草稿或指定版本为 CSV/Markdown，格式可再次导入。

### 5.5 启用范围（FR-20 ~ FR-22，P0）

- FR-20 范围维度：集团默认模板清单、企业清单、项目级覆盖。不按 BBMG-DSXX 等模板编号划分；模板编号仅作为素材来源记录。
- FR-21 优先级：项目指定 > 企业清单 > 默认模板清单；同层多份时取最新发布版本并提示冲突。
- FR-22 无清单时：任务按现有提示词自由枚举，结果标注 `checklist: null`，不报错。
- FR-22a 询价类适用规则（W4-A6，已实现）：不按品类划分；清单 profile 用 `minAmount/maxAmount` 配置金额区间（元，不含税，左闭右开，留空表示不限），推荐 5 档 `<50 万 / 50–200 万 / 200–1000 万 / 1000–5000 万 / ≥5000 万`。任务金额口径取 `controlPrice > budgetAmount > quoteAmount`（最高限价 > 预算 > 报价合计）；解析优先级为显式 `checklistProfileId` > 项目指定绑定 > 企业区间清单（同层取最新更新）> 租户默认清单；未提供金额时跳过企业区间层。

### 5.6 任务执行与覆盖（FR-23 ~ FR-27，P0）

- FR-23 建任务可选传 `checklistProfileId`；Java 业务侧解析启用清单并生成快照（含条目 ID、组、条款号、原文、后果、关键词）。
- FR-24 提示词注入条目；要求模型对每条输出 `hit / miss` 与证据短句；允许输出清单外风险，标记为 `extra`。
- FR-25 网关计算：`covered`（命中去重条目数）、`missed`（未命中条目及模型理由）、`extra`（无条目 ID 的风险数）；模型未提及的条目按 `UNJUDGED` 计入未命中并告警。
- FR-26 结果返回可选 `checklist` 块（v1.1）；旧客户端忽略。
- FR-27 覆盖率不达标（默认阈值 90%，配置项 `coverageRate < threshold`）时，结果置 `needsManualReview=true`，不改变任务终态、不阻断审批（已确认）。

### 5.7 结果展示（FR-28 ~ FR-30，P1）

- FR-28 任务详情覆盖率卡片：覆盖/总数、未命中列表（组、条款号、理由）、清单外新增数量。
- FR-29 条目级下钻：点击条目查看对应风险描述、证据与页码/条款号。
- FR-30 导出：覆盖率报告（CSV），含清单版本与任务 ID。

### 5.8 权限与审计（FR-31 ~ FR-33，P0）

- FR-31 权限矩阵：企业 ADMIN 可维护/自审发布本企业清单；集团负责人审核发布默认模板清单；APPROVER 只读；SUBMITTER 只读覆盖率；均受范围限制。
- FR-32 审计事件：`ANNOTATION_PROFILE_CREATE/UPDATE/PUBLISH/APPROVE/REJECT/IMPORT/STATUS_CHANGE`，记录 actor、profileId、version、变更摘要与审核结论；不记录密钥与文件正文。
- FR-33 并发保护：发布使用乐观锁；同一清单并发发布仅一个成功。

## 6. 数据模型

新增业务表（MySQL，沿用 `bid_` 前缀）：

```sql
bid_annotation_profile (
  id, tenant_id, name, scope_level ENUM('GROUP','ENTERPRISE'),
  description, status ENUM('ACTIVE','INACTIVE'), is_default,
  current_version_id, created_by, created_at, updated_at,
  UNIQUE (tenant_id, name)          -- GROUP 级 tenant_id 固定为集团值
)

bid_annotation_version (
  id, profile_id, version_no, status ENUM('DRAFT','REVIEWING','PUBLISHED','RETIRED'),
  snapshot_json LONGTEXT, item_count, change_note,
  submitted_by, submitted_at,
  reviewed_by, reviewed_at, review_comment,
  published_by, published_at, created_at,
  UNIQUE (profile_id, version_no)
)

bid_annotation_item (          -- 仅用于草稿编辑
  id, profile_id, group_name, clause_ref, content,
  consequence, keywords, enabled, sort_order, updated_at
)
```

- 发布时把草稿条目序列化为 `snapshot_json`，冻结版本；草稿可继续编辑下一版。
- 任务侧：`bid_task` 增列 `checklist_profile_id`、`checklist_version`（可空），结果 JSON 存 `checklist` 汇总。
- 索引：`profile(tenant_id, status)`、`version(profile_id, status)`、`item(profile_id, group_name, sort_order)`。

## 7. 接口设计

### 7.1 Java 业务 API（`/api/annotations`）

| 方法 | 路径 | 说明 | 权限 |
| --- | --- | --- | --- |
| GET | `/api/annotations` | 列表（分页、筛选） | ADMIN/APPROVER |
| POST | `/api/annotations` | 新建/复制 | ADMIN |
| GET | `/api/annotations/{id}` | 详情含当前草稿 | ADMIN/APPROVER |
| PUT | `/api/annotations/{id}` | 更新元数据，可一并替换草稿条目 | ADMIN |
| GET | `/api/annotations/{id}/items` | 读取草稿条目 | ADMIN/APPROVER |
| PUT | `/api/annotations/{id}/items` | 整体替换草稿条目 | ADMIN |
| POST | `/api/annotations/{id}/publish` | 提交/发布新版本（changeNote；企业清单提交即发布，集团清单进入待审） | 企业 ADMIN / 集团负责人 |
| POST | `/api/annotations/{id}/versions/{v}/approve` | 集团负责人审核通过并发布 | 集团负责人 |
| POST | `/api/annotations/{id}/versions/{v}/reject` | 审核驳回（附意见） | 集团负责人 |
| GET | `/api/annotations/{id}/versions` | 版本列表 | ADMIN/APPROVER |
| GET | `/api/annotations/{id}/versions/{v}` | 版本快照 | ADMIN/APPROVER |
| POST | `/api/annotations/{id}/versions/{v}/restore` | 以历史版本建草稿 | ADMIN |
| POST | `/api/annotations/import` | Markdown/CSV 导入为草稿 | ADMIN |
| GET | `/api/annotations/{id}/export?version=&format=csv\|md` | 导出当前草稿或指定版本 | ADMIN/APPROVER |
| PATCH | `/api/annotations/{id}/status` | 启用/停用 | ADMIN |

约定：租户从会话上下文取，禁止跨租户访问；错误沿用业务侧统一错误码（`FORBIDDEN`、`BAD_REQUEST`、`SCOPE_DENIED` 等）。

### 7.2 任务创建（既有 `/api/tasks`，增量字段）

```json
{
  "context": {
    "checklistProfileId": "ann_123",
    "checklistVersion": 3,
    "checklist": {
      "profileId": "ann_123",
      "version": 3,
      "items": [
        { "itemId": "ani_abc123", "group": "符合性审查", "clause": "（3）",
          "content": "对招标文件的主要内容无响应…", "consequence": "否决投标",
          "keywords": "实质性响应" }
      ]
    }
  }
}
```

Java 侧按“显式 profileId/version > 租户默认清单”解析已发布快照并重新生成 `checklist`，客户端传入的 `checklist` 会被覆盖（防伪造）；无启用清单时清空该字段。直连网关的脚本可自行构造同一结构，网关再做边界校验。

### 7.3 结果契约 `tender-analysis/v1.1`（additive）

```json
{
  "schemaVersion": "tender-analysis/v1.1",
  "risks": [
    { "type": "废标", "description": "…", "consequence": "…",
      "checklistItemId": "ani_abc123", "evidence": { "section": "…", "quote": "…" } }
  ],
  "checklist": {
    "profileId": "ann_123",
    "version": 3,
    "total": 36, "covered": 35, "missed": 1, "notApplicable": 0, "unjudged": 0,
    "coverageRate": 0.972, "threshold": 0.9, "needsManualReview": false,
    "findings": [
      { "itemId": "ani_abc123", "group": "符合性审查", "clause": "（3）",
        "content": "对招标文件的主要内容无响应…", "consequence": "否决投标",
        "verdict": "hit", "evidence": { "section": "2.1", "page": "12", "quote": "…" }, "note": "" },
      { "itemId": "ani_def456", "group": "保证金", "clause": "3.4.3.1",
        "content": "中标后未按通知签订合同", "consequence": "保证金不退",
        "verdict": "miss", "evidence": { "section": "", "page": "", "quote": "" }, "note": "原文未见该情形" }
    ]
  }
}
```

- `verdict` 取值 `hit / miss / na / unjudged`：命中、未命中、不适用、模型未判定（缺省按 `unjudged` 计入，防止漏答抬高覆盖率）。
- `total` 以服务端快照为全集；模型输出未知 `itemId` 或非法 `verdict` 一律忽略。
- `missed` 为 verdict=miss 的条数，`unjudged` 为未判定条数；`coverageRate = covered / total`（保留 3 位小数，total=0 时为 0）。
- 旧 `tender-analysis/v1` 无 `checklist` 块；v1.1 为附加字段，v1 客户端可忽略。变更须走 `docs/API-变更规则.md` 并同步 `openapi.json` 与回归脚本。

## 8. 提示词与判定规则（bid-review/v5）

1. 注入清单条目（ID + 组 + 条款号 + 原文 + 后果），要求逐条输出 `checklistFindings`：`verdict=hit` 时须带 risk 的 `checklistItemId` 与原文证据；`verdict=miss` 时给理由；不适用用 `na`；不得新增 itemId。
2. 清单外风险照常输出（无 `checklistItemId`），不计入覆盖率，避免为了凑数编造。
3. 同一情形在清单与资格条件中同时出现时，按各自口径分别输出（允许重叠）。
4. 网关校验：`total = enabled 条目数`；`covered = 去重且 verdict=hit 的 itemId`；模型未给出判定的条目计 `unjudged`；非法 verdict / 未知 itemId 忽略。
5. 模型输出不合规（缺证据、伪造 ID）时，该条按未判定处理，覆盖率不因此升高。

## 9. 交互稿（文字线框）

**列表页**：顶部筛选（范围、企业、状态、关键字）+ 新建/导入按钮；表格列：名称、版本、条目数、启用范围、更新时间、状态、操作（编辑/发布/停用/导出）。

**编辑页**：左侧分组导航，右侧条目表格（条款号、原文、后果、关键词、启用、排序）；底部“保存草稿”“发布”；发布弹窗填写变更说明并展示条目数变化。

**版本页**：时间线列表；选择两版查看差异（新增/修改/删除）；历史版本可“恢复为新草稿”。

**任务详情**：覆盖率环形卡片（35/36）、未命中表格（组/条款/理由）、清单外风险数量；右上角显示清单名称与版本。

## 10. 非功能需求

- 性能：清单 ≤300 条；导入 36 条 ≤5s；列表/详情 P95 ≤300ms；任务注入额外耗时 ≤50ms。
- 存储：版本快照单条 ≤1MB；保留全部已发布版本。
- 安全：租户隔离；清单内容仅授权角色可见；审计不含密钥与原文文件正文；导入文件大小 ≤2MB、类型白名单。
- 兼容：v1 结果与旧客户端不受影响；无清单时行为与现状一致。
- 可用性：清单服务不可用时任务创建直接失败（不静默降级），避免产生无口径结果。

## 11. 指标与验收

| 指标 | 口径 | 目标 |
| --- | --- | --- |
| 覆盖率 | covered / total | 试点清单 ≥90% |
| 未命中可解释率 | 有理由的 missed / missed | 100% |
| 跨企业隔离 | 不同租户清单互不可见、互不生效 | 100% |
| 版本可追溯 | 历史任务可回查 profile+version | 100% |
| 导入成功率 | 36 条样例一次导入成功 | 100% |
| 契约兼容 | v1 客户端解析 v1.1 结果不报错 | 100% |

验收用例：

- AT-01 导入 `准确率基线-风险36条检查清单.md`，得到 6 组 36 条草稿。
- AT-02 发布 v1 后用同一份招标文件跑任务，覆盖率 ≥33/36，未命中均带理由。
- AT-03 企业 A/B 使用不同清单，任务结果分别按各自版本计算。
- AT-04 发布后修改需新建版本；历史任务仍显示旧版本。
- AT-05 并发发布同一清单仅一个成功，另一个返回冲突。
- AT-06 v1 客户端读取 v1.1 结果不受影响；OpenAPI 漂移检查通过。
- AT-07 无启用清单时任务按自由枚举执行，`checklist` 为 null。
- AT-08 审计记录覆盖创建/修改/发布/导入/停用，无敏感字段。

## 12. 里程碑与依赖

| 阶段 | 内容 | 估算 | 依赖 |
| --- | --- | --- | --- |
| M1 | 数据模型 + CRUD/版本/导入导出 API（W4-A1/A2） | 5pd | 无 |
| M2 | 网关注入 + 覆盖计算 + 契约 v1.1 + 提示词 v5（W4-A3） | 3pd | M1 |
| M3 | 工作台页面（W4-A4） | 3pd | M1；inloe-web 仓库与负责人待定 |
| M4 | 评测脚本按覆盖率出指标（W4-A5） | 1.5pd | M2 |

## 13. 风险与开放问题

| 风险/问题 | 影响 | 建议 |
| --- | --- | --- |
| 企业清单维护责任 | 清单陈旧、覆盖率失真 | 企业自审发布；集团只审默认模板清单 |
| 模型逐条判定不稳定 | 覆盖率波动 | 要求证据必填；抽样复核；关键词辅助预匹配（P2） |
| 契约冻结约束 | 改动需评审 | v1.1 additive；旧字段不动；同步 OpenAPI 与回归 |
| 企业清单差异大 | 维护重复 | 复制 + 版本对比；后续支持“继承/覆盖” |
| 询价类适用规则 | 清单选错 | 已按 D1 推荐档落地区间匹配、项目绑定与优先级（W4-A6）；上线前需执行迁移并补配企业区间清单 |
| 清单变更后历史任务 | 口径不一致 | 默认不重评；提供“按新版本重跑”手动入口（P2） |

已确认决策（2026-12-06）：

1. 首发清单定位为“默认模板清单”（集团级），不绑定 BBMG-DSXX 等模板编号；模板编号仅作素材来源。
2. 审核分级：企业清单由本企业审核人自审发布；集团级（默认模板）清单须集团负责人审核发布。
3. 覆盖率阈值：默认 <80% 仅标记“需人工复核”，不阻断审批。
4. 询价类不按品类划分，按报价/预算/最高限价落在清单配置的金额区间适用；W4-A6 已按推荐档实现（5 档、左闭右开、项目指定 > 企业区间 > 默认清单，金额不含税，限价优先于预算、预算优先于报价合计）。

待办：

- W4-A6 上线前置：执行迁移 `20261230_annotation_amount_scope.sql`，部署新版 API 与 inloe-web，并按 5 档配置各企业区间清单。

## 附录

- 清单样例：`docs/准确率基线-风险36条检查清单.md`
- 实测差异：v3 32 条 / v4 41 条 / 人工 36 条（BBMG-DSXX-2026-0012）；v4 其他招标件 41–52 条，自由枚举波动 ±25%
- 相关接口契约：`docs/openapi.json`、`docs/API-变更规则.md`
