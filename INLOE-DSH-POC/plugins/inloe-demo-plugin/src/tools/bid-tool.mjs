/**
 * DSH 插件 → Java 招采工具代理。
 * 白名单、内部令牌与 Java API 地址由网关在拉起任务子进程时通过环境变量注入；
 * 令牌只在子进程内存中使用，不写日志、不返回给模型。
 */
import { isInloeTool } from '../bid-catalog.mjs';

function envInt(name, fallback) {
  const n = Number(process.env[name]);
  return Number.isInteger(n) && n > 0 ? n : fallback;
}

export function taskToolAllowlist() {
  const raw = process.env.INLOE_TASK_ALLOWLIST;
  if (!raw) return null;
  try {
    const parsed = JSON.parse(raw);
    if (!Array.isArray(parsed) || parsed.some((item) => typeof item !== 'string')) return null;
    return [...new Set(parsed)];
  } catch {
    return null;
  }
}

export function taskKbScopeIds() {
  const raw = process.env.INLOE_KB_SCOPE_IDS;
  if (raw == null || raw === '') return null;
  let parsed;
  try {
    parsed = JSON.parse(raw);
  } catch {
    const err = new Error('任务知识库范围配置非法');
    err.code = 'GW_TOOL_KB_SCOPE_INVALID';
    throw err;
  }
  if (!Array.isArray(parsed)
      || parsed.some((item) => typeof item !== 'string' || !item.trim())) {
    const err = new Error('任务知识库范围配置非法');
    err.code = 'GW_TOOL_KB_SCOPE_INVALID';
    throw err;
  }
  const ids = [...new Set(parsed.map((item) => item.trim()))];
  return ids.length > 0 ? ids : null;
}

/** 无环境变量时保持旧行为；有白名单时严格只放行清单内工具。 */
export function assertTaskToolAllowed(name) {
  const allowlist = taskToolAllowlist();
  if (allowlist && !allowlist.includes(name)) {
    const err = new Error(`工具不在任务白名单：${name}`);
    err.code = 'GW_TOOL_NOT_ALLOWED';
    throw err;
  }
}

export function bidToolsRequested(allowlist = taskToolAllowlist()) {
  return Array.isArray(allowlist) && allowlist.some(isInloeTool);
}

function denyKbScope(reason) {
  const err = new Error(reason);
  err.code = 'GW_TOOL_KB_SCOPE_DENIED';
  err.status = 403;
  return err;
}

function requestedKbIds(value) {
  if (value == null) return [];
  if (typeof value !== 'string') {
    throw denyKbScope('任务已绑定指定知识库，knowledgebaseIds 必须为字符串');
  }
  return [...new Set(value.split(/[,，\s]+/).map((part) => part.trim()).filter(Boolean))];
}

/** 绑定单一知识库的任务：强制 knowledgebaseIds 为注入范围，拒绝列举/其他知识库工具。 */
function enforceKbScope(name, params, scopeIds) {
  if (!scopeIds?.length) return params;
  if (name === 'inloe_kb_list' || name.startsWith('inloe_video_')) {
    throw denyKbScope(`任务已绑定唯一知识库，禁止调用 ${name}`);
  }
  if (name !== 'inloe_kb_query') return params;
  const requested = requestedKbIds(params?.knowledgebaseIds);
  if (requested.some((id) => !scopeIds.includes(id))) {
    throw denyKbScope('任务已绑定唯一知识库，禁止查询其他知识库');
  }
  return { ...(params ?? {}), knowledgebaseIds: scopeIds.join(',') };
}

export async function invokeBidTool(name, params = {}, { signal } = {}) {
  const allowlist = taskToolAllowlist();
  if (!allowlist || !allowlist.includes(name)) {
    const err = new Error(`工具不在任务白名单：${name}`);
    err.code = 'GW_TOOL_NOT_ALLOWED';
    throw err;
  }
  if (!isInloeTool(name)) {
    const err = new Error(`未注册的内部工具：${name}`);
    err.code = 'BID_TOOL_NOT_FOUND';
    throw err;
  }
  const scopeIds = taskKbScopeIds();
  const SCOPE_REQUIRED_TOOLS = new Set([
    'inloe_db_query',
    'inloe_ledger_query',
    'inloe_data_describe',
    'inloe_data_query',
  ]);
  if (SCOPE_REQUIRED_TOOLS.has(name) && !scopeIds?.length) {
    throw denyKbScope(`${name} 仅限绑定知识库的经营分析任务调用`);
  }
  const effectiveParams = enforceKbScope(name, params, scopeIds);
  const token = process.env.INLOE_BID_TOKEN;
  if (!token) {
    const err = new Error('任务内部令牌缺失，拒绝调用 Java 招采工具');
    err.code = 'GW_INTERNAL_TOKEN_MISSING';
    throw err;
  }
  const baseUrl = (process.env.INLOE_BID_API_BASE_URL || 'http://127.0.0.1:8080').replace(/\/+$/, '');
  const timeoutMs = envInt('INLOE_BID_TOOL_TIMEOUT_SECONDS', 60) * 1000;
  const signals = [AbortSignal.timeout(timeoutMs)];
  if (signal) signals.push(signal);

  let response;
  try {
    response = await fetch(`${baseUrl}/internal/bid/tools/${encodeURIComponent(name)}`, {
      method: 'POST',
      headers: {
        Authorization: `Bearer ${token}`,
        'Content-Type': 'application/json',
        Accept: 'application/json',
      },
      body: JSON.stringify({ params: effectiveParams }),
      signal: signals.length > 1 ? AbortSignal.any(signals) : signals[0],
    });
  } catch (e) {
    if (signal?.aborted) {
      const err = new Error('任务已取消，招采工具调用中止');
      err.code = 'GW_TASK_CANCELLED';
      throw err;
    }
    const err = new Error(`Java 招采服务不可达：${e?.message ?? e}`);
    err.code = e?.name === 'TimeoutError' ? 'BID_TOOL_TIMEOUT' : 'BID_TOOL_UNAVAILABLE';
    throw err;
  }

  const raw = await response.text();
  let payload = null;
  if (raw) {
    try {
      payload = JSON.parse(raw);
    } catch {
      payload = null;
    }
  }
  if (!response.ok) {
    const err = new Error(payload?.error?.message ?? `Java 招采工具返回 HTTP ${response.status}`);
    err.code = payload?.error?.code ?? `BID_TOOL_HTTP_${response.status}`;
    err.status = response.status;
    throw err;
  }
  return payload?.result ?? payload;
}
