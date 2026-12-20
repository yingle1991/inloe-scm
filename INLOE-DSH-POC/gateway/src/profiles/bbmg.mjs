/**
 * BBMG 标书审查数字员工网关侧注册模块（INLOE-DSH-POC 仓库为唯一真源）。
 *
 * 业务服务 bbmg-bid-dsh/app/dsh/profiles.py 与本模块保持契约一致；
 * 不要在业务仓库另存副本，部署到其他网关时从本仓库同步。
 * 设计约束：网关仍是唯一状态机与审批方；本模块只提供 profile 元数据、提示词组装与结果校验，
 * 不调用外部业务工具、不持有业务状态。
 */

export const BBMG_TOOL_ALLOWLIST = Object.freeze(['inloe_result_submit']);

/** taskType / agentProfile 同名的 9 个数字员工（与 bbmg-bid-dsh/app/dsh/profiles.py 保持一致）。 */
export const BBMG_TASK_PROFILES = Object.freeze({
  'bbmg-bid-page-ocr': {
    app: 'pageOcr',
    label: '标书页面文字识别',
    schemaVersion: 'bbmg-bid-page-ocr/v1',
    promptVersion: 'bbmg-bid-page-ocr/prompt-v1',
    requiredLists: ['blocks'],
    requiredStrings: [],
    optionalLists: [],
    optionalDicts: ['page_flags'],
  },
  'bbmg-bid-outline': {
    app: 'outline',
    label: '标书标题树解析',
    schemaVersion: 'bbmg-bid-outline/v1',
    promptVersion: 'bbmg-bid-outline/prompt-v1',
    requiredLists: ['sections'],
    requiredStrings: [],
    optionalLists: [],
    optionalDicts: [],
  },
  'bbmg-bid-classify': {
    app: 'classify',
    label: '标书章节内容判别',
    schemaVersion: 'bbmg-bid-classify/v1',
    promptVersion: 'bbmg-bid-classify/prompt-v1',
    requiredLists: ['results'],
    requiredStrings: [],
    optionalLists: [],
    optionalDicts: [],
  },
  'bbmg-bid-rubric-extract': {
    app: 'rubricExtract',
    label: '招标评分表提取',
    schemaVersion: 'bbmg-bid-rubric-extract/v1',
    promptVersion: 'bbmg-bid-rubric-extract/prompt-v1',
    requiredLists: ['items'],
    requiredStrings: [],
    optionalLists: ['gate_clauses'],
    optionalDicts: [],
  },
  'bbmg-bid-rubric-draft': {
    app: 'rubricDraft',
    label: '评分表起草',
    schemaVersion: 'bbmg-bid-rubric-draft/v1',
    promptVersion: 'bbmg-bid-rubric-draft/prompt-v1',
    requiredLists: ['items'],
    requiredStrings: [],
    optionalLists: [],
    optionalDicts: [],
  },
  'bbmg-bid-req-decompose': {
    app: 'reqDecompose',
    label: '技术需求拆解',
    schemaVersion: 'bbmg-bid-req-decompose/v1',
    promptVersion: 'bbmg-bid-req-decompose/prompt-v1',
    requiredLists: ['points'],
    requiredStrings: [],
    optionalLists: [],
    optionalDicts: [],
  },
  'bbmg-bid-gate-check': {
    app: 'gateCheck',
    label: '门槛条款核查',
    schemaVersion: 'bbmg-bid-gate-check/v1',
    promptVersion: 'bbmg-bid-gate-check/prompt-v1',
    requiredLists: ['results'],
    requiredStrings: [],
    optionalLists: [],
    optionalDicts: [],
  },
  'bbmg-bid-score-item': {
    app: 'scoreItem',
    label: '评分项逐项判分',
    schemaVersion: 'bbmg-bid-score-item/v1',
    promptVersion: 'bbmg-bid-score-item/prompt-v1',
    requiredLists: [],
    requiredStrings: ['verdict'],
    optionalLists: ['evidence_block_ids', 'quotes', 'missing'],
    optionalDicts: [],
  },
  'bbmg-bid-evidence-verify': {
    app: 'evidenceVerify',
    label: '证据引文与印章核验',
    schemaVersion: 'bbmg-bid-evidence-verify/v1',
    promptVersion: 'bbmg-bid-evidence-verify/prompt-v1',
    requiredLists: [],
    requiredStrings: ['verdict'],
    optionalLists: [],
    optionalDicts: [],
  },
});

