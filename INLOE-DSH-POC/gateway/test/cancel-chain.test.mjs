/**
 * 取消链路（W2-B2）：SIGTERM 快速退出、3s 后 SIGKILL、批量取消互不影响、
 * 迟到事件隔离与退出回调计时。
 * 使用 test/fixtures/fake-dsh-runaway.mjs：session/wait 永不返回并每 250ms 发一条事件。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import path from 'node:path';
import { mkdtemp, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { DshRuntime } from '../src/runtime/dsh.mjs';

const FIXTURE = path.join(import.meta.dirname, 'fixtures', 'fake-dsh-runaway.mjs');
const delay = (ms) => new Promise((r) => setTimeout(r, ms));

async function waitFor(predicate, timeoutMs = 5000, label = 'condition') {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (await predicate()) return;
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

function alive(pid) {
  try {
    process.kill(pid, 0);
    return true;
  } catch {
    return false;
  }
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
    sessionPid: null,
    emit(type, payload) {
      ctx.emitted.push({ type, payload, at: Date.now() });
    },
    awaitApproval() {
      throw new Error('测试不处理审批');
    },
    async onSessionStart(_sessionId, info) {
      ctx.sessionPid = info?.pid ?? null;
    },
  };
  return ctx;
}

async function boot(t, { ignoreTerm = false, ...options } = {}) {
  const root = await mkdtemp(path.join(tmpdir(), 'inloe-cancel-'));
  process.env.FAKE_DSH_IGNORE_TERM = ignoreTerm ? '1' : '0';
  const runtime = new DshRuntime({ dshBin: FIXTURE, resultRoot: root, ...options });
  const exits = [];
  runtime.onProcessExit = async (info) => exits.push(info);
  t.after(async () => {
    runtime.cancel();
    await delay(150);
    await rm(root, { recursive: true, force: true });
    delete process.env.FAKE_DSH_IGNORE_TERM;
  });
  return { runtime, exits };
}

test('优雅取消：SIGTERM 后 1.5s 内退出，退出回调带取消与退出时间', async (t) => {
  const { runtime, exits } = await boot(t, { maxProcesses: 2, maxProcessesPerTenant: 2 });
  const ctx = makeCtx('task_cancel_fast');
  const running = settle(runtime.start(ctx));
  await waitFor(() => runtime.pidFor('sess_task_cancel_fast') !== null, 5000, '进程就绪');
  await delay(300);
  const pid = runtime.pidFor('sess_task_cancel_fast');

  const startedAt = Date.now();
  runtime.cancelTask('task_cancel_fast', 'cancelled');
  const result = await running;
  const elapsed = Date.now() - startedAt;

  assert.equal(result.ok, false);
  assert.equal(result.error.code, 'GW_TASK_CANCELLED');
  assert.ok(elapsed < 1500, `优雅退出应快速完成，实际 ${elapsed}ms`);
  assert.equal(alive(pid), false, '进程应已退出');
  assert.equal(runtime.stats.active, 0);

  assert.equal(exits.length, 1);
  const info = exits[0];
  assert.equal(info.taskId, 'task_cancel_fast');
  assert.ok(info.cancelRequestedAt, '应记录取消时间');
  assert.ok(info.processExitedAt, '应记录进程退出时间');
  assert.ok(Date.parse(info.processExitedAt) >= Date.parse(info.cancelRequestedAt));
  assert.equal(info.reason, 'cancelled');
});

test('顽固进程：忽略 SIGTERM，3s 后 SIGKILL 且 pid 消失', async (t) => {
  const { runtime, exits } = await boot(t, {
    ignoreTerm: true,
    maxProcesses: 2,
    maxProcessesPerTenant: 2,
  });
  const ctx = makeCtx('task_cancel_stubborn');
  const running = settle(runtime.start(ctx));
  await waitFor(
    () => ctx.emitted.some((e) => e.type === 'AGENT_STEP_STARTED'),
    5000,
    '进程完成握手并开始发事件',
  );
  const pid = runtime.pidFor('sess_task_cancel_stubborn');

  const startedAt = Date.now();
  runtime.cancelTask('task_cancel_stubborn', 'cancelled');
  const result = await running;
  const elapsed = Date.now() - startedAt;

  assert.equal(result.ok, false);
  assert.equal(result.error.code, 'GW_TASK_CANCELLED');
  assert.ok(elapsed >= 2800, `应等待 SIGTERM 宽限期，实际 ${elapsed}ms`);
  assert.ok(elapsed <= 5000, `SIGKILL 收口应在 5s 内，实际 ${elapsed}ms`);
  assert.equal(alive(pid), false, 'SIGKILL 后 pid 应消失');
  assert.equal(runtime.stats.active, 0);

  assert.equal(exits.length, 1);
  assert.equal(exits[0].signal, 'SIGKILL');
  assert.ok(exits[0].processExitedAt);
});

test('批量取消：8 个任务并发取消 5s 内全部退出，第 9 个未被取消的任务事件不断流', async (t) => {
  const { runtime, exits } = await boot(t, {
    maxProcesses: 12,
    maxProcessesPerTenant: 12,
    queueTimeoutMs: 10000,
  });
  const victims = [];
  for (let i = 0; i < 8; i += 1) {
    const ctx = makeCtx(`task_cancel_batch_${i}`, `tenant_${i % 3}`);
    victims.push({ ctx, pending: settle(runtime.start(ctx)) });
  }
  const observer = makeCtx('task_cancel_observer', 'tenant_observer');
  const observerPending = settle(runtime.start(observer));

  const pids = victims.map((_, i) => `sess_task_cancel_batch_${i}`);
  await waitFor(
    () => pids.every((sid) => runtime.pidFor(sid)) && runtime.pidFor('sess_task_cancel_observer'),
    8000,
    '9 个进程全部就绪',
  );
  await waitFor(
    () => observer.emitted.filter((e) => e.type === 'AGENT_STEP_STARTED').length >= 2,
    5000,
    '观察任务持续收到事件',
  );
  const observerCount = observer.emitted.length;
  const victimBefore = victims.map((v) => v.ctx.emitted.length);
  const victimPids = pids.map((sid) => runtime.pidFor(sid));

  const startedAt = Date.now();
  for (let i = 0; i < 8; i += 1) runtime.cancelTask(`task_cancel_batch_${i}`, 'cancelled');
  const results = await Promise.all(victims.map((v) => v.pending));
  const elapsed = Date.now() - startedAt;

  assert.ok(elapsed <= 5000, `8 个取消应在 5s 内完成，实际 ${elapsed}ms`);
  for (const result of results) {
    assert.equal(result.ok, false);
    assert.equal(result.error.code, 'GW_TASK_CANCELLED');
  }
  for (const pid of victimPids) assert.equal(alive(pid), false, `pid ${pid} 应退出`);
  assert.equal(runtime.stats.active, 1, '仅观察任务仍活跃');
  assert.equal(runtime.stats.queued, 0);

  await delay(600);
  const observerAfter = observer.emitted.length;
  assert.ok(observerAfter > observerCount, '未被取消的任务事件不应中断');
  victims.forEach((v, i) => {
    assert.equal(v.ctx.emitted.length, victimBefore[i], '取消后不应再收到迟到事件');
  });
  assert.equal(exits.length, 8, '每个被取消任务都应触发退出回调');

  runtime.cancelTask('task_cancel_observer', 'cancelled');
  const observerResult = await observerPending;
  assert.equal(observerResult.ok, false);
  assert.equal(observerResult.error.code, 'GW_TASK_CANCELLED');
});
