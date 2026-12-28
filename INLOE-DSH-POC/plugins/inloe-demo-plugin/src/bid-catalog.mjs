/**
 * Java 内部工具目录（B5 + 千帆知识库 + 视频知识）：DSH Agent 只加载白名单内的 Java 后端工具。
 * 等级沿用 Java BidToolLevel：T1 只读、T2/T3 本地写入、T4 导出产物。
 * 网关侧审批只分两级：T1 直通，其余统一 T3 人工审批。
 */
const TOOLS = [
  {
    name: 'inloe_bid_document_register',
    level: 'T2',
    title: '文档登记',
    description: '登记招采文件类型（tender/addendum/clarify/bid/boq/other）与投标人；bid/boq 必须给出投标人全称。',
    params: 'documentId 或 runtimeFileId 二选一；kind 必填；subject 同名必填',
  },
  {
    name: 'inloe_bid_document_parse',
    level: 'T3',
    title: '文档解析',
    description: '解析已上传文件，生成段落/标题/表格行文本块并回填章节与定位；同文档重解析会整篇替换旧块。',
    params: 'documentId 必填',
  },
  {
    name: 'inloe_bid_document_list',
    level: 'T1',
    title: '文档列表',
    description: '列出项目内招采文件（文件名、类型、投标人、上传与解析状态），可按 kind/subject 过滤。',
    params: 'kind/subject/limit 可选',
  },
  {
    name: 'inloe_bid_clause_extract',
    level: 'T3',
    title: '十类归口',
    description: '对已解析文档跑十类要求归口；低信号条目保留但默认停用，口径不明落待人工复核。',
    params: 'documentId 必填；assist=off|auto（默认 auto）',
  },
  {
    name: 'inloe_bid_clause_list',
    level: 'T1',
    title: '条款清单',
    description: '按十类/主题读取条款，附原文定位与 source_hash；正文超 600 字截断。',
    params: 'category/theme/documentId/includeDisabled/limit 可选',
  },
  {
    name: 'inloe_bid_index_build',
    level: 'T2',
    title: '主题索引',
    description: '给已归口条款打内容主题，与十类交叉成双维矩阵；已人工改判主题的条目不覆盖。',
    params: 'documentId/includeDisabled/limit 可选',
  },
  {
    name: 'inloe_bid_index_matrix',
    level: 'T1',
    title: '双维矩阵',
    description: '读取主题×类别计数与主题汇总；未跑索引时只返回未归类。',
    params: 'enabledOnly 可选（默认 true）',
  },
  {
    name: 'inloe_bid_bidder_detect',
    level: 'T1',
    title: '投标人识别',
    description: '从投标文件封面/落款/资格声明与文件名识别投标人全称，给候选、原文依据与置信度；只读。',
    params: 'documentId/limit 可选',
  },
  {
    name: 'inloe_bid_response_check',
    level: 'T3',
    title: '投标对照评判',
    description: '拿启用招标条款作基准，逐条比对该投标人成套投标文件，落库五档结论（含证据与局限）。',
    params: 'subject 必填；category/keepReviewed/limit 可选',
  },
  {
    name: 'inloe_bid_finding_list',
    level: 'T1',
    title: '结论列表',
    description: '读取评判结论，回填条款编号、标题与正文摘录，并附五档与复核状态汇总。',
    params: 'checkCode/clauseId/verdict/chainId/status/subject/documentId/limit 可选',
  },
  {
    name: 'inloe_bid_export_plan',
    level: 'T4',
    title: '导出分派清单',
    description: '导出 Excel 分派清单（概览/全量分派/类别工作表/双维矩阵），返回 artifactId 与下载路径。',
    params: 'documentId/includeDisabled/limit 可选',
  },
  {
    name: 'inloe_bid_export_report',
    level: 'T4',
    title: '导出解读报告',
    description: '导出 Word 招标文件解读报告，固定声明证据局限，返回 artifactId 与下载路径。',
    params: 'documentId/includeDisabled/limit 可选',
  },
  {
    name: 'inloe_data_supplier_search',
    level: 'T1',
    title: '供应商搜索',
    description: '按名称模糊、编码精确或城市检索供应商；确认全称后再查画像/中标/报价。只读。',
    params: 'keyword/company_code/city/limit 可选',
  },
  {
    name: 'inloe_data_supplier_profile',
    level: 'T1',
    title: '供应商画像',
    description: '单家供应商档案与近一年参与/中标方案数、中标金额（按方案去重）。只读。',
    params: 'supplier_name（精确全称）/company_code 二选一',
  },
  {
    name: 'inloe_data_deal_query',
    level: 'T1',
    title: '中标成交查询',
    description: '中标/定标记录：按供应商、项目、采购单位、采购方式与日期范围筛选。只读。',
    params: 'supplier_name/project_name/company_name/purchase_method_desc/date_from/date_to/limit',
  },
  {
    name: 'inloe_data_quote_query',
    level: 'T1',
    title: '报价参与查询',
    description: '报价/报名记录：参与项目、报价金额与品类；默认仅实际报价。只读。',
    params: '同中标查询 + big_class_name/mid_class_name/small_class_name/is_quote',
  },
  {
    name: 'inloe_data_procurement_summary',
    level: 'T1',
    title: '招采看板汇总',
    description: '集团招采汇总：成交方案数与去重金额、TOP 采购单位/供应商、品类与月度分布。只读。',
    params: 'months（默认 12）/top_n（3..20，默认 10）',
  },
]

