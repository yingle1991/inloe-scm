/**
 * DSH Gateway HTTP 服务
 * 实现文档 4.2 的六个内部接口 + 文件接入 + SSE 事件流 + 审批应答。
 * 默认内存仓储；INLOE_STATE_STORE=mysql 时动态加载 mysql2。
 */
import http from 'node:http';
import path from 'node:path';
import { randomUUID, createHash } from 'node:crypto';
import { mkdir, readdir, readFile, rename, rm, writeFile } from 'node:fs/promises';
import { TaskStore } from './tasks.mjs';
import { GatewayError } from './errors.mjs';
import { createTaskRepository } from './store/index.mjs';
import { TaskEventBus } from './events.mjs';
import { RedisBroadcaster } from './broadcast/redis.mjs';
import { S, isTerminal } from './stateMachine.mjs';
import { assertTenant, assertProject, GENERAL_PROJECT_ID, resolveTaskProject, resolveToolAllowlist, assertAgentProfile, assertTaskProfile, listAgentProfiles } from './auth.mjs';
import {
  applyOverridesToProfiles,
  CUSTOM_SKILL_ID_PATTERN,
  mergeSolutionSkills,
  normalizeSkillDraft,
  skillProfileFor,
  toPublicSkill,
} from './profiles/solutionSkills.mjs';
import { createSolutionSkillStore } from './store/skillStore.mjs';
import { BID_TOOL_LEVELS } from '../../plugins/inloe-demo-plugin/src/bid-catalog.mjs';
import { parseApprovalQuery, encodeCursor } from './approvals.mjs';
import { normalizeTenderAnalysis } from './results/tenderAnalysis.mjs';
import { normalizeBidAskResult } from './results/bidAsk.mjs';
import { isBbmgTaskType, validateBbmgEnvelope } from './profiles/bbmg.mjs';
import { isSolutionTaskType, validateSolutionEnvelope } from './profiles/solutions.mjs';
import { isAppBuilderTaskType, validateAppBuilderResult } from './profiles/appBuilderProfile.mjs';
import { LIMITS, readScopedBuffer } from '../../plugins/inloe-demo-plugin/src/sandbox.mjs';
import { loadScopeForTask, validateTaskFiles, writeFileOwner, writeScopeForTask } from './scope.mjs';
import { normalizeChecklistInput } from './checklist.mjs';
import { GatewayMetrics } from './metrics.mjs';
import { TokenUsageReporter, taskUsageEntry } from './tokenUsage.mjs';

// JSON 承载文件文本，按 10MB 文件转义后约 2 倍预留
const JSON_LIMIT = 32 * 1024 * 1024;
const DAY_MS = 24 * 60 * 60 * 1000;

// MySQL 不可用时必须显式 503，不能把连接错误混成 500 或静默成功
const DB_UNAVAILABLE_CODES = new Set([
  'ECONNREFUSED',
  'ECONNRESET',
  'ETIMEDOUT',
  'ENOTFOUND',
  'EHOSTUNREACH',
  'EPIPE',
  'PROTOCOL_CONNECTION_LOST',
  'ER_ACCESS_DENIED_ERROR',
  'ER_BAD_DB_ERROR',
  'ER_CON_COUNT_ERROR',
  'ER_SERVER_SHUTDOWN',
  'ER_QUERY_INTERRUPTED',
  'GW_DB_TIMEOUT',
]);

function isDbUnavailable(err) {
  return err?.code === 'GW_DB_UNAVAILABLE' || DB_UNAVAILABLE_CODES.has(err?.code);
}

function positiveInt(value, fallback) {
  const n = Number(value);
  return Number.isInteger(n) && n > 0 ? n : fallback;
}

function nonNegativeNumber(value, fallback) {
  const n = Number(value);
  return Number.isFinite(n) && n >= 0 ? n : fallback;
}

// 探针/指标输出的标签值只允许安全字符，避免注入换行或引号破坏文本格式
const SAFE_LABEL = /^[A-Za-z0-9_.-]{1,64}$/;

function safeLabel(value) {
  return typeof value === 'string' && SAFE_LABEL.test(value) ? value : 'UNKNOWN';
}

function countTasksByState(tasks) {
  const counts = {};
  for (const task of tasks) {
    const state = safeLabel(task?.state);
    counts[state] = (counts[state] ?? 0) + 1;
  }
  return counts;
}

// 最老 QUEUED 任务距今秒数；优先 createdAt，缺失时退回 stateChangedAt
function oldestQueuedAgeSeconds(tasks, now = Date.now()) {
  let oldest = null;
  for (const task of tasks) {
    if (task?.state !== S.QUEUED) continue;
    for (const raw of [task.createdAt, task.stateChangedAt]) {
      const at = raw ? Date.parse(raw) : NaN;
      if (!Number.isFinite(at)) continue;
      if (oldest == null || at < oldest) oldest = at;
      break;
    }
  }
  if (oldest == null) return null;
  return Math.max(0, Math.floor((now - oldest) / 1000));
}

function renderMetrics({
  draining,
  taskStates,
  storeError = null,
  processes,
  toolCalls = 0,
  metrics = null,
  approvalsPending = 0,
  instance = null,
}) {
  const lines = [
    '# HELP gw_up Gateway process liveness',
    '# TYPE gw_up gauge',
    'gw_up 1',
    '# HELP gw_draining Gateway draining flag',
    '# TYPE gw_draining gauge',
    `gw_draining ${draining ? 1 : 0}`,
    '# HELP gw_store_ok State store reachable',
    '# TYPE gw_store_ok gauge',
    `gw_store_ok ${storeError ? 0 : 1}`,
    '# HELP gw_tasks_total Tasks projected by state',
    '# TYPE gw_tasks_total gauge',
  ];
  if (storeError) {
    lines.push(`# store_error: ${String(storeError).replace(/[^A-Za-z0-9_.:-]/g, '_')}`);
  } else {
    for (const state of Object.keys(taskStates).sort()) {
      lines.push(`gw_tasks_total{state="${state}"} ${taskStates[state]}`);
    }
  }
  lines.push(
    '# HELP gw_processes Runtime process pool',
    '# TYPE gw_processes gauge',
    `gw_processes{kind="active"} ${processes.active}`,
    `gw_processes{kind="queued"} ${processes.queued}`,
  );
  if (processes.max != null) lines.push(`gw_processes{kind="max"} ${processes.max}`);
  lines.push(
    '# HELP gw_tool_calls_total Sum of tool call counts',
    '# TYPE gw_tool_calls_total counter',
    `gw_tool_calls_total ${toolCalls}`,
  );
  if (metrics) {
    lines.push(...metrics.render({ approvalsPending, instance }));
  }
  return `${lines.join('\n')}\n`;
}

function readBody(req) {
  return new Promise((resolve, reject) => {
    let size = 0;
    const chunks = [];
    req.on('data', (c) => {
      size += c.length;
      if (size > JSON_LIMIT) {
        reject(new GatewayError('GW_PAYLOAD_TOO_LARGE', 413, '请求体过大'));
        req.destroy();
        return;
      }
      chunks.push(c);
    });
    req.on('end', () => {
      if (chunks.length === 0) return resolve({});
      try {
        resolve(JSON.parse(Buffer.concat(chunks).toString('utf8')));
      } catch {
        reject(new GatewayError('GW_BAD_JSON', 400, '请求体不是合法 JSON'));
      }
    });
    req.on('error', reject);
  });
}

function send(res, status, body) {
  const data = JSON.stringify(body);
  res.writeHead(status, { 'content-type': 'application/json; charset=utf-8' });
  res.end(data);
}

function readAfterSeq(url) {
  const raw = url.searchParams.get('afterSeq');
  if (raw == null || raw === '') return undefined;
  const value = Number(raw);
  if (!Number.isInteger(value) || value < 0) {
    throw new GatewayError('GW_BAD_REQUEST', 400, 'afterSeq 必须是非负整数');
  }
  return value;
}

