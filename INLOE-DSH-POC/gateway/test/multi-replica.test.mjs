/**
 * W2-C1 多副本：任务归属、跨副本查询/审批/取消、SSE 互通、就绪与排空。
 * 默认用共享内存仓储 + 进程内控制面覆盖逻辑；真实 Redis/MySQL 用例按环境变量启用。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import path from 'node:path';
import { tmpdir } from 'node:os';
import { randomUUID } from 'node:crypto';
import { mkdtemp, rm } from 'node:fs/promises';
import createGateway from '../src/server.mjs';
import MockRuntime from '../src/runtime/mock.mjs';
import { MemoryTaskRepository } from '../src/store/memory.mjs';
import { MySqlTaskRepository } from '../src/store/mysql.mjs';
import { RedisBroadcaster } from '../src/broadcast/redis.mjs';
import { S } from '../src/stateMachine.mjs';
import { request, openSse, socketPathFor, cleanupSocket, jsonHeaders } from './uds-client.mjs';

const TENANT = 'tenant_001';
const SQL_ENABLED = process.env.INLOE_TEST_MYSQL === '1';
const REDIS_URL = process.env.INLOE_TEST_REDIS_URL ?? null;
const env = { ...process.env };

const FIXTURE = `第二章 资格要求
2.1 投标人须具备市政公用工程施工总承包一级资质。`;

// 进程内跨副本广播：任务频道 + 控制频道，行为对齐 RedisBroadcaster 的 origin 过滤
class MemoryHub {
  constructor() {
    this.taskHandlers = new Map();
    this.controlHandlers = new Set();
  }
}

class MemoryBroadcaster {
  constructor(hub, instanceId) {
    this.hub = hub;
    this.instanceId = instanceId;
    this.taskSubs = new Map();
    this.controlSubs = new Set();
  }

  async publish(taskId, payload) {
    const set = this.hub.taskHandlers.get(taskId);
    if (!set) return;
    const message = { ...payload, origin: this.instanceId };
    for (const entry of [...set]) {
      if (entry.owner === this.instanceId) continue;
      await entry.handler(message);
    }
  }

  async subscribe(taskId, handler) {
    const entry = { owner: this.instanceId, handler };
    const set = this.hub.taskHandlers.get(taskId) ?? new Set();
    set.add(entry);
    this.hub.taskHandlers.set(taskId, set);
    this.taskSubs.set(handler, { taskId, entry });
    return () => {
      set.delete(entry);
      if (set.size === 0) this.hub.taskHandlers.delete(taskId);
      this.taskSubs.delete(handler);
    };
  }

  async publishControl(payload) {
    const message = { ...payload, origin: this.instanceId };
    for (const entry of [...this.hub.controlHandlers]) {
      if (entry.owner === this.instanceId) continue;
      await entry.handler(message);
    }
  }

  async subscribeControl(handler) {
    const entry = { owner: this.instanceId, handler };
    this.hub.controlHandlers.add(entry);
    this.controlSubs.add(entry);
    return () => {
      this.hub.controlHandlers.delete(entry);
      this.controlSubs.delete(entry);
    };
  }

  async ping() {
    return true;
  }

  close() {
    for (const [handler, { taskId, entry }] of this.taskSubs) {
      this.hub.taskHandlers.get(taskId)?.delete(entry);
      this.taskSubs.delete(handler);
    }
    for (const entry of this.controlSubs) this.hub.controlHandlers.delete(entry);
    this.controlSubs.clear();
  }
}

class CountingRuntime extends MockRuntime {
  constructor(opts) {
    super(opts);
    this.starts = [];
    this.cancelledSessions = [];
  }

  async start(ctx) {
    this.starts.push(ctx.task.taskId);
    return super.start(ctx);
  }

  cancel(sessionId) {
    this.cancelledSessions.push(sessionId);
    return super.cancel(sessionId);
  }
}

class SilentRuntime {
  constructor() {
    this.name = 'silent';
    this.starts = [];
  }

  async start(ctx) {
    this.starts.push(ctx.task.taskId);
    return { sessionId: `sess_stub_${this.starts.length}` };
  }

  cancel() {}
}

async function boot(t, { tag, repository, broadcaster, runtime, instanceId, recoverOnStart = false, ownerLeaseMs = 5000 }) {
  const sock = socketPathFor(tag);
  const scopeRoot = path.join(tmpdir(), `inloe-c1-${tag}-${process.pid}-${randomUUID().slice(0, 6)}`);
  const server = createGateway({
    runtime: runtime ?? new CountingRuntime({ stepDelayMs: 10 }),
    repository,
    broadcaster,
    instanceId,
    scopeRoot,
    taskTimeoutMs: 30000,
    maxActiveTasksPerTenant: 32,
    ownerLeaseMs,
    recoverOnStart,
  });
  await new Promise((resolve) => server.listen(sock, resolve));
  await server.gateway.ready;
  t.after(async () => {
    server.closeAllConnections?.();
    if (server.listening) await new Promise((resolve) => server.close(resolve));
    cleanupSocket(sock);
    await rm(scopeRoot, { recursive: true, force: true });
  });
  return { server, sock, headers: jsonHeaders(TENANT) };
}

async function upload(sock, headers) {
  const res = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/files',
    headers,
    body: { filename: 'fixture.txt', content: FIXTURE },
  });
  assert.equal(res.status, 201);
  return res.json.fileId;
}

function taskBody(fileId, over = {}) {
  return {
    tenantId: TENANT,
    projectId: 'project_001',
    taskType: 'BID_DOCUMENT_ANALYSIS',
    agentProfile: 'bid-analysis',
    clientRequestId: `req_c1_${randomUUID().slice(0, 12)}`,
    input: { fileIds: fileId ? [fileId] : [] },
    context: { approvalRequired: true, knowledgeScope: 'project' },
    ...over,
  };
}

async function createTask(sock, headers, body) {
  const res = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers,
    body,
  });
  if (res.status !== 202) throw new Error(`建任务失败 ${res.status} ${res.text}`);
  return res.json.taskId;
}

async function getTask(sock, headers, taskId) {
  return request({ socketPath: sock, path: `/internal/agent/tasks/${taskId}`, headers });
}

async function waitTask(sock, headers, taskId, predicate, timeoutMs = 15000) {
  const deadline = Date.now() + timeoutMs;
  let last = null;
  while (Date.now() < deadline) {
    const res = await getTask(sock, headers, taskId);
    if (predicate(res.json)) return res.json;
    last = res.json;
    await new Promise((r) => setTimeout(r, 20));
  }
  throw new Error(`等待任务状态超时：${taskId} ${JSON.stringify(last)}`);
}

function startSse({ sock, headers, path: p }) {
  const events = [];
  const waiters = new Set();
  const sse = openSse({
    socketPath: sock,
    path: p,
    headers,
    onEvent: (evt) => {
      if (!evt) return;
      events.push(evt);
      for (const waiter of [...waiters]) waiter();
    },
  });

  function waitForSeq(seq, timeoutMs = 15000) {
    return new Promise((resolve, reject) => {
      const check = () => {
        const last = events[events.length - 1];
        if (last && last.seq >= seq) {
          clearTimeout(timer);
          waiters.delete(check);
          resolve(events);
        }
      };
      const timer = setTimeout(() => {
        waiters.delete(check);
        reject(new Error(`SSE 等待 seq>=${seq} 超时，已收到 ${events.length} 条`));
      }, timeoutMs);
      waiters.add(check);
      check();
    });
  }

  return { events, waitForSeq, close: () => sse.close() };
}

const seqOf = (task) => Number(String(task.lastEventId ?? '').match(/(\d+)$/)?.[1] ?? 0);

function seedTask(repository, { taskId, state, owner = null, heartbeatAt = null, timeoutAt = null }) {
  const at = new Date().toISOString();
  return repository.createTask({
    taskId,
    tenantId: TENANT,
    projectId: 'project_001',
    taskType: 'BID_DOCUMENT_ANALYSIS',
    agentProfile: 'bid-analysis',
    clientRequestId: null,
    state,
    stateChangedAt: at,
    approvalRequired: false,
    toolAllowlist: [],
    knowledgeScope: 'project',
    deadlineAt: null,
    timeoutAt,
    toolCallCount: 0,
    input: { fileIds: [] },
    result: null,
    errorCode: null,
    sessionRef: state === S.RUNNING ? 'sess_stale' : null,
    ownerInstanceId: owner,
    ownerHeartbeatAt: heartbeatAt,
    approvals: [],
    createdAt: at,
  });
}

test('多副本：B 查询并审批 A 的任务，A 继续执行，B 收到完整 SSE', async (t) => {
  const hub = new MemoryHub();
  const repository = new MemoryTaskRepository();
  const runtimeA = new CountingRuntime({ stepDelayMs: 10 });
  const runtimeB = new CountingRuntime({ stepDelayMs: 10 });
  const a = await boot(t, {
    tag: 'c1-a',
    repository,
    broadcaster: new MemoryBroadcaster(hub, 'inst-a'),
    runtime: runtimeA,
    instanceId: 'inst-a',
  });
  const b = await boot(t, {
    tag: 'c1-b',
    repository,
    broadcaster: new MemoryBroadcaster(hub, 'inst-b'),
    runtime: runtimeB,
    instanceId: 'inst-b',
  });

  const taskId = await createTask(a.sock, a.headers, taskBody(await upload(a.sock, a.headers)));
  const waiting = await waitTask(a.sock, a.headers, taskId, (task) => task.state === S.WAITING_APPROVAL);
  const approvalId = waiting.approvals.find((x) => !x.resolved)?.approvalId;

  const fromB = await getTask(b.sock, b.headers, taskId);
  assert.equal(fromB.status, 200);
  assert.equal(fromB.json.state, S.WAITING_APPROVAL);
  assert.deepEqual(runtimeB.starts, []);

  const observer = startSse({ sock: b.sock, headers: b.headers, path: `/internal/agent/tasks/${taskId}/events` });
  await new Promise((r) => setTimeout(r, 50));
  const approved = await request({
    socketPath: b.sock,
    method: 'POST',
    path: `/internal/agent/tasks/${taskId}/approve`,
    headers: b.headers,
    body: { approvalId, decision: 'approve', reviewerId: 'reviewer_b', reason: 'ok' },
  });
  assert.equal(approved.status, 200);

  const final = await waitTask(b.sock, b.headers, taskId, (task) => task.state === S.COMPLETED);
  const events = await observer.waitForSeq(seqOf(final), 15000);
  observer.close();
  assert.deepEqual(runtimeA.starts, [taskId]);
  assert.deepEqual(runtimeB.starts, []);
  assert.ok(events.some((e) => e.type === 'RESULT_READY'));
  assert.ok(events.some((e) => e.type === 'APPROVAL_RESOLVED'));
});

test('多副本：B 取消 A 待审批任务，A 收到控制面通知并终止等待', async (t) => {
  const hub = new MemoryHub();
  const repository = new MemoryTaskRepository();
  const runtimeA = new CountingRuntime({ stepDelayMs: 10 });
  const runtimeB = new CountingRuntime({ stepDelayMs: 10 });
  const a = await boot(t, {
    tag: 'c1-cancel-a',
    repository,
    broadcaster: new MemoryBroadcaster(hub, 'inst-a'),
    runtime: runtimeA,
    instanceId: 'inst-a',
  });
  const b = await boot(t, {
    tag: 'c1-cancel-b',
    repository,
    broadcaster: new MemoryBroadcaster(hub, 'inst-b'),
    runtime: runtimeB,
    instanceId: 'inst-b',
  });

  const taskId = await createTask(a.sock, a.headers, taskBody(await upload(a.sock, a.headers)));
  await waitTask(a.sock, a.headers, taskId, (task) => task.state === S.WAITING_APPROVAL);

  const cancelled = await request({
    socketPath: b.sock,
    method: 'POST',
    path: `/internal/agent/tasks/${taskId}/cancel`,
    headers: b.headers,
  });
  assert.equal(cancelled.status, 200);
  assert.equal(cancelled.json.state, S.CANCELLED);

  const final = await waitTask(a.sock, a.headers, taskId, (task) => task.state === S.CANCELLED);
  assert.equal(final.result, null);
  assert.deepEqual(runtimeB.starts, []);
  assert.equal(runtimeA.cancelledSessions.length, 1);
  const stored = await repository.getTask(taskId);
  assert.ok(stored.approvals.every((x) => x.resolved && x.decision === 'reject'));
});

test('多副本：启动恢复跳过心跳新鲜的远端任务，只接管无主或过期任务', async (t) => {
  const repository = new MemoryTaskRepository();
  const now = Date.now();
  const fresh = `task_${randomUUID().replace(/-/g, '').slice(0, 20)}`;
  const stale = `task_${randomUUID().replace(/-/g, '').slice(0, 20)}`;
  const unowned = `task_${randomUUID().replace(/-/g, '').slice(0, 20)}`;
  const timeoutAt = new Date(now + 30000).toISOString();

  await seedTask(repository, {
    taskId: fresh,
    state: S.RUNNING,
    owner: 'inst-remote',
    heartbeatAt: new Date(now).toISOString(),
    timeoutAt,
  });
  await seedTask(repository, {
    taskId: stale,
    state: S.QUEUED,
    owner: 'inst-remote',
    heartbeatAt: new Date(now - 60000).toISOString(),
    timeoutAt,
  });
  await seedTask(repository, { taskId: unowned, state: S.QUEUED, timeoutAt });

  const runtime = new SilentRuntime();
  const hub = new MemoryHub();
  const { server } = await boot(t, {
    tag: 'c1-recover',
    repository,
    broadcaster: new MemoryBroadcaster(hub, 'inst-b'),
    runtime,
    instanceId: 'inst-b',
    recoverOnStart: true,
    ownerLeaseMs: 5000,
  });

  const summary = await server.gateway.ready;
  assert.ok(summary.skipped >= 1);
  assert.deepEqual(summary.requeued.sort(), [stale, unowned].sort());
  assert.equal((await repository.getTask(fresh)).state, S.RUNNING);
  const recovered = await repository.getTask(stale);
  assert.equal(recovered.ownerInstanceId, 'inst-b');
  assert.ok(runtime.starts.includes(stale));
  assert.ok(runtime.starts.includes(unowned));
});

test('多副本：副本退出后另一副本继续服务，并按租约接管残留任务', async (t) => {
  const hub = new MemoryHub();
  const repository = new MemoryTaskRepository();
  const a = await boot(t, {
    tag: 'c1-down-a',
    repository,
    broadcaster: new MemoryBroadcaster(hub, 'inst-a'),
    runtime: new CountingRuntime({ stepDelayMs: 10 }),
    instanceId: 'inst-a',
    ownerLeaseMs: 200,
  });
  const b = await boot(t, {
    tag: 'c1-down-b',
    repository,
    broadcaster: new MemoryBroadcaster(hub, 'inst-b'),
    runtime: new CountingRuntime({ stepDelayMs: 10 }),
    instanceId: 'inst-b',
    ownerLeaseMs: 200,
  });

  const orphan = await createTask(a.sock, a.headers, taskBody(await upload(a.sock, a.headers)));
  await waitTask(a.sock, a.headers, orphan, (task) => task.state === S.WAITING_APPROVAL);

  a.server.closeAllConnections?.();
  await new Promise((resolve) => a.server.close(resolve));

  const stillThere = await getTask(b.sock, b.headers, orphan);
  assert.equal(stillThere.status, 200);
  assert.equal(stillThere.json.state, S.WAITING_APPROVAL);

  // B 仍可独立接单、审批并完成
  const fresh = await createTask(b.sock, b.headers, taskBody(await upload(b.sock, b.headers)));
  const freshWaiting = await waitTask(b.sock, b.headers, fresh, (task) => task.state === S.WAITING_APPROVAL);
  const freshApproval = freshWaiting.approvals.find((x) => !x.resolved)?.approvalId;
  const freshApproved = await request({
    socketPath: b.sock,
    method: 'POST',
    path: `/internal/agent/tasks/${fresh}/approve`,
    headers: b.headers,
    body: { approvalId: freshApproval, decision: 'approve', reviewerId: 'reviewer_b', reason: 'ok' },
  });
  assert.equal(freshApproved.status, 200);
  await waitTask(b.sock, b.headers, fresh, (task) => task.state === S.COMPLETED);

  // A 心跳停止超过租约后，B 扫描接管残留任务并明确失败
  await new Promise((resolve) => setTimeout(resolve, 300));
  const swept = await b.server.gateway.sweep();
  assert.ok(swept.claimed.includes(orphan));
  const failed = await getTask(b.sock, b.headers, orphan);
  assert.equal(failed.json.state, S.FAILED);
  assert.equal(failed.json.errorCode, 'GW_RECOVERED_ORPHAN');
});

test('多副本：/readyz 通过，draining 后立即失败，/healthz 暴露副本信息', async (t) => {
  const repository = new MemoryTaskRepository();
  const { server, sock, headers } = await boot(t, {
    tag: 'c1-ready',
    repository,
    broadcaster: new MemoryBroadcaster(new MemoryHub(), 'inst-ready'),
    instanceId: 'inst-ready',
  });

  const ready = await request({ socketPath: sock, path: '/readyz', headers });
  assert.equal(ready.status, 200);
  assert.equal(ready.json.ok, true);
  assert.equal(ready.json.checks.db, true);
  assert.equal(ready.json.checks.redis, true);

  const health = await request({ socketPath: sock, path: '/healthz', headers });
  assert.equal(health.status, 200);
  assert.equal(health.json.instanceId, 'inst-ready');
  assert.equal(health.json.stateStore, 'memory');
  assert.equal(health.json.draining, false);

  server.gateway.setDraining(true);
  const drained = await request({ socketPath: sock, path: '/readyz', headers });
  assert.equal(drained.status, 503);
  assert.equal(drained.json.checks.draining, false);
});

test(
  '多副本 MySQL + Redis：B 审批 A 的任务，控制面唤醒 A 并完成',
  { skip: !(SQL_ENABLED && REDIS_URL) },
  async (t) => {
    const repoA = new MySqlTaskRepository({ env });
    const repoB = new MySqlTaskRepository({ env });
    const source = new RedisBroadcaster({ url: REDIS_URL, instanceId: `c1-mysql-a-${process.pid}` });
    const observerBcast = new RedisBroadcaster({ url: REDIS_URL, instanceId: `c1-mysql-b-${process.pid}` });
    const a = await boot(t, {
      tag: 'c1-mysql-a',
      repository: repoA,
      broadcaster: source,
      instanceId: source.instanceId,
      runtime: new CountingRuntime({ stepDelayMs: 10 }),
    });
    const b = await boot(t, {
      tag: 'c1-mysql-b',
      repository: repoB,
      broadcaster: observerBcast,
      instanceId: observerBcast.instanceId,
      runtime: new CountingRuntime({ stepDelayMs: 10 }),
    });
    t.after(async () => {
      source.close();
      observerBcast.close();
      await repoA.close();
      await repoB.close();
    });

    const taskId = await createTask(a.sock, a.headers, taskBody(await upload(a.sock, a.headers)));
    t.after(() => cleanupSql([taskId]));
    const waiting = await waitTask(a.sock, a.headers, taskId, (task) => task.state === S.WAITING_APPROVAL);
    const approvalId = waiting.approvals.find((x) => !x.resolved)?.approvalId;

    const fromB = await getTask(b.sock, b.headers, taskId);
    assert.equal(fromB.json.state, S.WAITING_APPROVAL);
    const approved = await request({
      socketPath: b.sock,
      method: 'POST',
      path: `/internal/agent/tasks/${taskId}/approve`,
      headers: b.headers,
      body: { approvalId, decision: 'approve', reviewerId: 'reviewer_b', reason: 'ok' },
    });
    assert.equal(approved.status, 200);
    const final = await waitTask(b.sock, b.headers, taskId, (task) => task.state === S.COMPLETED);
    assert.ok(seqOf(final) > 0);
  },
);

async function cleanupSql(taskIds) {
  const { createConnection } = await import('mysql2/promise');
  const conn = await createConnection({
    host: env.INLOE_DB_HOST ?? '127.0.0.1',
    port: Number(env.INLOE_DB_PORT ?? 3306),
    user: env.INLOE_DB_USER ?? 'root',
    password: env.INLOE_DB_PASSWORD,
    database: env.INLOE_DB_NAME ?? 'inloe',
  });
  try {
    const holders = taskIds.map(() => '?').join(',');
    await conn.execute(`DELETE FROM gw_task_approval WHERE task_id IN (${holders})`, taskIds);
    await conn.execute(`DELETE FROM gw_task_event WHERE task_id IN (${holders})`, taskIds);
    await conn.execute(`DELETE FROM gw_task_execution WHERE task_id IN (${holders})`, taskIds);
    await conn.execute(`DELETE FROM gw_task WHERE task_id IN (${holders})`, taskIds);
  } finally {
    await conn.end();
  }
}
