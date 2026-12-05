/**
 * W2-B3 超时、排队与共享配额：
 * - 租户活跃数来自仓储（gw_task 非终态），双副本同口径、不翻倍；
 * - 默认单租户并发上限 4（M0 推荐值），第 5 个返回 429；
 * - 进程池排队超时对外统一为 GW_QUEUE_TIMEOUT；
 * - 真实 MySQL 双仓储用例按 INLOE_TEST_MYSQL=1 启用。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import path from 'node:path';
import { tmpdir } from 'node:os';
import { randomUUID } from 'node:crypto';
import { rm } from 'node:fs/promises';
import createGateway from '../src/server.mjs';
import { MemoryTaskRepository } from '../src/store/memory.mjs';
import { MySqlTaskRepository } from '../src/store/mysql.mjs';
import { request, socketPathFor, cleanupSocket, jsonHeaders } from './uds-client.mjs';

const TENANT = 'tenant_001';
const SQL_ENABLED = process.env.INLOE_TEST_MYSQL === '1';
const env = { ...process.env };

/** 占住 RUNNING 不结束的运行时，用于把租户额度做满 */
function stallingRuntime() {
  return {
    name: 'stall',
    async invokeTool() {
      throw new Error('stall runtime 不应调用工具');
    },
    async start(ctx) {
      return { sessionId: `sess_${ctx.task.taskId}` };
    },
    cancel() {},
  };
}

/** 模拟进程池排队超时 */
function queueTimeoutRuntime() {
  return {
    name: 'queue-timeout',
    async invokeTool() {
      throw new Error('不应调用工具');
    },
    async start() {
      throw Object.assign(new Error('DSH 进程排队超时（50ms）'), { code: 'GW_DSH_QUEUE_TIMEOUT' });
    },
    cancel() {},
  };
}

async function boot(
  t,
  { tag, repository, instanceId, runtime, maxActiveTasksPerTenant, taskTimeoutMs = 30000, tenantId = TENANT },
) {
  const sock = socketPathFor(tag);
  const scopeRoot = path.join(tmpdir(), `inloe-b3-${tag}-${process.pid}-${randomUUID().slice(0, 6)}`);
  const server = createGateway({
    runtime: runtime ?? stallingRuntime(),
    repository,
    instanceId,
    scopeRoot,
    taskTimeoutMs,
    maxActiveTasksPerTenant,
  });
  await new Promise((resolve) => server.listen(sock, resolve));
  await server.gateway.ready;
  t.after(async () => {
    server.closeAllConnections?.();
    if (server.listening) await new Promise((resolve) => server.close(resolve));
    cleanupSocket(sock);
    await rm(scopeRoot, { recursive: true, force: true });
  });
  return { server, sock, headers: jsonHeaders(tenantId) };
}

function taskBody(over = {}) {
  return {
    tenantId: TENANT,
    projectId: 'project_001',
    taskType: 'BID_DOCUMENT_ANALYSIS',
    agentProfile: 'bid-analysis',
    clientRequestId: `req_b3_${randomUUID().slice(0, 12)}`,
    input: { fileIds: [] },
    context: { approvalRequired: false, knowledgeScope: 'project' },
    ...over,
  };
}

const createTask = (sock, headers, over) =>
  request({ socketPath: sock, method: 'POST', path: '/internal/agent/tasks', headers, body: taskBody(over) });

const cancelTask = (sock, headers, taskId) =>
  request({ socketPath: sock, method: 'POST', path: `/internal/agent/tasks/${taskId}/cancel`, headers });

async function getTask(sock, headers, taskId) {
  return request({ socketPath: sock, path: `/internal/agent/tasks/${taskId}`, headers });
}

test('配额：双副本共享非终态计数，第 5 个同租户任务 429，终态后释放', async (t) => {
  const repository = new MemoryTaskRepository();
  const a = await boot(t, { tag: 'qs-a', repository, instanceId: 'qs-a', maxActiveTasksPerTenant: 4 });
  const b = await boot(t, { tag: 'qs-b', repository, instanceId: 'qs-b', maxActiveTasksPerTenant: 4 });

  const ids = [];
  for (let i = 0; i < 4; i += 1) {
    const res = await createTask(a.sock, a.headers);
    assert.equal(res.status, 202, `第 ${i + 1} 个任务应受理`);
    ids.push(res.json.taskId);
  }

  // 另一副本看到同一活跃数，不出现双倍配额
  const fifth = await createTask(b.sock, b.headers);
  assert.equal(fifth.status, 429);
  assert.equal(fifth.json.error.code, 'GW_QUOTA_EXCEEDED');

  // 跨副本取消释放额度，再由 B 建任务成功
  const canceled = await cancelTask(b.sock, b.headers, ids[0]);
  assert.equal(canceled.status, 200);
  const again = await createTask(b.sock, b.headers);
  assert.equal(again.status, 202);
  ids.push(again.json.taskId);

  for (const id of ids.slice(1)) await cancelTask(a.sock, a.headers, id);
});

