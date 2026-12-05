/**
 * W2-B4 进程崩溃隔离与并发（网关级，真实 fake-DSH 子进程）：
 * - kill -9 一个子进程只使所属任务 FAILED，其他任务继续并完成；
 * - 16 并发任务各自完成、结果不串任务，结束后无僵尸进程。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import path from 'node:path';
import { tmpdir } from 'node:os';
import { mkdtemp, readFile, rm } from 'node:fs/promises';
import { randomUUID } from 'node:crypto';
import createGateway from '../src/server.mjs';
import { DshRuntime } from '../src/runtime/dsh.mjs';
import { MemoryTaskRepository } from '../src/store/memory.mjs';
import { request, socketPathFor, cleanupSocket, jsonHeaders } from './uds-client.mjs';

const TENANT = 'tenant_001';
const FIXTURE = path.join(import.meta.dirname, 'fixtures', 'fake-dsh.mjs');
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

async function boot(t, { tag, delayMs, maxProcesses = 16 }) {
  const root = await mkdtemp(path.join(tmpdir(), `inloe-b4-${tag}-`));
  const logPath = path.join(root, 'dsh.log');
  process.env.FAKE_DSH_MODE = 'ok';
  process.env.FAKE_DSH_DELAY_MS = String(delayMs);
  process.env.FAKE_DSH_LOG = logPath;
  const runtime = new DshRuntime({
    dshBin: FIXTURE,
    resultRoot: path.join(root, 'results'),
    storageRoot: path.join(root, 'files'),
    maxProcesses,
    maxProcessesPerTenant: maxProcesses,
    queueTimeoutMs: 10000,
  });
  const sock = socketPathFor(tag);
  const server = createGateway({
    runtime,
    repository: new MemoryTaskRepository(),
    instanceId: tag,
    storageRoot: path.join(root, 'files'),
    scopeRoot: path.join(root, 'scopes'),
    resultRoot: path.join(root, 'results'),
    maxActiveTasksPerTenant: 64,
    taskTimeoutMs: 30000,
  });
  await new Promise((resolve) => server.listen(sock, resolve));
  await server.gateway.ready;
  t.after(async () => {
    runtime.cancel();
    server.closeAllConnections?.();
    if (server.listening) await new Promise((resolve) => server.close(resolve));
    cleanupSocket(sock);
    await sleep(100);
    await rm(root, { recursive: true, force: true });
  });
  return { server, runtime, sock, headers: jsonHeaders(TENANT), logPath };
}

function taskBody(over = {}) {
  return {
    tenantId: TENANT,
    projectId: 'project_001',
    taskType: 'BID_DOCUMENT_ANALYSIS',
    agentProfile: 'bid-analysis',
    clientRequestId: `req_b4_${randomUUID().slice(0, 12)}`,
    input: { fileIds: [] },
    context: { approvalRequired: false, knowledgeScope: 'project' },
    ...over,
  };
}

const createTask = (sock, headers) =>
  request({ socketPath: sock, method: 'POST', path: '/internal/agent/tasks', headers, body: taskBody() });

const getTask = (sock, headers, taskId) =>
  request({ socketPath: sock, path: `/internal/agent/tasks/${taskId}`, headers });

async function waitTask(sock, headers, taskId, predicate, timeoutMs = 15000) {
  const deadline = Date.now() + timeoutMs;
  let last = null;
  while (Date.now() < deadline) {
    const res = await getTask(sock, headers, taskId);
    last = res.json;
    if (predicate(last)) return last;
    await sleep(20);
  }
  throw new Error(`等待任务超时：${taskId} ${JSON.stringify(last)}`);
}

async function readLog(logPath) {
  const text = await readFile(logPath, 'utf8').catch(() => '');
  return text
    .split('\n')
    .filter(Boolean)
    .map((line) => {
      try {
        return JSON.parse(line);
      } catch {
        return null;
      }
    })
    .filter(Boolean);
}

const isAlive = (pid) => {
  try {
    process.kill(pid, 0);
    return true;
  } catch {
    return false;
  }
};

test('崩溃隔离：kill -9 一个子进程只使所属任务失败，其他任务完成', async (t) => {
  const { runtime, sock, headers } = await boot(t, { tag: 'b4-crash', delayMs: 1500 });
  const created = [];
  for (let i = 0; i < 3; i += 1) {
    const res = await createTask(sock, headers);
    assert.equal(res.status, 202);
    created.push(res.json.taskId);
  }

  const running = [];
  for (const taskId of created) {
    running.push(await waitTask(sock, headers, taskId, (task) => task.state === 'RUNNING' && task.sessionRef));
  }
  const victim = running[0];
  const pid = runtime.pidFor(victim.sessionRef);
  assert.ok(pid, '应取得受害者子进程 pid');
  process.kill(pid, 'SIGKILL');

  const failed = await waitTask(sock, headers, victim.taskId, (task) => task.state === 'FAILED');
  assert.equal(failed.errorCode, 'GW_DSH_PROCESS_EXITED');

  for (const taskId of created.slice(1)) {
    const done = await waitTask(sock, headers, taskId, (task) => ['COMPLETED', 'FAILED'].includes(task.state));
    assert.equal(done.state, 'COMPLETED', `任务 ${taskId} 不应受其他进程崩溃影响`);
  }
});

test('16 并发：各自完成、结果不串任务，结束后无僵尸进程', async (t) => {
  const { sock, headers, logPath } = await boot(t, { tag: 'b4-16', delayMs: 300, maxProcesses: 16 });
  const ids = [];
  for (let i = 0; i < 16; i += 1) {
    const res = await createTask(sock, headers);
    assert.equal(res.status, 202);
    ids.push(res.json.taskId);
  }

  const finals = await Promise.all(
    ids.map((id) => waitTask(sock, headers, id, (task) => ['COMPLETED', 'FAILED'].includes(task.state), 30000)),
  );
  assert.equal(finals.filter((task) => task.state === 'COMPLETED').length, 16);
  for (const task of finals) {
    assert.ok(task.result, '应回传结果');
    assert.equal(task.result.taskId, task.taskId, '结果必须只属于自身任务');
  }

  // 所有 fake-DSH 子进程都应退出；进程池不残留僵尸
  await sleep(300);
  const entries = await readLog(logPath);
  const started = entries.filter((e) => e.event === 'start').map((e) => e.pid);
  assert.equal(started.length, 16, `应拉起 16 个子进程，实际 ${started.length}`);
  const exited = new Set(entries.filter((e) => e.event === 'exit').map((e) => e.pid));
  assert.deepEqual(started.filter((pid) => !exited.has(pid)), []);
  assert.deepEqual(started.filter((pid) => isAlive(pid)), []);
});
