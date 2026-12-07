# zc 标书能力迁移清单与影响面

日期：2026-12-07
范围：`zc-mcp-gateway` 的招投标域（`zc_gateway/bid/*`、`bid_tools.py`、bid 相关 HTTP/admin 接口）→ INLOE Java（`api/.../bid/*`）。
不在范围：数仓 5 个取数工具（继续由 zc 远程提供）、OpenScribe 医疗工具（与本产品无关）、zc 令牌/配额/审计治理。

## 一、现状结论

| 项 | zc 侧 | INLOE Java 侧 | 状态 |
|---|---|---|---|
| 工具数 | 23 个 `bid_*` | 23 个 `inloe_bid_*`（批次 A 已补 3 个） | 已对齐 |
| 缺的工具 | `bid_project_create`、`bid_project_list`、`bid_project_detail` | 已迁 `inloe_bid_project_create/list/detail` | 已交付 |
| 解析格式 | docx / pdf / xlsx | pdf / docx / xlsx / txt / md | 已对齐（批次 B） |
| 存储 | sqlite 或 MySQL（可配前缀），原文/产物在本机 `files/`、`artifacts/` | MySQL（带 tenant_id）+ MinIO | 形态不同，需迁移 |
| 管理视图 | `/admin/` 内置标书概览、项目全景、产物下载 | 工作台项目页/条款/矩阵/结论/产物 | 基本对齐，运维视图不同 |
| 数据模型 | 6 表，32 位 id，无租户 | 6 主表 + 任务/审计等，26 位 id，强制 tenant_id | 需映射 |

## 二、迁移清单

### A. 项目生命周期（必做，小）
- 新增 3 个工具：`inloe_bid_project_create/list/detail`，复用 `BidProjectRepository` 与工作台查询。
- 补齐 Java 项目字段：`code`、`buyer`、`note`，以及阶段枚举映射（zc：tender/evaluating/awarded/archived；Java：INTEPRET/…）。
- 验收：工具 schema、权限等级（T2/T1/T1）、审计、金标用例；创建后可在工作台看到项目。
- 预估：2–3 人日。
- 交付（2026-12-07）：迁移 `20261215_bid_project_fields.sql` 补齐 `code/buyer/note` 并将阶段统一为 `tender/evaluating/awarded/archived`；新增三工具与 10 项单测；管理员工作台首页增加项目列表切换；本地容器实测创建→列表→详情→工作台可见，审计 `BID_TOOL_INVOKED` 正常。

### B. 解析能力补齐（必做，中）
- 增加 xlsx 解析：一个工作表=一张表，行级 `table_row` 块，保留 `table_index/row_index/cells`；上传白名单同步放开 xlsx。
- 对照 zc 的合并单元格去重、目录页码提取、表格占比判定，补回归样本。
- 验收：同一 xlsx 在 zc 与 Java 解析出的块数/表格行数/定位串一致（允许空白差异），条款抽取结果对齐。
- 预估：3–4 人日。
- 交付（2026-12-07）：直传白名单开放 `spreadsheetml.sheet`；xlsx 取值改为原值读取（日期 `yyyy-MM-dd HH:mm:ss`、百分比/千分位不再带符号、公式取缓存值、布尔 `True/False`），与 openpyxl `data_only` 口径一致；表宽按工作表最大列补齐 cells。同一份双工作表样本（合并单元格/日期/百分比/公式/布尔）zc 与 Java 解析均为 4 块、文本/cells/定位串/统计逐项一致；条款抽取均 1 条 `mandatory`（低信号禁用），标题与定位一致。

### C. 历史数据迁移（必做，大）
对象：project / document / block / clause / finding / artifact 6 表 + 原文文件 + 导出产物。

1. 项目映射：确定 zc 每个项目归属的租户与 Java 项目（zc 无 tenant_id，无法自动推断）。
2. ID 策略：zc 32 位 id 不能直接写入 Java `CHAR(26)`；建议新建映射表保存 `zc_id ↔ inloe_id`，所有外键同步改写。
3. 字段映射：
   - project：`stage`、`status` 枚举转换，补 `code/buyer/note`（若 Java 表不扩列则落备注/丢弃，需拍板）。
   - document：`version` int → `V1.0` 字符串；`stored_name` → MinIO `storage_key`；`status` 枚举转换。
   - clause：`keywords` TEXT → VARCHAR(512)，超长截断需记录；`rule_ref/theme_rule` 长度收敛。
   - finding：`reviewed_at` 由审核动作补写；`confidence` 转 DECIMAL(4,3)。
   - artifact：本机文件 → MinIO，`stored_name` → `storage_key`。
4. 文件迁移：`files/`、`artifacts/` 全量复制到 MinIO，按 sha256 校验；记录缺失清单。
5. 校验：逐表行数、抽样字段 diff、原文可回查、产物可下载、条款→原文定位可打开。
6. 验收脚本可重复执行（幂等），失败可断点续跑；迁移报告留档。
- 预估：5–8 人日（不含业务方确认映射的时间）。
- 交付（2026-12-07）：新增 `migration_id_map`（源表+源 id 幂等映射）与一次性脚本 `scripts/migrate-bid-history.mjs`；POC 将 zc 3 个项目全部归入 `tenant_001` 并生成新项目，zc 32 位 id 映射为 26 位 `prj_/doc_/blk_/clc_/fnd_/art_`。本地实测：6 表行数 3/7/2291/1300/79/6 与源一致，13 个文件/产物上传 MinIO 后 HEAD+回读 sha256 全部通过，10 条定位回查与 28 条字段抽样全部一致，产物 6/6、文件 7/7 可下载；重复执行为更新而非重复插入。报告见 `docs/migrations/bid-history-2026-12-07T08-54-58.json`，迁移前备份在 `/tmp/zc-bid-backup-20261207`（观察期结束前保留）。生产迁移仍需业务方逐项目确认租户/项目归属。

