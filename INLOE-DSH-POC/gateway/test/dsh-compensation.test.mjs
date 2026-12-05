/**
 * 超时/取消补偿：会话关闭后丢弃迟到帧；进程内无活跃会话时终止 DSH 进程。
 * 使用本地假 DSH（握手/prompt 即答、session/wait 永不返回、迟到事件 300ms 后到达）。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import path from 'node:path';
import { DshRuntime } from '../src/runtime/dsh.mjs';

const FIXTURE = path.join(import.meta.dirname, 'fixtures', 'fake-dsh-runaway.mjs');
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
  const emitted = [];
  return {
    task: {
      taskId,
      projectId: 'project_001',
      taskType: 'BID_DOCUMENT_ANALYSIS',
      agentProfile: 'bid-analysis',
      input: { fileIds: [] },
      timeoutAt: new Date(Date.now() + 60_000).toISOString(),
    },
    emit(type, payload) {
      emitted.push({ type, payload });
    },
    awaitApproval() {
      throw new Error('测试不处理审批');
    },
    setResult() {},
    emitted,
  };
}

function bootRuntime(t, reap) {
  const prev = process.env.INLOE_DSH_ABORT_REAP;
  process.env.INLOE_DSH_ABORT_REAP = reap;
  const runtime = new DshRuntime({ dshBin: FIXTURE, startupWaitMs: 3000 });
  t.after(() => {
    runtime.cancel();
    if (prev === undefined) delete process.env.INLOE_DSH_ABORT_REAP;
    else process.env.INLOE_DSH_ABORT_REAP = prev;
  });
  return runtime;
}

function settle(promise) {
  return promise.then(
    (value) => ({ ok: true, value }),
    (error) => ({ ok: false, error }),
  );
}

test('超时补偿：关闭会话并丢弃迟到帧，无活跃会话时回收进程', async (t) => {
  const runtime = bootRuntime(t, 'idle');
  const ctx = makeCtx('task_comp_timeout');
  const pending = settle(runtime.start(ctx));
  await waitFor(() => runtime.sessionWaits.has('sess_task_comp_timeout'), 5000, 'session/wait 注册');

  runtime.cancel('sess_task_comp_timeout', 'timeout');
  const result = await pending;
  assert.equal(result.ok, false);
  assert.equal(result.error.code, 'GW_TASK_TIMEOUT');

  await waitFor(() => runtime.proc === null, 5000, 'DSH 进程退出');
  assert.equal(runtime.activeSessions.size, 0);
  assert.equal(ctx.emitted.length, 0, '迟到事件不应再进入任务事件流');
});

test('取消补偿：多任务共用进程时只中止目标会话，不误杀其他任务', async (t) => {
  const runtime = bootRuntime(t, 'idle');
  const ctxA = makeCtx('task_comp_a');
  const ctxB = makeCtx('task_comp_b');
  const pendingA = settle(runtime.start(ctxA));
  const pendingB = settle(runtime.start(ctxB));
  await waitFor(
    () => runtime.sessionWaits.has('sess_task_comp_a') && runtime.sessionWaits.has('sess_task_comp_b'),
    5000,
    '两个会话均进入等待',
  );

  runtime.cancel('sess_task_comp_a', 'cancelled');
  const resultA = await pendingA;
  assert.equal(resultA.ok, false);
  assert.equal(resultA.error.code, 'GW_TASK_CANCELLED');
  assert.notEqual(runtime.proc, null, '仍有活跃会话时不应终止进程');
  assert.equal(runtime.sessionWaits.has('sess_task_comp_b'), true);

  runtime.cancel('sess_task_comp_b', 'cancelled');
  const resultB = await pendingB;
  assert.equal(resultB.ok, false);
  assert.equal(resultB.error.code, 'GW_TASK_CANCELLED');
  await waitFor(() => runtime.proc === null, 5000, '最后一个会话中止后回收进程');
});

test('补偿开关：INLOE_DSH_ABORT_REAP=never 时保留进程，迟到帧仍丢弃', async (t) => {
  const runtime = bootRuntime(t, 'never');
  const ctx = makeCtx('task_comp_keep');
  const pending = settle(runtime.start(ctx));
  await waitFor(() => runtime.sessionWaits.has('sess_task_comp_keep'), 5000, 'session/wait 注册');

  runtime.cancel('sess_task_comp_keep', 'timeout');
  await pending;
  await delay(500); // 假 DSH 在 300ms 后发迟到事件

  assert.notEqual(runtime.proc, null, 'never 策略下不终止进程');
  assert.equal(ctx.emitted.length, 0, '迟到事件不应再进入任务事件流');
});