/** 千帆知识库内部工具（T1 只读）：复用 /internal/bid/tools 内部通道与任务令牌。 */
const KB_TOOLS = [
  {
    name: 'inloe_kb_list',
    level: 'T1',
    title: '知识库列表',
    description: '列出千帆知识库（ID、名称、描述、创建时间），用于确认可检索的知识库 ID。只读。',
    params: 'projectId/pageNo（默认 1）/pageSize（1..100，默认 10）可选',
  },
  {
    name: 'inloe_kb_query',
    level: 'T1',
    title: '知识库检索',
    description: '按问题/关键词检索千帆知识库切片（RAG），返回来源文档、切片内容、位置与相关度分数。只读。',
    params: 'query 必填；knowledgebaseIds（英文逗号分隔）/type（hybrid 默认|semantic|fulltext）/top（1..10，默认 6）/skip（默认 0）可选',
  },
]

/** 自有只读履约台账查询工具（T1 只读）：经营分析助手优先使用的明细下钻能力，不进入 bid-ask/bid-review 白名单。 */
const LEDGER_TOOLS = [
  {
    name: 'inloe_ledger_query',
    level: 'T1',
    title: '履约台账只读查询',
    description: '经营分析助手优先使用的自有只读履约台账查询：用结构化条件筛选信息公司/数科合同明细，返回总数、汇总指标与明细行；仅当绑定知识库汇总/口径不足时使用。只读。',
    params: 'company 必填（信息公司|数科）；status（逗号多值：履约中|履约完成|履约延期|履约延期完成|履约未开始|已签署|已解除）/keyword/handler/counterparty/category/signingType/incomeExpenseType/openClosedType/relatedTransaction/minTotalAmount/maxTotalAmount/startDateFrom/startDateTo/endDateFrom/endDateTo/sortBy/sortOrder/limit/offset 可选',
  },
]

