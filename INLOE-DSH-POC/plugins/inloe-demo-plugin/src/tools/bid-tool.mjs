/**
 * DSH 插件 → Java 招采工具代理。
 * 白名单、内部令牌与 Java API 地址由网关在拉起任务子进程时通过环境变量注入；
 * 令牌只在子进程内存中使用，不写日志、不返回给模型。
 */
import { isBidDomainTool } from '../bid-catalog.mjs';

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
  return Array.isArray(allowlist) && allowlist.some(isBidDomainTool);
}

export async function invokeBidTool(name, params = {}, { signal } = {}) {
  const allowlist = taskToolAllowlist();
  if (!allowlist || !allowlist.includes(name)) {
    const err = new Error(`工具不在任务白名单：${name}`);
    err.code = 'GW_TOOL_NOT_ALLOWED';
    throw err;
  }
  if (!isBidDomainTool(name)) {
    const err = new Error(`未注册的招采工具：${name}`);
    err.code = 'BID_TOOL_NOT_FOUND';
    throw err;
  }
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
      body: JSON.stringify({ params }),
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
