# router_agent → INLOE-DSH 迁移说明

> 参考项目：`router_agent`（多租户企业智能体平台，FastAPI + LangGraph + React/Vite/AntD）。
> 迁移原则：对齐 INLOE-DSH 既有边界（网关唯一状态机、数字员工白名单、Java 业务主系统），不重复建设平台，不复制其 `data/`、`.env` 与任何密钥/账号数据。

## 1. router_agent 能力研判

| router_agent 模块 | 能力 | 迁移判断 |
| --- | --- | --- |
| `solution_templates/`（10 套） | 行业助手方案包：智能体配置 + 知识库 + Skills + 工作流 + 推荐问题 + 校验用例 | **本期已迁移**为网关行业方案数字员工（`sol-*`） |
| `routing_contracts.py` | 意图族/模态/副作用级别与路由契约 | 后续参考其契约字段扩展网关 profile（如 `sideEffect`、`modalities`）；本期白名单仅 `inloe_result_submit` 已表达只读边界 |
| `agent_builder.py` / `workflow_runtime.py` | 低代码智能体/工作流编排 | 不直接搬迁；与 INLOE 已有数字员工白名单 + 审批模型冲突，需先做能力对齐再定 |
| `skill_packages.py` / `skill_runtime.py` | Skill 模板库/导入导出/开放 Skill | 已落地网关 + Java + 工作台的 Skill 维护（查看/编辑/启停/恢复默认/自定义新增与删除，持久化到 `inloe_solution_skill`）；内置 Skill 仍以 `gateway/solutions/<template>/skills/*.json` 为真源且不可删除；任务运行时按 `DSH_BUNDLED_SKILL_DIR` 生成 `SKILL.md` 并保留模型侧 `skill` 工具 |
| `rag.py` / `retrieval_orchestration` | 切片、检索、重排、RAG | 不搬迁 Python 检索链路；后续由 Java 侧或独立知识服务承担，网关仍在任务载荷中注入知识范围 |
| `model_config.py` | 多模型/多服务商配置中心 | INLOE 已有模型服务商管理（`inloe_model_provider` / 网关 `modelSettings`），不重复建设 |
| 双后台/租户管理/数据库问答/报表 | 平台管理与数据应用 | 不迁移；INLOE 已有 Java 工作台、租户/组织权限与招采问数（`bid-ask`） |

说明：router_agent 后端约 11 万行，且其 `solution_templates` 在后端尚未接线；按“先迁移可直接消费的方案资产 + 明确分期”的方式落地，避免引入第二套平台与跨语言维护成本。

## 2. 本期已迁移：10 个行业方案数字员工

### 2.1 资产落点（唯一真源）

- `gateway/solutions/<template_id>/`：从 `router_agent/solution_templates/` 迁入的静态方案包（模板元数据、智能体配置、知识库 md、Skills JSON、工作流、推荐问题、校验用例），共 10 套、142 个文件，已扫描确认不含密钥/凭据。
- `gateway/src/profiles/solutions.mjs`：加载并校验模板完整性；导出 `SOLUTION_TASK_PROFILES`、`SOLUTION_AGENT_PROFILES`、`buildSolutionPrompt`、`validateSolutionEnvelope`、`listSolutionProfiles` 等。
- `gateway/src/auth.mjs`：把 10 个 `sol-*` 纳入 `AGENT_PROFILES`、`PROFILE_TOOL_ALLOWLIST`（仅 `inloe_result_submit`）、`assertTaskProfile` 同名成对校验与 `listAgentProfiles`。
- `gateway/src/runtime/dsh.mjs`：真实运行时注入方案提示词（`requirements` 问题 + 最多 5 个附件、单附件 64KB 截断），补齐 `promptVersion`，信封兜底解析。
- `gateway/src/runtime/mock.mjs`：无模型凭据时返回合法最小信封，供联调。
- `gateway/src/server.mjs`：`setResult` 对行业方案任务做信封校验（失败 `GW_RESULT_INVALID`），跳过 tender-analysis 归一化。
- `gateway/test/solution-templates.test.mjs`：10 项测试覆盖注册/配对、模板完整性、能力目录、提示词、信封校验、结果落库、错误码与 mock 全链路。
- `docs/openapi.json`：profiles 响应新增 `family=solution` 及方案元数据字段；`CreateTaskRequest.agentProfile` 枚举同步为全部 26 个数字员工（含 1 套自定义单库经营分析方案，见 2.2.1）。

### 2.2 模板 → 数字员工映射

