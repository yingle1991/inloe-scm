/**
 * 状态外置故障注入（W2-A5）
 * 覆盖：MySQL 不可用显式 503、Redis 不可用降级为 DB 回放、重复审批幂等、取消/完成并发收敛。
 * SSE 断线续传与跨副本用例见 event-replay.test.mjs；重启恢复见 recovery.test.mjs。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import path from 'node:path';
import { tmpdir } from 'node:os';
import { mkdtemp, rm } from 'node:fs/promises';
import { rmSync } from 'node:fs';
import { request, socketPathFor, cleanupSocket, jsonHeaders } from './uds-client.mjs';

// 插件沙箱在模块加载时读取存储根，先固定环境再动态加载网关与运行时
const ROOT = await mkdtemp(path.join(tmpdir(), 'inloe-fault-'));
process.env.INLOE_STORAGE_ROOT = path.join(ROOT, 'files');
process.env.INLOE_RESULT_ROOT = path.join(ROOT, 'results');
process.on('exit', () => {
  try {
    rmSync(ROOT, { recursive: true, force: true });
  } catch {
    /* 进程退出时尽力清理 */
  }
});

const { default: createGateway } = await import('../src/server.mjs');
const { default: MockRuntime } = await import('../src/runtime/mock.mjs');
const { MySqlTaskRepository } = await import('../src/store/mysql.mjs');
const { MemoryTaskRepository } = await import('../src/store/memory.mjs');
const { RedisBroadcaster } = await import('../src/broadcast/redis.mjs');
const { S } = await import('../src/stateMachine.mjs');

const TENANT = 'tenant_001';
const FIXTURE = '第二章 资格要求\n2.1 投标人须具备市政公用工程施工总承包一级资质。';

async function boot(t, tag, options = {}) {
  const sock = socketPathFor(`fault-${tag}`);
  const scopeRoot = path.join(ROOT, `scopes-${tag}`);
  const server = createGateway({
    runtime: options.runtime ?? new MockRuntime({ stepDelayMs: 10 }),
    storageRoot: process.env.INLOE_STORAGE_ROOT,
    ownersRoot: path.join(ROOT, 'owners'),
    resultRoot: process.env.INLOE_RESULT_ROOT,
    scopeRoot,
    ...options,
  });
  await new Promise((r) => server.listen(sock, r));
  t.after(async () => {
    server.closeAllConnections?.();
    await new Promise((resolve) => server.close(resolve));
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
    clientRequestId: `req-fault-${Math.random().toString(36).slice(2)}`,
    input: { fileIds: [] },
    context: { approvalRequired: false, knowledgeScope: 'project' },
    ...over,
  };
}

async function createTaskWithFixture(sock, headers, over = {}) {
  const uploaded = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/files',
    headers,
    body: { filename: 'fault.txt', content: FIXTURE },
  });
  return request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers,
    body: taskBody({ input: { fileIds: [uploaded.json.fileId] }, ...over }),
  });
}

async function waitState(sock, headers, taskId, states, timeoutMs = 4000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    const r = await request({ socketPath: sock, path: `/internal/agent/tasks/${taskId}`, headers });
    if (states.includes(r.json.state)) return r.json;
    await new Promise((resolve) => setTimeout(resolve, 15));
  }
  const last = await request({ socketPath: sock, path: `/internal/agent/tasks/${taskId}`, headers });
  throw new Error(`等待状态 ${states.join('/')} 超时，当前 ${last.json?.state}`);
}

test('MySQL 不可用：建任务与查询返回 503 GW_DB_UNAVAILABLE', async (t) => {
  const repository = new MySqlTaskRepository({
    env: {
      ...process.env,
      INLOE_DB_HOST: '127.0.0.1',
      INLOE_DB_PORT: '1',
      INLOE_DB_USER: 'root',
      INLOE_DB_PASSWORD: 'unused',
      INLOE_DB_NAME: 'inloe',
    },
  });
  const { sock, headers } = await boot(t, 'mysql-down', { repository, recoverOnStart: false });

  const created = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers,
    body: taskBody({ clientRequestId: `req-fault-mysql-${Date.now()}` }),
  });
  assert.equal(created.status, 503);
  assert.equal(created.json.error.code, 'GW_DB_UNAVAILABLE');

  const fetched = await request({ socketPath: sock, path: '/internal/agent/tasks/task_missing', headers });
  assert.equal(fetched.status, 503);
  assert.equal(fetched.json.error.code, 'GW_DB_UNAVAILABLE');

  await repository.close();
});

