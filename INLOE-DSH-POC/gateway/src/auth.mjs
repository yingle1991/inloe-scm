/**
 * 权限与边界校验（文档 4.3、5.4）
 * 原则：不信任请求体中的 tenantId/projectId，必须与调用方身份一致；工具白名单在网关侧先拒。
 */
import { GatewayError } from './errors.mjs';

export const PROJECT_ACL = new Map([
  ['tenant_001', new Set(['project_001', 'project_002'])],
  ['tenant_002', new Set(['project_101'])],
]);

export const DEFAULT_TOOL_ALLOWLIST = [
  'inloe_project_query',
  'inloe_document_parse',
  'inloe_result_submit',
];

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

export function resolveToolAllowlist(requested) {
  const list = Array.isArray(requested) && requested.length > 0 ? requested : DEFAULT_TOOL_ALLOWLIST;
  const illegal = list.filter((t) => !DEFAULT_TOOL_ALLOWLIST.includes(t));
  if (illegal.length > 0) {
    throw new GatewayError('GW_TOOL_NOT_ALLOWED', 400, `工具不在白名单：${illegal.join(',')}`);
  }
  return list;
}

export function assertAgentProfile(profile) {
  const allowed = ['bid-analysis', 'credit-match', 'tech-plan', 'price-analysis'];
  if (!allowed.includes(profile)) {
    throw new GatewayError('GW_AGENT_PROFILE_UNKNOWN', 400, `未注册的数字员工：${profile}`);
  }
  return profile;
}