/**
 * 招采问数 Skills：内置技能、覆盖层渲染、维护接口、本体检索与本地插件工具。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import path from 'node:path';
import { tmpdir } from 'node:os';
import { readFile, rm } from 'node:fs/promises';
import createGateway from '../src/server.mjs';
import { MemorySkillStore } from '../src/store/skillStore.mjs';
import {
  mergeSolutionSkills,
  renderSolutionSkillDir,
  skillProfileFor,
} from '../src/profiles/solutionSkills.mjs';
import {
  BID_ASK_SKILLS,
  BID_ASK_TEMPLATE_ID,
  bidAskPublicProfile,
  bidAskSkillProfile,
} from '../src/profiles/bidAskProfile.mjs';
import { buildBidAskPrompt } from '../src/prompts/bid-ask.mjs';
import { queryProcurementOntology } from '../../plugins/inloe-demo-plugin/src/tools/ontology-query.mjs';
import { request, socketPathFor, cleanupSocket, jsonHeaders } from './uds-client.mjs';

const TENANT = 'tenant_001';

class AskRuntime {
  async start(ctx) {
    await ctx.setResult({
      schemaVersion: 'bid-ask/1.0',
      taskId: ctx.task.taskId,
      status: 'succeeded',
      answer: '已加载技能。',
      citations: [],
      dataMeta: [],
      usedTools: [],
      limits: [],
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
  const scopeRoot = path.join(tmpdir(), `inloe-bid-ask-skill-${tag}-${process.pid}-${Math.random().toString(36).slice(2, 6)}`);
  const server = createGateway({
    runtime: new AskRuntime(),
    scopeRoot,
    taskTimeoutMs: 60_000,
    skillStore: new MemorySkillStore(),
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

test('问数内置 Skills：8 个技能覆盖千帆/数仓/项目/视频/本体/企业资料/人资/任务', async (t) => {
  assert.equal(BID_ASK_SKILLS.length, 8);
  assert.equal(bidAskSkillProfile().templateId, BID_ASK_TEMPLATE_ID);
  assert.equal(skillProfileFor('bid-ask').templateId, 'bid-ask');
  assert.equal(skillProfileFor('bid-analysis'), null);
  const publicProfile = bidAskPublicProfile();
  assert.ok(publicProfile.description.includes('招采'));
  assert.equal(publicProfile.demoQuestions.length, 8);
  assert.ok(publicProfile.demoQuestions.some((question) => question.includes('投标保证金')));
  assert.ok(publicProfile.demoQuestions.some((question) => question.includes('中标')));
  assert.equal(publicProfile.skills.length, 8);
  const dshNames = BID_ASK_SKILLS.map((skill) => skill.dshName);
  assert.deepEqual(dshNames, [
    'qianfan-kb-rag',
    'procurement-data-warehouse',
    'bid-project-evidence',
    'video-knowledge-search',
    'procurement-ontology-query',
    'enterprise-materials-knowledge',
    'hr-talent-insight',
    'task-center-guide',
  ]);
  for (const skill of BID_ASK_SKILLS) {
    assert.ok(skill.skillId && skill.name && skill.description);
    assert.match(skill.dshName, /^[a-z0-9]+(?:-[a-z0-9]+)*$/);
    assert.ok(skill.instructions.length > 100, `${skill.dshName} 指令过短`);
    assert.ok(!skill.instructions.includes('inloe_result_submit'));
  }
  const merged = mergeSolutionSkills(BID_ASK_SKILLS, []);
  assert.equal(merged.length, 8);
  assert.ok(merged.every((skill) => skill.builtin && !skill.customized && skill.enabled));
  assert.ok(merged[0].instructions.startsWith('# 千帆知识库检索'));
  assert.ok(merged.find((skill) => skill.dshName === 'procurement-data-warehouse').instructions.includes('MAX(tax_total)'));

  const root = path.join(tmpdir(), `inloe-bid-ask-skills-${process.pid}-${Math.random().toString(36).slice(2, 6)}`);
  t.after(() => rm(root, { recursive: true, force: true }));
  const disabled = mergeSolutionSkills(BID_ASK_SKILLS, [{
    templateId: BID_ASK_TEMPLATE_ID,
    skillId: 'video-knowledge-search',
    dshName: 'video-knowledge-search',
    name: '视频知识检索',
    description: BID_ASK_SKILLS.find((s) => s.skillId === 'video-knowledge-search').description,
    instructions: '',
    enabled: false,
    builtin: true,
  }]);
  const active = await renderSolutionSkillDir({ root, skills: disabled });
  assert.equal(active.length, 7);
  const md = await readFile(path.join(root, 'qianfan-kb-rag', 'SKILL.md'), 'utf8');
  assert.match(md, /^---\nname: qianfan-kb-rag\ndescription: "/);
  assert.ok(md.includes('inloe_kb_query'));
  assert.ok(md.includes('kind=`knowledge`') || md.includes('knowledge'));
  assert.ok(md.includes('页面入口与办理引导（知识库辅助 actions）'));
  assert.ok(md.includes('白名单'));
  const projectMd = await readFile(path.join(root, 'bid-project-evidence', 'SKILL.md'), 'utf8');
  assert.ok(projectMd.includes('bid.documents.upload'));
  assert.ok(projectMd.includes('actions'));
  await assert.rejects(readFile(path.join(root, 'video-knowledge-search', 'SKILL.md'), 'utf8'), { code: 'ENOENT' });
});

test('问数提示词按启用状态注入 Skills：停用不出现，空数组声明未启用', () => {
  const task = { taskId: 'task_bid_skills', taskType: 'bid-ask', projectId: 'project_001' };
  const merged = mergeSolutionSkills(BID_ASK_SKILLS, [{
    templateId: BID_ASK_TEMPLATE_ID,
    skillId: 'qianfan-kb-rag',
    dshName: 'qianfan-kb-rag',
    name: '千帆知识库检索（停用）',
    description: '停用测试',
    instructions: '',
    enabled: false,
    builtin: true,
  }]);
  const prompt = buildBidAskPrompt({ task, requirements: '投标保证金比例？', skills: merged });
  assert.ok(prompt.includes('可用技能'));
  assert.ok(prompt.includes('调用 skill 工具加载'));
  assert.ok(!prompt.includes('- qianfan-kb-rag'));
  assert.ok(prompt.includes('procurement-data-warehouse'));
  assert.ok(prompt.includes('procurement-ontology-query'));

  const none = buildBidAskPrompt({ task, requirements: '你好', skills: [] });
  assert.ok(none.includes('未启用任何技能'));
  assert.ok(!none.includes('- qianfan-kb-rag'));
  assert.ok(none.includes('inloe_ontology_query'));
});

test('问数本体检索：口径/映射/过滤/参数校验', () => {
  const amount = queryProcurementOntology({ query: '成交金额口径', type: 'constraint', limit: 3 });
  assert.equal(amount.source, 'inloe-procurement-ontology');
  assert.equal(amount.items[0].id, 'constraint-deal-amount-dedup');
  assert.ok(amount.items.every((item) => item.type === 'constraint'));
  assert.ok(amount.items[0].definition.includes('MAX(tax_total)'));

  const mapping = queryProcurementOntology({ query: 'inloe_data_deal_query', type: 'mapping' });
  assert.ok(mapping.items.some((item) => item.id === 'mapping-deal-query'));

  const none = queryProcurementOntology({ query: '完全不存在的本体词条xyz' });
  assert.equal(none.total, 0);
  assert.deepEqual(none.items, []);
  assert.throws(() => queryProcurementOntology({}), (err) => err.code === 'ONTOLOGY_INVALID_PARAM');
  assert.throws(() => queryProcurementOntology({ query: 'x', type: 'bad' }), (err) => err.code === 'ONTOLOGY_INVALID_PARAM');
  assert.throws(() => queryProcurementOntology({ query: 'x', limit: 30 }), (err) => err.code === 'ONTOLOGY_INVALID_PARAM');
  assert.throws(() => queryProcurementOntology({ query: 'x', projectId: 'project_001' }), (err) => err.code === 'ONTOLOGY_INVALID_PARAM');
});

test('问数 Skill 维护接口：内置可编辑/停用/恢复，自定义可增删，目录与提示词生效', async (t) => {
  const { sock, headers } = await boot(t, 'bid-ask-skill-maintenance');
  const base = '/internal/agent/profiles/bid-ask/skills';

  const listed = await request({ socketPath: sock, path: base, headers });
  assert.equal(listed.status, 200);
  assert.equal(listed.json.agentProfile, 'bid-ask');
  assert.equal(listed.json.templateId, 'bid-ask');
  assert.equal(listed.json.label, '招采问数');
  assert.equal(listed.json.skills.length, 8);
  assert.ok(listed.json.skills.every((skill) => skill.builtin && skill.enabled));

  const profiles = await request({ socketPath: sock, path: '/internal/agent/profiles', headers });
  const ask = profiles.json.profiles.find((profile) => profile.agentProfile === 'bid-ask');
  assert.equal(ask.family, 'standard');
  assert.equal(ask.label, '招采问数');
  assert.equal(ask.templateId, 'bid-ask');
  assert.equal(ask.promptVersion, 'bid-ask/v2');
  assert.ok(ask.description.includes('招采'));
  assert.equal(ask.demoQuestions.length, 8);
  assert.ok(ask.toolAllowlist.includes('inloe_ontology_query'));
  assert.equal(ask.toolAllowlist.length, 27);
  assert.equal(ask.skills.length, 8);
  assert.equal(ask.skills[0].dshName, 'qianfan-kb-rag');

  const kbId = encodeURIComponent('qianfan-kb-rag');
  const updated = await request({
    socketPath: sock,
    method: 'PUT',
    path: `${base}/${kbId}`,
    headers: { ...headers, 'x-inloe-creator': 'usr_admin' },
    body: {
      name: '千帆知识库检索（维护版）',
      description: '维护后的说明',
      instructions: '先列知识库再检索，引用 chunkId。',
      enabled: true,
    },
  });
  assert.equal(updated.status, 200);
  assert.equal(updated.json.skill.name, '千帆知识库检索（维护版）');
  assert.equal(updated.json.skill.customized, true);
  assert.equal(updated.json.skill.builtin, true);
  assert.equal(updated.json.skill.updatedBy, 'usr_admin');

  const disabled = await request({
    socketPath: sock,
    method: 'PUT',
    path: `${base}/${encodeURIComponent('procurement-data-warehouse')}`,
    headers,
    body: { enabled: false },
  });
  assert.equal(disabled.status, 200);
  assert.equal(disabled.json.skill.enabled, false);

  const cannotRename = await request({
    socketPath: sock,
    method: 'PUT',
    path: `${base}/${kbId}`,
    headers,
    body: { dshName: 'renamed-kb' },
  });
  assert.equal(cannotRename.status, 400);
  assert.equal(cannotRename.json.error.code, 'GW_SKILL_INVALID');

  const deleteBuiltin = await request({
    socketPath: sock,
    method: 'DELETE',
    path: `${base}/${kbId}`,
    headers,
  });
  assert.equal(deleteBuiltin.status, 400);
  assert.equal(deleteBuiltin.json.error.code, 'GW_BUILTIN_SKILL_DELETE_FORBIDDEN');

  const created = await request({
    socketPath: sock,
    method: 'POST',
    path: base,
    headers: { ...headers, 'x-inloe-creator': 'usr_admin' },
    body: {
      dshName: 'custom-bid-rule',
      name: '自定义问数规则',
      description: '补充问数回答格式',
      instructions: '先给出结论，再列出数据口径。',
      enabled: true,
    },
  });
  assert.equal(created.status, 201, created.text);
  assert.equal(created.json.skill.skillId, 'custom-bid-rule');
  assert.equal(created.json.skill.builtin, false);
  assert.equal(created.json.skills.length, 9);

  const afterProfiles = await request({ socketPath: sock, path: '/internal/agent/profiles', headers });
  const askAfter = afterProfiles.json.profiles.find((profile) => profile.agentProfile === 'bid-ask');
  assert.equal(askAfter.skills.length, 9);
  assert.equal(askAfter.skills.find((skill) => skill.skillId === 'procurement-data-warehouse').enabled, false);
  assert.equal(askAfter.skills.find((skill) => skill.skillId === 'qianfan-kb-rag').name, '千帆知识库检索（维护版）');
  assert.ok(askAfter.skills.some((skill) => skill.dshName === 'custom-bid-rule'));

  const reset = await request({
    socketPath: sock,
    method: 'POST',
    path: `${base}/${kbId}/reset`,
    headers,
  });
  assert.equal(reset.status, 200);
  assert.equal(reset.json.skill.name, '千帆知识库检索');
  assert.equal(reset.json.skill.customized, false);
  assert.equal(reset.json.skill.enabled, true);

  const deleted = await request({
    socketPath: sock,
    method: 'DELETE',
    path: `${base}/custom-bid-rule`,
    headers,
  });
  assert.equal(deleted.status, 200);
  assert.equal(deleted.json.deleted, true);
  assert.equal(deleted.json.skills.length, 8);

  const unknown = await request({
    socketPath: sock,
    path: '/internal/agent/profiles/bid-analysis/skills',
    headers,
  });
  assert.equal(unknown.status, 404);
  assert.equal(unknown.json.error.code, 'GW_PROFILE_NOT_FOUND');
});

test('DSH 插件：问数白名单含本体工具时注册本地只读工具且不代理 Java', async (t) => {
  const calls = [];
  const api = http.createServer(async (req, res) => {
    for await (const _chunk of req) { /* drain */ }
    calls.push(req.url);
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ result: {} }));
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
  process.env.INLOE_TASK_ALLOWLIST = JSON.stringify(['inloe_ontology_query']);
  process.env.INLOE_BID_TOKEN = 'v1.payload.sig';
  process.env.INLOE_BID_API_BASE_URL = `http://127.0.0.1:${api.address().port}`;

  const plugin = await import('../../plugins/inloe-dsh-plugin/src/index.mjs?case=bid-ask-ontology');
  const tools = new Map();
  plugin.apply({
    tools: { register: (tool) => tools.set(tool.name, tool) },
    get: () => null,
  });
  assert.deepEqual([...tools.keys()], ['inloe_ontology_query']);
  const output = await tools.get('inloe_ontology_query').execute(
    { params: { query: '成交金额口径', type: 'constraint', limit: 2 } },
    { agent: { session: { id: 'sess_task_ontology' } }, callId: 'call_1', signal: undefined },
  );
  assert.equal(output.source, 'inloe-procurement-ontology');
  assert.equal(output.items[0].id, 'constraint-deal-amount-dedup');
  assert.deepEqual(calls, [], '本地本体工具不得请求 Java 工具代理');
});
