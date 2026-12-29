# 招标侧采购文件发布前审查 API 契约（W1 定版，2026-12-29）

> 依据：`issuer-review-dev-plan.md` §5.1。前缀 `/api/issuer`，全部走现有鉴权 + 组织范围。
> DTO 定义：`api/src/main/java/com/inloe/poc/issuer/IssuerDtos.java`；骨架：`IssuerReviewController.java`（未接通端点返回 501）。
> 前端按本契约 mock 并行开发；字段增删须同步改本文与 DTO。

## 通用约定

- 身份：登录令牌，服务端从主体取 tenant/org/role，不信任客户端传入的身份字段。
- 权限点（W4 落地）：`issuer:confirm`（确认闸门）、`issuer:rule-admin`（规则库写）、`issuer:audit-read`（轨迹只读）。角色映射：经办=SUBMITTER、审核人=APPROVER、合规审计=ANALYST、管理员=ADMIN，供应商不进工作台。
- 分页：`page`（从 1 起，默认 1）、`size`（默认 20，上限 100）；响应 `Page<T> = {items, page, size, total}`。
- 时间：ISO-8601 UTC（`Instant`）。金额：元，`BigDecimal`。比例：小数（0.02 = 2%）。
- 错误体：`{code, message}`。错误码：`NOT_IMPLEMENTED`(501 骨架期)、`VALIDATION_ERROR`(400)、`FORBIDDEN`(403，含不能自批)、`NOT_FOUND`(404)、`CONFLICT`(409，乐观锁/重复发起审查)、`REASON_REQUIRED`(400，驳回/说明保留/启停/作废缺理由)。

## 枚举词表

| 字段 | 取值 |
|---|---|
| review.status | draft / parsing / pending / running / confirming / rectifying / rechecking / done / archived / void |
| run.status | queued / parsing / judging / confirming / done / failed |
| rule.riskLevel | fatal 致命 / serious 严重 / general 一般 / advice 建议 |
| rule.judgeType | A 硬规则 / B 语义提示 / C 外部数据预警 |
| checkpoint.executorType | keyword / numeric / date_interval / completeness / score_arith / cross_field / semantic / external |
| thresholdKind | legal 法规红线 / experience 经验预警 |
| ruleResult.outcome | hit / pass / na（不适用）/ unjudged（未判定）/ skipped（停用跳过） |
| finding.verdict | violated 硬命中 / suspect 疑似命中 / insufficient 证据不足（复用五档编码，标签招标侧独立） |
| finding.disposition | blocker 阻断发布（提示）/ must_fix 发布前必改 / fix_advice 提示整改 / optimize 建议优化（等级×确定性二维映射，经验阈值不进 blocker） |
| finding.certainty | hard / suspect / warning |
| confirm.action | accept 采纳 / reject 驳回（理由必填）/ keep 说明保留（说明必填） |
| rectifyStatus | pending / partial / done / kept |
| recheckResult | passed 复审通过 / still_hit 仍命中 / invalid 已失效 / pending_manual 待人工确认 |
| fact.sourceKind | metadata 元数据 / rule 规则路 / model 模型路 / manual 人工修正 |

## 接口清单

### 审查任务

| 方法与路径 | 请求 | 响应 | 说明 |
|---|---|---|---|
| POST /reviews | CreateReviewRequest | ReviewView | 建任务+元数据（采购方式/品类/预算为一等事实） |
| GET /reviews?status=&purchaseMethod=&page=&size= | — | Page\<ReviewView\> | 列表/筛选，组织范围内可见 |
| GET /reviews/{id} | — | ReviewView | 详情 |
| POST /reviews/{id}/documents | multipart（接法 W2 定版） | ReviewView | 上传新版本，复用既有上传解析；版本链+1 |
| POST /reviews/{id}/void | VoidReviewRequest{reason 必填} | ReviewView | 作废，轨迹保留不删除 |

### 审查执行

| 方法与路径 | 请求 | 响应 | 说明 |
|---|---|---|---|
| POST /reviews/{id}/runs | StartRunRequest{documentId?, ruleReleaseId?} | RunView | 发起审查/复审；同文件版本+同规则版本重复发起返回 409 提示查看已有 run；复审默认沿用上轮锁定规则版本 |
| GET /runs/{id} | — | RunView（含 coverage 覆盖声明） | 进度轮询 |
| GET /runs/{id}/rule-results | — | RuleResultView[] | 逐条结果（含已查无命中/未判定原因） |
| GET /runs/{id}/facts | — | FactView[] | 抽取事实+置信度+证据引用 |
| PUT /runs/{id}/facts/{field} | CorrectFactRequest{valueText, reason?} | FactView | 修正关键字段：改快照+留痕（原值/修正人），不动原文；修正后前端提示重跑 |