export function createGateway({
  runtime,
  storageRoot = path.resolve(process.cwd(), 'data/files'),
  ownersRoot = process.env.INLOE_FILE_OWNER_ROOT ?? path.resolve(process.cwd(), 'data/file-owners'),
  scopeRoot = process.env.INLOE_SCOPE_ROOT ?? path.resolve(process.cwd(), 'data/scopes'),
  taskTimeoutMs = positiveInt(process.env.INLOE_TASK_TIMEOUT_MS, 300000),
  approvalTimeoutMinutes = nonNegativeNumber(process.env.INLOE_APPROVAL_TIMEOUT_MINUTES, 0),
  maxActiveTasksPerTenant = positiveInt(process.env.INLOE_MAX_ACTIVE_TASKS_PER_TENANT, 4),
  maxToolCallsPerTask = positiveInt(process.env.INLOE_MAX_TOOL_CALLS_PER_TASK, 16),
  maxDeadlineMs = positiveInt(process.env.INLOE_MAX_DEADLINE_MS, DAY_MS),
  eventFlushTimeoutMs = positiveInt(process.env.INLOE_EVENT_FLUSH_TIMEOUT_MS, 1000),
  eventWriteTimeoutMs = positiveInt(process.env.INLOE_EVENT_WRITE_TIMEOUT_MS, 10000),
  ownerLeaseMs = positiveInt(process.env.INLOE_OWNER_LEASE_MS, 30000),
  stateStore = process.env.INLOE_STATE_STORE ?? 'memory',
  repository = null,
  dbEnv = process.env,
  skillStore = null,
  redisUrl = process.env.INLOE_REDIS_URL ?? null,
  instanceId = process.env.INLOE_INSTANCE_ID ?? null,
  broadcaster = null,
  resultRoot = process.env.INLOE_RESULT_ROOT ?? path.resolve(process.cwd(), 'data/results'),
  appApiBaseUrl = process.env.INLOE_APP_API_BASE_URL ?? process.env.INLOE_BID_API_BASE_URL ?? 'http://127.0.0.1:8080',
  appPublicRateLimit = positiveInt(process.env.INLOE_APP_PUBLIC_RATE_LIMIT, 120),
  appPublicRateWindowMs = positiveInt(process.env.INLOE_APP_PUBLIC_RATE_WINDOW_MS, 60000),
  recoverOnStart = false,
  metrics: metricsOption = null,
  tokenUsageReporter = null,
} = {}) {
  const metrics = metricsOption ?? new GatewayMetrics();
  const taskRepository = repository ?? createTaskRepository({ mode: stateStore, env: dbEnv });
  const solutionSkillStore = skillStore ?? createSolutionSkillStore({ mode: stateStore === 'mysql' ? 'mysql' : 'memory', env: dbEnv });
  const recordSkillVersion = async ({ tenantId, templateId, action, actor = null, note = null, sourceVersionId = null }) => {
    try {
      const rows = await solutionSkillStore.list(tenantId, templateId);
      return await solutionSkillStore.createVersion({
        tenantId, templateId, action, actor, note, sourceVersionId, rows,
      });
    } catch (err) {
      console.error('[gateway] record skill version', err.code ?? err.message);
      return null;
    }
  };
  const busInstanceId = instanceId ?? `gw_${process.pid}_${randomUUID().replace(/-/g, '').slice(0, 8)}`;
  const eventBroadcaster = broadcaster ?? (
    redisUrl ? new RedisBroadcaster({ url: redisUrl, instanceId: busInstanceId }) : null
  );
  const bus = new TaskEventBus({
    repository: taskRepository,
    broadcaster: eventBroadcaster,
    instanceId: busInstanceId,
  });
  const approvalTimeoutMs = Math.max(0, Math.round(approvalTimeoutMinutes * 60000));
  const taskTimeouts = new Map();
  const approvalTimeouts = new Map();
  const taskExecutions = new Map();
  const timeoutLocks = new Map();
  const store = new TaskStore({
    bus,
    repository: taskRepository,
    eventFlushTimeoutMs,
    eventWriteTimeoutMs,
    async onTransition(task, _from, to) {
      const approvalTimer = approvalTimeouts.get(task.taskId);
      if (approvalTimer) clearTimeout(approvalTimer);
      approvalTimeouts.delete(task.taskId);
      if (to !== S.WAITING_APPROVAL && (task.approvalTimeoutAt || approvalTimer)) {
        try {
          await store.setApprovalTimeoutAt(task.taskId, null);
          task.approvalTimeoutAt = null;
        } catch (err) {
          console.error('[gateway] clearApprovalTimeoutAt', err.code ?? err.message);
        }
      }
      if (!isTerminal(to)) return;
      metrics.recordTaskTerminal(task, to);
      const timer = taskTimeouts.get(task.taskId);
      if (timer) clearTimeout(timer);
      taskTimeouts.delete(task.taskId);
      const executionId = taskExecutions.get(task.taskId);
      if (!executionId) return;
      const endedAt = new Date().toISOString();
      // 取消/超时且进程仍存活：先记取消时间，等进程真正退出后由 onProcessExit 收口，
      // 使 cancel_requested_at → process_exited_at 反映真实取消时延。
      const liveProcess =
        (to === S.TIMEOUT || to === S.CANCELLED) &&
        Boolean(runtime.onProcessExit) &&
        Boolean(task.sessionRef) &&
        Boolean(runtime.pidFor?.(task.sessionRef));
      if (liveProcess) {
        try {
          await taskRepository.markCancelRequested(executionId, endedAt);
        } catch (err) {
          console.error('[gateway] markCancelRequested', err.code ?? err.message);
        }
        return;
      }
      taskExecutions.delete(task.taskId);
      try {
        await taskRepository.finishExecution(executionId, {
          endedAt,
          exitCode: to === S.COMPLETED ? 0 : 1,
          cancelRequestedAt: to === S.TIMEOUT || to === S.CANCELLED ? endedAt : null,
          processExitedAt: endedAt,
        });
      } catch (err) {
        console.error('[gateway] finishExecution', err.code ?? err.message);
      }
    },
  });
  const pendingApprovals = new Map();
  const executions = new Map();
  const taskScopes = new Map();
  const sseClients = new Set();
  const appPublicHits = new Map();
  const appApiBase = String(appApiBaseUrl).replace(/\/+$/, '');
  const tokenUsage = tokenUsageReporter ?? (
    process.env.INLOE_INTERNAL_TOKEN_SECRET
      ? new TokenUsageReporter({ baseUrl: appApiBase, secret: process.env.INLOE_INTERNAL_TOKEN_SECRET })
      : null
  );
  let draining = false;
  let ready = false;

  // ---------- 应用工坊运行时入口 /apps/{slug}/：访问判定由 Java 业务层负责，网关只做代理与公共访问限流 ----------

  function escapeHtml(value) {
    return String(value ?? '')
      .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;').replace(/'/g, '&#39;');
  }

  function sendAppError(res, status, code, message) {
    const safeStatus = Number.isInteger(status) && status >= 400 && status <= 599 ? status : 502;
    const title = code === 'AUTH_REQUIRED' ? '需要登录后访问'
      : code === 'APP_STOPPED' ? '应用已停止'
        : code === 'APP_RATE_LIMITED' ? '访问过于频繁'
          : code === 'APP_FORBIDDEN' ? '无权访问该应用'
            : code === 'APP_NOT_FOUND' ? '应用不存在'
              : '应用暂时不可用';
    const login = code === 'AUTH_REQUIRED'
      ? '<p><a href="/login">前往登录</a></p>'
      : '';
    const html = `<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>${escapeHtml(title)}</title><style>body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;background:#0f172a;color:#e2e8f0;font-family:-apple-system,BlinkMacSystemFont,"PingFang SC","Microsoft YaHei",sans-serif}.card{max-width:440px;margin:24px;padding:28px 32px;border-radius:16px;background:#1e293b;border:1px solid #334155;box-shadow:0 20px 50px rgba(0,0,0,.35)}h1{margin:0 0 12px;font-size:20px}code{color:#93c5fd;font-size:12px}p{line-height:1.7;color:#cbd5e1;margin:8px 0}a{color:#93c5fd}</style></head><body><div class="card"><h1>${escapeHtml(title)}</h1><p>${escapeHtml(message)}</p><p><code>${escapeHtml(code)}</code></p>${login}</div></body></html>`;
    res.writeHead(safeStatus, {
      'content-type': 'text/html; charset=utf-8',
      'cache-control': 'no-store',
      'x-content-type-options': 'nosniff',
    });
    res.end(html);
  }

  function clientIpOf(req) {
    const raw = req.headers['x-real-ip']
      ?? String(req.headers['x-forwarded-for'] ?? '').split(',')[0]
      ?? req.socket?.remoteAddress
      ?? 'unknown';
    return String(raw).trim().slice(0, 64) || 'unknown';
  }

  function allowPublicRequest(key, now = Date.now()) {
    if (appPublicHits.size > 5000) {
      for (const [entryKey, entry] of appPublicHits) {
        if (entry.resetAt <= now) appPublicHits.delete(entryKey);
      }
    }
    const current = appPublicHits.get(key);
    if (!current || current.resetAt <= now) {
      appPublicHits.set(key, { count: 1, resetAt: now + appPublicRateWindowMs });
      return true;
    }
    current.count += 1;
    return current.count <= appPublicRateLimit;
  }

  async function fetchProxyDecision(slug, cookieHeader) {
    const headers = { accept: 'application/json' };
    if (cookieHeader) headers.cookie = cookieHeader;
    const response = await fetch(`${appApiBase}/internal/apps/${encodeURIComponent(slug)}/proxy-target`, {
      method: 'GET',
      headers,
      signal: AbortSignal.timeout(4000),
    });
    const payload = await response.json().catch(() => null);
    if (!response.ok || !payload) {
      throw Object.assign(new Error(`访问判定服务返回 HTTP ${response.status}`), { code: 'APP_PROXY_UNAVAILABLE' });
    }
    return payload;
  }

  async function handleAppProxy(req, res, url) {
    if (!['GET', 'HEAD'].includes(req.method)) {
      res.setHeader('allow', 'GET, HEAD');
      return sendAppError(res, 405, 'APP_METHOD_NOT_ALLOWED', '应用入口仅支持 GET/HEAD');
    }
    if (url.pathname === '/apps' || url.pathname === '/apps/') {
      return sendAppError(res, 404, 'APP_NOT_FOUND', '缺少应用访问标识');
    }
    const match = /^\/apps\/([a-z0-9][a-z0-9-]{2,40})(\/.*)?$/.exec(url.pathname);
    if (!match) {
      return sendAppError(res, 404, 'APP_NOT_FOUND', '应用不存在');
    }
    const slug = match[1];
    const rest = match[2] ?? '';
    if (rest === '') {
      res.writeHead(301, { location: `/apps/${slug}/${url.search}`, 'cache-control': 'no-store' });
      return res.end();
    }
    if (rest.includes('..') || rest.includes('\\')) {
      return sendAppError(res, 400, 'APP_BAD_PATH', '应用访问路径非法');
    }

    let decision;
    try {
      decision = await fetchProxyDecision(slug, req.headers.cookie ?? '');
    } catch (err) {
      console.error('[gateway:apps] proxy-target failed', slug, err.code ?? err.message);
      return sendAppError(res, 502, 'APP_GATEWAY_UNAVAILABLE', '应用服务暂时不可用，请稍后重试');
    }
    if (!decision?.allowed) {
      const status = Number.isInteger(decision?.status) ? decision.status : 403;
      return sendAppError(res, status, decision?.code ?? 'APP_FORBIDDEN', decision?.message ?? '无权访问该应用');
    }
    if (decision.accessMode === 'PUBLIC' && !allowPublicRequest(`${clientIpOf(req)}:${slug}`)) {
      res.setHeader('retry-after', '60');
      return sendAppError(res, 429, 'APP_RATE_LIMITED', '公开应用访问过于频繁，请稍后再试');
    }

    // 目标必须是 inloe-apps 命名空间内与 slug 对应的应用 Service，防止任何 SSRF 偏移
    const expectedHost = `inloe-app-${slug}.inloe-apps.svc.cluster.local:8080`;
    if (decision.targetHost !== expectedHost) {
      console.error('[gateway:apps] unexpected target host', slug, decision.targetHost);
      return sendAppError(res, 502, 'APP_TARGET_INVALID', '应用目标地址校验失败');
    }
    const upstreamUrl = new URL(`http://${decision.targetHost}`);
    const headers = {
      host: decision.targetHost,
      accept: req.headers.accept ?? '*/*',
      'accept-encoding': 'identity',
      'user-agent': req.headers['user-agent'] ?? 'inloe-gateway-app-proxy',
    };
    const proxyReq = http.request({
      protocol: 'http:',
      hostname: upstreamUrl.hostname,
      port: upstreamUrl.port || 80,
      method: req.method,
      path: `${rest}${url.search}`,
      headers,
      timeout: 15000,
    }, (upstream) => {
      const allowedHeaders = new Set([
        'content-type', 'content-length',
        'content-encoding', 'x-content-type-options', 'content-security-policy',
        'referrer-policy', 'permissions-policy', 'x-frame-options', 'location',
      ]);
      const outHeaders = { 'cache-control': 'no-store' };
      for (const [name, value] of Object.entries(upstream.headers)) {
        if (!allowedHeaders.has(name)) continue;
        if (name === 'location' && typeof value === 'string' && value.startsWith('/') && !value.startsWith('/apps/')) {
          outHeaders[name] = `/apps/${slug}${value}`;
        } else {
          outHeaders[name] = value;
        }
      }
      res.writeHead(upstream.statusCode ?? 502, outHeaders);
      upstream.pipe(res);
    });
    proxyReq.on('timeout', () => {
      proxyReq.destroy(Object.assign(new Error('应用响应超时'), { code: 'APP_UPSTREAM_TIMEOUT' }));
    });
    proxyReq.on('error', (err) => {
      console.error('[gateway:apps] upstream failed', slug, err.code ?? err.message);
      if (!res.headersSent) {
        sendAppError(res, err.code === 'APP_UPSTREAM_TIMEOUT' ? 504 : 502,
          err.code === 'APP_UPSTREAM_TIMEOUT' ? 'APP_UPSTREAM_TIMEOUT' : 'APP_UPSTREAM_UNAVAILABLE',
          '应用暂时无法访问，请稍后重试');
      } else {
        res.destroy();
      }
    });
    proxyReq.end();
  }

  const staleBefore = (now = Date.now()) => new Date(now - ownerLeaseMs).toISOString();
  const ownershipOf = (task) => task?.ownerInstanceId ?? null;
  const ownedBySelf = (task) => ownershipOf(task) === busInstanceId;
  const ownedElsewhere = (task) => Boolean(ownershipOf(task)) && !ownedBySelf(task);
  const isOwnershipFresh = (task, now = Date.now()) => {
    if (!task.ownerHeartbeatAt) return false;
    const at = Date.parse(task.ownerHeartbeatAt);
    return Number.isFinite(at) && at >= now - ownerLeaseMs;
  };

  // 任务归属必须原子认领：空主、自持或心跳过期才成功，避免滚动发布时副本互抢
  async function claimOwnership(taskId, at = new Date().toISOString()) {
    return store.claimOwner(taskId, busInstanceId, { at, staleBefore: staleBefore(Date.parse(at)) });
  }

  async function wakeApproval(approvalId, decision, reviewerId, reason) {
    const resolver = pendingApprovals.get(approvalId);
    if (!resolver) return false;
    pendingApprovals.delete(approvalId);
    resolver({ decision, reviewerId, reason });
    return true;
  }

  async function onControlMessage(message) {
    try {
      if (!message?.taskId) return;
      if (message.type !== 'approval_resolved' && message.type !== 'cancel') return;
      const task = await store.get(message.taskId);
      if (!task || ownedElsewhere(task)) return;

      if (message.type === 'approval_resolved') {
        if (isTerminal(task.state)) return;
        await wakeApproval(message.approvalId, message.decision, message.reviewerId, message.reason);
        return;
      }

      for (const approval of task.approvals) {
        if (!approval.resolved) {
          await wakeApproval(approval.approvalId, 'reject', 'system', message.reason ?? '任务取消，自动拒绝');
        }
      }
      // 审批可能已在发起取消的副本落库为拒绝，本地等待仍需唤醒，避免运行时悬挂
      const known = new Set(task.approvals.map((a) => a.approvalId));
      for (const approvalId of [...pendingApprovals.keys()]) {
        if (known.has(approvalId)) {
          await wakeApproval(approvalId, 'reject', 'system', message.reason ?? '任务取消，自动拒绝');
        }
      }
      if (runtime.cancelTask) runtime.cancelTask(task.taskId, 'cancelled');
      else if (task.sessionRef) runtime.cancel?.(task.sessionRef, 'cancelled');
    } catch (err) {
      console.error('[gateway] control message', err.code ?? err.message);
    }
  }

  async function publishControlSafe(payload) {
    if (!eventBroadcaster?.publishControl) return;
    try {
      await eventBroadcaster.publishControl(payload);
    } catch (err) {
      console.error('[gateway] publishControl', err.code ?? err.message);
    }
  }

  try {
    eventBroadcaster?.subscribeControl?.(onControlMessage);
  } catch (err) {
    console.error('[gateway] subscribeControl', err.code ?? err.message);
  }

  // 同一任务的超时收敛串行执行：计时器与运行时晚到的 GW_TASK_TIMEOUT 不能再各写一条 ERROR_RAISED
  function withTimeoutLock(taskId, fn) {
    const prev = timeoutLocks.get(taskId) ?? Promise.resolve();
    const run = prev.catch(() => {}).then(fn);
    timeoutLocks.set(taskId, run);
    run
      .catch(() => {})
      .finally(() => {
        if (timeoutLocks.get(taskId) === run) timeoutLocks.delete(taskId);
      });
    return run;
  }

  async function retryOnDbUnavailable(fn, { attempts = 2, delayMs = 50 } = {}) {
    let lastErr;
    for (let attempt = 1; attempt <= attempts; attempt += 1) {
      try {
        return await fn();
      } catch (err) {
        if (err?.code === 'GW_STATE_CONFLICT' || err?.code === 'GW_TASK_TERMINAL') throw err;
        if (!isDbUnavailable(err) || attempt === attempts) throw err;
        lastErr = err;
        console.error('[gateway] db retry', err.code ?? err.message);
        if (delayMs > 0) await new Promise((resolve) => setTimeout(resolve, delayMs));
      }
    }
    throw lastErr;
  }

  // 超时事件写库失败/变慢不能反过来拖住终态收敛；只做有界等待，事件本身仍按顺序排队补写
  async function emitBounded(taskId, type, payload) {
    let timer = null;
    try {
      await Promise.race([
        store.emit(taskId, type, payload).catch((err) => {
          console.error('[gateway] event emit', err.code ?? err.message);
        }),
        new Promise((resolve) => {
          timer = setTimeout(resolve, eventFlushTimeoutMs);
          timer.unref?.();
        }),
      ]);
    } finally {
      if (timer) clearTimeout(timer);
    }
  }

  // 超时/取消时统一处理未决审批：先落库为拒绝，返回唤醒函数。
  // 唤醒必须等终态落库后再执行，否则运行时可能抢先写入失败结果，导致终态迁移非法。
  async function rejectPendingApprovals(task, reason, reviewerId = 'system') {
    const notify = [];
    const rejectedApprovalIds = [];
    for (const approval of task.approvals) {
      if (approval.resolved) continue;
      const { replayed, approval: resolvedApproval } = await retryOnDbUnavailable(
        () =>
          store.resolveApproval(task.taskId, {
            approvalId: approval.approvalId,
            decision: 'reject',
            reviewerId,
            reason,
          }),
        { attempts: 2, delayMs: 100 },
      );
      // 上次调用实际已提交但响应超时，重试会命中 replayed；判断是否就是本次自动拒绝，避免任务停在 WAITING_APPROVAL
      const appliedByUs =
        replayed
        && resolvedApproval?.decision === 'reject'
        && resolvedApproval?.reviewerId === reviewerId
        && resolvedApproval?.reason === reason;
      if (!replayed || appliedByUs) {
        rejectedApprovalIds.push(approval.approvalId);
        const requestedAt = Date.parse(approval.requestedAt ?? '');
        metrics.recordApproval({
          decision: 'reject',
          mode: 'system',
          waitSeconds: Number.isFinite(requestedAt) ? Math.max(0, Date.now() - requestedAt) / 1000 : 0,
        });
      }
      const resolver = pendingApprovals.get(approval.approvalId);
      pendingApprovals.delete(approval.approvalId);
      if (resolver) notify.push(() => resolver({ decision: 'reject', reviewerId, reason }));
    }
    return { notify, rejected: rejectedApprovalIds.length, rejectedApprovalIds };
  }

  // 恢复时沿用落库的 timeout_at，避免重启把截止时间重新往后推
  function resolveTimeoutAt(task) {
    const stored = task.timeoutAt ? Date.parse(task.timeoutAt) : NaN;
    if (Number.isFinite(stored)) return stored;
    const deadline = task.deadlineAt ? Date.parse(task.deadlineAt) : NaN;
    return Number.isFinite(deadline) ? deadline : Date.now() + taskTimeoutMs;
  }

  async function armTaskTimeout(task) {
    if (taskTimeouts.has(task.taskId)) return;
    const timeoutAt = resolveTimeoutAt(task);
    const timeoutAtIso = new Date(timeoutAt).toISOString();
    const saved = await store.setTimeoutAt(task.taskId, timeoutAtIso);
    task.timeoutAt = saved.timeoutAt ?? timeoutAtIso;
    const timer = setTimeout(() => {
      onTaskTimeout(task.taskId).catch((err) => console.error('[gateway] timeout handler', err.code ?? err.message));
    }, Math.max(0, timeoutAt - Date.now()));
    timer.unref?.();
    taskTimeouts.set(task.taskId, timer);
  }

  function onTaskTimeout(taskId) {
    return withTimeoutLock(taskId, async () => {
      const timer = taskTimeouts.get(taskId);
      if (timer) clearTimeout(timer);
      taskTimeouts.delete(taskId);
      const task = await store.get(taskId);
      if (!task || isTerminal(task.state)) return;
      if (![S.QUEUED, S.RUNNING, S.WAITING_APPROVAL].includes(task.state)) return;

      let notify = [];
      try {
        ({ notify } = await rejectPendingApprovals(task, '任务超时，自动拒绝'));
      } catch (err) {
        console.error('[gateway] task timeout approvals', err.code ?? err.message);
      }

      try {
        await retryOnDbUnavailable(() =>
          store.transition(taskId, S.TIMEOUT, { errorCode: 'GW_TASK_TIMEOUT' }),
        );
      } catch (err) {
        if (!['GW_STATE_CONFLICT', 'GW_TASK_TERMINAL'].includes(err.code)) {
          console.error('[gateway] task timeout transition', err.code ?? err.message);
        }
        return;
      }
      console.error('[gateway] task timeout', taskId, task.timeoutAt ?? '');
      await emitBounded(taskId, 'ERROR_RAISED', {
        code: 'GW_TASK_TIMEOUT',
        message: `任务超过截止时间 ${task.timeoutAt}`,
      });
      for (const fn of notify) fn();
      // 排队中的任务还没有 sessionRef，按 taskId 让进程池出队/终止；旧运行时退化为会话级取消
      if (runtime.cancelTask) runtime.cancelTask(taskId, 'timeout');
      else if (task.sessionRef) runtime.cancel?.(task.sessionRef, 'timeout');
    });
  }

  function computeApprovalTimeoutAt(task, requestedAt) {
    const requested = Date.parse(requestedAt);
    if (!Number.isFinite(requested)) return null;
    const approvalAt = requested + approvalTimeoutMs;
    const taskAt = task.timeoutAt ? Date.parse(task.timeoutAt) : NaN;
    return Number.isFinite(taskAt) ? Math.min(taskAt, approvalAt) : approvalAt;
  }

  // 进入 WAITING_APPROVAL 后按 min(task.timeout_at, requested_at + N) 计时；
  // 重启恢复只用已落库时间，缺省时也按原 requested_at 推算，不以重启时刻重新计时。
  async function armApprovalTimeout(task, { requestedAt = null, timeoutAt = null } = {}) {
    if (approvalTimeoutMs <= 0) return task;
    if (approvalTimeouts.has(task.taskId)) return task;

    let at = timeoutAt ? Date.parse(timeoutAt) : (task.approvalTimeoutAt ? Date.parse(task.approvalTimeoutAt) : NaN);
    if (!Number.isFinite(at)) {
      const unresolved = (task.approvals ?? []).filter((a) => !a.resolved);
      const fallbackRequested = requestedAt ?? unresolved.at(-1)?.requestedAt ?? null;
      if (!fallbackRequested) return task;
      at = computeApprovalTimeoutAt(task, fallbackRequested);
      if (!Number.isFinite(at)) return task;
    }

    const iso = new Date(at).toISOString();
    const saved = await store.setApprovalTimeoutAt(task.taskId, iso);
    task.approvalTimeoutAt = saved.approvalTimeoutAt ?? iso;
    const timer = setTimeout(() => {
      onApprovalTimeout(task.taskId).catch((err) => console.error('[gateway] approval timeout handler', err.code ?? err.message));
    }, Math.max(0, at - Date.now()));
    timer.unref?.();
    approvalTimeouts.set(task.taskId, timer);
    return task;
  }

  function onApprovalTimeout(taskId) {
    return withTimeoutLock(taskId, async () => {
      const timer = approvalTimeouts.get(taskId);
      if (timer) clearTimeout(timer);
      approvalTimeouts.delete(taskId);
      const task = await store.get(taskId);
      if (!task || isTerminal(task.state) || task.state !== S.WAITING_APPROVAL) return;
      if (!task.approvals.some((a) => !a.resolved)) return;

      const { notify, rejected, rejectedApprovalIds } = await rejectPendingApprovals(
        task,
        'APPROVAL_TIMEOUT',
        'SYSTEM',
      );
      // 人工审批先到：审批已处理完毕，超时让位，不再改写任务状态
      if (rejected === 0) return;

      try {
        await retryOnDbUnavailable(() =>
          store.transition(taskId, S.TIMEOUT, { errorCode: 'GW_APPROVAL_TIMEOUT' }),
        );
      } catch (err) {
        if (['GW_STATE_CONFLICT', 'GW_TASK_TERMINAL'].includes(err.code)) return;
        throw err;
      }
      await emitBounded(taskId, 'ERROR_RAISED', {
        code: 'GW_APPROVAL_TIMEOUT',
        message: `审批超过 ${approvalTimeoutMinutes} 分钟未处理，已自动拒绝`,
        approvalTimeoutAt: task.approvalTimeoutAt,
      });
      try {
        await retryOnDbUnavailable(() =>
          store.recordAudit({
            tenantId: task.tenantId,
            actor: 'SYSTEM',
            actorType: 'SYSTEM',
            action: 'APPROVAL_TIMEOUT',
            object: taskId,
            detail: {
              previousState: task.state,
              state: S.TIMEOUT,
              errorCode: 'GW_APPROVAL_TIMEOUT',
              approvalIds: rejectedApprovalIds,
              approvalTimeoutAt: task.approvalTimeoutAt,
              taskTimeoutAt: task.timeoutAt,
              timeoutMinutes: approvalTimeoutMinutes,
            },
          }),
        );
      } catch (err) {
        console.error('[gateway] approval timeout audit', err.code ?? err.message);
      }
      for (const fn of notify) fn();
      if (runtime.cancelTask) runtime.cancelTask(taskId, 'timeout');
      else if (task.sessionRef) runtime.cancel?.(task.sessionRef, 'timeout');
    });
  }

  function resolveDeadlineAt(raw) {
    if (raw == null || raw === '') return null;
    const ts = Date.parse(raw);
    if (!Number.isFinite(ts)) throw new GatewayError('GW_INVALID_DEADLINE', 400, 'deadlineAt 不是合法时间');
    const delta = ts - Date.now();
    if (delta <= 0) throw new GatewayError('GW_INVALID_DEADLINE', 400, 'deadlineAt 必须晚于当前时间');
    if (delta > maxDeadlineMs) {
      throw new GatewayError('GW_INVALID_DEADLINE', 400, `deadlineAt 超出上限 ${maxDeadlineMs}ms`);
    }
    return new Date(ts).toISOString();
  }

  function normalizeModelProviderId(raw) {
    if (raw == null || raw === '') return null;
    if (typeof raw !== 'string' || !/^[a-z0-9][a-z0-9_-]{1,31}$/.test(raw)) {
      throw new GatewayError('GW_BAD_REQUEST', 400, 'modelProviderId 格式非法');
    }
    return raw;
  }

  function normalizeModelName(raw) {
    if (raw == null || raw === '') return null;
    if (typeof raw !== 'string' || raw.trim().length === 0 || raw.trim().length > 64) {
      throw new GatewayError('GW_BAD_REQUEST', 400, 'model 名称非法');
    }
    return raw.trim();
  }

  // 真实 DSH 在会话建立时回调 onSessionStart；mock 不回调，由 runTask 兜底，保证执行记录不缺失
  async function registerExecution(taskId, sessionId, startedAt = new Date().toISOString()) {
    if (taskExecutions.has(taskId)) return;
    const executionId = `exec_${randomUUID().replace(/-/g, '').slice(0, 12)}`;
    const pid = runtime.pidFor?.(sessionId) ?? runtime.pid ?? null;
    taskExecutions.set(taskId, executionId);
    try {
      await taskRepository.startExecution({
        executionId,
        taskId,
        sessionRef: sessionId,
        runtime: runtime.name,
        pid,
        startedAt,
      });
    } catch (err) {
      console.error('[gateway] startExecution', err.code ?? err.message);
    }
  }

  // 思考全文只落任务结果目录（POC 为 /tmp），事件表只记元信息
  const MAX_THINKING_TEXT = 500_000;
  const MAX_THINKING_ENTRIES = 200;

  async function appendThinking(taskId, record) {
    const file = path.join(resultRoot, `${path.basename(taskId)}.thinking.json`);
    let entries = [];
    try {
      const parsed = JSON.parse(await readFile(file, 'utf8'));
      if (Array.isArray(parsed?.entries)) entries = parsed.entries;
    } catch (err) {
      if (err.code !== 'ENOENT') console.error('[gateway] read thinking', err.code ?? err.message);
    }
    const text = String(record?.text ?? '');
    entries.push({
      turn: record?.turn ?? null,
      step: record?.step ?? null,
      source: record?.source ?? null,
      chars: text.length,
      durationMs: record?.durationMs ?? null,
      at: new Date().toISOString(),
      text: text.length > MAX_THINKING_TEXT ? text.slice(0, MAX_THINKING_TEXT) : text,
    });
    while (entries.length > MAX_THINKING_ENTRIES) entries.shift();
    await mkdir(resultRoot, { recursive: true });
    const tmp = `${file}.${process.pid}.tmp`;
    await writeFile(tmp, JSON.stringify({ taskId: path.basename(taskId), entries }), 'utf8');
    await rename(tmp, file);
  }

  const ctxFor = (task) => ({
    task,
    emit(type, payload) {
      return store.emit(task.taskId, type, payload);
    },
    recordUsage(usage, meta = {}) {
      metrics.recordUsage(usage);
      if (!tokenUsage?.enabled) return;
      try {
        const entry = taskUsageEntry(task, usage, meta ?? {});
        if (entry) tokenUsage.record(entry);
      } catch (err) {
        console.error('[gateway:tokens] 组装用量记录失败', err.code ?? err.message);
      }
    },
    recordRetry(reason) {
      metrics.recordRetry(reason);
    },
    async recordSkillUsage({ skillName }) {
      const profile = skillProfileFor(task.agentProfile);
      if (!profile || !skillName) return;
      await solutionSkillStore.recordUsage({
        tenantId: task.tenantId,
        templateId: profile.templateId,
        skillId: skillName,
        taskId: task.taskId,
        agentProfile: task.agentProfile,
      });
    },
    recordSalvage({ repairs } = {}) {
      metrics.recordSalvage(repairs);
    },
    async saveThinking(record) {
      return appendThinking(task.taskId, record);
    },
    async tool(name, args) {
      // 审批可能由另一条 HTTP 请求完成；调用工具前刷新任务，避免用旧 approvals 快照误拒 T3
      const current = await store.get(task.taskId);
      Object.assign(task, current);
      task.toolCallCount = await store.incrementToolCall(task.taskId);
      const started = await store.emit(task.taskId, 'TOOL_CALL_STARTED', { toolName: name, toolLevel: levelOf(name), caller: task.agentProfile });
      if (task.toolCallCount > maxToolCallsPerTask) {
        await store.emit(task.taskId, 'TOOL_CALL_ENDED', {
          toolName: name,
          toolLevel: levelOf(name),
          ok: false,
          errorCode: 'GW_TOOL_QUOTA_EXCEEDED',
          startedAt: started.at,
        });
        throw new GatewayError('GW_TOOL_QUOTA_EXCEEDED', 429, `任务工具调用超过上限 ${maxToolCallsPerTask}`);
      }
      try {
        const out = await runtime.invokeTool(name, args, {
          allowlist: task.toolAllowlist,
          projectId: task.projectId,
          tenantId: task.tenantId,
          taskId: task.taskId,
          scope: taskScopes.get(task.taskId) ?? null,
          approvalResolved: task.approvals.some((a) => a.resolved && a.decision === 'approve'),
        });
        await store.emit(task.taskId, 'TOOL_CALL_ENDED', {
          toolName: name,
          toolLevel: out.level,
          durationMs: out.durationMs,
          ok: true,
          startedAt: started.at,
        });
        return out.output;
      } catch (err) {
        await store.emit(task.taskId, 'TOOL_CALL_ENDED', {
          toolName: name,
          toolLevel: levelOf(name),
          ok: false,
          errorCode: err.code ?? 'TOOL_ERROR',
          startedAt: started.at,
        });
        throw err;
      }
    },
    async awaitApproval({ tool, level, reason }) {
      // 任务已超时/取消后，DSH 侧可能仍发起审批：直接拒绝，禁止终态迁出
      const current = await store.get(task.taskId);
      if (isTerminal(current.state)) {
        throw new GatewayError('GW_TASK_TERMINAL', 409, `任务已进入终态 ${current.state}，拒绝新的审批请求`);
      }
      const approvalId = `apr_${randomUUID().replace(/-/g, '').slice(0, 12)}`;
      const requestedAt = new Date().toISOString();
      // 任务未开启审批：T3 写入自动放行，仍完整记录 REQUIRED/RESOLVED 事件供审计，且不改任务状态
      if (current.approvalRequired !== true) {
        const stored = await store.addApproval(task.taskId, {
          approvalId,
          tool,
          level,
          reason: `${reason}（任务未开启审批，自动放行）`,
          requestedAt,
          resolved: false,
        });
        task.approvals.push(stored);
        const { approval } = await store.resolveApproval(task.taskId, {
          approvalId,
          decision: 'approve',
          reviewerId: 'system',
          reason: '任务未开启审批，自动放行 T3 写入',
        });
        Object.assign(stored, approval ?? {});
        metrics.recordApproval({ decision: 'approve', mode: 'auto', waitSeconds: 0 });
        return { approvalId, promise: Promise.resolve({ decision: 'approve', reviewerId: 'system', reason: 'auto-approved' }) };
      }
      const promise = new Promise((resolve) => pendingApprovals.set(approvalId, resolve));
      const approval = await store.addApproval(task.taskId, {
        approvalId,
        tool,
        level,
        reason,
        requestedAt,
        resolved: false,
      });
      task.approvals.push(approval);
      const updated = await store.transition(task.taskId, S.WAITING_APPROVAL);
      Object.assign(task, updated);
      task.timeoutAt = updated.timeoutAt ?? task.timeoutAt;
      // 新一轮审批按本次 requestedAt 重新计算，不复用上一轮已清理的旧时间
      task.approvalTimeoutAt = null;
      await armApprovalTimeout(task, { requestedAt });
      return { approvalId, promise };
    },
    async setResult(result) {
      if (isAppBuilderTaskType(task.taskType) || isAppBuilderTaskType(task.agentProfile)) {
        const invalid = validateAppBuilderResult(result);
        if (invalid) {
          throw Object.assign(new Error(`应用工坊结果不符合契约：${invalid}`), { code: 'GW_RESULT_INVALID' });
        }
        return store.setResult(task.taskId, result);
      }
      if (isBbmgTaskType(task.taskType)) {
        // BBMG 九个环节返回 {status,data,issues} 信封，不走 tender-analysis 归一化；不合契约直接失败
        const invalid = validateBbmgEnvelope(task.taskType, result);
        if (invalid) {
          throw Object.assign(new Error(`BBMG 结果不符合契约：${invalid}`), { code: 'GW_RESULT_INVALID' });
        }
        return store.setResult(task.taskId, result);
      }
      if (isSolutionTaskType(task.taskType)) {
        // 行业方案数字员工返回统一结果信封，不走 tender-analysis 归一化；不合契约直接失败
        const invalid = validateSolutionEnvelope(result);
        if (invalid) {
          throw Object.assign(new Error(`行业方案结果不符合契约：${invalid}`), { code: 'GW_RESULT_INVALID' });
        }
        return store.setResult(task.taskId, result);
      }
      if (task.taskType === 'bid-domain-review') {
        // 招采域任务返回自己的结果结构（文档/条款/索引/结论/产物），不走 tender-analysis 归一化
        return store.setResult(task.taskId, result);
      }
      if (task.taskType === 'bid-ask') {
        // 问数结果（答案/引用/数据口径）结构独立，同样跳过 tender-analysis 归一化
        return store.setResult(task.taskId, normalizeBidAskResult(result, { task }));
      }
      // 用上传原文核验证据引用；文件已删除或读取失败时跳过核验（只去重）
      let sourceText;
      const fileId = task.input?.fileIds?.[0];
      if (fileId) {
        try {
          const { buffer } = await readScopedBuffer(storageRoot, fileId, { maxBytes: LIMITS.maxDocumentBytes });
          sourceText = buffer.toString('utf8');
        } catch (err) {
          process.stderr.write(
            `[gateway] 结果证据核验跳过（原文不可读） taskId=${task.taskId} code=${err.code ?? 'UNKNOWN'}\n`,
          );
        }
      }
      return store.setResult(task.taskId, normalizeTenderAnalysis(result, { task, sourceText }));
    },
    async setSessionRef(ref) {
      return store.setSessionRef(task.taskId, ref);
    },
    async countToolCall() {
      task.toolCallCount = await store.incrementToolCall(task.taskId);
      return task.toolCallCount;
    },
    async onSessionStart(sessionId) {
      // 会话一建立就登记，超时/取消才能在轮次结束前中止等待或回收进程
      const startedAt = new Date().toISOString();
      executions.set(sessionId, { sessionId, taskId: task.taskId, startedAt });
      await store.setSessionRef(task.taskId, sessionId);
      await registerExecution(task.taskId, sessionId, startedAt);
    },
  });

  async function runTask(taskId) {
    try {
      let task = await store.get(taskId);
      if (isTerminal(task.state)) return;
      // 只运行本副本持有的任务；无主则先认领，认领失败说明已被其他副本接管
      if (!ownedBySelf(task)) {
        if (!(await claimOwnership(taskId))) return;
        task = await store.get(taskId);
        if (isTerminal(task.state)) return;
      }
      const queuedAt = task.state === S.QUEUED ? Date.parse(task.stateChangedAt ?? '') : NaN;
      task = await store.transition(taskId, S.RUNNING);
      if (Number.isFinite(queuedAt)) metrics.recordQueueWait(Math.max(0, Date.now() - queuedAt) / 1000);
      const startedAt = new Date().toISOString();
      const exec = await runtime.start(ctxFor(task));
      executions.set(exec.sessionId, { sessionId: exec.sessionId, taskId, startedAt });
      await store.setSessionRef(taskId, exec.sessionId);
      await registerExecution(taskId, exec.sessionId, startedAt);
      await store.emit(taskId, 'AGENT_STEP_STARTED', { step: 'runtime-attached', sessionId: exec.sessionId });
    } catch (err) {
      // 超时/取消已写入终态并上报过 ERROR_RAISED，迟到的运行时失败不再重复推进
      const current = await store.get(taskId);
      if (isTerminal(current.state)) return;
      // 运行时侧的等待超时可能早于网关计时器毫秒级触发，统一收敛为 TIMEOUT
      if (err.code === 'GW_TASK_TIMEOUT') {
        await onTaskTimeout(taskId);
        return;
      }
      // 进程池排队超时是内部码，对外统一为 GW_QUEUE_TIMEOUT
      const code = err.code === 'GW_DSH_QUEUE_TIMEOUT' ? 'GW_QUEUE_TIMEOUT' : (err.code ?? 'GW_UPSTREAM_ERROR');
      console.error('[gateway] task failed', taskId, code, err.message?.slice?.(0, 200) ?? '');
      await store.emit(taskId, 'ERROR_RAISED', { code, message: err.message });
      const latest = await store.get(taskId);
      if (!isTerminal(latest.state)) await store.transition(taskId, S.FAILED, { errorCode: code });
    }
  }

  // 结果原子写的临时文件：`.<name>.<pid>.<hex>.tmp`，进程崩溃后可能残留
  async function cleanupResultTempFiles() {
    let entries;
    try {
      entries = await readdir(resultRoot, { withFileTypes: true });
    } catch (err) {
      if (err.code !== 'ENOENT') console.error('[gateway] cleanup temp scan', err.code ?? err.message);
      return 0;
    }
    let removed = 0;
    for (const entry of entries) {
      if (!entry.isFile() || !/^\..+\.\d+\.[0-9a-f]+\.tmp$/.test(entry.name)) continue;
      try {
        await rm(path.join(resultRoot, entry.name), { force: true });
        removed += 1;
      } catch (err) {
        console.error('[gateway] cleanup temp file', entry.name, err.code ?? err.message);
      }
    }
    return removed;
  }

  // DSH 进程真正退出后收口执行记录：取消/超时任务在此才写入 process_exited_at，
  // 同时丢弃已进终态任务迟到的结果文件，避免被后续查询误读。
  async function onRuntimeProcessExit(info) {
    const executionId = taskExecutions.get(info.taskId);
    if (executionId) {
      taskExecutions.delete(info.taskId);
      try {
        await taskRepository.finishExecution(executionId, {
          endedAt: info.processExitedAt ?? new Date().toISOString(),
          exitCode: info.exitCode ?? (info.signal ? null : 0),
          cancelRequestedAt: info.cancelRequestedAt ?? null,
          processExitedAt: info.processExitedAt ?? null,
        });
      } catch (err) {
        console.error('[gateway] finishExecution(exit)', err.code ?? err.message);
      }
    }
    try {
      const task = await store.get(info.taskId);
      if (!task || (task.state !== S.CANCELLED && task.state !== S.TIMEOUT)) return;
      await rm(path.join(resultRoot, `${path.basename(info.taskId)}.json`), { force: true });
    } catch (err) {
      console.error('[gateway] discard late result', err.code ?? err.message);
    }
  }

  if (runtime && 'onProcessExit' in runtime) runtime.onProcessExit = onRuntimeProcessExit;

  // 接管单个任务：只关闭它的遗留执行记录，避免多副本启动时误伤其他副本的运行中任务
  async function recoverOwnedTask(task, summary) {
    if (!task || isTerminal(task.state)) return;
    const at = new Date().toISOString();
    try {
      summary.executionsClosed += await taskRepository.closeOpenExecutions(at, { taskIds: [task.taskId] });
    } catch (err) {
      console.error('[gateway] closeOpenExecutions', err.code ?? err.message);
    }

    try {
      if (task.state === S.AUTHORIZED || task.state === S.QUEUED) {
        let current = task;
        if (current.state === S.AUTHORIZED) current = await store.transition(current.taskId, S.QUEUED);
        if (resolveTimeoutAt(current) <= Date.now()) {
          await onTaskTimeout(current.taskId);
          summary.timedOut.push(current.taskId);
          return;
        }
        // 新进程没有建任务时的内存 scope，重新入队前从磁盘加载，避免工具侧误判越界
        if (!taskScopes.has(current.taskId)) {
          const scope = await loadScopeForTask(current.taskId, scopeRoot);
          if (scope) taskScopes.set(current.taskId, scope);
        }
        await armTaskTimeout(current);
        await store.emit(current.taskId, 'TASK_STATE_CHANGED', {
          from: current.state,
          to: current.state,
          recovered: true,
          reason: 'GATEWAY_RESTART_REQUEUED',
        });
        setImmediate(() => {
          runTask(current.taskId).catch((err) => console.error('[gateway] recovered runTask', err.code ?? err.message));
        });
        summary.requeued.push(current.taskId);
        return;
      }

      if (task.state === S.WAITING_APPROVAL && approvalTimeoutMs > 0) {
        const unresolved = task.approvals.filter((a) => !a.resolved);
        if (unresolved.length > 0) {
          // 优先沿用落库时间；老任务没有该字段时按原审批请求时间补算一次，不使用重启时刻
          let approvalTimeoutAt = task.approvalTimeoutAt;
          if (!approvalTimeoutAt) {
            const computed = computeApprovalTimeoutAt(task, unresolved.at(-1).requestedAt);
            approvalTimeoutAt = computed == null ? null : new Date(computed).toISOString();
          }
          if (approvalTimeoutAt) {
            if (Date.parse(approvalTimeoutAt) <= Date.now()) {
              await onApprovalTimeout(task.taskId);
              summary.timedOut.push(task.taskId);
              return;
            }
            // 审批恢复后若人工放行，任务仍需任务级超时兜底，不能因重启丢失定时器
            await armTaskTimeout(task);
            await armApprovalTimeout(task, { timeoutAt: approvalTimeoutAt });
            await store.emit(task.taskId, 'TASK_STATE_CHANGED', {
              from: task.state,
              to: task.state,
              recovered: true,
              reason: 'APPROVAL_TIMEOUT_REARMED',
            });
            summary.approvalWaiting.push(task.taskId);
            return;
          }
        }
      }

      if (task.state === S.WAITING_APPROVAL) {
        for (const approval of task.approvals) {
          if (approval.resolved) continue;
          await store.resolveApproval(task.taskId, {
            approvalId: approval.approvalId,
            decision: 'reject',
            reviewerId: 'system',
            reason: '网关重启，未决审批自动失效',
          });
        }
      }
      await store.transition(task.taskId, S.FAILED, { errorCode: 'GW_RECOVERED_ORPHAN' });
      await store.emit(task.taskId, 'ERROR_RAISED', {
        code: 'GW_RECOVERED_ORPHAN',
        message: `网关重启，${task.state} 任务的原运行进程已丢失，无法自动恢复；如需重跑请新建任务`,
        previousState: task.state,
      });
      summary.failed.push(task.taskId);
    } catch (err) {
      console.error('[gateway] recover task', task.taskId, err.code ?? err.message);
    }
  }

  // 重启恢复：只接管无主或心跳过期的任务；其他副本持有且心跳新鲜的任务必须跳过。
  async function recoverTasks() {
    const summary = {
      scanned: 0,
      skipped: 0,
      requeued: [],
      timedOut: [],
      approvalWaiting: [],
      failed: [],
      executionsClosed: 0,
      tempFilesRemoved: 0,
    };
    const unfinished = await taskRepository.listUnfinished();
    summary.scanned = unfinished.length;

    for (const listed of unfinished) {
      try {
        const task = await store.get(listed.taskId);
        if (!task || isTerminal(task.state)) continue;
        if (!ownedBySelf(task) && !(await claimOwnership(task.taskId))) {
          summary.skipped += 1;
          continue;
        }
        await recoverOwnedTask(await store.get(task.taskId), summary);
      } catch (err) {
        console.error('[gateway] recover task', listed.taskId, err.code ?? err.message);
      }
    }

    summary.tempFilesRemoved = await cleanupResultTempFiles();
    return summary;
  }

  // 周期扫描：只接管心跳超过租约的任务，用于副本崩溃后无人恢复的场景
  async function sweepOrphanedTasks() {
    if (draining) return { scanned: 0, claimed: [], summary: null };
    const unfinished = await taskRepository.listUnfinished();
    const summary = {
      scanned: unfinished.length,
      skipped: 0,
      requeued: [],
      timedOut: [],
      approvalWaiting: [],
      failed: [],
      executionsClosed: 0,
      tempFilesRemoved: 0,
    };
    const claimed = [];
    for (const task of unfinished) {
      if (ownedBySelf(task)) continue;
      if (isOwnershipFresh(task)) {
        summary.skipped += 1;
        continue;
      }
      if (!(await claimOwnership(task.taskId))) {
        summary.skipped += 1;
        continue;
      }
      claimed.push(task.taskId);
      await recoverOwnedTask(await store.get(task.taskId), summary);
    }
    summary.tempFilesRemoved = await cleanupResultTempFiles();
    return { scanned: summary.scanned, claimed, summary };
  }

  // 排空等待：本副本名下未终结任务清零或超时；排队/运行任务不被主动取消，留给另一副本接管
  async function waitForIdle({ timeoutMs = 20000, pollMs = 200 } = {}) {
    const deadline = Date.now() + Math.max(0, Number(timeoutMs) || 0);
    for (;;) {
      let remaining = 0;
      try {
        const unfinished = await taskRepository.listUnfinished();
        remaining = unfinished.filter((task) => task.ownerInstanceId === busInstanceId).length;
      } catch (err) {
        return { idle: false, remaining: null, active: null, reason: err.code ?? err.message };
      }
      const stats = runtime.stats ?? null;
      const active = stats ? (stats.active ?? 0) + (stats.queued ?? 0) : null;
      if (remaining === 0 && (active == null || active === 0)) return { idle: true, remaining: 0, active };
      if (Date.now() >= deadline) return { idle: false, remaining, active };
      await new Promise((resolve) => setTimeout(resolve, pollMs));
    }
  }

  function closeSse() {
    for (const res of [...sseClients]) {
      try {
        res.end();
      } catch {
        /* 连接已断开 */
      }
    }
    sseClients.clear();
  }

  const replicaName = process.env.HOSTNAME ?? null;
  const stateStoreName = taskRepository.constructor?.name === 'MySqlTaskRepository' ? 'mysql' : 'memory';

  function runtimeProcesses() {
    const stats = runtime.stats ?? null;
    if (!stats) return null;
    return {
      active: stats.active ?? 0,
      queued: stats.queued ?? 0,
      max: runtime.pool?.maxProcesses ?? null,
      byTenant: stats.byTenant ?? {},
    };
  }

  async function withTimeout(promise, ms, code = 'GW_PROBE_TIMEOUT') {
    let timer;
    try {
      return await Promise.race([
        promise,
        new Promise((_, reject) => {
          timer = setTimeout(() => reject(Object.assign(new Error(`${code} after ${ms}ms`), { code })), ms);
          timer.unref?.();
        }),
      ]);
    } finally {
      clearTimeout(timer);
    }
  }

  const server = http.createServer(async (req, res) => {
    const url = new URL(req.url, 'http://localhost');
    const p = url.pathname.replace(/\/+$/, '') || '/';

    try {
      if (url.pathname === '/apps' || url.pathname.startsWith('/apps/')) {
        return await handleAppProxy(req, res, url);
      }

      if (req.method === 'GET' && p === '/healthz') {
        // 存活探针不依赖 MySQL：数据库故障时由 /readyz 摘流，避免重启所有 Pod
        let tasks = null;
        let taskStates = {};
        let queuedOldestAgeSeconds = null;
        let dbError = null;
        try {
          // 一次 list 同时服务计数与排队时长，避免探针产生额外 DB 往返
          const list = await store.list();
          tasks = list.length;
          taskStates = countTasksByState(list);
          queuedOldestAgeSeconds = oldestQueuedAgeSeconds(list);
        } catch (err) {
          dbError = err.code ?? err.message;
        }
        return send(res, 200, {
          ok: true,
          instanceId: busInstanceId,
          replica: replicaName,
          runtime: runtime.name,
          stateStore: stateStoreName,
          draining,
          tasks,
          taskStates,
          queuedOldestAgeSeconds,
          dbError,
          processes: runtimeProcesses(),
        });
      }

      // Prometheus 文本指标：与 /healthz 一样不鉴权，供监控探针采集
      if (req.method === 'GET' && p === '/metrics') {
        let taskStates = {};
        let toolCalls = 0;
        let storeError = null;
        try {
          const list = await store.list();
          taskStates = countTasksByState(list);
          for (const task of list) {
            const n = Number(task?.toolCallCount);
            if (Number.isFinite(n) && n > 0) toolCalls += n;
          }
        } catch (err) {
          // 状态存储故障时仍返回 200，只暴露错误码，避免探针把网关判死
          storeError = err.code ?? err.message;
          taskStates = {};
          toolCalls = 0;
        }
        const processes = runtimeProcesses() ?? { active: 0, queued: 0, max: null };
        const body = renderMetrics({
          draining,
          taskStates,
          storeError,
          processes,
          toolCalls,
          metrics,
          approvalsPending: pendingApprovals.size,
          instance: { runtime: runtime.name, state_store: stateStoreName, replica: replicaName },
        });
        res.writeHead(200, { 'content-type': 'text/plain; version=0.0.4; charset=utf-8' });
        return res.end(body);
      }

      if (req.method === 'GET' && p === '/readyz') {
        const checks = { draining: !draining, recovered: ready, db: false, redis: 'disabled', pool: true };
        try {
          checks.db = Boolean(await withTimeout(taskRepository.ping(), 2000));
        } catch (err) {
          checks.dbError = err.code ?? err.message;
        }
        if (eventBroadcaster?.ping) {
          try {
            checks.redis = Boolean(await withTimeout(eventBroadcaster.ping(), 2000));
          } catch (err) {
            checks.redis = false;
            checks.redisError = err.code ?? err.message;
          }
        }
        if (runtime.pool?.closed) checks.pool = false;
        const ok = checks.draining && checks.recovered && checks.db && checks.redis !== false && checks.pool;
        return send(res, ok ? 200 : 503, {
          ok,
          instanceId: busInstanceId,
          replica: replicaName,
          draining,
          checks,
        });
      }

      // 文件接入（POC 用 JSON 承载内容，生产改为对象存储直传）
      if (req.method === 'POST' && p === '/internal/files') {
        const body = await readBody(req);
        const callerTenant = req.headers['x-inloe-tenant'];
        assertTenant(callerTenant, body.tenantId ?? callerTenant);
        if (!body.filename || typeof body.content !== 'string') {
          throw new GatewayError('GW_BAD_REQUEST', 400, 'filename 与 content 必填');
        }
        const filename = String(body.filename);
        if (filename.length > 128 || filename !== path.basename(filename) || /[/\\\0\r\n]/.test(filename)) {
          throw new GatewayError('GW_INVALID_FILENAME', 400, 'filename 只能是单层文件名');
        }
        const size = Buffer.byteLength(body.content);
        if (size > LIMITS.maxDocumentBytes) {
          throw new GatewayError('GW_FILE_TOO_LARGE', 413, `文件超过上限 ${LIMITS.maxDocumentBytes} 字节`);
        }
        await mkdir(storageRoot, { recursive: true });
        const fileId = `file_${randomUUID().replace(/-/g, '').slice(0, 12)}${path.extname(filename)}`;
        await writeFile(path.join(storageRoot, path.basename(fileId)), body.content, { encoding: 'utf8', mode: 0o600 });
        const hash = createHash('sha256').update(body.content).digest('hex').slice(0, 16);
        try {
          await writeFileOwner({ ownersRoot, fileId, tenantId: callerTenant, filename, size, hash });
        } catch (err) {
          await rm(path.join(storageRoot, path.basename(fileId)), { force: true }).catch(() => {});
          throw err;
        }
        return send(res, 201, { fileId, filename, size, hash });
      }

      if (req.method === 'POST' && p === '/internal/agent/tasks') {
        // 排空中不再接新单：K8s 已摘流，兜底拒绝 keep-alive/直连请求
        if (draining) throw new GatewayError('GW_DRAINING', 503, '网关正在排空，请转发至其他副本或稍后重试');
        const body = await readBody(req);
        const callerTenant = req.headers['x-inloe-tenant'];
        assertTenant(callerTenant, body.tenantId);
        assertAgentProfile(body.agentProfile);
        assertTaskProfile(body.taskType, body.agentProfile);
        // 行业方案数字员工属于通用域，不绑定招采项目；招采域仍按 PROJECT_ACL 校验
        const projectId = resolveTaskProject(body.tenantId, body.projectId, body.agentProfile);
        const creatorRaw = req.headers['x-inloe-creator'];
        const createdBy = typeof creatorRaw === 'string' && creatorRaw.trim() ? creatorRaw.trim() : null;
        if (createdBy && (createdBy.length > 64 || !/^[A-Za-z0-9_.@-]+$/.test(createdBy))) {
          throw new GatewayError('GW_BAD_REQUEST', 400, 'x-inloe-creator 格式非法');
        }
        const orgRaw = req.headers['x-inloe-org'];
        const orgId = typeof orgRaw === 'string' && orgRaw.trim() ? orgRaw.trim() : null;
        if (orgId && (orgId.length > 32 || !/^[A-Za-z0-9_-]+$/.test(orgId))) {
          throw new GatewayError('GW_BAD_REQUEST', 400, 'x-inloe-org 格式非法');
        }
        const allowlist = resolveToolAllowlist(body.context?.toolAllowlist, body.agentProfile, body.taskType);

        // 幂等重放不再校验文件与截止时间（可能已被清理/时间已过）；新任务在入队前完成校验
        const existing = body.clientRequestId
          ? await store.findByRequestId(body.tenantId, body.clientRequestId)
          : null;
        const willReplay = Boolean(existing);
        const input = body.input ?? {};
        const deadlineAt = willReplay ? null : resolveDeadlineAt(body.context?.deadlineAt);
        const checklist = willReplay ? null : normalizeChecklistInput(body.context?.checklist);
        const modelProviderId = willReplay ? null : normalizeModelProviderId(body.context?.modelProviderId);
        const modelName = willReplay ? null : normalizeModelName(body.context?.model);
        const fileIds = willReplay
          ? (input.fileIds ?? [])
          : await validateTaskFiles({
              storageRoot,
              ownersRoot,
              fileIds: input.fileIds,
              tenantId: body.tenantId,
            });

        // 租户并发配额：按 gw_task 非终态计数，多副本看到同一口径，不依赖实例内存
        if (!willReplay) {
          const active = await store.countActive(body.tenantId);
          if (active >= maxActiveTasksPerTenant) {
            throw new GatewayError(
              'GW_QUOTA_EXCEEDED',
              429,
              `租户 ${body.tenantId} 活跃任务已达上限 ${maxActiveTasksPerTenant}`,
            );
          }
        }

        let { task, replayed } = await store.create({
          ...body,
          projectId,
          createdBy,
          orgId,
          input: { ...input, fileIds, ...(checklist ? { checklist } : {}) },
          context: { ...(body.context ?? {}), toolAllowlist: allowlist, deadlineAt, modelProviderId, model: modelName },
        });
        if (!replayed) {
          taskScopes.set(task.taskId, await writeScopeForTask({ task, fileIds, scopeRoot }));
          task = await store.transition(task.taskId, S.AUTHORIZED);
          task = await store.transition(task.taskId, S.QUEUED);
          if (!(await claimOwnership(task.taskId))) {
            console.error('[gateway] claim ownership failed for new task', task.taskId);
          }
          await armTaskTimeout(task);
          setImmediate(() => {
            runTask(task.taskId).catch((err) => console.error('[gateway] runTask', err.code ?? err.message));
          });
        } else {
          if (!taskScopes.has(task.taskId)) {
            const scope = await loadScopeForTask(task.taskId, scopeRoot);
            if (scope) taskScopes.set(task.taskId, scope);
          }
          // 幂等重放不接管任务：只有持有副本维护超时，避免非持有副本重复计时/误判超时
          if (!isTerminal(task.state) && ownedBySelf(task)) await armTaskTimeout(task);
        }
        return send(res, replayed ? 200 : 202, {
          taskId: task.taskId,
          state: task.state,
          replayed,
          eventsUrl: `/internal/agent/tasks/${task.taskId}/events`,
        });
      }

      if (req.method === 'GET' && p === '/internal/agent/profiles') {
        const callerTenant = req.headers['x-inloe-tenant'];
        assertTenant(callerTenant, callerTenant);
        const overrides = await solutionSkillStore.listByTenant(callerTenant);
        return send(res, 200, { profiles: applyOverridesToProfiles(listAgentProfiles(), overrides) });
      }

      // 数字员工 Skill 包导入导出、版本历史与使用观测（保留路径，需先于单技能路由匹配）
      {
        const specialMatch = p.match(
          /^\/internal\/agent\/profiles\/([^/]+)\/skills\/(?:(export|import|versions|usage)|versions\/(\d+)\/restore)$/,
        );
        if (specialMatch) {
          const callerTenant = req.headers['x-inloe-tenant'];
          assertTenant(callerTenant, callerTenant);
          let actor = null;
          const actorRaw = req.headers['x-inloe-creator'];
          if (typeof actorRaw === 'string' && actorRaw.trim()) {
            actor = actorRaw.trim();
            if (actor.length > 64 || !/^[A-Za-z0-9_.@-]+$/.test(actor)) {
              throw new GatewayError('GW_BAD_REQUEST', 400, 'x-inloe-creator 格式非法');
            }
          }
          let agentProfile;
          try {
            agentProfile = decodeURIComponent(specialMatch[1]);
          } catch {
            throw new GatewayError('GW_BAD_REQUEST', 400, '路径参数编码非法');
          }
          const profile = skillProfileFor(agentProfile);
          if (!profile) {
            throw new GatewayError('GW_PROFILE_NOT_FOUND', 404, `未注册 Skill 能力的数字员工：${agentProfile}`);
          }
          const action = specialMatch[2] ?? 'restore-version';
          const versionId = specialMatch[3] ? Number(specialMatch[3]) : null;
          const mergedSkills = async () => mergeSolutionSkills(
            profile.skills,
            await solutionSkillStore.list(callerTenant, profile.templateId),
          );
          const basePayload = () => ({
            agentProfile: profile.agentProfile,
            templateId: profile.templateId,
            label: profile.label,
          });
          if (action === 'export') {
            if (req.method !== 'GET') throw new GatewayError('GW_METHOD_NOT_ALLOWED', 405, `不支持的方法：${req.method}`);
            const skills = await mergedSkills();
            return send(res, 200, {
              ...basePayload(),
              format: 'inloe-skill-package',
              version: '1.0',
              exportedAt: new Date().toISOString(),
              skills: skills.map((skill) => ({
                skillId: skill.skillId,
                dshName: skill.dshName,
                name: skill.name,
                description: skill.description,
                instructions: skill.instructions ?? '',
                failureMessage: skill.failureMessage ?? '',
                enabled: Boolean(skill.enabled),
                builtin: Boolean(skill.builtin),
                customized: Boolean(skill.customized),
              })),
            });
          }
          if (action === 'versions') {
            if (req.method !== 'GET') throw new GatewayError('GW_METHOD_NOT_ALLOWED', 405, `不支持的方法：${req.method}`);
            const rawLimit = Number(url.searchParams.get('limit') ?? 20);
            const limit = Number.isInteger(rawLimit) ? Math.max(1, Math.min(50, rawLimit)) : 20;
            const versions = await solutionSkillStore.listVersions(callerTenant, profile.templateId, limit);
            return send(res, 200, { ...basePayload(), versions });
          }
          if (action === 'usage') {
            if (req.method !== 'GET') throw new GatewayError('GW_METHOD_NOT_ALLOWED', 405, `不支持的方法：${req.method}`);
            const usage = await solutionSkillStore.listUsage(callerTenant, profile.templateId);
            const totalCalls = usage.reduce((sum, row) => sum + Number(row.usageCount ?? 0), 0);
            return send(res, 200, { ...basePayload(), usage, totalCalls });
          }
          if (action === 'import') {
            if (req.method !== 'POST') throw new GatewayError('GW_METHOD_NOT_ALLOWED', 405, `不支持的方法：${req.method}`);
            const body = await readBody(req);
            const pkg = body && typeof body.package === 'object' && body.package !== null && body.format == null
              ? body.package
              : body;
            const invalid = (message) => new GatewayError('GW_SKILL_PACKAGE_INVALID', 400, message);
            if (!pkg || typeof pkg !== 'object' || Array.isArray(pkg)) throw invalid('Skill 包必须是 JSON 对象');
            if (pkg.format !== 'inloe-skill-package') throw invalid('Skill 包 format 必须为 inloe-skill-package');
            if (pkg.version !== '1.0') throw invalid('仅支持 inloe-skill-package 版本 1.0');
            if (pkg.templateId != null && pkg.templateId !== profile.templateId) {
              throw invalid(`Skill 包模板不匹配：${pkg.templateId}，当前为 ${profile.templateId}`);
            }
            if (pkg.agentProfile != null && pkg.agentProfile !== profile.agentProfile) {
              throw invalid(`Skill 包数字员工不匹配：${pkg.agentProfile}，当前为 ${profile.agentProfile}`);
            }
            if (!Array.isArray(pkg.skills) || pkg.skills.length === 0) throw invalid('Skill 包的 skills 必须是非空数组');
            if (pkg.skills.length > 100) throw invalid('单次最多导入 100 个技能');
            const dryRun = Boolean(body?.dryRun ?? pkg.dryRun);
            const current = await mergedSkills();
            const pending = [];
            const summary = { total: pkg.skills.length, created: 0, updated: 0, unchanged: 0 };
            const seenSkillIds = new Set();
            const seenDshNames = new Set();
            const reserved = new Set(['export', 'import', 'versions', 'usage', 'reset']);
            for (let index = 0; index < pkg.skills.length; index += 1) {
              const item = pkg.skills[index];
              if (!item || typeof item !== 'object' || Array.isArray(item)) throw invalid(`第 ${index + 1} 项不是对象`);
              const draft = normalizeSkillDraft({
                dshName: item.dshName,
                name: item.name,
                description: item.description,
                instructions: item.instructions,
                enabled: item.enabled,
              });
              if (draft.error) throw invalid(`第 ${index + 1} 项（${item.dshName ?? '未命名'}）：${draft.error}`);
              const value = draft.value;
              if (seenDshNames.has(value.dshName)) throw invalid(`Skill 包内调用名重复：${value.dshName}`);
              seenDshNames.add(value.dshName);
              const existing = current.find((skill) => skill.skillId === item.skillId)
                ?? current.find((skill) => skill.dshName === value.dshName);
              if (existing?.builtin && item.builtin === false) {
                throw invalid(`内置技能不可通过导入转为自定义：${value.dshName}`);
              }
              if (existing && !existing.builtin && item.builtin === true) {
                throw invalid(`自定义技能不可通过导入标记为内置：${value.dshName}`);
              }
              if (existing?.builtin && value.dshName !== existing.dshName) {
                throw invalid(`内置技能调用名不可修改：${existing.dshName}`);
              }
              let targetSkillId;
              if (existing) {
                targetSkillId = existing.skillId;
              } else {
                if (item.builtin === true) throw invalid(`内置技能不存在于当前模板：${value.dshName}`);
                if (reserved.has(value.dshName)) throw invalid(`技能调用名为系统保留名：${value.dshName}`);
                const rawId = typeof item.skillId === 'string' && item.skillId.trim() ? item.skillId.trim() : value.dshName;
                if (!CUSTOM_SKILL_ID_PATTERN.test(rawId) || reserved.has(rawId)) {
                  throw invalid(`自定义技能标识非法：${rawId}`);
                }
                targetSkillId = rawId;
              }
              if (seenSkillIds.has(targetSkillId)) throw invalid(`Skill 包内技能标识重复：${targetSkillId}`);
              seenSkillIds.add(targetSkillId);
              const conflict = current.find((skill) => skill.skillId !== targetSkillId
                && (skill.skillId === targetSkillId || skill.dshName === value.dshName));
              if (conflict) throw invalid(`技能调用名与现有技能冲突：${value.dshName}`);
              const failureMessage = typeof item.failureMessage === 'string'
                ? item.failureMessage.trim().slice(0, 500)
                : existing?.failureMessage ?? '';
              const unchanged = Boolean(existing)
                && existing.dshName === value.dshName
                && existing.name === value.name
                && existing.description === value.description
                && (existing.instructions ?? '') === value.instructions
                && Boolean(existing.enabled) === value.enabled
                && (existing.failureMessage ?? '') === failureMessage;
              if (unchanged) {
                summary.unchanged += 1;
                continue;
              }
              pending.push({
                tenantId: callerTenant,
                templateId: profile.templateId,
                skillId: targetSkillId,
                ...value,
                failureMessage,
                builtin: existing ? existing.builtin : false,
                createdBy: existing ? existing.createdBy ?? actor : actor,
                updatedBy: actor,
              });
              if (existing) summary.updated += 1;
              else summary.created += 1;
            }
            let version = null;
            if (!dryRun && pending.length > 0) {
              for (const row of pending) await solutionSkillStore.upsert(row);
              version = await recordSkillVersion({
                tenantId: callerTenant,
                templateId: profile.templateId,
                action: 'import',
                actor,
                note: `导入 Skill 包：新增 ${summary.created}，更新 ${summary.updated}，未变 ${summary.unchanged}`,
              });
            }
            const fresh = await mergedSkills();
            return send(res, 200, {
              ...basePayload(),
              dryRun,
              summary,
              skills: fresh.map(toPublicSkill),
              version,
            });
          }
          if (action === 'restore-version') {
            if (req.method !== 'POST') throw new GatewayError('GW_METHOD_NOT_ALLOWED', 405, `不支持的方法：${req.method}`);
            const version = Number.isInteger(versionId) && versionId > 0
              ? await solutionSkillStore.getVersion(callerTenant, profile.templateId, versionId)
              : null;
            if (!version) {
              throw new GatewayError('GW_SKILL_VERSION_NOT_FOUND', 404, `Skill 版本不存在：${versionId}`);
            }
            const rows = Array.isArray(version.snapshot) ? version.snapshot : [];
            for (const row of rows) {
              if (!row || typeof row !== 'object'
                || !CUSTOM_SKILL_ID_PATTERN.test(String(row.skillId ?? ''))
                || !/^[a-z0-9]+(?:-[a-z0-9]+)*$/.test(String(row.dshName ?? ''))
                || !row.name || !row.description) {
                throw new GatewayError('GW_SKILL_PACKAGE_INVALID', 400, `版本 #${version.id} 快照损坏，无法恢复`);
              }
            }
            await solutionSkillStore.replaceTemplate(callerTenant, profile.templateId, rows);
            const fresh = await mergedSkills();
            const newVersion = await recordSkillVersion({
              tenantId: callerTenant,
              templateId: profile.templateId,
              action: 'restore',
              actor,
              note: `恢复至版本 #${version.id}`,
              sourceVersionId: version.id,
            });
            return send(res, 200, {
              ...basePayload(),
              restoredFrom: version.id,
              skills: fresh.map(toPublicSkill),
              version: newVersion,
            });
          }
          throw new GatewayError('GW_METHOD_NOT_ALLOWED', 405, `不支持的方法：${req.method}`);
        }
      }

      // 数字员工 Skill 维护：内置技能来自行业方案/招采问数定义（不可删除，可停用/恢复默认），租户覆盖层与自定义技能落库。
      {
        const skillsRootMatch = p.match(/^\/internal\/agent\/profiles\/([^/]+)\/skills(?:\/([^/]+))?(?:\/(reset))?$/);
        if (skillsRootMatch) {
          const callerTenant = req.headers['x-inloe-tenant'];
          assertTenant(callerTenant, callerTenant);
          let actor = null;
          const actorRaw = req.headers['x-inloe-creator'];
          if (typeof actorRaw === 'string' && actorRaw.trim()) {
            actor = actorRaw.trim();
            if (actor.length > 64 || !/^[A-Za-z0-9_.@-]+$/.test(actor)) {
              throw new GatewayError('GW_BAD_REQUEST', 400, 'x-inloe-creator 格式非法');
            }
          }
          const decodePart = (raw) => {
            try {
              return decodeURIComponent(raw);
            } catch {
              throw new GatewayError('GW_BAD_REQUEST', 400, '路径参数编码非法');
            }
          };
          const agentProfile = decodePart(skillsRootMatch[1]);
          const skillId = skillsRootMatch[2] ? decodePart(skillsRootMatch[2]) : null;
          const isReset = Boolean(skillsRootMatch[3]);
          const profile = skillProfileFor(agentProfile);
          if (!profile) {
            throw new GatewayError('GW_PROFILE_NOT_FOUND', 404, `未注册 Skill 能力的数字员工：${agentProfile}`);
          }
          const mergedSkills = async () => mergeSolutionSkills(
            profile.skills,
            await solutionSkillStore.list(callerTenant, profile.templateId),
          );
          const respondSkills = async (status, extra = {}) => {
            const skills = await mergedSkills();
            return send(res, status, {
              agentProfile: profile.agentProfile,
              templateId: profile.templateId,
              label: profile.label,
              skills: skills.map(toPublicSkill),
              ...extra,
            });
          };
          if (skillId == null) {
            if (req.method === 'GET') return await respondSkills(200);
            if (req.method === 'POST') {
              const body = await readBody(req);
              const draft = normalizeSkillDraft({ ...body, enabled: body.enabled ?? true });
              if (draft.error) throw new GatewayError('GW_SKILL_INVALID', 400, draft.error);
              if (['export', 'import', 'versions', 'usage', 'reset'].includes(draft.value.dshName)) {
                throw new GatewayError('GW_SKILL_INVALID', 400, `技能调用名为系统保留名：${draft.value.dshName}`);
              }
              const current = await mergedSkills();
              const newSkillId = draft.value.dshName;
              if (current.some((s) => s.skillId === newSkillId || s.dshName === draft.value.dshName)) {
                throw new GatewayError('GW_SKILL_CONFLICT', 409,
                  `技能标识或调用名已存在：${draft.value.dshName}`);
              }
              await solutionSkillStore.upsert({
                tenantId: callerTenant,
                templateId: profile.templateId,
                skillId: newSkillId,
                ...draft.value,
                builtin: false,
                failureMessage: '',
                updatedBy: actor,
              });
              const version = await recordSkillVersion({
                tenantId: callerTenant,
                templateId: profile.templateId,
                action: 'create',
                actor,
                note: `新增自定义技能 ${newSkillId}`,
              });
              const fresh = await mergedSkills();
              return send(res, 201, {
                agentProfile: profile.agentProfile,
                templateId: profile.templateId,
                label: profile.label,
                skills: fresh.map(toPublicSkill),
                skill: toPublicSkill(fresh.find((s) => s.skillId === newSkillId)),
                version,
              });
            }
            throw new GatewayError('GW_METHOD_NOT_ALLOWED', 405, `不支持的方法：${req.method}`);
          }
          const current = await mergedSkills();
          const existing = current.find((s) => s.skillId === skillId);
          if (isReset) {
            if (req.method !== 'POST') throw new GatewayError('GW_METHOD_NOT_ALLOWED', 405, `不支持的方法：${req.method}`);
            if (!existing) throw new GatewayError('GW_SKILL_NOT_FOUND', 404, `技能不存在：${skillId}`);
            if (!existing.builtin) {
              throw new GatewayError('GW_SKILL_INVALID', 400, '自定义技能不支持恢复默认，请直接删除');
            }
            await solutionSkillStore.delete(callerTenant, profile.templateId, skillId);
            const version = await recordSkillVersion({
              tenantId: callerTenant,
              templateId: profile.templateId,
              action: 'reset',
              actor,
              note: `恢复内置技能默认配置 ${skillId}`,
            });
            const fresh = await mergedSkills();
            return send(res, 200, {
              agentProfile: profile.agentProfile,
              templateId: profile.templateId,
              label: profile.label,
              skills: fresh.map(toPublicSkill),
              skill: toPublicSkill(fresh.find((s) => s.skillId === skillId)),
              version,
            });
          }
          if (req.method === 'PUT') {
            if (!existing) throw new GatewayError('GW_SKILL_NOT_FOUND', 404, `技能不存在：${skillId}`);
            const body = await readBody(req);
            const draft = normalizeSkillDraft(body, existing);
            if (draft.error) throw new GatewayError('GW_SKILL_INVALID', 400, draft.error);
            if (existing.builtin && draft.value.dshName !== existing.dshName) {
              throw new GatewayError('GW_SKILL_INVALID', 400, '内置技能的调用名不可修改');
            }
            if (!existing.builtin && ['export', 'import', 'versions', 'usage', 'reset'].includes(draft.value.dshName)) {
              throw new GatewayError('GW_SKILL_INVALID', 400, `技能调用名为系统保留名：${draft.value.dshName}`);
            }
            if (draft.value.dshName !== existing.dshName
              && current.some((s) => s.dshName === draft.value.dshName && s.skillId !== skillId)) {
              throw new GatewayError('GW_SKILL_CONFLICT', 409, `技能调用名已存在：${draft.value.dshName}`);
            }
            await solutionSkillStore.upsert({
              tenantId: callerTenant,
              templateId: profile.templateId,
              skillId,
              ...draft.value,
              builtin: existing.builtin,
              failureMessage: existing.failureMessage ?? '',
              updatedBy: actor,
            });
            const version = await recordSkillVersion({
              tenantId: callerTenant,
              templateId: profile.templateId,
              action: 'update',
              actor,
              note: `更新技能 ${skillId}`,
            });
            const fresh = await mergedSkills();
            return send(res, 200, {
              agentProfile: profile.agentProfile,
              templateId: profile.templateId,
              label: profile.label,
              skills: fresh.map(toPublicSkill),
              skill: toPublicSkill(fresh.find((s) => s.skillId === skillId)),
              version,
            });
          }
          if (req.method === 'DELETE') {
            if (!existing) throw new GatewayError('GW_SKILL_NOT_FOUND', 404, `技能不存在：${skillId}`);
            if (existing.builtin) {
              throw new GatewayError('GW_BUILTIN_SKILL_DELETE_FORBIDDEN', 400,
                '内置技能不可删除，请改为停用或恢复默认');
            }
            await solutionSkillStore.delete(callerTenant, profile.templateId, skillId);
            const version = await recordSkillVersion({
              tenantId: callerTenant,
              templateId: profile.templateId,
              action: 'delete',
              actor,
              note: `删除自定义技能 ${skillId}`,
            });
            return await respondSkills(200, { deleted: true, skillId, version });
          }
          throw new GatewayError('GW_METHOD_NOT_ALLOWED', 405, `不支持的方法：${req.method}`);
        }
      }

      if (req.method === 'GET' && p === '/internal/agent/approvals') {
        const query = parseApprovalQuery(url.searchParams);
        assertTenant(req.headers['x-inloe-tenant'], query.tenantId);
        if (query.projectId && query.projectId !== GENERAL_PROJECT_ID) {
          assertProject(query.tenantId, query.projectId);
        }
        const { items, hasMore } = await taskRepository.listApprovals(query);
        return send(res, 200, {
          items,
          hasMore,
          nextCursor: hasMore && items.length > 0 ? encodeCursor(items[items.length - 1]) : null,
        });
      }

      let m = p.match(/^\/internal\/agent\/tasks\/([^/]+)$/);
      if (req.method === 'GET' && m) {
        const task = await store.get(m[1]);
        const lastSeq = await bus.lastSeq(task.taskId);
        return send(res, 200, {
          taskId: task.taskId,
          state: task.state,
          stateChangedAt: task.stateChangedAt,
          agentProfile: task.agentProfile,
          approvalRequired: task.approvalRequired,
          approvals: task.approvals,
          sessionRef: task.sessionRef,
          deadlineAt: task.deadlineAt,
          timeoutAt: task.timeoutAt,
          approvalTimeoutAt: task.approvalTimeoutAt ?? null,
          toolCallCount: task.toolCallCount,
          errorCode: task.errorCode,
          result: task.result,
          lastEventId: `evt_${task.taskId}_${String(lastSeq).padStart(6, '0')}`,
        });
      }

      m = p.match(/^\/internal\/agent\/tasks\/([^/]+)\/thinking$/);
      if (req.method === 'GET' && m) {
        const task = await store.get(m[1]);
        const callerTenant = req.headers['x-inloe-tenant'];
        if (callerTenant) assertTenant(callerTenant, task.tenantId);
        let entries = [];
        try {
          const parsed = JSON.parse(
            await readFile(path.join(resultRoot, `${path.basename(task.taskId)}.thinking.json`), 'utf8'),
          );
          if (Array.isArray(parsed?.entries)) entries = parsed.entries;
        } catch (err) {
          if (err.code !== 'ENOENT') throw err;
        }
        return send(res, 200, { taskId: task.taskId, entries });
      }

      m = p.match(/^\/internal\/agent\/tasks\/([^/]+)\/events$/);
      if (req.method === 'GET' && m) {
        const task = await store.get(m[1]);
        const afterSeq = readAfterSeq(url);
        // JSON 形态：供业务侧落库/断点补拉使用；SSE 形态走下面的流式分支
        if (url.searchParams.get('format') === 'json') {
          const cursor = afterSeq ?? 0;
          const lastSeq = await bus.lastSeq(task.taskId);
          return send(res, 200, {
            taskId: task.taskId,
            state: task.state,
            events: await bus.history(task.taskId, { afterSeq: cursor }),
            lastEventId: `evt_${task.taskId}_${String(lastSeq).padStart(6, '0')}`,
          });
        }
        const lastEventId = req.headers['last-event-id'] ?? url.searchParams.get('lastEventId');
        res.writeHead(200, {
          'content-type': 'text/event-stream; charset=utf-8',
          'cache-control': 'no-cache',
          connection: 'keep-alive',
          'x-accel-buffering': 'no',
        });
        res.write(`: connected ${task.taskId}\n\n`);

        let closed = false;
        let unsubscribe = () => {};
        sseClients.add(res);
        const hb = setInterval(() => {
          if (!closed) res.write(': hb\n\n');
        }, 15000);
        req.on('close', () => {
          closed = true;
          clearInterval(hb);
          unsubscribe();
          sseClients.delete(res);
        });

        unsubscribe = await bus.subscribe(
          task.taskId,
          (evt) => {
            if (closed) return;
            res.write(`id: ${evt.eventId}\n`);
            res.write(`event: ${evt.type}\n`);
            res.write(`data: ${JSON.stringify(evt)}\n\n`);
          },
          { lastEventId, afterSeq },
        );
        if (closed) unsubscribe();
        return undefined;
      }

      m = p.match(/^\/internal\/agent\/tasks\/([^/]+)\/cancel$/);
      if (req.method === 'POST' && m) {
        let task = await store.get(m[1]);
        const remoteOwner = !isTerminal(task.state) && ownedElsewhere(task);
        if (!isTerminal(task.state)) {
          // 先自动拒绝未决审批，终态落库后再唤醒运行时侧等待，避免被失败结果抢先
          const { notify } = await rejectPendingApprovals(task, '任务取消，自动拒绝');
          try {
            task = await store.transition(task.taskId, S.CANCELLED);
          } catch (err) {
            if (err.code !== 'GW_STATE_CONFLICT') throw err;
            // 取消与完成/超时竞争：先到的终态生效，不覆盖
            task = await store.get(task.taskId);
            for (const fn of notify) fn();
            return send(res, 200, { taskId: task.taskId, state: task.state, conflict: true });
          }
          for (const fn of notify) fn();
          // 运行进程在其他副本：通过控制面让持有副本唤醒等待并终止进程
          if (remoteOwner) {
            await publishControlSafe({
              type: 'cancel',
              taskId: task.taskId,
              reason: '任务取消，自动拒绝',
            });
          } else if (runtime.cancelTask) runtime.cancelTask(task.taskId, 'cancelled');
          else if (task.sessionRef) runtime.cancel?.(task.sessionRef, 'cancelled');
        }
        return send(res, 200, { taskId: task.taskId, state: task.state });
      }

      m = p.match(/^\/internal\/agent\/tasks\/([^/]+)\/approve$/);
      if (req.method === 'POST' && m) {
        let task = await store.get(m[1]);
        const body = await readBody(req);
        if (!body.approvalId || !body.decision) {
          throw new GatewayError('GW_BAD_REQUEST', 400, 'approvalId 与 decision 必填');
        }
        if (!['approve', 'reject'].includes(body.decision)) {
          throw new GatewayError('GW_BAD_REQUEST', 400, 'decision 取 approve 或 reject');
        }
        // 幂等：已处理过的审批直接回放结果
        const existing = task.approvals.find((a) => a.approvalId === body.approvalId);
        if (existing?.resolved) {
          const latest = await store.get(task.taskId);
          return send(res, 200, { taskId: task.taskId, state: latest.state, replayed: true });
        }
        // 取消/超时与审批并发时，终态已落库：拒绝迟到的批准，禁止把任务迁出终态
        if (isTerminal(task.state)) {
          throw new GatewayError('GW_TASK_TERMINAL', 409, `任务已进入终态 ${task.state}，拒绝审批`);
        }
        const remoteOwner = ownedElsewhere(task);
        const resolved = await store.resolveApproval(task.taskId, body);
        if (resolved.replayed) {
          const latest = await store.get(task.taskId);
          return send(res, 200, { taskId: task.taskId, state: latest.state, replayed: true });
        }
        const approvalRequestedAt = Date.parse(existing?.requestedAt ?? '');
        metrics.recordApproval({
          decision: body.decision,
          mode: 'manual',
          waitSeconds: Number.isFinite(approvalRequestedAt) ? Math.max(0, Date.now() - approvalRequestedAt) / 1000 : 0,
        });
        const resolver = pendingApprovals.get(body.approvalId);
        pendingApprovals.delete(body.approvalId);
        // 审批处理期间任务可能已进入终态：以最新状态为准，不覆盖终态也不报错
        const latest = await store.get(task.taskId);
        if (latest.state === S.WAITING_APPROVAL) {
          try {
            task = await store.transition(task.taskId, S.RUNNING);
          } catch (err) {
            if (err.code !== 'GW_STATE_CONFLICT') throw err;
            task = await store.get(task.taskId);
          }
        } else {
          task = latest;
        }
        if (remoteOwner) {
          // 运行进程在其他副本：唤醒其本地审批等待；状态已在本副本落库
          await publishControlSafe({
            type: 'approval_resolved',
            taskId: task.taskId,
            approvalId: body.approvalId,
            decision: body.decision,
            reviewerId: body.reviewerId,
            reason: body.reason,
          });
        } else {
          resolver?.({ decision: body.decision, reviewerId: body.reviewerId, reason: body.reason });
        }
        return send(res, 200, { taskId: task.taskId, state: task.state });
      }

      m = p.match(/^\/internal\/agent\/sessions\/([^/]+)$/);
      if (req.method === 'GET' && m) {
        const exec = executions.get(m[1]);
        if (!exec) throw new GatewayError('GW_SESSION_NOT_FOUND', 404, `会话不存在：${m[1]}`);
        const lastSeq = await bus.lastSeq(exec.taskId);
        return send(res, 200, {
          ...exec,
          eventCount: (await bus.history(exec.taskId)).length,
          lastEventId: `evt_${exec.taskId}_${String(lastSeq).padStart(6, '0')}`,
        });
      }

      throw new GatewayError('GW_NOT_FOUND', 404, `未实现的路由：${req.method} ${p}`);
    } catch (err) {
      const dbDown = err.status == null && isDbUnavailable(err);
      const status = dbDown ? 503 : (err.status ?? 500);
      const code = dbDown ? 'GW_DB_UNAVAILABLE' : (err.code ?? 'GW_INTERNAL_ERROR');
      if (status >= 500) console.error('[gateway]', code, err.message);
      return send(res, status, {
        error: {
          code,
          message: dbDown ? '状态存储不可用，请稍后重试' : err.message,
        },
      });
    }
  });

  // 启动恢复异步执行；监听前由入口 await ready，避免恢复扫描与新请求并发
  let heartbeatTimer = null;
  let sweepTimer = null;
  function startOwnershipLoops() {
    if (heartbeatTimer) return;
    heartbeatTimer = setInterval(() => {
      store
        .touchOwners(busInstanceId, new Date().toISOString())
        .catch((err) => console.error('[gateway] heartbeat', err.code ?? err.message));
    }, Math.max(1000, Math.floor(ownerLeaseMs / 3)));
    heartbeatTimer.unref?.();
    if (recoverOnStart) {
      sweepTimer = setInterval(() => {
        sweepOrphanedTasks().catch((err) => console.error('[gateway] sweep', err.code ?? err.message));
      }, Math.max(1000, Math.floor(ownerLeaseMs / 2)));
      sweepTimer.unref?.();
    }
  }

  const recovery = recoverOnStart ? recoverTasks() : Promise.resolve(null);
  recovery.catch(() => {}); // 由调用方 await ready 获取真实错误，避免出现未消费 rejection
  const readyPromise = recovery
    .then((summary) => {
      ready = true;
      startOwnershipLoops();
      return summary;
    })
    .catch((err) => {
      ready = false;
      throw err;
    });
  readyPromise.catch(() => {});

  server.gateway = {
    bus,
    store,
    repository: taskRepository,
    skillStore: solutionSkillStore,
    broadcaster: eventBroadcaster,
    instanceId: busInstanceId,
    executions,
    ready: readyPromise,
    recover: recoverTasks,
    sweep: sweepOrphanedTasks,
    waitForIdle,
    closeSse,
    isDraining: () => draining,
    setDraining: (value = true) => {
      draining = Boolean(value);
    },
  };
  server.on('close', () => {
    draining = true;
    if (heartbeatTimer) clearInterval(heartbeatTimer);
    if (sweepTimer) clearInterval(sweepTimer);
    heartbeatTimer = null;
    sweepTimer = null;
    eventBroadcaster?.close?.();
    taskRepository.close?.().catch((err) => console.error('[gateway] repository close', err.message));
    if (!skillStore) solutionSkillStore.close?.().catch((err) => console.error('[gateway] skillStore close', err.message));
    tokenUsage?.flush?.().catch((err) => console.error('[gateway:tokens] flush close', err.code ?? err.message));
  });
  return server;
}

const LEVELS = {
  inloe_project_query: 'T1',
  inloe_document_parse: 'T1',
  inloe_result_submit: 'T3',
  ...BID_TOOL_LEVELS,
};

function levelOf(name) {
  return LEVELS[name] ?? 'T2';
}

export default createGateway;