export const BBMG_AGENT_PROFILES = Object.freeze(Object.keys(BBMG_TASK_PROFILES));

export function isBbmgTaskType(taskType) {
  return typeof taskType === 'string' && Object.prototype.hasOwnProperty.call(BBMG_TASK_PROFILES, taskType);
}

export function isBbmgProfile(agentProfile) {
  return isBbmgTaskType(agentProfile);
}

export function bbmgProfile(taskType) {
  return BBMG_TASK_PROFILES[taskType] ?? null;
}

export function bbmgPromptVersion(taskType) {
  return bbmgProfile(taskType)?.promptVersion ?? null;
}

const COMMON_ENVELOPE =
  '输出必须是一个 JSON 对象信封：{"status":"ok|uncertain|error","data":{...},"issues":[{"code":"...","message":"..."}]}，' +
  '不要输出 Markdown 代码围栏或额外解释；status=error 时在 issues 说明原因。';

/**
 * 组装 BBMG 任务提示词。payloadText 为任务 input.requirements（内联 JSON）或 input.fileIds 首个文件内容。
 * 系统角色提示词以 bid_agent_definition.system_prompt 注册到网关 profile 配置为准，此处做兜底拼接。
 */
export function buildBbmgPrompt({ task, payloadText = '' }) {
  const profile = bbmgProfile(task?.taskType);
  if (!profile) throw new Error(`未知 BBMG taskType: ${task?.taskType}`);
  const req = [];
  if (profile.requiredLists.length) req.push(`必填数组字段：${profile.requiredLists.join('、')}`);
  if (profile.requiredStrings.length) req.push(`必填字符串字段：${profile.requiredStrings.join('、')}`);
  if (profile.optionalLists.length) req.push(`可选数组字段：${profile.optionalLists.join('、')}`);
  if (profile.optionalDicts.length) req.push(`可选对象字段：${profile.optionalDicts.join('、')}`);
  return [
    `你是 BBMG 标书审查数字员工「${profile.label}」（agentProfile=${task.agentProfile}，schemaVersion=${profile.schemaVersion}，promptVersion=${profile.promptVersion}）。`,
    COMMON_ENVELOPE,
    req.length ? `data 字段约束：${req.join('；')}。` : '',
    payloadText ? `以下是本次工作流载荷（contract=bbmg-dsh-workflow/v1，含 parameters 与 outputContract）：\n${payloadText}` : '',
    '请只依据载荷中的资料与 parameters 完成任务，提取事实不得编造；完成后调用 inloe_result_submit 提交上述结果信封，result 传信封序列化后的紧凑 JSON 字符串（不要传嵌套对象）。',
  ].filter(Boolean).join('\n');
}

/** 网关落库前的结构校验（对应业务侧 parse_result_envelope）；不合法时返回错误字符串，合法返回 null。 */
export function validateBbmgEnvelope(taskType, result) {
  const profile = bbmgProfile(taskType);
  if (!profile) return `未知 BBMG taskType: ${taskType}`;
  if (!result || typeof result !== 'object' || Array.isArray(result)) return '结果不是 JSON 对象';
  if (!['ok', 'uncertain', 'error'].includes(result.status)) return `status 非法：${result.status}`;
  if (!('data' in result)) return '缺少 data 字段';
  if (result.status === 'error') return null;
  if (!result.data || typeof result.data !== 'object' || Array.isArray(result.data)) return 'data 必须是对象';
  for (const key of profile.requiredLists) {
    if (!(key in result.data)) return `缺少必填字段 ${key}`;
    if (!Array.isArray(result.data[key])) return `${key} 必须是数组`;
  }
  for (const key of profile.requiredStrings) {
    if (!(key in result.data)) return `缺少必填字段 ${key}`;
    if (typeof result.data[key] !== 'string') return `${key} 必须是字符串`;
  }
  for (const key of profile.optionalLists) {
    if (key in result.data && result.data[key] !== null && !Array.isArray(result.data[key])) {
      return `${key} 必须是数组`;
    }
  }
  for (const key of profile.optionalDicts) {
    if (key in result.data && result.data[key] !== null
        && (typeof result.data[key] !== 'object' || Array.isArray(result.data[key]))) {
      return `${key} 必须是对象`;
    }
  }
  return null;
}
