/**
 * 超时/取消补偿（W2-B1 后语义）：每任务独立进程，取消只终止所属进程；
 * 迟到事件被 closed 标记丢弃；进程退出后槽位归还。
 * 使用 fake-dsh hang 模式：prompt 后 150ms 发 turn/start，session/wait 永不返回。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import path from 'node:path';
import { mkdtemp, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { DshRuntime } from '../src/runtime/dsh.mjs';

const FIXTURE = path.join(import.meta.dirname, 'fixtures', 'fake-dsh.mjs');
const delay = (ms) => new Promise((r) => setTimeout(r, ms));

async function waitFor(predicate, timeoutMs = 5000, label = 'condition') {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (predicate()) return;
    await delay(20);
  }
  throw new Error(`等待超时：${label}`);
}

function makeCtx(taskId) {
  const ctx = {
    task: {
      taskId,
      tenantId: 'tenant_001',
      projectId: 'project_001',
      taskType: 'BID_DOCUMENT_ANALYSIS',
      agentProfile: 'bid-analysis',
      input: { fileIds: [] },
      timeoutAt: new Date(Date.now() + 60_000).toISOString(),
    },
    emitted: [],
    emit(type, payload) {
      ctx.emitted.push({ type, payload });
    },
    awaitApproval() {
      throw new Error('测试不处理审批');
    },
    async setResult() {},
  };
  return ctx;
}

async function boot(t, size = 2) {
  const root = await mkdtemp(path.join(tmpdir(), 'inloe-comp-'));
  process.env.FAKE_DSH_MODE = 'hang';
  const runtime = new DshRuntime({
    dshBin: FIXTURE,
    resultRoot: root,
    maxProcesses: size,
    maxProcessesPerTenant: size,
    queueTimeoutMs: 5000,
  });
  t.after(async () => {
    runtime.cancel();
    await delay(150);
    await rm(root, { recursive: true, force: true });
  });
  return runtime;
}

function settle(promise) {
  return promise.then(
    (value) => ({ ok: true, value }),
    (error) => ({ ok: false, error }),
  );
}

test('超时补偿：只终止所属进程，迟到事件不进入已中止任务', async (t) => {
  const runtime = await boot(t, 2);
  const ctx = makeCtx('task_comp_timeout');
  const pending = settle(runtime.start(ctx));
  await waitFor(() => runtime.pidFor('sess_task_comp_timeout') !== null, 5000, '进程启动');

  runtime.cancel('sess_task_comp_timeout', 'timeout');
  const result = await pending;
  assert.equal(result.ok, false);
  assert.equal(result.error.code, 'GW_TASK_TIMEOUT');

  await waitFor(() => runtime.stats.active === 0, 5000, '槽位归还');
  await delay(350); // 假 DSH 计划在 150ms 后发 turn/start
  assert.equal(ctx.emitted.length, 0, '迟到事件不应进入任务事件流');
});

test('取消隔离：中止 A 不影响 B，两个进程各自退出', async (t) => {
  const runtime = await boot(t, 2);
  const ctxA = makeCtx('task_comp_a');
  const ctxB = makeCtx('task_comp_b');
  const pendingA = settle(runtime.start(ctxA));
  const pendingB = settle(runtime.start(ctxB));
  await waitFor(
    () => runtime.pidFor('sess_task_comp_a') !== null && runtime.pidFor('sess_task_comp_b') !== null,
    5000,
    '两个任务各自启动进程',
  );
  const pidB = runtime.pidFor('sess_task_comp_b');

  runtime.cancel('sess_task_comp_a', 'cancelled');
  const resultA = await pendingA;
  assert.equal(resultA.ok, false);
  assert.equal(resultA.error.code, 'GW_TASK_CANCELLED');

  await waitFor(() => runtime.pidFor('sess_task_comp_a') === null, 5000, 'A 的进程退出');
  assert.equal(runtime.pidFor('sess_task_comp_b'), pidB, 'B 的进程不应受影响');
  assert.doesNotThrow(() => process.kill(pidB, 0), 'B 进程仍存活');

  await delay(350);
  assert.equal(ctxA.emitted.length, 0, 'A 的迟到事件应被丢弃');
  assert.ok(ctxB.emitted.some((e) => e.type === 'AGENT_STEP_STARTED'), 'B 的事件正常到达');

  runtime.cancel('sess_task_comp_b', 'cancelled');
  const resultB = await pendingB;
  assert.equal(resultB.ok, false);
  assert.equal(resultB.error.code, 'GW_TASK_CANCELLED');
  await waitFor(() => runtime.stats.active === 0, 5000, '两个进程均退出');
});

test('停机：无参数 cancel 关闭进程池并终止所有在跑进程', async (t) => {
  const runtime = await boot(t, 2);
  const pendingA = settle(runtime.start(makeCtx('task_comp_stop_a')));
  const pendingB = settle(runtime.start(makeCtx('task_comp_stop_b')));
  await waitFor(
    () => runtime.pidFor('sess_task_comp_stop_a') && runtime.pidFor('sess_task_comp_stop_b'),
    5000,
    '两个进程启动',
  );

  runtime.cancel();
  const [a, b] = await Promise.all([pendingA, pendingB]);
  assert.equal(a.error.code, 'GW_TASK_CANCELLED');
  assert.equal(b.error.code, 'GW_TASK_CANCELLED');
  await waitFor(() => runtime.stats.active === 0, 5000, '池清空');
});
