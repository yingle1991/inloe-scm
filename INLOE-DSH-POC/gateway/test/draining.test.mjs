/**
 * W2-C3 摘流与优雅退出：
 * - draining 后 /readyz 立即失败、新任务 503 GW_DRAINING，在途任务继续完成；
 * - 排空超时不主动取消任务，交给其他副本按租约接管；
 * - SSE 长连接在退出前关闭，server.close 不被挂住；
 * - 真实进程 SIGTERM 路径按时退出。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import path from 'node:path';
import net from 'node:net';
import { tmpdir } from 'node:os';
import { randomUUID } from 'node:crypto';
import { mkdtemp, rm } from 'node:fs/promises';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import createGateway from '../src/server.mjs';
import MockRuntime from '../src/runtime/mock.mjs';
import { MemoryTaskRepository } from '../src/store/memory.mjs';
import { S } from '../src/stateMachine.mjs';
import { request, socketPathFor, cleanupSocket, jsonHeaders, openSse } from './uds-client.mjs';

const TENANT = 'tenant_001';
const FIXTURE = `第二章 资格要求
2.1 投标人须具备市政公用工程施工总承包一级资质。`;

function startSse({ sock, headers, path: p, onClose }) {
  const events = [];
  const sse = openSse({ socketPath: sock, path: p, headers, onEvent: (evt) => events.push(evt), onClose });
  return { events, close: () => sse.close() };
}

async function boot(t, { tag }) {
  const sock = socketPathFor(tag);
  const scopeRoot = path.join(tmpdir(), `inloe-c3-${tag}-${process.pid}-${randomUUID().slice(0, 6)}`);
  const server = createGateway({
    runtime: new MockRuntime({ stepDelayMs: 5 }),
    repository: new MemoryTaskRepository(),
    scopeRoot,
    instanceId: `c3-${tag}`,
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

async function createTask(sock, headers, { clientRequestId = `req_c3_${randomUUID().slice(0, 12)}` } = {}) {
  return request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers,
    body: {
      tenantId: TENANT,
      projectId: 'project_001',
      taskType: 'BID_DOCUMENT_ANALYSIS',
      agentProfile: 'bid-analysis',
      clientRequestId,
      input: { fileIds: [await upload(sock, headers)] },
      context: { approvalRequired: true, knowledgeScope: 'project' },
    },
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

test('摘流：draining 后拒绝新任务、readyz 失败，在途任务仍可审批完成', async (t) => {
  const { server, sock, headers } = await boot(t, { tag: 'drain-inflight' });

  const created = await createTask(sock, headers);
  assert.equal(created.status, 202);
  const waiting = await waitTask(sock, headers, created.json.taskId, (task) => task.state === S.WAITING_APPROVAL);

  let sseClosed = false;
  const sse = startSse({
    sock,
    headers,
    path: `/internal/agent/tasks/${created.json.taskId}/events`,
    onClose: () => {
      sseClosed = true;
    },
  });
  await new Promise((r) => setTimeout(r, 50));

  server.gateway.setDraining(true);
  const ready = await request({ socketPath: sock, path: '/readyz', headers });
  assert.equal(ready.status, 503);
  assert.equal(ready.json.checks.draining, false);

  const health = await request({ socketPath: sock, path: '/healthz', headers });
  assert.equal(health.status, 200);
  assert.equal(health.json.draining, true);

  const rejected = await createTask(sock, headers);
  assert.equal(rejected.status, 503);
  assert.equal(rejected.json.error.code, 'GW_DRAINING');

  // 未终结任务仍在，排空等待不能立即宣布清空
  const drainShort = await server.gateway.waitForIdle({ timeoutMs: 100, pollMs: 20 });
  assert.equal(drainShort.idle, false);
  assert.equal(drainShort.remaining, 1);

  // 在途审批在 draining 期间仍可完成
  const approvalId = waiting.approvals.find((x) => !x.resolved)?.approvalId;
  const approved = await request({
    socketPath: sock,
    method: 'POST',
    path: `/internal/agent/tasks/${created.json.taskId}/approve`,
    headers,
    body: { approvalId, decision: 'approve', reviewerId: 'reviewer_c3', reason: 'ok' },
  });
  assert.equal(approved.status, 200);
  await waitTask(sock, headers, created.json.taskId, (task) => task.state === S.COMPLETED);

  const idle = await server.gateway.waitForIdle({ timeoutMs: 3000, pollMs: 20 });
  assert.equal(idle.idle, true);

  server.gateway.closeSse();
  const deadline = Date.now() + 2000;
  while (!sseClosed && Date.now() < deadline) await new Promise((r) => setTimeout(r, 20));
  sse.close();
  assert.equal(sseClosed, true);
});

test('排空超时：不取消任务，状态保留供另一副本接管', async (t) => {
  const { server, sock, headers } = await boot(t, { tag: 'drain-timeout' });

  const created = await createTask(sock, headers);
  const taskId = created.json.taskId;
  await waitTask(sock, headers, taskId, (task) => task.state === S.WAITING_APPROVAL);

  server.gateway.setDraining(true);
  const result = await server.gateway.waitForIdle({ timeoutMs: 150, pollMs: 20 });
  assert.equal(result.idle, false);
  assert.equal(result.remaining, 1);

  // 排空等待本身不写状态，任务仍由本副本持有，等待租约过期后由其他副本恢复
  const still = await getTask(sock, headers, taskId);
  assert.equal(still.json.state, S.WAITING_APPROVAL);
});

async function freePort() {
  const srv = net.createServer();
  await new Promise((resolve) => srv.listen(0, '127.0.0.1', resolve));
  const { port } = srv.address();
  await new Promise((resolve) => srv.close(resolve));
  return port;
}

async function waitHealthy(port, timeoutMs = 10000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    try {
      const res = await request({ host: '127.0.0.1', port, path: '/healthz' });
      if (res.status === 200) return res.json;
    } catch {
      /* 未监听 */
    }
    await new Promise((r) => setTimeout(r, 50));
  }
  throw new Error('网关启动超时');
}

