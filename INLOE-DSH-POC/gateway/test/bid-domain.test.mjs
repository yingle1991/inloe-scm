/**
 * B5 招采域编排：任务配对、工具白名单、内部令牌与 Java 工具代理。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import path from 'node:path';
import { tmpdir } from 'node:os';
import { createHmac } from 'node:crypto';
import { rm } from 'node:fs/promises';
import createGateway from '../src/server.mjs';
import {
  AGENT_PROFILES,
  PROFILE_TOOL_ALLOWLIST,
  assertTaskProfile,
  resolveToolAllowlist,
} from '../src/auth.mjs';
import { BID_REVIEW_ALLOWLIST } from '../../plugins/inloe-demo-plugin/src/bid-catalog.mjs';
import { bidRoleForAllowlist, mintBidToken } from '../src/bidToken.mjs';
import { buildBidDomainReviewPrompt } from '../src/prompts/bid-domain-review.mjs';
import { invokeBidTool, taskToolAllowlist } from '../../plugins/inloe-demo-plugin/src/tools/bid-tool.mjs';
import { request, socketPathFor, cleanupSocket, jsonHeaders } from './uds-client.mjs';

const TENANT = 'tenant_001';
const delay = (ms) => new Promise((r) => setTimeout(r, ms));

test('白名单：bid-domain-review 默认 18 个 Java 工具，且不能混入 legacy 工具', () => {
  assert.ok(AGENT_PROFILES.includes('bid-domain-review'));
  assert.deepEqual(resolveToolAllowlist(null, 'bid-domain-review'), [...BID_REVIEW_ALLOWLIST]);
  assert.deepEqual(
    resolveToolAllowlist(['inloe_bid_document_list', 'inloe_bid_document_list'], 'bid-domain-review'),
    ['inloe_bid_document_list'],
  );
  assert.throws(
    () => resolveToolAllowlist(['inloe_result_submit'], 'bid-domain-review'),
    (err) => err.code === 'GW_TOOL_NOT_ALLOWED',
  );
  assert.deepEqual(PROFILE_TOOL_ALLOWLIST['bid-analysis'], [
    'inloe_project_query',
    'inloe_document_parse',
    'inloe_result_submit',
  ]);
});

test('任务类型与数字员工必须配对', () => {
  assert.equal(assertTaskProfile('bid-domain-review', 'bid-domain-review'), true);
  assert.throws(
    () => assertTaskProfile('bid-domain-review', 'bid-analysis'),
    (err) => err.code === 'GW_TASK_PROFILE_MISMATCH',
  );
  assert.throws(
    () => assertTaskProfile('BID_DOCUMENT_ANALYSIS', 'bid-domain-review'),
    (err) => err.code === 'GW_TASK_PROFILE_MISMATCH',
  );
});

test('内部令牌：与 Java 同格式，角色按白名单最高等级决定', () => {
  assert.equal(bidRoleForAllowlist(['inloe_bid_document_list']), 'viewer');
  assert.equal(bidRoleForAllowlist(['inloe_bid_document_list', 'inloe_bid_index_build']), 'analyst');
  assert.equal(bidRoleForAllowlist(['inloe_bid_index_build', 'inloe_bid_export_plan']), 'admin');
  assert.equal(bidRoleForAllowlist(['inloe_project_query']), null);

  const token = mintBidToken({
    tenantId: TENANT,
    orgId: 'org_a',
    projectId: 'project_001',
    taskId: 'task_1',
    role: 'admin',
    secret: 's3cret',
    ttlSeconds: 600,
    now: 1_700_000_000_000,
  });
  const [prefix, body, signature] = token.split('.');
  assert.equal(prefix, 'v1');
  assert.equal(
    createHmac('sha256', 's3cret').update(body, 'ascii').digest('base64url'),
    signature,
  );
  const payload = JSON.parse(Buffer.from(body, 'base64url').toString('utf8'));
  assert.deepEqual(payload, {
    tenantId: TENANT,
    orgId: 'org_a',
    projectId: 'project_001',
    taskId: 'task_1',
    role: 'admin',
    exp: 1_700_000_600,
  });
  assert.throws(
    () => mintBidToken({ tenantId: TENANT, taskId: 't', role: 'admin', secret: '' }),
    (err) => err.code === 'GW_INTERNAL_TOKEN_MISSING',
  );
});

test('内部令牌可选携带 kbScopeIds 绑定唯一知识库范围', () => {
  const token = mintBidToken({
    tenantId: TENANT,
    projectId: 'project_001',
    taskId: 'task_ops',
    role: 'viewer',
    kbScopeIds: ['kb-only', 'kb-only', 'kb-two'],
    secret: 's3cret',
    ttlSeconds: 600,
    now: 1_700_000_000_000,
  });
  const [, body] = token.split('.');
  const payload = JSON.parse(Buffer.from(body, 'base64url').toString('utf8'));
  assert.deepEqual(payload.kbScopeIds, ['kb-only', 'kb-two']);
  assert.equal(payload.role, 'viewer');

  const unscoped = mintBidToken({
    tenantId: TENANT,
    taskId: 'task_plain',
    role: 'viewer',
    secret: 's3cret',
    ttlSeconds: 600,
    now: 1_700_000_000_000,
  });
  const plainPayload = JSON.parse(Buffer.from(unscoped.split('.')[1], 'base64url').toString('utf8'));
  assert.equal('kbScopeIds' in plainPayload, false);
});

test('域提示词：列全 18 个工具且不混入 legacy 结果提交', () => {
  const prompt = buildBidDomainReviewPrompt({
    task: { taskId: 'task_1', taskType: 'bid-domain-review', projectId: 'project_001' },
    fileIds: ['file_a.txt'],
    documentId: 'doc_1',
    subject: '甲公司',
    requirements: '出解读报告',
  });
  for (const name of BID_REVIEW_ALLOWLIST) {
    assert.ok(prompt.includes(name), `缺少工具 ${name}`);
  }
  assert.ok(!prompt.includes('inloe_result_submit'));
  assert.ok(prompt.includes('"documentId":"doc_1"'));
  assert.ok(prompt.includes('"subject":"甲公司"'));
});

test('DSH 插件：按任务白名单只注册允许的工具', async (t) => {
  const old = process.env.INLOE_TASK_ALLOWLIST;
  t.after(() => {
    if (old == null) delete process.env.INLOE_TASK_ALLOWLIST;
    else process.env.INLOE_TASK_ALLOWLIST = old;
  });
  process.env.INLOE_TASK_ALLOWLIST = JSON.stringify(['inloe_bid_document_list']);
  const plugin = await import('../../plugins/inloe-dsh-plugin/src/index.mjs?case=allowlist');
  const registered = [];
  plugin.apply({ tools: { register: (tool) => registered.push(tool.name) }, get: () => null });
  assert.deepEqual(registered, ['inloe_bid_document_list']);
});

test('DSH 插件：legacy 白名单不注册任何 Java 招采工具', async (t) => {
  const old = process.env.INLOE_TASK_ALLOWLIST;
  t.after(() => {
    if (old == null) delete process.env.INLOE_TASK_ALLOWLIST;
    else process.env.INLOE_TASK_ALLOWLIST = old;
  });
  process.env.INLOE_TASK_ALLOWLIST = JSON.stringify(['inloe_project_query']);
  const plugin = await import('../../plugins/inloe-dsh-plugin/src/index.mjs?case=legacy');
  const registered = [];
  plugin.apply({ tools: { register: (tool) => registered.push(tool.name) }, get: () => null });
  assert.deepEqual(registered, ['inloe_project_query']);
});

test('审批分级：T1 直通，T3/T4 导出先审批，拒绝则不调用 Java', async (t) => {
  let hits = 0;
  const api = http.createServer((req, res) => {
    hits += 1;
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ result: { ok: true } }));
  });
  await new Promise((r) => api.listen(0, '127.0.0.1', r));
  t.after(() => new Promise((r) => api.close(r)));
  const { port } = api.address();

  const keys = ['INLOE_TASK_ALLOWLIST', 'INLOE_BID_TOKEN', 'INLOE_BID_API_BASE_URL'];
  const old = Object.fromEntries(keys.map((key) => [key, process.env[key]]));
  t.after(() => {
    for (const key of keys) {
      if (old[key] == null) delete process.env[key];
      else process.env[key] = old[key];
    }
  });
  process.env.INLOE_TASK_ALLOWLIST = JSON.stringify(['inloe_bid_document_list', 'inloe_bid_export_plan']);
  process.env.INLOE_BID_TOKEN = 'v1.payload.sig';
  process.env.INLOE_BID_API_BASE_URL = `http://127.0.0.1:${port}`;

  const plugin = await import('../../plugins/inloe-dsh-plugin/src/index.mjs?case=approval');
  const tools = new Map();
  const approvals = [];
  plugin.apply({
    tools: { register: (tool) => tools.set(tool.name, tool) },
    get: (service) => service === 'approval' ? {
      request: async (req) => {
        approvals.push(req.toolName);
        return 'rejected';
      },
    } : null,
  });
  const exec = (id) => ({ agent: { session: { id: `sess_task_${id}` } }, callId: `call_${id}`, signal: undefined });

  await tools.get('inloe_bid_document_list').execute({ params: {} }, exec('t1'));
  assert.equal(hits, 1);
  assert.deepEqual(approvals, []);

  await assert.rejects(
    () => tools.get('inloe_bid_export_plan').execute({ params: {} }, exec('t4')),
    (err) => err.code === 'APPROVAL_REJECTED',
  );
  assert.deepEqual(approvals, ['inloe_bid_export_plan']);
  assert.equal(hits, 1, '审批拒绝后不得调用 Java 工具');
});

test('Java 工具代理：路径/令牌/参数正确，返回 result 体', async (t) => {
  const calls = [];
  const server = http.createServer(async (req, res) => {
    let raw = '';
    for await (const chunk of req) raw += chunk;
    calls.push({
      method: req.method,
      url: req.url,
      authorization: req.headers.authorization,
      body: JSON.parse(raw),
    });
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ result: { ok: true } }));
  });
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  t.after(() => new Promise((r) => server.close(r)));
  const { port } = server.address();

  const oldEnv = {
    allowlist: process.env.INLOE_TASK_ALLOWLIST,
    token: process.env.INLOE_BID_TOKEN,
    base: process.env.INLOE_BID_API_BASE_URL,
  };
  t.after(() => {
    for (const [key, value] of [
      ['INLOE_TASK_ALLOWLIST', oldEnv.allowlist],
      ['INLOE_BID_TOKEN', oldEnv.token],
      ['INLOE_BID_API_BASE_URL', oldEnv.base],
    ]) {
      if (value == null) delete process.env[key];
      else process.env[key] = value;
    }
  });
  process.env.INLOE_TASK_ALLOWLIST = JSON.stringify(['inloe_bid_document_list']);
  process.env.INLOE_BID_TOKEN = 'v1.payload.sig';
  process.env.INLOE_BID_API_BASE_URL = `http://127.0.0.1:${port}/`;

  assert.deepEqual(taskToolAllowlist(), ['inloe_bid_document_list']);
  const result = await invokeBidTool('inloe_bid_document_list', { limit: 5 });
  assert.deepEqual(result, { ok: true });
  assert.equal(calls.length, 1);
  assert.equal(calls[0].method, 'POST');
  assert.equal(calls[0].url, '/internal/bid/tools/inloe_bid_document_list');
  assert.equal(calls[0].authorization, 'Bearer v1.payload.sig');
  assert.deepEqual(calls[0].body, { params: { limit: 5 } });

  await assert.rejects(
    () => invokeBidTool('inloe_bid_export_plan', {}),
    (err) => err.code === 'GW_TOOL_NOT_ALLOWED',
  );
});

class DomainRuntime {
  async start(ctx) {
    await ctx.setResult({
      schemaVersion: '1.0',
      taskId: ctx.task.taskId,
      status: 'succeeded',
      summary: '域任务完成',
      documents: [{ documentId: 'doc_1', kind: 'tender' }],
      artifacts: [],
    });
    return { sessionId: `sess_${ctx.task.taskId}` };
  }

  async invokeTool() {
    throw new Error('not used');
  }

  cancel() {}
}

async function boot(t, tag) {
  const sock = socketPathFor(tag);
  const scopeRoot = path.join(tmpdir(), `inloe-bid-domain-${tag}-${process.pid}-${Math.random().toString(36).slice(2, 6)}`);
  const server = createGateway({ runtime: new DomainRuntime(), scopeRoot, taskTimeoutMs: 60_000 });
  await new Promise((r) => server.listen(sock, r));
  t.after(async () => {
    server.closeAllConnections?.();
    server.close();
    cleanupSocket(sock);
    await rm(scopeRoot, { recursive: true, force: true });
  });
  return { sock, headers: jsonHeaders(TENANT) };
}

test('域任务：建单走 bid-domain-review，结果不被 tender-analysis 归一化', async (t) => {
  const { sock, headers } = await boot(t, 'domain-result');
  const created = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers,
    body: {
      tenantId: TENANT,
      projectId: 'project_001',
      taskType: 'bid-domain-review',
      agentProfile: 'bid-domain-review',
      clientRequestId: `req-domain-${Math.random().toString(36).slice(2)}`,
      input: { documentId: 'doc_1' },
      context: { approvalRequired: false, knowledgeScope: 'project' },
    },
  });
  assert.equal(created.status, 202);
  const taskId = created.json.taskId;

  const deadline = Date.now() + 5000;
  let task = null;
  while (Date.now() < deadline) {
    task = (await request({
      socketPath: sock,
      path: `/internal/agent/tasks/${taskId}`,
      headers,
    })).json;
    if (task.state === 'COMPLETED' || task.state === 'FAILED') break;
    await delay(15);
  }
  assert.equal(task.state, 'COMPLETED');
  assert.equal(task.result.summary, '域任务完成');
  assert.deepEqual(task.result.documents, [{ documentId: 'doc_1', kind: 'tender' }]);
  assert.equal(task.result.qualifications, undefined, '域结果不应被补成 tender-analysis 结构');
});

test('域任务：任务类型与数字员工错配直接 400', async (t) => {
  const { sock, headers } = await boot(t, 'domain-mismatch');
  const created = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers,
    body: {
      tenantId: TENANT,
      projectId: 'project_001',
      taskType: 'bid-domain-review',
      agentProfile: 'bid-analysis',
      clientRequestId: `req-mismatch-${Math.random().toString(36).slice(2)}`,
      input: { fileIds: [] },
      context: { approvalRequired: false },
    },
  });
  assert.equal(created.status, 400);
  assert.equal(created.json.error.code, 'GW_TASK_PROFILE_MISMATCH');
});
