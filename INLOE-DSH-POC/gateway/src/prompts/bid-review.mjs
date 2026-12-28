/**
 * 招标解析数字员工的提示词模板（版本化）。
 * 改动模板必须升版本号，便于审计"某次结果由哪版提示词产生"。
 */
export const PROMPT_VERSION = 'bid-review/v5'

const RESULT_SCHEMA = {
  status: 'succeeded|failed',
  summary: '一句话结论，说明文件是否可解析及主要发现',
  overview: {
    projectName: '',
    tenderer: '',
    budget: '',
    controlPrice: '',
    locations: '',
    scope: '',
    duration: '',
    bidDeadline: '',
    bidBond: '',
    paymentTerms: '',
  },
  qualifications: [
    {
      category: '资质|业绩|人员|信用|其他',
      requirement: '资格条件原文要点',
      mandatory: true,
      disqualifying: false,
      evidence: { section: '条款号/章节', page: '页码，未知留空', quote: '原文短句' },
      confidence: 0.9,
    },
  ],
  scoring: {
    method: '评标方法',
    totalScore: 100,
    priceWeight: 30,
    items: [
      {
        category: '技术标|商务标|价格分等',
        item: '评分项名称',
        maxScore: 10,
        criteria: '评分标准原文要点',
        evidence: { section: '条款号/章节', page: '', quote: '原文短句' },
        confidence: 0.9,
      },
    ],
  },
  keyTerms: [
    {
      term: '投标保证金/工期/质保/付款等',
      value: '条款要点',
      evidence: { section: '条款号/章节', page: '', quote: '原文短句' },
    },
  ],
  risks: [
    {
      type: '废标|资格|合规|合同',
      description: '风险或否决条件',
      consequence: '触发后的后果',
      checklistItemId: '命中清单条目的 ID，清单外风险留空',
      evidence: { section: '条款号/章节', page: '', quote: '原文短句' },
      confidence: 0.9,
    },
  ],
  checklistFindings: [
    {
      itemId: '清单条目 ID，必须原样引用',
      verdict: 'hit|miss|na',
      note: '判定说明；na 时说明为何不适用',
      evidence: { section: '条款号/章节', page: '', quote: '原文短句' },
    },
  ],
  clarifications: [
    {
      question: '需要招标人澄清的问题',
      reason: '原文缺失、矛盾或口径不明之处',
      evidence: { section: '条款号/章节', page: '', quote: '原文短句' },
    },
  ],
}

