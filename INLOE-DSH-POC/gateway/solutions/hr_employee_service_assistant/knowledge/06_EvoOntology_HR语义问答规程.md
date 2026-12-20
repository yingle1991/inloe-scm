# EvoOntology HR 语义问答规程

## 定位与边界
- 本方案分为两层：**知识库优先层**（本方案 7 篇本地知识文档：员工制度流程、HR 数据口径与约束、本规程）与 **HR 数据下钻层**（本机 EvoOntology HR 语义层 store `hr-ontology/.evoontology`、当前版本 `ontology_v1`，以及 HR92GP6 只读库/本机人才脚本）。
- 制度流程、政策解释、数据口径与汇总说明只依据知识库回答，不调用 HR 数据工具；只有用户需要具体人才明细或统计时才进入数据下钻。
- 数据源为金蝶推送表 `PS_DC_INT_AI_*` 及岗位说明书文档库 `jd_pos_docs`。
- 只读边界：所有 HR 工具均为 T1 只读，不提供新增、修改、删除、导出整表能力；个人敏感信息按最小必要展示并脱敏。
- 本能力只服务 HR 员工服务与人才数据问答，不替代正式人事审批、任免、薪酬或处分决定。

## 分层查询模式（知识库优先 + 本体配合）
1. **知识库优先**：先用本方案 7 篇知识文档回答或确认口径；若知识库已能回答，不得调用 `inloe_hr_talent_*`、`inloe_hr_db_*`，也不得查询其他知识库。
2. **本体语义解析**：需要具体人才明细/统计时，数据下钻前必须先经 `inloe_hr_ontology_resolve`/`inloe_hr_ontology_browse` 解析业务概念，锁定术语、表列映射、关系、约束与证据；不得跳过本体猜表或猜口径。
3. **结构化只读下钻优先**：按本体映射优先调用 `inloe_hr_talent_profile`（人才画像）、`inloe_hr_talent_recommend`（岗位推荐）、`inloe_hr_talent_reserve`（后备梯队）。
4. **只读 SQL 兜底**：仅当结构化工具无法覆盖（如自定义统计、交叉分析、组织/学历/职称/技能分布）或结构化工具无匹配/不可用时，才按 mapping 调用 `inloe_hr_db_tables` → `inloe_hr_db_describe` → `inloe_hr_db_query`（单条 SELECT/WITH，最多 200 行，单次问题最多尝试 2 次）。
5. **来源分层**：回答中分开标注“知识库口径/汇总”“本体口径/约束（ontology_v1）”与“数据下钻明细（结构化工具或只读 SQL）”，不得混为一谈或把数据结果说成知识库原文。

## 可用 HR 工具
| 工具 | 用途 | 关键参数 |
| --- | --- | --- |
| `inloe_hr_ontology_resolve` | 将业务概念解析为术语、表列映射、关系、约束与证据 | `mentions`（逗号/顿号分隔，单次最多处理前 5 个）、`context` 可选 |
| `inloe_hr_ontology_browse` | 按关键词检索术语/映射/关系/约束，发现短概念或别名 | `query`、`kind`（term/mapping/relation/constraint/all）、`limit` 1..6 |
| `inloe_hr_talent_profile` | 员工人才画像/全景档案（结构化下钻，优先） | `key`（姓名或工号）、`kind`（tech/mgmt/campus）可选 |
| `inloe_hr_talent_recommend` | 岗位人才推荐与五步评分构成（结构化下钻，优先） | `keyword`、`top` 1..20、`minWorkYears`、`maxWorkYears`、`pool` 50..1000 |
| `inloe_hr_talent_reserve` | 岗位后备梯队 R/S 分层与健康度（结构化下钻，优先） | `keyword`、`top` 1..20 |
| `inloe_hr_db_tables` | 列出只读表（默认 `PS_DC_INT_AI%`，SQL 兜底） | `pattern` 可选 |
| `inloe_hr_db_describe` | 查看表字段结构（SQL 兜底） | `table` 必填 |
| `inloe_hr_db_query` | 执行单条只读 SQL（SELECT/WITH，SQL 兜底） | `sql`、`maxRows` 1..200 |

