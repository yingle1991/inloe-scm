/**
 * 任务存储与超时路径韧性测试：
 * 事件写入挂起/变慢时，状态迁移与超时收敛不能被事件链拖死；
 * 并发触发超时只能产生一条 ERROR_RAISED；数据库超时对外映射 503。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import path from 'node:path';
import { tmpdir } from 'node:os';
import { mkdtemp, rm } from 'node:fs/promises';
import { randomUUID } from 'node:crypto';
import createGateway from '../src/server.mjs';
import { TaskStore } from '../src/tasks.mjs';
import { MemoryTaskRepository } from '../src/store/memory.mjs';
import { S } from '../src/stateMachine.mjs';
import { request, socketPathFor, cleanupSocket, jsonHeaders } from './uds-client.mjs';

const TENANT = 'tenant_001';

function deferred() {
  let resolve;
  const promise = new Promise((r) => {
    resolve = r;
  });
  return { promise, resolve };
}

class GatedAppendRepository extends MemoryTaskRepository {
  constructor(gatedTypes) {
    super();
    this.gatedTypes = new Set(gatedTypes);
    this.gate = deferred();
    this.hangingStarted = deferred();
  }

  async appendEvent(taskId, event = {}) {
    if (this.gatedTypes.has(event.type)) {
      this.hangingStarted.resolve();
      await this.gate.promise;
    }
    return super.appendEvent(taskId, event);
  }

  release() {
    this.gate.resolve();
  }
}

async function boot(t, tag, { runtime, ...options } = {}) {
  const sock = socketPathFor(`rs-${tag}`);
  const scopeRoot = await mkdtemp(path.join(tmpdir(), `inloe-rs-${tag}-`));
  const server = createGateway({
    runtime: runtime ?? {
      name: 'stub',
      async invokeTool() {},
      async start(ctx) {
        return { sessionId: `sess_${ctx.task.taskId}` };
      },
      cancel() {},
    },
    scopeRoot,
    ...options,
  });
  await new Promise((resolve) => server.listen(sock, resolve));
  t.after(async () => {
    server.closeAllConnections?.();
    server.close();
    cleanupSocket(sock);
    await rm(scopeRoot, { recursive: true, force: true });
  });
  return { sock, headers: jsonHeaders(TENANT), server };
}

function taskBody(over = {}) {
  return {
    tenantId: TENANT,
    projectId: 'project_001',
    taskType: 'BID_DOCUMENT_ANALYSIS',
    agentProfile: 'bid-analysis',
    clientRequestId: `req-rs-${randomUUID()}`,
    input: { fileIds: [] },
    context: { approvalRequired: false, knowledgeScope: 'project' },
    ...over,
  };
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

async function eventsOf(sock, headers, taskId) {
  const r = await request({ socketPath: sock, path: `/internal/agent/tasks/${taskId}/events?format=json`, headers });
  return r.json.events;
}

async function waitForEvent(sock, headers, taskId, predicate, timeoutMs = 2000) {
  const deadline = Date.now() + timeoutMs;
  let events = [];
  while (Date.now() < deadline) {
    events = await eventsOf(sock, headers, taskId);
    if (events.some(predicate)) return events;
    await new Promise((resolve) => setTimeout(resolve, 15));
  }
  return events;
}

test('事件链：单条事件写入挂起不阻塞状态迁移，超时后后续事件仍可落库', async () => {
  const repository = new GatedAppendRepository(['AGENT_THINKING']);
  const store = new TaskStore({
    repository,
    eventFlushTimeoutMs: 25,
    eventWriteTimeoutMs: 220,
    eventPublishTimeoutMs: 25,
  });
  const { task } = await store.create({
    tenantId: TENANT,
    projectId: 'project_001',
    taskType: 'BID_DOCUMENT_ANALYSIS',
    agentProfile: 'bid-analysis',
    input: {},
    context: {},
  });
  await store.transition(task.taskId, S.AUTHORIZED);

  const hung = store.emit(task.taskId, 'AGENT_THINKING', { text: '挂起的写入' });
  hung.catch(() => {});
  await repository.hangingStarted.promise;

  const started = Date.now();
  const moved = await store.transition(task.taskId, S.QUEUED);
  const elapsed = Date.now() - started;
  assert.equal(moved.state, S.QUEUED);
  assert.ok(elapsed < 150, `状态迁移不应等待挂起事件，实际 ${elapsed}ms`);

  await assert.rejects(hung, (err) => err.code === 'GW_EVENT_WRITE_TIMEOUT');

  repository.release();
  const event = await store.emit(task.taskId, 'AGENT_STEP_STARTED', { step: 'after-hang' });
  assert.equal(event.type, 'AGENT_STEP_STARTED');
  const events = await repository.listEvents(task.taskId);
  assert.ok(events.some((e) => e.type === 'AGENT_STEP_STARTED'));
});

test('任务超时：事件写入挂起时仍快速收敛 TIMEOUT，补写后只有一条 ERROR_RAISED', async (t) => {
  const repository = new GatedAppendRepository(['AGENT_THINKING']);
  const runtime = {
    name: 'emit-then-stall',
    async invokeTool() {},
    async start(ctx) {
      ctx.emit('AGENT_THINKING', { text: '挂起的事件' }).catch(() => {});
      return { sessionId: `sess_${ctx.task.taskId}` };
    },
    cancel() {},
  };
  const { sock, headers } = await boot(t, 'hang-event-timeout', {
    repository,
    runtime,
    taskTimeoutMs: 80,
    eventFlushTimeoutMs: 20,
    eventWriteTimeoutMs: 2000,
    eventPublishTimeoutMs: 20,
  });

  const created = await createTask(sock, headers, taskBody());
  assert.equal(created.status, 202);
  const taskId = created.json.taskId;
  await repository.hangingStarted.promise;

  const started = Date.now();
  const timedOut = await waitState(sock, headers, taskId, ['TIMEOUT'], 1000);
  const elapsed = Date.now() - started;
  assert.equal(timedOut.errorCode, 'GW_TASK_TIMEOUT');
  assert.ok(elapsed < 800, `超时收敛不应等待事件写入，实际 ${elapsed}ms`);

  repository.release();
  const events = await waitForEvent(
    sock,
    headers,
    taskId,
    (e) => e.type === 'ERROR_RAISED' && e.payload?.code === 'GW_TASK_TIMEOUT',
  );
  await new Promise((resolve) => setTimeout(resolve, 60));
  const latest = await eventsOf(sock, headers, taskId);
  assert.equal(
    events.filter((e) => e.type === 'ERROR_RAISED' && e.payload?.code === 'GW_TASK_TIMEOUT').length,
    1,
  );
  assert.equal(
    latest.filter((e) => e.type === 'ERROR_RAISED' && e.payload?.code === 'GW_TASK_TIMEOUT').length,
    1,
  );
});

test('审批超时：事件链挂起时仍自动拒绝并收敛 TIMEOUT', async (t) => {
  const repository = new GatedAppendRepository(['AGENT_THINKING']);
  const runtime = {
    name: 'emit-then-approval',
    async invokeTool() {},
    async start(ctx) {
      ctx.emit('AGENT_THINKING', { text: '挂起的事件' }).catch(() => {});
      ctx.awaitApproval({ tool: 'inloe_result_submit', level: 'T3', reason: '确认入库' }).catch(() => {});
      return { sessionId: `sess_${ctx.task.taskId}` };
    },
    cancel() {},
  };
  const { sock, headers, server } = await boot(t, 'hang-event-approval', {
    repository,
    runtime,
    taskTimeoutMs: 60000,
    approvalTimeoutMinutes: 0.003,
    eventFlushTimeoutMs: 20,
    eventWriteTimeoutMs: 2000,
    eventPublishTimeoutMs: 20,
  });

  const created = await createTask(
    sock,
    headers,
    taskBody({ context: { approvalRequired: true, knowledgeScope: 'project' } }),
  );
  const taskId = created.json.taskId;
  await repository.hangingStarted.promise;
  await waitState(sock, headers, taskId, ['WAITING_APPROVAL'], 1000);

  const started = Date.now();
  const timedOut = await waitState(sock, headers, taskId, ['TIMEOUT'], 1500);
  const elapsed = Date.now() - started;
  assert.equal(timedOut.errorCode, 'GW_APPROVAL_TIMEOUT');
  assert.equal(timedOut.approvals.length, 1);
  assert.equal(timedOut.approvals[0].decision, 'reject');
  assert.equal(timedOut.approvals[0].reviewerId, 'SYSTEM');
  assert.equal(timedOut.approvals[0].reason, 'APPROVAL_TIMEOUT');
  assert.ok(elapsed < 1000, `审批超时收敛不应等待事件写入，实际 ${elapsed}ms`);

  repository.release();
  const events = await waitForEvent(
    sock,
    headers,
    taskId,
    (e) => e.type === 'ERROR_RAISED' && e.payload?.code === 'GW_APPROVAL_TIMEOUT',
  );
  assert.equal(
    events.filter((e) => e.type === 'ERROR_RAISED' && e.payload?.code === 'GW_APPROVAL_TIMEOUT').length,
    1,
  );
  assert.equal(server.gateway.repository.audits.filter((a) => a.action === 'APPROVAL_TIMEOUT').length, 1);
});

test('审批超时：数据库瞬时超时重试后仍完成自动拒绝与收敛', async (t) => {
  const repository = new MemoryTaskRepository();
  const baseTransition = repository.transition.bind(repository);
  let failures = 1;
  repository.transition = async (...args) => {
    if (args[2]?.errorCode === 'GW_APPROVAL_TIMEOUT' && failures > 0) {
      failures -= 1;
      throw Object.assign(new Error('数据库操作超时'), { code: 'GW_DB_TIMEOUT' });
    }
    return baseTransition(...args);
  };
  const runtime = {
    name: 'approval-stub',
    async invokeTool() {},
    async start(ctx) {
      ctx.awaitApproval({ tool: 'inloe_result_submit', level: 'T3', reason: '确认入库' }).catch(() => {});
      return { sessionId: `sess_${ctx.task.taskId}` };
    },
    cancel() {},
  };
  const { sock, headers, server } = await boot(t, 'approval-db-retry', {
    repository,
    runtime,
    taskTimeoutMs: 60000,
    approvalTimeoutMinutes: 0.002,
  });
  const created = await createTask(
    sock,
    headers,
    taskBody({ context: { approvalRequired: true, knowledgeScope: 'project' } }),
  );
  const taskId = created.json.taskId;
  await waitState(sock, headers, taskId, ['WAITING_APPROVAL'], 1000);
  const timedOut = await waitState(sock, headers, taskId, ['TIMEOUT'], 2000);
  assert.equal(timedOut.errorCode, 'GW_APPROVAL_TIMEOUT');
  assert.equal(failures, 0, '应至少触发一次数据库超时重试');
  assert.equal(timedOut.approvals[0].decision, 'reject');
  assert.equal(server.gateway.repository.audits.filter((a) => a.action === 'APPROVAL_TIMEOUT').length, 1);
});

test('超时竞态：计时器与运行时 GW_TASK_TIMEOUT 并发只收敛一次', async (t) => {
  const repository = new GatedAppendRepository(['AGENT_THINKING']);
  const runtime = {
    name: 'race-timeout',
    async invokeTool() {},
    async start(ctx) {
      ctx.emit('AGENT_THINKING', { text: '挂起的事件' }).catch(() => {});
      await new Promise((resolve) => setTimeout(resolve, 45));
      throw Object.assign(new Error('运行时等待超时'), { code: 'GW_TASK_TIMEOUT' });
    },
    cancel() {},
  };
  const { sock, headers } = await boot(t, 'race-hang-timeout', {
    repository,
    runtime,
    taskTimeoutMs: 40,
    eventFlushTimeoutMs: 20,
    eventWriteTimeoutMs: 2000,
    eventPublishTimeoutMs: 20,
  });

  const created = await createTask(sock, headers, taskBody());
  const taskId = created.json.taskId;
  await repository.hangingStarted.promise;
  await waitState(sock, headers, taskId, ['TIMEOUT'], 1500);

  repository.release();
  await waitForEvent(sock, headers, taskId, (e) => e.type === 'ERROR_RAISED');
  await new Promise((resolve) => setTimeout(resolve, 100));
  const events = await eventsOf(sock, headers, taskId);
  assert.equal(
    events.filter((e) => e.type === 'ERROR_RAISED' && e.payload?.code === 'GW_TASK_TIMEOUT').length,
    1,
  );
  assert.equal(
    events.filter((e) => e.type === 'TASK_STATE_CHANGED' && e.payload?.to === 'TIMEOUT').length,
    1,
  );
});

test('数据库超时：数据库操作超时对外映射 503 GW_DB_UNAVAILABLE', async (t) => {
  const repository = new MemoryTaskRepository();
  repository.getTask = async () => {
    throw Object.assign(new Error('查询超时'), { code: 'GW_DB_TIMEOUT' });
  };
  const { sock, headers } = await boot(t, 'db-timeout-map', { repository });
  const r = await request({
    socketPath: sock,
    path: '/internal/agent/tasks/task_missing',
    headers,
  });
  assert.equal(r.status, 503);
  assert.equal(r.json.error.code, 'GW_DB_UNAVAILABLE');
});
