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
- `docs/openapi.json`：profiles 响应新增 `family=solution` 及方案元数据字段；`CreateTaskRequest.agentProfile` 枚举同步为全部 25 个数字员工。

### 2.2 模板 → 数字员工映射

| 方案目录 `template_id` | 数字员工 `taskType = agentProfile` | 名称 |
| --- | --- | --- |
| `ecommerce_after_sales_assistant` | `sol-ecommerce-after-sales-assistant` | 电商售后客服助手 |
| `education_course_consultant_assistant` | `sol-education-course-consultant-assistant` | 教育培训课程顾问助手 |
| `finance_tax_compliance_assistant` | `sol-finance-tax-compliance-assistant` | 财税合规助手 |
| `hr_employee_service_assistant` | `sol-hr-employee-service-assistant` | HR 员工服务助手 |
| `legal_contract_assistant` | `sol-legal-contract-assistant` | 企业法律合同审查助手 |
| `manufacturing_quality_assistant` | `sol-manufacturing-quality-assistant` | 制造质量管理助手 |
| `medical_in_hospital_service_assistant` | `sol-medical-in-hospital-service-assistant` | 医疗院内服务助手 |
| `park_government_service_assistant` | `sol-park-government-service-assistant` | 政企园区办事助手 |
| `property_service_assistant` | `sol-property-service-assistant` | 物业服务助手 |
| `sales_enablement_assistant` | `sol-sales-enablement-assistant` | 销售作战助手 |

每个数字员工：`schemaVersion=<taskType>/v1`，`promptVersion=<taskType>/prompt-v1`，工具白名单仅 `inloe_result_submit`（只读问答方案，无业务写工具）。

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

网关 `GET /internal/agent/profiles` 是数字员工能力目录的唯一真源：返回标准 / BBMG 标书审查 / 行业方案（`templateId`、`promptVersion`、行业、Skills、示例问题等），接入方可按分组展示且不重复维护清单。当前仓库未包含 Inloe 插件侧能力面板实现（此前文档所写 `GET /api/inloe/capabilities` 在代码中不存在），后续接入时由插件服务端代理该网关接口并配置 `INLOE_DSH_GATEWAY_URL`、`INLOE_DSH_TENANT_ID`。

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
