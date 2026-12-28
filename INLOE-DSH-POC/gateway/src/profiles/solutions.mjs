/**
 * 行业方案数字员工：从 router_agent/solution_templates 迁移的 10 套方案包 + 绑定单一千帆知识库的自定义方案，
 * 在 INLOE-DSH 网关注册为 `sol-<template_id>` 数字员工（taskType 与 agentProfile 同名）。
 *
 * 唯一真源为本仓库 gateway/solutions/**；网关只负责 profile 元数据、提示词组装、
 * 结果信封校验与 mock 联调，不持有业务状态、不调用业务写工具。
 */
import { existsSync, readdirSync, readFileSync, statSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

export const SOLUTION_TOOL_ALLOWLIST = Object.freeze(['inloe_result_submit']);
const SOLUTION_OPTIONAL_TOOLS = Object.freeze([
  'inloe_kb_query',
  'inloe_ledger_query',
  'inloe_data_describe',
  'inloe_data_query',
  'inloe_db_query',
  'inloe_most_notice_query',
]);
const DRILLDOWN_TOOLS = Object.freeze([
  'inloe_ledger_query',
  'inloe_data_describe',
  'inloe_data_query',
  'inloe_db_query',
]);
const KNOWLEDGE_BASE_PROVIDERS = new Set(['qianfan']);
const KNOWLEDGE_BASE_MODES = new Set(['only']);

const SOLUTIONS_ROOT = fileURLToPath(new URL('../../solutions', import.meta.url));
const MAX_KNOWLEDGE_CHARS = 60_000;
const MAX_MATERIAL_CHARS = 60_000;
const TASK_TYPE_PATTERN = /^sol-[a-z0-9-]+$/;
export const DSH_SKILL_NAME_PATTERN = /^[a-z0-9]+(?:-[a-z0-9]+)*$/;

function readJson(filePath) {
  let raw;
  try {
    raw = readFileSync(filePath, 'utf8');
  } catch (err) {
    throw new Error(`行业方案文件不可读：${filePath}（${err.code ?? err.message}）`);
  }
  try {
    return JSON.parse(raw);
  } catch (err) {
    throw new Error(`行业方案 JSON 非法：${filePath}（${err.message}）`);
  }
}

function readOptionalJson(filePath, fallback) {
  return existsSync(filePath) ? readJson(filePath) : fallback;
}

function docTitle(markdown, fallback) {
  const first = markdown.split(/\r?\n/, 1)[0] ?? '';
  const match = first.match(/^#\s+(.+)$/);
  return match ? match[1].trim() : fallback;
}

function parseKnowledgeBase(template, templateId) {
  if (template.knowledge_base == null) return null;
  const raw = template.knowledge_base;
  if (typeof raw !== 'object' || Array.isArray(raw)) {
    throw new Error(`行业方案 knowledge_base 必须是对象：${templateId}`);
  }
  if (!KNOWLEDGE_BASE_PROVIDERS.has(raw.provider)) {
    throw new Error(`行业方案 knowledge_base.provider 不支持：${templateId}/${raw.provider}`);
  }
  if (!KNOWLEDGE_BASE_MODES.has(raw.mode)) {
    throw new Error(`行业方案 knowledge_base.mode 不支持：${templateId}/${raw.mode}`);
  }
  const idsRaw = raw.knowledgebase_ids;
  if (!Array.isArray(idsRaw) || idsRaw.some((id) => typeof id !== 'string' || !id.trim())) {
    throw new Error(`行业方案 knowledge_base.knowledgebase_ids 必须是非空字符串数组：${templateId}`);
  }
  const ids = [...new Set(idsRaw.map((id) => id.trim()))];
  if (ids.length !== 1) {
    throw new Error(`行业方案 knowledge_base.mode=only 时必须且仅能配置 1 个知识库 ID：${templateId}`);
  }
  return Object.freeze({ provider: raw.provider, mode: raw.mode, knowledgebaseIds: Object.freeze(ids) });
}

function parseToolAllowlist(template, templateId, knowledgeBase) {
  const raw = template.tool_allowlist;
  if (raw == null) return Object.freeze([...SOLUTION_TOOL_ALLOWLIST]);
  if (!Array.isArray(raw)) {
    throw new Error(`行业方案 tool_allowlist 必须是数组：${templateId}`);
  }
  const allowed = new Set([...SOLUTION_TOOL_ALLOWLIST, ...SOLUTION_OPTIONAL_TOOLS]);
  const extras = [];
  for (const name of raw) {
    if (typeof name !== 'string' || !allowed.has(name)) {
      throw new Error(`行业方案 tool_allowlist 含不允许的工具：${templateId}/${name}`);
    }
    if (name !== 'inloe_result_submit' && !extras.includes(name)) extras.push(name);
  }
  if ((extras.includes('inloe_kb_query') || DRILLDOWN_TOOLS.some((name) => extras.includes(name)))
      && !knowledgeBase) {
    throw new Error(`行业方案开放知识库/数据库下钻工具前必须绑定 knowledge_base：${templateId}`);
  }
  if (DRILLDOWN_TOOLS.some((name) => extras.includes(name)) && !extras.includes('inloe_kb_query')) {
    throw new Error(`行业方案开放数据库下钻工具前必须同时开放 inloe_kb_query（知识库优先）：${templateId}`);
  }
  if (extras.includes('inloe_db_query') && !extras.includes('inloe_ledger_query')) {
    throw new Error(`行业方案开放 inloe_db_query 兜底前必须同时开放 inloe_ledger_query（自有台账优先）：${templateId}`);
  }
  return Object.freeze([...SOLUTION_TOOL_ALLOWLIST, ...extras]);
}

function loadTemplate(dirPath, dirName) {
  const template = readJson(path.join(dirPath, 'template.json'));
  const templateId = template.template_id;
  if (typeof templateId !== 'string' || templateId !== dirName) {
    throw new Error(`行业方案 template_id 与目录不一致：${dirName} != ${templateId}`);
  }
  const taskType = `sol-${templateId.replace(/_/g, '-')}`;
  if (!TASK_TYPE_PATTERN.test(taskType)) {
    throw new Error(`行业方案 taskType 非法：${taskType}`);
  }

  const agentPath = path.join(dirPath, 'agents', 'agent_config.json');
  const agent = readJson(agentPath);
  if (typeof agent.name !== 'string' || typeof agent.role !== 'string') {
    throw new Error(`行业方案缺少智能体名称/角色：${templateId}`);
  }

  const scope = Array.isArray(agent.knowledge_scope) ? agent.knowledge_scope : [];
  const knowledgeBase = parseKnowledgeBase(template, templateId);
  const toolAllowlist = parseToolAllowlist(template, templateId, knowledgeBase);
  const knowledgeDocs = scope.map((relPath) => {
    const resolved = path.resolve(dirPath, relPath);
    if (!resolved.startsWith(path.resolve(dirPath) + path.sep)) {
      throw new Error(`行业方案知识文件越界：${templateId} ${relPath}`);
    }
    const content = readFileSync(resolved, 'utf8');
    return {
      path: relPath,
      title: docTitle(content, path.basename(relPath, '.md')),
      content,
    };
  });
  if (knowledgeBase && knowledgeDocs.length > 0) {
    throw new Error(`绑定 knowledge_base 的行业方案不得同时配置本地 knowledge_scope：${templateId}`);
  }

  const skillsDir = path.join(dirPath, 'skills');
  const skillFiles = existsSync(skillsDir)
    ? readdirSync(skillsDir).filter((name) => name.endsWith('.json')).sort()
    : [];
  const seenSkillIds = new Set();
  const seenDshNames = new Set();
  const skills = skillFiles.map((name) => {
    const skill = readJson(path.join(skillsDir, name));
    if (typeof skill.skill_id !== 'string' || typeof skill.name !== 'string') {
      throw new Error(`行业方案 Skill 缺少 skill_id/name：${templateId}/${name}`);
    }
    const dshName = skill.dsh_name;
    if (typeof dshName !== 'string' || !DSH_SKILL_NAME_PATTERN.test(dshName)) {
      throw new Error(`行业方案 Skill 的 dsh_name 非法（需为 kebab-case）：${templateId}/${name}`);
    }
    if (seenSkillIds.has(skill.skill_id)) {
      throw new Error(`行业方案 Skill skill_id 重复：${templateId}/${skill.skill_id}`);
    }
    if (seenDshNames.has(dshName)) {
      throw new Error(`行业方案 Skill dsh_name 重复：${templateId}/${dshName}`);
    }
    seenSkillIds.add(skill.skill_id);
    seenDshNames.add(dshName);
    return {
      skillId: skill.skill_id,
      dshName,
      name: skill.name,
      description: typeof skill.description === 'string' ? skill.description : '',
      instructions: typeof skill.instructions === 'string' && skill.instructions.trim()
        ? skill.instructions
        : undefined,
      inputSchema: skill.input_schema ?? null,
      outputSchema: skill.output_schema ?? null,
      exampleInput: skill.example_input ?? null,
      exampleOutput: skill.example_output ?? null,
      failureMessage: typeof skill.failure_message === 'string' ? skill.failure_message : '',
    };
  });

  const workflow = readJson(path.join(dirPath, 'workflows', 'workflow_main.json'));
  if (!workflow || !Array.isArray(workflow.steps)) {
    throw new Error(`行业方案工作流缺少 steps：${templateId}`);
  }

  const validation = readOptionalJson(path.join(dirPath, 'validation_cases.json'), {});
  const schemaVersion = `${taskType}/v1`;
  const promptVersion = `${taskType}/prompt-v1`;
  const demoQuestions = Array.isArray(template.demo_questions) ? template.demo_questions : [];

  return {
    templateId,
    taskType,
    agentProfile: taskType,
    label: agent.name,
    role: agent.role,
    industry: typeof template.industry === 'string' ? template.industry : '',
    difficulty: typeof template.difficulty === 'string' ? template.difficulty : '',
    version: typeof template.version === 'string' ? template.version : '1.0.0',
    dataPolicy: typeof template.data_policy === 'string' ? template.data_policy : '',
    welcomeMessage: typeof agent.welcome_message === 'string' ? agent.welcome_message : '',
    answerStyle: typeof agent.answer_style === 'string' ? agent.answer_style : '',
    riskBoundary: typeof agent.risk_boundary === 'string' ? agent.risk_boundary : '',
    demoQuestions,
    recommendedQuestions: Array.isArray(agent.recommended_questions)
      ? agent.recommended_questions
      : demoQuestions,
    knowledgeBase,
    toolAllowlist,
    knowledgeDocs,
    skills,
    workflow: {
      workflowId: workflow.workflow_id ?? '',
      name: workflow.name ?? '',
      description: workflow.description ?? '',
      handoffPolicy: workflow.handoff_policy ?? '',
      steps: workflow.steps,
    },
    validation,
    schemaVersion,
    promptVersion,
  };
}

function loadAllTemplates() {
  if (!existsSync(SOLUTIONS_ROOT)) {
    throw new Error(`行业方案目录不存在：${SOLUTIONS_ROOT}`);
  }
  const dirs = readdirSync(SOLUTIONS_ROOT)
    .filter((name) => {
      const full = path.join(SOLUTIONS_ROOT, name);
      return statSync(full).isDirectory() && existsSync(path.join(full, 'template.json'));
    })
    .sort();
  return dirs.map((name) => loadTemplate(path.join(SOLUTIONS_ROOT, name), name));
}

function toProfile(template) {
  return {
    agentProfile: template.agentProfile,
    label: template.label,
    templateId: template.templateId,
    industry: template.industry,
    difficulty: template.difficulty,
    role: template.role,
    description: `${template.role}${template.industry ? `（${template.industry}）` : ''}`,
    schemaVersion: template.schemaVersion,
    promptVersion: template.promptVersion,
    knowledgeBase: template.knowledgeBase
      ? { ...template.knowledgeBase, knowledgebaseIds: [...template.knowledgeBase.knowledgebaseIds] }
      : null,
    demoQuestions: [...template.demoQuestions],
    skills: template.skills.map(({ skillId, dshName, name, description }) => ({
      skillId,
      dshName,
      name,
      description,
    })),
  };
}

const TEMPLATES = loadAllTemplates();

/** taskType / agentProfile 同名的行业方案数字员工表（gateway/solutions 下全部方案）。 */
export const SOLUTION_TASK_PROFILES = Object.freeze(
  Object.fromEntries(
    TEMPLATES.map((template) => [
      template.agentProfile,
      Object.freeze({ ...template, profile: Object.freeze(toProfile(template)) }),
    ]),
  ),
);

export const SOLUTION_AGENT_PROFILES = Object.freeze(Object.keys(SOLUTION_TASK_PROFILES));

export function isSolutionTaskType(taskType) {
  return typeof taskType === 'string'
    && Object.prototype.hasOwnProperty.call(SOLUTION_TASK_PROFILES, taskType);
}

export function isSolutionProfile(agentProfile) {
  return isSolutionTaskType(agentProfile);
}

export function solutionProfile(taskType) {
  return SOLUTION_TASK_PROFILES[taskType] ?? null;
}

export function solutionPromptVersion(taskType) {
  return solutionProfile(taskType)?.promptVersion ?? null;
}

export function solutionToolAllowlist(taskType) {
  const profile = SOLUTION_TASK_PROFILES[taskType];
  return profile ? [...profile.toolAllowlist] : null;
}

export function solutionKnowledgeBase(taskType) {
  return SOLUTION_TASK_PROFILES[taskType]?.knowledgeBase ?? null;
}

export function listSolutionProfiles() {
  return SOLUTION_AGENT_PROFILES.map((profile) => {
    const base = SOLUTION_TASK_PROFILES[profile].profile;
    return {
      ...base,
      knowledgeBase: base.knowledgeBase
        ? { ...base.knowledgeBase, knowledgebaseIds: [...base.knowledgeBase.knowledgebaseIds] }
        : null,
      demoQuestions: [...base.demoQuestions],
      skills: base.skills.map((s) => ({ ...s })),
    };
  });
}

const COMMON_ENVELOPE =
  '结果必须是一个 JSON 对象信封：' +
  '{"status":"ok|uncertain|error","data":{"summary":"字符串","decision":"字符串",' +
  '"next_steps":["字符串"],"risk_notes":["字符串"],"citations":["字符串"]},' +
  '"issues":[{"code":"字符串","message":"字符串"}]}。' +
  'data 必填 summary、decision（字符串）与 next_steps、risk_notes（字符串数组）；' +
  'citations 可选，用于写明引用的知识库标题/文件名、用户材料来源、本体术语/映射/约束/证据编号或数据工具结果来源；' +
  '信息不足、知识库无依据或超出方案范围时 status 用 uncertain，并在 issues 说明；' +
  '不得编造政策编号、合同事实、审批结果或官方结论。' +
  '最终结果必须极度紧凑（超限视为不合格）：summary 与 decision 各不超过 100 字，只保留最关键结论与 3-4 个核心数字；' +
  'next_steps 与 risk_notes 各最多 3 条、每条不超过 30 字；citations 最多 3 条、每条不超过 60 字；issues 最多 2 条。' +
  '禁止在 result 中粘贴台账原始行、HR 查询原始行/候选人长名单、整段检索原文、重复指标或冗长推理过程。';

const HR_TOOL_NAMES = Object.freeze([
  'inloe_hr_ontology_resolve',
  'inloe_hr_ontology_browse',
  'inloe_hr_talent_profile',
  'inloe_hr_talent_recommend',
  'inloe_hr_talent_reserve',
  'inloe_hr_db_tables',
  'inloe_hr_db_describe',
  'inloe_hr_db_query',
]);

const HR_QUERY_PROTOCOL = [
  '本方案采用“知识库优先 + EvoOntology 本体语义解析 + HR 结构化只读下钻 + 只读 SQL 兜底”的分层查询模式，必须严格遵守：',
  '- 知识库优先：本方案注入的 7 篇本地知识文档（员工制度流程、HR 数据口径与约束、EvoOntology 语义问答规程）是唯一业务知识来源；制度流程、政策解释、数据口径与汇总类问题只能依据这些文档回答，不得调用任何 HR 数据工具。禁止调用 inloe_kb_query 或查询其他知识库，禁止使用模型记忆、外部知识编造政策编号、口径或结论。',
  '- 仅在问题需要具体人才明细或统计（员工画像、岗位推荐、后备梯队、组织/学历/职称/技能统计等）时，才可下钻 HR 数据；知识库已有口径或汇总能回答时不得无谓调用数据工具。',
  '- 本体先行：任何 HR 数据下钻前必须先加载 hr-ontology-semantics 并调用 inloe_hr_ontology_resolve；未命中或 coverage_status=partial/unavailable 时先调用 inloe_hr_ontology_browse 用短概念或别名补查后再 resolve，并沿 relations 跟链补全 mappings；不得跳过本体解析猜表名、列名或口径。',
  '- 结构化工具优先：完成本体解析后，人才画像、岗位推荐、后备梯队分别优先调用 inloe_hr_talent_profile、inloe_hr_talent_recommend、inloe_hr_talent_reserve；返回结果必须结合本体 mappings、constraints 与 evidence 解读，severity=block 的约束必须执行并写入 data.risk_notes。',
  '- 只读 SQL 兜底：仅当结构化工具无法覆盖（例如自定义统计、交叉分析、组织/学历/职称/技能分布）或结构化工具返回无匹配/不可用时，才按 mappings 的 table/column/semantic_filter/grain 依次调用 inloe_hr_db_tables → inloe_hr_db_describe → inloe_hr_db_query（单条 SELECT/WITH，最多 200 行，单次问题最多尝试 2 次）；不得用 SQL 替代常规知识库问答，不得跳过结构化工具直接查库。',
  '- 来源分层：回答必须区分“知识库口径/汇总”“本体口径/约束（ontology_v1）”“数据下钻明细（结构化工具或只读 SQL）”，不得把数据结果说成知识库原文，也不得编造未返回的明细、数字或候选人。',
  '- citations 分层标注：知识库依据写文档标题（可附小节，如“07_HR数据口径与约束清单·在职口径”）；本体依据写 ontology_v1 的术语 id、mapping id、constraint id、evidence refs；数据下钻写工具名、关键非敏感参数摘要与关键统计或代表性结果（SQL 下钻另写 mapping id、行数与 possiblyTruncated），不得只写“已查询”。',
  '- 若知识库无依据，或本体解析失败/coverage_status=unavailable，或 HR 工具/桥接不可用、无结果、重名未确认、超出范围时，status 使用 uncertain 并在 issues 说明缺口，不得编造；必要时建议转人工。',
  '- 证据足够后立即调用 inloe_result_submit 提交紧凑 JSON 结果信封，不要重复查询或加载非必要技能；提交成功后只回复“已提交”。',
].join('\n');

const NOTICE_TOOL_PROTOCOL = [
  '本方案不绑定知识库，唯一业务数据来源是公开公示数据中的科技部通知公告通道（inloe_notice_article 中 site_key=most_kjjh 的站点文章，来源为国家科技管理信息系统公共服务平台 https://service.most.gov.cn/kjjh_tztg/ 通知公告栏目，由公开公示定时爬虫抓取写入），必须严格遵守：',
  '- 唯一允许的查询工具是 inloe_most_notice_query（只读）；禁止调用 inloe_kb_query、inloe_kb_list、inloe_db_query 或其他未授权工具，禁止联网抓取，禁止使用模型记忆编造公告标题、发布日期、来源或正文条款。',
  '- 参数：keyword（匹配标题/来源/正文）、source（来源单位关键词，如“科技部”“江苏省科学技术厅”）、dateFrom/dateTo（YYYY-MM-DD）、limit（1..50，默认 10）、offset（默认 0）、includeContent（默认 false 仅返回 240 字摘要）、id（返回该条全文，忽略其他筛选条件）。',
  '- 问“最近/最新”时直接按默认排序（发布日期倒序）取前 5-10 条；问主题时用 1-3 个核心关键词；问地区/单位时用 source；问时间段时转成 dateFrom/dateTo。',
  '- 返回 total、returned、rows（id、title、publishDate、source、excerpt、external、contentLength、url）与 stats（totalAll、latestPublishDate、lastCrawledAt）、schedule（enabled、cron、nextRunAt）；total 大于 returned 时用 offset 翻页或收窄条件。',
  '- 解读正文时按 id 查询全文（单条最多 6000 字，contentTruncated=true 表示截断）；external=true 的条目为外链公告，仅有列表元信息、没有正文，回答时说明并附原文链接。',
  '- 无命中时调整关键词/时间范围最多重试 1-2 次；仍无结果或工具返回 MOST_NOTICE_UNAVAILABLE（公开公示数据未初始化/不可用）时 status 使用 uncertain 并在 issues 说明缺口，不得编造。',
  '- citations 按“《公告标题》发布日期（原文链接）”格式写明依据，最多 3 条、每条不超过 60 字；公告正文未提及的截止时间、金额、联系人等不得猜测。',
  '- 公开公示定时爬取与立即爬取由管理员在“公开公示”页面（路由 /notice-sites）配置，数字员工只读、不能修改数据或配置；用户询问时引导其到该页面操作并说明当前 stats/schedule 状态。',
  '- 证据足够后立即调用 inloe_result_submit 提交紧凑 JSON 结果信封，不要重复查询或粘贴整段公告原文；提交成功后只回复“已提交”。',
].join('\n');

/**
 * 组装行业方案任务提示词：角色/风格/风险边界 + Skills + 工作流 + 知识库全文 + 用户请求与材料 + 结果信封。
 */
export function buildSolutionPrompt({ task, payloadText = '', skills = null }) {
  const template = solutionProfile(task?.taskType);
  if (!template) throw new Error(`未知行业方案 taskType: ${task?.taskType}`);
  const mergedSkills = Array.isArray(skills)
    ? skills
    : template.skills.map((skill) => ({ ...skill, enabled: true }));
  const kb = template.knowledgeBase;
  const hrOntology = !kb && template.skills.some((skill) => skill.dshName === 'hr-ontology-semantics');
  const noticeTools = !kb && template.toolAllowlist.includes('inloe_most_notice_query');
  const ledgerDrilldown = template.toolAllowlist.includes('inloe_ledger_query');
  const datahubDrilldown = template.toolAllowlist.includes('inloe_data_query')
    || template.toolAllowlist.includes('inloe_data_describe');
  const qianfanDrilldown = template.toolAllowlist.includes('inloe_db_query');
  const dbDrilldown = ledgerDrilldown || datahubDrilldown || qianfanDrilldown;
  const toolParts = ['inloe_result_submit（提交结果）', 'inloe_kb_query（仅检索上述唯一绑定知识库）'];
  if (ledgerDrilldown) toolParts.push('inloe_ledger_query（知识库汇总不足时查询自有只读履约台账）');
  if (datahubDrilldown) {
    toolParts.push('inloe_data_describe（查询数据集逻辑字段、指标口径与数据新鲜度）');
    if (template.toolAllowlist.includes('inloe_data_query')) {
      toolParts.push('inloe_data_query（按数据集元数据执行结构化只读查询）');
    }
  }
  if (qianfanDrilldown) toolParts.push('inloe_db_query（自有台账不可用时的可选只读兜底）');
  const localDocsText = template.knowledgeDocs
    .map((doc) => `### ${doc.title}（${doc.path}）\n${doc.content}`)
    .join('\n\n');
  const knowledgeText = kb
    ? [
        `本方案绑定唯一千帆知识库（knowledgebaseId=${kb.knowledgebaseIds.join(',')}，provider=${kb.provider}，mode=${kb.mode}）。该知识库是本次任务唯一业务知识来源${dbDrilldown ? '（常规问答仅使用该知识库；仅在知识库汇总/口径不足时，允许按下方规则下钻绑定的只读经营数据集）' : ''}：`,
        `- 一般问答、经营总览、指标口径、风险解释与管理层汇报，必须先调用 inloe_kb_query 检索该知识库，knowledgebaseIds 固定为 "${kb.knowledgebaseIds.join(',')}"（可省略由运行时自动补全，但不得传入任何其他知识库 ID）。`,
        '- 禁止调用 inloe_kb_list，禁止查询、列举、引用或切换任何其他知识库；不得使用模型记忆、其他方案知识或未在检索结果中出现的数据编造经营数字、指标口径或结论。',
        ...(ledgerDrilldown
          ? [
              '- 仅当用户问题需要具体合同/项目/客户明细、逐条清单、精确筛选、排名等知识库汇总与口径无法回答的内容时，在完成至少一次 inloe_kb_query 后，优先调用 inloe_ledger_query 查询自有只读履约台账；不得用 inloe_ledger_query 替代常规知识库问答，也不得在知识库已能回答时无谓调用。',
              '- inloe_ledger_query 只接受结构化参数（禁止传入 SQL）：company 必填（信息公司|数科）；status 可用逗号传多值（履约中、履约完成、履约延期、履约延期完成、履约未开始、已签署、已解除）；可选 keyword/handler/counterparty/category/signingType/incomeExpenseType/openClosedType/relatedTransaction/minTotalAmount/maxTotalAmount/startDateFrom/startDateTo/endDateFrom/endDateTo/sortBy/sortOrder/limit/offset。返回 total、returned、summary（totalCount、totalAmountSum、receivedAmountSum、paidAmountSum、statusCounts）与 rows 明细；total 大于 returned 时用 offset 翻页或收窄筛选。',
              '- 使用 inloe_ledger_query 的数据库下钻结果回答时，必须区分“知识库汇总/口径”与“自有履约台账数据库下钻明细”，不得编造未返回的明细行或数字；返回空结果或 LEDGER_UNAVAILABLE 时如实说明缺口，状态用 uncertain。',
            ]
          : []),
        ...(datahubDrilldown
          ? [
              '- 仅当用户问题需要具体合同/项目/客户明细、逐条清单、精确筛选、排名等知识库汇总与口径无法回答的内容时，在完成至少一次 inloe_kb_query 后，可先调用 inloe_data_describe 获取数据集逻辑字段与指标，再用 inloe_data_query 按结构化 DSL（dataset/filters/groupBy/metrics/sort/limit/offset，filters 的 op 仅支持 eq/in/contains/gte/lte/between）查询；禁止传入 SQL、物理表名、物理列名或聚合表达式，不得用数据查询替代常规知识库问答。',
              '- inloe_data_query 返回 total、returned、summary、groups、rows 与 freshness；明细字段使用逻辑字段名，空结果或 DATAHUB_UNAVAILABLE/DATAHUB_INVALID/DATAHUB_FORBIDDEN 时如实说明缺口，不得编造未返回的明细行或数字。',
            ]
          : []),
        ...(qianfanDrilldown
          ? [
              '- inloe_db_query 仅作为自有台账的可选兜底：仅在 inloe_ledger_query 返回 LEDGER_UNAVAILABLE、无结果或问题超出结构化台账字段范围时，才可调用 inloe_db_query（自然语言 query 写清公司、查询对象、筛选条件、指标与期间）；不得跳过 inloe_ledger_query 直接使用 inloe_db_query。',
              '- inloe_db_query 返回 answer、events 与 references；回答必须区分“知识库汇总/口径”与“数据库下钻明细”，不得编造未返回的明细行或数字。',
            ]
          : []),
        '- 检索无结果或证据不足时，可更换关键词重试 1-2 次；仍不足时 status 使用 uncertain，并在 issues 说明缺少哪些依据。',
        '- 若 inloe_kb_query 返回服务异常（如 KBCE08、HTTP 5xx、超时），不要用相同条件反复重试；最多更换一次关键词，仍失败则改用台账下钻或直接说明缺口并标记 uncertain。',
        '- 证据足以回答后立即调用 inloe_result_submit 提交结果，不要重复已成功的查询或加载非必要技能；inloe_ledger_query 返回大量 rows 时只提炼 summary 与少量代表性合同编号，不要在最终结果中复述全部明细行。',
        '- citations 使用数据库下钻结果时，必须标注数据库结果来源（如“数据库下钻：自有履约台账 inloe_ledger_contract”或“数据库下钻：qianfan-database-app”）并附关键依据（如合同编号、统计值）；不得只写“数据库查询”。',
        '- citations 必须逐条写明 documentName（文档名）、chunkId 与 position（切片位置），并可附关键原文摘要。',
      ].join('\n')
    : hrOntology
      ? `${HR_QUERY_PROTOCOL}\n\n### 本地知识库文档（知识库优先层）\n\n${localDocsText}`
      : noticeTools
        ? NOTICE_TOOL_PROTOCOL
        : template.knowledgeDocs.length
          ? localDocsText
          : '（本方案未配置知识库）';
  const boundedKnowledgeText = knowledgeText.length > MAX_KNOWLEDGE_CHARS
    ? `${knowledgeText.slice(0, MAX_KNOWLEDGE_CHARS)}\n\n[知识库共 ${knowledgeText.length} 字符，受上下文限制仅注入前 ${MAX_KNOWLEDGE_CHARS} 字符]`
    : knowledgeText;
  const activeSkills = mergedSkills.filter((skill) => skill.enabled !== false);
  const skillsText = activeSkills.length
    ? activeSkills
      .map((skill) => `- ${skill.dshName}（${skill.name}）：${skill.description}`)
      .join('\n')
    : '（本方案当前未启用任何技能，请基于知识库与用户材料回答）';
  const stepsText = template.workflow.steps
    .map((step, index) => `${step.order ?? index + 1}. ${step.name}（${step.type ?? 'task'}）→ ${step.expected_output ?? '结构化结果'}`)
    .join('\n');
  const material = payloadText.length > MAX_MATERIAL_CHARS
    ? `${payloadText.slice(0, MAX_MATERIAL_CHARS)}\n\n[输入材料共 ${payloadText.length} 字符，仅注入前 ${MAX_MATERIAL_CHARS} 字符]`
    : payloadText;
  return [
    `你是 INLOE-DSH 行业方案数字员工「${template.label}」（agentProfile=${task.agentProfile ?? template.agentProfile}，taskId=${task.taskId ?? ''}，template=${template.templateId}@${template.version}，schemaVersion=${template.schemaVersion}，promptVersion=${template.promptVersion}）。`,
    `角色：${template.role}${template.industry ? `；所属行业：${template.industry}` : ''}。`,
    template.answerStyle ? `回答风格：${template.answerStyle}` : '',
    template.riskBoundary ? `风险边界：${template.riskBoundary}` : '',
    kb
      ? (dbDrilldown
        ? `本方案工具白名单：${toolParts.join(' + ')}；其他工具均不可用。`
        : '本方案工具白名单：inloe_result_submit（提交结果）+ inloe_kb_query（仅检索上述唯一绑定知识库）；其他工具均不可用。')
      : hrOntology
        ? `本方案工具白名单：inloe_result_submit（提交结果）+ ${HR_TOOL_NAMES.join(' / ')}（HR 本体语义与只读数据下钻）；其他工具均不可用。`
        : noticeTools
          ? '本方案工具白名单：inloe_result_submit（提交结果）+ inloe_most_notice_query（公开公示科技部通知公告只读检索）；其他工具均不可用。'
          : '',
    `可用技能（已注册到 DSH 的 skill 工具；回答用户问题时必须结合技能：先根据问题判断匹配的技能，再调用 skill 工具加载，name 必须原样使用下列调用名，不要自行猜测或翻译技能名；可调用多个）：\n${skillsText}`,
    `标准工作流「${template.workflow.name}」：\n${stepsText}${template.workflow.handoffPolicy ? `\n交接策略：${template.workflow.handoffPolicy}` : ''}`,
    kb
      ? `以下为本方案绑定的知识库约束（唯一知识来源，必须严格遵守；本地未注入任何其他知识文档）：\n${boundedKnowledgeText}`
      : hrOntology
        ? `以下为本方案的 HR 知识库优先层与分层查询约束（必须严格遵守）：\n${boundedKnowledgeText}`
        : noticeTools
          ? `以下为本方案的数据查询约束（公开公示科技部通知公告 inloe_notice_article 的 most_kjjh 站点，必须严格遵守）：\n${boundedKnowledgeText}`
          : `以下是本方案的知识库资料（回答优先引用；引用时在 citations 写出文档标题；知识库没有明确依据时应说明并提示补充材料或转人工）：\n${boundedKnowledgeText}`,
    `用户请求与材料：\n${material || '（未提供用户请求，请返回 status=uncertain 并说明缺少用户请求）'}`,
    COMMON_ENVELOPE,
    `完成后必须调用 inloe_result_submit 工具提交结果，参数为 {"taskId":"${task.taskId ?? ''}","result":"<上述结果信封的 JSON 字符串>"}；result 必须传紧凑 JSON 字符串（不要 Markdown 代码围栏，不要传嵌套对象）。提交成功后不要复述结果、不要再输出总结或分析，只简短回复“已提交”并立即结束。`,
  ].filter(Boolean).join('\n\n');
}

/** 网关落库前的结果信封校验；不合法返回错误字符串，合法返回 null。 */
export function validateSolutionEnvelope(result) {
  if (!result || typeof result !== 'object' || Array.isArray(result)) return '结果不是 JSON 对象';
  if (!['ok', 'uncertain', 'error'].includes(result.status)) return `status 非法：${result.status}`;
  if (!('data' in result)) return '缺少 data 字段';
  if (!Array.isArray(result.issues)) return '缺少 issues 数组';
  for (const issue of result.issues) {
    if (!issue || typeof issue !== 'object' || Array.isArray(issue)
        || typeof issue.code !== 'string' || typeof issue.message !== 'string') {
      return 'issues 每一项必须包含 code/message 字符串';
    }
  }
  if (result.status === 'error') return null;
  const data = result.data;
  if (!data || typeof data !== 'object' || Array.isArray(data)) return 'data 必须是对象';
  for (const key of ['summary', 'decision']) {
    if (!(key in data)) return `缺少必填字段 ${key}`;
    if (typeof data[key] !== 'string') return `${key} 必须是字符串`;
  }
  for (const key of ['next_steps', 'risk_notes']) {
    if (!(key in data)) return `缺少必填字段 ${key}`;
    if (!Array.isArray(data[key])) return `${key} 必须是数组`;
    if (data[key].some((item) => typeof item !== 'string')) return `${key} 的每一项必须是字符串`;
  }
  if ('citations' in data && data.citations !== null) {
    if (!Array.isArray(data.citations) || data.citations.some((item) => typeof item !== 'string')) {
      return 'citations 必须是字符串数组';
    }
  }
  return null;
}
