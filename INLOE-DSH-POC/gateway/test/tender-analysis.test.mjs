import test from 'node:test';
import assert from 'node:assert/strict';
import {
  TENDER_SCHEMA_VERSION,
  normalizeTenderAnalysis,
  parseAnalysisJson,
} from '../src/results/tenderAnalysis.mjs';

test('normalizes a structured tender analysis and clamps fields', () => {
  const result = normalizeTenderAnalysis(
    {
      status: 'succeeded',
      summary: '可解析',
      overview: { projectName: '全民营销服务', locations: ['天津北辰', '天津东丽'] },
      qualifications: [
        {
          category: '资质',
          requirement: '具备独立法人资格',
          mandatory: '是',
          disqualifying: true,
          confidence: '高可信',
          evidence: { clause: '2.5.3.1', page: 3, content: '任意一项不合格为无效投标' },
        },
        { requirement: '   ' },
      ],
      scoring: {
        method: '综合评分法',
        totalScore: '100 分',
        priceWeight: '30分',
        items: [
          { item: '税源地', maxScore: '10分', criteria: '天津当地缴纳个税', confidence: 80 },
        ],
      },
      risks: [{ description: '资格审查不合格即废标', type: '废标' }],
      clarifications: [{ question: '付款节点？', reason: '原文缺失' }],
    },
    { task: { taskId: 'task_1', agentProfile: 'bid-analysis' } },
  );

  assert.equal(result.schemaVersion, TENDER_SCHEMA_VERSION);
  assert.equal(result.status, 'succeeded');
  assert.equal(result.overview.locations, '天津北辰；天津东丽');
  assert.equal(result.qualifications.length, 1);
  assert.equal(result.qualifications[0].mandatory, true);
  assert.equal(result.qualifications[0].disqualifying, true);
  assert.equal(result.qualifications[0].confidence, 0.85);
  assert.equal(result.qualifications[0].evidence.section, '2.5.3.1');
  assert.equal(result.qualifications[0].evidence.page, '3');
  assert.equal(result.qualifications[0].evidence.quote, '任意一项不合格为无效投标');
  assert.equal(result.scoring.totalScore, 100);
  assert.equal(result.scoring.priceWeight, 30);
  assert.equal(result.scoring.items[0].maxScore, 10);
  assert.equal(result.scoring.items[0].confidence, 0.8);
  assert.equal(result.risks.length, 1);
  assert.equal(result.clarifications.length, 1);
  assert.equal(result.taskId, 'task_1');
});

test('maps legacy clauses to qualifications', () => {
  const result = normalizeTenderAnalysis({
    status: 'succeeded',
    summary: '旧版结果',
    clauses: [
      { clause: '1.1', page: 2, content: '须具备市政公用工程一级资质', confidence: '存疑' },
    ],
  });
  assert.equal(result.qualifications.length, 1);
  assert.equal(result.qualifications[0].requirement, '须具备市政公用工程一级资质');
  assert.equal(result.qualifications[0].mandatory, true);
  assert.equal(result.qualifications[0].evidence.section, '1.1');
  assert.equal(result.qualifications[0].confidence, 0.4);
});

test('keeps failed status and drops business sections', () => {
  const result = normalizeTenderAnalysis({
    status: 'failed',
    errorCode: 'DOC_UNREADABLE',
    summary: '扫描件无法提取文本',
    qualifications: [{ requirement: '不应保留' }],
  });
  assert.equal(result.status, 'failed');
  assert.equal(result.errorCode, 'DOC_UNREADABLE');
  assert.equal(result.qualifications.length, 0);
  assert.equal(result.summary, '扫描件无法提取文本');
});

test('parses fenced JSON from assistant text', () => {
  const parsed = parseAnalysisJson('结论如下：\n```json\n{"status":"succeeded","qualifications":[{"requirement":"资质"}]}\n```\n');
  assert.equal(parsed.status, 'succeeded');
  assert.equal(parsed.qualifications.length, 1);
});

test('computes checklist coverage from snapshot and ignores unknown ids', () => {
  const checklist = {
    profileId: 'ann_default',
    version: 2,
    items: [
      { itemId: 'ani_1', group: '禁止情形', clause: '1.4.3（1）', content: '利害关系', consequence: '禁止投标' },
      { itemId: 'ani_2', group: '禁止情形', clause: '1.4.3（2）', content: '同一负责人', consequence: '禁止投标' },
      { itemId: 'ani_3', group: '符合性审查', clause: '（1）', content: '缺少公章', consequence: '否决投标' },
    ],
  };
  const result = normalizeTenderAnalysis(
    {
      status: 'succeeded',
      checklistFindings: [
        { itemId: 'ani_1', verdict: 'hit', evidence: { quote: '与招标人存在利害关系' } },
        { itemId: 'ani_2', verdict: '未命中' },
        { itemId: 'ani_3', verdict: 'na', note: '询价文件无评分办法' },
        { itemId: 'ani_unknown', verdict: 'hit' },
      ],
    },
    { task: { taskId: 'task_1', input: { checklist } } },
  );

  assert.equal(result.checklist.profileId, 'ann_default');
  assert.equal(result.checklist.version, 2);
  assert.equal(result.checklist.total, 3);
  assert.equal(result.checklist.covered, 1);
  assert.equal(result.checklist.missed, 1);
  assert.equal(result.checklist.notApplicable, 1);
  assert.equal(result.checklist.unjudged, 0);
  assert.equal(result.checklist.coverageRate, 0.333);
  assert.equal(result.checklist.needsManualReview, true);
  assert.equal(result.checklist.findings[0].verdict, 'hit');
  assert.equal(result.checklist.findings[0].evidence.quote, '与招标人存在利害关系');
  assert.equal(result.checklist.findings[2].note, '询价文件无评分办法');
});

