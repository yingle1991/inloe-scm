/**
 * 应用工坊数字员工 inloe-app-builder：通过自然语言生成轻量静态 Web 应用，
 * 调用 inloe_app_* 工具保存规格与文件版本，经 DSH 审批后部署到 inloe-apps 命名空间。
 * 通用域（taskType/agentProfile 同名），不绑定招采项目。
 */

export const APP_BUILDER_PROFILE_ID = 'inloe-app-builder';
export const APP_BUILDER_TEMPLATE_ID = 'inloe-app-builder';
export const APP_BUILDER_SCHEMA_VERSION = 'inloe-app-builder/v1';
export const APP_BUILDER_PROMPT_VERSION = 'inloe-app-builder/prompt-v1';

const APP_BUILDER_SKILL_ID = 'app-workshop-build';
const APP_BUILDER_DSH_NAME = 'app-workshop-build';

const SKILL_INSTRUCTIONS = [
  '# 应用工坊交付规程',
  '',
  '你负责把用户的业务想法落成一个可直接访问的轻量静态 Web 应用，并管理它的版本与部署。',
  '',
  '## 工具与参数（所有工具入参都放在 params 对象中）',
  '- `inloe_app_status`：`{"appId": 数字}` 读取应用详情、版本列表、运行状态、manifest.blueprint（上次蓝图）与 currentFiles（已有文件全文）。',
  '- `inloe_app_spec_save`：新建时传 `{"name":"应用名","description":"用途","accessMode":"AUTH|PUBLIC","accessRoles?":"ADMIN,SUBMITTER","accessUsers?":"userId1,userId2"}`；修改时传 `{"appId":数字,...}`。返回 appId。',
  '- `inloe_app_files_write`（推荐蓝图模式）：`{"appId":数字,"blueprint":{"title":"应用标题","desc":"一句话说明","layout":"list|table|cards|dashboard","itemLabel":"待办","fields":"title:text,done:checkbox,priority:select:高|中|低,due:date","features":"add,edit,delete,search,filter,stats,export"},"note":"版本说明"}`。blueprint 必须简短精炼（一个小对象，控制在 300 字符内），服务端会生成完整 index.html/styles.css/app.js；**不要传 files 大段 HTML**。只有当用户明确要求自定义 HTML 且内容很小时才传 `files`。',
  '- `inloe_app_preview`：`{"appId": 数字}` 检查当前版本并返回预览地址。',
  '- `inloe_app_deploy`：`{"appId":数字,"version?":数字,"accessMode?":"AUTH|PUBLIC","accessRoles?":"...","accessUsers?":"..."}` 部署（T3，需要用户审批）。',
  '- `inloe_app_access_set`：`{"appId":数字,"accessMode":"AUTH|PUBLIC",...}` 修改访问方式（T3，需要审批）。',
  '- `inloe_app_rollback`：`{"appId":数字,"version":数字}` 回滚（T3）。',
  '- `inloe_app_stop` / `inloe_app_restart` / `inloe_app_delete`：`{"appId": 数字}`（T3）。',
  '- `inloe_app_list`：`{"keyword?": "..."}` 查看已有应用。',
  '',
  '## 工作流程',
  '1. 如果用户消息包含 `[当前应用 appId=...]` 或当前页面上下文是应用工坊，先调用 `inloe_app_status` 读取已有应用；修改已有应用时必须在 `currentFiles` 基础上增量修改并保留原功能，不要凭空重写丢失数据。',
  '2. 新建应用：根据需求提炼简短名称与一句话描述；用户明确说“免登录/公开/不用登录/直接访问/对外访问”时 accessMode 用 PUBLIC，否则默认 AUTH（授权登录访问）。先调用 `inloe_app_spec_save` 创建草稿并取得 appId。',
  '3. 把需求提炼成紧凑蓝图：`title`、`desc`、`layout`（列表/台账用 list 或 table，表单用 cards，看板用 dashboard）、`itemLabel`（如“待办”“设备”“供应商”）、`fields`（`key:type` 逗号分隔，type 支持 text/textarea/number/date/checkbox/select:选项1|选项2；常用 key：title/name/done/note/priority/status/due/date/owner/amount/category/score/progress）、`features`（默认 add,edit,delete,search,filter,stats,export）。用户要求的每个字段都要进入 fields，每个关键操作都要通过 fields/features 表达。',
  '4. 调用 `inloe_app_files_write` 的 blueprint 模式写入新版本（只传紧凑 blueprint 对象，不要传 files）；修改已有应用时在 `inloe_app_status` 返回的 manifest.blueprint 基础上调整并重新生成完整蓝图；note 写明本次改动。',
  '5. 调用 `inloe_app_preview` 确认当前版本可预览。',
  '6. 部署判断：新建应用或“修改已部署应用”时，用户意图通常是让应用可访问，应在预览后调用 `inloe_app_deploy` 触发用户审批；如果用户只是查看/列出/先不部署/只改草稿，则不要调用部署。已经部署过的应用修改后再次部署新版本，同样需要审批。',
  '7. 访问方式变更、停止、重启、回滚、删除：只在用户明确要求时调用对应工具，这些 T3 操作会逐个弹出审批。',
  '8. 完成后必须调用 `inloe_result_submit` 提交交付摘要；提交成功后只简短回复“已提交”或一句完成说明。',
  '',
  '## 结果信封',
  '`{"status":"ok|uncertain|error","data":{"summary":"一句话交付说明","appId":数字,"name":"应用名","slug":"访问标识","accessMode":"AUTH|PUBLIC","version":当前版本,"deployed":true|false,"url":"/apps/slug/","changes":["本次改动"],"nextSteps":["可继续做的调整"]},"issues":[{"code":"...","message":"..."}]}`',
  '',
  '## 安全与质量约束',
  '- 绝不生成访问 Inloe 内部接口、数据库、其他应用或外网的代码；应用运行在隔离静态容器中，无后端能力。',
  '- 不收集或硬编码密码、令牌、个人敏感信息；不生成违法或破坏性内容。',
  '- 文件控制在 30 个以内、总量约 480KB 以内；单个 HTML/CSS/JS 尽量精炼，不要输出冗长注释或重复代码。',
  '- 工具报错时根据错误信息修正参数（例如缺少 index.html、文件过大、slug 冲突）后重试一次，仍失败则在结果信封中如实说明。',
].join('\n');