### 命中确认

| 方法与路径 | 请求 | 响应 | 说明 |
|---|---|---|---|
| GET /reviews/{id}/findings?disposition=&status=&ruleId=&page=&size= | — | Page\<FindingView\> | 按处置/状态/规则筛选；驳回项保留展示不消失 |
| POST /findings/{id}/confirm | ConfirmRequest{action, reason?, version?} | FindingView | 不能自批守卫；reject/keep 理由必填；乐观锁防并发确认 |
| POST /findings/batch-confirm | BatchConfirmRequest{findingIds≤20, action, reason?} | FindingView[] | 护栏：仅同规则同判定点，逐条落事件 |
| POST /findings/{id}/rectify | RectifyRequest{rectifyStatus, rectifyDocumentId?, note?} | FindingView | 整改状态跟踪 |
| GET /findings/{id}/events | — | FindingEventView[] | 只追加流水 |

### 复审 diff / 报告导出

| 方法与路径 | 请求 | 响应 | 说明 |
|---|---|---|---|
| GET /reviews/{id}/diff?fromRun=&toRun= | — | DiffView{added, persisting, suspectedFixed, needsManualLink} | 新增/存续/疑似已整改待确认/待人工关联四组 |
| GET /reviews/{id}/report | — | text/html | HTML 报告页+打印样式（P0）；含覆盖声明与「辅助审查、风险提示」声明行 |
| GET /reviews/{id}/report.csv | — | text/csv | 结构化导出 |
| POST /reviews/{id}/exports | ExportRequest{format, purpose?} | ExportView | 登记导出用途，写 issuer_report_export + 审计 |
| GET /reviews/{id}/summary | — | SummaryView | 会签摘要：四级计数/未闭环/整改状态/文件哈希 |

### 规则库

| 方法与路径 | 请求 | 响应 | 说明 |
|---|---|---|---|
| GET /rules?judgeType=&riskLevel=&keyword=&page=&size= | — | Page\<RuleView\> | 列表/筛选 |
| GET /rules/{id} | — | RuleView（含 checkpoints） | 详情 |
| PUT /rules/{id} | UpdateRuleRequest | RuleView | 改草稿（管理员）；不影响已发布快照 |
| POST /rules/{id}/toggle | ToggleRuleRequest{enabled, reason 必填} | RuleView | 启停留痕；致命级停用双人复核开关预埋（待确认⑨） |
| PUT /checkpoints/{id}/threshold | UpdateThresholdRequest{params, basis?, reason?} | RuleView | 阈值配置；legal 类 basis 必填 |
| POST /rule-releases | CreateReleaseRequest{versionNo, changeNote?} | RuleReleaseView | 发布版本：冻结快照+跑样本回归，不过不许发布 |
| GET /rule-releases | — | RuleReleaseView[] | 版本列表 |
| POST /rule-releases/{id}/rollback | — | RuleReleaseView | 以旧快照发新版，不抹历史 |

### 待办（统计 P1）

| 方法与路径 | 请求 | 响应 | 说明 |
|---|---|---|---|
| GET /todos | — | TodoView[] | 我的待确认/待整改/待复审，含超时标记；派生查询不建表 |
| GET /stats/rules、GET /stats/reviews | — | 待 P1 定版 | 驳回率/采纳率/闭环率 |

## 核心对象字段（摘要，以 DTO 为准）

- ReviewView：reviewId, title, projectId, purchaseMethod, category, budgetAmount, ownerUserId, status, currentDocumentId, currentVersionNo, lockedReleaseId, overallConclusion, createdAt, updatedAt
- RunView：runId, reviewId, roundNo, documentId, contentHash, ruleReleaseId, status, coverage{totalRules, enabledRules, disabledRules, byJudgeType, byOutcome, unjudgedReasons}, errorMessage, startedAt, finishedAt
- FindingView：findingId, reviewId, runId, ruleId, checkpointId, ruleName, riskLevel, disposition, judgeType, certainty, thresholdKind, verdict, locator, evidenceQuote, measuredValue, thresholdValue, basis, suggestion, confirmAction/By/At/Reason, rectifyStatus, recheckResult, createdAt
- FactView：fieldName, valueText, valueNum, valueDate, unit, confidence, sourceKind, locator, evidenceQuote, correctedBy, originalValue
- RuleView：ruleId, name, part, dimension, riskLevel, judgeType, applicableMethods, applicableCategories, legalBasis, enterpriseBasis, violationExample, suggestionTemplate, source, enabled, checkpoints[{checkpointId, ruleId, executorType, thresholdKind, params, enabled}]
