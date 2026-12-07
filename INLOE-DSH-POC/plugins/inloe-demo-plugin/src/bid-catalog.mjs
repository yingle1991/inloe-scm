/**
 * 招采域工具目录（B5）：DSH Agent 只加载白名单内的 Java 后端工具。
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

export const BID_DOMAIN_TOOLS = Object.freeze(TOOLS.map((tool) => Object.freeze(tool)))
export const BID_DOMAIN_ALLOWLIST = Object.freeze(BID_DOMAIN_TOOLS.map((tool) => tool.name))
/** 招采文件域编排员工：登记/解析/归口/索引/评判/导出，不含数仓工具。 */
export const BID_REVIEW_ALLOWLIST = Object.freeze(
  BID_DOMAIN_TOOLS.filter((tool) => !tool.name.startsWith('inloe_data_')).map((tool) => tool.name),
)
export const BID_TOOL_LEVELS = Object.freeze(
  Object.fromEntries(BID_DOMAIN_TOOLS.map((tool) => [tool.name, tool.level])),
)
/** 问数数字员工：只读（T1）项目数据 + 招采数仓，共 10 个。 */
export const BID_ASK_ALLOWLIST = Object.freeze(
  BID_DOMAIN_TOOLS.filter((tool) => tool.level === 'T1').map((tool) => tool.name),
)
export const LEGACY_TOOL_ALLOWLIST = Object.freeze([
  'inloe_project_query',
  'inloe_document_parse',
  'inloe_result_submit',
])

export function isBidDomainTool(name) {
  return Object.hasOwn(BID_TOOL_LEVELS, name)
}

export function bidToolLevel(name) {
  return BID_TOOL_LEVELS[name] ?? null
}

export function bidTool(name) {
  return BID_DOMAIN_TOOLS.find((tool) => tool.name === name) ?? null
}