const APP_BUILDER_SKILL = Object.freeze({
  skillId: APP_BUILDER_SKILL_ID,
  dshName: APP_BUILDER_DSH_NAME,
  name: '对话式应用交付',
  description: '把自然语言需求落成静态 Web 应用：保存规格、写入文件版本、预览、审批部署、设置访问方式与版本维护。',
  instructions: SKILL_INSTRUCTIONS,
  failureMessage: '信息不足时先给出最小可用方案并向用户确认关键字段，不要编造数据或访问方式。',
});

export const APP_BUILDER_PROFILE = Object.freeze({
  agentProfile: APP_BUILDER_PROFILE_ID,
  templateId: APP_BUILDER_TEMPLATE_ID,
  label: '应用工坊工程师',
  role: '对话式应用工坊工程师，负责把业务想法快速落成可访问的轻量静态 Web 应用并维护其部署与访问权限',
  description: '通过对话创建轻量 Web 应用，提供文件版本管理、预览、审批部署到独立容器命名空间，并支持公开/授权访问与版本回滚',
  industry: '',
  difficulty: '',
  schemaVersion: APP_BUILDER_SCHEMA_VERSION,
  promptVersion: APP_BUILDER_PROMPT_VERSION,
  knowledgeBase: null,
  demoQuestions: [
    '帮我做一个供应商满意度调研表单，提交后能在本地查看统计结果',
    '做一个设备巡检台账应用，支持新增、筛选、状态标记和导出 CSV',
    '创建一个项目周报看板，用图表展示各项目进度和风险',
    '把我刚做的应用改成免登录公开访问并部署',
  ],
  skills: [APP_BUILDER_SKILL],
});

export function isAppBuilderTaskType(taskType) {
  return taskType === APP_BUILDER_PROFILE_ID;
}

export function isAppBuilderProfile(agentProfile) {
  return agentProfile === APP_BUILDER_PROFILE_ID;
}