test('进程：SIGTERM 后立即摘流并按时退出', async (t) => {
  const dir = await mkdtemp(path.join(tmpdir(), `inloe-c3-proc-${process.pid}-`));
  const port = await freePort();
  const child = spawn(process.execPath, ['src/index.mjs'], {
    cwd: path.resolve(import.meta.dirname, '..'),
    env: {
      ...process.env,
      PORT: String(port),
      INLOE_INSTANCE_ID: `c3-proc-${randomUUID().slice(0, 6)}`,
      INLOE_STATE_STORE: 'memory',
      INLOE_RECOVER_ON_START: '0',
      INLOE_DRAIN_TIMEOUT_MS: '1200',
      INLOE_STORAGE_ROOT: path.join(dir, 'files'),
      INLOE_FILE_OWNER_ROOT: path.join(dir, 'owners'),
      INLOE_SCOPE_ROOT: path.join(dir, 'scopes'),
      INLOE_RESULT_ROOT: path.join(dir, 'results'),
      MOCK_STEP_DELAY_MS: '5',
    },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  const logs = [];
  child.stdout.on('data', (c) => logs.push(String(c)));
  child.stderr.on('data', (c) => logs.push(String(c)));
  t.after(async () => {
    if (child.exitCode == null) child.kill('SIGKILL');
    await rm(dir, { recursive: true, force: true });
  });

  await waitHealthy(port);
  const headers = jsonHeaders(TENANT);
  const created = await createTaskTcp(port, headers);
  assert.equal(created.status, 202);
  const taskId = created.json.taskId;
  const deadline = Date.now() + 5000;
  while (Date.now() < deadline) {
    const res = await request({ host: '127.0.0.1', port, path: `/internal/agent/tasks/${taskId}`, headers });
    if (res.json?.state === S.WAITING_APPROVAL) break;
    await new Promise((r) => setTimeout(r, 20));
  }

  child.kill('SIGTERM');
  const drained = await waitForStatus(port, '/readyz', 503, 3000);
  assert.equal(drained.status, 503);

  const rejected = await createTaskTcp(port, headers);
  assert.equal(rejected.status, 503);
  assert.equal(rejected.json.error.code, 'GW_DRAINING');

  const [code] = await Promise.race([
    once(child, 'exit'),
    new Promise((_, reject) => setTimeout(() => reject(new Error(`进程未退出：${logs.join('')}`)), 10000)),
  ]);
  assert.equal(code, 0);
  assert.ok(logs.join('').includes('draining'));
});

async function createTaskTcp(port, headers) {
  const up = await request({
    host: '127.0.0.1',
    port,
    method: 'POST',
    path: '/internal/files',
    headers,
    body: { filename: 'fixture.txt', content: FIXTURE },
  });
  assert.equal(up.status, 201);
  return request({
    host: '127.0.0.1',
    port,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers,
    body: {
      tenantId: TENANT,
      projectId: 'project_001',
      taskType: 'BID_DOCUMENT_ANALYSIS',
      agentProfile: 'bid-analysis',
      clientRequestId: `req_c3_${randomUUID().slice(0, 12)}`,
      input: { fileIds: [up.json.fileId] },
      context: { approvalRequired: true, knowledgeScope: 'project' },
    },
  });
}

async function waitForStatus(port, p, status, timeoutMs) {
  const deadline = Date.now() + timeoutMs;
  let last = null;
  while (Date.now() < deadline) {
    try {
      const res = await request({ host: '127.0.0.1', port, path: p });
      last = res;
      if (res.status === status) return res;
    } catch {
      /* 连接可能已关闭 */
    }
    await new Promise((r) => setTimeout(r, 30));
  }
  throw new Error(`等待 ${p} 返回 ${status} 超时：${last?.status}`);
}
