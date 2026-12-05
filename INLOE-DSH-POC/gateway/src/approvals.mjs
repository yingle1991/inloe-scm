/**
 * 审批待办查询参数与游标（W3-G1）。
 * 游标固定为 `requestedAt|approvalId`，与排序键一致，保证翻页无重复、无遗漏。
 */
import { GatewayError } from './errors.mjs';

export const APPROVAL_STATUSES = ['PENDING', 'APPROVED', 'REJECTED', 'CANCELLED'];
const ID_RE = /^[A-Za-z0-9_-]{1,64}$/;
const CREATOR_RE = /^[A-Za-z0-9_.@-]{1,64}$/;
const CURSOR_RE = /^(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,3})?Z)\|([A-Za-z0-9_-]{1,32})$/;

export function parseApprovalQuery(searchParams) {
  const tenantId = searchParams.get('tenantId');
  if (!tenantId) throw new GatewayError('GW_BAD_REQUEST', 400, 'tenantId 必填');
  if (!ID_RE.test(tenantId)) throw new GatewayError('GW_BAD_REQUEST', 400, 'tenantId 格式非法');

  const projectId = searchParams.get('projectId');
  if (projectId && !ID_RE.test(projectId)) {
    throw new GatewayError('GW_BAD_REQUEST', 400, 'projectId 格式非法');
  }

  const taskId = searchParams.get('taskId');
  if (taskId && !ID_RE.test(taskId)) {
    throw new GatewayError('GW_BAD_REQUEST', 400, 'taskId 格式非法');
  }

  const status = (searchParams.get('status') ?? 'PENDING').toUpperCase();
  if (!APPROVAL_STATUSES.includes(status)) {
    throw new GatewayError('GW_BAD_REQUEST', 400, `status 取值：${APPROVAL_STATUSES.join('/')}`);
  }

  const excludeCreator = searchParams.get('excludeCreator');
  if (excludeCreator && !CREATOR_RE.test(excludeCreator)) {
    throw new GatewayError('GW_BAD_REQUEST', 400, 'excludeCreator 格式非法');
  }

  const limitRaw = searchParams.get('limit');
  const limit = limitRaw == null ? 20 : Number(limitRaw);
  if (!Number.isInteger(limit) || limit < 1 || limit > 100) {
    throw new GatewayError('GW_BAD_REQUEST', 400, 'limit 必须是 1-100 的整数');
  }

  const cursor = searchParams.get('cursor');
  let after = null;
  if (cursor) {
    const m = CURSOR_RE.exec(cursor);
    if (!m || Number.isNaN(Date.parse(m[1]))) {
      throw new GatewayError('GW_BAD_REQUEST', 400, 'cursor 格式非法');
    }
    after = { requestedAt: m[1], approvalId: m[2] };
  }

  const requestedAfterRaw = searchParams.get('requestedAfter');
  let requestedAfter = null;
  if (requestedAfterRaw) {
    const ts = Date.parse(requestedAfterRaw);
    if (Number.isNaN(ts)) {
      throw new GatewayError('GW_BAD_REQUEST', 400, 'requestedAfter 必须是 ISO 8601 时间');
    }
    requestedAfter = new Date(ts).toISOString();
  }

  return {
    tenantId,
    projectId: projectId || null,
    taskId: taskId || null,
    status,
    excludeCreator: excludeCreator || null,
    requestedAfter,
    after,
    limit,
  };
}

export function encodeCursor(item) {
  return `${item.requestedAt}|${item.approvalId}`;
}
