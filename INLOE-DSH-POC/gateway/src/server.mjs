/**
 * DSH Gateway HTTP 服务
 * 实现文档 4.2 的六个内部接口 + 文件接入 + SSE 事件流 + 审批应答。
 * 零第三方依赖，Node 18+ 即可跑。
 */
import http from 'node:http';
import path from 'node:path';
import { randomUUID, createHash } from 'node:crypto';
import { mkdir, rm, writeFile } from 'node:fs/promises';
import { TaskStore, GatewayError } from './tasks.mjs';
import { TaskEventBus } from './events.mjs';
import { S, isTerminal } from './stateMachine.mjs';
import { assertTenant, assertProject, resolveToolAllowlist, assertAgentProfile } from './auth.mjs';
import { LIMITS } from '../../plugins/inloe-demo-plugin/src/sandbox.mjs';
import { loadScopeForTask, validateTaskFiles, writeFileOwner, writeScopeForTask } from './scope.mjs';

const JSON_LIMIT = 4 * 1024 * 1024;
const DAY_MS = 24 * 60 * 60 * 1000;

function positiveInt(value, fallback) {
  const n = Number(value);
  return Number.isInteger(n) && n > 0 ? n : fallback;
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

export function createGateway({
  runtime,
  storageRoot = path.resolve(process.cwd(), 'data/files'),
  ownersRoot = process.env.INLOE_FILE_OWNER_ROOT ?? path.resolve(process.cwd(), 'data/file-owners'),
  scopeRoot = process.env.INLOE_SCOPE_ROOT ?? path.resolve(process.cwd(), 'data/scopes'),
  taskTimeoutMs = positiveInt(process.env.INLOE_TASK_TIMEOUT_MS, 300000),
  maxActiveTasksPerTenant = positiveInt(process.env.INLOE_MAX_ACTIVE_TASKS_PER_TENANT, 8),
  maxToolCallsPerTask = positiveInt(process.env.INLOE_MAX_TOOL_CALLS_PER_TASK, 16),
  maxDeadlineMs = positiveInt(process.env.INLOE_MAX_DEADLINE_MS, DAY_MS),
} = {}) {
  const bus = new TaskEventBus();
  const taskTimeouts = new Map();
  const store = new TaskStore({
    bus,
    onTransition(task, _from, to) {
      if (!isTerminal(to)) return;
      const timer = taskTimeouts.get(task.taskId);
      if (timer) clearTimeout(timer);
      taskTimeouts.delete(task.taskId);
    },
  });
  const pendingApprovals = new Map();
  const executions = new Map();
  const taskScopes = new Map();

  function armTaskTimeout(task) {
    if (taskTimeouts.has(task.taskId)) return;
    const requested = task.deadlineAt ? Date.parse(task.deadlineAt) : NaN;
    const timeoutAt = Number.isFinite(requested) ? requested : Date.now() + taskTimeoutMs;
    task.timeoutAt = new Date(timeoutAt).toISOString();
    const timer = setTimeout(() => onTaskTimeout(task.taskId), Math.max(0, timeoutAt - Date.now()));
    timer.unref?.();
    taskTimeouts.set(task.taskId, timer);
  }

  function onTaskTimeout(taskId) {
    const timer = taskTimeouts.get(taskId);
    if (timer) clearTimeout(timer);
    taskTimeouts.delete(taskId);
    const task = store.tasks.get(taskId);
    if (!task || isTerminal(task.state)) return;
    if (![S.QUEUED, S.RUNNING, S.WAITING_APPROVAL].includes(task.state)) return;

    for (const approval of task.approvals) {
      if (approval.resolved) continue;
      approval.resolved = true;
      approval.decision = 'reject';
      approval.reviewerId = 'system';
      approval.reason = '任务超时，自动拒绝';
      approval.resolvedAt = new Date().toISOString();
      const resolver = pendingApprovals.get(approval.approvalId);
      pendingApprovals.delete(approval.approvalId);
      resolver?.({ decision: 'reject', reviewerId: 'system', reason: '任务超时' });
      bus.emit(taskId, 'APPROVAL_RESOLVED', {
        approvalId: approval.approvalId,
        decision: 'reject',
        reviewerId: 'system',
        reason: approval.reason,
      });
    }

    store.transition(taskId, S.TIMEOUT, { errorCode: 'GW_TASK_TIMEOUT' });
    bus.emit(taskId, 'ERROR_RAISED', { code: 'GW_TASK_TIMEOUT', message: `任务超过截止时间 ${task.timeoutAt}` });
    if (task.sessionRef) runtime.cancel?.(task.sessionRef, 'timeout');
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

  const ctxFor = (task) => ({
    task,
    emit(type, payload) {
      return bus.emit(task.taskId, type, payload);
    },
    async tool(name, args) {
      task.toolCallCount += 1;
      const started = bus.emit(task.taskId, 'TOOL_CALL_STARTED', { toolName: name, toolLevel: levelOf(name), caller: task.agentProfile });
      if (task.toolCallCount > maxToolCallsPerTask) {
        bus.emit(task.taskId, 'TOOL_CALL_ENDED', {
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
        bus.emit(task.taskId, 'TOOL_CALL_ENDED', {
          toolName: name,
          toolLevel: out.level,
          durationMs: out.durationMs,
          ok: true,
          startedAt: started.at,
        });
        return out.output;
      } catch (err) {
        bus.emit(task.taskId, 'TOOL_CALL_ENDED', {
          toolName: name,
          toolLevel: levelOf(name),
          ok: false,
          errorCode: err.code ?? 'TOOL_ERROR',
          startedAt: started.at,
        });
        throw err;
      }
    },
    awaitApproval({ tool, level, reason }) {
      // 任务已超时/取消后，DSH 侧可能仍发起审批：直接拒绝，禁止终态迁出
      if (isTerminal(task.state)) {
        throw new GatewayError('GW_TASK_TERMINAL', 409, `任务已进入终态 ${task.state}，拒绝新的审批请求`);
      }
      const approvalId = `apr_${randomUUID().replace(/-/g, '').slice(0, 12)}`;
      const promise = new Promise((resolve) => pendingApprovals.set(approvalId, resolve));
      store.addApproval(task.taskId, { approvalId, tool, level, reason, requestedAt: new Date().toISOString(), resolved: false });
      store.transition(task.taskId, S.WAITING_APPROVAL);
      return { approvalId, promise };
    },
    setResult(result) {
      return store.setResult(task.taskId, result);
    },
    setSessionRef(ref) {
      return store.setSessionRef(task.taskId, ref);
    },
    onSessionStart(sessionId) {
      // 会话一建立就登记，超时/取消才能在轮次结束前中止等待或回收进程
      store.setSessionRef(task.taskId, sessionId);
      executions.set(sessionId, { sessionId, taskId: task.taskId, startedAt: new Date().toISOString() });
    },
  });

  async function runTask(taskId) {
    const task = store.get(taskId);
    try {
      if (isTerminal(task.state)) return;
      store.transition(taskId, S.RUNNING);
      const exec = await runtime.start(ctxFor(task));
      executions.set(exec.sessionId, { sessionId: exec.sessionId, taskId, startedAt: new Date().toISOString() });
      store.setSessionRef(taskId, exec.sessionId);
      bus.emit(taskId, 'AGENT_STEP_STARTED', { step: 'runtime-attached', sessionId: exec.sessionId });
    } catch (err) {
      // 超时/取消已写入终态并上报过 ERROR_RAISED，迟到的运行时失败不再重复推进
      const current = store.get(taskId);
      if (isTerminal(current.state)) return;
      // 运行时侧的等待超时可能早于网关计时器毫秒级触发，统一收敛为 TIMEOUT
      if (err.code === 'GW_TASK_TIMEOUT') {
        onTaskTimeout(taskId);
        return;
      }
      const code = err.code ?? 'GW_UPSTREAM_ERROR';
      bus.emit(taskId, 'ERROR_RAISED', { code, message: err.message });
      if (!isTerminal(store.get(taskId).state)) store.transition(taskId, S.FAILED, { errorCode: code });
    }
  }

  const server = http.createServer(async (req, res) => {
    const url = new URL(req.url, 'http://localhost');
    const p = url.pathname.replace(/\/+$/, '') || '/';

    try {
      if (req.method === 'GET' && p === '/healthz') {
        return send(res, 200, { ok: true, runtime: runtime.name, tasks: store.list().length });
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
        const body = await readBody(req);
        const callerTenant = req.headers['x-inloe-tenant'];
        assertTenant(callerTenant, body.tenantId);
        assertProject(body.tenantId, body.projectId);
        assertAgentProfile(body.agentProfile);
        const allowlist = resolveToolAllowlist(body.context?.toolAllowlist);

        // 幂等重放不再校验文件与截止时间（可能已被清理/时间已过）；新任务在入队前完成校验
        const willReplay = Boolean(body.clientRequestId) && store.byRequestId.has(body.clientRequestId);
        const input = body.input ?? {};
        const deadlineAt = willReplay ? null : resolveDeadlineAt(body.context?.deadlineAt);
        const fileIds = willReplay
          ? (input.fileIds ?? [])
          : await validateTaskFiles({
              storageRoot,
              ownersRoot,
              fileIds: input.fileIds,
              tenantId: body.tenantId,
            });

        // 租户并发配额：只统计未进入终态的任务
        if (!willReplay) {
          const active = store.list({ tenantId: body.tenantId }).filter((t) => !isTerminal(t.state)).length;
          if (active >= maxActiveTasksPerTenant) {
            throw new GatewayError(
              'GW_QUOTA_EXCEEDED',
              429,
              `租户 ${body.tenantId} 活跃任务已达上限 ${maxActiveTasksPerTenant}`,
            );
          }
        }

        const { task, replayed } = store.create({
          ...body,
          input: { ...input, fileIds },
          context: { ...(body.context ?? {}), toolAllowlist: allowlist, deadlineAt },
        });
        if (!replayed) {
          taskScopes.set(task.taskId, await writeScopeForTask({ task, fileIds, scopeRoot }));
          store.transition(task.taskId, S.AUTHORIZED);
          store.transition(task.taskId, S.QUEUED);
          armTaskTimeout(task);
          setImmediate(() => runTask(task.taskId));
        } else {
          if (!taskScopes.has(task.taskId)) {
            const scope = await loadScopeForTask(task.taskId, scopeRoot);
            if (scope) taskScopes.set(task.taskId, scope);
          }
          if (!isTerminal(task.state)) armTaskTimeout(task);
        }
        return send(res, replayed ? 200 : 202, {
          taskId: task.taskId,
          state: task.state,
          replayed,
          eventsUrl: `/internal/agent/tasks/${task.taskId}/events`,
        });
      }

      let m = p.match(/^\/internal\/agent\/tasks\/([^/]+)$/);
      if (req.method === 'GET' && m) {
        const task = store.get(m[1]);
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
          toolCallCount: task.toolCallCount,
          errorCode: task.errorCode,
          result: task.result,
          lastEventId: `evt_${task.taskId}_${String(bus.lastSeq(task.taskId)).padStart(6, '0')}`,
        });
      }

      m = p.match(/^\/internal\/agent\/tasks\/([^/]+)\/events$/);
      if (req.method === 'GET' && m) {
        const task = store.get(m[1]);
        // JSON 形态：供业务侧落库/断点补拉使用；SSE 形态走下面的流式分支
        if (url.searchParams.get('format') === 'json') {
          const afterSeq = Number(url.searchParams.get('afterSeq') ?? 0) || 0;
          const lastSeq = bus.lastSeq(task.taskId);
          return send(res, 200, {
            taskId: task.taskId,
            state: task.state,
            events: bus.history(task.taskId, { afterSeq }),
            lastEventId: `evt_${task.taskId}_${String(lastSeq).padStart(6, '0')}`,
          });
        }
        res.writeHead(200, {
          'content-type': 'text/event-stream; charset=utf-8',
          'cache-control': 'no-cache',
          connection: 'keep-alive',
          'x-accel-buffering': 'no',
        });
        res.write(`: connected ${task.taskId}\n\n`);
        const lastEventId = req.headers['last-event-id'] ?? url.searchParams.get('lastEventId');
        const unsubscribe = bus.subscribe(
          task.taskId,
          (evt) => {
            res.write(`id: ${evt.eventId}\n`);
            res.write(`event: ${evt.type}\n`);
            res.write(`data: ${JSON.stringify(evt)}\n\n`);
          },
          { lastEventId },
        );
        const hb = setInterval(() => res.write(': hb\n\n'), 15000);
        req.on('close', () => {
          clearInterval(hb);
          unsubscribe();
        });
        return undefined;
      }

      m = p.match(/^\/internal\/agent\/tasks\/([^/]+)\/cancel$/);
      if (req.method === 'POST' && m) {
        const task = store.get(m[1]);
        if (!isTerminal(task.state)) {
          store.transition(task.taskId, S.CANCELLED);
          if (task.sessionRef) runtime.cancel?.(task.sessionRef, 'cancelled');
        }
        return send(res, 200, { taskId: task.taskId, state: task.state });
      }

      m = p.match(/^\/internal\/agent\/tasks\/([^/]+)\/approve$/);
      if (req.method === 'POST' && m) {
        const task = store.get(m[1]);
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
          return send(res, 200, { taskId: task.taskId, state: task.state, replayed: true });
        }
        store.resolveApproval(task.taskId, body);
        const resolver = pendingApprovals.get(body.approvalId);
        pendingApprovals.delete(body.approvalId);
        if (task.state === S.WAITING_APPROVAL) store.transition(task.taskId, S.RUNNING);
        resolver?.({ decision: body.decision, reviewerId: body.reviewerId, reason: body.reason });
        return send(res, 200, { taskId: task.taskId, state: store.get(task.taskId).state });
      }

      m = p.match(/^\/internal\/agent\/sessions\/([^/]+)$/);
      if (req.method === 'GET' && m) {
        const exec = executions.get(m[1]);
        if (!exec) throw new GatewayError('GW_SESSION_NOT_FOUND', 404, `会话不存在：${m[1]}`);
        return send(res, 200, {
          ...exec,
          eventCount: bus.history(exec.taskId).length,
          lastEventId: `evt_${exec.taskId}_${String(bus.lastSeq(exec.taskId)).padStart(6, '0')}`,
        });
      }

      throw new GatewayError('GW_NOT_FOUND', 404, `未实现的路由：${req.method} ${p}`);
    } catch (err) {
      const status = err.status ?? 500;
      const code = err.code ?? 'GW_INTERNAL_ERROR';
      if (status >= 500) console.error('[gateway]', code, err.message);
      return send(res, status, { error: { code, message: err.message } });
    }
  });

  server.gateway = { bus, store, executions };
  return server;
}

const LEVELS = {
  inloe_project_query: 'T1',
  inloe_document_parse: 'T1',
  inloe_result_submit: 'T3',
};

function levelOf(name) {
  return LEVELS[name] ?? 'T2';
}

export default createGateway;