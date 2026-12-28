/**
 * 权限与边界校验（文档 4.3、5.4）
 * 原则：不信任请求体中的 tenantId/projectId，必须与调用方身份一致；工具白名单在网关侧先拒。
 */
import { GatewayError } from './errors.mjs';
import {
  APP_BUILDER_ALLOWLIST,
  BID_ASK_ALLOWLIST,
  BID_REVIEW_ALLOWLIST,
  HR_ALLOWLIST,
  LEGACY_TOOL_ALLOWLIST,
} from '../../plugins/inloe-demo-plugin/src/bid-catalog.mjs';
export { HR_ALLOWLIST };
import {
  BBMG_AGENT_PROFILES,
  BBMG_TASK_PROFILES,
  BBMG_TOOL_ALLOWLIST,
  isBbmgProfile,
  isBbmgTaskType,
} from './profiles/bbmg.mjs';
import {
  SOLUTION_AGENT_PROFILES,
  isSolutionProfile,
  isSolutionTaskType,
  listSolutionProfiles,
  solutionToolAllowlist,
} from './profiles/solutions.mjs';
import { bidAskPublicProfile } from './profiles/bidAskProfile.mjs';
import {
  APP_BUILDER_PROFILE_ID,
  appBuilderSkillProfile,
  isAppBuilderProfile,
  isAppBuilderTaskType,
} from './profiles/appBuilderProfile.mjs';

export const PROJECT_ACL = new Map([
  ['tenant_001', new Set(['project_001', 'project_002'])],
  ['tenant_002', new Set(['project_101'])],
]);

/** 任务域：standard/bbmg 属于招采域并绑定项目；sol-* 行业方案属于通用域，不绑定招采项目。 */
export const TASK_DOMAINS = Object.freeze({
  PROCUREMENT: 'procurement',
  GENERAL: 'general',
});
export const GENERAL_PROJECT_ID = 'general';

export const DEFAULT_TOOL_ALLOWLIST = [...LEGACY_TOOL_ALLOWLIST];
export const TENDER_CHECK_TASK_TYPE = 'BID_TENDER_CHECK';
export const TENDER_CHECK_TOOL_ALLOWLIST = Object.freeze(['inloe_result_submit']);

export const AGENT_PROFILES = [
  'bid-analysis',
  'credit-match',
  'tech-plan',
  'price-analysis',
  'bid-domain-review',
  'bid-ask',
  APP_BUILDER_PROFILE_ID,
  ...BBMG_AGENT_PROFILES,
  ...SOLUTION_AGENT_PROFILES,
];

export const PROFILE_TOOL_ALLOWLIST = Object.freeze({
  'bid-analysis': DEFAULT_TOOL_ALLOWLIST,
  'credit-match': DEFAULT_TOOL_ALLOWLIST,
  'tech-plan': DEFAULT_TOOL_ALLOWLIST,
  'price-analysis': DEFAULT_TOOL_ALLOWLIST,
  'bid-domain-review': BID_REVIEW_ALLOWLIST,
  'bid-ask': BID_ASK_ALLOWLIST,
  [APP_BUILDER_PROFILE_ID]: APP_BUILDER_ALLOWLIST,
  ...Object.fromEntries(BBMG_AGENT_PROFILES.map((profile) => [profile, [...BBMG_TOOL_ALLOWLIST]])),
  ...Object.fromEntries(SOLUTION_AGENT_PROFILES.map((profile) => [profile,
    profile === 'sol-hr-employee-service-assistant'
      ? [...solutionToolAllowlist(profile), ...HR_ALLOWLIST]
      : solutionToolAllowlist(profile)])),
});

export function assertTenant(callerTenant, bodyTenant) {
  if (!callerTenant) throw new GatewayError('GW_TENANT_MISMATCH', 403, '缺少调用方租户身份');
  if (callerTenant !== bodyTenant) {
    throw new GatewayError('GW_TENANT_MISMATCH', 403, `租户不一致：${callerTenant} != ${bodyTenant}`);
  }
  return true;
}

export function assertProject(tenantId, projectId) {
  const allowed = PROJECT_ACL.get(tenantId);
  if (!allowed || !allowed.has(projectId)) {
    throw new GatewayError('GW_PROJECT_FORBIDDEN', 403, `租户 ${tenantId} 无权访问项目 ${projectId}`);
  }
  return true;
}

export function profileDomain(agentProfile) {
  return isSolutionProfile(agentProfile) || isAppBuilderProfile(agentProfile)
    ? TASK_DOMAINS.GENERAL
    : TASK_DOMAINS.PROCUREMENT;
}

export function isGeneralProfile(agentProfile) {
  return profileDomain(agentProfile) === TASK_DOMAINS.GENERAL;
}

/**
 * 通用域任务不校验招采项目 ACL，并统一落到内部哨兵项目 `general`；
 * 招采域任务仍严格校验 tenantId/projectId 的 PROJECT_ACL。
 */
export function resolveTaskProject(tenantId, projectId, agentProfile) {
  if (isGeneralProfile(agentProfile)) return GENERAL_PROJECT_ID;
  assertProject(tenantId, projectId);
  return projectId;
}

/**
 * 已注册数字员工能力目录（供内部调用方/插件复用，不重复维护一份能力清单）。
 * BBMG 九个数字员工带 taskType / schemaVersion / promptVersion；标准员工带白名单。
 */
