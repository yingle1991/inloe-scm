/**
 * 千帆知识库工具接入 DSH：目录、profile 白名单、提示词、插件代理与引用归一化。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import {
  BID_ASK_ALLOWLIST,
  BID_REVIEW_ALLOWLIST,
  DATAHUB_ALLOWLIST,
  INLOE_TOOL_LEVELS,
  KB_ALLOWLIST,
  LEDGER_ALLOWLIST,
  QIANFAN_DB_ALLOWLIST,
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
  assert.deepEqual([...LEDGER_ALLOWLIST], ['inloe_ledger_query']);
  assert.equal(INLOE_TOOL_LEVELS.inloe_ledger_query, 'T1');
  assert.equal(inloeToolLevel('inloe_ledger_query'), 'T1');
  assert.equal(bidToolLevel('inloe_ledger_query'), 'T1');
  assert.equal(isInloeTool('inloe_ledger_query'), true);
  assert.equal(isBidDomainTool('inloe_ledger_query'), false);
  assert.equal(bidRoleForAllowlist(LEDGER_ALLOWLIST), 'viewer');
  assert.equal(BID_ASK_ALLOWLIST.includes('inloe_ledger_query'), false);
  assert.equal(BID_REVIEW_ALLOWLIST.includes('inloe_ledger_query'), false);
  assert.deepEqual([...QIANFAN_DB_ALLOWLIST], ['inloe_db_query']);
  assert.equal(INLOE_TOOL_LEVELS.inloe_db_query, 'T1');
  assert.equal(isInloeTool('inloe_db_query'), true);
  assert.equal(bidRoleForAllowlist(QIANFAN_DB_ALLOWLIST), 'viewer');
  assert.equal(BID_ASK_ALLOWLIST.includes('inloe_db_query'), false);
  assert.equal(BID_REVIEW_ALLOWLIST.includes('inloe_db_query'), false);
  assert.deepEqual([...DATAHUB_ALLOWLIST], ['inloe_data_describe', 'inloe_data_query']);
  for (const name of DATAHUB_ALLOWLIST) {
    assert.equal(INLOE_TOOL_LEVELS[name], 'T1');
    assert.equal(inloeToolLevel(name), 'T1');
    assert.equal(bidToolLevel(name), 'T1');
    assert.equal(isInloeTool(name), true);
    assert.equal(isBidDomainTool(name), false);
    assert.equal(bidRoleForAllowlist([name]), 'viewer');
    assert.equal(BID_ASK_ALLOWLIST.includes(name), false);
    assert.equal(BID_REVIEW_ALLOWLIST.includes(name), false);
  }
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

test('DSH 插件：INLOE_KB_SCOPE_IDS 强制单库检索、拒绝其他知识库并禁止列举知识库', async (t) => {
  const OPS_KB = '133ce878-2fc0-41ca-925e-5f26cb40b1c9';
  const calls = [];
  const api = http.createServer(async (req, res) => {
    let raw = '';
    for await (const chunk of req) raw += chunk;
    calls.push({ url: req.url, body: JSON.parse(raw) });
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ result: { source: 'qianfan-knowledge-base', chunks: [] } }));
  });
  await new Promise((r) => api.listen(0, '127.0.0.1', r));
  t.after(() => new Promise((r) => api.close(r)));

  const keys = ['INLOE_TASK_ALLOWLIST', 'INLOE_BID_TOKEN', 'INLOE_BID_API_BASE_URL', 'INLOE_KB_SCOPE_IDS'];
  const old = Object.fromEntries(keys.map((key) => [key, process.env[key]]));
  t.after(() => {
    for (const key of keys) {
      if (old[key] == null) delete process.env[key];
      else process.env[key] = old[key];
    }
  });
  process.env.INLOE_TASK_ALLOWLIST = JSON.stringify(['inloe_kb_query', 'inloe_kb_list']);
  process.env.INLOE_BID_TOKEN = 'v1.payload.sig';
  process.env.INLOE_BID_API_BASE_URL = `http://127.0.0.1:${api.address().port}`;
  process.env.INLOE_KB_SCOPE_IDS = JSON.stringify([OPS_KB]);

  const plugin = await import('../../plugins/inloe-dsh-plugin/src/index.mjs?case=kb-scope-tools');
  const tools = new Map();
  plugin.apply({
    tools: { register: (tool) => tools.set(tool.name, tool) },
    get: () => null,
  });
  const run = (name, params) => tools.get(name).execute(
    { params },
    { agent: { session: { id: 'sess_task_ops' } }, callId: 'call_scope', signal: undefined },
  );

  await run('inloe_kb_query', { query: '本期经营情况', top: 4 });
  assert.deepEqual(calls[0].body, {
    params: { query: '本期经营情况', top: 4, knowledgebaseIds: OPS_KB },
  });

  await run('inloe_kb_query', { query: '经营指标口径', knowledgebaseIds: OPS_KB });
  assert.deepEqual(calls[1].body, {
    params: { query: '经营指标口径', knowledgebaseIds: OPS_KB },
  });

  await assert.rejects(
    () => run('inloe_kb_query', { query: '越权检索', knowledgebaseIds: 'other-kb' }),
    (err) => err.code === 'GW_TOOL_KB_SCOPE_DENIED' && err.status === 403,
  );
  await assert.rejects(
    () => run('inloe_kb_query', { query: '混合检索', knowledgebaseIds: `${OPS_KB},other-kb` }),
    (err) => err.code === 'GW_TOOL_KB_SCOPE_DENIED',
  );
  await assert.rejects(
    () => run('inloe_kb_list', { pageSize: 5 }),
    (err) => err.code === 'GW_TOOL_KB_SCOPE_DENIED',
  );
  assert.equal(calls.length, 2, '被拒绝的调用不得发往 Java 内部通道');

  process.env.INLOE_KB_SCOPE_IDS = 'not-json';
  await assert.rejects(
    () => run('inloe_kb_query', { query: '异常范围配置' }),
    (err) => err.code === 'GW_TOOL_KB_SCOPE_INVALID',
  );
  assert.equal(calls.length, 2);
});

test('DSH 插件：inloe_db_query 必须绑定知识库范围并按白名单代理到 Java 内部通道', async (t) => {
  const OPS_KB = '133ce878-2fc0-41ca-925e-5f26cb40b1c9';
  const calls = [];
  const api = http.createServer(async (req, res) => {
    let raw = '';
    for await (const chunk of req) raw += chunk;
    calls.push({ url: req.url, auth: req.headers.authorization, body: JSON.parse(raw) });
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({
      result: { source: 'qianfan-database-app', answer: '已返回异常合同明细', events: [], references: [] },
    }));
  });
  await new Promise((r) => api.listen(0, '127.0.0.1', r));
  t.after(() => new Promise((r) => api.close(r)));

  const keys = [
    'INLOE_TASK_ALLOWLIST',
    'INLOE_BID_TOKEN',
    'INLOE_BID_API_BASE_URL',
    'INLOE_KB_SCOPE_IDS',
  ];
  const old = Object.fromEntries(keys.map((key) => [key, process.env[key]]));
  t.after(() => {
    for (const key of keys) {
      if (old[key] == null) delete process.env[key];
      else process.env[key] = old[key];
    }
  });
  process.env.INLOE_TASK_ALLOWLIST = JSON.stringify(['inloe_db_query']);
  process.env.INLOE_BID_TOKEN = 'v1.payload.sig';
  process.env.INLOE_BID_API_BASE_URL = `http://127.0.0.1:${api.address().port}`;
  delete process.env.INLOE_KB_SCOPE_IDS;

  const plugin = await import('../../plugins/inloe-dsh-plugin/src/index.mjs?case=db-query-tools');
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
  assert.deepEqual([...tools.keys()], ['inloe_db_query']);
  const run = (params) => tools.get('inloe_db_query').execute(
    { params },
    { agent: { session: { id: 'sess_task_ops_db' } }, callId: 'call_db', signal: undefined },
  );

  await assert.rejects(
    () => run({ query: '信息公司异常状态合同明细' }),
    (err) => err.code === 'GW_TOOL_KB_SCOPE_DENIED' && err.status === 403,
  );
  assert.equal(calls.length, 0, '未绑定知识库范围时不得发往 Java 内部通道');

  process.env.INLOE_KB_SCOPE_IDS = JSON.stringify([OPS_KB]);
  const output = await run({ query: '信息公司异常状态合同明细' });
  assert.equal(output.source, 'qianfan-database-app');
  assert.deepEqual(approvals, [], 'T1 数据库下钻工具不得进入审批');
  assert.equal(calls.length, 1);
  assert.equal(calls[0].url, '/internal/bid/tools/inloe_db_query');
  assert.equal(calls[0].auth, 'Bearer v1.payload.sig');
  assert.deepEqual(calls[0].body, { params: { query: '信息公司异常状态合同明细' } });
});

test('DSH 插件：inloe_ledger_query 必须绑定知识库范围并按白名单代理到 Java 内部通道', async (t) => {
  const OPS_KB = '133ce878-2fc0-41ca-925e-5f26cb40b1c9';
  const calls = [];
  const api = http.createServer(async (req, res) => {
    let raw = '';
    for await (const chunk of req) raw += chunk;
    calls.push({ url: req.url, auth: req.headers.authorization, body: JSON.parse(raw) });
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({
      result: {
        source: 'inloe-ledger',
        total: 1,
        returned: 1,
        summary: { totalCount: 1, totalAmountSum: 1000, receivedAmountSum: 0, paidAmountSum: 0, statusCounts: [] },
        rows: [{ contractNo: 'HT-001', contractStatus: '履约延期' }],
      },
    }));
  });
  await new Promise((r) => api.listen(0, '127.0.0.1', r));
  t.after(() => new Promise((r) => api.close(r)));

  const keys = [
    'INLOE_TASK_ALLOWLIST',
    'INLOE_BID_TOKEN',
    'INLOE_BID_API_BASE_URL',
    'INLOE_KB_SCOPE_IDS',
  ];
  const old = Object.fromEntries(keys.map((key) => [key, process.env[key]]));
  t.after(() => {
    for (const key of keys) {
      if (old[key] == null) delete process.env[key];
      else process.env[key] = old[key];
    }
  });
  process.env.INLOE_TASK_ALLOWLIST = JSON.stringify(['inloe_ledger_query']);
  process.env.INLOE_BID_TOKEN = 'v1.payload.sig';
  process.env.INLOE_BID_API_BASE_URL = `http://127.0.0.1:${api.address().port}`;
  delete process.env.INLOE_KB_SCOPE_IDS;

  const plugin = await import('../../plugins/inloe-dsh-plugin/src/index.mjs?case=ledger-query-tools');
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
  assert.deepEqual([...tools.keys()], ['inloe_ledger_query']);
  const run = (params) => tools.get('inloe_ledger_query').execute(
    { params },
    { agent: { session: { id: 'sess_task_ops_ledger' } }, callId: 'call_ledger', signal: undefined },
  );
  const params = { company: '信息公司', status: '履约延期,履约延期完成', limit: 10 };

  await assert.rejects(
    () => run(params),
    (err) => err.code === 'GW_TOOL_KB_SCOPE_DENIED' && err.status === 403,
  );
  assert.equal(calls.length, 0, '未绑定知识库范围时不得发往 Java 内部通道');

  process.env.INLOE_KB_SCOPE_IDS = JSON.stringify([OPS_KB]);
  const output = await run(params);
  assert.equal(output.source, 'inloe-ledger');
  assert.equal(output.total, 1);
  assert.deepEqual(approvals, [], 'T1 履约台账只读工具不得进入审批');
  assert.equal(calls.length, 1);
  assert.equal(calls[0].url, '/internal/bid/tools/inloe_ledger_query');
  assert.equal(calls[0].auth, 'Bearer v1.payload.sig');
  assert.deepEqual(calls[0].body, { params });
});

test('DSH 插件：数据中台工具必须绑定知识库范围并按白名单代理到 Java 内部通道', async (t) => {
  const OPS_KB = '133ce878-2fc0-41ca-925e-5f26cb40b1c9';
  const calls = [];
  const api = http.createServer(async (req, res) => {
    let raw = '';
    for await (const chunk of req) raw += chunk;
    calls.push({ url: req.url, auth: req.headers.authorization, body: JSON.parse(raw) });
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({
      result: { source: 'datahub', dataset: 'ledger_contract', total: 0, rows: [] },
    }));
  });
  await new Promise((r) => api.listen(0, '127.0.0.1', r));
  t.after(() => new Promise((r) => api.close(r)));

  const keys = [
    'INLOE_TASK_ALLOWLIST',
    'INLOE_BID_TOKEN',
    'INLOE_BID_API_BASE_URL',
    'INLOE_KB_SCOPE_IDS',
  ];
  const old = Object.fromEntries(keys.map((key) => [key, process.env[key]]));
  t.after(() => {
    for (const key of keys) {
      if (old[key] == null) delete process.env[key];
      else process.env[key] = old[key];
    }
  });
  process.env.INLOE_TASK_ALLOWLIST = JSON.stringify([...DATAHUB_ALLOWLIST]);
  process.env.INLOE_BID_TOKEN = 'v1.payload.sig';
  process.env.INLOE_BID_API_BASE_URL = `http://127.0.0.1:${api.address().port}`;
  delete process.env.INLOE_KB_SCOPE_IDS;

  const plugin = await import('../../plugins/inloe-dsh-plugin/src/index.mjs?case=datahub-query-tools');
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
  assert.deepEqual([...tools.keys()].sort(), [...DATAHUB_ALLOWLIST].sort());
  const run = (name, params) => tools.get(name).execute(
    { params },
    { agent: { session: { id: 'sess_task_ops_datahub' } }, callId: 'call_datahub', signal: undefined },
  );
  const queryParams = {
    dataset: 'ledger_contract',
    filters: { company: { op: 'eq', value: '信息公司' } },
    limit: 10,
  };
  const describeParams = { dataset: 'ledger_contract' };

  await assert.rejects(
    () => run('inloe_data_describe', describeParams),
    (err) => err.code === 'GW_TOOL_KB_SCOPE_DENIED' && err.status === 403,
  );
  await assert.rejects(
    () => run('inloe_data_query', queryParams),
    (err) => err.code === 'GW_TOOL_KB_SCOPE_DENIED' && err.status === 403,
  );
  assert.equal(calls.length, 0, '未绑定知识库范围时不得发往 Java 内部通道');

  process.env.INLOE_KB_SCOPE_IDS = JSON.stringify([OPS_KB]);
  const described = await run('inloe_data_describe', describeParams);
  assert.equal(described.source, 'datahub');
  const queried = await run('inloe_data_query', queryParams);
  assert.equal(queried.dataset, 'ledger_contract');
  assert.deepEqual(approvals, [], 'T1 数据中台工具不得进入审批');
  assert.equal(calls.length, 2);
  assert.equal(calls[0].url, '/internal/bid/tools/inloe_data_describe');
  assert.equal(calls[0].auth, 'Bearer v1.payload.sig');
  assert.deepEqual(calls[0].body, { params: describeParams });
  assert.equal(calls[1].url, '/internal/bid/tools/inloe_data_query');
  assert.deepEqual(calls[1].body, { params: queryParams });
});
