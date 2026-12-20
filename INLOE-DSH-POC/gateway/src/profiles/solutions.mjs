/**
 * 行业方案数字员工：从 router_agent/solution_templates 迁移的 10 套方案包，
 * 在 INLOE-DSH 网关注册为 `sol-<template_id>` 数字员工（taskType 与 agentProfile 同名）。
 *
 * 唯一真源为本仓库 gateway/solutions/**；网关只负责 profile 元数据、提示词组装、
 * 结果信封校验与 mock 联调，不持有业务状态、不调用业务写工具。
 */
import { existsSync, readdirSync, readFileSync, statSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

export const SOLUTION_TOOL_ALLOWLIST = Object.freeze(['inloe_result_submit']);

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

/** taskType / agentProfile 同名的行业方案数字员工表（gateway/solutions 下 10 套方案）。 */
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

export function listSolutionProfiles() {
  return SOLUTION_AGENT_PROFILES.map((profile) => ({
    ...SOLUTION_TASK_PROFILES[profile].profile,
    demoQuestions: [...SOLUTION_TASK_PROFILES[profile].profile.demoQuestions],
    skills: SOLUTION_TASK_PROFILES[profile].profile.skills.map((s) => ({ ...s })),
  }));
}

const COMMON_ENVELOPE =
  '结果必须是一个 JSON 对象信封：' +
  '{"status":"ok|uncertain|error","data":{"summary":"字符串","decision":"字符串",' +
  '"next_steps":["字符串"],"risk_notes":["字符串"],"citations":["字符串"]},' +
  '"issues":[{"code":"字符串","message":"字符串"}]}。' +
  'data 必填 summary、decision（字符串）与 next_steps、risk_notes（字符串数组）；' +
  'citations 可选，用于写明引用的知识库标题/文件名、用户材料来源、本体术语/映射/约束/证据编号或数据工具结果来源；' +
  '信息不足、知识库无依据或超出方案范围时 status 用 uncertain，并在 issues 说明；' +
  '不得编造政策编号、合同事实、审批结果或官方结论。';

/**
 * 组装行业方案任务提示词：角色/风格/风险边界 + Skills + 工作流 + 知识库全文 + 用户请求与材料 + 结果信封。
 */
export function buildSolutionPrompt({ task, payloadText = '', skills = null }) {
  const template = solutionProfile(task?.taskType);
  if (!template) throw new Error(`未知行业方案 taskType: ${task?.taskType}`);
  const mergedSkills = Array.isArray(skills)
    ? skills
    : template.skills.map((skill) => ({ ...skill, enabled: true }));
  const knowledge = template.knowledgeDocs.length
    ? template.knowledgeDocs
      .map((doc) => `### ${doc.title}（${doc.path}）\n${doc.content}`)
      .join('\n\n')
    : '（本方案未配置知识库）';
  const knowledgeText = knowledge.length > MAX_KNOWLEDGE_CHARS
    ? `${knowledge.slice(0, MAX_KNOWLEDGE_CHARS)}\n\n[知识库共 ${knowledge.length} 字符，受上下文限制仅注入前 ${MAX_KNOWLEDGE_CHARS} 字符]`
    : knowledge;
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
    `可用技能（已注册到 DSH 的 skill 工具；回答用户问题时必须结合技能：先根据问题判断匹配的技能，再调用 skill 工具加载，name 必须原样使用下列调用名，不要自行猜测或翻译技能名；可调用多个）：\n${skillsText}`,
    `标准工作流「${template.workflow.name}」：\n${stepsText}${template.workflow.handoffPolicy ? `\n交接策略：${template.workflow.handoffPolicy}` : ''}`,
    `以下是本方案的知识库资料（回答优先引用；引用时在 citations 写出文档标题；知识库没有明确依据时应说明并提示补充材料或转人工）：\n${knowledgeText}`,
    `用户请求与材料：\n${material || '（未提供用户请求，请返回 status=uncertain 并说明缺少用户请求）'}`,
    COMMON_ENVELOPE,
    `完成后必须调用 inloe_result_submit 工具提交结果，参数为 {"taskId":"${task.taskId ?? ''}","result":<上述结果信封>}；不要输出 Markdown 代码围栏或信封之外的解释。`,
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
