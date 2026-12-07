# 批次 E：招采标书切换与回滚方案

- 版本：v1.0（2026-12-07）
- 范围：INLOE Java 招采域承接 zc-mcp-gateway 标书模块；zc 保留数仓取数、令牌/配额/审计
- 基线：批次 C 已迁移 3 个项目、6 张表、13 个文件/产物；逐项目双跑计数一致
- 原则：先冻结、后切换；zc 源数据不删；任何写切换都必须有可执行的回退路径

## 0. 默认执行口径

以下按推荐档执行，未另行拍板前不改变：

1. **切换方式**：单租户 `tenant_001` 内分两波；先 `金隅集团AI底座项目`，24 小时后再切 `Token采购`、`地产集团全民营销`。
2. **冻结口径**：T0 起 zc 标书模块只读，观察 14 天后下线；观察期内 zc 不再产生新标书写入。
3. **静默窗口**：切换后前 24 小时只读/导出，不新建项目、不重解析、不改条款/结论；导出产物视为可丢弃数据。
4. **回滚回灌**：静默窗口内回滚不需要回灌；超过 24 小时产生写入时，按“zc 侧重算、不搬 Java 块/条款 ID”的规则回灌，需业务确认已复核结论可能需人工重做。
5. **外部客户端**：先盘点；无外部直连则不做兼容层；有则增加 `bid_* → inloe_bid_*` 的临时别名代理后再切。
6. **双跑样本**：3 个存量项目 + 2 份新真实标书；存量计数要求完全一致，新标书条款数偏差不超过 2%，十类中 `mandatory/disqualify` 不得漏项，五档结论逐条可解释。

## 1. 切换前门禁

| 门禁 | 必须满足 | 证据 |
| --- | --- | --- |
| G0 数据 | zc 写入已冻结；最终迁移重跑通过；备份可恢复 | 迁移报告、行数比对、备份校验 |
| G1 配置 | 网关只签发 `inloe_bid_*`；新旧工具名无残留；密钥一致 | 工具 schema、任务白名单审计 |
| G2 功能 | 332 项测试通过；23 条工具金标、13 条安全用例通过；真实标书 E2E 通过 | 测试报告、审计 `BID_TOOL_INVOKED` |
| G3 运维 | 监控告警、回滚演练、值班人与决策人到位 | 变更单、演练记录 |

### 1.1 已发现的 P0 配置缺口（本地清单已修复）