| 方案目录 `template_id` | 数字员工 `taskType = agentProfile` | 名称 |
| --- | --- | --- |
| `ecommerce_after_sales_assistant` | `sol-ecommerce-after-sales-assistant` | 电商售后客服助手 |
| `education_course_consultant_assistant` | `sol-education-course-consultant-assistant` | 教育培训课程顾问助手 |
| `finance_tax_compliance_assistant` | `sol-finance-tax-compliance-assistant` | 财税合规助手 |
| `hr_employee_service_assistant` | `sol-hr-employee-service-assistant` | HR 员工服务与人才数据助手（知识库优先 + EvoOntology 本体 + 结构化只读下钻） |
| `legal_contract_assistant` | `sol-legal-contract-assistant` | 企业法律合同审查助手 |
| `manufacturing_quality_assistant` | `sol-manufacturing-quality-assistant` | 制造质量管理助手 |
| `medical_in_hospital_service_assistant` | `sol-medical-in-hospital-service-assistant` | 医疗院内服务助手 |
| `park_government_service_assistant` | `sol-park-government-service-assistant` | 政企园区办事助手 |
| `property_service_assistant` | `sol-property-service-assistant` | 物业服务助手 |
| `sales_enablement_assistant` | `sol-sales-enablement-assistant` | 销售作战助手 |

每个数字员工：`schemaVersion=<taskType>/v1`，`promptVersion=<taskType>/prompt-v1`，工具白名单默认仅 `inloe_result_submit`（只读问答方案，无业务写工具）；`sol-hr-employee-service-assistant` 额外放行 HR 只读工具。

HR 方案查询模式（对齐经营分析的“知识库优先 + 数据下钻”并配合本体）：7 篇本地知识文档作为唯一业务知识来源（制度流程、政策口径、数据口径与汇总类问题仅依据知识库回答，不调用数据工具、不查询其他知识库；千帆当前无 HR 知识库，不误绑定其他 KB）；仅具体人才明细/统计才下钻，且必须先 `inloe_hr_ontology_resolve`（未命中/partial 先 `inloe_hr_ontology_browse`）取得本体映射、关系、约束与证据，再优先调用结构化只读工具 `inloe_hr_talent_profile / inloe_hr_talent_recommend / inloe_hr_talent_reserve`；仅结构化工具无法覆盖或需要自定义统计时，才按 mapping 用 `inloe_hr_db_tables/describe/query` 做只读 SQL 兜底（单次问题最多 2 次）。最终回答区分“知识库口径/汇总”“本体口径/约束（ontology_v1）”“数据下钻明细”，citations 分层标注，并提交紧凑结果信封。

### 2.2.1 自定义数字员工：数科/信息公司经理经营分析助手（单一千帆知识库）

| 方案目录 `template_id` | 数字员工 `taskType = agentProfile` | 名称 | 知识来源 | 额外工具 |
| --- | --- | --- | --- | --- |
| `info_company_ops_manager_assistant` | `sol-info-company-ops-manager-assistant` | 数科/信息公司经理经营分析助手 | 仅千帆知识库 `133ce878-2fc0-41ca-925e-5f26cb40b1c9`（`knowledge_base.mode=only`，无本地 `knowledge_scope`），知识库汇总不足时优先下钻履约台账数据集 `ledger_contract`（兼容工具 `inloe_ledger_query`） | `inloe_kb_query`（禁止 `inloe_kb_list`）+ `inloe_ledger_query`（知识库优先，台账兼容下钻）+ `inloe_db_query`（仅在台账不可用/无结果/超范围时可选兜底）；`inloe_data_describe`/`inloe_data_query` 已注册工具目录与范围校验，Phase 1 暂未加入该模板默认白名单 |

