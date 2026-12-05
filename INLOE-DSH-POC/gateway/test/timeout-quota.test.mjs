/**
 * 任务级超时与配额测试（node:test，走 UDS 真实 HTTP 层）
 * 覆盖：超时转 TIMEOUT + 会话级中止 + 迟到结果丢弃、截止时间校验、
 *       租户活跃任务配额、每任务工具调用配额、审批等待中超时。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import path from 'node:path';
import { tmpdir } from 'node:os';
import { rm } from 'node:fs/promises';
import createGateway from '../src/server.mjs';
import MockRuntime from '../src/runtime/mock.mjs';
import { request, socketPathFor, cleanupSocket, jsonHeaders } from './uds-client.mjs';

const TENANT = 'tenant_001';

async function boot(t, tag, { runtime, ...options } = {}) {
  const sock = socketPathFor(`tq-${tag}`);
  const scopeRoot = path.join(tmpdir(), `inloe-tq-${tag}-${process.pid}-${Math.random().toString(36).slice(2, 6)}`);
  const server = createGateway({ runtime: runtime ?? new MockRuntime({ stepDelayMs: 10 }), scopeRoot, ...options });
  await new Promise((r) => server.listen(sock, r));
  t.after(async () => {
    server.closeAllConnections?.();
    server.close();
    cleanupSocket(sock);
    await rm(scopeRoot, { recursive: true, force: true });
  });
  return { sock, headers: jsonHeaders(TENANT) };
}

function taskBody(over = {}) {
  return {
    tenantId: TENANT,
    projectId: 'project_001',
    taskType: 'BID_DOCUMENT_ANALYSIS',
    agentProfile: 'bid-analysis',
    clientRequestId: `req-${Math.random().toString(36).slice(2)}`,
    input: { fileIds: [] },
    context: { approvalRequired: false, knowledgeScope: 'project' },
    ...over,
  };
}

const FIXTURE = `第二章 资格要求
2.1 投标人须具备市政公用工程施工总承包一级资质。`;

async function uploadFixture(sock, headers) {
  const r = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/files',
    headers,
    body: { filename: 'fixture.txt', content: FIXTURE },
  });
  return r.json.fileId;
}

async function createTask(sock, headers, body) {
  return request({ socketPath: sock, method: 'POST', path: '/internal/agent/tasks', headers, body });
}

async function waitState(sock, headers, taskId, states, timeoutMs = 3000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    const r = await request({ socketPath: sock, path: `/internal/agent/tasks/${taskId}`, headers });
    if (states.includes(r.json.state)) return r.json;
    await new Promise((resolve) => setTimeout(resolve, 15));
  }
  const last = await request({ socketPath: sock, path: `/internal/agent/tasks/${taskId}`, headers });
  throw new Error(`等待状态 ${states.join('/')} 超时，当前 ${last.json.state}`);
}

/** 启动后挂起不结束的运行时；记录取消调用以便断言“只中止本会话” */
function stallingRuntime() {
  const cancelled = [];
  let captured = null;
  return {
    name: 'stall',
    cancelled,
    get captured() {
      return captured;
    },
    async invokeTool() {
      throw new Error('stall runtime 不应调用工具');
    },
    async start(ctx) {
      captured = ctx;
      return { sessionId: `sess_${ctx.task.taskId}` };
    },
    cancel(sessionId, reason) {
      cancelled.push({ sessionId, reason });
    },
  };
}

test('超时：任务转 TIMEOUT、上报 ERROR_RAISED、只中止本会话，迟到结果被丢弃', async (t) => {
  const runtime = stallingRuntime();
  const { sock, headers } = await boot(t, 'timeout', { runtime, taskTimeoutMs: 80 });

  const created = await createTask(sock, headers, taskBody());
  assert.equal(created.status, 202);
  const taskId = created.json.taskId;

  const task = await waitState(sock, headers, taskId, ['TIMEOUT']);
  assert.equal(task.errorCode, 'GW_TASK_TIMEOUT');
  assert.ok(task.timeoutAt, '应记录 timeoutAt');

  assert.equal(runtime.cancelled.length, 1);
  assert.equal(runtime.cancelled[0].sessionId, `sess_${taskId}`);
  assert.equal(runtime.cancelled[0].reason, 'timeout');

  const events = (await request({ socketPath: sock, path: `/internal/agent/tasks/${taskId}/events?format=json`, headers })).json.events;
  assert.ok(events.some((e) => e.type === 'ERROR_RAISED' && e.payload?.code === 'GW_TASK_TIMEOUT'));

  // 运行时在超时后才回传结果：不得改写终态
  runtime.captured.setResult({ taskId, status: 'succeeded', summary: '迟到的结果', clauses: [] });
  const after = await request({ socketPath: sock, path: `/internal/agent/tasks/${taskId}`, headers });
  assert.equal(after.json.state, 'TIMEOUT');
  assert.equal(after.json.result, null);

  // 迟到的审批请求必须被拒且不能击穿网关
  assert.throws(
    () => runtime.captured.awaitApproval({ tool: 'inloe_result_submit', level: 'T3', reason: '迟到' }),
    (err) => err.code === 'GW_TASK_TERMINAL',
  );
  const health = await request({ socketPath: sock, path: '/healthz', headers });
  assert.equal(health.status, 200);
});