K8s 网关清单 [gateway.yaml](file:///Users/zhangyingle/self_space/inloe_scm/INLOE-DSH-POC/deploy/k8s/gateway.yaml) 原先没有注入：

- `INLOE_INTERNAL_TOKEN_SECRET`：网关无法签发招采内部令牌，工具会直接报 `GW_INTERNAL_TOKEN_MISSING`；
- `INLOE_BID_API_BASE_URL`：默认 `127.0.0.1:8080` 在 Pod 内不可达，应指向 `http://api:8080`。

修复（2026-12-07）：ConfigMap 增加 `INLOE_BID_API_BASE_URL: http://api:8080`；Deployment 从 Secret `inloe-gateway-secrets` 的 `internal-token-secret` 注入 `INLOE_INTERNAL_TOKEN_SECRET`，并设为必需项（缺失则网关 Pod 拒绝启动）。[README](file:///Users/zhangyingle/self_space/inloe_scm/INLOE-DSH-POC/deploy/k8s/README.md) 与 [secrets.example.yaml](file:///Users/zhangyingle/self_space/inloe_scm/INLOE-DSH-POC/deploy/k8s/secrets.example.yaml) 已同步补键说明。集群侧尚需 apply 并实测 `inloe_bid_project_list`。

### 1.2 任务与工具名盘点

切流前清空在途任务，避免旧 DSH 进程拿着旧白名单继续跑。检查残留旧名：

```sql
SELECT task_id, tenant_id, project_id, state, tool_allowlist
FROM bid_task
WHERE state IN ('CREATED','AUTHORIZED','QUEUED','RUNNING','WAITING_APPROVAL')
  AND CAST(tool_allowlist AS CHAR) REGEXP '"bid_[a-z]';
```

检查任务绑定的项目是否已在 Java：

```sql
SELECT task_id, tenant_id, project_id, state
FROM bid_task
WHERE state IN ('CREATED','AUTHORIZED','QUEUED','RUNNING','WAITING_APPROVAL')
  AND project_id NOT IN (SELECT project_id FROM bid_project);
```

处理原则：在途任务先跑完或取消；历史任务保留原样，工作台跳转按 `migration_id_map` 回查，不批量改写历史数据。

### 1.3 最终迁移重跑

zc 冻结后，用批次 C 脚本再跑一次，吸收冻结前最后写入：

```bash
# 凭据只放环境变量，不写入仓库
node --no-warnings scripts/migrate-bid-history.mjs \
  --source-db /path/to/zc/data/bid/bid.db \
  --tenant tenant_001 \
  --backup-dir /path/to/backup
```

只有报告满足“行数一致、定位回查全过、字段抽样全过、文件与产物下载全过”才允许进入 T0。

## 2. 切换步骤

### T-7 天：准备

1. 盘点 zc 调用方与令牌：哪些客户端/数字员工仍直连 zc 标书工具，登记负责人和停用方式。
2. 确认外部客户端方案：无外部直连则关闭兼容层需求；有则先上线只做转发的 `bid_*` 别名代理。
3. 完成 2 份新标书的 zc/Java 双跑，记录条款数、十类分布、主题矩阵、五档结论与导出关键字段。
4. 完成 K8s 网关两项环境变量注入，滚动重启后验证工具 schema 与一次只读调用。
5. 建议增加 Java 侧招采写开关（默认开，回滚时一键关）；若本次不做，回滚改用网络层拒绝与令牌轮换。
6. 备份 zc 数据库、`files/`、`artifacts/`，做一次恢复抽验。

### T-1 天：冻结

1. 停止 zc 标书写入：停用仍可写标书的 zc 令牌；若令牌无法按工具粒度收敛，直接停用对应客户端令牌。
2. 关闭 zc 上传入口 `POST /bid/v1/files` 与写操作入口；保留只读查询和产物下载给审计核对。
3. 如必须保留 zc MCP 只读，部署临时工具名白名单代理，拒绝以下写工具：
   `bid_project_create`、`bid_document_register`、`bid_document_subject_set`、`bid_document_parse`、`bid_clause_extract`、`bid_clause_update`、`bid_index_build`、`bid_response_check`、`bid_finding_add`、`bid_finding_review`、`bid_export_plan`、`bid_export_report`。
4. 验证冻结：一次写调用应被拒绝，`project_list`/`clause_list` 等只读调用仍可用；zc 审计中出现拒绝记录。
5. 跑最终迁移与门禁检查。

### T0：切换

1. 停止接收新招采任务，等在途任务结束或取消。
2. 部署网关/插件版本：确认提示词、插件目录、任务白名单均为 `inloe_bid_*`。
3. 验证网关注入 `INLOE_BID_API_BASE_URL` 与内部令牌；调用 `inloe_bid_project_list` 应返回迁移项目。
4. 开放第一波项目：仅 `prj_864a635ee2cbe1d9b35d43`（金隅集团AI底座项目）承接新任务。
5. 执行首轮验收：项目详情、文档列表、条款列表、定位回查、导出各一次。
6. 观察 24 小时；无 P0/P1 后开放其余两个项目。

### T+24 小时至 T+14 天：观察

- 每天核对：Java 工具错误率、P95 延迟、MinIO 错误、租户越权事件、审计调用量。
- zc 标书写入调用应持续为 0；出现写入立即按事件处理。
- 观察期结束且业务签收后，下线 zc 标书入口；zc 只保留数仓与平台能力。

## 3. 只读冻结口径

zc 当前没有工具级只读开关，按以下顺序选择，优先级从高到低：

1. **停用写令牌**：停用仍具备标书写能力的客户端令牌，最彻底；代价是该客户端也失去 zc 标书读能力。
2. **入口封禁**：反代/Ingress 拒绝 `POST /bid/v1/files` 和写操作路由；适合还有只读查询诉求的场景。
3. **工具名白名单代理**：在 zc `/mcp` 前拦截上述 12 个写工具，保留读工具；需要多一个临时代理进程。
4. **管理端只读**：zc `/admin/` 标书页只留只读账号，禁止项目/文件/条款写操作。

无论选哪种，都必须用“写调用被拒 + 读调用成功 + 审计留痕”三项验证，而不是只看配置。

## 4. 验收矩阵

### 4.1 双跑基线（已达成）

| 项目 | 文档 | 块 | 条款 | 结论 | 产物 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 金隅集团AI底座项目 | 3 | 925 | 605 | 0 | 4 |
| Token采购 | 1 | 862 | 583 | 0 | 2 |
| 地产集团全民营销 | 3 | 504 | 112 | 79 | 0 |

zc 与 Java 逐项目计数完全一致；切换前后继续以此为基线。

### 4.2 切换验收项

| 类别 | 验收项 | 通过标准 |
| --- | --- | --- |
| 数据 | 六表行数、映射条数 | 与迁移报告一致，无重复 ID |
| 原文 | 定位回查 | 抽样定位可打开，文本与 `source_hash` 一致 |
| 文件 | MinIO 下载 | 文件与产物 sha256 全部一致 |
| 权限 | 租户隔离 | 其他租户令牌不可读写 `tenant_001` 项目 |
| 工具 | 23 个工具 | schema 齐全，T1/T2/T3/T4 权限符合预期 |
| 业务 | 真实标书 | 存量计数一致；2 份新标书条款偏差 ≤ 2%，`mandatory/disqualify` 不漏，五档结论可解释 |
| 审计 | `BID_TOOL_INVOKED` | 每次调用有租户、项目、任务、工具、结果码 |
| 运维 | 监控 | 错误率、延迟、MinIO、冻结写入量均有看板 |

建议门槛：工具错误率 < 1%；只读工具 P95 < 3 秒；导出失败率 < 5%；租户越权 0；zc 标书写入 0。

## 5. 回滚方案

### 5.1 触发条件

| 级别 | 条件 | 动作 |
| --- | --- | --- |
| P0 | 租户数据泄露、数据丢失、迁移归属错误 | 立即回滚，不再观察 |
| P1 | 工具错误率 > 5% 持续 15 分钟；P95 > 10 秒；导出连续失败 > 10%；MinIO 不可用 > 5 分钟 | 决策人批准后回滚 |
| P2 | 单工具缺陷但有替代路径 | 热修复，不回滚 |

回滚决策人：业务负责人 + 研发负责人共同确认；运维执行；安全旁听 P0。

### 5.2 回滚步骤

1. **冻结 Java 写入**：取消在途招采任务并停止新任务；撤下任务白名单中的 `inloe_bid_*` 写工具，或在网络层拒绝网关到 `/internal/bid/tools` 的写工具调用。紧急情况下同步轮换 `INLOE_INTERNAL_TOKEN_SECRET`，让已签发令牌立即失效，再滚动重启网关与 API。
2. **留证**：导出 Java 侧变更清单（项目、文档、条款、结论、产物）和 MinIO 前缀清单，记录回滚时点。
3. **切回 zc**：恢复 zc 写令牌与入口；把客户端/MCP profile 指回 zc；验证 `project_list`、`document_list` 与一次写入。
4. **回灌**（仅静默窗口外发生写入时）：按 5.3 规则处理，记录目标 ID → 新 zc ID 对照。
5. **验证并恢复业务**：六表计数、定位、文件 sha256、租户范围抽查通过后开放写入。
6. **复盘**：保留 Java 只读环境，问题修复后重新走门禁，不直接二次切换。

目标 RTO：静默窗口内 ≤ 30 分钟；需要回灌时 ≤ 4 小时（取决于新增文档数量）。RPO：已提交数据库行不丢；Java 侧人工复核结论可能需要重做，须业务确认。

### 5.3 回灌规则（避免双源分叉）

不把 Java 的块、条款、结论 ID 直接搬回 zc，按“原始文件 + zc 重算”处理：

- 已映射且 Java 只改了元数据的项目/文档：按 `migration_id_map` 找回原 zc id，更新名称、类型、投标人等元数据。
- Java 重解析过的文档：把 MinIO 原文复制回 zc，重新执行 zc 的解析、条款归口、主题索引；不复制 Java 块 ID。
- Java 新建的项目/文档：在 zc 新建 32 位 id，上传原文后重跑解析与归口；记录新旧 ID 对照。
- Java 侧人工复核过的结论：导出结论清单，由业务在 zc 重新确认；不声称自动等价。
- 产物：从 MinIO 复制到 zc `artifacts/` 并补元数据，或在 zc 重新导出；产物不作为审计唯一依据。

这样 zc 回滚后内部 ID 自洽，代价是部分计算结果与人工复核状态需要重做。该规则必须在切换前由业务确认。

### 5.4 回滚演练

切换前在测试租户或 staging 做一次演练：

1. 冻结 zc → Java 新建 1 个项目、1 份文档、1 条结论；
2. 执行回滚与回灌；
3. 校验 zc 可读、可写、定位可打开、文件 sha256 一致；
4. 记录耗时与人工步骤，未通过不得进入生产切换。

## 6. 风险与应对

| 风险 | 影响 | 应对 |
| --- | --- | --- |
| K8s 网关缺内部令牌/Java 地址 | 所有招采工具不可用 | 切换前补 Secret 与环境变量，滚动后实测 |
| 旧任务白名单仍为 `bid_*` | 任务运行中工具未注册 | 先 drain，再部署；历史任务只读 |
| zc 无工具级只读 | 观察期仍可能写入 | 停写令牌优先；必要时白名单代理 |
| 回灌改变 zc ID | 外部引用失效 | 静默窗口内回滚；超窗口按对照表通知 |
| MinIO/MySQL 单点 | 切换后不可用 | 备份、健康检查、容量余量、回滚路径 |
| 租户映射错误 | 越权可见 | 业务确认映射；切换前跑跨租户校验 SQL |

## 7. 变更单检查清单

- [ ] zc 写入冻结已验证，审计留痕
- [ ] 最终迁移报告全绿，备份可恢复
- [ ] K8s 网关注入内部令牌与 `http://api:8080`（清单已补，待集群 apply 与实测）
- [ ] 任务白名单、提示词、插件目录无 `bid_*` 残留
- [ ] 在途任务已清空
- [ ] 双跑计数与抽样回查通过
- [ ] 回滚演练通过，决策人与值班人确认
- [ ] 监控看板与告警已开启
- [ ] 业务确认静默窗口与回灌规则
