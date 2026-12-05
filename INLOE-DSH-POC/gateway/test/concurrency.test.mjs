/**
 * W2-C2 跨副本幂等与并发控制：
 * - 同一 approvalId 并发审批只生效一次，其余 replayed=true；
 * - 审批与取消竞争只产生一个终态，不覆盖已落库终态；
 * - 同一 clientRequestId 并发建任务只产生一个 taskId；
 * - 真实 MySQL 用例按 INLOE_TEST_MYSQL=1 启用。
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
import { S } from '../src/stateMachine.mjs';
import { request, socketPathFor, cleanupSocket, jsonHeaders } from './uds-client.mjs';

const TENANT = 'tenant_001';
const SQL_ENABLED = process.env.INLOE_TEST_MYSQL === '1';
const env = { ...process.env };

const FIXTURE = `第二章 资格要求
2.1 投标人须具备市政公用工程施工总承包一级资质。`;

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

async function boot(t, { tag, repository, broadcaster, instanceId }) {
  const sock = socketPathFor(tag);
  const scopeRoot = path.join(tmpdir(), `inloe-c2-${tag}-${process.pid}-${randomUUID().slice(0, 6)}`);
  const server = createGateway({
    runtime: new MockRuntime({ stepDelayMs: 5 }),
    repository,
    broadcaster,
    instanceId,
    scopeRoot,
    taskTimeoutMs: 30000,
    maxActiveTasksPerTenant: 64,
    ownerLeaseMs: 5000,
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
    clientRequestId: `req_c2_${randomUUID().slice(0, 12)}`,
    input: { fileIds: fileId ? [fileId] : [] },
    context: { approvalRequired: true, knowledgeScope: 'project' },
    ...over,
  };
}

async function postTask(sock, headers, body) {
  return request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers,
    body,
  });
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

async function eventsOf(sock, headers, taskId) {
  const res = await request({
    socketPath: sock,
    path: `/internal/agent/tasks/${taskId}/events?format=json`,
    headers,
  });
  assert.equal(res.status, 200);
  return res.json.events;
}

const terminalTransitions = (events) =>
  events.filter((e) => e.type === 'TASK_STATE_CHANGED' && [S.COMPLETED, S.FAILED, S.CANCELLED, S.TIMEOUT].includes(e.payload?.to));

async function twoReplicas(t, tag) {
  const hub = new MemoryHub();
  const repository = new MemoryTaskRepository();
  const a = await boot(t, {
    tag: `${tag}-a`,
    repository,
    broadcaster: new MemoryBroadcaster(hub, `${tag}-a`),
    instanceId: `${tag}-a`,
  });
  const b = await boot(t, {
    tag: `${tag}-b`,
    repository,
    broadcaster: new MemoryBroadcaster(hub, `${tag}-b`),
    instanceId: `${tag}-b`,
  });
  return { repository, a, b };
}

test('并发：100 个重复审批只落一条审批与一次状态迁移', async (t) => {
  const { repository, a, b } = await twoReplicas(t, 'c2-approve');

  const created = await postTask(a.sock, a.headers, taskBody(await upload(a.sock, a.headers)));
  assert.equal(created.status, 202);
  const taskId = created.json.taskId;
  const waiting = await waitTask(a.sock, a.headers, taskId, (task) => task.state === S.WAITING_APPROVAL);
  const approvalId = waiting.approvals.find((x) => !x.resolved)?.approvalId;
  assert.ok(approvalId);

  const responses = await Promise.all(
    Array.from({ length: 100 }, (_, i) =>
      request({
        socketPath: i % 2 === 0 ? a.sock : b.sock,
        method: 'POST',
        path: `/internal/agent/tasks/${taskId}/approve`,
        headers: i % 2 === 0 ? a.headers : b.headers,
        body: { approvalId, decision: 'approve', reviewerId: `reviewer_${i}`, reason: 'ok' },
      }),
    ),
  );
  assert.ok(responses.every((r) => r.status === 200), responses.map((r) => r.status).join(','));
  assert.equal(responses.filter((r) => !r.json.replayed).length, 1);

  const final = await waitTask(b.sock, b.headers, taskId, (task) => task.state === S.COMPLETED);
  assert.ok(final);

  const stored = await repository.getTask(taskId);
  assert.equal(stored.approvals.length, 1);
  assert.equal(stored.approvals[0].decision, 'approve');

  const events = await eventsOf(a.sock, a.headers, taskId);
  assert.equal(events.filter((e) => e.type === 'APPROVAL_RESOLVED').length, 1);
  assert.equal(
    events.filter((e) => e.type === 'TASK_STATE_CHANGED' && e.payload?.from === S.WAITING_APPROVAL && e.payload?.to === S.RUNNING).length,
    1,
  );
  assert.equal(terminalTransitions(events).length, 1);
});

test('并发：审批与取消同时到达只产生一个终态，不覆盖先到终态', async (t) => {
  const { a, b } = await twoReplicas(t, 'c2-race');

  const created = await postTask(a.sock, a.headers, taskBody(await upload(a.sock, a.headers)));
  const taskId = created.json.taskId;
  const waiting = await waitTask(a.sock, a.headers, taskId, (task) => task.state === S.WAITING_APPROVAL);
  const approvalId = waiting.approvals.find((x) => !x.resolved)?.approvalId;

  const [approved, cancelled] = await Promise.all([
    request({
      socketPath: b.sock,
      method: 'POST',
      path: `/internal/agent/tasks/${taskId}/approve`,
      headers: b.headers,
      body: { approvalId, decision: 'approve', reviewerId: 'reviewer_b', reason: 'ok' },
    }),
    request({
      socketPath: a.sock,
      method: 'POST',
      path: `/internal/agent/tasks/${taskId}/cancel`,
      headers: a.headers,
    }),
  ]);
  assert.ok([200, 409].includes(approved.status), `approve=${approved.status} ${approved.text}`);
  assert.ok([200, 409].includes(cancelled.status), `cancel=${cancelled.status} ${cancelled.text}`);

  const final = await waitTask(b.sock, b.headers, taskId, (task) =>
    [S.CANCELLED, S.COMPLETED, S.FAILED].includes(task.state),
  );
  assert.equal(final.state, S.CANCELLED);

  const events = await eventsOf(a.sock, a.headers, taskId);
  assert.equal(terminalTransitions(events).length, 1);
  assert.equal(
    events.filter((e) => e.type === 'TASK_STATE_CHANGED' && e.payload?.from === S.COMPLETED).length,
    0,
    '终态 COMPLETED 不得再迁出',
  );
  assert.ok(events.filter((e) => e.type === 'APPROVAL_RESOLVED').length <= 1);
});

test('并发：同一 clientRequestId 在两个副本建任务只产生一个 taskId', async (t) => {
  const { repository, a, b } = await twoReplicas(t, 'c2-create');

  const body = taskBody(await upload(a.sock, a.headers));
  const responses = await Promise.all(
    Array.from({ length: 20 }, (_, i) => postTask(i % 2 === 0 ? a.sock : b.sock, i % 2 === 0 ? a.headers : b.headers, body)),
  );
  assert.ok(responses.every((r) => r.status === 200 || r.status === 202), responses.map((r) => `${r.status}:${r.text}`).join('\n'));
  const ids = new Set(responses.map((r) => r.json.taskId));
  assert.equal(ids.size, 1);
  assert.equal(responses.filter((r) => r.status === 202).length, 1);

  const all = await repository.list({ tenantId: TENANT });
  assert.equal(all.filter((task) => task.clientRequestId === body.clientRequestId).length, 1);
});

test('并发 MySQL：重复审批与同幂等键建任务只生效一次', { skip: !SQL_ENABLED }, async (t) => {
  const repoA = new MySqlTaskRepository({ env });
  const repoB = new MySqlTaskRepository({ env });
  const taskIds = [];
  t.after(async () => {
    await cleanupSql(taskIds);
    await repoA.close();
    await repoB.close();
  });

  const approvalTaskId = `task_${randomUUID().replace(/-/g, '').slice(0, 20)}`;
  const requestId = `req_c2_${randomUUID().slice(0, 12)}`;
  const approvalId = `appr_${randomUUID().replace(/-/g, '').slice(0, 12)}`;
  taskIds.push(approvalTaskId);
  const at = new Date().toISOString();
  const created = await repoA.createTask({
    taskId: approvalTaskId,
    tenantId: TENANT,
    projectId: 'project_001',
    taskType: 'BID_DOCUMENT_ANALYSIS',
    agentProfile: 'bid-analysis',
    clientRequestId: requestId,
    state: S.WAITING_APPROVAL,
    stateChangedAt: at,
    approvalRequired: true,
    toolAllowlist: [],
    knowledgeScope: 'project',
    deadlineAt: null,
    timeoutAt: new Date(Date.now() + 30000).toISOString(),
    toolCallCount: 0,
    input: { fileIds: [] },
    result: null,
    errorCode: null,
    sessionRef: 'sess_c2',
    ownerInstanceId: null,
    ownerHeartbeatAt: null,
    approvals: [],
    createdAt: at,
  });
  assert.equal(created.replayed, false);
  await repoA.addApproval(approvalTaskId, {
    approvalId,
    tool: 'inloe_result_submit',
    level: 'T3',
    reason: '结果入库前需业务确认',
    requestedAt: at,
  });

  const resolved = await Promise.all(
    Array.from({ length: 50 }, (_, i) =>
      (i % 2 === 0 ? repoA : repoB).resolveApproval(approvalTaskId, {
        approvalId,
        decision: 'approve',
        reviewerId: `reviewer_${i}`,
        reason: 'ok',
      }),
    ),
  );
  assert.equal(resolved.filter((r) => !r.replayed).length, 1);
  const approvalEvents = await repoA.listEvents(approvalTaskId);
  assert.equal(approvalEvents.filter((e) => e.type === 'APPROVAL_RESOLVED').length, 1);

  const createRequestId = `req_c2_${randomUUID().slice(0, 12)}`;
  const creates = await Promise.all(
    Array.from({ length: 20 }, (_, i) => {
      const id = `task_${randomUUID().replace(/-/g, '').slice(0, 20)}`;
      taskIds.push(id);
      return (i % 2 === 0 ? repoA : repoB).createTask({
        taskId: id,
        tenantId: TENANT,
        projectId: 'project_001',
        taskType: 'BID_DOCUMENT_ANALYSIS',
        agentProfile: 'bid-analysis',
        clientRequestId: createRequestId,
        state: S.CREATED,
        stateChangedAt: at,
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
        ownerInstanceId: null,
        ownerHeartbeatAt: null,
        approvals: [],
        createdAt: at,
      });
    }),
  );
  assert.equal(new Set(creates.map((r) => r.task.taskId)).size, 1);
  assert.equal(creates.filter((r) => !r.replayed).length, 1);
});

test('并发 MySQL：取消与审批竞争不覆盖终态', { skip: !SQL_ENABLED }, async (t) => {
  const repoA = new MySqlTaskRepository({ env });
  const repoB = new MySqlTaskRepository({ env });
  const taskId = `task_${randomUUID().replace(/-/g, '').slice(0, 20)}`;
  t.after(async () => {
    await cleanupSql([taskId]);
    await repoA.close();
    await repoB.close();
  });

  const approvalId = `appr_${randomUUID().replace(/-/g, '').slice(0, 12)}`;
  const at = new Date().toISOString();
  await repoA.createTask({
    taskId,
    tenantId: TENANT,
    projectId: 'project_001',
    taskType: 'BID_DOCUMENT_ANALYSIS',
    agentProfile: 'bid-analysis',
    clientRequestId: `req_c2_${randomUUID().slice(0, 12)}`,
    state: S.WAITING_APPROVAL,
    stateChangedAt: at,
    approvalRequired: true,
    toolAllowlist: [],
    knowledgeScope: 'project',
    deadlineAt: null,
    timeoutAt: new Date(Date.now() + 30000).toISOString(),
    toolCallCount: 0,
    input: { fileIds: [] },
    result: null,
    errorCode: null,
    sessionRef: 'sess_c2_race',
    ownerInstanceId: null,
    ownerHeartbeatAt: null,
    approvals: [],
    createdAt: at,
  });
  await repoA.addApproval(taskId, {
    approvalId,
    tool: 'inloe_result_submit',
    level: 'T3',
    reason: '结果入库前需业务确认',
    requestedAt: at,
  });

  const settled = await Promise.allSettled([
    repoB.resolveApproval(taskId, { approvalId, decision: 'approve', reviewerId: 'reviewer_x', reason: 'ok' }),
    repoA.transition(taskId, S.CANCELLED),
  ]);
  assert.ok(settled.some((r) => r.status === 'fulfilled'));

  const stored = await repoA.getTask(taskId);
  assert.equal(stored.state, S.CANCELLED);
  const events = await repoA.listEvents(taskId);
  const terminals = events.filter(
    (e) => e.type === 'TASK_STATE_CHANGED' && [S.COMPLETED, S.FAILED, S.CANCELLED, S.TIMEOUT].includes(e.payload?.to),
  );
  assert.equal(terminals.length, 1);
  assert.equal(terminals[0].payload.to, S.CANCELLED);
});

async function cleanupSql(taskIds) {
  if (taskIds.length === 0) return;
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