test('counts missing findings as unjudged instead of covered', () => {
  const checklist = {
    profileId: 'ann_default',
    version: 1,
    items: [
      { itemId: 'ani_1', content: 'a' },
      { itemId: 'ani_2', content: 'b' },
    ],
  };
  const result = normalizeTenderAnalysis(
    { status: 'succeeded', checklistFindings: [] },
    { task: { input: { checklist } } },
  );
  assert.equal(result.checklist.covered, 0);
  assert.equal(result.checklist.unjudged, 2);
  assert.equal(result.checklist.coverageRate, 0);
});

test('checklist is null when task has no snapshot', () => {
  const result = normalizeTenderAnalysis({ status: 'succeeded' }, { task: { taskId: 't' } });
  assert.equal(result.checklist, null);
});

test('returns null for non-JSON assistant text', () => {
  assert.equal(parseAnalysisJson('无法解析该文件'), null);
});

const SOURCE = `第二章 投标人资格要求
2.1 投标人须具备市政公用工程施工总承包一级及以上资质，并具有有效的安全生产许可证。
2.2 近三年应完成 2 项污水处理工程业绩。
评标办法：技术标满分 70 分，商务标满分 30 分。`;

test('verifies evidence against source, merges duplicates and penalizes unverified items', () => {
  const checklist = {
    profileId: 'ann_default',
    version: 1,
    items: [{ itemId: 'ani_1', content: '技术标分值', consequence: '评分错误' }],
  };
  const result = normalizeTenderAnalysis(
    {
      status: 'succeeded',
      qualifications: [
        {
          requirement: '具备市政公用工程施工总承包一级资质',
          mandatory: false,
          confidence: 0.9,
          evidence: { section: '2.1', quote: '投标人须具备市政公用工程施工总承包一级及以上资质' },
        },
        {
          requirement: '具备市政公用工程施工总承包一级资质',
          mandatory: true,
          confidence: 0.7,
          evidence: { section: '2.1', quote: '安全生产许可证' },
        },
        {
          requirement: '须提供 ISO9001 认证',
          confidence: 0.8,
          evidence: { section: '2.3', quote: '投标人须提供 ISO9001 质量管理体系认证' },
        },
      ],
      keyTerms: [{ term: '投标保证金', value: '80 万元', evidence: { quote: '投标保证金 80 万元' } }],
      risks: [{ description: '技术标满分 70 分', confidence: 0.5, evidence: { section: '评标办法' } }],
      checklistFindings: [
        { itemId: 'ani_1', verdict: 'hit', evidence: { quote: '技术标满分 70 分' } },
      ],
    },
    { task: { taskId: 'task_1', input: { checklist } }, sourceText: SOURCE },
  );

  assert.equal(result.qualifications.length, 2);
  assert.equal(result.qualifications[0].mandatory, true);
  assert.equal(result.qualifications[0].confidence, 0.9);
  assert.equal(result.qualifications[0].evidence.verified, true);
  assert.equal(result.qualifications[0].evidence.match, 'quote');
  assert.equal(result.qualifications[1].evidence.verified, false);
  assert.equal(result.qualifications[1].confidence, 0.4);

  assert.equal(result.risks[0].evidence.verified, true);
  assert.equal(result.risks[0].evidence.match, 'requirement');
  assert.equal(result.risks[0].evidence.quote, '技术标满分 70 分');

  assert.equal(result.checklist.findings[0].evidence.verified, true);
  assert.equal(result.quality.sourceChecked, true);
  assert.equal(result.quality.duplicatesRemoved.qualifications, 1);
  assert.deepEqual(result.quality.evidence, { total: 5, verified: 3, unverified: 2, recovered: 1 });
});

test('deduplicates without evidence fields when source is unavailable', () => {
  const result = normalizeTenderAnalysis({
    status: 'succeeded',
    risks: [
      { description: '未按格式提交', confidence: 0.6 },
      { description: '未按格式提交 ', confidence: 0.5 },
    ],
  });
  assert.equal(result.risks.length, 1);
  assert.equal(result.risks[0].confidence, 0.6);
  assert.equal(result.risks[0].evidence.verified, undefined);
  assert.equal(result.quality.sourceChecked, false);
  assert.equal(result.quality.evidence, undefined);
  assert.equal(result.quality.duplicatesRemoved.risks, 1);
});
