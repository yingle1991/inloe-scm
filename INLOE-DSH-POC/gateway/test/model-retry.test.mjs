/**
 * 模型服务临时不可用自动续跑：turn/end(error) 且信息属可重试类型时，
 * 运行时发 continue 续跑同一会话，最终结果照常提交；事件流中出现 retry 步骤。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import path from 'node:path';
import { mkdtemp, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { DshRuntime, classifyTurnError, isTransientModelError } from '../src/runtime/dsh.mjs';

const FIXTURE = path.join(import.meta.dirname, 'fixtures', 'fake-dsh.mjs');
const delay = (ms) => new Promise((r) => setTimeout(r, ms));

function settle(promise) {
  return promise.then(
    (value) => ({ ok: true, value }),
    (error) => ({ ok: false, error }),
  );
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
    result: null,
    emit(type, payload) {
      ctx.emitted.push({ type, payload });
    },
    awaitApproval() {
      throw new Error('测试不处理审批');
    },
    async setResult(result) {
      ctx.result = result;
    },
  };
  return ctx;
}

test('isTransientModelError 能识别上游 5xx/限流，忽略业务错误', () => {
  assert.equal(
    isTransientModelError(
      'Service temporarily unavailable. Please check your API key or contact support. Model: deepseek-v4-flash-0731.',
    ),
    true,
  );
  assert.equal(isTransientModelError('Rate limit exceeded (429)'), true);
  assert.equal(isTransientModelError('upstream returned 503'), true);
  assert.equal(
    isTransientModelError(
      'Connection error.: Client network socket disconnected before secure TLS connection was established (ECONNRESET)',
    ),
    true,
  );
  assert.equal(isTransientModelError('socket hang up'), true);
  assert.equal(
    isTransientModelError(
      'Request timed out.: Connect Timeout Error (attempted address: api.88api.ai:443, timeout: 10000ms) (UND_ERR_CONNECT_TIMEOUT)',
    ),
    true,
  );
  assert.equal(isTransientModelError('文件格式不支持'), false);
  assert.equal(isTransientModelError(null), false);
  assert.equal(
    isTransientModelError('Connection error.: terminated: other side closed (UND_ERR_SOCKET)'),
    true,
    '长思考流式读取被上游断开（UND_ERR_SOCKET）属可切换的模型链路故障',
  );
  assert.equal(isTransientModelError('UND_ERR_SOCKET'), true);
});

function fallbackSettings() {
  return {
    async plan() {
      return {
        provider: 'primary-route',
        model: 'primary-model',
        env: {},
        patch: [],
        fallback: { provider: 'backup-route', model: 'backup-model', selected: 'backup' },
      };
    },
  };
}

test('主模型上游断流后切换备用模型并恢复同一会话续跑', async (t) => {
  const root = await mkdtemp(path.join(tmpdir(), 'inloe-fallback-resume-'));
  process.env.FAKE_DSH_MODE = 'socket-primary-fallback';
  process.env.INLOE_DSH_RETRY_DELAY_MS = '10';
  const runtime = new DshRuntime({ dshBin: FIXTURE, resultRoot: root, modelSettings: fallbackSettings() });
  t.after(async () => {
    runtime.cancel();
    await delay(150);
    await rm(root, { recursive: true, force: true });
    delete process.env.FAKE_DSH_MODE;
    delete process.env.INLOE_DSH_RETRY_DELAY_MS;
  });

  const ctx = makeCtx('task_fallback_resume');
  const outcome = await settle(runtime.start(ctx));

  assert.equal(outcome.ok, true, `备用续跑应成功，实际：${outcome.error?.message ?? ''}`);
  assert.equal(ctx.result?.status, 'succeeded');
  assert.equal(ctx.result?.generatedBy?.provider, 'backup-route', '结果应记录实际备用服务商');
  assert.equal(ctx.result?.generatedBy?.model, 'backup-model', '结果应记录实际备用模型');
  const retry = ctx.emitted.find((e) => e.type === 'AGENT_STEP_STARTED' && e.payload?.step === 'retry');
  assert.ok(retry, '主模型应先做一次同模型续跑');
  assert.equal(retry.payload.maxRetries, 1, '配置备用时主模型重试预算应收窄');
  const fallback = ctx.emitted.find((e) => e.type === 'AGENT_STEP_STARTED' && e.payload?.step === 'fallback');
  assert.ok(fallback, '应上报 fallback 步骤事件');
  assert.deepEqual(fallback.payload.from, { provider: 'primary-route', model: 'primary-model' });
  assert.deepEqual(fallback.payload.to, { provider: 'backup-route', model: 'backup-model' });
  assert.match(String(fallback.payload.error), /UND_ERR_SOCKET/);
  assert.equal(runtime.stats.active, 0, '进程应已回收');
});

test('备用模型恢复会话失败时，无副作用可安全新建会话完整重跑', async (t) => {
  const root = await mkdtemp(path.join(tmpdir(), 'inloe-fallback-fresh-'));
  process.env.FAKE_DSH_MODE = 'socket-primary-fallback-resume-fail';
  process.env.INLOE_DSH_PRIMARY_RETRIES = '0';
  const runtime = new DshRuntime({ dshBin: FIXTURE, resultRoot: root, modelSettings: fallbackSettings() });
  t.after(async () => {
    runtime.cancel();
    await delay(150);
    await rm(root, { recursive: true, force: true });
    delete process.env.FAKE_DSH_MODE;
    delete process.env.INLOE_DSH_PRIMARY_RETRIES;
  });

  const ctx = makeCtx('task_fallback_fresh');
  const starts = [];
  ctx.onSessionStart = async (sid) => starts.push(sid);
  const outcome = await settle(runtime.start(ctx));

  assert.equal(outcome.ok, true, `新会话重跑应成功，实际：${outcome.error?.message ?? ''}`);
  const freshSessionId = 'sess_task_fallback_fresh_fallback';
  assert.deepEqual(starts, ['sess_task_fallback_fresh', freshSessionId]);
  assert.equal(outcome.value.sessionId, freshSessionId);
  assert.equal(ctx.result?.generatedBy?.provider, 'backup-route');
  assert.match(String(ctx.result?.summary), new RegExp(`fake backup result ${freshSessionId}$`));
  assert.equal(runtime.stats.active, 0, '进程应已回收');
});

test('备用模型启动失败时如实失败并保留主模型原因', async (t) => {
  const root = await mkdtemp(path.join(tmpdir(), 'inloe-fallback-fail-'));
  process.env.FAKE_DSH_MODE = 'socket-primary-fallback-backup-init-fail';
  process.env.INLOE_DSH_PRIMARY_RETRIES = '0';
  const runtime = new DshRuntime({ dshBin: FIXTURE, resultRoot: root, modelSettings: fallbackSettings() });
  t.after(async () => {
    runtime.cancel();
    await delay(150);
    await rm(root, { recursive: true, force: true });
    delete process.env.FAKE_DSH_MODE;
    delete process.env.INLOE_DSH_PRIMARY_RETRIES;
  });

  const ctx = makeCtx('task_fallback_fail');
  const outcome = await settle(runtime.start(ctx));

  assert.equal(outcome.ok, false);
  assert.equal(outcome.error?.code, 'GW_MODEL_FALLBACK_FAILED');
  assert.match(String(outcome.error?.message), /UND_ERR_SOCKET/, '错误信息应保留主模型原因');
  assert.match(String(outcome.error?.message), /fake backup initialize failed/);
  assert.equal(ctx.result, null);
  assert.equal(runtime.stats.active, 0, '进程应已回收');
});

test('首轮临时不可用后自动 continue 续跑并提交结果', async (t) => {
  const root = await mkdtemp(path.join(tmpdir(), 'inloe-retry-'));
  process.env.FAKE_DSH_MODE = 'transient-once';
  process.env.INLOE_DSH_RETRY_DELAY_MS = '10';
  const runtime = new DshRuntime({ dshBin: FIXTURE, resultRoot: root });
  t.after(async () => {
    runtime.cancel();
    await delay(150);
    await rm(root, { recursive: true, force: true });
    delete process.env.FAKE_DSH_MODE;
    delete process.env.INLOE_DSH_RETRY_DELAY_MS;
  });

  const ctx = makeCtx('task_retry_once');
  const outcome = await settle(runtime.start(ctx));

  assert.equal(outcome.ok, true, `续跑后应成功，实际：${outcome.error?.message ?? ''}`);
  assert.equal(ctx.result?.status, 'succeeded');
  const retry = ctx.emitted.find((e) => e.type === 'AGENT_STEP_STARTED' && e.payload?.step === 'retry');
  assert.ok(retry, '应上报 retry 步骤事件');
  assert.equal(retry.payload.retry, 1);
  assert.equal(retry.payload.maxRetries, 2);
  assert.ok(Number(retry.payload.delayMs) >= 0, '应带续跑等待时长');
  assert.match(String(retry.payload.error), /temporarily unavailable/i, '应带上游报错原文');
  assert.ok(retry.payload.model, '应带模型名');
  assert.equal(runtime.stats.active, 0, '进程应已回收');
});

test('结果 JSON 截断后自动要求模型重新完整提交并成功', async (t) => {
  const root = await mkdtemp(path.join(tmpdir(), 'inloe-retry-trunc-'));
  process.env.FAKE_DSH_MODE = 'truncated-once';
  process.env.INLOE_DSH_RETRY_DELAY_MS = '10';
  const runtime = new DshRuntime({ dshBin: FIXTURE, resultRoot: root });
  t.after(async () => {
    runtime.cancel();
    await delay(150);
    await rm(root, { recursive: true, force: true });
    delete process.env.FAKE_DSH_MODE;
    delete process.env.INLOE_DSH_RETRY_DELAY_MS;
  });

  const ctx = makeCtx('task_retry_truncated');
  const outcome = await settle(runtime.start(ctx));

  assert.equal(outcome.ok, true, `重新提交后应成功，实际：${outcome.error?.message ?? ''}`);
  assert.equal(ctx.result?.status, 'succeeded');
  const retry = ctx.emitted.find((e) => e.type === 'AGENT_STEP_STARTED' && e.payload?.step === 'retry');
  assert.ok(retry, '应上报 retry 步骤事件');
  assert.match(String(retry.payload.reason), /重新完整提交/, '截断类错误应提示重新完整提交');
  assert.equal(runtime.stats.active, 0, '进程应已回收');
});

test('结果 JSON 缺闭合括号时直接修复采用，不再整轮重跑', async (t) => {
  const root = await mkdtemp(path.join(tmpdir(), 'inloe-salvage-'));
  process.env.FAKE_DSH_MODE = 'salvage-once';
  const runtime = new DshRuntime({ dshBin: FIXTURE, resultRoot: root });
  t.after(async () => {
    runtime.cancel();
    await delay(150);
    await rm(root, { recursive: true, force: true });
    delete process.env.FAKE_DSH_MODE;
  });

  const ctx = makeCtx('task_salvage');
  const outcome = await settle(runtime.start(ctx));

  assert.equal(outcome.ok, true, `修复后应成功，实际：${outcome.error?.message ?? ''}`);
  assert.equal(ctx.result?.status, 'succeeded');
  assert.equal(ctx.result?.keyTerms?.length, 2);
  assert.equal(ctx.result?.meta?.recovered, 'salvage');
  const salvage = ctx.emitted.find((e) => e.type === 'AGENT_STEP_STARTED' && e.payload?.step === 'salvage');
  assert.ok(salvage, '应上报 salvage 步骤');
  assert.ok(salvage.payload.repairs >= 1);
  assert.equal(runtime.stats.active, 0, '进程应已回收');
});

test('需要 T3 审批的任务：抢救后补人工审批，批准才采用', async (t) => {
  const root = await mkdtemp(path.join(tmpdir(), 'inloe-salvage-approval-'));
  process.env.FAKE_DSH_MODE = 'salvage-once';
  process.env.INLOE_DSH_RETRY_DELAY_MS = '10';
  const runtime = new DshRuntime({ dshBin: FIXTURE, resultRoot: root });
  t.after(async () => {
    runtime.cancel();
    await delay(150);
    await rm(root, { recursive: true, force: true });
    delete process.env.FAKE_DSH_MODE;
    delete process.env.INLOE_DSH_RETRY_DELAY_MS;
  });

  const ctx = makeCtx('task_salvage_approval');
  ctx.task.approvalRequired = true;
  let approvalReason = '';
  ctx.awaitApproval = async ({ reason }) => {
    approvalReason = reason;
    return { approvalId: 'apr_test_1', promise: Promise.resolve({ decision: 'approve' }) };
  };
  const outcome = await settle(runtime.start(ctx));

  assert.equal(outcome.ok, true, `审批通过后应成功，实际：${outcome.error?.message ?? ''}`);
  assert.equal(ctx.result?.status, 'succeeded');
  assert.equal(ctx.result?.meta?.recovered, 'salvage');
  assert.match(approvalReason, /待审批/);
  const salvage = ctx.emitted.find((e) => e.type === 'AGENT_STEP_STARTED' && e.payload?.step === 'salvage');
  assert.ok(salvage, '应上报 salvage 步骤');
  assert.equal(salvage.payload.approvalId, 'apr_test_1');
});

test('需要 T3 审批的任务：抢救结果被拒绝则不采用', async (t) => {
  const root = await mkdtemp(path.join(tmpdir(), 'inloe-salvage-reject-'));
  process.env.FAKE_DSH_MODE = 'salvage-once';
  process.env.INLOE_DSH_RETRY_DELAY_MS = '10';
  const runtime = new DshRuntime({ dshBin: FIXTURE, resultRoot: root });
  t.after(async () => {
    runtime.cancel();
    await delay(150);
    await rm(root, { recursive: true, force: true });
    delete process.env.FAKE_DSH_MODE;
    delete process.env.INLOE_DSH_RETRY_DELAY_MS;
  });

  const ctx = makeCtx('task_salvage_reject');
  ctx.task.approvalRequired = true;
  ctx.awaitApproval = async () => ({
    approvalId: 'apr_test_2',
    promise: Promise.resolve({ decision: 'reject' }),
  });
  const outcome = await settle(runtime.start(ctx));

  assert.equal(outcome.ok, false);
  assert.equal(outcome.error?.code, 'APPROVAL_REJECTED');
  assert.equal(ctx.result, null);
});

test('截断的 tool 参数归为 DSH_OUTPUT_TRUNCATED，其余仍为 DSH_TURN_FAILED', () => {
  const truncated = classifyTurnError(
    'Tool call "inloe_result_submit": Expected double-quoted property name in JSON at position 18894 (line 1 column 18895)',
  );
  assert.equal(truncated.code, 'DSH_OUTPUT_TRUNCATED');
  assert.match(truncated.message, /截断/);

  const unterminated = classifyTurnError('MALFORMED_RESPONSE: Unterminated string in JSON');
  assert.equal(unterminated.code, 'DSH_OUTPUT_TRUNCATED');

  const other = classifyTurnError('tool input is invalid JSON');
  assert.equal(other.code, 'DSH_TURN_FAILED');
  assert.equal(other.message, 'tool input is invalid JSON');
});