- 模板位于 `gateway/solutions/info_company_ops_manager_assistant/`，含 6 个 Skills（`ops-kb-query-protocol`、`ops-db-drilldown`、`ops-dashboard-review`、`ops-metric-definition-qa`、`ops-risk-analysis`、`ops-management-briefing`）、7 步工作流、推荐问题与校验用例。
- 单库约束分四层：模板 `knowledge_base` + `tool_allowlist`；网关 `#toolEnv` 注入 `INLOE_KB_SCOPE_IDS` 并在内部令牌写入 `kbScopeIds`；DSH 插件 `invokeBidTool` 强制 `inloe_kb_query.knowledgebaseIds` 固定为该 ID，并拒绝未绑定知识库范围的任务调用 `inloe_ledger_query`、`inloe_db_query`、`inloe_data_describe`、`inloe_data_query` 以及 `inloe_kb_list` / 视频知识工具；Java `QianfanKnowledgeQueryTool` 按 `BidToolContext.kbScopeIds` 校验、`LedgerQueryTool`/`QianfanAppQueryTool` 与 `BidToolDispatcher` 拒绝无范围令牌调用台账/数据中台/千帆应用工具（台账返回 `BID_TOOL_FORBIDDEN`，数据中台返回 `DATAHUB_FORBIDDEN`），并拒绝带范围令牌调用列表/视频工具。
- 问答策略：一般问答、汇总、指标口径与管理层汇报仅走 `inloe_kb_query` 检索唯一绑定知识库；仅当问题需要具体合同/项目/客户明细、逐条清单、精确筛选、排名等知识库汇总无法回答的内容时，在完成至少一次知识库检索后，由技能 `ops-db-drilldown` 引导优先调用 `inloe_ledger_query`（结构化参数，禁止 SQL；单次任务最多 3 次，不得替代知识库问答）；仅当 `inloe_ledger_query` 返回 `LEDGER_UNAVAILABLE`、无结果或问题超出结构化字段范围时，才可调用 `inloe_db_query` 兜底（最多 1 次）；失败或不足时标注 `status=uncertain`，不得编造明细。两者均为 T1 只读工具，不进入 `bid-ask` / `bid-domain-review` 白名单。
- 自有只读履约台账与轻量数据中台：`db/migrations/20261231_ledger_contract.sql` 与 `db/schema.sql` 创建 `inloe_ledger_contract`；`db/migrations/20261232_datahub.sql` 与 `db/schema.sql` 创建 `dh_dataset`/`dh_dataset_field`/`dh_metric`/`dh_import_job`/`dh_dataset_quality` 并登记 `ledger_contract` 数据集（行级范围 `company`、允许知识库 `133ce878-2fc0-41ca-925e-5f26cb40b1c9`，44 个逻辑字段 + 2 个虚拟检索字段、4 个指标）；`scripts/import-ledger.py` 将信息公司/数科履约统一台账 CSV 幂等 upsert 为该表（本地测试库 1365 + 212 = 1577 行），同一事务登记导入任务、质量校验并刷新 `dh_dataset.row_count`/`freshness_at`。台账与数据中台统一走 `DatasetRegistry → QueryValidator → QueryPlanner（参数化 SQL）→ DatasetConnector（5 秒超时）→ DatahubAuditService`；`inloe_data_describe`/`inloe_data_query` 只接受逻辑元数据与结构化 DSL（拒绝 SQL 与物理表/列名），`inloe_ledger_query` 作为兼容适配器保持旧参数与旧返回结构（`source=inloe-ledger`、`total`、`returned`、`summary` 含 `statusCounts`、`rows`），每次查询写 `DATAHUB_QUERY` 审计（不落筛选值与明细行）；数据库异常或表未初始化返回 503 `LEDGER_UNAVAILABLE`。
- `inloe_db_query` 为可选兜底，走千帆 Agent 应用会话接口（`/api/ai_apaas/v1/app/conversation` 与 `/runs`，基地址复用 `INLOE_QIANFAN_KB_BASE_URL`）：应用需在千帆平台绑定履约台账数据库 `d58e2cdf-dbff-46b4-b307-d719ec9694b5`，并把 AppID 与 APIKey 以 `qianfan-app-id` / `qianfan-app-key` 写入 `inloe-api-secrets`（注入为 `INLOE_QIANFAN_APP_ID` / `INLOE_QIANFAN_APP_KEY`）；未配置时工具返回 503 `QIANFAN_DB_UNAVAILABLE`。应用调用审计写 `QIANFAN_DB_APP_QUERY`（只记 query 长度、事件/引用数与耗时，不落 query/answer 正文）。

### 2.3 调用方式

创建任务（沿用现有内部接口，无需新增路由）：

```http
POST /internal/agent/tasks
x-inloe-tenant: tenant_001
Content-Type: application/json

{
  "tenantId": "tenant_001",
  "projectId": "project_001",
  "taskType": "sol-legal-contract-assistant",
  "agentProfile": "sol-legal-contract-assistant",
  "clientRequestId": "req-sol-001",
  "input": { "requirements": "采购合同约定验收后 90 天付款，有什么风险？" },
  "context": { "approvalRequired": false, "toolAllowlist": ["inloe_result_submit"] }
}
```

也可在 `input.fileIds` 附带已上传材料；`taskType` 与 `agentProfile` 必须同名，错配返回 `GW_TASK_PROFILE_MISMATCH`，越权工具返回 `GW_TOOL_NOT_ALLOWED`。

结果信封（网关落库前校验，`status=error` 时 `data` 可为 null）：

