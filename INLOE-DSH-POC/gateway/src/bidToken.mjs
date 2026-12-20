/**
 * 任务级内部令牌：与 Java InternalTokenService 同格式。
 * v1.<b64url(payload)>.<b64url(hmacSHA256(body))>，payload 含 tenantId/projectId/taskId/role/exp，
 * 绑定知识库的行业方案额外带 kbScopeIds（可选）。
 * 只由网关在拉起每任务 DSH 子进程时签发，不写入任务记录或日志。
 */
import { createHmac } from 'node:crypto';
import { bidToolLevel } from '../../plugins/inloe-demo-plugin/src/bid-catalog.mjs';

const ROLE_ORDER = ['viewer', 'analyst', 'admin'];

export function bidRoleForAllowlist(allowlist = []) {
  let highest = -1;
  for (const name of allowlist) {
    const level = bidToolLevel(name);
    if (!level) continue;
    const role = level === 'T4' ? 'admin' : level === 'T1' ? 'viewer' : 'analyst';
    highest = Math.max(highest, ROLE_ORDER.indexOf(role));
  }
  return highest < 0 ? null : ROLE_ORDER[highest];
}

export function mintBidToken({
  tenantId,
  orgId,
  projectId,
  taskId,
  userId,
  role,
  kbScopeIds,
  secret,
  ttlSeconds = 21600,
  now = Date.now(),
}) {
  if (!tenantId) throw new Error('tenantId 不能为空');
  if (!secret) {
    const err = new Error('INLOE_INTERNAL_TOKEN_SECRET 未配置，无法签发内部令牌');
    err.code = 'GW_INTERNAL_TOKEN_MISSING';
    throw err;
  }
  if (!ROLE_ORDER.includes(role)) throw new Error(`未知内部角色：${role}`);
  const scope = Array.isArray(kbScopeIds)
    ? [...new Set(kbScopeIds.filter((id) => typeof id === 'string' && id.trim()).map((id) => id.trim()))]
    : [];
  const payload = {
    tenantId,
    ...(orgId ? { orgId } : {}),
    ...(projectId ? { projectId } : {}),
    taskId: taskId ?? '',
    ...(userId ? { userId } : {}),
    role,
    ...(scope.length > 0 ? { kbScopeIds: scope } : {}),
    exp: Math.floor(now / 1000) + Math.max(1, Math.floor(ttlSeconds)),
  };
  const body = Buffer.from(JSON.stringify(payload), 'utf8').toString('base64url');
  const signature = createHmac('sha256', secret).update(body, 'ascii').digest('base64url');
  return `v1.${body}.${signature}`;
}