/** 轻量只读数据中台工具（T1 只读）：仅绑定知识库的行业方案任务可用，由数据集元数据与 allowed_kb_scope_ids 二次授权。 */
const DATAHUB_TOOL_DEFS = [
  {
    name: 'inloe_data_describe',
    level: 'T1',
    title: '数据集语义说明',
    description: '查询数据中台已登记数据集的逻辑字段、类型、枚举、可筛选/排序/分组能力、指标口径与数据新鲜度；查询明细前若不确定字段名先调用本工具。只读。',
    params: 'dataset 必填（数据集编码，如 ledger_contract）',
  },
  {
    name: 'inloe_data_query',
    level: 'T1',
    title: '数据集结构化只读查询',
    description: '按数据集元数据执行结构化只读查询：filters 为 {字段:{op,value}}，op 仅支持 eq/in/contains/gte/lte/between；可选 groupBy、metrics、sort、limit、offset；不支持 SQL、物理表名/列名或表达式。只读。',
    params: 'dataset 必填；filters（{逻辑字段:{op,value}}）/groupBy/metrics/sort/limit（1..100）/offset（0..10000）可选',
  },
]

/** 千帆数据库问答下钻工具（T1 只读）：仅经营分析助手在知识库汇总不足时使用，不进入 bid-ask/bid-review 白名单。 */
const QIANFAN_DB_TOOLS = [
  {
    name: 'inloe_db_query',
    level: 'T1',
    title: '经营明细数据库问答',
    description: '仅当绑定知识库的汇总/口径不足以回答明细问题时调用：通过千帆数据库问答应用下钻只读履约台账，返回 answer、查询事件与 references。只读。',
    params: 'query 必填（写清公司、对象、筛选条件、指标与期间，<=2000字）',
  },
]

/** 视频知识内部工具（T1 只读）：视频资产列表、详情、带时间点检索与多模态问答。 */
const VIDEO_TOOLS = [
  {
    name: 'inloe_video_list',
    level: 'T1',
    title: '视频知识列表',
    description: '列出当前租户可见的视频资产（标题、分类、标签、时长、解析状态与最近作业进度）。只读。',
    params: 'query/category（meeting|training|presentation|other）/status（UPLOADING|QUEUED|PROCESSING|READY|FAILED）/limit（1..100，默认 20）可选',
  },
  {
    name: 'inloe_video_get',
    level: 'T1',
    title: '视频资产详情',
    description: '按 assetId 获取视频详情：解析结论（摘要、章节、决议、行动项、知识点、测验）、带时间戳转写、关键帧 OCR/画面理解与知识切片。只读。',
    params: 'assetId 必填',
  },
  {
    name: 'inloe_video_search',
    level: 'T1',
    title: '视频知识检索',
    description: '在可见视频的切片、转写片段与关键帧 OCR/画面理解中检索，返回 assetId、引用片段与起止时间点（startMs/endMs/startTime）。只读。',
    params: 'query 必填；assetId/limit（1..50，默认 12）可选',
  },
  {
    name: 'inloe_video_qa',
    level: 'T1',
    title: '视频知识问答',
    description: '针对某个视频提问，融合视频切片/转写/关键帧与千帆知识库 RAG 作答，返回回答、引用证据与视频时间点。只读。',
    params: 'query 必填；assetId 必填；topK（1..12，默认 6）/useQianfan（默认 true）可选',
  },
]

/** 招采本体本地工具（T1 只读）：DSH 插件直接读取 gateway/ontology 下的本体 JSON，不经过 Java 代理。 */
const ONTOLOGY_TOOLS = [
  {
    name: 'inloe_ontology_query',
    level: 'T1',
    title: '招采本体检索',
    description: '查询招采领域本体中的术语定义、指标口径、业务约束、数据映射、关系与证据，统一口径后再调用数仓/知识库/项目工具取证。只读。',
    params: 'query 必填（概念/指标/字段/规则关键词，<=200 字）；type（all 默认|term|mapping|constraint|relation|evidence）；limit（1..20，默认 5）可选',
  },
]