test('Redis 不可用：SSE 退化为 DB 回放，广播失败不影响事件提交', async (t) => {
  const repository = new MemoryTaskRepository();
  const errors = [];
  const broadcaster = new RedisBroadcaster({
    url: 'redis://127.0.0.1:1',
    instanceId: 'fault-instance',
    onError: (err) => errors.push(err.code ?? err.message),
  });
  const server = createGateway({ runtime: new MockRuntime(), repository, broadcaster, recoverOnStart: false });
  t.after(async () => {
    broadcaster.close();
    await new Promise((resolve) => server.close(resolve));
  });

  const now = new Date().toISOString();
  const task = {
    taskId: 'task_fault_redis_0001',
    tenantId: TENANT,
    projectId: 'project_001',
    taskType: 'BID_DOCUMENT_ANALYSIS',
    agentProfile: 'bid-analysis',
    clientRequestId: 'req-fault-redis-0001',
    state: S.CREATED,
    stateChangedAt: now,
    approvalRequired: false,
    toolAllowlist: [],
    knowledgeScope: 'project',
    deadlineAt: null,
    timeoutAt: null,
    toolCallCount: 0,
    input: { fileIds: [] },
    result: null,
    errorCode: null,
    sessionRef: null,
    approvals: [],
    createdAt: now,
  };
  await repository.createTask(task);
  await repository.appendEvent(task.taskId, { type: 'AGENT_STEP_STARTED', payload: { step: 1 } });
  await repository.appendEvent(task.taskId, { type: 'AGENT_STEP_ENDED', payload: { step: 1 } });

  const received = [];
  const unsubscribe = await server.gateway.bus.subscribe(task.taskId, (evt) => received.push(evt.seq), { afterSeq: 0 });
  assert.deepEqual(received, [1, 2, 3], 'Redis 不通时仍应从 DB 回放已提交事件');

  // 广播失败不抛出：事件已提交，订阅方靠 DB 回放收敛
  await server.gateway.bus.publish({ taskId: task.taskId, eventId: 'evt_fault_redis_0001_000004', seq: 4 });
  assert.ok(errors.length >= 1, 'Redis 连接错误应被上报');
  unsubscribe();
});

test('重复审批：并发生效一次，事件只写一条', async (t) => {
  const { sock, headers } = await boot(t, 'approval');
  const created = await createTaskWithFixture(sock, headers, {
    context: { approvalRequired: true, knowledgeScope: 'project' },
  });
  assert.equal(created.status, 202);
  const taskId = created.json.taskId;

  const waiting = await waitState(sock, headers, taskId, [S.WAITING_APPROVAL]);
  const approvalId = waiting.approvals.find((a) => !a.resolved).approvalId;

  const approve = () =>
    request({
      socketPath: sock,
      method: 'POST',
      path: `/internal/agent/tasks/${taskId}/approve`,
      headers,
      body: { approvalId, decision: 'approve', reviewerId: 'reviewer_fault', reason: '并发审批验证' },
    });
  const results = await Promise.all([approve(), approve()]);
  assert.deepEqual(results.map((r) => r.status), [200, 200]);
  assert.equal(results.filter((r) => r.json.replayed === true).length, 1, '两次审批只有一次真正生效');

  await waitState(sock, headers, taskId, [S.COMPLETED]);
  const events = await request({
    socketPath: sock,
    path: `/internal/agent/tasks/${taskId}/events?format=json`,
    headers,
  });
  const resolved = events.json.events.filter((e) => e.type === 'APPROVAL_RESOLVED');
  assert.equal(resolved.length, 1);
});

test('取消/完成并发：终态只收敛一次', async () => {
  const repository = new MemoryTaskRepository();
  const now = new Date().toISOString();
  const task = {
    taskId: 'task_fault_race_0001',
    tenantId: TENANT,
    projectId: 'project_001',
    taskType: 'BID_DOCUMENT_ANALYSIS',
    agentProfile: 'bid-analysis',
    clientRequestId: 'req-fault-race-0001',
    state: S.CREATED,
    stateChangedAt: now,
    approvalRequired: false,
    toolAllowlist: [],
    knowledgeScope: 'project',
    deadlineAt: null,
    timeoutAt: null,
    toolCallCount: 0,
    input: { fileIds: [] },
    result: null,
    errorCode: null,
    sessionRef: null,
    approvals: [],
    createdAt: now,
  };
  await repository.createTask(task);
  await repository.transition(task.taskId, S.AUTHORIZED);
  await repository.transition(task.taskId, S.QUEUED);
  await repository.transition(task.taskId, S.RUNNING);

  await Promise.allSettled([
    repository.transition(task.taskId, S.CANCELLED),
    repository.setResult(task.taskId, { status: 'succeeded', summary: '并发完成' }),
  ]);

  const final = await repository.getTask(task.taskId);
  assert.ok([S.CANCELLED, S.COMPLETED].includes(final.state));
  const events = await repository.listEvents(task.taskId);
  const terminalEvents = events.filter(
    (e) => e.type === 'TASK_STATE_CHANGED' && [S.CANCELLED, S.COMPLETED].includes(e.payload?.to),
  );
  assert.equal(terminalEvents.length, 1, '终态迁移只能发生一次');
  assert.equal(
    events.filter((e) => e.type === 'RESULT_READY').length,
    final.state === S.COMPLETED ? 1 : 0,
    '取消后迟到结果不得落库',
  );
});