### D. 运维视图与自检（可选，小）
- zc `bid_status` 含“存储后端/目录可写/上传上限”自检；Java 对应工具语义不同。
- zc `/admin/` 的标书概览、项目全景、产物下载，与 Java 工作台功能重叠。
- 建议：不迁移存储自检；管理视图以 Java 工作台为准，切流后 zc 管理端标书页只读保留一个观察期。
- 预估：1–2 人日。

### E. 切换与回滚（必做，中）
- 工具别名/提示词：插件与 `bid-domain-review`、`bid-ask` 提示词中的工具名统一到 `inloe_bid_*`；外部仍用 `bid_*` 的客户端需改接或加兼容层。
- 双跑：同一批真实标书在 zc 与 Java 各跑一遍，对比条款数、十类分布、结论五档、导出内容。
- 切流：Java 为主，zc 标书模块置只读（保留 1–2 周）。
- 回滚：迁移期间 zc 数据不删；Java 出问题可切回 zc，新产生数据按同一映射规则回灌（需提前定规则，否则双写期数据会分叉）。
- 预估：3–4 人日。
- 方案（2026-12-07）：已出 [批次E-切换与回滚方案.md](批次E-切换与回滚方案.md)，明确按项目分波切换、zc 只读冻结的四种落地方式、24 小时静默窗口、P0/P1 回滚触发条件与“zc 侧重算、不搬 Java ID”的回灌规则；同时发现 K8s 网关缺少 `INLOE_INTERNAL_TOKEN_SECRET` 与 `INLOE_BID_API_BASE_URL`，列为切换前 P0 阻塞项。

**合计约 14–21 人日**，不含业务确认与真实标书双跑等待。

## 三、影响面

### 1. 接口与调用方
- 工具名从 `bid_*` 变为 `inloe_bid_*`：gateway profile/提示词、DSH 插件工具目录、金标脚本、外部直连 zc 的客户端都要同步。
- zc 的 `POST /bid/v1/files`、`GET /bid/v1/artifacts/{id}` 与 Java 上传/下载接口不同；如有外部系统直连需给替代地址。
- OpenAPI/工具清单需更新；内部 HMAC 工具通道的 schemaVersion 不变。

### 2. 数据与存储
- zc 标书表无租户，迁移必须人工/规则确定归属；归属错误会直接造成越权可见。
- ID 全量改写：历史链接、审计记录、外部引用（项目 id、文档 id、产物 id）会失效，需要映射表与跳转兼容。
- 原文和导出件从本机目录搬到 MinIO；zc 当前明确提示“跨机共用需另配共享盘”，迁移后这一限制消失。
- 时间字段：zc 为字符串，Java 为 DATETIME(3)；时区按 Asia/Shanghai 统一。
- 字段长度：clause.keywords、rule_ref 等在 Java 更短，超长会截断，需先统计分布。

### 3. 安全与权限
- Java 全链路带 tenant_id，迁移后需逐项目校验租户；zc 原有审计中的对象 id 与 Java 不一致，审计追溯要按映射表关联。
- 工具权限等级沿用 Java：create 为 T2，list/detail 为 T1；审批策略不变。
- 数仓取数仍走 zc 令牌，本次迁移不改变企业数据范围与脱敏口径。

### 4. 部署与运维
- Java 依赖 MySQL + MinIO；迁移窗口需保证对象存储容量与备份。
- zc 继续保留：数仓 5 工具、令牌/配额/审计、`/auth/v1/*`；标书模块只读或下线由拍板决定。
- 监控需新增：迁移失败率、MinIO 校验失败、Java 导出耗时；zc 侧观察标书调用量归零后再下线。
- 备份：迁移前对 zc MySQL/sqlite 与 files/artifacts 做全量备份，保留至观察期结束。

### 5. 测试与验收
- 重跑 B7 基线：23 条金标、13 条安全用例、真实标书 E2E。
- 新增：xlsx 解析对齐、3 个项目工具、迁移后抽样回查、导出文件可比对。
- 验收门槛建议：条款数偏差在约定范围、五档结论一致、原文定位可打开、产物可下载且内容一致。

## 四、需要拍板

1. **租户归属**：存量 zc 项目如何分配到租户/项目？（建议：业务方出映射表，默认全部归 `tenant_001` 仅限 POC）
2. **ID 策略**：保留 zc id 做外部引用、内部换新 id（建议）；还是尝试扩列直接沿用 32 位 id（改动大，不推荐）。
3. **项目字段**：Java 是否扩 `code/buyer/note` 与阶段枚举（建议扩，避免迁移丢信息）。
4. **zc 标书模块归宿**：切流后只读观察 2 周再下线（建议）；还是立即下线。
5. **双写/回灌**：观察期若 zc 仍有写入，是否做回灌？建议先冻结 zc 标书写入，避免双源分叉。