test('超时：审批等待中自动拒绝并转 TIMEOUT', async (t) => {
  const { sock, headers } = await boot(t, 'timeout-approval', {
    runtime: new MockRuntime({ stepDelayMs: 5 }),
    taskTimeoutMs: 200,
  });
  const fileId = await uploadFixture(sock, headers);
  const created = await createTask(
    sock,
    headers,
    taskBody({ input: { fileIds: [fileId] }, context: { approvalRequired: true, knowledgeScope: 'project' } }),
  );
  const taskId = created.json.taskId;

  await waitState(sock, headers, taskId, ['WAITING_APPROVAL']);
  const task = await waitState(sock, headers, taskId, ['TIMEOUT']);
  assert.equal(task.errorCode, 'GW_TASK_TIMEOUT');
  assert.equal(task.approvals.length, 1);
  assert.equal(task.approvals[0].decision, 'reject');
  assert.equal(task.approvals[0].reviewerId, 'system');

  const events = (await request({ socketPath: sock, path: `/internal/agent/tasks/${taskId}/events?format=json`, headers })).json.events;
  assert.ok(events.some((e) => e.type === 'APPROVAL_RESOLVED' && e.payload?.decision === 'reject'));
});

test('超时竞态：运行时先报 GW_TASK_TIMEOUT 仍收敛为 TIMEOUT 而非 FAILED', async (t) => {
  const runtime = {
    name: 'wait-timeout',
    async invokeTool() {},
    async start() {
      throw Object.assign(new Error('会话等待超时'), { code: 'GW_TASK_TIMEOUT' });
    },
    cancel() {},
  };
  const { sock, headers } = await boot(t, 'race', { runtime, taskTimeoutMs: 60000 });
  const created = await createTask(sock, headers, taskBody());
  const task = await waitState(sock, headers, created.json.taskId, ['TIMEOUT', 'FAILED']);
  assert.equal(task.state, 'TIMEOUT');
  assert.equal(task.errorCode, 'GW_TASK_TIMEOUT');
});

test('截止时间：非法或已过期返回 400 GW_INVALID_DEADLINE', async (t) => {
  const { sock, headers } = await boot(t, 'deadline', { runtime: stallingRuntime() });

  const bad = await createTask(sock, headers, taskBody({ context: { deadlineAt: 'not-a-date' } }));
  assert.equal(bad.status, 400);
  assert.equal(bad.json.error.code, 'GW_INVALID_DEADLINE');

  const past = await createTask(sock, headers, taskBody({ context: { deadlineAt: new Date(Date.now() - 1000).toISOString() } }));
  assert.equal(past.status, 400);
  assert.equal(past.json.error.code, 'GW_INVALID_DEADLINE');

  const future = new Date(Date.now() + 60000).toISOString();
  const ok = await createTask(sock, headers, taskBody({ context: { deadlineAt: future } }));
  assert.equal(ok.status, 202);
  const detail = await request({ socketPath: sock, path: `/internal/agent/tasks/${ok.json.taskId}`, headers });
  assert.equal(detail.json.deadlineAt, future);
  assert.equal(detail.json.timeoutAt, future);

  await request({ socketPath: sock, method: 'POST', path: `/internal/agent/tasks/${ok.json.taskId}/cancel`, headers });
});

test('配额：租户活跃任务达上限返回 429 GW_QUOTA_EXCEEDED', async (t) => {
  const { sock, headers } = await boot(t, 'quota', { runtime: stallingRuntime(), maxActiveTasksPerTenant: 1 });
  const first = await createTask(sock, headers, taskBody());
  assert.equal(first.status, 202);

  const second = await createTask(sock, headers, taskBody());
  assert.equal(second.status, 429);
  assert.equal(second.json.error.code, 'GW_QUOTA_EXCEEDED');

  // 终态任务不占额度
  await request({ socketPath: sock, method: 'POST', path: `/internal/agent/tasks/${first.json.taskId}/cancel`, headers });
  const third = await createTask(sock, headers, taskBody());
  assert.equal(third.status, 202);
  await request({ socketPath: sock, method: 'POST', path: `/internal/agent/tasks/${third.json.taskId}/cancel`, headers });
});

test('配额：每任务工具调用超限使任务失败并记录错误码', async (t) => {
  const { sock, headers } = await boot(t, 'tool-quota', {
    runtime: new MockRuntime({ stepDelayMs: 5 }),
    maxToolCallsPerTask: 1,
  });
  const created = await createTask(sock, headers, taskBody());
  const taskId = created.json.taskId;

  const task = await waitState(sock, headers, taskId, ['FAILED', 'COMPLETED']);
  assert.equal(task.state, 'FAILED');
  assert.equal(task.errorCode, 'GW_TOOL_QUOTA_EXCEEDED');
  assert.equal(task.toolCallCount, 2);

  const events = (await request({ socketPath: sock, path: `/internal/agent/tasks/${taskId}/events?format=json`, headers })).json.events;
  assert.ok(events.some((e) => e.type === 'TOOL_CALL_ENDED' && e.payload?.errorCode === 'GW_TOOL_QUOTA_EXCEEDED'));
});
