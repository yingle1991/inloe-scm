/**
 * 启动恢复（W2-A4）：QUEUED 重新入队、过期转 TIMEOUT、RUNNING/待审批明确失败。
 * 使用内存仓储构造“重启前”状态，不依赖 MySQL；恢复过程不得触发新的模型调用。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { mkdtemp, readdir, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import path from 'node:path';
import createGateway from '../src/server.mjs';
import { MemoryTaskRepository } from '../src/store/memory.mjs';
import { S } from '../src/stateMachine.mjs';

function baseTask(state = S.CREATED, over = {}) {
  const suffix = randomUUID().replace(/-/g, '').slice(0, 16);
  const at = new Date().toISOString();
  return {
    taskId: `task_a4_${suffix}`,
    tenantId: 'tenant_001',
    projectId: 'project_001',
    taskType: 'BID_DOCUMENT_ANALYSIS',
    agentProfile: 'bid-analysis',
    clientRequestId: `req_a4_${suffix}`,
    state,
    stateChangedAt: at,
    approvalRequired: true,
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
    createdAt: at,
    ...over,
  };
}

async function seed(repository, state, over = {}) {
  const task = baseTask(S.CREATED, over);
  await repository.createTask(task);
  const pathTo = {
    [S.AUTHORIZED]: [S.AUTHORIZED],
    [S.QUEUED]: [S.AUTHORIZED, S.QUEUED],
    [S.RUNNING]: [S.AUTHORIZED, S.QUEUED, S.RUNNING],
    [S.WAITING_APPROVAL]: [S.AUTHORIZED, S.QUEUED, S.RUNNING, S.WAITING_APPROVAL],
    [S.COMPLETED]: [S.AUTHORIZED, S.QUEUED, S.RUNNING],
  }[state];
  for (const to of pathTo) await repository.transition(task.taskId, to);
  if (state === S.COMPLETED) await repository.setResult(task.taskId, { status: 'succeeded' });
  return repository.getTask(task.taskId);
}

async function addPendingApproval(repository, taskId) {
  const approvalId = `apr_${randomUUID().replace(/-/g, '').slice(0, 12)}`;
  await repository.addApproval(taskId, {
    approvalId,
    tool: 'inloe_result_submit',
    level: 'T3',
    reason: '结果入库确认',
    requestedAt: new Date().toISOString(),
    resolved: false,
  });
  return approvalId;
}

async function waitFor(predicate, timeoutMs = 2000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (await predicate()) return true;
    await new Promise((r) => setTimeout(r, 20));
  }
  return false;
}

class StubRuntime {
  constructor() {
    this.name = 'stub';
    this.pid = null;
    this.starts = [];
  }

  async start(ctx) {
    const sessionId = `sess_${ctx.task.taskId}`;
    this.starts.push(ctx.task.taskId);
    await ctx.onSessionStart?.(sessionId);
    return { sessionId };
  }

  async invokeTool(name) {
    throw new Error(`恢复测试不应调用工具：${name}`);
  }

  cancel() {}
}

function eventTypes(events) {
  return events.map((e) => e.type);
}

test('启动恢复：QUEUED 重新入队、过期转 TIMEOUT、RUNNING/待审批明确失败', async (t) => {
  const repository = new MemoryTaskRepository();
  const resultRoot = await mkdtemp(path.join(tmpdir(), 'inloe-recovery-'));
  t.after(() => rm(resultRoot, { recursive: true, force: true }));

  const queued = await seed(repository, S.QUEUED, { timeoutAt: new Date(Date.now() + 30000).toISOString() });
  const expired = await seed(repository, S.QUEUED, { timeoutAt: new Date(Date.now() - 1000).toISOString() });
  const running = await seed(repository, S.RUNNING, {
    sessionRef: 'sess_before_restart',
    timeoutAt: new Date(Date.now() + 30000).toISOString(),
  });
  const waiting = await seed(repository, S.WAITING_APPROVAL, { timeoutAt: new Date(Date.now() + 30000).toISOString() });
  const approvalId = await addPendingApproval(repository, waiting.taskId);
  const done = await seed(repository, S.COMPLETED);

  // 残留临时文件与正常结果文件
  await writeFile(path.join(resultRoot, `.${queued.taskId}.json.999.deadbeef.tmp`), 'tmp');
  await writeFile(path.join(resultRoot, `${done.taskId}.json`), '{}');

  const runtime = new StubRuntime();
  const server = createGateway({ runtime, repository, resultRoot, recoverOnStart: true });
  const summary = await server.gateway.ready;

  assert.equal(summary.scanned, 4);
  assert.deepEqual(summary.requeued, [queued.taskId]);
  assert.deepEqual(summary.timedOut, [expired.taskId]);
  assert.deepEqual(summary.failed.sort(), [running.taskId, waiting.taskId].sort());
  assert.equal(summary.tempFilesRemoved, 1);

  // QUEUED 重新入队并开始执行；没有追加模型调用给失败任务
  assert.ok(await waitFor(async () => (await repository.getTask(queued.taskId)).state === S.RUNNING));
  assert.deepEqual(runtime.starts, [queued.taskId]);

  // 过期任务直接 TIMEOUT，不重新入队
  const expiredTask = await repository.getTask(expired.taskId);
  assert.equal(expiredTask.state, S.TIMEOUT);
  assert.equal(expiredTask.errorCode, 'GW_TASK_TIMEOUT');

  // RUNNING 原进程已丢失：明确失败，不自动重跑
  const runningTask = await repository.getTask(running.taskId);
  assert.equal(runningTask.state, S.FAILED);
  assert.equal(runningTask.errorCode, 'GW_RECOVERED_ORPHAN');

  // 待审批：未决审批被系统拒绝，任务失败
  const waitingTask = await repository.getTask(waiting.taskId);
  assert.equal(waitingTask.state, S.FAILED);
  assert.equal(waitingTask.errorCode, 'GW_RECOVERED_ORPHAN');
  assert.equal(waitingTask.approvals[0].approvalId, approvalId);
  assert.equal(waitingTask.approvals[0].resolved, true);
  assert.equal(waitingTask.approvals[0].decision, 'reject');
  assert.equal(waitingTask.approvals[0].reviewerId, 'system');

  // 终态任务不受影响
  assert.equal((await repository.getTask(done.taskId)).state, S.COMPLETED);

  // 恢复动作可追溯
  const queuedEvents = eventTypes(await repository.listEvents(queued.taskId));
  assert.ok(queuedEvents.includes('TASK_STATE_CHANGED'));
  const queuedRecovery = (await repository.listEvents(queued.taskId)).find((e) => e.payload?.reason === 'GATEWAY_RESTART_REQUEUED');
  assert.equal(queuedRecovery.payload.from, S.QUEUED);
  assert.equal(queuedRecovery.payload.to, S.QUEUED);

  const runningEvents = await repository.listEvents(running.taskId);
  const orphan = runningEvents.find((e) => e.type === 'ERROR_RAISED');
  assert.equal(orphan.payload.code, 'GW_RECOVERED_ORPHAN');
  assert.equal(orphan.payload.previousState, S.RUNNING);

  const waitingEvents = eventTypes(await repository.listEvents(waiting.taskId));
  assert.ok(waitingEvents.includes('APPROVAL_RESOLVED'));
  assert.ok(waitingEvents.includes('ERROR_RAISED'));

  // 临时文件已清理，正常结果文件保留
  const files = await readdir(resultRoot);
  assert.deepEqual(files, [`${done.taskId}.json`]);

  // 只剩重新入队任务自身新开的执行记录；重启前遗留记录已在恢复时关闭
  assert.equal(await repository.closeOpenExecutions(), 1);
  await new Promise((resolve) => server.close(resolve));
});

test('未开启恢复时不改动重启前状态', async (t) => {
  const repository = new MemoryTaskRepository();
  const running = await seed(repository, S.RUNNING);
  const server = createGateway({ runtime: new StubRuntime(), repository });
  await server.gateway.ready;
  assert.equal((await repository.getTask(running.taskId)).state, S.RUNNING);
  await new Promise((resolve) => server.close(resolve));
});
