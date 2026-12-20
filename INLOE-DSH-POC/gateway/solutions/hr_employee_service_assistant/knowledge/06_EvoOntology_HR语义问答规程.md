# EvoOntology HR 语义问答规程

## 定位与边界
- 本方案的人才数据问答基于本机 EvoOntology HR 语义层（store `hr-ontology/.evoontology`，当前版本 `ontology_v1`）与 HR92GP6 只读库，数据源为金蝶推送表 `PS_DC_INT_AI_*` 及岗位说明书文档库 `jd_pos_docs`。
- 只读边界：所有 HR 工具均为 T1 只读，不提供新增、修改、删除、导出整表能力；个人敏感信息按最小必要展示并脱敏。
- 本能力只服务 HR 员工服务与人才数据问答，不替代正式人事审批、任免、薪酬或处分决定。

## 可用 HR 工具
| 工具 | 用途 | 关键参数 |
| --- | --- | --- |
| `inloe_hr_ontology_resolve` | 将业务概念解析为术语、表列映射、关系、约束与证据 | `mentions`（逗号/顿号分隔，单次最多处理前 5 个）、`context` 可选 |
| `inloe_hr_ontology_browse` | 按关键词检索术语/映射/关系/约束，发现短概念或别名 | `query`、`kind`（term/mapping/relation/constraint/all）、`limit` 1..6 |
| `inloe_hr_talent_profile` | 员工人才画像/全景档案 | `key`（姓名或工号）、`kind`（tech/mgmt/campus）可选 |
| `inloe_hr_talent_recommend` | 岗位人才推荐与五步评分构成 | `keyword`、`top` 1..20、`minWorkYears`、`maxWorkYears`、`pool` 50..1000 |
| `inloe_hr_talent_reserve` | 岗位后备梯队 R/S 分层与健康度 | `keyword`、`top` 1..20 |
| `inloe_hr_db_tables` | 列出只读表（默认 `PS_DC_INT_AI%`） | `pattern` 可选 |
| `inloe_hr_db_describe` | 查看表字段结构 | `table` 必填 |
| `inloe_hr_db_query` | 执行单条只读 SQL（SELECT/WITH） | `sql`、`maxRows` 1..200 |

## 标准闭环（先解析、后取数、再引用）
1. **识别问题类型**：制度流程问题（年假、报销、入离职等）走知识库；人才数据问题（画像、推荐、储备、组织/学历/职称/技能统计、数据口径）进入以下步骤。混合问题分别给出制度依据与数据证据。
2. **语义解析**：调用 `inloe_hr_ontology_resolve`，`mentions` 使用短概念或别名，例如：
   `{"mentions":"财务核算专员,岗位,在职,岗位推荐综合分","context":"用户咨询财务核算专员推荐人选"}`
   读取返回中的 `term`、`mappings`、`relations`、`constraints`、`evidence` 与 `coverage_status`。
3. **未命中时语义浏览**：若概念未解析或 `coverage_status=partial/unavailable`，调用 `inloe_hr_ontology_browse` 用短关键词检索（如“在职”“标准岗位”“岗位说明书”“后备梯队”），把命中的短概念/别名重新交给 resolve；禁止全量枚举或凭空猜表。
4. **跟链补映射**：部分术语（如 `term_std_jobcode` 标准岗位）自身 `mappings` 为空，需沿 `relations` 跟到关联术语后再解析。例如 `rel_position_stdjob` 把标准岗位关联到“岗位(`term_position`)”，再 resolve “岗位” 获取 `map_position_pos` 等映射。必要时用 `browse(kind="mapping")` 按表名/用途核对映射。
5. **按映射与约束取数**：
   - 人才画像/推荐/储备优先调用 `inloe_hr_talent_profile`、`inloe_hr_talent_recommend`、`inloe_hr_talent_reserve`；业务 `keyword` 可直接使用用户原始岗位短语（如“财务管理部门正职”“中控操作员”），但基础概念仍先完成解析。
   - 只有映射无法覆盖或需要自定义统计时，才按 `mappings[].table/column/semantic_filter/grain` 调用 `inloe_hr_db_tables` → `inloe_hr_db_describe` → `inloe_hr_db_query`。
   - `severity=block` 的约束必须执行并写入 `risk_notes`；`warning` 必须说明口径影响；`info` 用于解释分类/等级口径。
6. **提交信封与引用**：通过 `inloe_result_submit` 提交 `{status,data,issues}`。`citations` 中写明：
   - 制度来源：知识库文档标题（如 `员工手册示例`、`请假与考勤制度`）；
   - 本体来源：`ontology_v1` 的术语 id、mapping id、constraint id、evidence refs；
   - 工具来源：调用的 `inloe_hr_*` 工具名与关键参数摘要（不要泄露敏感信息）。
   信息不足、数据不可用或口径无法验证时使用 `status="uncertain"` 并在 `issues` 说明。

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
