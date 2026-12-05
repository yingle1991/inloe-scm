/**
 * inloe_project_query（T1 只读）
 * 返回项目基础信息；校验项目归属与租户归属，防止跨项目/跨租户读取。
 */
import { assertScopeProject, requireScope, sandboxError } from '../sandbox.mjs';
const PROJECTS = {
  project_001: {
    projectId: 'project_001',
    name: '滨江新区污水处理厂提标改造工程施工总承包',
    tenantId: 'tenant_001',
    bidderRole: '投标人',
    deadline: '2026-12-11T09:30:00+08:00',
    stage: '资信',
  },
  project_002: {
    projectId: 'project_002',
    name: '滨江新区配套管网改造工程',
    tenantId: 'tenant_001',
    bidderRole: '投标人',
    deadline: '2026-12-18T09:30:00+08:00',
    stage: '解读',
  },
};

export async function queryProject({ projectId }, ctx = {}) {
  if (!projectId) {
    const err = new Error('projectId 必填');
    err.code = 'INVALID_ARGUMENT';
    err.status = 400;
    throw err;
  }
  const scope = requireScope(ctx);
  if (scope) assertScopeProject(scope, projectId);
  else if (ctx.projectId && ctx.projectId !== projectId) {
    const err = new Error(`任务上下文与查询项目不一致：${projectId}`);
    err.code = 'PROJECT_MISMATCH';
    err.status = 403;
    throw err;
  }
  const p = PROJECTS[projectId];
  if (!p) {
    const err = new Error(`项目不存在：${projectId}`);
    err.code = 'PROJECT_NOT_FOUND';
    err.status = 404;
    throw err;
  }
  if (scope?.tenantId && p.tenantId !== scope.tenantId) {
    throw sandboxError('SANDBOX_TENANT_MISMATCH', `项目不属于当前租户：${projectId}`, 403);
  }
  return p;
}

export default { queryProject };