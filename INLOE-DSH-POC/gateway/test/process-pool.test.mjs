/**
 * 每任务 DSH 进程与有界进程池（W2-B1）
 * 使用 test/fixtures/fake-dsh.mjs 验证：全局/租户上限、排队与出队、任务结束后退出、
 * 事件与结果不串任务、排队超时、启动超时、进程异常退出、排队中取消。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import path from 'node:path';
import { mkdtemp, readFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { DshRuntime } from '../src/runtime/dsh.mjs';

const FIXTURE = path.join(import.meta.dirname, 'fixtures', 'fake-dsh.mjs');
const delay = (ms) => new Promise((r) => setTimeout(r, ms));

async function waitFor(predicate, timeoutMs = 5000, label = 'condition') {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (predicate()) return;
    await delay(15);
  }
  throw new Error(`等待超时：${label}`);
}

function settle(promise) {
  return promise.then(
    (value) => ({ ok: true, value }),
    (error) => ({ ok: false, error }),
  );
}

function makeCtx(taskId, tenantId = 'tenant_001') {
  const ctx = {
    task: {
      taskId,
      tenantId,
      projectId: 'project_001',
      taskType: 'BID_DOCUMENT_ANALYSIS',
      agentProfile: 'bid-analysis',
      input: { fileIds: [] },
      timeoutAt: new Date(Date.now() + 60_000).toISOString(),
    },
    emitted: [],
    result: null,
    sessionPid: null,
    emit(type, payload) {
      ctx.emitted.push({ type, payload });
    },
    awaitApproval() {
      throw new Error('测试不处理审批');
    },
    async setResult(result) {
      ctx.result = result;
    },
    async onSessionStart(_sessionId, info) {
      ctx.sessionPid = info?.pid ?? null;
    },
  };
  return ctx;
}

async function boot(t, { mode = 'hang', ...options } = {}) {
  const root = await mkdtemp(path.join(tmpdir(), 'inloe-pool-'));
  const logPath = path.join(root, 'dsh.log');
  process.env.FAKE_DSH_LOG = logPath;
  process.env.FAKE_DSH_MODE = mode;
  const runtime = new DshRuntime({ dshBin: FIXTURE, resultRoot: root, ...options });
  t.after(async () => {
    runtime.cancel();
    await delay(150);
    await rm(root, { recursive: true, force: true });
  });
  return { runtime, log: async () => parseLog(await readFile(logPath, 'utf8').catch(() => '')) };
}

function parseLog(text) {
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

test('全局上限：8 个任务起 8 个进程，第 9 个排队，释放后出队', async (t) => {
  const { runtime } = await boot(t, { maxProcesses: 8, maxProcessesPerTenant: 100, queueTimeoutMs: 5000 });
  const pending = [];
  for (let i = 0; i < 8; i += 1) {
    pending.push(settle(runtime.start(makeCtx(`task_pool_${i}`))));
  }
  await waitFor(
    () => runtime.stats.active === 8 && [...Array(8).keys()].every((i) => runtime.pidFor(`sess_task_pool_${i}`)),
    5000,
    '8 个进程就绪',
  );
  const pids = [...Array(8).keys()].map((i) => runtime.pidFor(`sess_task_pool_${i}`));
  assert.equal(new Set(pids).size, 8, '每个任务应有独立进程');

  const ninth = settle(runtime.start(makeCtx('task_pool_8')));
  await delay(120);
  assert.equal(runtime.stats.active, 8);
  assert.equal(runtime.stats.queued, 1);
  assert.equal(runtime.pidFor('sess_task_pool_8'), null, '排队任务不应拉起进程');

  runtime.cancelTask('task_pool_0', 'cancelled');
  const first = await pending[0];
  assert.equal(first.ok, false);
  assert.equal(first.error.code, 'GW_TASK_CANCELLED');

  await waitFor(
    () => runtime.stats.active === 8 && runtime.pidFor('sess_task_pool_8') !== null,
    5000,
    '排队任务在释放后启动',
  );
  assert.equal(runtime.stats.queued, 0);

  for (let i = 1; i < 8; i += 1) runtime.cancelTask(`task_pool_${i}`, 'cancelled');
  runtime.cancelTask('task_pool_8', 'cancelled');
  await Promise.all(pending.slice(1).concat(ninth));
});

test('租户上限：单租户 4 个活跃，第 5 个排队，其他租户不受影响', async (t) => {
  const { runtime } = await boot(t, { maxProcesses: 8, maxProcessesPerTenant: 4, queueTimeoutMs: 5000 });
  const pendingA = [];
  for (let i = 0; i < 5; i += 1) {
    pendingA.push(settle(runtime.start(makeCtx(`task_pool_a_${i}`, 'tenant_a'))));
  }
  await waitFor(() => runtime.stats.active === 4, 5000, '租户 A 达到 4 个进程');
  await delay(80);
  assert.equal(runtime.stats.queued, 1, '第 5 个任务应排队');
  assert.equal(runtime.pidFor('sess_task_pool_a_4'), null);

  const ctxB = makeCtx('task_pool_b_0', 'tenant_b');
  const pendingB = settle(runtime.start(ctxB));
  await waitFor(() => runtime.pidFor('sess_task_pool_b_0') !== null, 5000, '租户 B 仍可启动');
  assert.equal(runtime.stats.byTenant.tenant_a, 4);
  assert.equal(runtime.stats.byTenant.tenant_b, 1);

  for (let i = 0; i < 5; i += 1) runtime.cancelTask(`task_pool_a_${i}`, 'cancelled');
  runtime.cancelTask('task_pool_b_0', 'cancelled');
  await Promise.all(pendingA.concat(pendingB));
});

test('任务结束：子进程退出并归还槽位，池可继续接新任务', async (t) => {
  const { runtime, log } = await boot(t, { mode: 'ok', maxProcesses: 1, maxProcessesPerTenant: 1 });

  const ctx1 = makeCtx('task_pool_done_1');
  const r1 = await runtime.start(ctx1);
  assert.equal(r1.sessionId, 'sess_task_pool_done_1');
  assert.equal(ctx1.result.summary, 'fake result sess_task_pool_done_1');
  assert.equal(runtime.stats.active, 0, '完成后槽位应归还');

  const ctx2 = makeCtx('task_pool_done_2');
  await runtime.start(ctx2);
  assert.equal(ctx2.result.summary, 'fake result sess_task_pool_done_2');

  const events = await log();
  const starts = events.filter((e) => e.event === 'start');
  const exits = events.filter((e) => e.event === 'exit');
  assert.equal(starts.length, 2);
  assert.equal(exits.length, 2, '每个任务结束后子进程都应退出');
  assert.notEqual(starts[0].pid, starts[1].pid, '第二个任务应使用新进程');
});

test('隔离：并发任务的事件与结果只回所属任务', async (t) => {
  const { runtime } = await boot(t, { mode: 'ok', maxProcesses: 2, maxProcessesPerTenant: 2 });
  const ctxA = makeCtx('task_pool_iso_a', 'tenant_a');
  const ctxB = makeCtx('task_pool_iso_b', 'tenant_b');
  await Promise.all([runtime.start(ctxA), runtime.start(ctxB)]);

  assert.equal(ctxA.result.summary, 'fake result sess_task_pool_iso_a');
  assert.equal(ctxB.result.summary, 'fake result sess_task_pool_iso_b');
  assert.ok(ctxA.sessionPid && ctxB.sessionPid);
  assert.notEqual(ctxA.sessionPid, ctxB.sessionPid);
  for (const evt of ctxA.emitted) {
    assert.ok(!JSON.stringify(evt.payload ?? {}).includes('task_pool_iso_b'), 'A 不应收到 B 的事件');
  }
});

test('审批隔离：approval/request 只回到所属任务', async (t) => {
  const { runtime } = await boot(t, { mode: 'approval', maxProcesses: 2, maxProcessesPerTenant: 2 });
  const ctxA = makeCtx('task_pool_apr_a', 'tenant_a');
  const ctxB = makeCtx('task_pool_apr_b', 'tenant_b');
  const calls = { a: [], b: [] };
  const approve = (bucket) => (req) => {
    bucket.push(req.tool);
    return { approvalId: `apr_${bucket.length}`, promise: Promise.resolve({ decision: 'approve', reviewerId: 'tester' }) };
  };
  ctxA.awaitApproval = approve(calls.a);
  ctxB.awaitApproval = approve(calls.b);

  await Promise.all([runtime.start(ctxA), runtime.start(ctxB)]);

  assert.deepEqual(calls.a, ['inloe_result_submit']);
  assert.deepEqual(calls.b, ['inloe_result_submit']);
  assert.equal(ctxA.result.summary, 'fake result sess_task_pool_apr_a');
  assert.equal(ctxB.result.summary, 'fake result sess_task_pool_apr_b');
  assert.ok(ctxA.emitted.some((e) => e.type === 'AGENT_STEP_ENDED' && e.payload?.step === 'approval'));
  assert.ok(ctxB.emitted.some((e) => e.type === 'AGENT_STEP_ENDED' && e.payload?.step === 'approval'));
});

test('排队超时：等待超过上限返回 GW_DSH_QUEUE_TIMEOUT', async (t) => {
  const { runtime } = await boot(t, { maxProcesses: 1, maxProcessesPerTenant: 1, queueTimeoutMs: 120 });
  const holder = settle(runtime.start(makeCtx('task_pool_hold')));
  await waitFor(() => runtime.stats.active === 1, 5000, '占位任务启动');

  const queued = await settle(runtime.start(makeCtx('task_pool_wait')));
  assert.equal(queued.ok, false);
  assert.equal(queued.error.code, 'GW_DSH_QUEUE_TIMEOUT');

  runtime.cancelTask('task_pool_hold', 'cancelled');
  await holder;
});

test('启动超时：initialize 无响应返回 GW_DSH_STARTUP_TIMEOUT', async (t) => {
  const { runtime } = await boot(t, {
    mode: 'no-init',
    maxProcesses: 2,
    startupTimeoutMs: 150,
    queueTimeoutMs: 5000,
  });
  const result = await settle(runtime.start(makeCtx('task_pool_noinit')));
  assert.equal(result.ok, false);
  assert.equal(result.error.code, 'GW_DSH_STARTUP_TIMEOUT');
  await waitFor(() => runtime.stats.active === 0, 5000, '失败后归还槽位');
});

test('进程异常退出：返回 GW_DSH_PROCESS_EXITED，槽位可复用', async (t) => {
  const { runtime } = await boot(t, { mode: 'exit-on-prompt', maxProcesses: 1, queueTimeoutMs: 5000 });
  const result = await settle(runtime.start(makeCtx('task_pool_exit')));
  assert.equal(result.ok, false);
  assert.equal(result.error.code, 'GW_DSH_PROCESS_EXITED');
  await waitFor(() => runtime.stats.active === 0, 5000, '异常退出后归还槽位');
});

test('排队中取消：出队失败返回 GW_TASK_CANCELLED，不占用槽位', async (t) => {
  const { runtime } = await boot(t, { maxProcesses: 1, maxProcessesPerTenant: 1, queueTimeoutMs: 5000 });
  const holder = settle(runtime.start(makeCtx('task_pool_c_hold')));
  await waitFor(() => runtime.stats.active === 1, 5000, '占位任务启动');

  const queued = settle(runtime.start(makeCtx('task_pool_c_wait')));
  await waitFor(() => runtime.stats.queued === 1, 5000, '任务进入队列');
  runtime.cancelTask('task_pool_c_wait', 'cancelled');
  const result = await queued;
  assert.equal(result.ok, false);
  assert.equal(result.error.code, 'GW_TASK_CANCELLED');
  assert.equal(runtime.stats.queued, 0);
  assert.equal(runtime.stats.active, 1, '不应影响运行中的任务');

  runtime.cancelTask('task_pool_c_hold', 'cancelled');
  await holder;
});
