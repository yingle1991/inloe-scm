/**
 * 招采问数 Skills：包导出/导入、版本历史/恢复、使用观测与 tool/call 解析。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import path from 'node:path';
import { tmpdir } from 'node:os';
import { rm } from 'node:fs/promises';
import createGateway from '../src/server.mjs';
import { MemorySkillStore } from '../src/store/skillStore.mjs';
import { skillNameFromToolCall } from '../src/runtime/toolCallMeta.mjs';
import { request, socketPathFor, cleanupSocket, jsonHeaders } from './uds-client.mjs';

const TENANT = 'tenant_001';
const BASE = '/internal/agent/profiles/bid-ask/skills';

class AskRuntime {
  async start(ctx) {
    await ctx.setResult({
      schemaVersion: 'bid-ask/1.0',
      taskId: ctx.task.taskId,
      status: 'succeeded',
      answer: 'ok',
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
  const scopeRoot = path.join(tmpdir(), `inloe-skill-pkg-${tag}-${process.pid}-${Math.random().toString(36).slice(2, 6)}`);
  const store = new MemorySkillStore();
  const server = createGateway({
    runtime: new AskRuntime(),
    scopeRoot,
    taskTimeoutMs: 60_000,
    skillStore: store,
  });
  await new Promise((r) => server.listen(sock, r));
  t.after(async () => {
    server.closeAllConnections?.();
    server.close();
    cleanupSocket(sock);
    await rm(scopeRoot, { recursive: true, force: true });
  });
  return { sock, headers: jsonHeaders(TENANT), store };
}

test('Skill 使用观测：tool/call 解析只接受 skill 工具与合法技能名', () => {
  assert.equal(skillNameFromToolCall('skill', '{"name":"qianfan-kb-rag"}'), 'qianfan-kb-rag');
  assert.equal(skillNameFromToolCall('skill', { name: 'video-knowledge-search' }), 'video-knowledge-search');
  assert.equal(skillNameFromToolCall('skill', 'not-json'), null);
  assert.equal(skillNameFromToolCall('skill', '{"name":"../bad"}'), null);
  assert.equal(skillNameFromToolCall('inloe_ontology_query', '{"name":"qianfan-kb-rag"}'), null);
});

test('Skill 包导出/导入、版本历史与恢复、使用观测', async (t) => {
  const { sock, headers, store } = await boot(t, 'skill-package');
  const actorHeaders = { ...headers, 'x-inloe-creator': 'usr_admin' };

  const exported = await request({ socketPath: sock, path: `${BASE}/export`, headers });
  assert.equal(exported.status, 200);
  assert.equal(exported.json.format, 'inloe-skill-package');
  assert.equal(exported.json.version, '1.0');
  assert.equal(exported.json.agentProfile, 'bid-ask');
  assert.equal(exported.json.templateId, 'bid-ask');
  assert.equal(exported.json.skills.length, 5);
  assert.ok(exported.json.skills[0].instructions.includes('inloe_kb_query'));
  assert.equal(exported.json.skills[0].builtin, true);

  const updated = await request({
    socketPath: sock,
    method: 'PUT',
    path: `${BASE}/${encodeURIComponent('qianfan-kb-rag')}`,
    headers: actorHeaders,
    body: { name: '千帆知识库检索（版本一）' },
  });
  assert.equal(updated.status, 200, updated.text);
  assert.equal(updated.json.version.action, 'update');

  const created = await request({
    socketPath: sock,
    method: 'POST',
    path: BASE,
    headers: actorHeaders,
    body: {
      dshName: 'version-one-custom',
      name: '版本一自定义',
      description: '版本历史测试',
      instructions: '规则一',
      enabled: true,
    },
  });
  assert.equal(created.status, 201, created.text);
  assert.equal(created.json.version.action, 'create');

  const versions = await request({ socketPath: sock, path: `${BASE}/versions`, headers });
  assert.equal(versions.status, 200);
  assert.equal(versions.json.versions.length, 2);
  assert.equal(versions.json.versions[0].action, 'create');
  assert.equal(versions.json.versions[1].action, 'update');
  assert.equal(versions.json.versions[0].actor, 'usr_admin');
  const updateVersionId = versions.json.versions[1].id;

  await store.recordUsage({
    tenantId: TENANT,
    templateId: 'bid-ask',
    skillId: 'qianfan-kb-rag',
    taskId: 'task_usage_1',
    agentProfile: 'bid-ask',
  });
  await store.recordUsage({
    tenantId: TENANT,
    templateId: 'bid-ask',
    skillId: 'qianfan-kb-rag',
    taskId: 'task_usage_2',
    agentProfile: 'bid-ask',
  });
  await store.recordUsage({
    tenantId: TENANT,
    templateId: 'bid-ask',
    skillId: 'procurement-ontology-query',
    taskId: 'task_usage_3',
    agentProfile: 'bid-ask',
  });
  const usage = await request({ socketPath: sock, path: `${BASE}/usage`, headers });
  assert.equal(usage.status, 200);
  assert.equal(usage.json.totalCalls, 3);
  assert.equal(usage.json.usage[0].skillId, 'qianfan-kb-rag');
  assert.equal(usage.json.usage[0].usageCount, 2);
  assert.equal(usage.json.usage[0].lastTaskId, 'task_usage_2');

  const restored = await request({
    socketPath: sock,
    method: 'POST',
    path: `${BASE}/versions/${updateVersionId}/restore`,
    headers: actorHeaders,
  });
  assert.equal(restored.status, 200, restored.text);
  assert.equal(restored.json.restoredFrom, updateVersionId);
  assert.equal(restored.json.version.action, 'restore');
  assert.equal(restored.json.version.sourceVersionId, updateVersionId);
  assert.equal(restored.json.skills.length, 5);
  assert.equal(
    restored.json.skills.find((skill) => skill.skillId === 'qianfan-kb-rag').name,
    '千帆知识库检索（版本一）',
  );
  assert.ok(!restored.json.skills.some((skill) => skill.skillId === 'version-one-custom'));

  const afterRestoreExport = await request({ socketPath: sock, path: `${BASE}/export`, headers });
  const pkg = structuredClone(afterRestoreExport.json);
  pkg.skills[0].name = '千帆知识库检索（导入版）';
  pkg.skills.push({
    skillId: 'import-rule',
    dshName: 'import-rule',
    name: '导入规则',
    description: '导入包新增的自定义技能',
    instructions: '先给结论再列依据。',
    enabled: true,
    builtin: false,
  });

  const dryRun = await request({
    socketPath: sock,
    method: 'POST',
    path: `${BASE}/import`,
    headers: actorHeaders,
    body: { ...pkg, dryRun: true },
  });
  assert.equal(dryRun.status, 200, dryRun.text);
  assert.equal(dryRun.json.dryRun, true);
  assert.deepEqual(dryRun.json.summary, { total: 6, created: 1, updated: 1, unchanged: 4 });
  assert.equal(dryRun.json.skills.length, 5, 'dryRun 不应写入');
  assert.equal(dryRun.json.version, null);

  const imported = await request({
    socketPath: sock,
    method: 'POST',
    path: `${BASE}/import`,
    headers: actorHeaders,
    body: pkg,
  });
  assert.equal(imported.status, 200, imported.text);
  assert.equal(imported.json.summary.created, 1);
  assert.equal(imported.json.summary.updated, 1);
  assert.equal(imported.json.skills.length, 6);
  assert.equal(imported.json.version.action, 'import');
  assert.equal(
    imported.json.skills.find((skill) => skill.skillId === 'qianfan-kb-rag').name,
    '千帆知识库检索（导入版）',
  );
  assert.equal(imported.json.skills.find((skill) => skill.skillId === 'import-rule').builtin, false);

  const invalidFormat = await request({
    socketPath: sock,
    method: 'POST',
    path: `${BASE}/import`,
    headers: actorHeaders,
    body: { format: 'other', version: '1.0', skills: [] },
  });
  assert.equal(invalidFormat.status, 400);
  assert.equal(invalidFormat.json.error.code, 'GW_SKILL_PACKAGE_INVALID');

  const badBuiltin = structuredClone(pkg);
  badBuiltin.skills[0].dshName = 'renamed-builtin';
  const rejectedBuiltin = await request({
    socketPath: sock,
    method: 'POST',
    path: `${BASE}/import`,
    headers: actorHeaders,
    body: badBuiltin,
  });
  assert.equal(rejectedBuiltin.status, 400);
  assert.equal(rejectedBuiltin.json.error.code, 'GW_SKILL_PACKAGE_INVALID');

  const missingVersion = await request({
    socketPath: sock,
    method: 'POST',
    path: `${BASE}/versions/99999/restore`,
    headers: actorHeaders,
  });
  assert.equal(missingVersion.status, 404);
  assert.equal(missingVersion.json.error.code, 'GW_SKILL_VERSION_NOT_FOUND');

  const listAfter = await request({ socketPath: sock, path: `${BASE}/versions?limit=10`, headers });
  assert.equal(listAfter.json.versions.length, 4);
  assert.equal(listAfter.json.versions[0].action, 'import');
});
