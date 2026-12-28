/**
 * 行业方案数字员工（router_agent solution_templates 迁移）：
 * 注册、配对、能力目录、提示词、结果信封、mock 全链路与模板完整性。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import path from 'node:path';
import { tmpdir } from 'node:os';
import { readFile, rm } from 'node:fs/promises';
import createGateway from '../src/server.mjs';
import { MemorySkillStore } from '../src/store/skillStore.mjs';
import {
  defaultSkillInstructions,
  mergeSolutionSkills,
  renderSolutionSkillDir,
} from '../src/profiles/solutionSkills.mjs';
import { MockRuntime } from '../src/runtime/mock.mjs';
import {
  AGENT_PROFILES,
  HR_ALLOWLIST,
  PROFILE_TOOL_ALLOWLIST,
  assertTaskProfile,
  resolveToolAllowlist,
} from '../src/auth.mjs';
import {
  SOLUTION_AGENT_PROFILES,
  SOLUTION_TASK_PROFILES,
  buildSolutionPrompt,
  solutionKnowledgeBase,
  solutionProfile,
  solutionToolAllowlist,
  validateSolutionEnvelope,
} from '../src/profiles/solutions.mjs';
import { request, socketPathFor, cleanupSocket, jsonHeaders } from './uds-client.mjs';

const TENANT = 'tenant_001';
const LEGAL = 'sol-legal-contract-assistant';
const OPS = 'sol-info-company-ops-manager-assistant';
const OPS_TEMPLATE = 'info_company_ops_manager_assistant';
const OPS_KB = '133ce878-2fc0-41ca-925e-5f26cb40b1c9';
const NOTICE = 'sol-gov-notice-assistant';
const delay = (ms) => new Promise((r) => setTimeout(r, ms));

function expectedAllowlist(profile) {
  if (profile === 'sol-hr-employee-service-assistant') return ['inloe_result_submit', ...HR_ALLOWLIST];
  if (profile === OPS) return ['inloe_result_submit', 'inloe_kb_query', 'inloe_ledger_query', 'inloe_db_query'];
  if (profile === NOTICE) return ['inloe_result_submit', 'inloe_most_notice_query'];
  return ['inloe_result_submit'];
}

function okEnvelope(taskType) {
  const profile = solutionProfile(taskType);
  return {
    status: 'ok',
    data: {
      summary: `${profile.label} 已识别关键事项`,
      decision: '建议按知识库规则继续核验',
      next_steps: ['补充必要材料', '匹配知识库规则', '输出处理建议'],
      risk_notes: [profile.riskBoundary],
      citations: [profile.knowledgeDocs[0]?.title ?? '（本地 mock：未调用真实知识库）'],
    },
    issues: [],
  };
}

class SolutionRuntime {
  constructor({ result = null } = {}) {
    this.result = result;
  }

  async start(ctx) {
    this.seenProjectId = ctx.task.projectId;
    const payload = this.result ?? okEnvelope(ctx.task.taskType);
    await ctx.setResult(payload);
    return { sessionId: `sess_${ctx.task.taskId}` };
  }

  async invokeTool() {
    throw new Error('not used');
  }

  cancel() {}
}

async function boot(t, tag, runtime = new SolutionRuntime(), skillStore = null) {
  const sock = socketPathFor(tag);
  const scopeRoot = path.join(tmpdir(), `inloe-solution-${tag}-${process.pid}-${Math.random().toString(36).slice(2, 6)}`);
  const server = createGateway({ runtime, scopeRoot, taskTimeoutMs: 60_000, skillStore });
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
    taskType,
    agentProfile: taskType,
    clientRequestId: `req-sol-${Math.random().toString(36).slice(2)}`,
    input: { requirements: '请介绍本方案的服务范围和主要风险提醒。' },
    context: { approvalRequired: false, toolAllowlist: ['inloe_result_submit'] },
    ...extra,
  };
}

test('12 套行业方案模板全部注册为 sol-* 数字员工，仅 HR 额外允许 HR 工具、经营分析方案额外允许单库检索与只读数据库下钻、通知公告方案额外允许通知检索', () => {
  assert.equal(SOLUTION_AGENT_PROFILES.length, 12);
  assert.equal(Object.keys(SOLUTION_TASK_PROFILES).length, 12);
  const HR = 'sol-hr-employee-service-assistant';
  for (const profile of SOLUTION_AGENT_PROFILES) {
    const expected = expectedAllowlist(profile);
    assert.match(profile, /^sol-[a-z0-9-]+$/);
    assert.ok(AGENT_PROFILES.includes(profile));
    assert.deepEqual(resolveToolAllowlist(null, profile), expected);
    assert.deepEqual(PROFILE_TOOL_ALLOWLIST[profile], expected);
    assert.deepEqual(solutionToolAllowlist(profile), profile === OPS
      ? ['inloe_result_submit', 'inloe_kb_query', 'inloe_ledger_query', 'inloe_db_query']
      : profile === NOTICE
        ? ['inloe_result_submit', 'inloe_most_notice_query']
        : ['inloe_result_submit']);
    assert.equal(assertTaskProfile(profile, profile), true);
    assert.throws(
      () => resolveToolAllowlist(['inloe_project_query'], profile),
      (err) => err.code === 'GW_TOOL_NOT_ALLOWED',
    );
    if (profile !== HR) {
      assert.throws(
        () => resolveToolAllowlist(['inloe_hr_talent_profile'], profile),
        (err) => err.code === 'GW_TOOL_NOT_ALLOWED',
      );
    }
    if (profile !== OPS) {
      assert.throws(
        () => resolveToolAllowlist(['inloe_kb_query'], profile),
        (err) => err.code === 'GW_TOOL_NOT_ALLOWED',
      );
    }
    assert.throws(
      () => assertTaskProfile(profile, 'bid-analysis'),
      (err) => err.code === 'GW_TASK_PROFILE_MISMATCH',
    );
  }
  assert.equal(HR_ALLOWLIST.length, 8);
  assert.ok(HR_ALLOWLIST.every((name) => name.startsWith('inloe_hr_')));
  assert.deepEqual(resolveToolAllowlist(HR_ALLOWLIST, HR), [...HR_ALLOWLIST]);
  assert.deepEqual(resolveToolAllowlist(['inloe_kb_query'], OPS), ['inloe_kb_query']);
  assert.deepEqual(
    resolveToolAllowlist(['inloe_kb_query', 'inloe_result_submit'], OPS),
    ['inloe_kb_query', 'inloe_result_submit'],
  );
  assert.deepEqual(
    resolveToolAllowlist(['inloe_kb_query', 'inloe_ledger_query', 'inloe_db_query', 'inloe_result_submit'], OPS),
    ['inloe_kb_query', 'inloe_ledger_query', 'inloe_db_query', 'inloe_result_submit'],
  );
  assert.deepEqual(resolveToolAllowlist(['inloe_kb_query', 'inloe_ledger_query'], OPS),
    ['inloe_kb_query', 'inloe_ledger_query'],
  );
  assert.deepEqual(resolveToolAllowlist(['inloe_most_notice_query'], NOTICE), ['inloe_most_notice_query']);
  assert.throws(
    () => resolveToolAllowlist(['inloe_kb_query'], NOTICE),
    (err) => err.code === 'GW_TOOL_NOT_ALLOWED',
  );
  assert.throws(
    () => resolveToolAllowlist(['inloe_most_notice_query'], LEGAL),
    (err) => err.code === 'GW_TOOL_NOT_ALLOWED',
  );
  assert.throws(
    () => resolveToolAllowlist(['inloe_kb_list'], OPS),
    (err) => err.code === 'GW_TOOL_NOT_ALLOWED',
  );
  assert.throws(
    () => resolveToolAllowlist(['inloe_db_query'], LEGAL),
    (err) => err.code === 'GW_TOOL_NOT_ALLOWED',
  );
  assert.throws(
    () => resolveToolAllowlist(['inloe_hr_talent_profile'], LEGAL),
    (err) => err.code === 'GW_TOOL_NOT_ALLOWED',
  );
  assert.throws(
    () => assertTaskProfile(LEGAL, 'sol-hr-employee-service-assistant'),
    (err) => err.code === 'GW_TASK_PROFILE_MISMATCH',
  );
  assert.throws(
    () => assertTaskProfile('bid-analysis', LEGAL),
    (err) => err.code === 'GW_TASK_PROFILE_MISMATCH',
  );
});

test('每套迁移模板都包含知识库、Skills、工作流与校验用例', () => {
  for (const taskType of SOLUTION_AGENT_PROFILES) {
    const profile = solutionProfile(taskType);
    if (taskType === NOTICE) {
      assert.equal(profile.knowledgeDocs.length, 0, '通知公告方案不绑本地知识文档与外部知识库');
      assert.equal(profile.knowledgeBase, null);
      assert.equal(profile.templateId, 'gov_notice_assistant');
      assert.deepEqual(profile.toolAllowlist, ['inloe_result_submit', 'inloe_most_notice_query']);
    } else if (taskType === OPS) {
      assert.equal(profile.knowledgeDocs.length, 0, '单库方案不得注入本地知识文档');
      assert.equal(profile.knowledgeBase.provider, 'qianfan');
      assert.equal(profile.knowledgeBase.mode, 'only');
      assert.deepEqual(profile.knowledgeBase.knowledgebaseIds, [OPS_KB]);
      assert.deepEqual(profile.toolAllowlist, ['inloe_result_submit', 'inloe_kb_query', 'inloe_ledger_query', 'inloe_db_query']);
      assert.equal(profile.templateId, OPS_TEMPLATE);
    } else {
      const expectedDocs = taskType === 'sol-hr-employee-service-assistant' ? 7 : 5;
      assert.equal(profile.knowledgeDocs.length, expectedDocs, `${taskType} 知识库篇数不对`);
      assert.ok(profile.knowledgeDocs.every((doc) => doc.content.length > 200 && doc.title));
    }
    assert.ok(profile.skills.length >= 4, `${taskType} Skills 数量不足`);
    assert.ok(profile.skills.every((skill) => skill.skillId && skill.name && skill.description));
    assert.ok(profile.workflow.steps.length >= 5, `${taskType} 工作流步骤不足`);
    assert.ok(profile.workflow.name && profile.workflow.handoffPolicy);
    assert.ok(profile.validation.must_answer?.length > 0);
    assert.ok(profile.role && profile.answerStyle && profile.riskBoundary);
  }
});

test('数科/信息公司经理经营分析数字员工提示词与技能强约束唯一千帆知识库', async (t) => {
  assert.deepEqual(solutionKnowledgeBase(OPS), {
    provider: 'qianfan',
    mode: 'only',
    knowledgebaseIds: [OPS_KB],
  });
  const profile = solutionProfile(OPS);
  assert.equal(profile.label, '数科/信息公司经理经营分析助手');
  assert.equal(profile.knowledgeDocs.length, 0);
  const prompt = buildSolutionPrompt({
    task: { taskId: 'task_ops_prompt', taskType: OPS, agentProfile: OPS },
    payloadText: '本期公司经营情况如何？请概括收入、利润、现金流和主要风险。',
  });
  assert.ok(prompt.includes('数科/信息公司经理经营分析助手'));
  assert.ok(prompt.includes('唯一业务知识来源'));
  assert.ok(prompt.includes(OPS_KB));
  assert.ok(prompt.includes('inloe_kb_query'));
  assert.ok(prompt.includes('inloe_ledger_query'));
  assert.ok(prompt.includes('inloe_db_query'));
  assert.ok(prompt.includes('ops-db-drilldown'));
  assert.ok(prompt.includes('禁止传入 SQL'));
  assert.ok(prompt.includes('LEDGER_UNAVAILABLE'));
  assert.ok(prompt.includes('inloe_ledger_contract'));
  assert.ok(prompt.includes('仅在知识库汇总/口径不足时'));
  assert.ok(prompt.includes('知识库汇总/口径'));
  assert.ok(prompt.includes('数据库下钻'));
  assert.ok(prompt.includes('禁止调用 inloe_kb_list'));
  assert.ok(prompt.includes('禁止查询、列举、引用或切换任何其他知识库'));
  assert.ok(prompt.includes('status 使用 uncertain'));
  assert.ok(prompt.includes('documentName'));
  assert.ok(prompt.includes('chunkId'));
  assert.ok(prompt.includes('position'));
  assert.ok(!prompt.includes('本方案未配置知识库'));
  assert.ok(!prompt.includes('以下是本方案的知识库资料'));

  const root = path.join(tmpdir(), `inloe-ops-skill-render-${process.pid}-${Math.random().toString(36).slice(2, 6)}`);
  t.after(() => rm(root, { recursive: true, force: true }));
  const active = await renderSolutionSkillDir({ root, skills: mergeSolutionSkills(profile.skills, []) });
  assert.equal(active.length, 6);
  const protocol = await readFile(path.join(root, 'ops-kb-query-protocol', 'SKILL.md'), 'utf8');
  assert.ok(protocol.includes(OPS_KB));
  assert.ok(protocol.includes('inloe_kb_query'));
  assert.ok(protocol.includes('inloe_ledger_query'));
  assert.ok(protocol.includes('inloe_db_query'));
  assert.ok(protocol.includes('ops-db-drilldown'));
  assert.ok(protocol.includes('禁止调用 `inloe_kb_list`'));
  const drilldown = await readFile(path.join(root, 'ops-db-drilldown', 'SKILL.md'), 'utf8');
  assert.ok(drilldown.includes('inloe_ledger_query'));
  assert.ok(drilldown.includes('inloe_db_query'));
  assert.ok(drilldown.includes('必须先在知识库中取证') || drilldown.includes('必须先通过 `inloe_kb_query`'));
  assert.ok(drilldown.includes('禁止跳过知识库直接用 `inloe_ledger_query`'));
  assert.ok(drilldown.includes('禁止跳过知识库直接用 `inloe_db_query`'));
  assert.ok(drilldown.includes('LEDGER_UNAVAILABLE'));
  assert.ok(drilldown.includes('inloe-ledger-contract'));
  assert.ok(drilldown.includes('status=uncertain'));
  for (const name of ['ops-dashboard-review', 'ops-metric-definition-qa', 'ops-risk-analysis', 'ops-management-briefing']) {
    const md = await readFile(path.join(root, name, 'SKILL.md'), 'utf8');
    assert.ok(md.includes(OPS_KB), `${name} 缺少绑定知识库 ID`);
    assert.ok(md.includes('inloe_kb_query'), `${name} 缺少检索工具约束`);
  }
});

test('内部能力目录返回 12 个行业方案数字员工及方案元数据', async (t) => {
  const { sock, headers } = await boot(t, 'solution-profiles');
  const res = await request({ socketPath: sock, path: '/internal/agent/profiles', headers });
  assert.equal(res.status, 200);
  const solutions = res.json.profiles.filter((p) => p.family === 'solution');
  assert.equal(solutions.length, 12);
  for (const p of solutions) {
    assert.equal(p.taskType, p.agentProfile);
    assert.equal(p.domain, 'general');
    assert.deepEqual(p.toolAllowlist, expectedAllowlist(p.agentProfile));
    assert.ok(p.templateId);
    assert.ok(p.label);
    assert.ok(p.industry);
    assert.ok(p.role);
    assert.ok(p.promptVersion.endsWith('/prompt-v1'));
    assert.ok(Array.isArray(p.demoQuestions) && p.demoQuestions.length >= 3);
    assert.ok(Array.isArray(p.skills) && p.skills.length >= 4);
    assert.ok(p.skills.every((s) => s.skillId && s.dshName && s.name && s.description));
    assert.ok(p.skills.every((s) => /^[a-z0-9]+(?:-[a-z0-9]+)*$/.test(s.dshName)));
    assert.ok(p.skills.every((s) => s.enabled === true && s.builtin === true));
  }
  const legal = solutions.find((p) => p.agentProfile === LEGAL);
  assert.equal(legal.templateId, 'legal_contract_assistant');
  assert.equal(legal.label, '企业法律合同审查助手');
  assert.equal(legal.knowledgeBase, null);
  const ops = solutions.find((p) => p.agentProfile === OPS);
  assert.equal(ops.templateId, OPS_TEMPLATE);
  assert.equal(ops.label, '数科/信息公司经理经营分析助手');
  assert.deepEqual(ops.knowledgeBase, {
    provider: 'qianfan',
    mode: 'only',
    knowledgebaseIds: [OPS_KB],
  });
  assert.deepEqual(ops.toolAllowlist, ['inloe_result_submit', 'inloe_kb_query', 'inloe_ledger_query', 'inloe_db_query']);
  const wrongProfile = res.json.profiles.find((p) => p.agentProfile === 'bbmg-bid-outline');
  assert.equal(wrongProfile.family, 'bbmg');
  assert.equal(wrongProfile.domain, 'procurement');
});

test('行业方案任务属于通用域：不传 projectId 或传入招采项目均归一为 general', async (t) => {
  const runtime = new SolutionRuntime();
  const { sock, headers } = await boot(t, 'solution-general-domain', runtime);
  const withoutProject = createPayload(LEGAL);
  const created = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers,
    body: withoutProject,
  });
  assert.equal(created.status, 202, created.text);
  const task = await waitTerminal(sock, headers, created.json.taskId);
  assert.equal(task.state, 'COMPLETED');
  assert.equal(runtime.seenProjectId, 'general');

  const withProcurementProject = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers,
    body: createPayload('sol-hr-employee-service-assistant', {
      projectId: 'project_101',
      context: { approvalRequired: false, toolAllowlist: ['inloe_result_submit'] },
    }),
  });
  assert.equal(withProcurementProject.status, 202, withProcurementProject.text);
  const hrTask = await waitTerminal(sock, headers, withProcurementProject.json.taskId);
  assert.equal(hrTask.state, 'COMPLETED');
  assert.equal(runtime.seenProjectId, 'general');
});

test('行业方案提示词包含角色、知识库、Skills、工作流、载荷与结果提交工具', () => {
  const taskId = 'task_solution_prompt_001';
  const taskType = LEGAL;
  const payload = '采购合同约定验收后 90 天付款，且未约定逾期付款违约金，有什么风险？';
  const prompt = buildSolutionPrompt({
    task: { taskId, taskType, agentProfile: taskType },
    payloadText: payload,
  });
  assert.ok(prompt.includes('企业法律合同审查助手'));
  assert.ok(prompt.includes('企业合同风险审查顾问'));
  assert.ok(prompt.includes(`${taskType}/v1`));
  assert.ok(prompt.includes(`${taskType}/prompt-v1`));
  assert.ok(prompt.includes(taskId));
  assert.ok(prompt.includes('inloe_result_submit'));
  assert.ok(prompt.includes('企业常见合同风险清单'));
  assert.ok(prompt.includes('签约前应核对营业执照'));
  assert.ok(prompt.includes('合同风险审查'));
  assert.ok(prompt.includes('标准工作流'));
  assert.ok(prompt.includes('next_steps'));
  assert.ok(prompt.includes('risk_notes'));
  assert.ok(prompt.includes('可用技能'));
  assert.ok(prompt.includes('必须结合技能'));
  assert.ok(prompt.includes('调用 skill 工具加载'));
  assert.ok(prompt.includes('contract-risk-review'));
  assert.ok(prompt.includes('clause-explanation'));
  assert.ok(!prompt.includes('不要调用 skill 工具'));
  assert.ok(prompt.includes(payload));
  assert.throws(() => buildSolutionPrompt({ task: { taskType: 'sol-unknown' } }), /未知行业方案/);

  const noSkillsPrompt = buildSolutionPrompt({
    task: { taskId, taskType, agentProfile: taskType },
    payloadText: payload,
    skills: [],
  });
  assert.ok(noSkillsPrompt.includes('未启用任何技能'));
  assert.ok(!noSkillsPrompt.includes('contract-risk-review'));
});

test('HR 数字员工提示词包含 EvoOntology 语义闭环、HR 只读工具与口径约束', () => {
  const taskType = 'sol-hr-employee-service-assistant';
  const profile = solutionProfile(taskType);
  assert.equal(profile.knowledgeDocs.length, 7);
  assert.ok(profile.knowledgeDocs.some((doc) => doc.content.includes('EvoOntology HR 语义问答规程')));
  assert.ok(profile.knowledgeDocs.some((doc) => doc.content.includes('con_job_level_sentinel')));
  const dshNames = profile.skills.map((s) => s.dshName);
  for (const name of ['hr-ontology-semantics', 'hr-talent-profile', 'hr-talent-recommend', 'hr-db-query', 'policy-qa']) {
    assert.ok(dshNames.includes(name), `缺少技能 ${name}`);
  }
  const prompt = buildSolutionPrompt({
    task: { taskId: 'task_hr_prompt', taskType, agentProfile: taskType },
    payloadText: '财务核算专员适合哪些推荐人选？请说明评分构成。',
  });
  for (const name of HR_ALLOWLIST) assert.ok(prompt.includes(name), `提示词缺少工具 ${name}`);
  assert.ok(prompt.includes('ontology_v1'));
  assert.ok(prompt.includes('HR_STATUS'));
  assert.ok(prompt.includes('rel_position_stdjob'));
  assert.ok(prompt.includes('severity=block'));
  assert.ok(prompt.includes('inloe_result_submit'));
  assert.ok(prompt.includes('知识库优先'));
  assert.ok(prompt.includes('EvoOntology 本体语义解析'));
  assert.ok(prompt.includes('HR 结构化只读下钻'));
  assert.ok(prompt.includes('只读 SQL 兜底'));
  assert.ok(prompt.includes('inloe_hr_talent_profile'));
  assert.ok(prompt.includes('inloe_hr_talent_recommend'));
  assert.ok(prompt.includes('inloe_hr_talent_reserve'));
  assert.ok(prompt.includes('来源分层'));
  assert.ok(prompt.includes('知识库口径/汇总'));
  assert.ok(prompt.includes('本体口径/约束'));
  assert.ok(prompt.includes('数据下钻明细'));
  assert.ok(prompt.includes('只回复“已提交”'));
});

test('HR 内置技能自定义指令透传并渲染到 SKILL.md', async (t) => {
  const profile = solutionProfile('sol-hr-employee-service-assistant');
  const merged = mergeSolutionSkills(profile.skills, []);
  const root = path.join(tmpdir(), `inloe-hr-skill-render-${process.pid}-${Math.random().toString(36).slice(2, 6)}`);
  t.after(() => rm(root, { recursive: true, force: true }));
  const active = await renderSolutionSkillDir({ root, skills: merged });
  assert.equal(active.length, 8);
  const md = await readFile(path.join(root, 'hr-ontology-semantics', 'SKILL.md'), 'utf8');
  assert.ok(md.includes('inloe_hr_ontology_resolve'));
  assert.ok(md.includes('inloe_hr_ontology_browse'));
  assert.ok(md.includes('rel_position_stdjob'));
  assert.ok(md.includes('severity=block'));
  assert.ok(md.includes('知识库优先'));
  assert.ok(md.includes('结构化只读工具'));
  assert.ok(md.includes('inloe_hr_db_query'));
  const recommendMd = await readFile(path.join(root, 'hr-talent-recommend', 'SKILL.md'), 'utf8');
  assert.ok(recommendMd.includes('inloe_hr_talent_recommend'));
  assert.ok(recommendMd.includes('知识库优先'));
  assert.ok(recommendMd.includes('结构化只读工具'));
  assert.ok(recommendMd.includes('inloe_result_submit'));
  const profileMd = await readFile(path.join(root, 'hr-talent-profile', 'SKILL.md'), 'utf8');
  assert.ok(profileMd.includes('inloe_hr_talent_profile'));
  assert.ok(profileMd.includes('知识库优先'));
  assert.ok(profileMd.includes('inloe_result_submit'));
  const dbMd = await readFile(path.join(root, 'hr-db-query', 'SKILL.md'), 'utf8');
  assert.ok(dbMd.includes('inloe_hr_db_query'));
  assert.ok(dbMd.includes('HR_STATUS'));
  assert.ok(dbMd.includes('只读 SQL 兜底'));
  assert.ok(dbMd.includes('最多尝试 2 次'));
  const policyMd = await readFile(path.join(root, 'policy-qa', 'SKILL.md'), 'utf8');
  assert.ok(policyMd.includes('不调用任何 HR 数据工具'));
  assert.ok(policyMd.includes('inloe_result_submit'));
});

test('科技部通知公告数字员工提示词与技能约束只读查询公开公示 inloe_notice_article（most_kjjh）数据', async (t) => {
  const profile = solutionProfile(NOTICE);
  assert.equal(profile.label, '科技部通知公告助手');
  assert.equal(profile.knowledgeDocs.length, 0);
  assert.equal(profile.knowledgeBase, null);
  assert.deepEqual(profile.skills.map((s) => s.dshName), [
    'most-notice-citation-policy',
    'most-notice-crawl-schedule',
    'most-notice-digest',
    'most-notice-query',
  ]);
  const prompt = buildSolutionPrompt({
    task: { taskId: 'task_notice_prompt', taskType: NOTICE, agentProfile: NOTICE },
    payloadText: '科技部最近发布了哪些通知公告？',
  });
  assert.ok(prompt.includes('科技部通知公告助手'));
  assert.ok(prompt.includes('本方案工具白名单：inloe_result_submit（提交结果）+ inloe_most_notice_query（公开公示科技部通知公告只读检索）；其他工具均不可用。'));
  assert.ok(prompt.includes('以下为本方案的数据查询约束（公开公示科技部通知公告 inloe_notice_article 的 most_kjjh 站点，必须严格遵守）：'));
  assert.ok(prompt.includes('inloe_most_notice_query'));
  assert.ok(prompt.includes('inloe_notice_article'));
  assert.ok(prompt.includes('most_kjjh'));
  assert.ok(prompt.includes('MOST_NOTICE_UNAVAILABLE'));
  assert.ok(prompt.includes('external=true'));
  assert.ok(prompt.includes('《公告标题》发布日期（原文链接）'));
  assert.ok(prompt.includes('/notice-sites'));
  assert.ok(!prompt.includes('/most-notices'));
  assert.ok(prompt.includes('most-notice-query'));
  assert.ok(prompt.includes('most-notice-digest'));
  assert.ok(prompt.includes('most-notice-crawl-schedule'));
  assert.ok(prompt.includes('most-notice-citation-policy'));
  assert.ok(!prompt.includes('以下是本方案的知识库资料'));
  assert.ok(!prompt.includes('本方案未配置知识库'));
  assert.ok(!prompt.includes('本方案绑定唯一千帆知识库'));

  const root = path.join(tmpdir(), `inloe-notice-skill-render-${process.pid}-${Math.random().toString(36).slice(2, 6)}`);
  t.after(() => rm(root, { recursive: true, force: true }));
  const active = await renderSolutionSkillDir({ root, skills: mergeSolutionSkills(profile.skills, []) });
  assert.equal(active.length, 4);
  const queryMd = await readFile(path.join(root, 'most-notice-query', 'SKILL.md'), 'utf8');
  assert.ok(queryMd.includes('inloe_most_notice_query'));
  assert.ok(queryMd.includes('inloe_notice_article'));
  assert.ok(queryMd.includes('most_kjjh'));
  const scheduleMd = await readFile(path.join(root, 'most-notice-crawl-schedule', 'SKILL.md'), 'utf8');
  assert.ok(scheduleMd.includes('/notice-sites'));
  assert.ok(!scheduleMd.includes('/most-notices'));
  const citationMd = await readFile(path.join(root, 'most-notice-citation-policy', 'SKILL.md'), 'utf8');
  assert.ok(citationMd.includes('external'));
});

test('Skills 覆盖层合并、SKILL.md 渲染与停用过滤正确', async (t) => {
  const profile = solutionProfile(LEGAL);
  const overrides = [
    {
      templateId: profile.templateId,
      skillId: '合同风险审查',
      dshName: 'contract-risk-review',
      name: '合同风险审查（增强）',
      description: '更新后的合同风险检查说明',
      instructions: '## 维护后的指令\n先核对付款与违约条款。',
      enabled: true,
      builtin: true,
    },
    {
      templateId: profile.templateId,
      skillId: '条款解释',
      dshName: 'clause-explanation',
      name: '条款解释 Skill',
      description: profile.skills.find((s) => s.skillId === '条款解释').description,
      instructions: '',
      enabled: false,
      builtin: true,
    },
    {
      templateId: profile.templateId,
      skillId: 'custom-evidence-check',
      dshName: 'custom-evidence-check',
      name: '证据清单检查',
      description: '自定义技能说明',
      instructions: '逐项检查证据材料。',
      enabled: true,
      builtin: false,
    },
  ];
  const merged = mergeSolutionSkills(profile.skills, overrides);
  assert.equal(merged.length, profile.skills.length + 1);
  const edited = merged.find((s) => s.skillId === '合同风险审查');
  assert.equal(edited.name, '合同风险审查（增强）');
  assert.equal(edited.customized, true);
  assert.equal(edited.instructions, '## 维护后的指令\n先核对付款与违约条款。');
  assert.equal(merged.find((s) => s.skillId === '条款解释').enabled, false);
  const custom = merged.find((s) => s.skillId === 'custom-evidence-check');
  assert.equal(custom.builtin, false);
  assert.equal(custom.enabled, true);

  const root = path.join(tmpdir(), `inloe-skill-render-${process.pid}-${Math.random().toString(36).slice(2, 6)}`);
  t.after(() => rm(root, { recursive: true, force: true }));
  const active = await renderSolutionSkillDir({ root, skills: merged });
  assert.deepEqual(active.map((s) => s.dshName), ['contract-risk-review', 'case-summary', 'legal-drafting', 'custom-evidence-check']);
  const md = await readFile(path.join(root, 'contract-risk-review', 'SKILL.md'), 'utf8');
  assert.match(md, /^---\nname: contract-risk-review\ndescription: "更新后的合同风险检查说明"\n---/);
  assert.ok(md.includes('先核对付款与违约条款'));
  await assert.rejects(readFile(path.join(root, 'clause-explanation', 'SKILL.md'), 'utf8'), { code: 'ENOENT' });
  const customMd = await readFile(path.join(root, 'custom-evidence-check', 'SKILL.md'), 'utf8');
  assert.ok(customMd.includes('逐项检查证据材料'));
  assert.ok(defaultSkillInstructions(profile.skills[0]).includes('输入要求'));
});

test('Skill 维护接口：内置不可删、可编辑/停用/恢复默认，自定义可增删且立即反映到目录与提示词', async (t) => {
  const skillStore = new MemorySkillStore();
  const { sock, headers } = await boot(t, 'solution-skill-maintenance', new SolutionRuntime(), skillStore);
  const base = `/internal/agent/profiles/${LEGAL}/skills`;

  const listed = await request({ socketPath: sock, path: base, headers });
  assert.equal(listed.status, 200);
  assert.equal(listed.json.templateId, 'legal_contract_assistant');
  assert.equal(listed.json.skills.length, 4);
  assert.ok(listed.json.skills.every((s) => s.builtin === true && s.enabled === true));

  const riskId = encodeURIComponent('合同风险审查');
  const updated = await request({
    socketPath: sock,
    method: 'PUT',
    path: `${base}/${riskId}`,
    headers: { ...headers, 'x-inloe-creator': 'usr_admin' },
    body: {
      name: '合同风险审查（维护版）',
      description: '维护后的说明',
      instructions: '先看付款条款。',
      enabled: true,
    },
  });
  assert.equal(updated.status, 200);
  assert.equal(updated.json.skill.name, '合同风险审查（维护版）');
  assert.equal(updated.json.skill.customized, true);
  assert.equal(updated.json.skill.builtin, true);
  assert.equal(updated.json.skill.updatedBy, 'usr_admin');

  const disabled = await request({
    socketPath: sock,
    method: 'PUT',
    path: `${base}/${riskId}`,
    headers,
    body: { enabled: false },
  });
  assert.equal(disabled.status, 200);
  assert.equal(disabled.json.skill.enabled, false);
  assert.equal(disabled.json.skill.name, '合同风险审查（维护版）');

  const cannotRenameBuiltin = await request({
    socketPath: sock,
    method: 'PUT',
    path: `${base}/${riskId}`,
    headers,
    body: { dshName: 'renamed-skill' },
  });
  assert.equal(cannotRenameBuiltin.status, 400);
  assert.equal(cannotRenameBuiltin.json.error.code, 'GW_SKILL_INVALID');

  const deleteBuiltin = await request({
    socketPath: sock,
    method: 'DELETE',
    path: `${base}/${riskId}`,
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
      dshName: 'custom-evidence-check',
      name: '证据清单检查',
      description: '检查证据是否齐全',
      instructions: '逐项列出缺失证据。',
      enabled: true,
    },
  });
  assert.equal(created.status, 201, created.text);
  assert.equal(created.json.skill.skillId, 'custom-evidence-check');
  assert.equal(created.json.skill.builtin, false);
  assert.equal(created.json.skill.enabled, true);
  assert.equal(created.json.skills.length, 5);

  const duplicate = await request({
    socketPath: sock,
    method: 'POST',
    path: base,
    headers,
    body: { dshName: 'custom-evidence-check', name: '重复', description: '重复' },
  });
  assert.equal(duplicate.status, 409);
  assert.equal(duplicate.json.error.code, 'GW_SKILL_CONFLICT');

  const invalidName = await request({
    socketPath: sock,
    method: 'POST',
    path: base,
    headers,
    body: { dshName: '费用归类', name: '非法', description: '非法名称' },
  });
  assert.equal(invalidName.status, 400);
  assert.equal(invalidName.json.error.code, 'GW_SKILL_INVALID');

  // 目录与提示词按租户覆盖层生效（停用的内置技能不注入）
  const profiles = await request({ socketPath: sock, path: '/internal/agent/profiles', headers });
  const legalProfile = profiles.json.profiles.find((p) => p.agentProfile === LEGAL);
  assert.equal(legalProfile.skills.length, 5);
  assert.equal(legalProfile.skills.find((s) => s.skillId === '合同风险审查').enabled, false);
  assert.ok(legalProfile.skills.some((s) => s.dshName === 'custom-evidence-check'));
  const overrides = await skillStore.list(TENANT, 'legal_contract_assistant');
  const merged = mergeSolutionSkills(solutionProfile(LEGAL).skills, overrides);
  const prompt = buildSolutionPrompt({
    task: { taskId: 'task_skill_prompt', taskType: LEGAL, agentProfile: LEGAL },
    payloadText: '合同怎么审？',
    skills: merged,
  });
  assert.ok(prompt.includes('custom-evidence-check'));
  assert.ok(!prompt.includes('- contract-risk-review'));
  assert.ok(prompt.includes('clause-explanation'));

  const reset = await request({
    socketPath: sock,
    method: 'POST',
    path: `${base}/${riskId}/reset`,
    headers,
  });
  assert.equal(reset.status, 200);
  assert.equal(reset.json.skill.name, '合同风险审查 Skill');
  assert.equal(reset.json.skill.enabled, true);
  assert.equal(reset.json.skill.customized, false);
  assert.equal(reset.json.skill.builtin, true);

  const resetCustom = await request({
    socketPath: sock,
    method: 'POST',
    path: `${base}/custom-evidence-check/reset`,
    headers,
  });
  assert.equal(resetCustom.status, 400);
  assert.equal(resetCustom.json.error.code, 'GW_SKILL_INVALID');

  const deleted = await request({
    socketPath: sock,
    method: 'DELETE',
    path: `${base}/custom-evidence-check`,
    headers,
  });
  assert.equal(deleted.status, 200);
  assert.equal(deleted.json.deleted, true);
  assert.equal(deleted.json.skills.length, 4);

  const unknownProfile = await request({
    socketPath: sock,
    path: '/internal/agent/profiles/bid-analysis/skills',
    headers,
  });
  assert.equal(unknownProfile.status, 404);
  assert.equal(unknownProfile.json.error.code, 'GW_PROFILE_NOT_FOUND');
});

test('行业方案结果信封校验接受合法结构并拒绝坏结构', () => {
  for (const taskType of SOLUTION_AGENT_PROFILES) {
    assert.equal(validateSolutionEnvelope(okEnvelope(taskType)), null);
  }
  assert.equal(validateSolutionEnvelope({
    status: 'uncertain',
    data: { summary: '资料不足', decision: '请补充材料', next_steps: ['上传合同'], risk_notes: [] },
    issues: [{ code: 'MISSING_INPUT', message: '缺少合同正文' }],
  }), null);
  assert.equal(validateSolutionEnvelope({
    status: 'error',
    data: null,
    issues: [{ code: 'FAILED', message: '模型不可用' }],
  }), null);
  assert.match(validateSolutionEnvelope([]), /不是 JSON 对象/);
  assert.match(validateSolutionEnvelope({ status: 'succeeded', data: {}, issues: [] }), /status 非法/);
  assert.match(validateSolutionEnvelope({ status: 'ok', data: {}, issues: [] }), /缺少必填字段 summary/);
  assert.match(
    validateSolutionEnvelope({ status: 'ok', data: { summary: 's', decision: 'd', next_steps: 'x', risk_notes: [] }, issues: [] }),
    /next_steps 必须是数组/,
  );
  assert.match(
    validateSolutionEnvelope({ status: 'ok', data: { summary: 's', decision: 'd', next_steps: [1], risk_notes: [] }, issues: [] }),
    /next_steps 的每一项必须是字符串/,
  );
  assert.match(
    validateSolutionEnvelope({ status: 'ok', data: { summary: 's', decision: 'd', next_steps: [], risk_notes: [], citations: 'x' }, issues: [] }),
    /citations 必须是字符串数组/,
  );
  assert.match(
    validateSolutionEnvelope({ status: 'ok', data: { summary: 's', decision: 'd', next_steps: [], risk_notes: [] } }),
    /缺少 issues 数组/,
  );
});

test('12 个行业方案任务结果原样落库，不被 tender-analysis 归一化', async (t) => {
  const { sock, headers } = await boot(t, 'solution-result');
  for (const taskType of SOLUTION_AGENT_PROFILES) {
    const expected = okEnvelope(taskType);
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
    assert.deepEqual(task.result, expected);
    assert.equal(task.result.summary, undefined);
    assert.equal(task.result.qualifications, undefined);
  }
});

test('行业方案结果不符合信封契约时任务失败并给出 GW_RESULT_INVALID', async (t) => {
  const runtime = new SolutionRuntime({ result: { status: 'ok', data: { summary: '缺字段' }, issues: [] } });
  const { sock, headers } = await boot(t, 'solution-invalid-result', runtime);
  const created = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers,
    body: createPayload(LEGAL),
  });
  assert.equal(created.status, 202);
  const task = await waitTerminal(sock, headers, created.json.taskId);
  assert.equal(task.state, 'FAILED');
  assert.equal(task.errorCode, 'GW_RESULT_INVALID');
});

test('行业方案不允许混用其他数字员工或未授权工具', async (t) => {
  const { sock, headers } = await boot(t, 'solution-reject');
  const mismatched = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers,
    body: createPayload(LEGAL, { agentProfile: 'sol-hr-employee-service-assistant' }),
  });
  assert.equal(mismatched.status, 400);
  assert.equal(mismatched.json.error.code, 'GW_TASK_PROFILE_MISMATCH');

  const badTool = await request({
    socketPath: sock,
    method: 'POST',
    path: '/internal/agent/tasks',
    headers,
    body: createPayload(LEGAL, {
      context: { approvalRequired: false, toolAllowlist: ['inloe_project_query'] },
    }),
  });
  assert.equal(badTool.status, 400);
  assert.equal(badTool.json.error.code, 'GW_TOOL_NOT_ALLOWED');
});

test('12 个行业方案任务在网关 mock 运行时下链路可通', async (t) => {
  const { sock, headers } = await boot(t, 'solution-mock', new MockRuntime({ stepDelayMs: 5 }));
  for (const taskType of SOLUTION_AGENT_PROFILES) {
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
    assert.equal(validateSolutionEnvelope(task.result), null, `${taskType} mock 结果不合契约`);
    assert.match(task.result.data.summary, /本地 mock/);
  }
});