/** HR 员工服务数字员工专属工具（T1 只读）：经 Java 代理访问主机 hr-bridge（EvoOntology HR 语义层 + HR 只读库），不进入 bid-ask/bid-review 白名单。 */
const HR_TOOLS = [
  {
    name: 'inloe_hr_ontology_browse',
    level: 'T1',
    title: 'HR本体语义浏览',
    description: '按关键词浏览 EvoOntology HR 语义层中的术语/映射/关系/约束，用于发现短概念或别名；不支持全量枚举，每次最多 6 条。只读。',
    params: 'query 必填（业务概念关键词<=200字）；kind（term 默认|mapping|relation|constraint|all）；limit（1..6，默认 6）可选',
  },
  {
    name: 'inloe_hr_ontology_resolve',
    level: 'T1',
    title: 'HR本体语义解析',
    description: '把 HR 业务概念解析为术语、表列映射、关系、约束与证据；多个概念用逗号/顿号分隔，单次最多处理前 5 个。只读。',
    params: 'mentions 必填（多个概念用逗号/顿号分隔）；context 可选（消歧上下文<=500字）',
  },
  {
    name: 'inloe_hr_talent_profile',
    level: 'T1',
    title: 'HR人才画像',
    description: '按姓名或工号生成员工人才画像/全景档案（任职、岗位、教育、职称、技能、绩效、九宫格、H/B/D、R/S 分层等）。只读。',
    params: 'key 必填（姓名或工号）；kind（tech|mgmt|campus）可选',
  },
  {
    name: 'inloe_hr_talent_recommend',
    level: 'T1',
    title: 'HR岗位人才推荐',
    description: '按岗位名称/标准岗位/岗位编码推荐人选，输出综合评分与五步评分构成；评分口径和数据缺口须结合本体约束说明。只读。',
    params: 'keyword 必填；top（1..20，默认 10）/minWorkYears（0..60）/maxWorkYears（0..60）/pool（50..1000，默认 300）可选',
  },
  {
    name: 'inloe_hr_talent_reserve',
    level: 'T1',
    title: 'HR岗位人才储备',
    description: '按岗位关键词输出后备梯队 R/S 分层、健康度与候选依据。只读。',
    params: 'keyword 必填；top（1..20，默认 10）可选',
  },
  {
    name: 'inloe_hr_db_tables',
    level: 'T1',
    title: 'HR数据库表清单',
    description: '按表名模式列出 HR92GP6 只读库中的表（默认 PS_DC_INT_AI% 推送表，最多 200 张）。只读。',
    params: 'pattern 可选（表名 LIKE 模式，仅字母/数字/下划线/%）',
  },
  {
    name: 'inloe_hr_db_describe',
    level: 'T1',
    title: 'HR数据表结构',
    description: '查看 HR92GP6 指定表的列名、类型、长度与可空；写只读 SQL 前先核对字段。只读。',
    params: 'table 必填（表名，如 PS_DC_INT_AI_PER_Z）',
  },
  {
    name: 'inloe_hr_db_query',
    level: 'T1',
    title: 'HR数据库只读查询',
    description: '对 HR92GP6 只读库执行单条 SELECT/WITH SQL（禁止写操作/多语句/FETCH，默认最多 200 行）。必须先经本体语义解析确定表列口径。只读。',
    params: 'sql 必填（单条只读 SQL<=4000字）；maxRows（1..200，默认 200）可选',
  },
]

/** 科技部通知公告数字员工专属工具（T1 只读）：经 Java 代理查询公开公示数据（most_kjjh 站点）中的科技部通知公告，不进入 bid-ask/bid-review 白名单。 */
const MOST_NOTICE_TOOLS = [
  {
    name: 'inloe_most_notice_query',
    level: 'T1',
    title: '科技部通知公告检索',
    description: '检索公开公示数据中已抓取入库的国家科技部通知公告（标题、发布日期、来源、正文摘要/全文、原文链接），可按关键词、来源单位、发布日期范围筛选并按发布日期倒序返回；传 id 返回单条公告全文。数据来自公开公示科技部通知公告通道（most_kjjh），只读。',
    params: 'id（公告ID，返回全文，忽略其他条件）/keyword（匹配标题、来源或正文）/source（来源单位关键词）/dateFrom（YYYY-MM-DD）/dateTo（YYYY-MM-DD）/limit（1..50，默认 10）/offset（0..10000，默认 0）/includeContent（默认 false 仅摘要）均可选',
  },
]