export function buildBidReviewPrompt({ task, fileId, docText, requirements, checklist }) {
  const parts = [
    `你是招投标文件解析数字员工（任务类型 ${task.taskType}），任务 ID 为 ${task.taskId}。`,
    `用户要求：${requirements}`,
  ]
  if (docText) {
    parts.push(`=== 招标文件 ${fileId} 原文开始 ===\n${docText}\n=== 原文结束 ===`)
    parts.push('请仅依据上述原文作答，不要读取或引用工作区中的其他文件。')
  } else {
    parts.push('未找到上传文件内容，请说明无法分析的原因。')
  }
  const checklistBlock = renderChecklist(checklist)
  if (checklistBlock) parts.push(checklistBlock)

  parts.push(
    '分析目标：把招标文件整理成可复核的业务结果，至少覆盖项目概况、资格条件（含否决项）、评分办法与分值、废标/合规风险、需澄清问题，并为每条结论给出原文定位。',
    '计数口径（与人工标注对齐，必须严格遵守）：',
    '- qualifications：以资格要求章节/前附表的独立编号条目为单位，一个编号输出一条；同一编号内并列的多个证明材料合并概括，不得拆成多条；编号重复的按实际独立条目计。',
    '- scoring.items：按原文给出明确分值的最细给分项（打分点）计数，不得按主题类或表格行合并。',
    '- keyTerms：按带明确取值的独立约定计数；同一约定在多处重复表述只计一条，不同标的（如硬件/软件）各自独立承诺分别计；付款按节点拆（预付款/到货款/验收款/质保金各算一条）；技术参数、资格条件、评分项不计入；无明确取值的（如“质保售后格式自拟”）不计。常见应覆盖：投标有效期、投标保证金金额与退还期限、履约担保、签约期限、分包/转包限制、工期/服务期、验收时限、响应时限（如7×24、到场/修复时长）、质保期、付款比例。',
  )
  if (checklistBlock) {
    parts.push(
      '- risks：以 verdict=hit 的清单条目为主，每个 hit 输出一条 risks（checklistItemId 填对应 ID，consequence 用清单后果或原文后果）；清单外的其他风险可追加，checklistItemId 留空。不得因清单未覆盖而忽略原文明确写出的废标/否决条款。',
      '清单判定（本次任务提供企业标注清单，必须逐条判定）：',
      '- checklistFindings：对清单 items 的每一条输出恰好一条，不得遗漏、不得新增 itemId。',
      '- verdict=hit 表示原文确有对应要求或情形，必须给出 evidence.quote 原文短句。',
      '- verdict=miss 表示原文没有该要求或情形；verdict=na 仅表示该条不适用于本文件类型（例如询价文件没有评分办法），并在 note 说明理由。',
      '- 清单条目只是检查项，不是结论：仍需按原文事实判定，不得为了命中而编造条款。',
    )
  } else {
    parts.push(
      '- risks：按原文条款位置逐条枚举，一条独立触发情形输出一条，不做跨条款语义去重；同一情形在 qualifications 中已有时，risks 中仍按条款各计一条（允许重叠）。应覆盖以下各组：',
      '  a) 《投标文件符合性审查表》每一行；',
      '  b) “投标人不得存在下列情形”/禁止情形条款的每一编号项（利害关系、同一负责人、控股管理关系、代理机构关联、被暂停取消资格、吊销执照、破产清算、重大质量事故、严重违法失信、失信被执行人、行贿犯罪、其他等）；',
      '  c) “否决投标/废标/无效投标/不予受理”条款的每一编号项；',
      '  d) 投标保证金不予退还的每一情形；',
      '  e) 算术错误修正与否决条款的每一编号项；',
      '  f) 拒收/逾期送达/未按要求密封情形、中标后拒签合同或提附加条件、集团黑名单供应商限制等。',
      '  询价或简易文件没有符合性审查表/评标办法时，仍需枚举资格章节中的禁止性情形（黑名单、失信、关联投标、违规转包、材料造假等）与合同类后果条款（保证金、赔偿、清退、解约、保密泄密等），逐条计入 risks。',
    )
  }
  parts.push(
    '事实规则：',
    '- 项目名称、招标人、金额、工期等以原文为准；inloe_project_query 返回的项目信息只用于确认任务上下文，不替代原文。',
    '- 原文未载明的字段留空，不要猜测；金额、分值、期限必须保留原文口径。',
    '- mandatory=true 表示不满足即不合格；disqualifying=true 表示原文明确废标、无效投标或否决。无法判断时 mandatory 留空、disqualifying=false。',
    '- 评分项只收录原文给出明确分值的条目；分项合计应与总分一致，不一致时在 summary 中指出。',
    '- evidence.quote 摘录能支撑结论的原文短句（不超过 80 字），section 填条款号或章节名，page 未知留空。',
    '- confidence 取 0~1；无法从原文核验的结论放入 clarifications，不要编造。',
    '- 若文件是需求草案或缺少评标办法，照实输出已有字段，并在 clarifications 中列出缺失项。',
    '结果结构（result 对象）：',
    JSON.stringify(RESULT_SCHEMA, null, 2),
    '执行步骤：',
    `1. 调用 inloe_project_query 查询项目 ${task.projectId} 确认任务上下文；`,
    '2. 如原文已给出则直接分析，否则调用 inloe_document_parse 解析文件；',
    `3. 分析完成后必须调用一次 inloe_result_submit 提交结果：taskId 传入 ${task.taskId}，result 传上述结构序列化后的紧凑 JSON 字符串（不要传嵌套对象）；`,
    '4. 只提交一次，提交成功后用一句话总结。',
    '兜底：若 inloe_result_submit 不可用，最终回答只输出与 result 相同结构的 JSON，不要加 Markdown 代码块或解释文字。',
  )
  return parts.join('\n\n')
}

// 113 条集团清单约 15k 字符，预算必须能完整注入，否则模型只能对没看到的条目瞎判
const CHECKLIST_PROMPT_BUDGET = (() => {
  const n = Number(process.env.INLOE_CHECKLIST_PROMPT_BUDGET)
  return Number.isInteger(n) && n > 0 ? n : 24000
})()

export function renderChecklist(checklist) {
  const items = checklist?.items ?? []
  if (!items.length) return ''
  const header = [
    `=== 企业标注清单（${checklist.profileId || '未命名'}${checklist.version ? ` v${checklist.version}` : ''}，共 ${items.length} 条）开始 ===`,
    '条目格式：[itemId] 分组 / 条款：要求（后果）。',
  ]
  const lines = []
  let used = 0
  let included = 0
  for (const item of items) {
    const line = `- [${item.itemId}] ${item.group}${item.clause ? ` / ${item.clause}` : ''}：${item.content}`
      + (item.consequence ? `（后果：${item.consequence}）` : '')
    if (used + line.length > CHECKLIST_PROMPT_BUDGET) break
    lines.push(line)
    used += line.length
    included += 1
  }
  if (included < items.length) {
    lines.push(`- 另有 ${items.length - included} 条因长度限制未展示；这些条目仍需在 checklistFindings 中输出，verdict 至少为 miss 或 na。`)
  }
  return [...header, ...lines, '=== 企业标注清单结束 ==='].join('\n')
}
