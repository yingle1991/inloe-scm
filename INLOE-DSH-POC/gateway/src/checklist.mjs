/**
 * 标注清单快照：业务侧按租户/企业解析后随任务下发，网关只做边界收敛。
 * 快照进入任务 input 持久化，保证重放与进程恢复后仍能计算覆盖率。
 */
import { GatewayError } from './errors.mjs';

export const MAX_CHECKLIST_ITEMS = 300;

function text(value, max) {
  if (value == null) return '';
  if (typeof value === 'object') return '';
  return String(value).replace(/[\u0000-\u0008\u000b\u000c\u000e-\u001f]/g, '').trim().slice(0, max);
}

export function normalizeChecklistInput(raw) {
  if (raw == null) return null;
  if (typeof raw !== 'object' || Array.isArray(raw)) {
    throw new GatewayError('GW_BAD_REQUEST', 400, 'context.checklist 必须是对象');
  }
  if (!Array.isArray(raw.items) || raw.items.length === 0) {
    throw new GatewayError('GW_BAD_REQUEST', 400, 'context.checklist.items 不能为空');
  }
  if (raw.items.length > MAX_CHECKLIST_ITEMS) {
    throw new GatewayError('GW_BAD_REQUEST', 400, `清单条目超过上限 ${MAX_CHECKLIST_ITEMS}`);
  }
  const seen = new Set();
  const items = [];
  for (const entry of raw.items) {
    if (!entry || typeof entry !== 'object') {
      throw new GatewayError('GW_BAD_REQUEST', 400, '清单条目必须是对象');
    }
    const itemId = text(entry.itemId ?? entry.id, 26);
    const content = text(entry.content, 2000);
    if (!itemId || !content) {
      throw new GatewayError('GW_BAD_REQUEST', 400, '清单条目缺少 itemId 或 content');
    }
    if (!/^[A-Za-z0-9_-]+$/.test(itemId)) {
      throw new GatewayError('GW_BAD_REQUEST', 400, `清单条目 ID 非法：${itemId}`);
    }
    if (seen.has(itemId)) {
      throw new GatewayError('GW_BAD_REQUEST', 400, `清单条目 ID 重复：${itemId}`);
    }
    seen.add(itemId);
    items.push({
      itemId,
      group: text(entry.group, 64) || '默认分组',
      clause: text(entry.clause, 64),
      content,
      consequence: text(entry.consequence, 128),
      keywords: text(entry.keywords, 512),
    });
  }
  const version = raw.version == null ? null : Number(raw.version);
  if (version != null && (!Number.isInteger(version) || version < 1)) {
    throw new GatewayError('GW_BAD_REQUEST', 400, 'context.checklist.version 必须是正整数');
  }
  return {
    profileId: text(raw.profileId, 26),
    version,
    items,
  };
}