/** 智能助手扩展只读工具（T1）：企业资料概览与我的任务列表，经 Java 代理按任务创建人身份收口。 */
const ASSISTANT_EXTRA_TOOLS = [
  {
    name: 'inloe_materials_overview',
    level: 'T1',
    title: '企业资料概览',
    description: '读取当前账号所属企业的内部资料清单、解析/知识库映射状态、资质台账与有效期汇总；按租户+当前账号所属企业隔离，只读。',
    params: '无参数',
  },
  {
    name: 'inloe_task_list',
    level: 'T1',
    title: '我的任务列表',
    description: '按当前账号的组织与角色范围读取可见任务（任务 ID、类型、状态、时间、是否待审批）；只读，不返回结果正文。',
    params: 'state（任务状态枚举）/limit（1..20，默认 10）可选',
  },
]

/** 对话式应用工坊专属工具：只注册给 inloe-app-builder，不进入招采/方案/问数白名单。 */
const APP_BUILDER_TOOL_LIST = [
  {
    name: 'inloe_app_list',
    level: 'T1',
    title: '我的应用列表',
    description: '列出当前账号在应用工坊创建的应用（ID、名称、slug、状态、访问方式、当前版本），可按关键词过滤。只读。',
    params: 'keyword 可选',
  },
  {
    name: 'inloe_app_status',
    level: 'T1',
    title: '应用状态详情',
    description: '读取应用详情：名称、访问方式、当前/已部署版本、文件版本列表、运行时状态、访问 URL 与清单。只读。',
    params: 'appId 必填',
  },
  {
    name: 'inloe_app_spec_save',
    level: 'T1',
    title: '保存应用规格',
    description: '创建应用草稿或更新已有应用的规格（名称、描述、访问标识、访问方式）。accessMode 默认 AUTH；用户要求免登录直接访问时传 PUBLIC。',
    params: 'appId 可选；name 新建必填；description/slug/accessMode(AUTH|PUBLIC)/accessRoles/accessUsers 可选',
  },
  {
    name: 'inloe_app_files_write',
    level: 'T2',
    title: '写入应用文件版本',
    description: '写入应用新版本。推荐只传紧凑 blueprint 对象（title、desc、layout、itemLabel、fields、features），由服务端生成完整静态应用（index.html/styles.css/app.js，支持增删改查、localStorage、搜索筛选、统计、CSV 导出）；也可传 files 静态文件数组（需含 index.html）。服务端自动生成 inloe-app.json 清单。',
    params: 'appId 必填；blueprint 对象（推荐，如 {title,layout:"list",itemLabel:"待办",fields:"title:text,done:checkbox,priority:select:高|中|低,due:date",features:"add,edit,delete,search,filter,stats,export"}）或 files 数组二选一；note 可选',
  },
  {
    name: 'inloe_app_preview',
    level: 'T1',
    title: '预览应用',
    description: '检查当前版本是否可预览，返回预览地址、入口 URL、文件大小与清单。不部署。',
    params: 'appId 必填',
  },
  {
    name: 'inloe_app_deploy',
    level: 'T3',
    title: '部署应用',
    description: '把指定版本（默认当前版本）部署到 inloe-apps 容器命名空间，生成独立 Deployment + Service，返回访问 URL 与运行时状态。需要用户审批。',
    params: 'appId 必填；version/accessMode/accessRoles/accessUsers 可选',
  },
  {
    name: 'inloe_app_access_set',
    level: 'T3',
    title: '设置应用访问方式',
    description: '修改应用访问方式：PUBLIC 免登录公开访问；AUTH 需要 Inloe 登录，可进一步限制角色或用户名单。需要用户审批。',
    params: 'appId 必填；accessMode 必填(PUBLIC|AUTH)；accessRoles/accessUsers 可选',
  },
  {
    name: 'inloe_app_rollback',
    level: 'T3',
    title: '回滚应用版本',
    description: '把已部署应用回滚到指定历史版本。需要用户审批。',
    params: 'appId 必填；version 必填',
  },
  {
    name: 'inloe_app_stop',
    level: 'T3',
    title: '停止应用',
    description: '停止应用运行时（副本数缩为 0，访问返回 503），版本与数据保留。需要用户审批。',
    params: 'appId 必填',
  },
  {
    name: 'inloe_app_restart',
    level: 'T3',
    title: '重启应用',
    description: '重新启动已停止或异常的应用（副本数恢复为 1）。需要用户审批。',
    params: 'appId 必填',
  },
  {
    name: 'inloe_app_delete',
    level: 'T3',
    title: '删除应用',
    description: '删除应用及全部容器运行时资源、版本与绑定，不可恢复。需要用户审批。',
    params: 'appId 必填',
  },
]

