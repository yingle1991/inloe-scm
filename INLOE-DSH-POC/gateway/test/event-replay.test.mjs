/**
 * W2-A3 事件持久化、SSE 断点补拉与跨实例广播
 * 默认用内存仓储 + 进程内 fanout 覆盖逻辑；真实 MySQL/Redis 用例按环境变量启用。
 * 启用：
 *   INLOE_TEST_MYSQL=1 INLOE_DB_PASSWORD=... npm test
 *   INLOE_TEST_MYSQL=1 INLOE_TEST_REDIS_URL=redis://127.0.0.1:6379 INLOE_DB_PASSWORD=... npm test
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import path from 'node:path';
import { tmpdir } from 'node:os';
import { randomUUID } from 'node:crypto';
import { rm } from 'node:fs/promises';
import createGateway from '../src/server.mjs';
import MockRuntime from '../src/runtime/mock.mjs';
import { MemoryTaskRepository } from '../src/store/memory.mjs';
import { MySqlTaskRepository } from '../src/store/mysql.mjs';
import { RedisBroadcaster } from '../src/broadcast/redis.mjs';
import { assertSeqContinuous, parseSeq } from '../src/events.mjs';
import { isTerminal } from '../src/stateMachine.mjs';
import { request, openSse, socketPathFor, cleanupSocket, jsonHeaders } from './uds-client.mjs';

const TENANT = 'tenant_001';
const SQL_ENABLED = process.env.INLOE_TEST_MYSQL === '1';
const REDIS_URL = process.env.INLOE_TEST_REDIS_URL ?? null;
const env = { ...process.env };

const FIXTURE = `第二章 资格要求
2.1 投标人须具备市政公用工程施工总承包一级资质。
\f第三章 评标办法
3.1 技术标采用暗标。`;

class FanoutBroadcaster {
  constructor() {
    this.handlers = new Map();
  }

  async publish(taskId, payload) {
    const set = this.handlers.get(taskId);
    if (!set) return;
    for (const handler of [...set]) await handler(payload);
  }

  async subscribe(taskId, handler) {
    const set = this.handlers.get(taskId) ?? new Set();
    set.add(handler);
    this.handlers.set(taskId, set);
    return () => {
      set.delete(handler);
      if (set.size === 0) this.handlers.delete(taskId);
    };
  }

  close() {
    this.handlers.clear();
  }
}

async function boot(t, { tag, repository, broadcaster, stepDelayMs = 10 } = {}) {
  const sock = socketPathFor(tag);
  const scopeRoot = path.join(tmpdir(), `inloe-a3-${tag}-${process.pid}-${randomUUID().slice(0, 6)}`);
  const server = createGateway({
    runtime: new MockRuntime({ stepDelayMs }),
    repository,
    broadcaster,
    scopeRoot,
    taskTimeoutMs: 30000,
    maxActiveTasksPerTenant: 32,
  });
  await new Promise((resolve) => server.listen(sock, resolve));
  t.after(async () => {
    server.closeAllConnections?.();
    await new Promise((resolve) => server.close(resolve));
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
    clientRequestId: `req_a3_${randomUUID().slice(0, 12)}`,
    input: { fileIds: fileId ? [fileId] : [] },
    context: { approvalRequired: false, knowledgeScope: 'project' },
    ...over,
  };
}

async function waitTask(sock, headers, taskId, predicate, timeoutMs = 15000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    const res = await request({ socketPath: sock, path: `/internal/agent/tasks/${taskId}`, headers });
    if (predicate(res.json)) return res.json;
    await new Promise((r) => setTimeout(r, 20));
  }
  throw new Error(`等待任务状态超时：${taskId}`);
}

// 无人工审批时自动通过 T3，避免结果提交被审批闸门挡住
async function autoApprove(sock, headers, taskId, timeoutMs = 20000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    const res = await request({ socketPath: sock, path: `/internal/agent/tasks/${taskId}`, headers });
    const task = res.json;
    if (isTerminal(task.state)) return task;
    if (task.state === 'WAITING_APPROVAL') {
      const approvalId = task.approvals.find((a) => !a.resolved)?.approvalId;
      if (approvalId) {
        await request({
          socketPath: sock,
          method: 'POST',
          path: `/internal/agent/tasks/${taskId}/approve`,
          headers,
          body: { approvalId, decision: 'approve', reviewerId: 'reviewer_a3', reason: 'auto' },
        });
      }
    }
    await new Promise((r) => setTimeout(r, 15));
  }
  throw new Error(`自动审批等待超时：${taskId}`);
}

function startSse({ sock, headers, path: p, extraHeaders = {} }) {
  const events = [];
  const waiters = new Set();
  const sse = openSse({
    socketPath: sock,
    path: p,
    headers: { ...headers, ...extraHeaders },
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

async function collectSse({ sock, headers, path: p, untilSeq, timeoutMs = 15000, extraHeaders = {} }) {
  const sse = startSse({ sock, headers, path: p, extraHeaders });
  try {
    return await sse.waitForSeq(untilSeq, timeoutMs);
  } finally {
    sse.close();
  }
}

test('SSE 断点续传：Last-Event-ID 重连只收到 N+1..M，无重复无缺口', async (t) => {
  const { sock, headers } = await boot(t, { tag: 'resume', stepDelayMs: 25 });
  const fileId = await upload(sock, headers);
  const created = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers,
    body: taskBody(fileId),
  });
  const taskId = created.json.taskId;

  const finalPromise = autoApprove(sock, headers, taskId);
  const head = await collectSse({
    sock,
    headers,
    path: `/internal/agent/tasks/${taskId}/events`,
    untilSeq: 3,
  });
  assert.ok(head.length >= 3);
  assertSeqContinuous(head);
  const cursor = head[head.length - 1];

  const final = await finalPromise;
  const all = (
    await request({ socketPath: sock, path: `/internal/agent/tasks/${taskId}/events?format=json`, headers })
  ).json.events;
  assertSeqContinuous(all);
  assert.equal(final.lastEventId, all[all.length - 1].eventId);

  const tail = await collectSse({
    sock,
    headers,
    path: `/internal/agent/tasks/${taskId}/events`,
    untilSeq: all[all.length - 1].seq,
    extraHeaders: { 'last-event-id': cursor.eventId },
  });
  assert.deepEqual(
    tail.map((e) => e.seq),
    all.filter((e) => e.seq > cursor.seq).map((e) => e.seq),
  );
  assert.equal(parseSeq(cursor.eventId), cursor.seq);
});

test('JSON 补拉：afterSeq 精确返回后续事件', async (t) => {
  const { sock, headers } = await boot(t, { tag: 'afterseq' });
  const fileId = await upload(sock, headers);
  const created = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers,
    body: taskBody(fileId),
  });
  const taskId = created.json.taskId;
  await autoApprove(sock, headers, taskId);

  const all = (
    await request({ socketPath: sock, path: `/internal/agent/tasks/${taskId}/events?format=json`, headers })
  ).json.events;
  const cursorSeq = Math.max(1, all[0].seq + 1);
  const resumed = (
    await request({
      socketPath: sock,
      path: `/internal/agent/tasks/${taskId}/events?format=json&afterSeq=${cursorSeq}`,
      headers,
    })
  ).json.events;
  assert.deepEqual(
    resumed.map((e) => e.seq),
    all.filter((e) => e.seq > cursorSeq).map((e) => e.seq),
  );
});

test('跨实例：A 实例执行任务，B 实例 SSE 收到全部事件（双向）', async (t) => {
  const repository = new MemoryTaskRepository();
  const fanout = new FanoutBroadcaster();
  const a = await boot(t, { tag: 'inst-a', repository, broadcaster: fanout });
  const b = await boot(t, { tag: 'inst-b', repository, broadcaster: fanout });

  await runCrossInstance(t, a, b, 'A→B');
  await runCrossInstance(t, b, a, 'B→A');
});

async function runCrossInstance(t, exec, observer, label) {
  const fileId = await upload(exec.sock, exec.headers);
  const created = await request({
    socketPath: exec.sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers: exec.headers,
    body: taskBody(fileId, { context: { approvalRequired: true, knowledgeScope: 'project' } }),
  });
  const taskId = created.json.taskId;
  const waiting = await waitTask(exec.sock, exec.headers, taskId, (task) => task.state === 'WAITING_APPROVAL');
  const approvalId = waiting.approvals.find((a) => !a.resolved)?.approvalId;
  assert.ok(approvalId, `${label} 应产生审批`);

  const observerSse = startSse({
    sock: observer.sock,
    headers: observer.headers,
    path: `/internal/agent/tasks/${taskId}/events`,
  });
  const approval = await request({
    socketPath: exec.sock,
    method: 'POST',
    path: `/internal/agent/tasks/${taskId}/approve`,
    headers: exec.headers,
    body: { approvalId, decision: 'approve', reviewerId: 'reviewer_a3', reason: 'ok' },
  });
  assert.equal(approval.status, 200);
  const final = await waitTask(exec.sock, exec.headers, taskId, (task) => task.state === 'COMPLETED');
  const events = await observerSse.waitForSeq(parseSeq(final.lastEventId), 10000);
  observerSse.close();
  assertSeqContinuous(events);
  assert.equal(events[events.length - 1].seq, parseSeq(final.lastEventId));
  assert.ok(events.some((e) => e.type === 'APPROVAL_REQUIRED'), `${label} 应看到审批事件`);
  assert.ok(events.some((e) => e.type === 'RESULT_READY'), `${label} 应看到结果事件`);
}

test('并发 8 个任务：各自 seq 连续且不串任务', async (t) => {
  const { server, sock, headers } = await boot(t, { tag: 'concurrent', stepDelayMs: 5 });
  const fileId = await upload(sock, headers);
  const created = await Promise.all(
    Array.from({ length: 8 }, () =>
      request({
        socketPath: sock,
        method: 'POST',
        path: '/internal/agent/tasks',
        headers,
        body: taskBody(fileId),
      }),
    ),
  );
  const taskIds = created.map((r) => r.json.taskId);
  assert.equal(new Set(taskIds).size, 8);

  await Promise.all(taskIds.map((taskId) => autoApprove(sock, headers, taskId, 30000)));
  for (const taskId of taskIds) {
    const events = (
      await request({ socketPath: sock, path: `/internal/agent/tasks/${taskId}/events?format=json`, headers })
    ).json.events;
    assert.ok(events.length > 6);
    assertSeqContinuous(events);
    assert.ok(events.every((e) => e.taskId === taskId), `任务 ${taskId} 不应串入其他任务事件`);
    assert.equal(events[0].seq, 1);
  }
  assert.equal(server.gateway.repository.events.size, 8);
});

test('Redis 广播器：订阅频道只收到本任务消息并忽略自身 origin', async (t) => {
  if (!REDIS_URL) return t.skip('未设置 INLOE_TEST_REDIS_URL');
  const broadcaster = new RedisBroadcaster({ url: REDIS_URL, instanceId: 'unit-test-a' });
  t.after(() => broadcaster.close());
  const received = [];
  const unsubscribe = await broadcaster.subscribe('task_redis_unit', (msg) => received.push(msg));
  t.after(() => unsubscribe());
  await new Promise((r) => setTimeout(r, 50));
  await broadcaster.publish('task_redis_unit', { eventId: 'evt_1', origin: 'unit-test-a' });
  await new Promise((r) => setTimeout(r, 50));
  assert.equal(received.length, 0, '同实例 origin 消息应忽略');
});

test('MySQL 事件事实源：同事务写事件、seq 连续、跨仓储实例可回放', { skip: !SQL_ENABLED }, async (t) => {
  const repository = new MySqlTaskRepository({ env });
  const taskId = `task_a3_${randomUUID().replace(/-/g, '').slice(0, 16)}`;
  t.after(async () => {
    await cleanupSql([taskId]);
    await repository.close();
  });

  const created = await repository.createTask({
    taskId,
    tenantId: TENANT,
    projectId: 'project_001',
    taskType: 'BID_DOCUMENT_ANALYSIS',
    agentProfile: 'bid-analysis',
    clientRequestId: `req_a3_${randomUUID()}`,
    state: 'CREATED',
    stateChangedAt: new Date().toISOString(),
    approvalRequired: false,
    toolAllowlist: ['inloe_project_query'],
    knowledgeScope: 'project',
    deadlineAt: null,
    timeoutAt: null,
    toolCallCount: 0,
    input: { fileIds: [] },
    result: null,
    errorCode: null,
    sessionRef: null,
    approvals: [],
    createdAt: new Date().toISOString(),
  });
  assert.equal(created.events.length, 1);
  assert.equal(created.events[0].seq, 1);

  await repository.transition(taskId, 'AUTHORIZED');
  await repository.transition(taskId, 'QUEUED');
  await repository.appendEvent(taskId, { type: 'ERROR_RAISED', payload: { code: 'A3_TEST' } });

  const recovered = new MySqlTaskRepository({ env });
  t.after(() => recovered.close());
  const events = await recovered.listEvents(taskId);
  assert.deepEqual(events.map((e) => e.seq), [1, 2, 3, 4]);
  assertSeqContinuous(events);
  assert.equal(await recovered.lastEventSeq(taskId), 4);
  assert.equal(events[3].payload.code, 'A3_TEST');
});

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

test('跨实例 MySQL + Redis：A 执行、B SSE 全量收到', { skip: !(SQL_ENABLED && REDIS_URL) }, async (t) => {
  const repoA = new MySqlTaskRepository({ env });
  const repoB = new MySqlTaskRepository({ env });
  const bcastA = new RedisBroadcaster({ url: REDIS_URL, instanceId: `a3-mysql-a-${process.pid}` });
  const bcastB = new RedisBroadcaster({ url: REDIS_URL, instanceId: `a3-mysql-b-${process.pid}` });
  const a = await boot(t, { tag: 'mysql-a', repository: repoA, broadcaster: bcastA, stepDelayMs: 20 });
  const b = await boot(t, { tag: 'mysql-b', repository: repoB, broadcaster: bcastB, stepDelayMs: 20 });
  t.after(async () => {
    bcastA.close();
    bcastB.close();
    await repoA.close();
    await repoB.close();
  });

  const fileId = await upload(a.sock, a.headers);
  const created = await request({
    socketPath: a.sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers: a.headers,
    body: taskBody(fileId, { context: { approvalRequired: true, knowledgeScope: 'project' } }),
  });
  const taskId = created.json.taskId;
  t.after(() => cleanupSql([taskId]));
  const waiting = await waitTask(a.sock, a.headers, taskId, (task) => task.state === 'WAITING_APPROVAL');
  const approvalId = waiting.approvals.find((x) => !x.resolved)?.approvalId;

  const observerSse = startSse({
    sock: b.sock,
    headers: b.headers,
    path: `/internal/agent/tasks/${taskId}/events`,
  });
  await new Promise((r) => setTimeout(r, 100));
  await request({
    socketPath: a.sock,
    method: 'POST',
    path: `/internal/agent/tasks/${taskId}/approve`,
    headers: a.headers,
    body: { approvalId, decision: 'approve', reviewerId: 'reviewer_a3', reason: 'ok' },
  });
  const final = await waitTask(a.sock, a.headers, taskId, (task) => task.state === 'COMPLETED');
  const events = await observerSse.waitForSeq(parseSeq(final.lastEventId), 15000);
  observerSse.close();
  assertSeqContinuous(events);
  assert.equal(events[events.length - 1].seq, parseSeq(final.lastEventId));
  assert.ok(events.some((e) => e.type === 'RESULT_READY'));
});