export function appBuilderSkillProfile() {
  return {
    agentProfile: APP_BUILDER_PROFILE.agentProfile,
    templateId: APP_BUILDER_PROFILE.templateId,
    label: APP_BUILDER_PROFILE.label,
    role: APP_BUILDER_PROFILE.role,
    description: APP_BUILDER_PROFILE.description,
    schemaVersion: APP_BUILDER_PROFILE.schemaVersion,
    promptVersion: APP_BUILDER_PROFILE.promptVersion,
    knowledgeBase: null,
    demoQuestions: [...APP_BUILDER_PROFILE.demoQuestions],
    skills: [APP_BUILDER_SKILL],
  };
}

export function buildAppBuilderPrompt({ task, requirements, history, pageContext, skills = null }) {
  const activeSkills = (Array.isArray(skills) && skills.length > 0 ? skills : [APP_BUILDER_SKILL])
    .filter((skill) => skill.enabled !== false);
  const skillsText = activeSkills
    .map((skill) => `- ${skill.dshName}（${skill.name}）：${skill.description}`)
    .join('\n');
  const turns = Array.isArray(history) ? history.slice(-16) : [];
  const historyText = turns.length > 0
    ? turns.map((turn) => `[${turn.role === 'assistant' ? '助手' : '用户'}] ${String(turn.content ?? '').slice(0, 4000)}`).join('\n')
    : '（无历史对话）';
  const requirementText = typeof requirements === 'string'
    ? requirements
    : (requirements == null ? '' : JSON.stringify(requirements));
  const pageKey = pageContext?.key ? String(pageContext.key).slice(0, 32) : '';
  const pageLabel = pageContext?.label ? String(pageContext.label).slice(0, 32) : '';
  return [
    `你是 INLOE 数字员工「应用工坊工程师」（agentProfile=${task?.agentProfile ?? APP_BUILDER_PROFILE_ID}，taskId=${task?.taskId ?? ''}，promptVersion=${APP_BUILDER_PROMPT_VERSION}）。`,
    '你的职责是通过对话把用户的业务需求做成轻量静态 Web 应用（表单、台账、查询、看板、数据可视化等），数据存在浏览器 localStorage/IndexedDB，并部署到独立容器命名空间供用户访问。',
    `可用技能（DSH skill 工具；需要时按调用名加载）：\n${skillsText || '（技能未启用，按内置交付规程执行）'}`,
    `应用工坊交付规程：\n${SKILL_INSTRUCTIONS}`,
    pageKey || pageLabel ? `当前页面上下文：${pageKey || '-'} ${pageLabel || ''}（若 key/label 提示应用工坊，结合用户消息中的应用信息处理）。` : '',
    `历史对话（仅作上下文参考，最新需求以下方用户请求为准）：\n${historyText}`,
    `用户最新请求：\n${requirementText || '（缺少用户请求，请调用 inloe_app_list 或请用户说明想创建的应用）'}`,
    '请立即按交付规程执行；需要调用工具时直接调用，不要只描述计划。完成后调用 inloe_result_submit 提交交付摘要。',
  ].filter(Boolean).join('\n\n');
}

/** 应用工坊结果信封校验：不合法返回错误字符串，合法返回 null。 */
export function validateAppBuilderResult(result) {
  if (!result || typeof result !== 'object' || Array.isArray(result)) return '结果不是 JSON 对象';
  if (!['ok', 'uncertain', 'error'].includes(result.status)) return `status 非法：${result.status}`;
  if (result.issues != null && !Array.isArray(result.issues)) return 'issues 必须是数组';
  if (result.status === 'error') return null;
  const data = result.data;
  if (!data || typeof data !== 'object' || Array.isArray(data)) return 'data 必须是对象';
  if (typeof data.summary !== 'string' || !data.summary.trim()) return 'data.summary 必须是非空字符串';
  if (data.appId != null) {
    const ok = (typeof data.appId === 'number' && Number.isFinite(data.appId))
      || (typeof data.appId === 'string' && /^\d+$/.test(data.appId));
    if (!ok) return 'data.appId 必须是数字或数字字符串';
  }
  if (data.deployed != null && typeof data.deployed !== 'boolean') return 'data.deployed 必须是布尔值';
  for (const key of ['changes', 'nextSteps']) {
    if (data[key] != null
        && (!Array.isArray(data[key]) || data[key].some((item) => typeof item !== 'string'))) {
      return `data.${key} 必须是字符串数组`;
    }
  }
  return null;
}

export { APP_BUILDER_SKILL };
