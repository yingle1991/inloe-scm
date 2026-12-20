/**
 * BBMG 九个标书审查数字员工：注册、白名单、配对、提示词、结果信封契约。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import path from 'node:path';
import { tmpdir } from 'node:os';
import { rm } from 'node:fs/promises';
import createGateway from '../src/server.mjs';
import { MockRuntime } from '../src/runtime/mock.mjs';
import {
  AGENT_PROFILES,
  PROFILE_TOOL_ALLOWLIST,
  assertTaskProfile,
  resolveToolAllowlist,
} from '../src/auth.mjs';
import {
  BBMG_AGENT_PROFILES,
  BBMG_TASK_PROFILES,
  buildBbmgPrompt,
  validateBbmgEnvelope,
} from '../src/profiles/bbmg.mjs';
import { request, socketPathFor, cleanupSocket, jsonHeaders } from './uds-client.mjs';

const TENANT = 'tenant_001';
const delay = (ms) => new Promise((r) => setTimeout(r, ms));

const SAMPLE_DATA = {
  'bbmg-bid-page-ocr': { blocks: [{ block_id: 'b1', text: '报价一览表' }], page_flags: {} },
  'bbmg-bid-outline': { sections: [{ section_id: 'sec-001', title: '第一章 招标公告' }] },
  'bbmg-bid-classify': { results: [{ section_id: 'sec-001', kind: 'bid' }] },
  'bbmg-bid-rubric-extract': { items: [{ item_id: 'R01', name: '报价' }], gate_clauses: [] },
  'bbmg-bid-rubric-draft': { items: [{ item_id: 'R01', name: '报价', max_score: 10 }] },
  'bbmg-bid-req-decompose': { points: [{ point_id: 'P01', text: '资格要求' }] },
  'bbmg-bid-gate-check': { results: [{ clause_id: 'G01', met: true }] },
  'bbmg-bid-score-item': { verdict: 'met', evidence_block_ids: [], quotes: [] },
  'bbmg-bid-evidence-verify': { verdict: 'uncertain' },
};

class BbmgRuntime {
  constructor({ result = null } = {}) {
    this.result = result;
  }

  async start(ctx) {
    const taskType = ctx.task.taskType;
    const payload = this.result ?? {
      status: 'ok',
      data: SAMPLE_DATA[taskType],
      issues: [],
    };
    await ctx.setResult(payload);
    return { sessionId: `sess_${ctx.task.taskId}` };
  }

  async invokeTool() {
    throw new Error('not used');
  }

  cancel() {}
}

async function boot(t, tag, runtime = new BbmgRuntime()) {
  const sock = socketPathFor(tag);
  const scopeRoot = path.join(tmpdir(), `inloe-bbmg-${tag}-${process.pid}-${Math.random().toString(36).slice(2, 6)}`);
  const server = createGateway({ runtime, scopeRoot, taskTimeoutMs: 60_000 });
  await new Promise((r) => server.listen(sock, r));
  t.after(async () => {
    server.closeAllConnections?.();
    server.close();
    cleanupSocket(sock);
    await rm(scopeRoot, { recursive: true, force: true });
  });
  return { sock, headers: jsonHeaders(TENANT) };
}

async function waitTerminal(sock, headers, taskId, timeoutMs = 5000) {
  const deadline = Date.now() + timeoutMs;
  let task = null;
  while (Date.now() < deadline) {
    task = (await request({
      socketPath: sock,
      path: `/internal/agent/tasks/${taskId}`,
      headers,
    })).json;
    if (task.state === 'COMPLETED' || task.state === 'FAILED') return task;
    await delay(15);
  }
  return task;
}

function createPayload(taskType, extra = {}) {
  return {
    tenantId: TENANT,
    projectId: 'project_001',
    taskType,
    agentProfile: taskType,
    clientRequestId: `req-bbmg-${Math.random().toString(36).slice(2)}`,
    input: { requirements: JSON.stringify({ contract: 'bbmg-dsh-workflow/v1', workflow: taskType }) },
    context: { approvalRequired: false, toolAllowlist: ['inloe_result_submit'] },
    ...extra,
  };
}

test('BBMG 九个数字员工全部注册，且只允许 inloe_result_submit', () => {
  assert.equal(BBMG_AGENT_PROFILES.length, 9);
  assert.equal(Object.keys(BBMG_TASK_PROFILES).length, 9);
  for (const profile of BBMG_AGENT_PROFILES) {
    assert.ok(AGENT_PROFILES.includes(profile));
    assert.deepEqual(resolveToolAllowlist(null, profile), ['inloe_result_submit']);
    assert.deepEqual(PROFILE_TOOL_ALLOWLIST[profile], ['inloe_result_submit']);
    assert.equal(assertTaskProfile(profile, profile), true);
    assert.throws(
      () => resolveToolAllowlist(['inloe_project_query'], profile),
      (err) => err.code === 'GW_TOOL_NOT_ALLOWED',
    );
    assert.throws(
      () => assertTaskProfile(profile, 'bid-analysis'),
      (err) => err.code === 'GW_TASK_PROFILE_MISMATCH',
    );
  }
});

test('内部能力目录返回九个 BBMG 数字员工及标准员工，供插件复用', async (t) => {
  const { sock, headers } = await boot(t, 'bbmg-profiles');
  const res = await request({
    socketPath: sock,
    path: '/internal/agent/profiles',
    headers,
  });
  assert.equal(res.status, 200);
  const profiles = res.json.profiles;
  assert.equal(Array.isArray(profiles), true);
  const bbmg = profiles.filter((p) => p.family === 'bbmg');
  assert.equal(bbmg.length, 9);
  for (const p of bbmg) {
    assert.equal(p.taskType, p.agentProfile);
    assert.deepEqual(p.toolAllowlist, ['inloe_result_submit']);
    assert.ok(p.schemaVersion.startsWith(`${p.agentProfile}/v1`));
    assert.ok(p.promptVersion.endsWith('/prompt-v1'));
    assert.ok(p.label);
  }
  assert.ok(profiles.some((p) => p.agentProfile === 'bid-analysis' && p.family === 'standard'));
  const missingTenant = await request({ socketPath: sock, path: '/internal/agent/profiles' });
  assert.equal(missingTenant.status, 403);
  assert.equal(missingTenant.json.error.code, 'GW_TENANT_MISMATCH');
});

test('BBMG 提示词包含契约、版本、载荷与结果提交工具', () => {
  const taskType = 'bbmg-bid-rubric-extract';
  const payloadText = JSON.stringify({ contract: 'bbmg-dsh-workflow/v1', parameters: { candidates: [] } });
  const prompt = buildBbmgPrompt({
    task: { taskType, agentProfile: taskType },
    payloadText,
  });
  assert.ok(prompt.includes('bbmg-dsh-workflow/v1'));
  assert.ok(prompt.includes('bbmg-bid-rubric-extract/v1'));
  assert.ok(prompt.includes('bbmg-bid-rubric-extract/prompt-v1'));
  assert.ok(prompt.includes('inloe_result_submit'));
  assert.ok(prompt.includes('data 字段约束：必填数组字段：items'));
  assert.ok(prompt.includes(payloadText));
});

test('BBMG 结果信封校验接受合法结构并拒绝坏结构', () => {
  for (const [taskType, data] of Object.entries(SAMPLE_DATA)) {
    assert.equal(validateBbmgEnvelope(taskType, { status: 'ok', data, issues: [] }), null);
  }
  assert.match(validateBbmgEnvelope('bbmg-bid-outline', []), /不是 JSON 对象/);
  assert.match(validateBbmgEnvelope('bbmg-bid-outline', { status: 'succeeded', data: {} }), /status 非法/);
  assert.match(validateBbmgEnvelope('bbmg-bid-outline', { status: 'ok', data: {} }), /缺少必填字段 sections/);
  assert.match(validateBbmgEnvelope('bbmg-bid-outline', { status: 'ok', data: { sections: {} } }), /sections 必须是数组/);
  assert.match(
    validateBbmgEnvelope('bbmg-bid-score-item', { status: 'ok', data: { verdict: 1 } }),
    /verdict 必须是字符串/,
  );
  assert.equal(validateBbmgEnvelope('bbmg-bid-score-item', { status: 'error', data: null, issues: [] }), null);
});

test('BBMG 九个任务建单后结果原样落库，不被 tender-analysis 归一化', async (t) => {
  const { sock, headers } = await boot(t, 'bbmg-result');
  for (const [taskType, data] of Object.entries(SAMPLE_DATA)) {
    const created = await request({
      socketPath: sock,
      method: 'POST',
      path: '/internal/agent/tasks',
      headers,
      body: createPayload(taskType),
    });
    assert.equal(created.status, 202, `${taskType} 建单失败：${created.text}`);
    const task = await waitTerminal(sock, headers, created.json.taskId);
    assert.equal(task.state, 'COMPLETED', `${taskType} 状态异常：${task.errorCode}`);
    assert.deepEqual(task.result, { status: 'ok', data, issues: [] });
    assert.equal(task.result.summary, undefined);
    assert.equal(task.result.qualifications, undefined);
  }
});

test('BBMG 结果不符合信封契约时任务失败并给出 GW_RESULT_INVALID', async (t) => {
  const runtime = new BbmgRuntime({ result: { status: 'ok', data: { not_items: [] }, issues: [] } });
  const { sock, headers } = await boot(t, 'bbmg-invalid-result', runtime);
  const created = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers,
    body: createPayload('bbmg-bid-rubric-extract'),
  });
  assert.equal(created.status, 202);
  const task = await waitTerminal(sock, headers, created.json.taskId);
  assert.equal(task.state, 'FAILED');
  assert.equal(task.errorCode, 'GW_RESULT_INVALID');
});

test('BBMG 不允许混用其他数字员工或未授权工具', async (t) => {
  const { sock, headers } = await boot(t, 'bbmg-reject');
  const mismatched = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers,
    body: createPayload('bbmg-bid-outline', { agentProfile: 'bbmg-bid-classify' }),
  });
  assert.equal(mismatched.status, 400);
  assert.equal(mismatched.json.error.code, 'GW_TASK_PROFILE_MISMATCH');

  const badTool = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers,
    body: createPayload('bbmg-bid-outline', {
      context: { approvalRequired: false, toolAllowlist: ['inloe_project_query'] },
    }),
  });
  assert.equal(badTool.status, 400);
  assert.equal(badTool.json.error.code, 'GW_TOOL_NOT_ALLOWED');
});

test('BBMG 九个任务在网关 mock 运行时下链路可通', async (t) => {
  const { sock, headers } = await boot(t, 'bbmg-mock', new MockRuntime({ stepDelayMs: 5 }));
  for (const taskType of Object.keys(BBMG_TASK_PROFILES)) {
    const created = await request({
      socketPath: sock,
      method: 'POST',
      path: '/internal/agent/tasks',
      headers,
      body: createPayload(taskType),
    });
    assert.equal(created.status, 202, `${taskType} 建单失败：${created.text}`);
    const task = await waitTerminal(sock, headers, created.json.taskId);
    assert.equal(task.state, 'COMPLETED', `${taskType} 状态异常：${task.errorCode}`);
    assert.equal(task.result.status, 'ok');
    assert.equal(validateBbmgEnvelope(taskType, task.result), null);
  }
});