export function listAgentProfiles() {
  const solutionByProfile = new Map(listSolutionProfiles().map((item) => [item.agentProfile, item]));
  return AGENT_PROFILES.map((agentProfile) => {
    const bbmg = BBMG_TASK_PROFILES[agentProfile];
    const solution = solutionByProfile.get(agentProfile);
    const app = isAppBuilderProfile(agentProfile) ? appBuilderSkillProfile() : null;
    const ask = agentProfile === 'bid-ask' ? bidAskPublicProfile() : null;
    const base = {
      agentProfile,
      family: bbmg ? 'bbmg' : solution ? 'solution' : app ? 'app-workshop' : 'standard',
      domain: profileDomain(agentProfile),
      toolAllowlist: [...(PROFILE_TOOL_ALLOWLIST[agentProfile] ?? [])],
      taskType: bbmg || solution || app ? agentProfile : null,
      label: bbmg?.label ?? solution?.label ?? app?.label ?? ask?.label ?? null,
    };
    if (solution || app) {
      const { agentProfile: _profile, ...details } = solution ?? app;
      return { ...base, ...details };
    }
    if (ask) {
      // 招采问数保留标准员工家族与工具白名单，仅补充模板/提示词版本与 Skills 元数据。
      const { agentProfile: _profile, ...details } = ask;
      return { ...base, ...details };
    }
    if (!bbmg) return base;
    return {
      ...base,
      schemaVersion: bbmg.schemaVersion,
      promptVersion: bbmg.promptVersion,
      app: bbmg.app,
    };
  });
}

export function resolveToolAllowlist(requested, agentProfile = 'bid-analysis', taskType = null) {
  const permitted = taskType === TENDER_CHECK_TASK_TYPE
    ? TENDER_CHECK_TOOL_ALLOWLIST
    : PROFILE_TOOL_ALLOWLIST[agentProfile] ?? DEFAULT_TOOL_ALLOWLIST;
  const list = Array.isArray(requested) && requested.length > 0 ? [...new Set(requested)] : [...permitted];
  const illegal = list.filter((t) => !permitted.includes(t));
  if (illegal.length > 0) {
    throw new GatewayError('GW_TOOL_NOT_ALLOWED', 400,
      `工具不在 ${agentProfile} 白名单：${illegal.join(',')}`);
  }
  return list;
}

export function assertAgentProfile(profile) {
  if (!AGENT_PROFILES.includes(profile)) {
    throw new GatewayError('GW_AGENT_PROFILE_UNKNOWN', 400, `未注册的数字员工：${profile}`);
  }
  return profile;
}

/** 招采域任务与数字员工必须成对出现，防止用解析员工拿到域工具白名单。 */
export function assertTaskProfile(taskType, agentProfile) {
  if (agentProfile === 'bid-domain-review' && taskType !== 'bid-domain-review') {
    throw new GatewayError('GW_TASK_PROFILE_MISMATCH', 400,
      `数字员工 ${agentProfile} 只能用于任务类型 bid-domain-review`);
  }
  if (taskType === 'bid-domain-review' && agentProfile !== 'bid-domain-review') {
    throw new GatewayError('GW_TASK_PROFILE_MISMATCH', 400,
      '任务类型 bid-domain-review 必须使用数字员工 bid-domain-review');
  }
  if (taskType === TENDER_CHECK_TASK_TYPE && agentProfile !== 'bid-analysis') {
    throw new GatewayError('GW_TASK_PROFILE_MISMATCH', 400,
      '任务类型 BID_TENDER_CHECK 必须使用数字员工 bid-analysis');
  }
  if (agentProfile === 'bid-ask' && taskType !== 'bid-ask') {
    throw new GatewayError('GW_TASK_PROFILE_MISMATCH', 400,
      `数字员工 ${agentProfile} 只能用于任务类型 bid-ask`);
  }
  if (taskType === 'bid-ask' && agentProfile !== 'bid-ask') {
    throw new GatewayError('GW_TASK_PROFILE_MISMATCH', 400,
      '任务类型 bid-ask 必须使用数字员工 bid-ask');
  }
  // BBMG 九个数字员工的 taskType 与 agentProfile 同名且必须成对，防止借其他员工拿工具/审批口径
  if (isBbmgProfile(agentProfile) && taskType !== agentProfile) {
    throw new GatewayError('GW_TASK_PROFILE_MISMATCH', 400,
      `数字员工 ${agentProfile} 只能用于任务类型 ${agentProfile}`);
  }
  if (isBbmgTaskType(taskType) && agentProfile !== taskType) {
    throw new GatewayError('GW_TASK_PROFILE_MISMATCH', 400,
      `任务类型 ${taskType} 必须使用数字员工 ${taskType}`);
  }
  // 行业方案数字员工同样要求 taskType 与 agentProfile 同名成对
  if (isSolutionProfile(agentProfile) && taskType !== agentProfile) {
    throw new GatewayError('GW_TASK_PROFILE_MISMATCH', 400,
      `数字员工 ${agentProfile} 只能用于任务类型 ${agentProfile}`);
  }
  if (isSolutionTaskType(taskType) && agentProfile !== taskType) {
    throw new GatewayError('GW_TASK_PROFILE_MISMATCH', 400,
      `任务类型 ${taskType} 必须使用数字员工 ${taskType}`);
  }
  // 应用工坊数字员工同样要求 taskType 与 agentProfile 同名成对
  if (isAppBuilderProfile(agentProfile) && taskType !== agentProfile) {
    throw new GatewayError('GW_TASK_PROFILE_MISMATCH', 400,
      `数字员工 ${agentProfile} 只能用于任务类型 ${agentProfile}`);
  }
  if (isAppBuilderTaskType(taskType) && agentProfile !== taskType) {
    throw new GatewayError('GW_TASK_PROFILE_MISMATCH', 400,
      `任务类型 ${taskType} 必须使用数字员工 ${taskType}`);
  }
  return true;
}