```json
{
  "status": "ok",
  "data": {
    "summary": "已识别关键风险",
    "decision": "建议先补充付款条款与违约责任约定",
    "next_steps": ["补充合同正文", "核对付款节点", "确认违约责任"],
    "risk_notes": ["不替代正式法律意见；重大事项请咨询执业律师"],
    "citations": ["企业常见合同风险清单"]
  },
  "issues": []
}
```

### 2.4 插件复用

网关 `GET /internal/agent/profiles` 是数字员工能力目录的唯一真源：返回标准 / BBMG 标书审查 / 行业方案（`templateId`、`promptVersion`、行业、Skills、示例问题等），接入方可按分组展示且不重复维护清单。Inloe 插件侧（`inloe` 0.5.10）已实现该复用：服务端代理 `GET /api/inloe/capabilities`（需登录），读取 `INLOE_DSH_GATEWAY_URL`、可选 `INLOE_DSH_TENANT_ID`（默认 `tenant_001`）并携带 `x-inloe-tenant` 请求网关；未配置 `INLOE_DSH_GATEWAY_URL` 时返回 `{configured:false,gatewayUrl:null,profiles:[]}` 且不请求网关，网关不可达/非 JSON/缺少 `profiles` 返回 502，网关地址非法返回 500，网关非 2xx 透传状态与错误信息。客户端“数字员工能力”面板按标准数字员工 / BBMG 标书审查 / 行业方案分组展示并支持刷新与失败重试。

### 2.5 Skill 维护与运行时注入

- 运行时：行业方案的 Skill 不删除、不停用；网关按任务租户渲染到临时目录 `<taskId>/<dshName>/SKILL.md`（YAML frontmatter：`name`、`description`），通过子进程环境变量 `DSH_BUNDLED_SKILL_DIR` 注入 DSH；`deploy/cordis.patch.sdk.yml` 保留 `tool-skill` 不关闭。提示词要求模型回答问题时先匹配并调用 `skill` 工具，`name` 必须使用原始 `dshName`，可加载多个 Skill。
- 存储：内置 Skill 真源为 `gateway/solutions/<template_id>/skills/*.json`；租户覆盖与自定义 Skill 存 MySQL `inloe_solution_skill`（迁移 `db/migrations/20261226_solution_skills.sql`，`db/schema.sql` 同步）；合并时停用项不再渲染进任务目录与提示词，但仍在能力目录和维护页显示。
- 网关内部接口（`x-inloe-tenant`、`x-inloe-creator`）：`GET/POST /internal/agent/profiles/{agentProfile}/skills`、`PUT/DELETE /internal/agent/profiles/{agentProfile}/skills/{skillId}`、`POST .../skills/{skillId}/reset`；内置 Skill 删除返回 400 `GW_BUILTIN_SKILL_DELETE_FORBIDDEN`。
- Java 业务接口：`/api/digital-employees/{agentProfile}/skills`（GET 登录可读；POST/PUT/DELETE/reset 仅 ADMIN，非管理员 403，写操作审计 `DIGITAL_EMPLOYEE_SKILL_*`）。
- 工作台：`数字员工 → 行业方案助手详情 → 维护 Skill`（仅管理员可见入口），支持查看内置/自定义/已修改/已停用标记，编辑、停用/启用、恢复默认（内置）、新增/删除（自定义）。

### 2.6 验证

```bash
cd gateway
node --test test/solution-templates.test.mjs    # 10 pass
npm test                                        # 194 pass / 14 skipped / 0 fail
npm run openapi:check                           # 契约回归
```

## 3. 后续分期（未迁）

1. **方案包管理**：Skill 维护（查看/编辑/启停/恢复默认/自定义新增与删除、内置不可删除、租户级持久化与管理员审计）已落地，见 2.5；后续可继续把 `gateway/solutions` 静态目录升级为可导入/导出的方案包 API（参考 router_agent `skill_packages.py` 的 `skill-package.v1` 结构）。
2. **知识与检索**：方案知识库目前全文注入提示词（约 10KB/方案）；知识规模变大后接 Java 侧检索或知识服务，网关只保留 `knowledgeScope` 声明。
3. **路由契约增强**：参考 `routing_contracts.py` 为 profile 增加意图族/模态/副作用级别字段，支持按问题自动推荐数字员工（先做显式路由接口，不改变现有建任务契约）。
4. **业务数据工具**：行业方案若要接数据库查询/报表/HTTP/MCP，须先在网关定义工具目录与审批级别（T1–T4），不允许模型直接调用未登记工具。
5. **方案评测**：利用模板自带 `validation_cases.json`（must_answer / boundary_cases / irrelevant_cases）做离线评测脚本，再接入模型服务商。