## 标准闭环（先判定、再解析、优先结构化取数、最后兜底引用）
1. **识别问题类型**：制度流程问题（年假、报销、入离职等）与数据口径/汇总问题仅依据本方案 7 篇知识文档作答；具体人才数据问题（画像、推荐、储备、组织/学历/职称/技能统计等）进入以下步骤。混合问题分别给出“知识库口径/汇总”与“数据下钻明细”。
2. **语义解析**：调用 `inloe_hr_ontology_resolve`，`mentions` 使用短概念或别名，例如：
   `{"mentions":"财务核算专员,岗位,在职,岗位推荐综合分","context":"用户咨询财务核算专员推荐人选"}`
   读取返回中的 `term`、`mappings`、`relations`、`constraints`、`evidence` 与 `coverage_status`。
3. **未命中时语义浏览**：若概念未解析或 `coverage_status=partial/unavailable`，调用 `inloe_hr_ontology_browse` 用短关键词检索（如“在职”“标准岗位”“岗位说明书”“后备梯队”），把命中的短概念/别名重新交给 resolve；禁止全量枚举或凭空猜表。
4. **跟链补映射**：部分术语（如 `term_std_jobcode` 标准岗位）自身 `mappings` 为空，需沿 `relations` 跟到关联术语后再解析。例如 `rel_position_stdjob` 把标准岗位关联到“岗位(`term_position`)”，再 resolve “岗位” 获取 `map_position_pos` 等映射。必要时用 `browse(kind="mapping")` 按表名/用途核对映射。
5. **按映射与约束取数**：
   - **结构化工具优先**：人才画像/推荐/储备优先调用 `inloe_hr_talent_profile`、`inloe_hr_talent_recommend`、`inloe_hr_talent_reserve`；业务 `keyword` 可直接使用用户原始岗位短语（如“财务管理部门正职”“中控操作员”），但基础概念仍先完成解析。
   - **只读 SQL 兜底**：只有结构化工具无法覆盖或需要自定义统计时，才按 `mappings[].table/column/semantic_filter/grain` 调用 `inloe_hr_db_tables` → `inloe_hr_db_describe` → `inloe_hr_db_query`，单次问题最多尝试 2 次；不得跳过本体或结构化工具直接查库。
   - `severity=block` 的约束必须执行并写入 `risk_notes`；`warning` 必须说明口径影响；`info` 用于解释分类/等级口径。
6. **提交信封与引用**：通过 `inloe_result_submit` 提交紧凑 JSON 结果信封 `{status,data,issues}`。`citations` 按来源分层写明：
   - 知识库来源：文档标题（可附小节，如 `07_HR数据口径与约束清单·在职口径`）；
   - 本体来源：`ontology_v1` 的术语 id、mapping id、constraint id、evidence refs；
   - 数据下钻来源：调用的 `inloe_hr_*` 工具名与关键非敏感参数摘要；`inloe_hr_db_query` 另写 mapping id、行数与 `possiblyTruncated`。
   信息不足、本体无法确认口径、数据不可用或桥接失败时使用 `status="uncertain"` 并在 `issues` 说明。提交成功后只回复“已提交”，不要复述结果。

## 常见未命中与处理
- `在职人员` 可能未直接命中术语，改用短概念 `在职` 可解析到 `term_employment`、`map_employment_job` 与约束 `con_hr_status`。
- `财务管理部门正职`、`中控操作员` 等岗位短语可能不会直接命中术语：
  - 语义解析改用基础概念（`岗位`、`标准岗位`、`在职`、`岗位说明书`）；
  - 人才推荐/储备工具仍可直接使用原始岗位短语作为 `keyword`（工具支持岗位名/标准岗位/岗位分类/岗位编码匹配）。
- 工具返回 `ok:false`、`❌`、超时或桥接不可用时，说明原因并给出下一步（核对工号、改标准岗位名、缩小 top/pool 或转人工），不得编造数据。
- 推荐/储备脚本需要扫描人才池，耗时可能达数十秒；若超时，可减小 `top`/`pool` 或稍后重试。

## 引用了什么就写什么
- 制度问题不得编造政策编号或审批结果。
- 数据问题不得把无记录写成“0 绩效”或“无能力”，应写“无数据/数据不足”。
- 年龄、工龄、司龄可能是快照文本，不得表述为实时数据。
- 涉及个人敏感信息时只输出完成问答所需的最少字段，并做脱敏。