export const BID_DOMAIN_TOOLS = Object.freeze(TOOLS.map((tool) => Object.freeze(tool)))
export const BID_DOMAIN_ALLOWLIST = Object.freeze(BID_DOMAIN_TOOLS.map((tool) => tool.name))
export const KNOWLEDGE_BASE_TOOLS = Object.freeze(KB_TOOLS.map((tool) => Object.freeze(tool)))
export const KB_ALLOWLIST = Object.freeze(KNOWLEDGE_BASE_TOOLS.map((tool) => tool.name))
export const LEDGER_QUERY_TOOLS = Object.freeze(LEDGER_TOOLS.map((tool) => Object.freeze(tool)))
export const LEDGER_ALLOWLIST = Object.freeze(LEDGER_QUERY_TOOLS.map((tool) => tool.name))
export const DATAHUB_TOOLS = Object.freeze(DATAHUB_TOOL_DEFS.map((tool) => Object.freeze(tool)))
export const DATAHUB_ALLOWLIST = Object.freeze(DATAHUB_TOOLS.map((tool) => tool.name))
export const QIANFAN_DB_QUERY_TOOLS = Object.freeze(QIANFAN_DB_TOOLS.map((tool) => Object.freeze(tool)))
export const QIANFAN_DB_ALLOWLIST = Object.freeze(QIANFAN_DB_QUERY_TOOLS.map((tool) => tool.name))
export const VIDEO_KNOWLEDGE_TOOLS = Object.freeze(VIDEO_TOOLS.map((tool) => Object.freeze(tool)))
export const VIDEO_ALLOWLIST = Object.freeze(VIDEO_KNOWLEDGE_TOOLS.map((tool) => tool.name))
export const INLOE_TOOLS = Object.freeze([
  ...BID_DOMAIN_TOOLS,
  ...KNOWLEDGE_BASE_TOOLS,
  ...VIDEO_KNOWLEDGE_TOOLS,
])
export const PROCUREMENT_ONTOLOGY_TOOLS = Object.freeze(ONTOLOGY_TOOLS.map((tool) => Object.freeze(tool)))
export const PROCUREMENT_ONTOLOGY_ALLOWLIST = Object.freeze(
  PROCUREMENT_ONTOLOGY_TOOLS.map((tool) => tool.name),
)
export const HR_ONTOLOGY_TOOLS = Object.freeze(HR_TOOLS.map((tool) => Object.freeze(tool)))
export const HR_ALLOWLIST = Object.freeze(HR_ONTOLOGY_TOOLS.map((tool) => tool.name))
export const MOST_NOTICE_QUERY_TOOLS = Object.freeze(MOST_NOTICE_TOOLS.map((tool) => Object.freeze(tool)))
export const MOST_NOTICE_ALLOWLIST = Object.freeze(MOST_NOTICE_QUERY_TOOLS.map((tool) => tool.name))
export const ASSISTANT_EXTRA_TOOL_DEFS = Object.freeze(ASSISTANT_EXTRA_TOOLS.map((tool) => Object.freeze(tool)))
export const APP_BUILDER_TOOL_DEFS = Object.freeze(APP_BUILDER_TOOL_LIST.map((tool) => Object.freeze(tool)))
export const APP_BUILDER_ALLOWLIST = Object.freeze(APP_BUILDER_TOOL_DEFS.map((tool) => tool.name))
export const ASSISTANT_EXTRA_ALLOWLIST = Object.freeze(ASSISTANT_EXTRA_TOOL_DEFS.map((tool) => tool.name))
export const MATERIALS_ALLOWLIST = Object.freeze(['inloe_materials_overview'])
export const TASK_ALLOWLIST = Object.freeze(['inloe_task_list'])
const BID_DOMAIN_LEVELS = Object.freeze(
  Object.fromEntries(BID_DOMAIN_TOOLS.map((tool) => [tool.name, tool.level])),
)
export const INLOE_TOOL_LEVELS = Object.freeze(
  Object.fromEntries(
    [...INLOE_TOOLS, ...LEDGER_QUERY_TOOLS, ...DATAHUB_TOOLS, ...QIANFAN_DB_QUERY_TOOLS, ...PROCUREMENT_ONTOLOGY_TOOLS, ...HR_ONTOLOGY_TOOLS, ...MOST_NOTICE_QUERY_TOOLS, ...ASSISTANT_EXTRA_TOOL_DEFS, ...APP_BUILDER_TOOL_DEFS]
      .map((tool) => [tool.name, tool.level]),
  ),
)
/** 兼容旧引用：包含招采域、数仓、千帆知识库、视频知识与招采本体全部工具等级。 */
export const BID_TOOL_LEVELS = INLOE_TOOL_LEVELS
/** 招采文件域编排员工：登记/解析/归口/索引/评判/导出 + 千帆知识库与视频知识检索，不含数仓工具。 */
export const BID_REVIEW_ALLOWLIST = Object.freeze(
  INLOE_TOOLS
    .filter((tool) => !tool.name.startsWith('inloe_data_'))
    .map((tool) => tool.name),
)
/** 问数数字员工：只读（T1）项目数据 + 招采数仓 + 千帆知识库 + 视频知识 + 招采本体 + HR + 企业资料 + 任务，共 27 个。 */
export const BID_ASK_ALLOWLIST = Object.freeze([
  ...INLOE_TOOLS.filter((tool) => tool.level === 'T1').map((tool) => tool.name),
  ...PROCUREMENT_ONTOLOGY_ALLOWLIST,
  ...HR_ALLOWLIST,
  ...ASSISTANT_EXTRA_ALLOWLIST,
])
export const LEGACY_TOOL_ALLOWLIST = Object.freeze([
  'inloe_project_query',
  'inloe_document_parse',
  'inloe_result_submit',
])

export function isBidDomainTool(name) {
  return Object.hasOwn(BID_DOMAIN_LEVELS, name)
}

export function isInloeTool(name) {
  return Object.hasOwn(INLOE_TOOL_LEVELS, name)
}

export function inloeToolLevel(name) {
  return INLOE_TOOL_LEVELS[name] ?? null
}

export function bidToolLevel(name) {
  return INLOE_TOOL_LEVELS[name] ?? null
}

export const ASSISTANT_TOOLS = Object.freeze([
  ...HR_ONTOLOGY_TOOLS,
  ...MOST_NOTICE_QUERY_TOOLS,
  ...ASSISTANT_EXTRA_TOOL_DEFS,
])

export const APP_BUILDER_TOOLS = APP_BUILDER_TOOL_DEFS
export function bidTool(name) {
  return [...INLOE_TOOLS, ...LEDGER_QUERY_TOOLS, ...DATAHUB_TOOLS, ...QIANFAN_DB_QUERY_TOOLS, ...ONTOLOGY_TOOLS, ...ASSISTANT_TOOLS, ...APP_BUILDER_TOOL_DEFS]
    .find((tool) => tool.name === name) ?? null
}
