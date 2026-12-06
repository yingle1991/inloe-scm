/**
 * 审批策略：approvalRequired=false 的任务，DSH 侧发起 T3 审批时必须自动放行，
 * 不得进入 WAITING_APPROVAL 挂到任务超时（soak 实测 4/8 次 15 分钟超时的根因）。
 * approvalRequired=true 仍必须等待人工审批。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import path from 'node:path';
import { tmpdir } from 'node:os';
import { rm } from 'node:fs/promises';
import createGateway from '../src/server.mjs';
import MockRuntime from '../src/runtime/mock.mjs';
import { request, socketPathFor, cleanupSocket, jsonHeaders } from './uds-client.mjs';

const TENANT = 'tenant_001';
const delay = (ms) => new Promise((r) => setTimeout(r, ms));

// 模拟 DSH 运行时：直接发起 T3 审批，拿到结论后提交结果
class ApprovalProbeRuntime {
  start(ctx) {
    const sessionId = `sess_${ctx.task.taskId}`;
    (async () => {
      const { promise } = await ctx.awaitApproval({
        tool: 'inloe_result_submit',
        level: 'T3',
        reason: '结果入库',
      });
      const verdict = await promise;
      await ctx.setResult({
        taskId: ctx.task.taskId,
        status: 'succeeded',
        summary: `verdict=${verdict.decision}`,
        risks: [],
      });
    })().catch((err) => {
      ctx.emit('ERROR_RAISED', { code: err.code ?? 'AGENT_ERROR', message: err.message });
    });
    return { sessionId };
  }

  cancel() {}
}

async function boot(t, tag, runtime = new ApprovalProbeRuntime()) {
  const sock = socketPathFor(tag);
  const scopeRoot = path.join(
    tmpdir(),
    `inloe-approval-policy-${tag}-${process.pid}-${Math.random().toString(36).slice(2, 6)}`,
  );
  const server = createGateway({
    runtime,
    scopeRoot,
    taskTimeoutMs: 60_000,
  });
  await new Promise((r) => server.listen(sock, r));
  t.after(async () => {
    server.closeAllConnections?.();
    server.close();
    cleanupSocket(sock);
    await rm(scopeRoot, { recursive: true, force: true });
  });
  return { sock, headers: jsonHeaders(TENANT) };
}

function taskBody(approvalRequired) {
  return {
    tenantId: TENANT,
    projectId: 'project_001',
    taskType: 'BID_DOCUMENT_ANALYSIS',
    agentProfile: 'bid-analysis',
    clientRequestId: `req-${approvalRequired}-${Math.random().toString(36).slice(2)}`,
    input: { fileIds: [] },
    context: { approvalRequired, knowledgeScope: 'project' },
  };
}

async function waitState(sock, headers, taskId, states, timeoutMs = 5000) {
  const deadline = Date.now() + timeoutMs;
  let last = null;
  while (Date.now() < deadline) {
    last = (await request({ socketPath: sock, path: `/internal/agent/tasks/${taskId}`, headers })).json;
    if (states.includes(last.state)) return last;
    await delay(15);
  }
  throw new Error(`等待状态 ${states.join('/')} 超时，当前 ${last?.state}`);
}

test('approvalRequired=false：T3 审批自动放行，任务直接完成', async (t) => {
  const { sock, headers } = await boot(t, 'auto-approval');
  const created = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers,
    body: taskBody(false),
  });
  assert.equal(created.status, 202);
  const taskId = created.json.taskId;

  const done = await waitState(sock, headers, taskId, ['COMPLETED', 'FAILED', 'TIMEOUT']);
  assert.equal(done.state, 'COMPLETED');
  assert.equal(done.approvals.length, 1);
  assert.equal(done.approvals[0].resolved, true);

  const events = (await request({
    socketPath: sock,
    path: `/internal/agent/tasks/${taskId}/events?format=json`,
    headers,
  })).json.events ?? [];
  const types = events.map((e) => e.type);
  assert.ok(types.includes('APPROVAL_REQUIRED'), '应记录审批请求事件');
  assert.ok(types.includes('APPROVAL_RESOLVED'), '应记录自动放行事件');
  const resolved = events.find((e) => e.type === 'APPROVAL_RESOLVED');
  assert.equal(resolved.payload.decision, 'approve');
  assert.equal(resolved.payload.reviewerId, 'system');
  assert.ok(!types.some((type, i) => type === 'TASK_STATE_CHANGED' && events[i].payload?.to === 'WAITING_APPROVAL'),
    '不得进入 WAITING_APPROVAL');
});

test('approvalRequired=true：仍进入 WAITING_APPROVAL，人工批准后完成', async (t) => {
  const { sock, headers } = await boot(t, 'manual-approval');
  const created = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers,
    body: taskBody(true),
  });
  const taskId = created.json.taskId;

  const waiting = await waitState(sock, headers, taskId, ['WAITING_APPROVAL']);
  const approvalId = waiting.approvals.find((a) => !a.resolved)?.approvalId;
  assert.ok(approvalId, '应产生待办审批');

  await delay(100);
  const still = (await request({ socketPath: sock, path: `/internal/agent/tasks/${taskId}`, headers })).json;
  assert.equal(still.state, 'WAITING_APPROVAL', '未批准前不得自动放行');

  await request({
    socketPath: sock,
    method: 'POST',
    path: `/internal/agent/tasks/${taskId}/approve`,
    headers,
    body: { approvalId, decision: 'approve', reviewerId: 'reviewer_1', reason: 'ok' },
  });
  const done = await waitState(sock, headers, taskId, ['COMPLETED', 'FAILED']);
  assert.equal(done.state, 'COMPLETED');
});

test('mock 运行时：approvalRequired=false 任务自动放行 T3 并完成', async (t) => {
  const { sock, headers } = await boot(t, 'mock-approval', new MockRuntime({ stepDelayMs: 1 }));
  const uploaded = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/files',
    headers,
    body: {
      tenantId: TENANT,
      filename: 'mock-bid.txt',
      content: '招标人：示例单位\n项目预算：100万元\n投标保证金：5万元\n要求：具备相应资质。',
    },
  });
  assert.equal(uploaded.status, 201);

  const created = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers,
    body: { ...taskBody(false), input: { fileIds: [uploaded.json.fileId] } },
  });
  assert.equal(created.status, 202);

  const done = await waitState(
    sock,
    headers,
    created.json.taskId,
    ['COMPLETED', 'FAILED', 'TIMEOUT'],
    20_000,
  );
  assert.equal(done.state, 'COMPLETED');
  assert.equal(done.errorCode ?? null, null);
});
