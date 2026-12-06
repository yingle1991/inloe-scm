/**
 * W3 可观测性：GET /healthz 状态汇总
 * - 保持原有字段向后兼容，新增 taskStates 与 queuedOldestAgeSeconds；
 * - 两个字段复用同一次 store.list()，不额外查库；
 * - 未终结任务停在 WAITING_APPROVAL，避免与 mock 完赛竞速。
 */
import test, { after } from 'node:test';
import assert from 'node:assert/strict';
import path from 'node:path';
import { tmpdir } from 'node:os';
import { randomUUID } from 'node:crypto';
import { mkdtempSync } from 'node:fs';
import { rm } from 'node:fs/promises';
import { request, socketPathFor, cleanupSocket, jsonHeaders } from './uds-client.mjs';

// 插件在模块加载时读取存储根；先指向 tmp 再动态导入网关，避免写入 gateway/data
const ROOT = mkdtempSync(path.join(tmpdir(), `inloe-healthz-${process.pid}-`));
const STORAGE_ROOT = path.join(ROOT, 'files');
process.env.INLOE_STORAGE_ROOT = STORAGE_ROOT;
process.env.INLOE_RESULT_ROOT = path.join(ROOT, 'results');
const { default: createGateway } = await import('../src/server.mjs');
const { default: MockRuntime } = await import('../src/runtime/mock.mjs');
const { MemoryTaskRepository } = await import('../src/store/memory.mjs');
const { S } = await import('../src/stateMachine.mjs');

after(async () => {
  await rm(ROOT, { recursive: true, force: true });
});

const TENANT = 'tenant_001';
const FIXTURE = `第二章 资格要求
2.1 投标人须具备市政公用工程施工总承包一级资质。`;

async function boot(t, tag) {
  const sock = socketPathFor(tag);
  const runtime = new MockRuntime({ stepDelayMs: 5 });
  // mock 运行时没有进程池；补上 stats/pool 便于校验 /healthz 的 processes 对象形态
  runtime.stats = { active: 0, queued: 0, byTenant: {} };
  runtime.pool = { maxProcesses: 4 };
  const server = createGateway({
    runtime,
    repository: new MemoryTaskRepository(),
    storageRoot: STORAGE_ROOT,
    ownersRoot: path.join(ROOT, 'owners'),
    scopeRoot: path.join(ROOT, 'scopes'),
    resultRoot: path.join(ROOT, 'results'),
    instanceId: `healthz-${tag}-${randomUUID().slice(0, 6)}`,
    taskTimeoutMs: 30000,
    maxActiveTasksPerTenant: 32,
    ownerLeaseMs: 5000,
  });
  await new Promise((resolve) => server.listen(sock, resolve));
  await server.gateway.ready;
  t.after(async () => {
    server.closeAllConnections?.();
    if (server.listening) await new Promise((resolve) => server.close(resolve));
    cleanupSocket(sock);
  });
  return { server, sock, headers: jsonHeaders(TENANT) };
}

function sumStates(taskStates) {
  return Object.values(taskStates).reduce((sum, n) => sum + n, 0);
}

test('healthz：无任务时 taskStates 为空、queuedOldestAgeSeconds 为 null', async (t) => {
  const { sock } = await boot(t, 'healthz-empty');

  const res = await request({ socketPath: sock, path: '/healthz' });
  assert.equal(res.status, 200);
  const health = res.json;
  assert.equal(health.ok, true);
  assert.equal(health.tasks, 0);
  assert.deepEqual(health.taskStates, {});
  assert.equal(health.queuedOldestAgeSeconds, null);
  assert.equal(typeof health.processes, 'object');
  assert.notEqual(health.processes, null);
  assert.equal(health.processes.active, 0);
  assert.equal(health.processes.queued, 0);
  assert.equal(health.processes.max, 4);
});

test('healthz：taskStates 与 tasks 同源，等待审批的任务保持可观测', async (t) => {
  const { sock, headers } = await boot(t, 'healthz-summary');

  const uploaded = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/files',
    headers,
    body: { filename: 'fixture.txt', content: FIXTURE },
  });
  assert.equal(uploaded.status, 201);

  const created = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers,
    body: {
      tenantId: TENANT,
      projectId: 'project_001',
      taskType: 'BID_DOCUMENT_ANALYSIS',
      agentProfile: 'bid-analysis',
      clientRequestId: `req_healthz_${randomUUID().slice(0, 12)}`,
      input: { fileIds: [uploaded.json.fileId] },
      context: { approvalRequired: true, knowledgeScope: 'project' },
    },
  });
  assert.equal(created.status, 202);
  const taskId = created.json.taskId;

  // approvalRequired=true 的任务会停在 WAITING_APPROVAL，不会与 mock 完赛竞速
  const deadline = Date.now() + 15000;
  let state = null;
  while (Date.now() < deadline) {
    const res = await request({ socketPath: sock, path: `/internal/agent/tasks/${taskId}`, headers });
    state = res.json.state;
    if (state === S.WAITING_APPROVAL) break;
    await new Promise((r) => setTimeout(r, 20));
  }
  assert.equal(state, S.WAITING_APPROVAL);

  const res = await request({ socketPath: sock, path: '/healthz' });
  assert.equal(res.status, 200);
  const health = res.json;
  assert.equal(health.ok, true);
  assert.equal(health.tasks, 1);
  assert.deepEqual(health.taskStates, { [S.WAITING_APPROVAL]: 1 });
  assert.equal(sumStates(health.taskStates), health.tasks);
  assert.equal(health.queuedOldestAgeSeconds, null);
  assert.equal(typeof health.processes, 'object');
  assert.notEqual(health.processes, null);
});