test('配额：默认单租户并发上限为 4（M0 推荐值）', async (t) => {
  const a = await boot(t, { tag: 'qs-default', repository: new MemoryTaskRepository(), instanceId: 'qs-default' });
  const ids = [];
  for (let i = 0; i < 4; i += 1) {
    const res = await createTask(a.sock, a.headers);
    assert.equal(res.status, 202);
    ids.push(res.json.taskId);
  }
  const overflow = await createTask(a.sock, a.headers);
  assert.equal(overflow.status, 429);
  assert.equal(overflow.json.error.code, 'GW_QUOTA_EXCEEDED');
  for (const id of ids) await cancelTask(a.sock, a.headers, id);
});

test('排队超时：进程池内部 GW_DSH_QUEUE_TIMEOUT 对外统一为 GW_QUEUE_TIMEOUT', async (t) => {
  const { sock, headers } = await boot(t, {
    tag: 'qs-queue',
    repository: new MemoryTaskRepository(),
    instanceId: 'qs-queue',
    runtime: queueTimeoutRuntime(),
  });
  const created = await createTask(sock, headers);
  assert.equal(created.status, 202);
  const taskId = created.json.taskId;

  const deadline = Date.now() + 3000;
  let task = null;
  while (Date.now() < deadline) {
    task = (await getTask(sock, headers, taskId)).json;
    if (task.state === 'FAILED') break;
    await new Promise((r) => setTimeout(r, 15));
  }
  assert.equal(task.state, 'FAILED');
  assert.equal(task.errorCode, 'GW_QUEUE_TIMEOUT');

  const events = (await request({ socketPath: sock, path: `/internal/agent/tasks/${taskId}/events?format=json`, headers })).json.events;
  assert.ok(
    events.some((e) => e.type === 'ERROR_RAISED' && e.payload?.code === 'GW_QUEUE_TIMEOUT'),
    'ERROR_RAISED 应携带 GW_QUEUE_TIMEOUT',
  );
  assert.ok(!events.some((e) => e.payload?.code === 'GW_DSH_QUEUE_TIMEOUT'), '不应泄漏内部错误码');
});

test('MySQL：两个仓储实例共用非终态计数，配额不翻倍', { skip: !SQL_ENABLED && '设置 INLOE_TEST_MYSQL=1 启用' }, async (t) => {
  // 用 tenant_002 隔离：其他 MySQL 用例并行跑在 tenant_001，避免计数互相干扰
  const tenantId = 'tenant_002';
  const iso = { tenantId, projectId: 'project_101' };
  const repoA = new MySqlTaskRepository({ env });
  const repoB = new MySqlTaskRepository({ env });
  const a = await boot(t, { tag: 'qs-sql-a', repository: repoA, instanceId: 'qs-sql-a', maxActiveTasksPerTenant: 4, taskTimeoutMs: 10000, tenantId });
  const b = await boot(t, { tag: 'qs-sql-b', repository: repoB, instanceId: 'qs-sql-b', maxActiveTasksPerTenant: 4, taskTimeoutMs: 10000, tenantId });

  const ids = [];
  t.after(async () => {
    await repoA.close();
    await repoB.close();
    await cleanupSql(ids);
  });

  for (let i = 0; i < 4; i += 1) {
    const res = await createTask(a.sock, a.headers, iso);
    assert.equal(res.status, 202);
    ids.push(res.json.taskId);
  }
  const fifth = await createTask(b.sock, b.headers, iso);
  assert.equal(fifth.status, 429);
  assert.equal(fifth.json.error.code, 'GW_QUOTA_EXCEEDED');

  const canceled = await cancelTask(b.sock, b.headers, ids[0]);
  assert.equal(canceled.status, 200);
  const again = await createTask(b.sock, b.headers, iso);
  assert.equal(again.status, 202);
  ids.push(again.json.taskId);

  for (const id of ids.slice(1)) await cancelTask(a.sock, a.headers, id);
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
    for (const table of ['gw_task_approval', 'gw_task_event', 'gw_task_execution', 'gw_task']) {
      await conn.execute(`DELETE FROM ${table} WHERE task_id IN (${holders})`, taskIds);
    }
  } finally {
    await conn.end();
  }
}
