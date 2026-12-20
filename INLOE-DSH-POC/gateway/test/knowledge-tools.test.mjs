/**
 * 千帆知识库工具接入 DSH：目录、profile 白名单、提示词、插件代理与引用归一化。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import {
  BID_ASK_ALLOWLIST,
  BID_REVIEW_ALLOWLIST,
  INLOE_TOOL_LEVELS,
  KB_ALLOWLIST,
  bidToolLevel,
  inloeToolLevel,
  isBidDomainTool,
  isInloeTool,
} from '../../plugins/inloe-demo-plugin/src/bid-catalog.mjs';
import { resolveToolAllowlist } from '../src/auth.mjs';
import { bidRoleForAllowlist } from '../src/bidToken.mjs';
import { buildBidAskPrompt } from '../src/prompts/bid-ask.mjs';
import { buildBidDomainReviewPrompt } from '../src/prompts/bid-domain-review.mjs';
import { normalizeBidAskResult } from '../src/results/bidAsk.mjs';

test('知识库工具目录：2 个 T1 只读，纳入问数与域编排白名单', () => {
  assert.deepEqual([...KB_ALLOWLIST], ['inloe_kb_list', 'inloe_kb_query']);
  for (const name of KB_ALLOWLIST) {
    assert.equal(INLOE_TOOL_LEVELS[name], 'T1');
    assert.equal(inloeToolLevel(name), 'T1');
    assert.equal(bidToolLevel(name), 'T1');
    assert.equal(isInloeTool(name), true);
    assert.equal(isBidDomainTool(name), false);
    assert.equal(bidRoleForAllowlist([name]), 'viewer');
    assert.ok(BID_ASK_ALLOWLIST.includes(name));
    assert.ok(BID_REVIEW_ALLOWLIST.includes(name));
  }
  assert.equal(BID_ASK_ALLOWLIST.length, 17);
  assert.equal(BID_REVIEW_ALLOWLIST.length, 18);
  assert.deepEqual(resolveToolAllowlist(null, 'bid-ask'), [...BID_ASK_ALLOWLIST]);
  assert.deepEqual(resolveToolAllowlist(['inloe_kb_query'], 'bid-ask'), ['inloe_kb_query']);
  assert.equal(bidRoleForAllowlist([...BID_ASK_ALLOWLIST]), 'viewer');
  assert.throws(
    () => resolveToolAllowlist(['inloe_project_query'], 'bid-ask'),
    (err) => err.code === 'GW_TOOL_NOT_ALLOWED',
  );
});

test('提示词：问数与域编排都列出知识库工具，问数声明 knowledge 引用类型', () => {
  const ask = buildBidAskPrompt({
    task: { taskId: 'task_kb', taskType: 'bid-ask', projectId: 'project_001' },
    requirements: '投标保证金比例是多少？',
  });
  const review = buildBidDomainReviewPrompt({
    task: { taskId: 'task_rev', taskType: 'bid-domain-review', projectId: 'project_001' },
    requirements: '参考制度检查保证金条款',
  });
  for (const name of BID_ASK_ALLOWLIST) {
    assert.ok(ask.includes(name), `问数提示词缺少 ${name}`);
  }
  for (const name of BID_REVIEW_ALLOWLIST) {
    assert.ok(review.includes(name), `域提示词缺少 ${name}`);
  }
  for (const name of KB_ALLOWLIST) {
    assert.ok(ask.includes(name));
    assert.ok(review.includes(name));
  }
  assert.ok(ask.includes('kind 用 knowledge'));
  assert.ok(ask.includes('chunkId'));
});

test('引用归一化：保留 knowledge 切片引用', () => {
  const result = normalizeBidAskResult({
    status: 'succeeded',
    answer: '投标保证金不得超过预算金额的 2%。',
    citations: [{
      kind: 'knowledge',
      id: '11111111-1111-1111-1111-111111111111',
      title: '招采制度',
      locator: '招标制度·p2',
      quote: '投标保证金不得超过预算金额的 2%',
    }],
  }, { task: { taskId: 'task_kb' } });
  assert.equal(result.citations.length, 1);
  assert.equal(result.citations[0].kind, 'knowledge');
  assert.equal(result.citations[0].id, '11111111-1111-1111-1111-111111111111');
});

test('DSH 插件：知识库工具按白名单注册并经内部通道代理，T1 不触发审批', async (t) => {
  const calls = [];
  const api = http.createServer(async (req, res) => {
    let raw = '';
    for await (const chunk of req) raw += chunk;
    calls.push({ url: req.url, auth: req.headers.authorization, body: JSON.parse(raw) });
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ result: { source: 'qianfan-knowledge-base', chunks: [] } }));
  });
  await new Promise((r) => api.listen(0, '127.0.0.1', r));
  t.after(() => new Promise((r) => api.close(r)));

  const keys = ['INLOE_TASK_ALLOWLIST', 'INLOE_BID_TOKEN', 'INLOE_BID_API_BASE_URL'];
  const old = Object.fromEntries(keys.map((key) => [key, process.env[key]]));
  t.after(() => {
    for (const key of keys) {
      if (old[key] == null) delete process.env[key];
      else process.env[key] = old[key];
    }
  });
  process.env.INLOE_TASK_ALLOWLIST = JSON.stringify([...KB_ALLOWLIST]);
  process.env.INLOE_BID_TOKEN = 'v1.payload.sig';
  process.env.INLOE_BID_API_BASE_URL = `http://127.0.0.1:${api.address().port}`;

  const plugin = await import('../../plugins/inloe-dsh-plugin/src/index.mjs?case=kb-tools');
  const tools = new Map();
  const approvals = [];
  plugin.apply({
    tools: { register: (tool) => tools.set(tool.name, tool) },
    get: (service) => service === 'approval' ? {
      request: async (req) => {
        approvals.push(req.toolName);
        return 'allowed-once';
      },
    } : null,
  });
  assert.deepEqual([...tools.keys()].sort(), [...KB_ALLOWLIST].sort());

  const output = await tools.get('inloe_kb_query').execute(
    { params: { query: '投标保证金比例', top: 3 } },
    { agent: { session: { id: 'sess_task_kb' } }, callId: 'call_1', signal: undefined },
  );
  assert.deepEqual(output, { source: 'qianfan-knowledge-base', chunks: [] });
  assert.deepEqual(approvals, [], 'T1 知识库工具不得进入审批');
  assert.equal(calls[0].url, '/internal/bid/tools/inloe_kb_query');
  assert.equal(calls[0].auth, 'Bearer v1.payload.sig');
  assert.deepEqual(calls[0].body, { params: { query: '投标保证金比例', top: 3 } });

  await tools.get('inloe_kb_list').execute(
    { params: { pageSize: 5 } },
    { agent: { session: { id: 'sess_task_kb' } }, callId: 'call_2', signal: undefined },
  );
  assert.equal(calls[1].url, '/internal/bid/tools/inloe_kb_list');
  assert.deepEqual(calls[1].body, { params: { pageSize: 5 } });
});
