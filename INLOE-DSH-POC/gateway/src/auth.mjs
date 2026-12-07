/**
 * 权限与边界校验（文档 4.3、5.4）
 * 原则：不信任请求体中的 tenantId/projectId，必须与调用方身份一致；工具白名单在网关侧先拒。
 */
import { GatewayError } from './errors.mjs';
import {
  BID_ASK_ALLOWLIST,
  BID_REVIEW_ALLOWLIST,
  LEGACY_TOOL_ALLOWLIST,
} from '../../plugins/inloe-demo-plugin/src/bid-catalog.mjs';

export const PROJECT_ACL = new Map([
  ['tenant_001', new Set(['project_001', 'project_002'])],
  ['tenant_002', new Set(['project_101'])],
]);

export const DEFAULT_TOOL_ALLOWLIST = [...LEGACY_TOOL_ALLOWLIST];

export const AGENT_PROFILES = [
  'bid-analysis',
  'credit-match',
  'tech-plan',
  'price-analysis',
  'bid-domain-review',
  'bid-ask',
];

export const PROFILE_TOOL_ALLOWLIST = Object.freeze({
  'bid-analysis': DEFAULT_TOOL_ALLOWLIST,
  'credit-match': DEFAULT_TOOL_ALLOWLIST,
  'tech-plan': DEFAULT_TOOL_ALLOWLIST,
  'price-analysis': DEFAULT_TOOL_ALLOWLIST,
  'bid-domain-review': BID_REVIEW_ALLOWLIST,
  'bid-ask': BID_ASK_ALLOWLIST,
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

export function resolveToolAllowlist(requested, agentProfile = 'bid-analysis') {
  const permitted = PROFILE_TOOL_ALLOWLIST[agentProfile] ?? DEFAULT_TOOL_ALLOWLIST;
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
  if (agentProfile === 'bid-ask' && taskType !== 'bid-ask') {
    throw new GatewayError('GW_TASK_PROFILE_MISMATCH', 400,
      `数字员工 ${agentProfile} 只能用于任务类型 bid-ask`);
  }
  if (taskType === 'bid-ask' && agentProfile !== 'bid-ask') {
    throw new GatewayError('GW_TASK_PROFILE_MISMATCH', 400,
      '任务类型 bid-ask 必须使用数字员工 bid-ask');
  }
  return true;
}